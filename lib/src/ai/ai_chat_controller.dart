import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/foundation.dart';

import 'ai_api_client.dart';
import 'ai_context.dart';
import 'ai_credentials.dart';
import 'ai_history_store.dart';
import 'ai_models.dart';

/// One active completion at a time. No timers, work managers, background
/// service or automatic context fetches. Closing the page aborts HTTP.
class AiChatController extends ChangeNotifier {
  AiChatController({
    AiHistoryStore? historyStore,
    AiChatApi? api,
    AiCredentialStore? credentialStore,
  }) : _historyStore = historyStore ?? PreferencesAiHistoryStore(),
       _api = api ?? const OpenAiCompatibleClient(),
       _credentialStore = credentialStore;

  final AiHistoryStore _historyStore;
  final AiChatApi _api;
  final AiCredentialStore? _credentialStore;
  AiChatData _data = const AiChatData();
  Future<void>? _runningRequest;
  AiCancelToken? _requestToken;
  AiCancelToken? _testToken;
  String? _apiKey;
  String? _keyScope;
  String? _error;
  String? _loadError;
  String? _storageError;
  bool _loaded = false;
  bool _loading = false;
  bool _sending = false;
  bool _preparing = false;
  bool _cancelPending = false;
  bool _testing = false;
  bool _disposed = false;
  static final _liveAttempts = <String>{};

  AiChatData get data => _data;
  AiModelSettings get settings => _data.settings;
  bool get ready => _loaded;
  bool get loading => _loading;
  bool get sending => _sending;
  bool get preparing => _preparing;
  bool get testing => _testing;
  bool get hasApiKey =>
      _apiKey?.isNotEmpty == true &&
      _keyScope == aiApiCredentialIdFor(settings);
  bool get usesSecureStore => _credentialStore != null;
  String? get error => _error;
  String? get loadError => _loadError;
  String? get storageError => _storageError;

  AiConversation? get selectedConversation {
    for (final c in _data.conversations) {
      if (c.id == _data.activeConversationId) return c;
    }
    return null;
  }

  void _notify() {
    if (!_disposed) notifyListeners();
  }

  Future<void> load() async {
    if (_loaded || _loading || _disposed) return;
    _loading = true;
    _loadError = null;
    _notify();
    try {
      final snapshot = await _historyStore.load();
      // Credentials are never part of the shared-preferences snapshot.
      final secret = await _credentialStore?.read(
        aiApiCredentialIdFor(snapshot.settings),
      );
      if (_disposed) return;
      _data = snapshot;
      _apiKey = secret;
      _keyScope = aiApiCredentialIdFor(snapshot.settings);
      _loaded = true;
    } catch (_) {
      if (_disposed) return;
      // A corrupt/unreadable history must not be replaced with empty data.
      _loadError = '读取聊天历史或安全凭据失败；原有数据未覆盖，请重试。';
    } finally {
      _loading = false;
      _notify();
    }
  }

  Future<AiChatData?> _commit(
    AiChatData Function(AiChatData current) change, {
    bool keepSelection = true,
  }) async {
    final selected = _data.activeConversationId;
    try {
      final saved = await AiHistoryTransactions.update(_historyStore, change);
      _data =
          keepSelection &&
              selected != null &&
              saved.conversations.any((c) => c.id == selected)
          ? saved.copyWith(activeConversationId: selected)
          : saved;
      _storageError = null;
      _notify();
      return saved;
    } on _ChatConflict catch (e) {
      _error = e.message;
      _notify();
      return null;
    } catch (_) {
      _storageError = '保存聊天历史失败；原文未清除，请核对本地消息和发送状态后重试。';
      _notify();
      return null;
    }
  }

  void _replaceConversation(AiConversation next) {
    final all = _data.conversations
        .map((c) => c.id == next.id ? next : c)
        .toList(growable: false);
    _data = _data.copyWith(conversations: all);
    _notify();
  }

  static String newRequestId() => _newId();

  static String _newId() {
    final random = Random.secure();
    return 'ai-' +
        base64Url
            .encode(List<int>.generate(18, (_) => random.nextInt(256)))
            .replaceAll('=', '');
  }

