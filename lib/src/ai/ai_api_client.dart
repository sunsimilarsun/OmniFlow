import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'ai_models.dart';

enum AiApiErrorKind {
  invalidCredentials,
  rateLimited,
  timeout,
  server,
  badRequest,
  network,
  invalidResponse,
  cancelled,
}

class AiApiException implements Exception {
  const AiApiException(this.kind, this.message, {this.statusCode});
  final AiApiErrorKind kind;
  final String message;
  final int? statusCode;

  @override
  String toString() => message;
}

class AiCancelToken {
  bool _cancelled = false;
  void Function()? _closeConnection;

  bool get isCancelled => _cancelled;

  void bind(void Function() closeConnection) {
    if (_cancelled) {
      closeConnection();
    } else {
      _closeConnection = closeConnection;
    }
  }

  void cancel() {
    if (_cancelled) return;
    _cancelled = true;
    _closeConnection?.call();
    _closeConnection = null;
  }

  void unbind() => _closeConnection = null;

  void throwIfCancelled() {
    if (_cancelled) {
      throw const AiApiException(AiApiErrorKind.cancelled, '已停止生成');
    }
  }
}

class AiPromptMessage {
  const AiPromptMessage(this.role, this.content);
  final String role;
  final String content;

  Map<String, String> toJson() => {'role': role, 'content': content};
}

/// Injectable boundary. Tests can supply a deterministic transport, while
/// production always uses the real HTTPS Chat Completions implementation.
abstract interface class AiChatApi {
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  });

  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  });
}

typedef AiHttpClientFactory = HttpClient Function();

class OpenAiCompatibleClient implements AiChatApi {
  const OpenAiCompatibleClient({
    this.httpClientFactory,
    this.allowLoopbackHttpForTests = false,
    this.testTimeoutOverride,
  });

  final AiHttpClientFactory? httpClientFactory;

  /// For isolated HttpServer unit tests only. Production never sets this.
  /// Even in tests this flag only permits HTTP to literal loopback hosts.
  final bool allowLoopbackHttpForTests;

