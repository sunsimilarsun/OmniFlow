import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';

void main() {
  test('remote card address restrictions reject local and reserved IPs', () {
    for (final host in <String>[
      '127.0.0.1', '10.0.0.2', '192.168.1.1', '169.254.1.2',
      '100.64.0.1', '192.0.2.1', '198.51.100.7', '203.0.113.9',
      '::1', 'fc00::1', '2001:db8::1',
    ]) {
      expect(isUnsafeInfoCardAddress(InternetAddress(host)), isTrue,
          reason: host);
    }
    for (final host in <String>['1.1.1.1', '8.8.8.8', '2606:4700:4700::1111']) {
      expect(isUnsafeInfoCardAddress(InternetAddress(host)), isFalse,
          reason: host);
    }
  });

  test('nested dotted paths resolve objects and array indices', () {
    final data = {
      'data': {
        'list': [
          {'title': '第一条', 'url': 'https://example.com/one'},
        ],
      },
    };
    expect(readInfoPath(data, 'data.list.0.title'), '第一条');
    expect(readInfoPath(data, 'data.list.1.title'), isNull);
    expect(readInfoPath(data, 'data.missing'), isNull);
  });

  test('hotlist parser extracts no more than ten display items', () {
    const card = InfoCardConfig(
      id: 'a',
      kind: InfoCardKind.hotlist,
      title: '热榜',
      listPath: 'results',
      itemTitlePath: 'title',
      itemUrlPath: 'link',
    );
    final snapshot = extractInfoSnapshot(card, {
      'results': [
        for (var i = 0; i < 15; i++)
          {'title': '热门 ' + i.toString(),
           'link': i == 0 ? 'javascript:alert(1)' : 'https://example.com'},
      ],
    });
    expect(snapshot.items.length, 10);
    expect(snapshot.items.first.url, isNull);
    expect(snapshot.items[1].url, 'https://example.com');
    expect(safeHotItemUrl('https://example.com/' + 'a' * 2100), isNull);
  });

  test('quota parser extracts numeric remaining and total', () {
    const card = InfoCardConfig(
      id: 'b',
      kind: InfoCardKind.quota,
      title: '套餐',
      remainingPath: 'balance.remaining',
      totalPath: 'balance.total',
    );
    final snapshot = extractInfoSnapshot(card, {
      'balance': {'remaining': 3.5, 'total': 10},
    });
    expect(snapshot.remaining, '3.5');
    expect(snapshot.total, '10');
  });

  test('wrong hotlist path produces a readable failure', () {
    const card = InfoCardConfig(
      id: 'c',
      kind: InfoCardKind.hotlist,
      title: '热榜',
    );
    expect(() => extractInfoSnapshot(card, {'data': 123}),
        throwsFormatException);
  });

  test('manual card configuration survives JSON model conversion', () {
    const original = InfoCardConfig(
      id: 'd',
      kind: InfoCardKind.quota,
      title: '手机流量',
      manualRemaining: '25',
      manualTotal: '40',
      unit: 'GB',
      refreshMinutes: 0,
    );
    final loaded = InfoCardConfig.fromJson(original.toJson());
    expect(loaded.id, original.id);
    expect(loaded.manualRemaining, '25');
    expect(loaded.manualTotal, '40');
    expect(loaded.refreshMinutes, 0);
  });

  test('legacy or invalid card refresh interval cannot break editor dropdown', () {
    final card = InfoCardConfig.fromJson({
      'id': 'legacy',
      'kind': 'feed',
      'title': '订阅',
      'refreshMinutes': 37,
    });
    expect(card.refreshMinutes, 30);
    expect(InfoCardConfig.fromJson({
      'id': 'disabled',
      'kind': 'note',
      'title': '备忘',
      'refreshMinutes': 0,
    }).refreshMinutes, 0);
    expect(InfoCardConfig.fromJson({
      'id': 'enabled',
      'kind': 'feed',
      'title': '新闻',
      'refreshMinutes': 60,
    }).refreshMinutes, 60);
  });

  test('cache snapshot round-trips parsed display fields', () {
    final snapshot = InfoCardSnapshot(
      fetchedAt: DateTime.fromMillisecondsSinceEpoch(123456789),
      items: const [HotItem('标题', 'https://example.com')],
    );
    final decoded = InfoCardSnapshot.fromJson(snapshot.toJson());
    expect(decoded.fetchedAt.millisecondsSinceEpoch, 123456789);
    expect(decoded.items.single.title, '标题');
  });
  test('RSS 2.0 extracts titles, dates and HTTPS item URLs', () {
    final snapshot = extractFeedSnapshot(
      '''<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel><title>News</title>
  <item>
    <title>Article &amp; update</title>
    <link>https://example.com/first</link>
    <pubDate>Sun, 25 Oct 2026 09:00:00 GMT</pubDate>
    <description><![CDATA[<script>alert(1)</script>]]></description>
  </item>
  <item><title>Insecure link</title><link>http://example.org/unsafe</link></item>
</channel></rss>
''',
      Uri.parse('https://example.com/feed.xml'),
    );
    expect(snapshot.items.length, 2);
    expect(snapshot.items.first.title, 'Article & update');
    expect(snapshot.items.first.url, 'https://example.com/first');
    expect(snapshot.items.first.published, contains('25 Oct 2026'));
    expect(snapshot.items.last.url, isNull);
  });

  test('Atom 1.0 selects alternate link and resolves relative HTTPS URL', () {
    final snapshot = extractFeedSnapshot(
      '''
<feed xmlns="http://www.w3.org/2005/Atom">
  <title>Feed</title>
  <entry>
    <title>Release notes</title>
    <link rel="self" href="https://example.com/api/v1"/>
    <link rel="alternate" href="/blog/123"/>
    <updated>2026-10-25T10:00:00Z</updated>
  </entry>
</feed>
''',
      Uri.parse('https://example.com/feed.atom'),
    );
    expect(snapshot.items.single.title, 'Release notes');
    expect(snapshot.items.single.url, 'https://example.com/blog/123');
    expect(snapshot.items.single.published, '2026-10-25T10:00:00Z');
  });

  test('RSS 1.0 RDF returns entries', () {
    final snapshot = extractFeedSnapshot(
      '''
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
         xmlns="http://purl.org/rss/1.0/">
  <channel><title>RSS One</title></channel>
  <item><title>Post One</title><link>https://example.org/post</link></item>
</rdf:RDF>
''',
      Uri.parse('https://example.org/rss'),
    );
    expect(snapshot.items.single.title, 'Post One');
  });

  test('RSS limits display to ten and skips missing titles', () {
    final xmlItems = [
      '<item><description>no title</description></item>',
      for (var i = 0; i < 20; i++)
        '<item><title>Headline ' + i.toString() + '</title></item>',
    ].join();
    final snapshot = extractFeedSnapshot(
      '<rss><channel>' + xmlItems + '</channel></rss>',
      Uri.parse('https://example.org/rss'),
    );
    expect(snapshot.items.length, 10);
    expect(snapshot.items.first.title, 'Headline 0');
  });

  test('unexpected XML root and broken feeds are rejected', () {
    final uri = Uri.parse('https://example.org/rss');
    expect(() => extractFeedSnapshot('<html/>', uri),
        throwsFormatException);
    expect(() => extractFeedSnapshot('<rss><channel>', uri),
        throwsFormatException);
    expect(() => extractFeedSnapshot(
        '<!DOCTYPE rss [<!ENTITY evil "unsafe">]><rss/>', uri),
        throwsFormatException);
  });

  test('RSS card config and cached dates round-trip', () {
    const feed = InfoCardConfig(
      id: 'rss-1',
      kind: InfoCardKind.feed,
      title: 'Science RSS',
      endpoint: 'https://example.com/feed.xml',
      refreshMinutes: 60,
    );
    final restored = InfoCardConfig.fromJson(feed.toJson());
    expect(restored.kind, InfoCardKind.feed);
    expect(restored.endpoint, feed.endpoint);
    final cached = InfoCardSnapshot.fromJson(InfoCardSnapshot(
      fetchedAt: DateTime.fromMillisecondsSinceEpoch(123456),
      items: const [HotItem('Post', 'https://example.com/a',
          published: '2026-10-25')],
    ).toJson());
    expect(cached.items.single.published, '2026-10-25');
  });

}
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';