  Future<void> createConversation() async {
    if (_preparing) return;
    await _createConversation();
  }

  Future<void> _createConversation({bool skipStop = false}) async {
    if (!_loaded || _disposed) return;
    if (!skipStop) await stop();
    final now = DateTime.now();
    final conversation = AiConversation(
      id: _newId(),
      title: '新对话',
      updatedAt: now,
      messages: const [],
    );
    _error = null;
    await _commit((current) {
      if (current.conversations.length >= 80) {
        throw const _ChatConflict('会话数量已达上限，请删除旧会话');
      }
      return current.copyWith(
        activeConversationId: conversation.id,
        conversations: [conversation, ...current.conversations],
      );
    }, keepSelection: false);
  }

  Future<void> selectConversation(String id) async {
    if (!_loaded ||
        _disposed ||
        _preparing ||
        !_data.conversations.any((c) => c.id == id))
      return;
    await stop();
    _error = null;
    await _commit((current) {
      if (!current.conversations.any((c) => c.id == id)) {
        throw const _ChatConflict('会话已删除，请重新选择');
      }
      return current.copyWith(activeConversationId: id);
    }, keepSelection: false);
  }

  Future<void> deleteConversation(String id) async {
    if (!_loaded || _disposed || _preparing) return;
    if (_data.activeConversationId == id) await stop();
    _error = null;
    await _commit((current) {
      final next = current.conversations.where((c) => c.id != id).toList();
      if (next.length == current.conversations.length) return current;
      final active = current.activeConversationId == id
          ? next.firstOrNull?.id
          : current.activeConversationId;
      return current.copyWith(
        conversations: next,
        activeConversationId: active,
        clearActive: active == null,
      );
    });
  }

  /// Key writes are delegated only to the injected B06 vault. Without a vault,
  /// a supplied key remains in RAM for this page/controller lifetime.
  Future<void> saveSettings(AiModelSettings value, {String? newApiKey}) async {
    if (!_loaded || _disposed) throw StateError('聊天数据尚未加载');
    if (_sending || _preparing || _testing) throw StateError('请先停止当前请求');
    final invalid = value.validate();
    if (invalid != null) throw FormatException(invalid);
    final incoming = newApiKey?.trim();
    final oldScope = aiApiCredentialIdFor(_data.settings);
    final nextScope = aiApiCredentialIdFor(value);
    String? nextKey = hasApiKey ? _apiKey : null;
    if (incoming != null && incoming.isNotEmpty) {
      if (incoming.contains('\n') || incoming.contains('\r')) {
        throw const FormatException('API Key 不得包含换行');
      }
      if (_credentialStore != null) {
        await _credentialStore.write(nextScope, incoming);
      }
      nextKey = incoming;
    } else if (nextScope != oldScope) {
      // Never reuse a credential from a different HTTPS origin.
      nextKey = await _credentialStore?.read(nextScope);
    }
    _error = null;
    if (await _commit((current) => current.copyWith(settings: value)) == null) {
      if (incoming != null && incoming.isNotEmpty && _credentialStore != null) {
        // Vault and history have separate commit boundaries. Do not fake an
        // atomic rollback by overwriting a concurrent controller's newer Key.
        if (nextScope == oldScope) {
          _apiKey = nextKey;
          _keyScope = nextScope;
        }
        throw StateError('模型设置未保存；新凭据已保存到对应服务的安全存储，请重试保存配置');
      }
      throw StateError('模型设置未能保存；原配置保持不变');
    }
    _apiKey = nextKey;
    _keyScope = nextScope;
    _notify();
  }

  Future<void> clearApiKey() async {
    if (_sending || _preparing || _testing) throw StateError('请先停止当前请求');
    if (_credentialStore != null) {
      await _credentialStore.delete(aiApiCredentialIdFor(settings));
    }
    _apiKey = null;
    _keyScope = null;
    _notify();
  }

