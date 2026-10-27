import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/content_capture_identity.dart';

void main() {
  test('RSS key is stable and scoped to the feed identity', () {
    final original = rssSourceKey('https://feed.example/a', 'https://news.example/1');
    expect(original, rssSourceKey('https://feed.example/a', 'https://news.example/1'));
    expect(original, isNot(rssSourceKey('https://feed.example/b', 'https://news.example/1')));
    expect(original, isNot(rssSourceKey('https://feed.example/a', 'https://news.example/2')));
  });

  test('length-prefix makes URL delimiters unambiguous', () {
    expect(rssSourceKey('https://f.example/a', '|https://n.example/x'),
        isNot(rssSourceKey('https://f.example/a|', 'https://n.example/x')));
  });

  test('rejects invalid source keys before writing', () {
    expect(() => rssSourceKey('', 'https://n.example/1'), throwsFormatException);
    expect(() => rssSourceKey('https://f.example/feed\n', 'https://n.example/1'),
        throwsFormatException);
    expect(() => rssSourceKey('https://f.example/feed', List.filled(17000, 'x').join()),
        throwsFormatException);
  });
}
