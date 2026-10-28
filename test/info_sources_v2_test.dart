import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:omniflow/src/security/credential_store.dart';
import 'package:omniflow/src/info_sources/info_hub_repository.dart';
import 'package:omniflow/src/info_sources/info_models.dart';
import 'package:omniflow/src/info_sources/metric_extractor.dart';
import 'package:omniflow/src/info_sources/restricted_http_client.dart';
import 'package:omniflow/src/info_sources/source_refresh_controller.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';

class MemoryCredentials implements CredentialStore {
  final Map<String, (String, CredentialSecret)> values = {};
  int _serial = 0;

  @override
  Future<String> save({
    required Uri origin,
    required CredentialKind kind,
    required String secret,
    String headerName = 'X-API-Key',
  }) async {
    final ref = 'cred_${(++_serial).toString().padLeft(32, 'a')}';
    values[ref] = (credentialOrigin(origin), CredentialSecret(
      kind: kind, secret: secret, headerName: headerName,
    ));
    return ref;
  }

  @override
  Future<CredentialSecret?> resolve({
    required String ref, required Uri origin,
  }) async {
    final result = values[ref];
    return result?.$1 == credentialOrigin(origin) ? result?.$2 : null;
  }

  @override
  Future<void> delete(String ref) async {
    values.remove(ref);
  }
}

/// Deterministically pauses a queued snapshot write after the HTTP reply
/// and before its last configuration-generation check.
class PausedSnapshotRepository extends InfoHubRepository {
  final entered = Completer<void>();
  final release = Completer<void>();
  bool pauseNextSnapshotRead = false;

  @override
  Future<Map<String, InfoSourceSnapshot>> loadSnapshots() async {
    if (pauseNextSnapshotRead) {
      pauseNextSnapshotRead = false;
      entered.complete();
      await release.future;
    }
    return super.loadSnapshots();
  }
}

InfoSource sampleSource({
  String id = 'public-api',
  String url = 'https://api.example.org/v1/status',
  String method = 'GET',
  String jsonBody = '',
  String authRef = '',
  int version = 1,
}) => InfoSource(
  id: id, name: '公开测试 API',
  type: InfoSourceType.httpJson,
  url: url, method: method, jsonBody: jsonBody,
  authRef: authRef, version: version,
  metrics: const [
    InfoMetric(id: 'remaining', name: '剩余', type: InfoMetricType.number,
        path: r'$.data.remaining'),
    InfoMetric(id: 'total', name: '总量', type: InfoMetricType.number,
        path: r'$.data.total'),
  ],
);