  Future<String?> _effectiveKey(AiModelSettings value) async {
    if (_credentialStore == null) return hasApiKey ? _apiKey : null;
    try {
      final scope = aiApiCredentialIdFor(value);
      final latest = await _credentialStore.read(scope);
      _apiKey = latest;
      _keyScope = scope;
      if (latest == null || latest.isEmpty) {
        _error = '此服务的 API Key 已移除；本次未外发，请重新配置';
      }
      _notify();
      return latest?.isNotEmpty == true ? latest : null;
    } catch (_) {
      _error = '读取安全凭据失败；本次未外发，原配置保持不变';
      _notify();
      return null;
    }
  }

  /// Unsaved settings/key can be probed without committing them. This actually
  /// sends a one-token Chat Completion, not an unauthenticated health check.
  Future<void> testConnection(AiModelSettings value, {String? apiKey}) async {
    if (_sending || _preparing || _testing || !_loaded) {
      throw StateError('当前无法测试连接');
    }
    final changedProvider =
        aiApiCredentialIdFor(value) != aiApiCredentialIdFor(settings);
    if (changedProvider && (apiKey == null || apiKey.trim().isEmpty)) {
      throw const AiApiException(
        AiApiErrorKind.invalidCredentials,
        '测试新的 API 服务地址时，请重新输入该服务的 API Key',
      );
    }
    _testing = true;
    final token = AiCancelToken();
    _testToken = token;
    _notify();
    try {
      final credential = apiKey?.trim().isNotEmpty == true
          ? apiKey!.trim()
          : await _effectiveKey(value);
      if (credential == null || credential.isEmpty) {
        throw const AiApiException(
          AiApiErrorKind.invalidCredentials,
          '请先填写 API Key',
        );
      }
      token.throwIfCancelled();
      await _api.testConnection(
        settings: value,
        apiKey: credential,
        cancelToken: token,
      );
    } finally {
      if (identical(_testToken, token)) _testToken = null;
      _testing = false;
      _notify();
    }
  }

  /// A repeated request ID returns its retained receipt or is blocked by the
  /// durable retirement ledger after deletion. Missing receipt alone NEVER
  /// authorizes automatic replay; Router also requires its native send claim.
  Future<AiMessageReceipt?> send(
    String text, {
    String? requestId,
    List<AiChatContext> selectedContexts = const [],
    bool newConversation = false,
    bool preserveInputWhitespace = false,
  }) async {
    if (!_loaded || _disposed || _sending || _testing || _preparing)
      return null;
    _preparing = true;
    _cancelPending = false;
    _notify();
    try {
      return await _sendPrepared(
        text,
        requestId: requestId ?? newRequestId(),
        selectedContexts: selectedContexts,
        newConversation: newConversation,
        preserveInputWhitespace: preserveInputWhitespace,
      );
    } finally {
      _preparing = false;
      _notify();
    }
  }

