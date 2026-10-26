import 'dart:async';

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
  Future<void> _writeQueue = Future<void>.value();
  Future<void>? _runningRequest;
  AiCancelToken? _requestToken;
  AiCancelToken? _testToken;
  String? _apiKey;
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
  int _sequence = 0;

  AiChatData get data => _data;
  AiModelSettings get settings => _data.settings;
  bool get ready => _loaded;
  bool get loading => _loading;
  bool get sending => _sending;
  bool get preparing => _preparing;
  bool get testing => _testing;
  bool get hasApiKey => _apiKey?.isNotEmpty == true;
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
      final secret = await _credentialStore?.read(aiApiCredentialIdFor(snapshot.settings));
      if (_disposed) return;
      _data = snapshot;
      _apiKey = secret;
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

  /// Queues immutable snapshots, so overlapping writes cannot roll history
  /// backwards. Errors are visible and never trigger an automatic reset.
  Future<void> _persist() {
    final snapshot = _data;
    final next = _writeQueue.catchError((Object _) {}).then((_) =>
        _historyStore.save(snapshot));
    _writeQueue = next;
    return next.catchError((Object _) {
      _storageError = '保存聊天历史失败；本次修改可能无法在重启后恢复。';
      _notify();
    });
  }

  void _replaceConversation(AiConversation next) {
    final all = _data.conversations
        .map((c) => c.id == next.id ? next : c).toList(growable: false);
    _data = _data.copyWith(conversations: all);
    _notify();
  }

  String _newId() =>
      DateTime.now().microsecondsSinceEpoch.toString() + '-' +
      (++_sequence).toString();

  Future<void> createConversation() async {
    if (_preparing) return;
    await _createConversation();
  }

  Future<void> _createConversation({bool skipStop = false}) async {
    if (!_loaded || _disposed) return;
    if (!skipStop) await stop();
    if (_data.conversations.length >= 80) {
      _error = '会话数量已达上限，请删除旧会话';
      _notify();
      return;
    }
    final now = DateTime.now();
    final conversation = AiConversation(
      id: _newId(), title: '新对话', updatedAt: now, messages: const [],
    );
    _data = _data.copyWith(
      activeConversationId: conversation.id,
      conversations: [conversation, ..._data.conversations],
    );
    _error = null;
    _notify();
    await _persist();
  }

  Future<void> selectConversation(String id) async {
    if (!_loaded || _disposed || _preparing ||
        !_data.conversations.any((c) => c.id == id)) return;
    await stop();
    _data = _data.copyWith(activeConversationId: id);
    _error = null;
    _notify();
    await _persist();
  }

  Future<void> deleteConversation(String id) async {
    if (!_loaded || _disposed || _preparing) return;
    if (_data.activeConversationId == id) await stop();
    final next = _data.conversations
        .where((c) => c.id != id).toList(growable: false);
    if (next.length == _data.conversations.length) return;
    final active = _data.activeConversationId == id
        ? (next.isNotEmpty ? next.first.id : null)
        : _data.activeConversationId;
    _data = AiChatData(
      settings: _data.settings,
      conversations: next,
      activeConversationId: active,
    );
    _error = null;
    _notify();
    await _persist();
  }

  /// Key writes are delegated only to the injected B06 vault. Without a vault,
  /// a supplied key remains in RAM for this page/controller lifetime.
  Future<void> saveSettings(
    AiModelSettings value, {
    String? newApiKey,
  }) async {
    if (!_loaded || _disposed) throw StateError('聊天数据尚未加载');
    if (_sending || _preparing || _testing) throw StateError('请先停止当前请求');
    final invalid = value.validate();
    if (invalid != null) throw FormatException(invalid);
    final incoming = newApiKey?.trim();
    final oldScope = aiApiCredentialIdFor(_data.settings);
    final nextScope = aiApiCredentialIdFor(value);
    String? nextKey = _apiKey;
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
    _apiKey = nextKey;
    _data = _data.copyWith(settings: value);
    _error = null;
    _notify();
    await _persist();
  }

  Future<void> clearApiKey() async {
    if (_sending || _preparing || _testing) throw StateError('请先停止当前请求');
    if (_credentialStore != null) {
      await _credentialStore.delete(aiApiCredentialIdFor(settings));
    }
    _apiKey = null;
    _notify();
  }

  /// Unsaved settings/key can be probed without committing them. This actually
  /// sends a one-token Chat Completion, not an unauthenticated health check.
  Future<void> testConnection(
    AiModelSettings value, {
    String? apiKey,
  }) async {
    if (_sending || _preparing || _testing || !_loaded) {
      throw StateError('当前无法测试连接');
    }
    final changedProvider =
        aiApiCredentialIdFor(value) != aiApiCredentialIdFor(settings);
    if (changedProvider && (apiKey == null || apiKey.trim().isEmpty)) {
      throw const AiApiException(
          AiApiErrorKind.invalidCredentials,
          '测试新的 API 服务地址时，请重新输入该服务的 API Key');
    }
    final credential = apiKey?.trim().isNotEmpty == true
        ? apiKey!.trim() : _apiKey;
    if (credential == null || credential.isEmpty) {
      throw const AiApiException(
          AiApiErrorKind.invalidCredentials, '请先填写 API Key');
    }
    _testing = true;
    final token = AiCancelToken();
    _testToken = token;
    _notify();
    try {
      await _api.testConnection(
        settings: value, apiKey: credential, cancelToken: token,
      );
    } finally {
      if (identical(_testToken, token)) _testToken = null;
      _testing = false;
      _notify();
    }
  }

  Future<void> send(
    String text, {
    List<AiChatContext> selectedContexts = const [],
  }) async {
    if (!_loaded || _disposed || _sending || _testing || _preparing) return;
    _preparing = true;
    _cancelPending = false;
    _notify();
    try {
      await _sendPrepared(text, selectedContexts: selectedContexts);
    } finally {
      _preparing = false;
      _notify();
    }
  }

  Future<void> _sendPrepared(
    String text, {
    List<AiChatContext> selectedContexts = const [],
  }) async {
    if (!_loaded || _disposed || _sending || _testing) return;
    final content = text.trim();
    if (content.isEmpty) return;
    if (content.length > 16000 || selectedContexts.length > 8 ||
        selectedContexts.any((c) => c.excerpt.length > 12000)) {
      _error = '消息或引用内容过长';
      _notify();
      return;
    }
    final key = _apiKey;
    if (key == null || key.isEmpty) {
      _error = '请先在模型设置中配置 API Key';
      _notify();
      return;
    }
    if (settings.validate() != null) {
      _error = '模型配置无效，请检查 API 地址和参数';
      _notify();
      return;
    }
    if (selectedConversation == null) await _createConversation(skipStop: true);
    final selected = selectedConversation;
    if (selected == null || _disposed) return;
    final title = selected.messages.isEmpty
        ? (content.length > 26 ? content.substring(0, 26) + '…' : content)
        : selected.title;
    final userMessage = AiChatMessage(
      id: _newId(), role: AiRole.user, content: content,
      contexts: List.unmodifiable(selectedContexts),
    );
    _replaceConversation(selected.copyWith(
      title: title, updatedAt: DateTime.now(),
      messages: [...selected.messages, userMessage],
    ));
    _error = null;
    await _persist();
    if (_disposed || _cancelPending) return;
    _preparing = false; // Generation is now cancellable by the normal stop path.
    _notify();
    await _startGeneration(key);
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
    final key = _apiKey;
    if (key == null || key.isEmpty) {
      _error = '请先配置 API Key 后重试';
      _notify();
      return;
    }
    final selected = selectedConversation;
    if (selected == null || selected.messages.isEmpty) return;
    final messages = [...selected.messages];
    final last = messages.last;
    if (last.role == AiRole.assistant) {
      if (last.state == AiMessageState.complete) return;
      messages.removeLast();
    }
    if (messages.isEmpty || messages.last.role != AiRole.user) return;
    _replaceConversation(selected.copyWith(
      updatedAt: DateTime.now(), messages: messages,
    ));
    _error = null;
    await _persist();
    if (_disposed || _cancelPending) return;
    _preparing = false;
    _notify();
    await _startGeneration(key);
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
    return result.length <= 100
        ? result : result.sublist(result.length - 100);
  }

  Future<void> _startGeneration(String key) async {
    final conversation = selectedConversation;
    if (conversation == null || _disposed || _cancelPending) return;
    final prompt = _promptMessages(conversation.messages);
    if (prompt.isEmpty || prompt.last.role != 'user') return;
    final placeholder = AiChatMessage(
      id: _newId(), role: AiRole.assistant,
      content: '', state: AiMessageState.streaming,
    );
    final conversationId = conversation.id;
    _replaceConversation(conversation.copyWith(
      messages: [...conversation.messages, placeholder],
      updatedAt: DateTime.now(),
    ));
    _sending = true;
    final token = AiCancelToken();
    _requestToken = token;
    _notify();
    await _persist();
    if (_cancelPending || _disposed) {
      _discardEmptyResponse(conversationId, placeholder.id);
      if (identical(_requestToken, token)) _requestToken = null;
      _sending = false;
      _notify();
      await _persist();
      return;
    }

    final task = _runCompletion(
      token: token,
      key: key,
      conversationId: conversationId,
      responseId: placeholder.id,
      prompt: prompt,
    );
    _runningRequest = task;
    await task;
    if (identical(_runningRequest, task)) _runningRequest = null;
  }

  void _replaceResponse(
      String conversationId, String responseId, String content,
      AiMessageState state) {
    for (final conversation in _data.conversations) {
      if (conversation.id != conversationId) continue;
      final next = conversation.messages.map((m) => m.id == responseId
          ? m.copyWith(content: content, state: state) : m).toList();
      _replaceConversation(conversation.copyWith(
        updatedAt: DateTime.now(), messages: next,
      ));
      return;
    }
  }

  void _discardEmptyResponse(String conversationId, String responseId) {
    for (final conversation in _data.conversations) {
      if (conversation.id != conversationId) continue;
      _replaceConversation(conversation.copyWith(
        messages: conversation.messages
            .where((m) => m.id != responseId).toList(),
      ));
      return;
    }
  }

  Future<void> _runCompletion({
    required AiCancelToken token,
    required String key,
    required String conversationId,
    required String responseId,
    required List<AiPromptMessage> prompt,
  }) async {
    final text = StringBuffer();
    var length = 0;
    var state = AiMessageState.complete;
    try {
      await _api.complete(
        settings: settings,
        apiKey: key,
        messages: prompt,
        cancelToken: token,
        onDelta: (delta) {
          if (token.isCancelled || _disposed) return;
          length += delta.length;
          if (length > 120000) {
            throw const AiApiException(
                AiApiErrorKind.invalidResponse, '单次回复过长，已停止接收');
          }
          text.write(delta);
          _replaceResponse(
              conversationId, responseId, text.toString(),
              AiMessageState.streaming);
        },
      );
      if (text.isEmpty && !token.isCancelled) {
        throw const AiApiException(
            AiApiErrorKind.invalidResponse, '模型没有返回文本内容');
      }
    } on AiApiException catch (exception) {
      if (token.isCancelled || exception.kind == AiApiErrorKind.cancelled) {
        state = AiMessageState.interrupted;
      } else {
        state = AiMessageState.failed;
        _error = exception.message;
      }
    } catch (_) {
      state = token.isCancelled
          ? AiMessageState.interrupted : AiMessageState.failed;
      if (state == AiMessageState.failed) _error = '生成失败，可手动重试';
    } finally {
      if (text.isEmpty && state == AiMessageState.interrupted) {
        _discardEmptyResponse(conversationId, responseId);
      } else {
        _replaceResponse(
            conversationId, responseId, text.toString(), state);
      }
      if (identical(_requestToken, token)) _requestToken = null;
      _sending = false;
      _notify();
      await _persist();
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
