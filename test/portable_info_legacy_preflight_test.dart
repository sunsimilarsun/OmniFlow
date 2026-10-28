import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/info_sources/info_hub_repository.dart';
import 'package:omniflow/src/info_sources/info_models.dart';
import 'package:omniflow/src/info_sources/portable_info_preflight.dart';
import 'package:omniflow/src/info_sources/portable_legacy_info_codec.dart';
import 'package:omniflow/src/info_sources/portable_info_storage_handoff.dart';
import 'package:omniflow/src/services/feed_reader_repository.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';
import 'package:omniflow/src/services/rss_portable_codec.dart';

const _sourceHash =
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';

List<InfoCardConfig> _legacyCards() => const [
  InfoCardConfig(
    id: 'feed-A', kind: InfoCardKind.feed,
    title: '科学 & 数学', folder: '学习',
    endpoint: 'https://rss.example.org/news', refreshMinutes: 15,
    listPath: 'channel.items', itemTitlePath: 'title',
    itemUrlPath: 'link',
  ),
  InfoCardConfig(
    id: 'note-A', kind: InfoCardKind.note, title: '多行中文',
    note: '第一行\n第二行 α β "引号"',
    manualRemaining: '100', manualTotal: '200', unit: '次',
  ),
  InfoCardConfig(
    id: 'quota-A', kind: InfoCardKind.quota, title: '手动用量',
    manualRemaining: '29.5', manualTotal: '100',
    remainingPath: 'data.remaining', totalPath: 'data.total',
    unit: 'GB', refreshMinutes: 0,
  ),
];

String _legacySourceId(InfoCardConfig card, int index) =>
    InfoHubRepository.legacyCardId(card.id, index)
        .replaceFirst('legacy-card-', 'legacy-src-');

InfoHubData _hub() {
  final cards = _legacyCards();
  return InfoHubData(
    legacyFingerprint:
        PortableLegacyInfoDocument.fromRuntime(cards)
            .calculatedLegacyFingerprint,
    sources: [
      const InfoSource(
        id: 'api-1', name: '公开用量', type: InfoSourceType.httpJson,
        url: 'https://api.example.org/usage', refreshMinutes: 30,
        metrics: [
          InfoMetric(id: 'remain', name: '剩余',
            type: InfoMetricType.number, path: r'$.data.remaining'),
        ],
      ),
      for (var i = 0; i < cards.length; i++)
        InfoSource(
          id: _legacySourceId(cards[i], i), name: cards[i].title,
          type: InfoSourceType.legacy,
          url: cards[i].endpoint,
          refreshMinutes: cards[i].refreshMinutes,
        ),
    ],
    cards: [
      const InfoCardLink(
        id: 'api-card', title: '剩余配额', kind: InfoCardView.number,
        sourceId: 'api-1', metricIds: ['remain'],
      ),
      for (var i = 0; i < cards.length; i++)
        InfoCardLink(
          id: InfoHubRepository.legacyCardId(cards[i].id, i),
          title: cards[i].title, kind: InfoCardView.legacy,
          sourceId: _legacySourceId(cards[i], i),
          legacyKind: cards[i].kind.name,
        ),
    ],
  )..validate();
}

String _v1Raw([List<InfoCardConfig>? values]) =>
    jsonEncode((values ?? _legacyCards())
        .map((card) => card.toJson()).toList());

String _v2Raw([InfoHubData? hub]) => jsonEncode((hub ?? _hub()).toJson());

String _readRaw() {
  final key = feedReadKey(
    const HotItem('研究', 'https://example.org/paper'),
  );
  return jsonEncode({'feed-A': [key]});
}

S05iPreflightResult _plan({
  String? rawLegacy,
  String? rawInfo,
  String? rawRead,
  bool grant = true,
  bool coherent = true,
  String? watermark = 'prefs-v1.42',
  String? hash = _sourceHash,
  Set<String> occupied = const {},
}) => preflightS05i(
  rawLegacyCards: rawLegacy ?? _v1Raw(),
  rawInfoV2: rawInfo ?? _v2Raw(),
  rawRssReadState: rawRead ?? _readRaw(),
  hasPersistedGrant: grant,
  sourceSnapshotCoherent: coherent,
  sourceWatermark: watermark,
  sourceSha256: hash,
  occupiedLogicalPaths: occupied,
);

bool _hasIssue(S05iPreflightResult result, S05iPreflightCode code) =>
    result.issues.any((issue) => issue.code == code);