  Future<AiMessageReceipt?> _sendPrepared(
    String text, {
    required String requestId,
    List<AiChatContext> selectedContexts = const [],
    bool newConversation = false,
    bool preserveInputWhitespace = false,
  }) async {
    final content = preserveInputWhitespace ? text : text.trim();
    if (content.trim().isEmpty) return null;
    if (!_validRequestId(requestId)) {
      _error = '消息请求标识无效';
      _notify();
      return null;
    }
    if (content.length > 16000 ||
        selectedContexts.length > 8 ||
        selectedContexts.any((c) => c.excerpt.length > 12000)) {
      _error = '消息或引用内容过长';
      _notify();
      return null;
    }
    if (!hasApiKey) {
      _error = '请先在模型设置中配置 API Key';
      _notify();
      return null;
    }
    if (settings.validate() != null) {
      _error = '模型配置无效，请检查 API 地址和参数';
      _notify();
      return null;
    }
    final frozenSettings = settings;
    final existingSelection = newConversation
        ? null
        : _data.activeConversationId;
    final conversationId = existingSelection ?? _newId();
    final attempt = AiSendAttempt(
      id: _newId(),
      responseMessageId: _newId(),
      createdAt: DateTime.now().toUtc(),
      state: AiSendState.deliveryUnknown,
    );
    final userMessage = AiChatMessage(
      id: _newId(),
      role: AiRole.user,
      content: content,
      contexts: List.unmodifiable(selectedContexts),
      requestId: requestId,
      attempts: [attempt],
    );
    var created = false;
    _error = null;
    final saved = await _commit((current) {
      final prior = current.receiptForRequest(requestId);
      if (prior != null) {
        final message = current.conversations
            .firstWhere((c) => c.id == prior.conversationId)
            .messages
            .firstWhere((m) => m.id == prior.userMessageId);
        if (message.content != content ||
            jsonEncode(message.contexts.map((c) => c.toJson()).toList()) !=
                jsonEncode(selectedContexts.map((c) => c.toJson()).toList())) {
          throw const _ChatConflict('相同请求标识的原文或引用已改变；未再次发送');
        }
        return current.activeConversationId == prior.conversationId
            ? current
            : current.copyWith(activeConversationId: prior.conversationId);
      }
      if (!current.canAdmitRequest(requestId)) {
        throw _ChatConflict(
          current.isRetiredRequest(requestId)
              ? '此请求对应的消息已删除；不会再次发送'
              : '防重复请求记录已达容量上限；仍可删除或重试已有消息，未创建新请求',
        );
      }
      _checkSettings(current, frozenSettings);
      final selected = current.conversations
          .where((c) => c.id == conversationId)
          .firstOrNull;
      if (existingSelection != null && selected == null) {
        throw const _ChatConflict('会话已删除或引用已撤销；未发送');
      }
      if (selected == null && current.conversations.length >= 80) {
        throw const _ChatConflict('会话数量已达上限，请删除旧会话');
      }
      final conversation =
          selected ??
          AiConversation(
            id: conversationId,
            title: '新对话',
            updatedAt: DateTime.now(),
            messages: const [],
          );
      if (conversation.messages.length > 598) {
        throw const _ChatConflict('当前会话消息已达上限，请新建会话');
      }
      if (conversation.messages.any(
        (m) => _liveAttempts.contains(m.attempts.lastOrNull?.id),
      )) {
        throw const _ChatConflict('此会话仍在其他页面发送；请先停止或等待');
      }
      final next = conversation.copyWith(
        title: conversation.messages.isEmpty
            ? (content.length > 26 ? content.substring(0, 26) + '…' : content)
            : conversation.title,
        updatedAt: DateTime.now(),
        messages: [
          ...conversation.messages,
          userMessage,
          AiChatMessage(
            id: attempt.responseMessageId,
            role: AiRole.assistant,
            content: '',
            state: AiMessageState.streaming,
          ),
        ],
      );
      created = true;
      _liveAttempts.add(attempt.id);
      return current.copyWith(
        activeConversationId: conversationId,
        conversations: selected == null
            ? [next, ...current.conversations]
            : current.conversations
                  .map((c) => c.id == conversationId ? next : c)
                  .toList(),
      );
    }, keepSelection: false);
    try {
      if (saved == null ||
          !created ||
          saved.receiptForRequest(requestId) == null) {
        return saved?.receiptForRequest(requestId);
      }
      await _startGeneration(
        frozenSettings: frozenSettings,
        conversationId: conversationId,
        userMessageId: userMessage.id,
        attempt: attempt,
      );
      return await receiptForRequest(requestId);
    } finally {
      _liveAttempts.remove(attempt.id);
    }
  }

  static bool _validRequestId(String value) =>
      value.isNotEmpty &&
      value.length <= 128 &&
      RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(value);

  void _checkSettings(AiChatData current, AiModelSettings expected) {
    if (jsonEncode(current.settings.toJson()) !=
        jsonEncode(expected.toJson())) {
      throw const _ChatConflict('模型配置已在其他入口改变；请重新核对后发送');
    }
  }

  /// Queries the store afresh. A missing receipt or read error never means that
  /// an earlier HTTP attempt is safe to replay automatically.
  Future<AiMessageReceipt?> receiptForRequest(String requestId) async {
    if (!_validRequestId(requestId))
      throw const FormatException('Invalid request ID');
    try {
      return (await _historyStore.load()).receiptForRequest(requestId);
    } catch (_) {
      _storageError = '无法查询已保存的消息回执；保留原文，不会自动重发';
      _notify();
      rethrow;
    }
  }

