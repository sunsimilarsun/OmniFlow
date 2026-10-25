import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:omniflow/src/services/feed_reader_repository.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';

void main() {
  test('read identity persists for same URL across refreshes', () {
    const a = HotItem('Headline A', 'https://example.org/post/42');
    const b = HotItem('Changed headline', 'https://example.org/post/42');
    expect(feedReadKey(a), feedReadKey(b));
    expect(feedReadKey(a), isNot(feedReadKey(
        const HotItem('Another', 'https://example.org/post/43'))));
    expect(feedReadKey(const HotItem('No URL', null, published:'2026-10-25')),
        feedReadKey(const HotItem('No URL', null, published:'2026-10-25')));
  });

  test('read states are isolated by feed and survive local reload', () async {
    SharedPreferences.setMockInitialValues({});
    final repository = FeedReadRepository();
    final id = feedReadKey(const HotItem('First', 'https://example.com/a'));
    await repository.save({'feed-a': {id}, 'feed-b': <String>{}});
    final states = await repository.load();
    expect(states['feed-a'], contains(id));
    expect(states['feed-b'], isEmpty);
    expect(states['feed-other'], isNull);
  });

  test('nested OPML parses safely and deduplicates public HTTPS feeds', () {
    final feeds = parseOpmlFeeds('''
<opml version="2.0"><head/><body>
 <outline text="News">
   <outline text="One" xmlUrl="https://example.org/rss"/>
   <outline title="Duplicate" xmlUrl="https://example.org/rss"/>
   <outline text="Local" xmlUrl="http://127.0.0.1/rss"/>
   <outline text="Other" xmlUrl="https://other.org/feed"/>
 </outline>
</body></opml>''');
    expect(feeds.length, 2);
    expect(feeds.first.title, 'One');
    expect(feeds.first.folder, 'News');
    expect(feeds.last.endpoint, 'https://other.org/feed');
  });

  test('OPML rejects malicious or malformed XML and oversized content', () {
    expect(() => parseOpmlFeeds('<!DOCTYPE opml><opml/>'), throwsFormatException);
    expect(() => parseOpmlFeeds('<opml><body>'), throwsFormatException);
    expect(() => parseOpmlFeeds('<foo/>'), throwsFormatException);
    expect(() => parseOpmlFeeds(List.filled(10, 'a').join()), throwsFormatException);
  });

  test('OPML export escapes titles and round trips feeds', () {
    final xml = exportOpmlFeeds(const [
      InfoCardConfig(id: 'a', kind: InfoCardKind.feed,
        title: 'Science & Math', endpoint: 'https://example.org/rss'),
      InfoCardConfig(id: 'b', kind: InfoCardKind.note, title:'Ignore me'),
    ]);
    expect(xml, contains('Science &amp; Math'));
    final imported = parseOpmlFeeds(xml);
    expect(imported.length, 1);
    expect(imported.single.title, 'Science & Math');
    expect(imported.single.folder, '未分类');
  });
}
