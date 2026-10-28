import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/info_sources/info_hub_repository.dart';
import 'package:omniflow/src/info_sources/info_models.dart';
import 'package:omniflow/src/info_sources/portable_info_codec.dart';
import 'package:omniflow/src/info_sources/portable_info_projections.dart';
import 'package:omniflow/src/services/feed_reader_repository.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';
import 'package:omniflow/src/services/rss_portable_codec.dart';

InfoSource apiSource({int version = 7}) => InfoSource(
  id: 'api-1',
  name: '公开 API',
  type: InfoSourceType.httpJson,
  url: 'https://api.example.org/v1/usage?filter=do-not-export-query',
  method: 'POST',
  headers: const {'Accept': 'application/json',
    'x-client-id': 'private-header-marker'},
  jsonBody: '{"query":"private-body-marker"}',
  authRef: 'cred_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
  version: version,
  refreshMinutes: 15,
  metrics: const [
    InfoMetric(
      id: 'remaining', name: '剩余',
      type: InfoMetricType.number, path: r'$.data.remaining',
    ),
  ],
);

InfoCardLink apiCard() => const InfoCardLink(
  id: 'api-card-1', title: '账户用量', kind: InfoCardView.number,
  sourceId: 'api-1', metricIds: ['remaining'], unit: '次',
);

InfoHubData mixedData() => InfoHubData(
  legacyFingerprint: '0123abcd',
  sources: [
    const InfoSource(
      id: 'legacy-source', name: '旧订阅',
      type: InfoSourceType.legacy,
      url: 'https://feeds.example.org/rss',
      metrics: [
        InfoMetric(id: 'legacy-items', name: '条目',
          type: InfoMetricType.list, path: 'items'),
      ],
    ),
    apiSource(),
  ],
  cards: [
    apiCard(),
    const InfoCardLink(
      id: 'legacy-card', title: '旧新闻', kind: InfoCardView.legacy,
      sourceId: 'legacy-source', metricIds: ['legacy-items'],
      legacyKind: 'feed',
    ),
  ],
);

