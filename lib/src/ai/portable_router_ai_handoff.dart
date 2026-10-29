import 'dart:async';

import '../core/action_command_contract.dart';
import 'portable_ai_draft.dart';

enum RouterAiClassification {
  knownCommand,
  ordinaryQuestion,
  needsClarification,
}

enum RouterAiHandoffRisk {
  requiresReview,
  externalApplication,
  contentMutation,
}

/// Read-only classification. It NEVER returns an ActionPlan or an approval.
/// S05-R may hand this to B10, which must bind actual apps/rules/permissions
/// with the existing B09 ActionRegistry and require fresh user confirmation.
class RouterAiHandoff {
  const RouterAiHandoff._({
    required this.requestId,
    required this.rawInput,
    required this.sourceScreen,
    required this.createdAt,
    required this.classification,
    required this.risk,
    this.searchScope,
    this.draft,
  });

  static const format = 'omniflow.router-ai-handoff.v1';

  final String requestId;
  final String rawInput;
  final String sourceScreen;
  final String? searchScope;
  final DateTime createdAt;
  final RouterAiClassification classification;
  final RouterAiHandoffRisk risk;
  final ActionDraft? draft;

  bool get requiresFreshReview =>
      classification == RouterAiClassification.knownCommand;
  bool get isOrdinaryChat =>
      classification == RouterAiClassification.ordinaryQuestion;

  factory RouterAiHandoff.classify({
    required String requestId,
    required String rawInput,
    required String sourceScreen,
    required DateTime createdAt,
    String? searchScope,
  }) {
    if (!_id(requestId, 128) ||
        !const {'router', 'search', 'home', 'browser'}.contains(sourceScreen) ||
        (searchScope != null && !_id(searchScope, 120)) ||
        rawInput.trim().isEmpty ||
        rawInput.length > 16000) {
      throw const FormatException('Invalid AI handoff input');
    }
    final value = rawInput.trim();
    final now = createdAt.toUtc();
    RouterAiClassification classification =
        RouterAiClassification.ordinaryQuestion;
    RouterAiHandoffRisk risk = RouterAiHandoffRisk.requiresReview;
    ActionDraft? draft;

    // Deliberately not the open-ended model planner. Questions, multi-line
    // prompt injection, and unsupported prose go to chat without Intent.
    if (_looksLikeFiniteCommand(value)) {
      try {
        draft = const DeterministicActionParser().parse(
          value,
          clock: () => createdAt,
        );
        if (!ActionIds.all.contains(draft.actionId) ||
            !_hasRequiredArguments(draft)) {
          draft = null;
          classification = RouterAiClassification.needsClarification;
        } else {
          classification = RouterAiClassification.knownCommand;
          risk = switch (draft.actionId) {
            ActionIds.save => RouterAiHandoffRisk.contentMutation,
            ActionIds.openApp ||
            ActionIds.search ||
            ActionIds.alarm ||
            ActionIds.calendar => RouterAiHandoffRisk.externalApplication,
            _ => RouterAiHandoffRisk.requiresReview,
          };
        }
      } on ActionInputException {
        classification = RouterAiClassification.needsClarification;
      }
    }
    return RouterAiHandoff._(
      requestId: requestId,
      rawInput: rawInput,
      sourceScreen: sourceScreen,
      searchScope: searchScope,
      createdAt: now,
      classification: classification,
      risk: risk,
      draft: draft,
    );
  }

  /// Only ordinary questions become a B07 draft. Known/ambiguous commands
  /// must stay in B09 review/clarification; there is no implicit dispatch.
  PortableAiDraft? toChatDraft() {
    if (!isOrdinaryChat) return null;
    return PortableAiDraft(
      requestId: requestId,
      rawInput: rawInput,
      sourceScreen: sourceScreen,
      searchScope: searchScope,
      createdAt: createdAt,
    );
  }

  Map<String, Object?> toJson() => {
    'format': format, 'schemaVersion': 1,
    'requestId': requestId, 'rawInput': rawInput,
    'sourceScreen': sourceScreen,
    if (searchScope != null) 'searchScope': searchScope,
    'createdAt': createdAt.toUtc().toIso8601String(),
    'classification': classification.name,
    'risk': risk.name,
    if (draft != null) 'actionId': draft!.actionId,
    if (draft != null) 'arguments': draft!.arguments,
    // No B09 planId/signature, ActionApproval, package target or Intent.
  };