  /// False covers explicitly retired IDs and exhausted protection capacity.
  /// This is advisory; send() rechecks atomically in the history transaction.
  Future<bool> canAdmitRequest(String requestId) async {
    if (!_validRequestId(requestId))
      throw const FormatException('Invalid request ID');
    return (await _historyStore.load()).canAdmitRequest(requestId);
  }

  /// Open an already saved message, including a receipt created by a different
  /// controller. This never dispatches a request and cannot recreate deletion.
  Future<AiMessageReceipt?> openRequest(String requestId) async {
    if (!_loaded || _disposed || _preparing || _sending) return null;
    final saved = await _commit((current) {
      final receipt = current.receiptForRequest(requestId);
      if (receipt == null) return current;
      return current.copyWith(activeConversationId: receipt.conversationId);
    }, keepSelection: false);
    return saved?.receiptForRequest(requestId);
  }

  Future<void> retryLast() async {
    if (!_loaded || _disposed || _sending || _testing || _preparing) return;
    _preparing = true;
    _cancelPending = false;
    _notify();
    try {
      await _retryLastPrepared();
    } finally {
      _preparing = false;
      _notify();
    }
  }

  Future<void> _retryLastPrepared() async {
    if (!_loaded || _disposed || _sending || _testing) return;
    if (!hasApiKey) {
      _error = '请先配置 API Key 后重试';
      _notify();
      return;
    }
    final selected = selectedConversation;
    if (selected == null || selected.messages.isEmpty) return;
    final priorUser = selected.messages.lastWhere(
      (m) => m.role == AiRole.user,
      orElse: () => const AiChatMessage(id: '', role: AiRole.user, content: ''),
    );
    if (priorUser.id.isEmpty) return;
    final priorAttemptId = priorUser.attempts.lastOrNull?.id;
    final frozenSettings = settings;
    final attempt = AiSendAttempt(
      id: _newId(),
      responseMessageId: _newId(),
      createdAt: DateTime.now().toUtc(),
      state: AiSendState.deliveryUnknown,
    );
    _error = null;
    final saved = await _commit((current) {
      _checkSettings(current, frozenSettings);
      final conversation = current.conversations
          .where((c) => c.id == selected.id)
          .firstOrNull;
      if (conversation == null) throw const _ChatConflict('会话已删除或引用已撤销');
      final messages = [...conversation.messages];
      if (messages.lastOrNull?.role == AiRole.assistant) {
        if (messages.last.state == AiMessageState.complete) {
          throw const _ChatConflict('最新回复已经完成；未重复发送');
        }
        messages.removeLast();
      }
      final user = messages.lastOrNull;
      if (user == null ||
          user.role != AiRole.user ||
          user.id != priorUser.id ||
          user.attempts.lastOrNull?.id != priorAttemptId ||
          _liveAttempts.contains(priorAttemptId)) {
        throw const _ChatConflict('消息已改变或仍在其他页面发送；请重新核对');
      }
      if (user.attempts.length >= 128) {
        throw const _ChatConflict('本条消息的发送尝试已达上限');
      }
      if (user.requestId == null && current.requestLedgerSealed) {
        throw const _ChatConflict('防重复记录容量已满；原消息保留，未创建新的发送身份');
      }
      messages[messages.length - 1] = user.copyWith(
        requestId: user.requestId ?? newRequestId(),
        attempts: [...user.attempts, attempt],
      );
      messages.add(
        AiChatMessage(
          id: attempt.responseMessageId,
          role: AiRole.assistant,
          content: '',
          state: AiMessageState.streaming,
        ),
      );
      _liveAttempts.add(attempt.id);
      return current.copyWith(
        conversations: current.conversations
            .map(
              (c) => c.id == selected.id
                  ? c.copyWith(messages: messages, updatedAt: DateTime.now())
                  : c,
            )
            .toList(),
      );
    });
    try {
      if (saved != null)
        await _startGeneration(
          frozenSettings: frozenSettings,
          conversationId: selected.id,
          userMessageId: priorUser.id,
          attempt: attempt,
        );
    } finally {
      _liveAttempts.remove(attempt.id);
    }
  }