void main() {
  group('S05I Info portable codec', () {
    test('mixed order, original IDs, source generation and metric paths survive',
        () {
      final value = PortableInfoConfig.fromRuntime(mixedData());
      final result = PortableInfoConfig.decode(value.encode());
      expect(result.cards.map((card) => card.id),
          ['api-card-1', 'legacy-card']);
      expect(result.sources.map((source) => source.id),
          ['legacy-source', 'api-1']);
      expect(result.sources.last.version, 7);
      expect(result.sources.last.refreshMinutes, 15);
      expect(result.sources.last.metrics.single.path, r'$.data.remaining');
      expect(result.legacyFingerprint, '0123abcd');
      expect(result.sources.first.connectionState, 'legacy_projection');
      expect(result.sources.last.connectionState, 'unbound');
    });

    test('sensitive configuration is not serialized and cannot be activated',
        () {
      final encoded = PortableInfoConfig.fromRuntime(mixedData()).encode();
      for (final secret in [
        'cred_aaaaaaaa', 'private-header-marker', 'private-body-marker',
        'do-not-export-query', 'authRef', 'jsonBody', 'headers',
        'values', 'lastSuccess',
      ]) {
        expect(encoded, isNot(contains(secret)), reason: secret);
      }
      final restored = PortableInfoConfig.decode(encoded);
      expect(restored.sources.last.endpoint,
          'https://api.example.org/v1/usage');
      expect(restored.sources.last.endpointDisposition, 'query_removed');
      expect(() => restored.sources.last.asUnboundSource().validate(),
          throwsFormatException);
    });

    test('unknown fields cannot conceal credential refs or HTTP caches', () {
      final raw = jsonDecode(PortableInfoConfig.fromRuntime(
          mixedData()).encode()) as Map<String, dynamic>;
      raw['cache'] = {'Authorization': 'Bearer private'};
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
      raw.remove('cache');
      (raw['sources'] as List).last['authRef'] = 'cred_aaaaaaaa';
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
      (raw['sources'] as List).last.remove('authRef');
      (raw['sources'] as List).last['headers'] =
          {'Cookie': 'session=private'};
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
    });

    test('invalid paths and duplicate source IDs are rejected', () {
      final raw = jsonDecode(PortableInfoConfig.fromRuntime(
          mixedData()).encode()) as Map<String, dynamic>;
      final api = (raw['sources'] as List).last as Map<String, dynamic>;
      (api['metrics'] as List).first['path'] = r'$..data[?(@.private)]';
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
      (api['metrics'] as List).first['path'] = r'$.data.remaining';
      api['id'] = 'legacy-source';
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
    });

    test('import refuses coercion that could corrupt config values', () {
      final raw = jsonDecode(PortableInfoConfig.fromRuntime(
          mixedData()).encode()) as Map<String, dynamic>;
      final source = (raw['sources'] as List).last as Map<String, dynamic>;
      final metric = (source['metrics'] as List).first as Map<String, dynamic>;
      metric['factor'] = '1';
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
      metric['factor'] = 1.0;
      final card = (raw['cards'] as List).first as Map<String, dynamic>;
      card['metricIds'] = [9];
      expect(() => PortableInfoConfig.decode(jsonEncode(raw)),
          throwsFormatException);
    });

    test('credential-like metric labels and signed URL paths are excluded', () {
      final unsafe = InfoHubData(
        legacyFingerprint: '',
        sources: [
          InfoSource(
            id: 'x', name: 'Safe', type: InfoSourceType.httpJson,
            url: 'https://api.example.org/usage',
            metrics: const [
              InfoMetric(id: 'm', name: 'Authorization: Bearer abcdefghijk',
                type: InfoMetricType.number, path: r'$.value'),
            ],
          ),
        ],
        cards: const [
          InfoCardLink(
            id: 'c', title: 'Usage', kind: InfoCardView.number,
            sourceId: 'x', metricIds: ['m'],
          ),
        ],
      );
      expect(() => PortableInfoConfig.fromRuntime(unsafe),
          throwsFormatException);
      final signed = InfoHubData(
        legacyFingerprint: '',
        sources: [
          InfoSource(
            id: 'x', name: 'Safe', type: InfoSourceType.httpJson,
            url: 'https://api.example.org/token/long-secret',
            metrics: const [
              InfoMetric(id: 'm', name: 'Remaining',
                type: InfoMetricType.number, path: r'$.value'),
            ],
          ),
        ],
        cards: unsafe.cards,
      );
      final candidate = PortableInfoConfig.fromRuntime(signed);
      expect(candidate.sources.single.endpoint, isNull);
      expect(candidate.sources.single.endpointDisposition, 'omitted');
      expect(PortableInfoConfig.decode(candidate.encode())
          .sources.single.connectionState, 'unbound');
    });

    test('token-like IDs are not serialized in public Info/RSS manifests', () {
      const sensitiveId = 'ghp_abcdefghijklmnopqrstuvwxyz123456';
      final hub = InfoHubData(
        legacyFingerprint: '',
        sources: [
          InfoSource(
            id: sensitiveId, name: 'Public',
            type: InfoSourceType.httpJson,
            url: 'https://api.example.org/data',
          ),
        ],
        cards: const [],
      );
      expect(() => PortableInfoConfig.fromRuntime(hub),
          throwsFormatException);
      expect(() => RssPortableOpmlCodec.encode(const [
        PortableRssSubscription(id: sensitiveId, title: 'Feed',
          endpoint: 'https://rss.example.org/feed'),
      ]), throwsFormatException);
      expect(() => RssPortableReadState.fromLegacy({
        sensitiveId: <String>{},
      }), throwsFormatException);
    });

    test('source and card capacities are enforced separately 12 + 12', () {
      final sources = <InfoSource>[];
      final cards = <InfoCardLink>[];
      for (var i = 0; i < 12; i++) {
        sources.add(InfoSource(
          id: 'legacy-$i', name: '旧源',
          type: InfoSourceType.legacy,
        ));
        sources.add(InfoSource(
          id: 'api-$i', name: '公共来源',
          type: InfoSourceType.httpJson,
          url: 'https://api.example.org/$i',
          metrics: const [
            InfoMetric(id: 'n', name: 'N',
                type: InfoMetricType.number, path: r'$.n'),
          ],
        ));
        cards.add(InfoCardLink(
          id: 'legacy-card-$i', title: '旧卡',
          kind: InfoCardView.legacy, sourceId: 'legacy-$i',
        ));
        cards.add(InfoCardLink(
          id: 'api-card-$i', title: '新卡',
          kind: InfoCardView.number, sourceId: 'api-$i',
          metricIds: const ['n'],
        ));
      }
      final valid = InfoHubData(
        sources: sources, cards: cards, legacyFingerprint: '',
      );
      expect(PortableInfoConfig.fromRuntime(valid).cards.length, 24);
      expect(() => InfoHubData(
        sources: sources, cards: [...cards, apiCard()],
        legacyFingerprint: '',
      ).validate(), throwsFormatException);
    });

    test('no stale or wrong generation cache is promoted to complete', () {
      final source = apiSource();
      final now = DateTime.utc(2026, 10, 27, 10);
      final older = InfoSourceSnapshot(
        sourceId: source.id,
        sourceVersion: 6,
        fetchedAt: now,
        values: const {'remaining': 999},
      );
      var task = projectInfoRefreshTask(
        source: source, snapshot: older, running: false, now: now,
      );
      expect(task.state, PortableInfoRefreshState.stale);
      expect(task.lastSuccess, isNull);

      final lastGood = InfoSourceSnapshot(
        sourceId: source.id, sourceVersion: 7,
        fetchedAt: now.subtract(const Duration(minutes: 4)),
        values: const {'remaining': 5},
      );
      task = projectInfoRefreshTask(
        source: source, snapshot: lastGood.stale('network'),
        running: false, now: now,
      );
      expect(task.state, PortableInfoRefreshState.stale);
      expect(task.lastSuccess, lastGood.fetchedAt);
      expect(task.errorCode, 'network');
      expect(projectInfoRefreshTask(
        source: source, snapshot: lastGood, running: true, now: now,
      ).state, PortableInfoRefreshState.running);
      expect(projectInfoRefreshTask(
        source: source, snapshot: lastGood, running: false, now: now,
      ).state, PortableInfoRefreshState.complete);
      expect(projectInfoRefreshTask(
        source: source, snapshot: lastGood,
        running: false, now: now.add(const Duration(minutes: 20)),
      ).state, PortableInfoRefreshState.stale);
    });

    test('Home deletion/revocation/unbound states hide cached metric', () {
      final now = DateTime.utc(2026, 10, 27, 10);
      final config = InfoHubData(
        sources: [apiSource()],
        cards: [apiCard()],
        legacyFingerprint: '',
      );
      final snapshot = InfoSourceSnapshot(
        sourceId: 'api-1', sourceVersion: 7,
        fetchedAt: now, values: const {'remaining': 20},
      );
      final cached = {'api-1': snapshot};
      final ready = projectPortableInfoHome(
          config: config, snapshots: cached, now: now).single;
      expect(ready.status, 'ready');
      expect(ready.metric, '20 次');
      final deleted = projectPortableInfoHome(
        config: config, snapshots: cached, now: now,
        deletedSourceIds: {'api-1'},
      ).single;
      expect(deleted.status, 'deleted');
      expect(deleted.metric, isEmpty);
      expect(deleted.updatedAt, isNull);
      final permissionLost = projectPortableInfoHome(
        config: config, snapshots: cached, now: now,
        permissionLostSourceIds: {'api-1'},
      ).single;
      expect(permissionLost.status, 'permission_lost');
      expect(permissionLost.metric, isEmpty);
      final unbound = projectPortableInfoHome(
        config: config, snapshots: cached, now: now,
        unboundSourceIds: {'api-1'},
      ).single;
      expect(unbound.status, 'unbound');
      expect(unbound.metric, isEmpty);
    });
  });

  group('S05I RSS portable files', () {
    for (final separateFolders in [false, true]) {
      test('OPML round trips 200 feeds with ' +
          (separateFolders ? '200 folders' : 'one folder'), () {
        final input = List.generate(200, (index) => PortableRssSubscription(
          id: 'feed-' + index.toString(),
          title: 'Feed ' + index.toString(),
          endpoint: 'https://example.org/feed/' + index.toString(),
          folder: separateFolders ? 'Folder ' + index.toString() : 'All',
        ));
        final xml = RssPortableOpmlCodec.encode(input);
        final decoded = RssPortableOpmlCodec.decode(xml);
        expect(decoded.map((feed) => feed.id), input.map((feed) => feed.id));
        expect(decoded.map((feed) => feed.folder),
            input.map((feed) => feed.folder));
        expect(parseOpmlFeeds(xml), hasLength(200));
      });
    }

    test('OPML retains separate feed and outline limits', () {
      final feeds = List.generate(201, (index) =>
          '<outline title="Feed" xmlUrl="https://example.org/' +
              index.toString() + '"/>').join();
      final tooManyFeeds = '<opml><body>' + feeds + '</body></opml>';
      expect(() => RssPortableOpmlCodec.decode(tooManyFeeds),
          throwsFormatException);
      expect(() => parseOpmlFeeds(tooManyFeeds), throwsFormatException);
      final folders = List.filled(401, '<outline text="Empty"/>').join();
      final tooManyOutlines = '<opml><body>' + folders + '</body></opml>';
      expect(() => RssPortableOpmlCodec.decode(tooManyOutlines),
          throwsFormatException);
      expect(() => parseOpmlFeeds(tooManyOutlines), throwsFormatException);
    });

    test('OPML preserves original subscription ID, folder and refresh', () {
      final input = RssPortableOpmlCodec.fromLegacyCards(const [
        InfoCardConfig(
          id: 'feed-x', kind: InfoCardKind.feed,
          title: '数学 & 科学', folder: '学习',
          endpoint: 'https://feed.example.org/rss', refreshMinutes: 15,
        ),
        InfoCardConfig(
          id: 'note-x', kind: InfoCardKind.note, title: '不应导出',
        ),
      ]);
      final xml = RssPortableOpmlCodec.encode(input);
      expect(xml, contains('数学 &amp; 科学'));
      expect(xml, contains('omniflowId="feed-x"'));
      final decoded = RssPortableOpmlCodec.decode(xml);
      expect(decoded.single.id, 'feed-x');
      expect(decoded.single.title, '数学 & 科学');
      expect(decoded.single.folder, '学习');
      expect(decoded.single.refreshMinutes, 15);
      expect(parseOpmlFeeds(xml).single.folder, '学习');
    });

    test('disabled feed and ordinary OPML without extension round trip', () {
      final xml = RssPortableOpmlCodec.encode([
        const PortableRssSubscription(
          id: 'feed-off', title: '停用', folder: '新闻',
          endpoint: 'https://example.org/rss', enabled: false,
        ),
      ]);
      expect(RssPortableOpmlCodec.decode(xml).single.enabled, isFalse);
      const ordinary = '<opml version="2.0"><body>'
        '<outline text="News"><outline title="A" '
        'xmlUrl="https://example.org/feed"/></outline></body></opml>';
      final first = RssPortableOpmlCodec.decode(ordinary).single;
      final second = RssPortableOpmlCodec.decode(ordinary).single;
      expect(first.id, second.id);
      expect(first.folder, 'News');
      expect(first.id, startsWith('rss-'));
    });

    test('same endpoint can keep distinct source IDs, but duplicates are rejected', () {
      const a = PortableRssSubscription(
        id: 'a', title: 'A', endpoint: 'https://example.org/a',
      );
      const b = PortableRssSubscription(
        id: 'a', title: 'B', endpoint: 'https://example.org/b',
      );
      const c = PortableRssSubscription(
        id: 'c', title: 'C', endpoint: 'https://example.org/a',
      );
      expect(() => RssPortableOpmlCodec.encode([a, b]),
          throwsFormatException);
      final sharedEndpoint = RssPortableOpmlCodec.decode(
          RssPortableOpmlCodec.encode([a, c]));
      expect(sharedEndpoint.map((entry) => entry.id), ['a', 'c']);
      expect(sharedEndpoint.first.endpoint, sharedEndpoint.last.endpoint);
      expect(() => RssPortableOpmlCodec.decode(
          '<!DOCTYPE opml><opml><body/></opml>'),
          throwsFormatException);
      expect(() => RssPortableOpmlCodec.encode(const [
        PortableRssSubscription(
          id: 'signed', title: '私密',
          endpoint: 'https://example.org/feed?token=abcd',
        ),
      ]), throwsFormatException);
    });

    test('read markers retain per-feed ownership without invented GUID', () {
      final key = feedReadKey(
          const HotItem('文章', 'https://example.org/story'));
      final portable = RssPortableReadState.fromLegacy({
        'feed-a': {key},
        'feed-b': {key},
      });
      final decoded = RssPortableReadState.decode(portable.encode());
      expect(decoded.toLegacy()['feed-a'], {key});
      expect(decoded.toLegacy()['feed-b'], {key});
      expect(decoded.entries.first.articles, isEmpty);
    });

    test('new GUID/URL metadata roundtrips and detects duplicate GUID', () {
      final key = feedReadKey(
          const HotItem('文章', 'https://example.org/story'));
      final key2 = feedReadKey(
          const HotItem('第二篇', 'https://example.org/story-2'));
      final entry = PortableRssReadEntry(
        sourceId: 'feed-a',
        readKeys: [key],
        articles: [
          PortableRssArticleIdentity(
            readKey: key, guid: 'guid-123',
            url: 'https://example.org/story',
          ),
        ],
      );
      final restored = RssPortableReadState.decode(
          RssPortableReadState([entry]).encode());
      expect(restored.entries.single.articles.single.guid, 'guid-123');
      expect(() => RssPortableReadState([
        PortableRssReadEntry(
          sourceId: 'feed-a', readKeys: [key, key2],
          articles: [
            PortableRssArticleIdentity(readKey: key, guid: 'dup'),
            PortableRssArticleIdentity(readKey: key2, guid: 'dup'),
          ],
        ),
      ]).encode(), throwsFormatException);
    });

    test('RSS JSON whitelist rejects foreign credential/cache fields', () {
      final key = feedReadKey(
          const HotItem('文章', 'https://example.org/story'));
      final raw = jsonDecode(RssPortableReadState.fromLegacy({
        'feed': {key},
      }).encode()) as Map<String, dynamic>;
      raw['cookie'] = 'secret';
      expect(() => RssPortableReadState.decode(jsonEncode(raw)),
          throwsFormatException);
      raw.remove('cookie');
      (raw['feeds'] as List).first['headers'] =
          {'Authorization': 'Bearer secret'};
      expect(() => RssPortableReadState.decode(jsonEncode(raw)),
          throwsFormatException);
    });

    test('literal include/exclude keywords and blocked hashes work', () {
      final key = feedReadKey(
          const HotItem('文章', 'https://example.org/story'));
      final rules = RssPortableRules([
        PortableRssKeywordRule(
          sourceId: 'feed', includeKeywords: const ['数学'],
          excludeKeywords: const ['广告'],
          blockedReadKeys: [key],
        ),
      ]);
      final restored = RssPortableRules.decode(rules.encode()).rules.single;
      expect(restored.accepts(title: '数学研究', readKey: key), isFalse);
      expect(restored.accepts(
          title: '数学广告', readKey: '1234567890abcdef'), isFalse);
      expect(restored.accepts(
          title: '数学研究', readKey: '1234567890abcdef'), isTrue);
      expect(restored.accepts(
          title: '经济学', readKey: '1234567890abcdef'), isFalse);
      expect(() => RssPortableRules([
        const PortableRssKeywordRule(
          sourceId: 'feed', includeKeywords: ['数学', '数学'],
        ),
      ]).encode(), throwsFormatException);
      expect(() => RssPortableRules([
        const PortableRssKeywordRule(
          sourceId: 'feed', includeKeywords: ['Bearer private-secret'],
        ),
      ]).encode(), throwsFormatException);
    });
  });
}