void main() {
  group('S05I full V1 candidate codec', () {
    test('manual data, note, folder, paths and ordering survive roundtrip', () {
      final original = _legacyCards();
      final document = PortableLegacyInfoDocument.fromRawV1(
        _v1Raw(), legacyFingerprint: '1a2b3c4d',
      );
      final restored = PortableLegacyInfoDocument.decode(
          document.encode());
      expect(restored.legacyFingerprint, '1a2b3c4d');
      expect(restored.records.length, 3);
      expect(restored.records.map((slot) => slot.legacyIndex),
          [0, 1, 2]);
      expect(restored.records.map((slot) => slot.projectionCardId),
          [for (var i = 0; i < original.length; i++)
            InfoHubRepository.legacyCardId(original[i].id, i)]);
      expect(
        jsonEncode(restored.cards.map((card) => card.toJson()).toList()),
        jsonEncode(original.map((card) => card.toJson()).toList()),
      );
      expect(restored.cards[1].note, contains('第二行 α β'));
      expect(restored.cards[1].manualRemaining, '100');
      expect(restored.cards[2].manualTotal, '100');
      expect(restored.cards[0].folder, '学习');
      expect(restored.cards[0].listPath, 'channel.items');
    });

    test('older sparse V1 config uses existing V1 parser defaults', () {
      final raw = jsonEncode([
        {'id': 'n', 'kind': 'note', 'title': '旧配置'},
      ]);
      final result = PortableLegacyInfoDocument.decode(
          PortableLegacyInfoDocument.fromRawV1(raw).encode());
      expect(result.cards.single.folder, '未分类');
      expect(result.cards.single.refreshMinutes, 30);
      expect(result.cards.single.kind, InfoCardKind.note);
      expect(result.cards.single.note, isEmpty);
    });

    test('historic empty and missing V1 title/ID are not discarded', () {
      final raw = jsonEncode([
        {'kind': 'note', 'note': '真正的原始正文'},
        {'id': 'blank-title', 'kind': 'note', 'title': ''},
      ]);
      final decoded = PortableLegacyInfoDocument.decode(
          PortableLegacyInfoDocument.fromRawV1(raw).encode());
      expect(decoded.cards.first.id, isEmpty);
      expect(decoded.cards.first.title, isEmpty);
      expect(decoded.cards.first.note, '真正的原始正文');
      expect(decoded.cards.last.title, isEmpty);
      expect(decoded.records.first.projectionCardId,
          InfoHubRepository.legacyCardId('', 0));
    });

    test('historical empty IDs retain distinct index fallback mappings', () {
      final cards = [
        const InfoCardConfig(id: '', kind: InfoCardKind.note,
          title: '第一张'),
        const InfoCardConfig(id: '', kind: InfoCardKind.note,
          title: '第二张'),
      ];
      final value = PortableLegacyInfoDocument.fromRuntime(cards);
      expect(value.records[0].projectionCardId,
          InfoHubRepository.legacyCardId('', 0));
      expect(value.records[1].projectionCardId,
          InfoHubRepository.legacyCardId('', 1));
      expect(value.records.first.projectionCardId,
          isNot(value.records.last.projectionCardId));
      expect(PortableLegacyInfoDocument.decode(value.encode())
          .cards.map((card) => card.id), ['', '']);
    });

    test('duplicate nonempty legacy IDs and tampered projection ID fail', () {
      expect(() => PortableLegacyInfoDocument.fromRuntime([
        const InfoCardConfig(id: 'dup', kind: InfoCardKind.note,
          title: 'A'),
        const InfoCardConfig(id: 'dup', kind: InfoCardKind.note,
          title: 'B'),
      ]), throwsFormatException);
      final raw = jsonDecode(PortableLegacyInfoDocument.fromRuntime(
          _legacyCards()).encode()) as Map<String, dynamic>;
      (raw['records'] as List).first['projectionCardId'] = 'not-the-card-id';
      expect(() => PortableLegacyInfoDocument.decode(
          jsonEncode(raw)), throwsFormatException);
      (raw['records'] as List).first['projectionCardId'] =
          InfoHubRepository.legacyCardId('feed-A', 0);
      (raw['records'] as List).first['legacyIndex'] = 1;
      expect(() => PortableLegacyInfoDocument.decode(
          jsonEncode(raw)), throwsFormatException);
    });

    test('unknown fields, unknown type, wrong scalars and invalid refresh fail',
        () {
      final raw = jsonDecode(_v1Raw()) as List;
      raw[0]['cookie'] = 'secret';
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          jsonEncode(raw)), throwsFormatException);
      raw[0].remove('cookie');
      raw[0]['kind'] = 'unknown';
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          jsonEncode(raw)), throwsFormatException);
      raw[0]['kind'] = 'feed';
      raw[0]['refreshMinutes'] = '30';
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          jsonEncode(raw)), throwsFormatException);
      raw[0]['refreshMinutes'] = 7;
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          jsonEncode(raw)), throwsFormatException);
    });

    test('corrupted or duplicate JSON members are never silently collapsed',
        () {
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          '{"id":1}'), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          '{"id":1,"id":2}'), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          '[{"id":"one",'), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          jsonEncode(List.filled(13, _legacyCards().first.toJson()))),
          throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRawV1(
          ' ' + _v1Raw()), returnsNormally);
      final raw = jsonDecode(PortableLegacyInfoDocument.fromRuntime(
          _legacyCards()).encode()) as Map<String, dynamic>;
      raw['schemaVersion'] = 99;
      expect(() => PortableLegacyInfoDocument.decode(
          jsonEncode(raw)), throwsFormatException);
    });

    test('privacy rejects signed endpoints, bearer notes and executable paths',
        () {
      expect(() => PortableLegacyInfoDocument.fromRuntime(const [
        InfoCardConfig(id: 'x', kind: InfoCardKind.feed,
          title: 'Secret', endpoint: 'https://rss.example.org/feed?token=abc'),
      ]), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRuntime(const [
        InfoCardConfig(id: 'x', kind: InfoCardKind.note,
          title: 'Secret', note: 'Authorization: Bearer abcdef123456789'),
      ]), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRuntime(const [
        InfoCardConfig(id: 'x', kind: InfoCardKind.quota,
          title: 'Bad', remainingPath: r'$..data[?(@.token)]'),
      ]), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.fromRuntime(const [
        InfoCardConfig(id: 'x', kind: InfoCardKind.note,
          title: 'bad', endpoint: 'http://intranet.local/path'),
      ]), throwsFormatException);
    });

    test('decoder rejects incomplete fields, mutations and oversized docs',
        () {
      final doc = jsonDecode(PortableLegacyInfoDocument.fromRuntime(
          _legacyCards()).encode()) as Map<String, dynamic>;
      final card = (doc['records'] as List).first['card'] as Map<String, dynamic>;
      card.remove('manualTotal');
      expect(() => PortableLegacyInfoDocument.decode(
          jsonEncode(doc)), throwsFormatException);
      card['manualTotal'] = '';
      card['folder'] = '';
      expect(() => PortableLegacyInfoDocument.decode(
          jsonEncode(doc)), throwsFormatException);
      expect(() => PortableLegacyInfoDocument.decode(
          'a' * (PortableLegacyInfoDocument.maxBytes + 1)),
          throwsFormatException);
    });
  });

  group('S05I raw RSS V1 audit', () {
    test('raw markers preserve source ownership and matching keys', () {
      final key = feedReadKey(const HotItem(
          'Article', 'https://example.org/story'));
      final raw = jsonEncode({'feed-A': [key], 'feed-B': [key]});
      final parsed = RssPortableReadState.fromRawLegacy(raw);
      final decoded = RssPortableReadState.decode(parsed.encode());
      expect(decoded.toLegacy()['feed-A'], {key});
      expect(decoded.toLegacy()['feed-B'], {key});
    });

    test('source count, per-feed quota, invalid and duplicate keys rejected',
        () {
      final key = feedReadKey(const HotItem('A', 'https://example.org/a'));
      expect(() => RssPortableReadState.fromRawLegacy(
        jsonEncode({for (var i = 0; i < 13; i++) 'feed-$i': [key]})),
        throwsFormatException);
      expect(() => RssPortableReadState.fromRawLegacy(
        jsonEncode({'feed-A': List.filled(61, key)})),
        throwsFormatException);
      expect(() => RssPortableReadState.fromRawLegacy(
        jsonEncode({'feed-A': [key, key]})),
        throwsFormatException);
      expect(() => RssPortableReadState.fromRawLegacy(
        jsonEncode({'feed-A': ['not-hex']})),
        throwsFormatException);
      expect(() => RssPortableReadState.fromRawLegacy(
        jsonEncode({'feed-A': 30})),
        throwsFormatException);
      expect(() => RssPortableReadState.fromRawLegacy(
        '{"feed-A":[],"feed-A":[]}'),
        throwsFormatException);
    });

    test('malformed read-state, invalid OPML origin and deep XML reject', () {
      expect(() => RssPortableReadState.fromRawLegacy('['),
          throwsFormatException);
      const invalid = '<opml version="2.0"><body><outline '
        'xmlUrl="https://example.org/rss" '
        'omniflowIdentityOrigin="stored" /></body></opml>';
      expect(() => RssPortableOpmlCodec.decode(invalid),
          throwsFormatException);
      const derived = '<opml version="2.0"><body>'
        '<outline xmlUrl="https://example.org/rss" /></body></opml>';
      final candidate = RssPortableOpmlCodec.decode(derived).single;
      expect(candidate.identityOrigin,
          PortableRssIdentityOrigin.derivedFromUrl);
      final resaved = RssPortableOpmlCodec.decode(
          RssPortableOpmlCodec.encode([candidate])).single;
      expect(resaved.identityOrigin,
          PortableRssIdentityOrigin.derivedFromUrl);
      var many = '<opml><body>';
      for (var i = 0; i < 15; i++) {
        many += '<outline text="folder">';
      }
      many += '<outline xmlUrl="https://example.org/rss"/>';
      for (var i = 0; i < 15; i++) { many += '</outline>'; }
      many += '</body></opml>';
      expect(() => RssPortableOpmlCodec.decode(many),
          throwsFormatException);
    });
  });

  group('S05I B1 Storage handoff preflight', () {
    test('valid frozen source forms five candidates; does not claim staging',
        () {
      final result = _plan();
      expect(result.issues, isEmpty);
      expect(result.candidateEligible, isTrue);
      expect(result.files.map((file) => file.logicalPath).toSet(), {
        portableLegacyInfoPath,
        'Config/info-sources.json',
        portableRssOpmlPath,
        portableRssReadStatePath,
        portableRssRulesPath,
      });
      final v1 = result.files.firstWhere(
          (file) => file.logicalPath == portableLegacyInfoPath);
      final decoded = PortableLegacyInfoDocument.decode(v1.content);
      expect(decoded.legacyFingerprint, _hub().legacyFingerprint);
      expect(decoded.cards.map((card) => card.id),
          ['feed-A', 'note-A', 'quota-A']);
      final receipt = result.toWire();
      expect(receipt['authorityState'], 'legacy_authority');
      expect(receipt['phase'], 'B1_candidate_only');
      expect(receipt['stagedCount'], 0);
      expect(receipt['verifiedCount'], 0);
      expect(receipt['activatedCount'], 0);
      expect(receipt['rssSubscriptionCount'], 1);
      expect(jsonEncode(receipt), isNot(contains('第一行')));
      expect(jsonEncode(receipt), isNot(contains('rss.example.org')));
    });

    test('permission lost never promotes candidate to successful stage', () {
      final result = _plan(grant: false);
      expect(_hasIssue(result, S05iPreflightCode.permissionLost), isTrue);
      expect(result.candidateEligible, isFalse);
      expect(result.toWire()['stagedCount'], 0);
    });

    test('existing destination path is explicit conflict not overwrite', () {
      final result = _plan(occupied: {portableLegacyInfoPath});
      expect(_hasIssue(result, S05iPreflightCode.destinationConflict), isTrue);
      expect(result.candidateEligible, isFalse);
      expect(result.files.length, 5);
    });

    test('source revision/hash mismatch and noncoherent snapshot block', () {
      final result = _plan(coherent: false, watermark: 'space/invalid',
          hash: 'bad');
      expect(_hasIssue(result,
          S05iPreflightCode.sourceSnapshotUnverified), isTrue);
      expect(result.candidateEligible, isFalse);
    });

    test('corrupt V2, missing V2, altered projection ID all block', () {
      final invalid = _plan(rawInfo: '{"schemaVersion":2,');
      expect(_hasIssue(invalid, S05iPreflightCode.infoV2Corrupt), isTrue);
      final noV2 = preflightS05i(
        rawLegacyCards: _v1Raw(),
        rawInfoV2: null,
        rawRssReadState: _readRaw(),
        hasPersistedGrant: true,
        sourceSnapshotCoherent: true,
        sourceWatermark: 'v1',
        sourceSha256: _sourceHash,
      );
      expect(_hasIssue(noV2, S05iPreflightCode.infoV2Missing), isTrue);
      final altered = jsonDecode(_v2Raw()) as Map<String, dynamic>;
      final cards = altered['cards'] as List;
      (cards[1] as Map<String, dynamic>)['id'] = 'unknown-legacy-id';
      final mismatch = _plan(rawInfo: jsonEncode(altered));
      expect(_hasIssue(mismatch,
          S05iPreflightCode.projectionMismatch), isTrue);
    });

    test('V1 field changes invalidate stale V2 projection fingerprint', () {
      final edited = List<InfoCardConfig>.of(_legacyCards());
      edited[1] = const InfoCardConfig(
        id: 'note-A', kind: InfoCardKind.note, title: '多行中文',
        note: '正文已经修改', manualRemaining: '100',
        manualTotal: '200', unit: '次',
      );
      final result = _plan(rawLegacy: _v1Raw(edited));
      expect(_hasIssue(result,
          S05iPreflightCode.projectionMismatch), isTrue);
      expect(result.candidateEligible, isFalse);
      expect(result.files.any((file) =>
          file.logicalPath == portableLegacyInfoPath), isTrue);
    });

    test('deleted subscriptions cannot silently discard orphaned reads', () {
      final orphan = _plan(rawRead: jsonEncode({
        'feed-A': [feedReadKey(const HotItem('T',
          'https://example.org/article'))],
        'old-deleted-feed': <String>[],
      }));
      expect(_hasIssue(orphan,
          S05iPreflightCode.rssOrphanReadState), isTrue);
      final raw = orphan.files.firstWhere(
          (file) => file.logicalPath == portableRssReadStatePath);
      expect(RssPortableReadState.decode(raw.content).toLegacy()
          .containsKey('old-deleted-feed'), isTrue);
    });

    test('duplicate V1 identity and malicious V2 field fail without loss',
        () {
      final items = _legacyCards();
      final duplicate = _plan(rawLegacy: _v1Raw([
        items.first, items.first,
      ]));
      expect(_hasIssue(duplicate,
          S05iPreflightCode.legacyDataCorrupt), isTrue);
      final config = jsonDecode(_v2Raw()) as Map<String, dynamic>;
      (config['sources'] as List).first['apiToken'] = 'secret';
      final result = _plan(rawInfo: jsonEncode(config));
      expect(_hasIssue(result, S05iPreflightCode.infoV2Corrupt), isTrue);
    });

    test('unsupported RSS URL and lost read-state block whole candidate', () {
      final cards = _legacyCards();
      final signed = [...cards];
      signed[0] = const InfoCardConfig(
        id: 'feed-A', kind: InfoCardKind.feed, title: 'Private',
        endpoint: 'https://rss.example.org/news?sig=token',
      );
      final rejected = _plan(rawLegacy: _v1Raw(signed));
      expect(rejected.candidateEligible, isFalse);
      expect(_hasIssue(rejected,
          S05iPreflightCode.legacyDataCorrupt), isTrue);
      final malformed = _plan(rawRead: '{"feed-A":[42]}');
      expect(_hasIssue(malformed,
          S05iPreflightCode.rssDataCorrupt), isTrue);
      expect(malformed.candidateEligible, isFalse);
    });
  });
  group('S05I B2 contract shape (source-only)', () {
    test('verified candidate makes five create-only intents, never writes', () {
      final candidate = _plan();
      final intents = makeS05iStageIntents(candidate);
      expect(intents.length, 5);
      expect(intents.every((intent) =>
          intent.expectedSourceSha256 == _sourceHash &&
          intent.expectedSourceRevision == 'prefs-v1.42'), isTrue);
      final summary = jsonEncode(
          intents.map((intent) => intent.toSummary()).toList());
      expect(summary, isNot(contains('第一行')));
      expect(summary, isNot(contains('Authorization')));
      final payload = intents.first.toS00Request();
      expect(payload['operation'], 'stage_create_only');
      expect(payload['allowReplace'], isFalse);
      expect(payload['expectedDestinationSha256'], isNull);
      expect(payload['payloadUtf8'], isA<List<int>>());
      expect(makeS05iStageIntents, isNotNull);
      expect(() => makeS05iStageIntents(_plan(grant: false)),
          throwsFormatException);
    });

    test('receipt parser never elevates verified candidate to file primary',
        () {
      final good = <String, dynamic>{
        'contractVersion': s05iStorageContractVersion,
        'module': 'info_rss',
        'logicalPath': portableLegacyInfoPath,
        'state': 'verified',
        'sourceRevision': 'prefs-v1.42',
        'sourceSha256': _sourceHash,
        'destinationSha256':
          'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb',
        'errorCode': null,
      };
      final result = S05iStageReceipt.parse(good);
      expect(result.kind, S05iStageResultKind.verified);
      expect(result.toAuditSummary()['authorityState'],
          'legacy_authority');
      expect(result.toAuditSummary()['cutoverVerified'], isFalse);
      expect(() => S05iStageReceipt.parse({
        ...good, 'state': 'file_primary',
      }), throwsFormatException);
      expect(() => S05iStageReceipt.parse({
        ...good, 'destinationSha256': null,
      }), throwsFormatException);
      expect(() => S05iStageReceipt.parse({
        ...good, 'headers': {'Cookie': 'private'},
      }), throwsFormatException);
    });

    test('partial, permission and source errors require explicit error code',
        () {
      final partial = <String, dynamic>{
        'contractVersion': s05iStorageContractVersion,
        'module': 'info_rss',
        'logicalPath': portableRssReadStatePath,
        'state': 'partial',
        'sourceRevision': 'prefs-v1.42',
        'sourceSha256': _sourceHash,
        'destinationSha256': null,
        'errorCode': 'partialWrite',
      };
      expect(S05iStageReceipt.parse(partial).errorCode,
          S05iStageFailureCode.partialWrite);
      expect(() => S05iStageReceipt.parse({
        ...partial, 'errorCode': null,
      }), throwsFormatException);
      expect(() => S05iStageReceipt.parse({
        ...partial, 'errorCode': 'not-real-error',
      }), throwsFormatException);
    });

    test('distinct feeds sharing an endpoint preserve owner and read keys',
        () {
      const feedUrl = 'https://rss.example.org/news';
      const feeds = [
        InfoCardConfig(id: 'A', kind: InfoCardKind.feed, title: 'One',
          endpoint: feedUrl),
        InfoCardConfig(id: 'B', kind: InfoCardKind.feed, title: 'Two',
          endpoint: feedUrl),
      ];
      final groupSourceId = _legacySourceId(feeds.first, 0);
      final groupedHub = InfoHubData(
        legacyFingerprint:
            PortableLegacyInfoDocument.fromRuntime(feeds)
                .calculatedLegacyFingerprint,
        sources: [
          InfoSource(id: groupSourceId, name: 'One',
            type: InfoSourceType.legacy, url: feedUrl),
        ],
        cards: [
          for (var i = 0; i < feeds.length; i++)
            InfoCardLink(
              id: InfoHubRepository.legacyCardId(feeds[i].id, i),
              title: feeds[i].title, kind: InfoCardView.legacy,
              sourceId: groupSourceId, legacyKind: 'feed',
            ),
        ],
      )..validate();
      final key = feedReadKey(const HotItem(
          'Article', 'https://example.org/same'));
      final rawRead = jsonEncode({'A': [key], 'B': [key]});
      final valid = _plan(rawLegacy: _v1Raw(feeds),
          rawInfo: _v2Raw(groupedHub), rawRead: rawRead);
      expect(valid.issues, isEmpty);
      expect(valid.candidateEligible, isTrue);
      expect(valid.rssSubscriptionCount, 2);
      final read = valid.files.firstWhere(
          (file) => file.logicalPath == portableRssReadStatePath);
      expect(RssPortableReadState.decode(read.content).toLegacy(), {
        'A': {key}, 'B': {key},
      });
      final wrongSource = InfoHubData(
        legacyFingerprint: groupedHub.legacyFingerprint,
        sources: [
          ...groupedHub.sources,
          const InfoSource(id: 'legacy-split', name: 'Two',
            type: InfoSourceType.legacy, url: feedUrl),
        ],
        cards: [
          groupedHub.cards.first,
          InfoCardLink(
            id: groupedHub.cards.last.id,
            title: 'Two',
            kind: InfoCardView.legacy,
            sourceId: 'legacy-split',
            legacyKind: 'feed',
          ),
        ],
      )..validate();
      final conflict = _plan(rawLegacy: _v1Raw(feeds),
          rawInfo: _v2Raw(wrongSource), rawRead: rawRead);
      expect(_hasIssue(conflict,
          S05iPreflightCode.projectionMismatch), isTrue);
    });
  });

}