InfoCardLink sampleCard(String sourceId) => InfoCardLink(
  id: 'card-1', title: '余量',
  kind: InfoCardView.progress, sourceId: sourceId,
  metricIds: const ['remaining', 'total'],
);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
  });

  test('migrates V1 non-destructively, idempotently and preserves read/cache keys', () async {
    final legacy = [
      const InfoCardConfig(id: 'first', kind: InfoCardKind.feed,
          title: '新闻', folder: '每日', endpoint: 'https://example.org/rss'),
      const InfoCardConfig(id: 'second', kind: InfoCardKind.quota,
          title: '额度', manualRemaining: '25', manualTotal: '40'),
      const InfoCardConfig(id: 'third', kind: InfoCardKind.note,
          title: '笔记', note: '请保持原样'),
    ];
    final raw = jsonEncode(legacy.map((c) => c.toJson()).toList());
    SharedPreferences.setMockInitialValues({
      'omniflow_info_cards_v1': raw,
      'omniflow_info_cards_cache_v1': '{"test": "old"}',
      'omniflow_rss_read_v1': '{"first":["read-1"]}',
    });
    final repo = InfoHubRepository();
    final first = await repo.load();
    final second = await InfoHubRepository().load();
    expect(first.sources.length, 3);
    expect(first.cards.map((c) => c.legacyKind).toList(),
        ['feed', 'quota', 'note']);
    expect(first.cards.first.id, second.cards.first.id);
    expect(first.legacyFingerprint, second.legacyFingerprint);
    final prefs = await SharedPreferences.getInstance();
    expect(prefs.getString('omniflow_info_cards_v1'), raw);
    expect(prefs.getString('omniflow_info_cards_cache_v1'), '{"test": "old"}');
    expect(prefs.getString('omniflow_rss_read_v1'), '{"first":["read-1"]}');
    expect(jsonDecode(prefs.getString(InfoHubRepository.configKey)!)['schemaVersion'], 2);
  });

  test('legacy updates reproject without deleting existing API sources and cards', () async {
    final legacy = InfoCardRepository();
    await legacy.save([const InfoCardConfig(
        id: 'rss', kind: InfoCardKind.feed,
        title: '订阅', endpoint: 'https://example.org/feed')]);
    final repo = InfoHubRepository();
    await repo.load();
    final source = sampleSource();
    await repo.saveCustom(
        sources: [source], cards: [sampleCard(source.id)]);
    await legacy.save([
      const InfoCardConfig(id: 'rss', kind: InfoCardKind.feed,
          title: '新标题', endpoint: 'https://example.org/feed'),
      const InfoCardConfig(id: 'manual', kind: InfoCardKind.quota,
          title: '手动余额', manualRemaining: '10'),
    ]);
    final updated = await InfoHubRepository().load();
    expect(updated.sources.where((s) => s.type == InfoSourceType.httpJson).length, 1);
    expect(updated.cards.where((c) => c.kind == InfoCardView.legacy).length, 2);
    expect(updated.cards.where((c) => c.kind == InfoCardView.progress).length, 1);
    // New v1 cards append without moving an existing API card.
    expect(updated.cards.map((c) => c.kind == InfoCardView.legacy
        ? c.legacyKind : c.id).toList(), ['feed', 'card-1', 'quota']);
  });

  test('failed v2 parsing leaves original configuration intact', () async {
    const raw = '[{"id":"v1","kind":"note","title":"保留"}]';
    SharedPreferences.setMockInitialValues({
      'omniflow_info_cards_v1': raw,
      InfoHubRepository.configKey: '{"schemaVersion":2,"sources":false}',
    });
    await expectLater(InfoHubRepository().load(), throwsFormatException);
    final prefs = await SharedPreferences.getInstance();
    expect(prefs.getString('omniflow_info_cards_v1'), raw);
    expect(prefs.getString(InfoHubRepository.configKey),
        '{"schemaVersion":2,"sources":false}');
  });

  test('JSONPath accepts dotted legacy indexes and restricted bracket indexes', () {
    final json = {'data': {'items': [
      {'balance': 15, 'title': '首条'},
    ]}};
    expect(readMetricPath(json, r'$.data.items[0].balance'), 15);
    expect(readMetricPath(json, 'data.items.0.title'), '首条');
    expect(readMetricPath(json, r'$.data.items[99].title'), isNull);
    expect(() => readMetricPath(json, r'$.data..items'), throwsFormatException);
    expect(() => readMetricPath(json, r'$.data.items[?(@.x)]'),
        throwsFormatException);
  });

  test('strict numeric, percentages, unit conversion, localizable times and list', () {
    final source = InfoSource(id: 's', name: 'test',
      type: InfoSourceType.httpJson, url: 'https://example.org/test',
      metrics: const [
        InfoMetric(id: 'mb', name: 'MB', type: InfoMetricType.number,
            path: r'$.b.bytes', factor: 0.001),
        InfoMetric(id: 'pct', name: 'P', type: InfoMetricType.percentage,
            path: r'$.b.remaining', operator: 'ratio',
            otherPath: r'$.b.total'),
        InfoMetric(id: 'unused', name: 'U', type: InfoMetricType.percentage,
            path: r'$.b.used', operator: 'invert'),
        InfoMetric(id: 'time', name: 'T', type: InfoMetricType.datetime,
            path: r'$.b.resetsAt', operator: 'seconds'),
        InfoMetric(id: 'txt', name: '说明', type: InfoMetricType.text,
            path: r'$.b.label'),
        InfoMetric(id: 'items', name: '列表', type: InfoMetricType.list,
            path: r'$.b.items', itemTitlePath: 'title', itemUrlPath: 'url'),
      ]);
    final result = extractSourceMetrics(source, {
      'b': {'bytes': 5000, 'remaining': 25, 'total': 100, 'used': 30,
        'resetsAt': 1793000000, 'label': '套餐剩余', 'items': [
          {'title':'条目','url':'https://example.org/1'},
          {'title':'不安全','url':'javascript:alert(1)'},
        ]},
    });
    expect(result['mb'], 5);
    expect(result['pct'], 25);
    expect(result['unused'], 70);
    expect(result['time'], isA<String>());
    expect(result['txt'], '套餐剩余');
    final items = result['items'] as List;
    expect(items.length, 2);
    expect((items.last as Map)['url'], isNull);
    expect(() => extractSourceMetrics(source, {'b':{'remaining':25,'total':0}}),
        throwsFormatException);
  });

  test('invalid conversion rejects zero denominator, NaN and percentages out of range', () {
    final source = InfoSource(id:'s',name:'s',type:InfoSourceType.httpJson,
      url:'https://example.org',
      metrics: const [InfoMetric(id:'p',name:'p',
          type:InfoMetricType.percentage,path:r'$.p',
          operator:'ratio',otherPath:r'$.t')]);
    expect(() => extractSourceMetrics(source, {'p': 1, 't': 0}),
        throwsFormatException);
    expect(() => extractSourceMetrics(source, {'p': 200, 't': 100}),
        throwsFormatException);
    expect(() => extractSourceMetrics(source, {'p': 'NaN', 't': 10}),
        throwsFormatException);
  });

  test('public request model rejects plaintext auth, URL keys and unsafe headers', () {
    expect(() => sampleSource(url:'http://example.org').validate(), throwsFormatException);
    expect(() => sampleSource(url:'https://example.org/?api_key=abc').validate(),
        throwsFormatException);
    expect(() => sampleSource(url:'https://example.org:8443').validate(),
        throwsFormatException);
    expect(() => sampleSource(method:'POST',
      jsonBody:'{"access_token":"secret"}').validate(), throwsFormatException);
    final source = sampleSource();
    expect(() => source.copyWith(refreshMinutes: 7).validate(),
        throwsFormatException);
    expect(() => source.copyWith(headers:{'Authorization':'bearer secret'})
        .validate(), throwsFormatException);
    expect(() => source.copyWith(headers:{'Cookie':'abc'})
        .validate(), throwsFormatException);
    expect(() => source.copyWith(headers:{'Host':'internal'})
        .validate(), throwsFormatException);
  });

  test('address blacklist includes DNS-rebinding and IPv6 translation/tunnels', () {
    for (final address in [
      '10.0.0.1', '127.0.0.1', '169.254.169.254',
      '192.168.1.2', '172.16.0.1', '100.64.0.1',
      '192.0.2.11', '203.0.113.10', '224.0.0.1',
      '::1', 'fc00::1', 'fe80::1', '2001:db8::1',
      '2002:c000:0201::1', '64:ff9b::c0a8:0101',
    ]) {
      expect(blockedInfoSourceAddress(InternetAddress(address)), isTrue,
          reason: address);
    }
    expect(blockedInfoSourceAddress(InternetAddress('1.1.1.1')), isFalse);
    expect(blockedInfoSourceAddress(
        InternetAddress('2606:4700:4700::1111')), isFalse);
  });

  test('GET/POST, bearer and header key inject only secure credential values', () async {
    final credential = MemoryCredentials();
    final ref = await credential.save(
        origin: Uri.parse('https://api.example.org'),
        kind: CredentialKind.bearer, secret: 'opaque-test-token');
    final s = sampleSource(method:'POST',
        jsonBody:'{"usage":true}', authRef:ref);
    var count = 0;
    final client = RestrictedHttpClient(
      lookup: (_) async => [InternetAddress('1.1.1.1')],
      exchange: (source, uri, pin, headers) async {
        count++;
        expect(source.method, 'POST');
        expect(source.jsonBody, '{"usage":true}');
        expect(headers['Authorization'], 'Bearer opaque-test-token');
        expect(headers['Content-Type'], 'application/json');
        expect(pin.address, '1.1.1.1');
        return const RestrictedReply(statusCode:200,
          contentType:'application/json; charset=utf-8',
          body:'{"data":{"remaining":5,"total":10}}');
      },
    );
    final result = await client.getJson(s, credential);
    expect((result as Map)['data']['remaining'], 5);
    expect(count, 1);
    expect(jsonEncode(s.toJson()), isNot(contains('opaque-test-token')));
    final ref2 = await credential.save(
        origin:Uri.parse('https://api.example.org'),
        kind:CredentialKind.headerKey,secret:'header-token',
        headerName:'X-API-Key');
    final res = await RestrictedHttpClient(
      lookup: (_) async => [InternetAddress('8.8.8.8')],
      exchange: (source, uri, pin, headers) async {
        expect(headers['X-API-Key'], 'header-token');
        expect(headers.containsKey('Authorization'), isFalse);
        return const RestrictedReply(statusCode:200,
            contentType:'application/json',body:'{"ok":true}');
      },
    ).getJson(sampleSource(authRef:ref2), credential);
    expect((res as Map)['ok'], isTrue);
    expect(await credential.resolve(ref:ref2,
        origin:Uri.parse('https://different.example.org')), isNull);
  });

  test('SSRF check blocks every unsafe DNS answer before transport and credential', () async {
    var touched = false;
    final client = RestrictedHttpClient(
      lookup: (_) async => [
        InternetAddress('1.1.1.1'), InternetAddress('192.168.1.1')],
      exchange: (s, uri, pin, headers) async {
        touched = true;
        return const RestrictedReply(
            statusCode:200,contentType:'application/json',body:'{}');
      },
    );
    await expectLater(client.getJson(sampleSource(), MemoryCredentials()),
      throwsA(isA<SourceRequestException>().having(
        (e) => e.reason, 'reason', SourceFailure.blockedAddress)));
    expect(touched, isFalse);
  });

  test('redirect, HTTP status, content-type and response cap return typed errors', () async {
    Future<SourceFailure> fail(RestrictedReply reply) async {
      try {
        await RestrictedHttpClient(
          lookup: (_) async => [InternetAddress('8.8.8.8')],
          exchange: (_, __, ___, ____) async => reply,
        ).getJson(sampleSource(), MemoryCredentials());
      } on SourceRequestException catch (e) {
        return e.reason;
      }
      throw StateError('expected failure');
    }
    expect(await fail(const RestrictedReply(
        statusCode:302,contentType:'text/plain',body:'redirect')),
        SourceFailure.redirect);
    expect(await fail(const RestrictedReply(
        statusCode:401,contentType:'application/json',body:'{}')),
        SourceFailure.authentication);
    expect(await fail(const RestrictedReply(
        statusCode:403,contentType:'application/json',body:'{}')),
        SourceFailure.forbidden);
    expect(await fail(const RestrictedReply(
        statusCode:429,contentType:'application/json',body:'{}')),
        SourceFailure.rateLimited);
    expect(await fail(const RestrictedReply(
        statusCode:503,contentType:'application/json',body:'{}')),
        SourceFailure.server);
    expect(await fail(const RestrictedReply(
        statusCode:200,contentType:'text/html',body:'<html/>')),
        SourceFailure.contentType);
    expect(await fail(RestrictedReply(
        statusCode:200,contentType:'application/json',
        body:List.filled(135000, 'x').join())),
        SourceFailure.tooLarge);
    expect(await fail(const RestrictedReply(
        statusCode:200,contentType:'application/json',body:'oops')),
        SourceFailure.invalidJson);
  });

  test('refresh single-flight, persisted snapshots and stale preservation', () async {
    final source = sampleSource();
    final card = sampleCard(source.id);
    final repo = InfoHubRepository();
    await repo.saveCustom(sources:[source],cards:[card]);
    final pending = Completer<RestrictedReply>();
    var calls = 0;
    final controller = SourceRefreshController(
      repository:repo, credentials:MemoryCredentials(),
      client:RestrictedHttpClient(
        lookup: (_) async => [InternetAddress('1.1.1.1')],
        exchange: (_, __, ___, ____) {
          calls++;
          return pending.future;
        },
      ),
    );
    final a = controller.refresh(source);
    final b = controller.refresh(source);
    expect(identical(a, b), isTrue);
    pending.complete(const RestrictedReply(statusCode:200,
      contentType:'application/json',
      body:'{"data":{"remaining":3,"total":8}}'));
    final first = await a;
    expect(calls, 1);
    expect(first.status, 'ready');
    expect(first.values['remaining'], 3);
    expect((await InfoHubRepository().loadSnapshots())[source.id]!.values['total'],8);
    final broken = SourceRefreshController(
      repository:repo, credentials:MemoryCredentials(),
      client:RestrictedHttpClient(
        lookup: (_) async => [InternetAddress('1.1.1.1')],
        exchange: (_, __, ___, ____) async => const RestrictedReply(
          statusCode:500,contentType:'application/json',body:'{}'),
      ),
    );
    final stale = await broken.refresh(source);
    expect(stale.status, 'stale');
    expect(stale.values['remaining'], 3);
    expect(stale.errorCode, 'server');
    // The persisted snapshot contract stores epoch milliseconds, not the
    // sub-millisecond clock precision of the original in-memory response.
    expect((await repo.loadSnapshots())[source.id]!.fetchedAt.millisecondsSinceEpoch,
        first.fetchedAt.millisecondsSinceEpoch);
  });

  test('old in-flight refresh cannot overwrite a changed source', () async {
    final repo = InfoHubRepository();
    final first = sampleSource();
    await repo.saveCustom(sources:[first],cards:[sampleCard(first.id)]);
    final pending = Completer<RestrictedReply>();
    final controller = SourceRefreshController(
      repository:repo, credentials:MemoryCredentials(),
      client:RestrictedHttpClient(
        lookup: (_) async => [InternetAddress('8.8.8.8')],
        exchange: (_, __, ___, ____) => pending.future,
      ),
    );
    final refresh = controller.refresh(first);
    await repo.saveCustom(
      sources:[first.copyWith(url:'https://api.example.org/new',version:2)],
      cards:[sampleCard(first.id)],
    );
    pending.complete(const RestrictedReply(statusCode:200,
        contentType:'application/json',body:'{"data":{"remaining":1,"total":10}}'));
    await refresh;
    expect((await repo.loadSnapshots()).containsKey(first.id), isFalse);
  });
  test('auth-like metric fields are never copied into snapshots or previews', () {
    final malicious = InfoSource(
      id: 's', name: 'source', type: InfoSourceType.httpJson,
      url: 'https://example.org/data',
      metrics: const [
        InfoMetric(id:'raw',name:'Raw',type:InfoMetricType.text,
            path: r'$.access_token'),
      ],
    );
    expect(() => malicious.validate(), throwsFormatException);
    final safe = InfoSource(id:'safe',name:'safe',type:InfoSourceType.httpJson,
      url:'https://example.org/data',
      metrics: const [
        InfoMetric(id:'total_tokens',name:'总次数',
            type:InfoMetricType.number,path:r'$.data.total_tokens'),
      ]);
    expect(extractSourceMetrics(safe, {
      'data': {'total_tokens': 5000, 'access_token': 'a-secret'},
    })['total_tokens'], 5000);
    final tokenText = safe.copyWith(metrics: const [
      InfoMetric(id:'text',name:'文本',type:InfoMetricType.text,
          path:r'$.data.message'),
    ]);
    expect(() => extractSourceMetrics(tokenText, {
      'data': {'message':'Bearer abcdefghijklmnop'},
    }), throwsFormatException);
  });

  test('new source version refresh is not blocked by older in-flight UI state', () {
    final first = sampleSource();
    final edited = first.copyWith(
      url: 'https://api.example.org/next',
      version: 2,
    );
    final tracker = SourceRefreshBusyTracker();
    expect(tracker.begin(first), isTrue);
    expect(tracker.begin(first), isFalse); // same version single-flight
    expect(tracker.begin(edited), isTrue); // changed version can proceed
    expect(tracker.finish(first), isFalse); // old completion must not clear new
    expect(tracker.isBusy(edited.id), isTrue);
    expect(tracker.finish(edited), isTrue);
    expect(tracker.isBusy(edited.id), isFalse);
  });

  test('source generation invalidation does not reuse old account state', () async {
    final old = InfoSourceSnapshot(
      sourceId: 'public-api',
      sourceVersion: 1,
      fetchedAt: DateTime.utc(2026, 10, 26),
      values: const {'remaining': 98, 'total': 100},
    );
    final invalidated = old.invalidateForVersion(2);
    expect(invalidated.sourceVersion, 2);
    expect(invalidated.values, isEmpty);
    expect(invalidated.fetchedAt.millisecondsSinceEpoch, 0);
    expect(invalidated.status, 'stale');
    expect(invalidated.errorCode, 'configChanged');
    final restored = InfoSourceSnapshot.fromJson(invalidated.toJson());
    expect(restored.values, isEmpty);
    expect(restored.sourceVersion, 2);

    final repo = InfoHubRepository();
    final first = sampleSource();
    await repo.saveCustom(sources: [first], cards: [sampleCard(first.id)]);
    await repo.saveSnapshots({first.id: old});
    final replacement = first.copyWith(
      url: 'https://api.example.org/v2/usage',
      version: 2,
    );
    await repo.saveCustom(sources: [replacement], cards: [sampleCard(first.id)]);
    final controller = SourceRefreshController(
      repository: repo,
      credentials: MemoryCredentials(),
      client: RestrictedHttpClient(
        lookup: (_) async => [InternetAddress('1.1.1.1')],
        exchange: (_, __, ___, ____) async => const RestrictedReply(
          statusCode: 401,
          contentType: 'application/json',
          body: '{}',
        ),
      ),
    );
    final failed = await controller.refresh(replacement);
    expect(failed.status, 'stale');
    expect(failed.sourceVersion, 2);
    expect(failed.values, isEmpty);
    expect(failed.fetchedAt.millisecondsSinceEpoch, 0);
    final persisted = (await repo.loadSnapshots())[first.id]!;
    expect(persisted.values, isEmpty);
    expect(persisted.sourceVersion, 2);
  });

  test('superseded source cannot persist after queued snapshot read', () async {
    final repo = PausedSnapshotRepository();
    final first = sampleSource();
    await repo.saveCustom(sources: [first], cards: [sampleCard(first.id)]);
    final controller = SourceRefreshController(
      repository: repo,
      credentials: MemoryCredentials(),
      client: RestrictedHttpClient(
        lookup: (_) async => [InternetAddress('1.1.1.1')],
        exchange: (_, __, ___, ____) async => const RestrictedReply(
          statusCode: 200,
          contentType: 'application/json',
          body: '{"data":{"remaining":5,"total":10}}',
        ),
      ),
    );
    repo.pauseNextSnapshotRead = true;
    final pending = controller.refresh(first);
    await repo.entered.future.timeout(const Duration(seconds: 5));
    await repo.saveCustom(
      sources: [first.copyWith(
        url: 'https://api.example.org/v2/usage',
        version: 2,
      )],
      cards: [sampleCard(first.id)],
    );
    repo.release.complete();
    await pending;
    expect((await repo.loadSnapshots()).containsKey(first.id), isFalse);
  });

  test('rate limit retry metadata survives a snapshot round-trip', () async {
    final retry = DateTime.utc(2026, 10, 27, 4, 5);
    final snapshot = InfoSourceSnapshot(
      sourceId:'s', sourceVersion:4,
      fetchedAt:DateTime.utc(2026,10,27), values: const {'remain':5},
    ).stale('rateLimited',retryAt:retry);
    final restored = InfoSourceSnapshot.fromJson(snapshot.toJson());
    expect(restored.status, 'stale');
    expect(restored.sourceVersion, 4);
    expect(restored.values['remain'], 5);
    // Local/UTC presentation must preserve the same retry instant.
    expect(restored.nextRetryAt!.isAtSameMomentAs(retry), isTrue);
    final response = const RestrictedReply(
      statusCode:429,contentType:'application/json',
      body:'{}',retryAfterSeconds:120);
    await expectLater(
      RestrictedHttpClient(
        lookup: (_) async => [InternetAddress('1.1.1.1')],
        exchange: (_, __, ___, ____) async => response,
      ).getJson(sampleSource(), MemoryCredentials()),
      throwsA(isA<SourceRequestException>().having(
        (e) => e.retryAfterSeconds, 'retry', 120)),
    );
  });


  test('mixed ordering survives legacy reprojection and API editor saves', () async {
    final legacy = InfoCardRepository();
    await legacy.save([
      const InfoCardConfig(id: 'rss', kind: InfoCardKind.feed,
          title: '订阅', endpoint: 'https://example.org/rss'),
      const InfoCardConfig(id: 'memo', kind: InfoCardKind.note,
          title: '便笺', note: 'old'),
    ]);
    final repo = InfoHubRepository();
    final source = sampleSource();
    await repo.saveCustom(sources: [source], cards: [sampleCard(source.id)]);
    final rssId = InfoHubRepository.legacyCardId('rss', 0);
    final memoId = InfoHubRepository.legacyCardId('memo', 1);
    await repo.reorderCards(['card-1', memoId, rssId]);
    expect((await repo.load()).cards.map((c) => c.id).toList(),
        ['card-1', memoId, rssId]);

    // Old editor/OPML changes still write only V1, and re-projection updates
    // content without resetting the mixed V2 order or read-state keys.
    await legacy.save([
      const InfoCardConfig(id: 'rss', kind: InfoCardKind.feed,
          title: '订阅', endpoint: 'https://example.org/rss'),
      const InfoCardConfig(id: 'memo', kind: InfoCardKind.note,
          title: '新便笺', note: 'kept'),
      const InfoCardConfig(id: 'new', kind: InfoCardKind.note, title: '新卡'),
    ]);
    final newId = InfoHubRepository.legacyCardId('new', 2);
    final reprojected = await repo.load();
    expect(reprojected.cards.map((c) => c.id).toList(),
        ['card-1', memoId, rssId, newId]);
    expect(reprojected.cards[1].title, '新便笺');

    await repo.saveCustom(sources: [source], cards: [sampleCard(source.id)]);
    expect((await repo.load()).cards.map((c) => c.id).toList(),
        ['card-1', memoId, rssId, newId]);
    final prefs = await SharedPreferences.getInstance();
    final rawV1 = prefs.getString('omniflow_info_cards_v1')!;
    expect(rawV1, contains('kept'));
    expect(rawV1, isNot(contains('card-1')));
  });

  test('reorder rejects missing, duplicate and obsolete IDs without data loss',
      () async {
    final repo = InfoHubRepository();
    final source = sampleSource();
    await repo.saveCustom(sources: [source], cards: [sampleCard(source.id)]);
    final original = (await repo.load()).toJson();
    await expectLater(repo.reorderCards([]), throwsFormatException);
    await expectLater(
        repo.reorderCards(['card-1', 'card-1']), throwsFormatException);
    await expectLater(repo.reorderCards(['missing']), throwsFormatException);
    expect((await repo.load()).toJson(), original);
  });

  test('full V1 capacity can coexist with API cards in the unified list',
      () async {
    final legacy = InfoCardRepository();
    await legacy.save([
      for (var i = 0; i < InfoCardRepository.maxCards; i++)
        InfoCardConfig(id: 'old-' + i.toString(),
            kind: InfoCardKind.note, title: '旧卡 ' + i.toString()),
    ]);
    final repo = InfoHubRepository();
    final source = sampleSource();
    await repo.saveCustom(sources: [source], cards: [
      for (var i = 0; i < 12; i++)
        InfoCardLink(id: 'api-' + i.toString(), title: 'API ' + i.toString(),
          kind: InfoCardView.number, sourceId: source.id,
          metricIds: const ['remaining']),
    ]);
    final saved = await repo.load();
    expect(saved.cards.length, 24);
    expect(saved.cards.where((c) => c.kind == InfoCardView.legacy).length, 12);
    expect(saved.cards.where((c) => c.kind != InfoCardView.legacy).length, 12);
    expect((await legacy.load()).length, InfoCardRepository.maxCards);
  });

}
