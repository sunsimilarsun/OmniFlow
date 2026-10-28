import 'dart:async';

import 'package:flutter/material.dart';

import '../ai/ai_chat_controller.dart';
import '../ai/ai_context.dart';
import '../ai/ai_credentials.dart';
import '../ai/ai_models.dart';
import '../ai/native_router_chat_draft_store.dart';
import '../ai/portable_ai_draft.dart';
import '../ai/portable_router_ai_handoff.dart';
import '../ai/router_chat_handoff_controller.dart';
import '../ai/widgets/ai_model_settings_sheet.dart';

/// Lazy Flutter workspace page. Importing it does not initialize a network
/// client, secure storage, content library or the native Router.
class AiChatPage extends StatefulWidget {
  const AiChatPage({
    super.key,
    this.controller,
    this.credentialStore,
    this.selectedContexts = const [],
    this.initialComposerText,
    this.routerRequestId,
    this.autoSendRouterDraft = false,
    this.routerDraftStore,
    this.onOpenRouterDrafts,
    this.onReviewRouterCommand,
  });

  /// Reuse the B06 credential vault through this injection point at integration.
  final AiCredentialStore? credentialStore;

  /// Optional test/host controller injection.
  final AiChatController? controller;

  /// Only references already explicitly selected by the user are attached.
  /// No web/RSS/database content is fetched by this page.
  final List<AiChatContext> selectedContexts;
  /// Only pre-fills the editor; never sends without a fresh user tap.
  final String? initialComposerText;
  /// Stable native business identity; NEVER the navigation mailbox request ID.
  final String? routerRequestId;
  /// Granted only by the native same-process explicit Router tap permit.
  /// Recovery entrypoints always leave this false.
  final bool autoSendRouterDraft;
  final NativeRouterChatDraftStore? routerDraftStore;
  final VoidCallback? onOpenRouterDrafts;
  final ValueChanged<String>? onReviewRouterCommand;

  @override
  State<AiChatPage> createState() => _AiChatPageState();
}

class _AiChatPageState extends State<AiChatPage> {
  late final AiChatController _controller;
  late final bool _ownsController;
  final TextEditingController _composer = TextEditingController();
  final ScrollController _scroll = ScrollController();
  bool _contextsConsumed = false;
  String? _composerRequestId;
  String? _submittedText;
  RouterChatHandoffController? _routerHandoff;
  RouterChatHandoffResult? _routerResult;
  String? _activeRouterRequestId;
  bool _routerBusy = false;
  int _editorRevision = 0;

  @override
  void initState() {
    super.initState();
    _composer.text = widget.initialComposerText ?? '';
    _ownsController = widget.controller == null;
    _controller = widget.controller ??
        AiChatController(credentialStore: widget.credentialStore);
    _controller.addListener(_onChatChanged);
    _activeRouterRequestId = widget.routerRequestId;
    if (_activeRouterRequestId != null) {
      _routerHandoff = RouterChatHandoffController(chat: _controller,
        store: widget.routerDraftStore);
    }
    unawaited(_initialize());
  }

  Future<void> _initialize() async {
    final revision = _editorRevision;
    await _controller.load();
    final id = _activeRouterRequestId;
    final handoff = _routerHandoff;
    if (!mounted || id == null || handoff == null) return;
    setState(() => _routerBusy = true);
    try {
      final snapshot = await handoff.store.readSnapshot(id);
      if (!mounted) return;
      if (_editorRevision == revision && widget.initialComposerText == null &&
          snapshot?.rawInput != null) {
        _composer.text = snapshot!.rawInput!;
      }
      final original = _composer.text;
      final result = await handoff.open(id,
        sendIfPending: widget.autoSendRouterDraft,
        expectedInput: original,
        stillCurrent: () => mounted && _editorRevision == revision &&
          _activeRouterRequestId == id);
      _applyRouterResult(result, original, revision);
    } catch (error) {
      if (mounted) setState(() {
        _routerResult = RouterChatHandoffResult(
          RouterChatHandoffStatus.uncertain, NativeRouterChatDraftStore.describeFailure(error));
      });
    } finally {
      if (mounted) setState(() => _routerBusy = false);
    }
  }

  void _applyRouterResult(RouterChatHandoffResult result,
      String original, int revision) {
    if (!mounted) return;
    setState(() {
      _routerResult = result;
      if (result.status == RouterChatHandoffStatus.complete) {
        _activeRouterRequestId = null;
        if (_editorRevision == revision && _composer.text == original) {
          _composer.clear();
        }
      }
    });
  }