  List<AiPromptMessage> _promptMessages(List<AiChatMessage> messages) {
    final result = <AiPromptMessage>[];
    for (final message in messages) {
      if (message.role == AiRole.user ||
          (message.role == AiRole.assistant &&
              message.state == AiMessageState.complete)) {
        result.add(AiPromptMessage(message.role.name, message.wireContent));
      }
    }
    // Bound requests without silently deleting stored history.
    return result.length <= 100 ? result : result.sublist(result.length - 100);
  }

  Future<void> _startGeneration({
    required AiModelSettings frozenSettings,
    required String conversationId,
    required String userMessageId,
    required AiSendAttempt attempt,
  }) async {
    // Re-read after the reservation. A concurrent source purge/delete must not
    // authorize a new request merely because this controller has an old copy.
    final credential = await _effectiveKey(frozenSettings);
    if (_cancelPending || _disposed) {
      await _finishAttempt(
        conversationId,
        userMessageId,
        attempt,
        '',
        AiMessageState.interrupted,
        AiSendState.cancelled,
      );
      return;
    }
    if (credential == null) {
      await _finishAttempt(
        conversationId,
        userMessageId,
        attempt,
        '',
        AiMessageState.failed,
        AiSendState.failed,
      );
      return;
    }
    AiChatData persisted;
    try {
      persisted = await _historyStore.load();
    } catch (_) {
      _storageError = '无法复核已保存的发送预留；本次未外发，请核对发送状态。';
      _notify();
      return;
    }
    final conversation = persisted.conversations
        .where((c) => c.id == conversationId)
        .firstOrNull;
    if (conversation == null) return;
    final user = conversation.messages
        .where((m) => m.id == userMessageId)
        .firstOrNull;
    if (user?.attempts.lastOrNull?.id != attempt.id) return;
    if (jsonEncode(persisted.settings.toJson()) !=
        jsonEncode(frozenSettings.toJson())) {
      _error = '模型配置已改变；本次未外发，请重新核对';
      await _finishAttempt(
        conversationId,
        userMessageId,
        attempt,
        '',
        AiMessageState.failed,
        AiSendState.failed,
      );
      return;
    }
    final prompt = _promptMessages(conversation.messages);
    if (prompt.isEmpty || prompt.last.role != 'user') return;
    if (_cancelPending || _disposed) {
      await _finishAttempt(
        conversationId,
        userMessageId,
        attempt,
        '',
        AiMessageState.interrupted,
        AiSendState.cancelled,
      );
      return;
    }
    _sending = true;
    _preparing = false;
    final token = AiCancelToken();
    _requestToken = token;
    _notify();
    final task = _runCompletion(
      token: token,
      key: credential,
      frozenSettings: frozenSettings,
      conversationId: conversationId,
      userMessageId: userMessageId,
      attempt: attempt,
      prompt: prompt,
    );
    _runningRequest = task;
    await task;
    if (identical(_runningRequest, task)) _runningRequest = null;
  }

  void _replaceResponse(
    String conversationId,
    String responseId,
    String content,
    AiMessageState state,
  ) {
    for (final conversation in _data.conversations) {
      if (conversation.id != conversationId) continue;
      final next = conversation.messages
          .map(
            (m) => m.id == responseId
                ? m.copyWith(content: content, state: state)
                : m,
          )
          .toList();
      _replaceConversation(
        conversation.copyWith(updatedAt: DateTime.now(), messages: next),
      );
      return;
    }
  }