  factory RouterAiHandoff.fromJson(Object? input) {
    if (input is! Map ||
        input.keys.any(
          (key) =>
              key is! String ||
              !const {
                'format',
                'schemaVersion',
                'requestId',
                'rawInput',
                'sourceScreen',
                'searchScope',
                'createdAt',
                'classification',
                'risk',
                'actionId',
                'arguments',
              }.contains(key),
        )) {
      throw const FormatException('Unsafe Router AI handoff metadata');
    }
    final m = input.cast<String, Object?>();
    final timestamp = m['createdAt'];
    final at = timestamp is String ? DateTime.tryParse(timestamp) : null;
    if (m['format'] != format ||
        m['schemaVersion'] != 1 ||
        at == null ||
        !at.isUtc ||
        !(timestamp as String).endsWith('Z') ||
        m['requestId'] is! String ||
        m['rawInput'] is! String ||
        m['sourceScreen'] is! String ||
        (m['searchScope'] != null && m['searchScope'] is! String)) {
      throw const FormatException('Invalid Router AI handoff');
    }
    final expected = RouterAiHandoff.classify(
      requestId: m['requestId'] as String,
      rawInput: m['rawInput'] as String,
      sourceScreen: m['sourceScreen'] as String,
      searchScope: m['searchScope'] as String?,
      createdAt: at,
    );
    final action = expected.draft;
    if (m['classification'] != expected.classification.name ||
        m['risk'] != expected.risk.name ||
        m['actionId'] != action?.actionId ||
        !_sameArguments(m['arguments'], action?.arguments)) {
      // An imported file cannot inject a different action via editable JSON.
      throw const FormatException('Router AI classification mismatch');
    }
    return expected;
  }

  static bool _sameArguments(Object? input, Map<String, Object?>? expected) {
    if (expected == null) return input == null;
    if (input is! Map ||
        input.length != expected.length ||
        input.keys.any(
          (k) =>
              k is! String ||
              !expected.containsKey(k) ||
              expected[k] != input[k],
        )) {
      return false;
    }
    return true;
  }

  static bool _hasRequiredArguments(ActionDraft command) {
    bool present(String name) {
      final value = command.arguments[name];
      return value is String && value.trim().isNotEmpty;
    }

    return switch (command.actionId) {
      ActionIds.openApp => present('appName'),
      ActionIds.search => present('sourceName') && present('query'),
      ActionIds.copy || ActionIds.save => present('text'),
      ActionIds.alarm =>
        command.arguments['hour'] is int && command.arguments['minute'] is int,
      ActionIds.calendar =>
        present('title') &&
            present('date') &&
            command.arguments['hour'] is int &&
            command.arguments['minute'] is int,
      _ => false,
    };
  }

  static bool _looksLikeFiniteCommand(String text) {
    if (text.contains('\n') ||
        text.contains('\r') ||
        text.length > 4000 ||
        RegExp(r'[?？]|(怎么|如何|为什么|是什么意思|能不能|可不可以)').hasMatch(text)) {
      return false;
    }
    if (text == '打开' || text == '复制' || text == '设置闹钟' || text == '新建日程') {
      return true; // Missing mandatory arguments -> clarification.
    }
    return (text.startsWith('打开') &&
            !RegExp(r'[。！!]').hasMatch(text) &&
            text.length <= 122) ||
        (text.startsWith('用') && text.contains('搜索')) ||
        (text.startsWith('设置') && text.endsWith('闹钟')) ||
        (text.startsWith('新建') && text.endsWith('日程')) ||
        text.startsWith('复制') ||
        (text.startsWith('把') &&
            (text.endsWith('保存为笔记') || text.endsWith('保存到内容库')));
  }
}

bool _id(Object? raw, int max) =>
    raw is String &&
    raw.length <= max &&
    RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(raw);

/// Production uses NativeRouterChatDraftStore's conditional revision journal.
/// The in-isolate queue here only protects rapid taps in ONE Flutter
/// isolate; it is NOT an Android multi-process or SAF atomic CAS.
abstract interface class RouterChatDraftStore {
  Future<PortableAiDraft?> read(String requestId);
  Future<void> write(PortableAiDraft value);
}