  /// Shortens timeouts for local HttpServer tests. Never provided by the app.
  final Duration? testTimeoutOverride;

  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) => _execute(
    settings: settings,
    apiKey: apiKey,
    messages: messages,
    cancelToken: cancelToken,
    onDelta: onDelta,
    stream: true,
  );

  /// Sends a real, non-streaming, one-token completion. It may incur API cost.
  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) => _execute(
    settings: settings,
    apiKey: apiKey,
    messages: const [AiPromptMessage('user', 'Reply OK')],
    cancelToken: cancelToken,
    onDelta: (_) {},
    stream: false,
    testOnly: true,
  );

  Future<void> _execute({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
    required bool stream,
    bool testOnly = false,
  }) async {
    cancelToken.throwIfCancelled();
    if (apiKey.trim().isEmpty || apiKey.contains('\r') || apiKey.contains('\n')) {
      throw const AiApiException(AiApiErrorKind.invalidCredentials, '请先配置有效的 API Key');
    }
    final error = settings.validate(
      allowLoopbackHttpForTests: allowLoopbackHttpForTests,
    );
    if (error != null) {
      throw AiApiException(AiApiErrorKind.badRequest, error);
    }
    if (messages.isEmpty || messages.any((m) =>
        (m.role != 'user' && m.role != 'assistant' && m.role != 'system') ||
        m.content.isEmpty)) {
      throw const AiApiException(AiApiErrorKind.badRequest, '对话消息不合法');
    }

    final uri = settings.endpoint(
      allowLoopbackHttpForTests: allowLoopbackHttpForTests,
    );
    final timeout = testTimeoutOverride ?? Duration(seconds: settings.timeoutSeconds);
    final client = httpClientFactory?.call() ?? HttpClient();
    client.connectionTimeout = timeout;
    cancelToken.bind(() => client.close(force: true));
    try {
      cancelToken.throwIfCancelled();
      final request = await client.postUrl(uri).timeout(timeout);
      cancelToken.throwIfCancelled();
      // Never follow a redirect with an Authorization header.
      request.followRedirects = false;
      request.headers.contentType = ContentType.json;
      request.headers.set(HttpHeaders.acceptHeader,
          stream ? 'text/event-stream' : 'application/json');
      request.headers.set(HttpHeaders.authorizationHeader, 'Bearer ' + apiKey);
      request.add(utf8.encode(jsonEncode({
        'model': settings.model.trim(),
        'messages': messages.map((m) => m.toJson()).toList(),
        'stream': stream,
        'temperature': settings.temperature,
        'max_tokens': testOnly ? 1 : settings.maxTokens,
      })));

      final response = await request.close().timeout(timeout);
      cancelToken.throwIfCancelled();
      if (response.statusCode != HttpStatus.ok) {
        throw _httpFailure(response.statusCode);
      }
      if (stream) {
        await _readStream(response, timeout, cancelToken, onDelta);
      } else {
        final body = await _readJsonBody(response, timeout, cancelToken);
        final choices = body['choices'];
        if (choices is! List || choices.isEmpty || choices.first is! Map ||
            (choices.first as Map)['message'] is! Map ||
            ((choices.first as Map)['message'] as Map)['content'] is! String) {
          throw const AiApiException(
              AiApiErrorKind.invalidResponse, 'API 返回了无法识别的回复格式');
        }
        onDelta(((choices.first as Map)['message'] as Map)['content'] as String);
      }
      cancelToken.throwIfCancelled();
    } catch (error) {
      if (cancelToken.isCancelled) {
        throw const AiApiException(AiApiErrorKind.cancelled, '已停止生成');
      }
      if (error is AiApiException) rethrow;
      if (error is TimeoutException) {
        throw const AiApiException(AiApiErrorKind.timeout, '连接或生成超时');
      }
      if (error is SocketException || error is HandshakeException ||
          error is HttpException || error is TlsException) {
        throw const AiApiException(AiApiErrorKind.network, '网络连接或 TLS 校验失败');
      }
      if (error is FormatException) {
        throw const AiApiException(
            AiApiErrorKind.invalidResponse, 'API 响应的 JSON 格式不正确');
      }
      // Do not expose arbitrary exception strings: they could echo secrets.
      throw const AiApiException(AiApiErrorKind.network, 'API 请求失败');
    } finally {
      cancelToken.unbind();
      client.close(force: true);
    }
  }

  AiApiException _httpFailure(int status) {
    if (status == 401 || status == 403) {
      return AiApiException(AiApiErrorKind.invalidCredentials,
          'API 鉴权失败（HTTP ' + status.toString() + '）', statusCode: status);
    }
    if (status == 429) {
      return AiApiException(AiApiErrorKind.rateLimited,
          '调用额度或速率受限（HTTP 429）', statusCode: status);
    }
    if (status == 408 || status == 504) {
      return AiApiException(AiApiErrorKind.timeout,
          'API 服务超时（HTTP ' + status.toString() + '）', statusCode: status);
    }
    if (status >= 500) {
      return AiApiException(AiApiErrorKind.server,
          'API 服务端错误（HTTP ' + status.toString() + '）', statusCode: status);
    }
    if (status >= 300 && status < 400) {
      return AiApiException(AiApiErrorKind.badRequest,
          'API 不允许自动重定向（HTTP ' + status.toString() + '）',
          statusCode: status);
    }
    return AiApiException(AiApiErrorKind.badRequest,
        'API 拒绝请求（HTTP ' + status.toString() + '）', statusCode: status);
  }

  Future<Map> _readJsonBody(
    HttpClientResponse response,
    Duration timeout,
    AiCancelToken token,
  ) async {
    final buffer = StringBuffer();
    var count = 0;
    await for (final text in response
        .transform(utf8.decoder)
        .timeout(timeout)) {
      token.throwIfCancelled();
      count += text.length;
      if (count > 128 * 1024) {
        throw const AiApiException(
            AiApiErrorKind.invalidResponse, 'API 响应体过大');
      }
      buffer.write(text);
    }
    final parsed = jsonDecode(buffer.toString());
    if (parsed is! Map) {
      throw const AiApiException(
          AiApiErrorKind.invalidResponse, 'API 响应不是 JSON 对象');
    }
    return parsed;
  }

  Future<void> _readStream(
    HttpClientResponse response,
    Duration timeout,
    AiCancelToken token,
    void Function(String delta) onDelta,
  ) async {
    final parser = _AiSseParser();
    var done = false;
    await for (final line in response.transform(utf8.decoder)
        .transform(const LineSplitter()).timeout(timeout)) {
      token.throwIfCancelled();
      final data = parser.acceptLine(line);
      if (data == null) continue;
      if (data == '[DONE]') {
        done = true;
        break;
      }
      if (data.length > 128 * 1024) {
        throw const AiApiException(
            AiApiErrorKind.invalidResponse, 'API 流事件过大');
      }
      final decoded = jsonDecode(data);
      if (decoded is! Map || decoded['error'] != null) {
        throw const AiApiException(
            AiApiErrorKind.invalidResponse, 'API 流返回了错误或无效事件');
      }
      final choices = decoded['choices'];
      if (choices is! List || choices.isEmpty || choices.first is! Map) {
        // Usage-only chunks from compatible providers may have no choices.
        if (choices is List && choices.isEmpty) continue;
        throw const AiApiException(
            AiApiErrorKind.invalidResponse, 'API 流缺少 choices');
      }
      final delta = (choices.first as Map)['delta'];
      if (delta is! Map) continue;
      final content = delta['content'];
      if (content is String && content.isNotEmpty) {
        token.throwIfCancelled();
        onDelta(content);
      }
    }
    token.throwIfCancelled();
    if (!done) {
      throw const AiApiException(
          AiApiErrorKind.invalidResponse, '响应流提前中断（缺少 [DONE]）');
    }
  }
}

class _AiSseParser {
  final List<String> _dataLines = [];

  /// SSE events end at a blank line; chunk boundaries are handled by
  /// utf8.decoder + LineSplitter before this method is called.
  String? acceptLine(String line) {
    if (line.isEmpty) {
      if (_dataLines.isEmpty) return null;
      final result = _dataLines.join('\n');
      _dataLines.clear();
      return result;
    }
    if (line.startsWith(':')) return null;
    if (line.startsWith('data:')) {
      var value = line.substring(5);
      if (value.startsWith(' ')) value = value.substring(1);
      _dataLines.add(value);
    }
    return null;
  }
}