  Future<void> _finishAttempt(
    String conversationId,
    String userMessageId,
    AiSendAttempt attempt,
    String content,
    AiMessageState messageState,
    AiSendState sendState,
  ) async {
    await _commit((current) {
      final conversation = current.conversations
          .where((c) => c.id == conversationId)
          .firstOrNull;
      if (conversation == null) return current; // Never resurrect a deletion.
      final user = conversation.messages
          .where((m) => m.id == userMessageId)
          .firstOrNull;
      if (user == null || user.attempts.lastOrNull?.id != attempt.id)
        return current;
      final next = <AiChatMessage>[];
      for (final message in conversation.messages) {
        if (message.id == userMessageId) {
          next.add(
            message.copyWith(
              attempts: [
                for (final a in message.attempts)
                  a.id == attempt.id ? a.copyWith(state: sendState) : a,
              ],
            ),
          );
        } else if (message.id == attempt.responseMessageId) {
          if (content.isNotEmpty ||
              messageState != AiMessageState.interrupted) {
            next.add(message.copyWith(content: content, state: messageState));
          }
        } else {
          next.add(message);
        }
      }
      return current.copyWith(
        conversations: current.conversations
            .map(
              (c) => c.id == conversationId
                  ? c.copyWith(messages: next, updatedAt: DateTime.now())
                  : c,
            )
            .toList(),
      );
    });
  }

  Future<void> _runCompletion({
    required AiCancelToken token,
    required String key,
    required AiModelSettings frozenSettings,
    required String conversationId,
    required String userMessageId,
    required AiSendAttempt attempt,
    required List<AiPromptMessage> prompt,
  }) async {
    final text = StringBuffer();
    var length = 0;
    var state = AiMessageState.complete;
    var sendState = AiSendState.complete;
    try {
      await _api.complete(
        settings: frozenSettings,
        apiKey: key,
        messages: prompt,
        cancelToken: token,
        onDelta: (delta) {
          if (token.isCancelled || _disposed) return;
          length += delta.length;
          if (length > 120000) {
            throw const AiApiException(
              AiApiErrorKind.invalidResponse,
              '单次回复过长，已停止接收',
            );
          }
          text.write(delta);
          _replaceResponse(
            conversationId,
            attempt.responseMessageId,
            text.toString(),
            AiMessageState.streaming,
          );
        },
      );
      token.throwIfCancelled();
      if (text.isEmpty && !token.isCancelled) {
        throw const AiApiException(
          AiApiErrorKind.invalidResponse,
          '模型没有返回文本内容',
        );
      }
    } on AiApiException catch (exception) {
      if (token.isCancelled || exception.kind == AiApiErrorKind.cancelled) {
        state = AiMessageState.interrupted;
        sendState = AiSendState.cancelled;
      } else {
        state = AiMessageState.failed;
        sendState =
            const {
              AiApiErrorKind.invalidCredentials,
              AiApiErrorKind.rateLimited,
              AiApiErrorKind.badRequest,
            }.contains(exception.kind)
            ? AiSendState.failed
            : AiSendState.deliveryUnknown;
        _error = exception.message;
      }
    } catch (_) {
      state = token.isCancelled
          ? AiMessageState.interrupted
          : AiMessageState.failed;
      sendState = token.isCancelled
          ? AiSendState.cancelled
          : AiSendState.deliveryUnknown;
      if (state == AiMessageState.failed) _error = '生成失败，可手动重试';
    } finally {
      _replaceResponse(
        conversationId,
        attempt.responseMessageId,
        text.toString(),
        state,
      );
      await _finishAttempt(
        conversationId,
        userMessageId,
        attempt,
        text.toString(),
        state,
        sendState,
      );
      if (identical(_requestToken, token)) _requestToken = null;
      _sending = false;
      _notify();
    }
  }

  /// Synchronously blocks a request still waiting on persistence and closes
  /// any active network streams. Called before the host page is disposed.
  void cancelAll() {
    _cancelPending = true;
    _requestToken?.cancel();
    _testToken?.cancel();
  }

  void cancelConnectionTest() => _testToken?.cancel();

  Future<void> stop() async {
    _cancelPending = true;
    _requestToken?.cancel();
    final task = _runningRequest;
    if (task != null) await task;
  }

  @override
  void dispose() {
    _disposed = true;
    cancelAll();
    super.dispose();
  }
}

class _ChatConflict implements Exception {
  const _ChatConflict(this.message);
  final String message;
}
