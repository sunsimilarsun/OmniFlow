import 'dart:convert';

/// Distinguishes identical item links in different RSS feeds. Length-prefixing
/// the UTF-8 feed identity avoids collisions from URL delimiter characters.
/// This is a source identity, not a claim that a GUID is globally unique.
String rssSourceKey(String feedEndpoint, String articleUrl) {
  if (feedEndpoint.trim().isEmpty || articleUrl.trim().isEmpty) {
    throw const FormatException('缺少 RSS 来源身份或文章链接');
  }
  final feedBytes = utf8.encode(feedEndpoint);
  final key = 'rss:v1:${feedBytes.length}:$feedEndpoint$articleUrl';
  if (utf8.encode(key).length > 16384 ||
      key.runes.any((point) => point < 32 || point == 127)) {
    throw const FormatException('RSS 来源身份不符合内容库约束');
  }
  return key;
}