void main() {
  test('remote card address restrictions reject local and reserved IPs', () {
    for (final host in <String>[
      '127.0.0.1', '10.0.0.2', '192.168.1.1', '169.254.1.2',
      '100.64.0.1', '192.0.2.1', '198.51.100.7', '203.0.113.9',
      '::1', 'fc00::1', '2001:db8::1',
    ]) {
      expect(isUnsafeInfoCardAddress(InternetAddress(host)), isTrue,
          reason: host);
    }
    for (final host in <String>['1.1.1.1', '8.8.8.8', '2606:4700:4700::1111']) {
      expect(isUnsafeInfoCardAddress(InternetAddress(host)), isFalse,
          reason: host);
    }
  });

  test('nested dotted paths resolve objects and array indices', () {
    final data = {
      'data': {
        'list': [
          {'title': '第一条', 'url': 'https://example.com/one'},
        ],
      },
    };
    expect(readInfoPath(data, 'data.list.0.title'), '第一条');
    expect(readInfoPath(data, 'data.list.1.title'), isNull);
    expect(readInfoPath(data, 'data.missing'), isNull);
  });

  test('hotlist parser extracts no more than ten display items', () {
    const card = InfoCardConfig(
      id: 'a',
      kind: InfoCardKind.hotlist,
      title: '热榜',
      listPath: 'results',
      itemTitlePath: 'title',
      itemUrlPath: 'link',
    );
    final snapshot = extractInfoSnapshot(card, {
      'results': [
        for (var i = 0; i < 15; i++)
          {'title': '热门 ' + i.toString(),
           'link': i == 0 ? 'javascript:alert(1)' : 'https://example.com'},
      ],
    });
    expect(snapshot.items.length, 10);
    expect(snapshot.items.first.url, isNull);
    expect(snapshot.items[1].url, 'https://example.com');
    expect(safeHotItemUrl('https://example.com/' + List.filled(2100, 'a').join()), isNull);
  });

  test('legacy feed folder defaults and roundtrips', () {
    const card = InfoCardConfig(id: 'f', kind: InfoCardKind.feed,
      title: '数学', folder: '学习', endpoint: 'https://example.org/rss');
    expect(InfoCardConfig.fromJson(card.toJson()).folder, '学习');
    expect(InfoCardConfig.fromJson({'id':'old','kind':'feed','title':'Old'}).folder,
        '未分类');
  });

  test('quota parser extracts numeric remaining and total', () {
    const card = InfoCardConfig(
      id: 'b',
      kind: InfoCardKind.quota,
      title: '套餐',
      remainingPath: 'balance.remaining',
      totalPath: 'balance.total',
    );
    final snapshot = extractInfoSnapshot(card, {
      'balance': {'remaining': 3.5, 'total': 10},
    });
    expect(snapshot.remaining, '3.5');
    expect(snapshot.total, '10');
  });

  test('wrong hotlist path produces a readable failure', () {
    const card = InfoCardConfig(
      id: 'c',
      kind: InfoCardKind.hotlist,
      title: '热榜',
    );
    expect(() => extractInfoSnapshot(card, {'data': 123}),
        throwsFormatException);
  });

  test('manual card configuration survives JSON model conversion', () {
    const original = InfoCardConfig(
      id: 'd',
      kind: InfoCardKind.quota,
      title: '手机流量',
      manualRemaining: '25',
      manualTotal: '40',
      unit: 'GB',
      refreshMinutes: 0,
    );
    final loaded = InfoCardConfig.fromJson(original.toJson());
    expect(loaded.id, original.id);
    expect(loaded.manualRemaining, '25');
    expect(loaded.manualTotal, '40');
    expect(loaded.refreshMinutes, 0);
  });

  test('legacy or invalid card refresh interval cannot break editor dropdown', () {
    final card = InfoCardConfig.fromJson({
      'id': 'legacy',
      'kind': 'feed',
      'title': '订阅',
      'refreshMinutes': 37,
    });
    expect(card.refreshMinutes, 30);
    expect(InfoCardConfig.fromJson({
      'id': 'disabled',
      'kind': 'note',
      'title': '备忘',
      'refreshMinutes': 0,
    }).refreshMinutes, 0);
    expect(InfoCardConfig.fromJson({
      'id': 'enabled',
      'kind': 'feed',
      'title': '新闻',
      'refreshMinutes': 60,
    }).refreshMinutes, 60);
  });

  test('cache snapshot round-trips parsed display fields', () {
    final snapshot = InfoCardSnapshot(
      fetchedAt: DateTime.fromMillisecondsSinceEpoch(123456789),
      items: const [HotItem('标题', 'https://example.com')],
    );
    final decoded = InfoCardSnapshot.fromJson(snapshot.toJson());
    expect(decoded.fetchedAt.millisecondsSinceEpoch, 123456789);
    expect(decoded.items.single.title, '标题');
  });
  test('RSS 2.0 extracts titles, dates and HTTPS item URLs', () {
    final snapshot = extractFeedSnapshot(
      '''<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel><title>News</title>
  <item>
    <title>Article &amp; update</title>
    <link>https://example.com/first</link>
    <pubDate>Sun, 25 Oct 2026 09:00:00 GMT</pubDate>
    <description><![CDATA[<script>alert(1)</script>]]></description>
  </item>
  <item><title>Insecure link</title><link>http://example.org/unsafe</link></item>
</channel></rss>
''',
      Uri.parse('https://example.com/feed.xml'),
    );
    expect(snapshot.items.length, 2);
    expect(snapshot.items.first.title, 'Article & update');
    expect(snapshot.items.first.url, 'https://example.com/first');
    expect(snapshot.items.first.published, contains('25 Oct 2026'));
    expect(snapshot.items.last.url, isNull);
  });

  test('Atom 1.0 selects alternate link and resolves relative HTTPS URL', () {
    final snapshot = extractFeedSnapshot(
      '''
<feed xmlns="http://www.w3.org/2005/Atom">
  <title>Feed</title>
  <entry>
    <title>Release notes</title>
    <link rel="self" href="https://example.com/api/v1"/>
    <link rel="alternate" href="/blog/123"/>
    <updated>2026-10-25T10:00:00Z</updated>
  </entry>
</feed>
''',
      Uri.parse('https://example.com/feed.atom'),
    );
    expect(snapshot.items.single.title, 'Release notes');
    expect(snapshot.items.single.url, 'https://example.com/blog/123');
    expect(snapshot.items.single.published, '2026-10-25T10:00:00Z');
  });

  test('RSS 1.0 RDF returns entries', () {
    final snapshot = extractFeedSnapshot(
      '''
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
         xmlns="http://purl.org/rss/1.0/">
  <channel><title>RSS One</title></channel>
  <item><title>Post One</title><link>https://example.org/post</link></item>
</rdf:RDF>
''',
      Uri.parse('https://example.org/rss'),
    );
    expect(snapshot.items.single.title, 'Post One');
  });

  test('RSS limits display to ten and skips missing titles', () {
    final xmlItems = [
      '<item><description>no title</description></item>',
      for (var i = 0; i < 20; i++)
        '<item><title>Headline ' + i.toString() + '</title></item>',
    ].join();
    final snapshot = extractFeedSnapshot(
      '<rss><channel>' + xmlItems + '</channel></rss>',
      Uri.parse('https://example.org/rss'),
    );
    expect(snapshot.items.length, 10);
    expect(snapshot.items.first.title, 'Headline 0');
  });

  test('unexpected XML root and broken feeds are rejected', () {
    final uri = Uri.parse('https://example.org/rss');
    expect(() => extractFeedSnapshot('<html/>', uri),
        throwsFormatException);
    expect(() => extractFeedSnapshot('<rss><channel>', uri),
        throwsFormatException);
    expect(() => extractFeedSnapshot(
        '<!DOCTYPE rss [<!ENTITY evil "unsafe">]><rss/>', uri),
        throwsFormatException);
  });

  test('RSS card config and cached dates round-trip', () {
    const feed = InfoCardConfig(
      id: 'rss-1',
      kind: InfoCardKind.feed,
      title: 'Science RSS',
      endpoint: 'https://example.com/feed.xml',
      refreshMinutes: 60,
    );
    final restored = InfoCardConfig.fromJson(feed.toJson());
    expect(restored.kind, InfoCardKind.feed);
    expect(restored.endpoint, feed.endpoint);
    final cached = InfoCardSnapshot.fromJson(InfoCardSnapshot(
      fetchedAt: DateTime.fromMillisecondsSinceEpoch(123456),
      items: const [HotItem('Post', 'https://example.com/a',
          published: '2026-10-25')],
    ).toJson());
    expect(cached.items.single.published, '2026-10-25');
  });

}
