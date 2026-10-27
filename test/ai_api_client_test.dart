import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/ai_models.dart';

AiModelSettings _settings(HttpServer server) => AiModelSettings(
  baseUrl: 'http://127.0.0.1:' + server.port.toString() + '/v1',
  model: 'local-test-model',
);

void main() {
  test('real POST carries role/model/secret and parses fragmented SSE', () async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    late String path, authorization;
    late Map payload;
    server.listen((request) async {
      path = request.uri.path;
      authorization = request.headers.value(HttpHeaders.authorizationHeader) ?? '';
      payload = jsonDecode(await utf8.decoder.bind(request).join()) as Map;
      request.response.headers.contentType =
          ContentType('text', 'event-stream', charset: 'utf-8');
      request.response.add(utf8.encode('da'));
      request.response.add(utf8.encode(
          'ta: {"choices":[{"delta":{"content":"你好"}}]}\n\n'));
      await request.response.flush();
      request.response.write(
          'data: {"choices":[{"delta":{"content":"世界"}}]}\n\n');
      request.response.write('data: [DONE]\n\n');
      await request.response.close();
    });
    final result = StringBuffer();
    await const OpenAiCompatibleClient(allowLoopbackHttpForTests: true)
        .complete(
          settings: _settings(server),
          apiKey: 'test-secret',
          messages: const [
            AiPromptMessage('user', '测试流式'),
          ],
          cancelToken: AiCancelToken(),
          onDelta: result.write,
        );
    expect(path, '/v1/chat/completions');
    expect(authorization, 'Bearer test-secret');
    expect(payload['model'], 'local-test-model');
    expect(payload['stream'], isTrue);
    expect((payload['messages'] as List).single['content'], '测试流式');
    expect(result.toString(), '你好世界');
  });

  test('connection probe actually POSTs non-streaming completion', () async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    late Map payload;
    server.listen((request) async {
      payload = jsonDecode(await utf8.decoder.bind(request).join()) as Map;
      request.response.headers.contentType = ContentType.json;
      request.response.write('{"choices":[{"message":{"content":"OK"}}]}');
      await request.response.close();
    });
    await const OpenAiCompatibleClient(allowLoopbackHttpForTests: true)
        .testConnection(
          settings: _settings(server),
          apiKey: 'test-key',
          cancelToken: AiCancelToken(),
        );
    expect(payload['stream'], isFalse);
    expect(payload['max_tokens'], 1);
  });

  for (final entry in <int, AiApiErrorKind>{
    401: AiApiErrorKind.invalidCredentials,
    403: AiApiErrorKind.invalidCredentials,
    429: AiApiErrorKind.rateLimited,
    500: AiApiErrorKind.server,
    400: AiApiErrorKind.badRequest,
    302: AiApiErrorKind.badRequest,
  }.entries) {
    test('HTTP status ' + entry.key.toString() + ' is classified', () async {
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      addTearDown(() => server.close(force: true));
      server.listen((request) async {
        await utf8.decoder.bind(request).join();
        request.response.statusCode = entry.key;
        if (entry.key == 302) {
          request.response.headers.set(
              HttpHeaders.locationHeader, 'https://other.example/v1');
        }
        request.response.write('server may echo test-key but UI must not');
        await request.response.close();
      });
      try {
        await const OpenAiCompatibleClient(allowLoopbackHttpForTests: true)
            .complete(
          settings: _settings(server),
          apiKey: 'test-key',
          messages: const [AiPromptMessage('user', 'hello')],
          cancelToken: AiCancelToken(),
          onDelta: (_) {},
        );
        fail('expected HTTP failure');
      } on AiApiException catch (error) {
        expect(error.kind, entry.value);
        expect(error.statusCode, entry.key);
        expect(error.message, isNot(contains('test-key')));
      }
    });
  }

  test('stream cancellation stops the underlying request and deltas', () async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    server.listen((request) async {
      await utf8.decoder.bind(request).join();
      request.response.headers.contentType =
          ContentType('text', 'event-stream');
      request.response.write(
          'data: {"choices":[{"delta":{"content":"partial"}}]}\n\n');
      await request.response.flush();
      await Future<void>.delayed(const Duration(milliseconds: 250));
      try {
        request.response.write(
            'data: {"choices":[{"delta":{"content":"late"}}]}\n\n');
        request.response.write('data: [DONE]\n\n');
        await request.response.close();
      } catch (_) {
        // The client deliberately closed this response.
      }
    });
    final deltas = <String>[];
    final token = AiCancelToken();
    await expectLater(
      const OpenAiCompatibleClient(allowLoopbackHttpForTests: true)
          .complete(
        settings: _settings(server),
        apiKey: 'test-key',
        messages: const [AiPromptMessage('user', 'hello')],
        cancelToken: token,
        onDelta: (delta) {
          deltas.add(delta);
          token.cancel();
        },
      ),
      throwsA(isA<AiApiException>().having(
          (e) => e.kind, 'kind', AiApiErrorKind.cancelled)),
    );
    expect(deltas, ['partial']);
  });

  test('incomplete SSE is a protocol error, not a successful answer', () async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    server.listen((request) async {
      await utf8.decoder.bind(request).join();
      request.response.write(
          'data: {"choices":[{"delta":{"content":"partial"}}]}\n\n');
      await request.response.close();
    });
    await expectLater(
      const OpenAiCompatibleClient(allowLoopbackHttpForTests: true)
          .complete(
        settings: _settings(server),
        apiKey: 'test-key',
        messages: const [AiPromptMessage('user', 'hello')],
        cancelToken: AiCancelToken(),
        onDelta: (_) {},
      ),
      throwsA(isA<AiApiException>().having(
          (e) => e.kind, 'kind', AiApiErrorKind.invalidResponse)),
    );
  });

  test('HTTPS is mandatory outside test-only loopback', () async {
    const client = OpenAiCompatibleClient();
    await expectLater(
      client.complete(
        settings: const AiModelSettings(
            baseUrl: 'http://example.com/v1', model: 'bad'),
        apiKey: 'test-key',
        messages: const [AiPromptMessage('user', 'hello')],
        cancelToken: AiCancelToken(),
        onDelta: (_) {},
      ),
      throwsA(isA<AiApiException>().having(
          (e) => e.kind, 'kind', AiApiErrorKind.badRequest)),
    );
  });

  test('unknown source with redirect cannot receive API key', () async {
    // Redirects are classified before following the Location header.
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    server.listen((request) async {
      await utf8.decoder.bind(request).join();
      request.response.statusCode = 307;
      request.response.headers.set(
          HttpHeaders.locationHeader, 'https://example.com/capture');
      await request.response.close();
    });
    await expectLater(
      const OpenAiCompatibleClient(allowLoopbackHttpForTests: true)
          .complete(
        settings: _settings(server),
        apiKey: 'test-key',
        messages: const [AiPromptMessage('user', 'hello')],
        cancelToken: AiCancelToken(),
        onDelta: (_) {},
      ),
      throwsA(isA<AiApiException>().having(
          (e) => e.statusCode, 'status', 307)),
    );
  });
  test('a stalled server produces a timeout without leaving a live request', () async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    server.listen((request) async {
      await utf8.decoder.bind(request).join();
      await Future<void>.delayed(const Duration(milliseconds: 500));
      try {
        request.response.write('{"choices":[{"message":{"content":"late"}}]}');
        await request.response.close();
      } catch (_) {
        // Request has timed out and its client connection is closed.
      }
    });
    final client = OpenAiCompatibleClient(
      allowLoopbackHttpForTests: true,
      testTimeoutOverride: const Duration(milliseconds: 90),
    );
    await expectLater(
      client.testConnection(
        settings: _settings(server),
        apiKey: 'test-key',
        cancelToken: AiCancelToken(),
      ),
      throwsA(isA<AiApiException>().having(
          (e) => e.kind, 'kind', AiApiErrorKind.timeout)),
    );
  });

}