enum RouterChatClaimStatus {
  reserved,
  alreadyClaimed,
  draftMissing,
  blocked,
  offline,
  missingModel,
  missingKey,
  sourceRevoked,
}

class RouterChatClaim {
  const RouterChatClaim(this.status, {this.draft});
  final RouterChatClaimStatus status;

  /// Non-null only after durable reservation has returned successfully.
  final PortableAiDraft? draft;
}

/// An explicit two-phase send reservation, not an HTTP executor.
///
/// B10 sequence: persist draft -> claim -> persist reservation -> call B07
/// at most one automatic attempt -> observe the saved user-message ID -> acknowledge.
/// An unacknowledged dispatch is UNKNOWN after restart; NEVER auto-retry it.
class RouterChatSendGate {
  RouterChatSendGate(this.store);

  final RouterChatDraftStore store;
  static Future<void>? _tail;

  Future<T> _serialized<T>(Future<T> Function() work) {
    final done = Completer<T>();
    late final Future<void> queued;
    queued = (_tail ?? Future<void>.value()).then((_) async {
      try {
        done.complete(await work());
      } catch (error, stack) {
        done.completeError(error, stack);
      } finally {
        if (identical(_tail, queued)) _tail = null;
      }
    });
    _tail = queued;
    return done.future;
  }

  Future<RouterChatClaim> claim(
    String requestId, {
    required bool online,
    required bool modelConfigured,
    required bool keyPresent,
    required Set<String> revokedSourceKeys,
  }) => _serialized(() async {
    if (!_id(requestId, 128)) {
      throw const FormatException('Invalid chat request ID');
    }
    final draft = await store.read(requestId);
    if (draft == null) {
      return const RouterChatClaim(RouterChatClaimStatus.draftMissing);
    }
    if (draft.requestId != requestId || !draft.isPending) {
      return const RouterChatClaim(RouterChatClaimStatus.alreadyClaimed);
    }
    if (draft.referencesRevokedSources(revokedSourceKeys)) {
      return const RouterChatClaim(RouterChatClaimStatus.sourceRevoked);
    }
    if (!online) return const RouterChatClaim(RouterChatClaimStatus.offline);
    if (!modelConfigured) {
      return const RouterChatClaim(RouterChatClaimStatus.missingModel);
    }
    if (!keyPresent) {
      return const RouterChatClaim(RouterChatClaimStatus.missingKey);
    }
    final reserved = draft.withState(PortableAiDraftState.dispatchReserved);
    // A failed write throws: B10 must not call B07 after that failure.
    await store.write(reserved);
    return RouterChatClaim(RouterChatClaimStatus.reserved, draft: reserved);
  });

  Future<void> acknowledge(
    String requestId, {
    required String persistedUserMessageId,
  }) => _serialized(() async {
    if (!_id(persistedUserMessageId, 100)) {
      throw const FormatException('Missing durable B07 message receipt');
    }
    final draft = await store.read(requestId);
    if (draft == null ||
        (draft.state != PortableAiDraftState.deliveryUnknown &&
            draft.state != PortableAiDraftState.dispatchReserved)) {
      throw StateError('AI request was not reserved; cannot claim delivery');
    }
    // A chat transport HTTP 200 is not sufficient. B07 user-message storage
    // is the durable receipt required by this method's caller.
    await store.write(
      draft.withState(
        PortableAiDraftState.acknowledged,
        deliveredMessageId: persistedUserMessageId,
      ),
    );
  });

  /// No automatic re-dispatch on network timeout, streaming cancellation or
  /// process death. User can review the original text and create a NEW request.
  Future<void> markUncertain(String requestId, String reason) =>
      _serialized(() async {
        if (!const {
          'timeout',
          'cancelled',
          'transport_failed',
          'unknown',
        }.contains(reason)) {
          throw const FormatException('Invalid uncertain-delivery reason');
        }
        final draft = await store.read(requestId);
        if (draft == null ||
            (draft.state != PortableAiDraftState.dispatchReserved &&
                draft.state != PortableAiDraftState.deliveryUnknown)) {
          throw StateError('No outstanding AI dispatch');
        }
        await store.write(
          draft.withState(
            PortableAiDraftState.deliveryUnknown,
            failureCode: reason,
          ),
        );
      });
}
