import 'dart:convert';
import 'dart:io';

import 'package:shared_preferences/shared_preferences.dart';
import 'package:xml/xml.dart';

import 'info_cards_repository.dart';

/// Article identity is a stable, compact checksum of the article URL (or a
/// title + publish-time fallback). Only checksums are stored, never full URLs.
String feedReadKey(HotItem item) {
  final identity = (item.url?.isNotEmpty ?? false)
      ? item.url!
      : '${item.title}\u001f${item.published ?? ''}';
  var a = 2166136261;
  var b = 2166136261 ^ 0x9e3779b9;
  for (final byte in utf8.encode(identity)) {
    a = ((a ^ byte) * 16777619) & 0xffffffff;
    b = ((b ^ byte) * 16777619) & 0xffffffff;
  }
  return a.toRadixString(16).padLeft(8, '0') +
      b.toRadixString(16).padLeft(8, '0');
}

/// Bounded local-only read markers. Never shared with the Home/Router prefs.
class FeedReadRepository {
  static const _key = 'omniflow_rss_read_v1';
  static const maxPerFeed = 60;

  Future<Map<String, Set<String>>> load() async {
    final prefs = await SharedPreferences.getInstance();
    try {
      final raw = prefs.getString(_key) ?? '{}';
      if (raw.length > 96 * 1024) return {};
      final decoded = jsonDecode(raw);
      if (decoded is! Map<String, dynamic>) return {};
      return {
        for (final entry in decoded.entries.take(InfoCardRepository.maxCards))
          if (entry.value is List &&
              entry.key.length <= 120)
            entry.key: (entry.value as List)
                .whereType<String>()
                .where((key) => RegExp(r'^[a-f0-9]{16}$').hasMatch(key))
                .take(maxPerFeed).toSet(),
      };
    } catch (_) {
      return {};
    }
  }

  Future<void> save(Map<String, Set<String>> state) async {
    final prefs = await SharedPreferences.getInstance();
    final capped = <String, List<String>>{
      for (final entry in state.entries.take(InfoCardRepository.maxCards))
        if (entry.key.length <= 120)
          entry.key: entry.value
              .where((key) => RegExp(r'^[a-f0-9]{16}$').hasMatch(key))
              .take(maxPerFeed).toList(),
    };
    final encoded = jsonEncode(capped);
    if (utf8.encode(encoded).length > 96 * 1024) {
      throw const FormatException('订阅已读记录超过本地限制');
    }
    if (!await prefs.setString(_key, encoded)) {
      throw const FileSystemException('订阅已读记录保存失败');
    }
  }
}

class OpmlFeed {
  const OpmlFeed(this.title, this.endpoint, {this.folder = '未分类'});
  final String title;
  final String endpoint;
  final String folder;
}

bool _validOpmlEndpoint(String endpoint) {
  if (endpoint.length > 2048) return false;
  final uri = Uri.tryParse(endpoint);
  return uri != null &&
      uri.scheme == 'https' &&
      uri.host.isNotEmpty &&
      uri.userInfo.isEmpty &&
      uri.fragment.isEmpty &&
      (!uri.hasPort || uri.port == 443);
}

/// Parse OPML locally; no external DTD, scripts, referenced files or HTTP.
List<OpmlFeed> parseOpmlFeeds(String raw) {
  if (utf8.encode(raw).length > 256 * 1024) {
    throw const FormatException('OPML 文件超过 256 KiB');
  }
  if (RegExp(r'<!\s*(?:DOCTYPE|ENTITY)', caseSensitive: false).hasMatch(raw)) {
    throw const FormatException('不支持包含 DTD 或 ENTITY 的 OPML');
  }
  final XmlDocument document;
  try {
    document = XmlDocument.parse(raw);
  } on XmlException {
    throw const FormatException('OPML XML 格式错误');
  }
  if (document.rootElement.name.local != 'opml') {
    throw const FormatException('不是 OPML 订阅文件');
  }
  final body = document.rootElement.childElements
      .where((e) => e.name.local == 'body').firstOrNull;
  if (body == null) throw const FormatException('OPML 缺少 body');
  final seen = <String>{};
  final feeds = <OpmlFeed>[];
  var count = 0;
  var feedCount = 0;
  void visit(XmlElement parent, String folder, int depth) {
    if (depth > 12) throw const FormatException('OPML 文件夹嵌套过深');
    for (final node in parent.childElements) {
      if (node.name.local != 'outline') continue;
      count++;
      // Exported OPML also contains folder outlines. Keep their bounded
      // budget separate so 200 feeds in 200 folders can be read back.
      if (count > 400) throw const FormatException('OPML 包含过多条目');
      final title = (node.getAttribute('title') ??
          node.getAttribute('text') ?? '').trim();
      final url = node.getAttribute('xmlUrl')?.trim();
      if (url != null && ++feedCount > 200) {
        throw const FormatException('OPML 包含过多订阅');
      }
      if (url != null && _validOpmlEndpoint(url)) {
        final normalized = Uri.parse(url).toString();
        if (!seen.add(normalized)) continue;
        final name = title.isEmpty ? Uri.parse(url).host : title;
        feeds.add(OpmlFeed(
          name.length > 80 ? name.substring(0, 80) : name, normalized,
          folder: folder.length > 40 ? folder.substring(0, 40) : folder,
        ));
      } else if (url == null) {
        visit(node, title.isEmpty ? folder : title, depth + 1);
      }
    }
  }
  visit(body, '未分类', 0);
  return feeds;
}

String exportOpmlFeeds(Iterable<InfoCardConfig> cards) {
  final builder = XmlBuilder();
  builder.processing('xml', 'version="1.0" encoding="UTF-8"');
  builder.element('opml', attributes: {'version': '2.0'}, nest: () {
    builder.element('head', nest: () {
      builder.element('title', nest: 'OmniFlow RSS subscriptions');
    });
    builder.element('body', nest: () {
      final groups = <String, List<InfoCardConfig>>{};
      for (final card in cards) {
        if (card.kind != InfoCardKind.feed ||
            !_validOpmlEndpoint(card.endpoint)) continue;
        groups.putIfAbsent(card.folder, () => []).add(card);
      }
      for (final folder in groups.entries) {
        builder.element('outline', attributes: {'text': folder.key}, nest: () {
          for (final card in folder.value) {
            builder.element('outline', attributes: {
              'type': 'rss',
              'title': card.title,
              'text': card.title,
              'xmlUrl': card.endpoint,
            });
          }
        });
      }

    });
  });
  return builder.buildDocument().toXmlString(pretty: true);
}
