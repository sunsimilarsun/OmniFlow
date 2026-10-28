import 'ai_chat_controller.dart';
import 'ai_models.dart';
import 'native_router_chat_draft_store.dart';
import 'portable_ai_draft.dart';
import 'portable_router_ai_handoff.dart';

enum RouterChatHandoffStatus {
  pendingReview,
  missingKey,
  blocked,
  uncertain,
  saved,
  complete,
}

class RouterChatHandoffResult {
  const RouterChatHandoffResult(
    this.status,
    this.message, {
    this.snapshot,
    this.receipt,
  });
  final RouterChatHandoffStatus status;
  final String message;
  final RouterDraftSnapshot? snapshot;
  final AiMessageReceipt? receipt;
}

/// Native draft CAS and B07 history form two durable boundaries. A failure in
/// between is intentionally not auto-replayed: recovery only reconciles IDs.
class RouterChatHandoffController {
  RouterChatHandoffController({
    required this.chat,
    NativeRouterChatDraftStore? store,
  }) : store = store ?? NativeRouterChatDraftStore();

  final AiChatController chat;
  final NativeRouterChatDraftStore store;

  Future<RouterChatHandoffResult> open(
    String requestId, {
    required bool sendIfPending,
    String? expectedInput,
    bool Function()? stillCurrent,
  }) async {
    RouterDraftSnapshot? snapshot;
    try {
      snapshot = await store.readSnapshot(requestId);
      if (snapshot == null) {
        return const RouterChatHandoffResult(
          RouterChatHandoffStatus.blocked,
          '找不到持久草稿；不会根据旧导航信息自动发送。',
        );
      }
      final receipt = await chat.receiptForRequest(requestId);
      if (receipt != null) {
        await chat.openRequest(requestId);
        await _acknowledge(snapshot, receipt);
        return _saved(snapshot, receipt);
      }
      if (!await chat.canAdmitRequest(requestId)) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.blocked,
          '此请求已删除或防重复保护已达容量，原请求不会再次发送。',
          snapshot: snapshot,
        );
      }
      if (snapshot.state != PortableAiDraftState.pending) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.uncertain,
          '此前请求已预留或结束，但没有可核对的聊天回执；不会自动重试。',
          snapshot: snapshot,
        );
      }
      final input = snapshot.rawInput!;
      final classification = RouterAiHandoff.classify(
        requestId: requestId,
        rawInput: input,
        sourceScreen: 'router',
        searchScope: 'all',
        createdAt: snapshot.createdAt,
      );
      if (!classification.isOrdinaryChat) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.blocked,
          '此输入应进入动作审阅；聊天草稿不会自动执行指令。',
          snapshot: snapshot,
        );
      }
      if (!sendIfPending ||
          (expectedInput != null && expectedInput != input) ||
          !(stillCurrent?.call() ?? true)) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.pendingReview,
          '草稿已保留；核对后点击发送。',
          snapshot: snapshot,
        );
      }
      if (!chat.ready || chat.settings.validate() != null) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.blocked,
          '聊天或模型配置尚未就绪，草稿已保留。',
          snapshot: snapshot,
        );
      }
      if (!chat.hasApiKey) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.missingKey,
          '请先配置此服务的 API Key；原文已保存，配置后需点击发送。',
          snapshot: snapshot,
        );
      }
      final gate = RouterChatSendGate(store);
      final claim = await gate.claim(
        requestId,
        online: true,
        modelConfigured: true,
        keyPresent: true,
        revokedSourceKeys: const {},
      );
      if (claim.status != RouterChatClaimStatus.reserved) {
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.uncertain,
          '此请求未获得新的持久发送预留；不会自动重试。',
          snapshot: snapshot,
        );
      }
      if (!(stillCurrent?.call() ?? true)) {
        await gate.markUncertain(requestId, 'cancelled');
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.uncertain,
          '页面或原文已改变，发送预留已停止，原文仍保留。',
          snapshot: snapshot,
        );
      }
      final saved = await chat.send(
        input,
        requestId: requestId,
        newConversation: true,
        preserveInputWhitespace: true,
      );
      if (saved == null) {
        await gate.markUncertain(requestId, 'unknown');
        return RouterChatHandoffResult(
          RouterChatHandoffStatus.uncertain,
          '未能确认消息保存；原文仍保留，不会自动重发。',
          snapshot: snapshot,
        );
      }
      await _acknowledge(snapshot, saved);
      return _saved(snapshot, saved);
    } catch (error) {
      return RouterChatHandoffResult(
        RouterChatHandoffStatus.uncertain,
        NativeRouterChatDraftStore.describeFailure(error),
        snapshot: snapshot,
      );
    }
  }

  Future<void> _acknowledge(
    RouterDraftSnapshot snapshot,
    AiMessageReceipt receipt,
  ) async {
    final latest = await store.readSnapshot(snapshot.requestId);
    if (latest?.state == PortableAiDraftState.acknowledged &&
        latest?.deliveredMessageId == receipt.userMessageId)
      return;
    if (latest?.state != PortableAiDraftState.dispatchReserved &&
        latest?.state != PortableAiDraftState.deliveryUnknown)
      return;
    await RouterChatSendGate(store).acknowledge(
      snapshot.requestId,
      persistedUserMessageId: receipt.userMessageId,
    );
  }

  RouterChatHandoffResult _saved(
    RouterDraftSnapshot snapshot,
    AiMessageReceipt receipt,
  ) => RouterChatHandoffResult(
    receipt.state == AiSendState.complete
        ? RouterChatHandoffStatus.complete
        : RouterChatHandoffStatus.saved,
    receipt.state == AiSendState.complete
        ? '消息和回复已保存。'
        : '原文已保存到聊天；回复未完成，可核对后手动重试。',
    snapshot: snapshot,
    receipt: receipt,
  );
}