  Future<void> _sendRouter(String original) async {
    final handoff = _routerHandoff!;
    final priorId = _activeRouterRequestId!;
    final revision = _editorRevision;
    setState(() => _routerBusy = true);
    try {
      var id = priorId;
      final previous = await handoff.store.readSnapshot(id);
      if (!mounted) return;
      if (previous?.state != PortableAiDraftState.pending ||
          previous?.rawInput != original) {
        // A modified input is a new request. For an unchanged/missing uncertain
        // draft, ask explicitly before creating an additional provider attempt.
        if (previous == null || previous.rawInput == null ||
            previous.rawInput == original) {
          final accepted = await showDialog<bool>(context: context,
            builder: (ctx) => AlertDialog(
              title: const Text('作为新请求发送？'),
              content: const Text('先前请求可能已到达服务端。新请求可能重复处理或计费，旧请求不会自动重试。'),
              actions: [
                TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
                FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('创建新请求')),
              ],
            ));
          if (accepted != true || !mounted || _editorRevision != revision) return;
        }
        final created = await handoff.store.create(original,
          supersedesRequestId: previous == null ? null : priorId);
        id = created.requestId;
        _activeRouterRequestId = id;
      }
      final classification = RouterAiHandoff.classify(requestId: id,
        rawInput: original, sourceScreen: 'router', createdAt: DateTime.now().toUtc());
      if (!classification.isOrdinaryChat) {
        final draft = await handoff.store.read(id);
        if (draft != null && draft.isPending) {
          await handoff.store.write(draft.withState(PortableAiDraftState.blocked));
        }
        if (!mounted || _editorRevision != revision) return;
        setState(() => _routerResult = const RouterChatHandoffResult(
          RouterChatHandoffStatus.blocked, '指令需人工审阅，未发送到聊天服务。'));
        widget.onReviewRouterCommand?.call(original);
        return;
      }
      final result = await handoff.open(id, sendIfPending: true,
        expectedInput: original,
        stillCurrent: () => mounted && _editorRevision == revision &&
          _activeRouterRequestId == id);
      _applyRouterResult(result, original, revision);
      if (mounted && result.status == RouterChatHandoffStatus.missingKey) {
        await _openSettings(); // Saving a Key never implicitly sends the draft.
      }
    } catch (error) {
      if (mounted) setState(() {
        _routerResult = RouterChatHandoffResult(
          RouterChatHandoffStatus.uncertain, NativeRouterChatDraftStore.describeFailure(error));
      });
    } finally {
      if (mounted) setState(() => _routerBusy = false);
    }
  }

  void _onChatChanged() {
    if (!mounted) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && _scroll.hasClients) {
        _scroll.jumpTo(_scroll.position.maxScrollExtent);
      }
    });
  }

  @override
  void dispose() {
    _controller.removeListener(_onChatChanged);
    // Even host-injected controllers must not leave this page generating.
    if (_ownsController) {
      _controller.dispose();
    } else {
      _controller.cancelAll();
      unawaited(_controller.stop());
    }
    _composer.dispose();
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _openSettings() async {
    if (!_controller.ready || _controller.sending || _controller.preparing) return;
    await showDialog<void>(
      context: context,
      builder: (_) => AiModelSettingsSheet(controller: _controller),
    );
  }

  Future<void> _send() async {
    final original = _composer.text;
    final text = original.trim();
    if (text.isEmpty ||
        !_controller.ready ||
        _controller.sending ||
        _controller.preparing ||
        _controller.testing || _routerBusy)
      return;
    if (_activeRouterRequestId != null && _routerHandoff != null) {
      await _sendRouter(original);
      return;
    }
    if (!_controller.hasApiKey) {
      unawaited(_openSettings());
      return;
    }
    final selected = _contextsConsumed
        ? <AiChatContext>[]
        : widget.selectedContexts;
    if (_submittedText != original || _composerRequestId == null) {
      _submittedText = original;
      _composerRequestId = AiChatController.newRequestId();
    }
    try {
      final receipt = await _controller.send(
        text,
        requestId: _composerRequestId,
        selectedContexts: selected,
      );
      if (!mounted || receipt == null) return;
      _contextsConsumed = true;
      // A slow save/stream must never erase text typed meanwhile. On any
      // unconfirmed save the original text and request identity remain here.
      if (_composer.text == original) {
        _composer.clear();
        _composerRequestId = null;
        _submittedText = null;
      }
      setState(() {});
    } catch (_) {
      // The controller exposes the storage error. Keep the original editor
      // and identity when the receipt itself cannot be queried.
    }
  }

  Future<void> _confirmDelete(AiConversation conversation) async {
    final approved = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('删除会话？'),
        content: Text('将删除“' + conversation.title + '”及其本地聊天记录。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (approved == true && mounted) {
      await _controller.deleteConversation(conversation.id);
    }
  }

  Widget _drawer(BuildContext context) {
    final selectedId = _controller.data.activeConversationId;
    return Drawer(
      child: SafeArea(
        child: Column(children: [
          ListTile(
            title: const Text('AI 会话'),
            trailing: IconButton(
              tooltip: '关闭会话列表',
              onPressed: () => Navigator.pop(context),
              icon: const Icon(Icons.close),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
            child: FilledButton.icon(
              key: const Key('ai-new-session'),
              onPressed: !_controller.ready || _controller.preparing ? null : () {
                Navigator.pop(context);
                unawaited(_controller.createConversation());
              },
              icon: const Icon(Icons.add),
              label: const Text('新建会话'),
            ),
          ),
          Expanded(child: ListView.builder(
            itemCount: _controller.data.conversations.length,
            itemBuilder: (ctx, index) {
              final c = _controller.data.conversations[index];
              return ListTile(
                key: Key('ai-conversation-' + c.id),
                selected: c.id == selectedId,
                leading: const Icon(Icons.chat_bubble_outline),
                title: Text(c.title, maxLines: 1, overflow: TextOverflow.ellipsis),
                subtitle: Text(c.updatedAt.toLocal().toString().substring(0, 16),
                    maxLines: 1),
                onTap: () {
                  Navigator.pop(context);
                  unawaited(_controller.selectConversation(c.id));
                },
                trailing: IconButton(
                  tooltip: '删除会话 ' + c.title,
                  icon: const Icon(Icons.delete_outline),
                  onPressed: () {
                    Navigator.pop(context);
                    unawaited(_confirmDelete(c));
                  },
                ),
              );
            },
          )),
        ]),
      ),
    );
  }

  Widget _messageBubble(BuildContext context, AiChatMessage message) {
    final isUser = message.role == AiRole.user;
    final scheme = Theme.of(context).colorScheme;
    final state = message.state;
    return Align(
      alignment: isUser ? Alignment.centerRight : Alignment.centerLeft,
      child: ConstrainedBox(
        constraints: BoxConstraints(
          maxWidth: MediaQuery.sizeOf(context).width * 0.88,
        ),
        child: Container(
          margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
          decoration: BoxDecoration(
            color: isUser ? scheme.primaryContainer : scheme.surface,
            borderRadius: BorderRadius.circular(18),
            border: Border.all(color: scheme.outlineVariant),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(isUser ? '我' : 'AI', style: Theme.of(context).textTheme.labelSmall),
              if (message.contexts.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 4),
                  child: Text('已附加 ' + message.contexts.length.toString() + ' 项显式引用',
                      style: Theme.of(context).textTheme.bodySmall),
                ),
              const SizedBox(height: 4),
              SelectableText(
                message.content.isEmpty && state == AiMessageState.streaming
                    ? '等待模型响应…' : message.content,
                key: Key('ai-message-' + message.id),
              ),
              if (state == AiMessageState.streaming)
                const Padding(
                  padding: EdgeInsets.only(top: 6),
                  child: SizedBox(
                    height: 14, width: 14,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  ),
                ),
              if (state == AiMessageState.failed ||
                  state == AiMessageState.interrupted)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Text(
                    state == AiMessageState.interrupted
                        ? '已停止 · 可手动重试' : '回复失败 · 可手动重试',
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  bool _canRetry(AiConversation? selected) {
    if (selected == null || selected.messages.isEmpty ||
        _controller.sending || _controller.testing) return false;
    final last = selected.messages.last;
    if (last.role == AiRole.user) return true;
    return last.role == AiRole.assistant &&
        (last.state == AiMessageState.interrupted ||
         last.state == AiMessageState.failed);
  }

  Widget _conversationBody(BuildContext context) {
    final selected = _controller.selectedConversation;
    if (selected == null || selected.messages.isEmpty) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            Icon(Icons.auto_awesome_outlined, size: 42,
                color: Theme.of(context).colorScheme.onSurfaceVariant),
            const SizedBox(height: 12),
            const Text('开始一段新对话'),
            const SizedBox(height: 6),
            Text('使用你配置的 Chat Completions API；不自动读取网页、RSS 或设备数据。',
                textAlign: TextAlign.center,
                style: Theme.of(context).textTheme.bodySmall),
          ]),
        ),
      );
    }
    return ListView.builder(
      key: const Key('ai-messages'),
      controller: _scroll,
      padding: const EdgeInsets.symmetric(vertical: 14),
      itemCount: selected.messages.length,
      itemBuilder: (context, index) =>
          _messageBubble(context, selected.messages[index]),
    );
  }

  Widget _errorBanner(BuildContext context, String message) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: scheme.surface,
          border: Border.all(color: scheme.outlineVariant),
          borderRadius: BorderRadius.circular(12),
        ),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
          child: Row(children: [
            const Icon(Icons.info_outline, size: 20),
            const SizedBox(width: 8),
            Expanded(child: Text(message, style: Theme.of(context).textTheme.bodySmall)),
          ]),
        ),
      ),
    );
  }

  Widget _chatBody(BuildContext context) {
    if (!_controller.ready) {
      return Center(child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (_controller.loading)
            const CircularProgressIndicator()
          else
            Text(_controller.loadError ?? '尚未加载聊天记录',
                textAlign: TextAlign.center),
          if (!_controller.loading)
            TextButton(
              onPressed: () => unawaited(_controller.load()),
              child: const Text('重试读取'),
            ),
        ],
      ));
    }
    final selected = _controller.selectedConversation;
    return Column(children: [
      if (!_controller.usesSecureStore)
        _errorBanner(context, '安全 CredentialStore 尚未接线。API Key 仅保存在当前页面内存。'),
      if (!_controller.hasApiKey)
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12),
          child: OutlinedButton.icon(
            onPressed: _openSettings,
            icon: const Icon(Icons.key),
            label: const Text('配置模型与 API Key'),
          ),
        ),
      if (!_contextsConsumed && widget.selectedContexts.isNotEmpty)
        _errorBanner(context, '已选择 ' +
            widget.selectedContexts.length.toString() +
            ' 项引用；仅下一条发送消息会携带引用快照。'),
      Expanded(child: _conversationBody(context)),
      if (_controller.storageError != null)
        _errorBanner(context, _controller.storageError!),
      if (_routerResult != null)
        _errorBanner(context, _routerResult!.message),
      if (_controller.error != null)
        _errorBanner(context, _controller.error!),
      if (_canRetry(selected))
        Align(
          alignment: Alignment.centerLeft,
          child: TextButton.icon(
            key: const Key('ai-retry'),
            onPressed: () => unawaited(_controller.retryLast()),
            icon: const Icon(Icons.refresh),
            label: const Text('重试上一条回复'),
          ),
        ),
      SafeArea(top: false, child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
        child: Row(crossAxisAlignment: CrossAxisAlignment.end, children: [
          Expanded(child: TextField(
            key: const Key('ai-compose'),
            controller: _composer,
            minLines: 1,
            maxLines: 5,
            maxLength: 16000,
            onChanged: (_) => setState(() { _editorRevision++; }),
            textInputAction: TextInputAction.send,
            onSubmitted: (_) => _send(),
            decoration: const InputDecoration(
              hintText: '输入消息',
              counterText: '',
            ),
          )),
          const SizedBox(width: 8),
          if (_controller.sending)
            IconButton.filled(
              key: const Key('ai-stop'),
              tooltip: '停止生成',
              onPressed: () => unawaited(_controller.stop()),
              icon: const Icon(Icons.stop),
            )
          else
            IconButton.filled(
              key: const Key('ai-send'),
              tooltip: '发送消息',
              onPressed: _composer.text.trim().isEmpty ||
                  _controller.testing || _controller.preparing || _routerBusy ? null : _send,
              icon: const Icon(Icons.send),
            ),
        ]),
      )),
    ]);
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _controller,
      builder: (context, _) => Scaffold(
        drawer: _drawer(context),
        appBar: AppBar(
          title: Text(_controller.selectedConversation?.title ?? 'AI 聊天',
              maxLines: 1, overflow: TextOverflow.ellipsis),
          actions: [
            if (widget.onOpenRouterDrafts != null)
              IconButton(key: const Key('ai-router-drafts'), tooltip: 'Router 草稿',
                onPressed: widget.onOpenRouterDrafts,
                icon: const Icon(Icons.drafts_outlined)),
            IconButton(
              tooltip: '新建会话',
              onPressed: !_controller.ready || _controller.preparing ? null :
                  () => unawaited(_controller.createConversation()),
              icon: const Icon(Icons.add_comment_outlined),
            ),
            IconButton(
              key: const Key('ai-open-settings'),
              tooltip: '模型设置',
              onPressed: !_controller.ready || _controller.sending || _controller.preparing
                  ? null : _openSettings,
              icon: const Icon(Icons.tune),
            ),
          ],
        ),
        body: _chatBody(context),
      ),
    );
  }
}
