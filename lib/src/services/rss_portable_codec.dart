import 'dart:convert';

import 'package:xml/xml.dart';

import 'feed_reader_repository.dart';
import 'info_cards_repository.dart';

const portableRssOpmlPath = 'RSS/subscriptions.opml';
const portableRssReadStatePath = 'RSS/read-state.json';
const portableRssRulesPath = 'RSS/rules.json';

const _maxSubscriptions = 200;
const _maxReadPerFeed = FeedReadRepository.maxPerFeed;

enum PortableRssIdentityOrigin { stored, derivedFromUrl }

class PortableRssSubscription {
  const PortableRssSubscription({
    required this.id,
    required this.title,
    required this.endpoint,
    this.folder = '未分类',
    this.enabled = true,
    this.refreshMinutes = 30,
    this.identityOrigin = PortableRssIdentityOrigin.stored,
  });

  final String id;
  final String title;
  final String endpoint;
  final String folder;
  final bool enabled;
  final int refreshMinutes;
  /// Without OmniFlow ID, external OPML has only a derived candidate ID.
  /// B2 MUST NOT merge it with existing read-state without user review.
  final PortableRssIdentityOrigin identityOrigin;

  void validate() {
    if (id.isEmpty || id.length > 120 || title.isEmpty ||
        title.length > 80 || folder.isEmpty || folder.length > 40 ||
        _control(id) || _control(title) || _control(folder) ||
        _looksLikeSecret(title) || _looksLikeSecret(folder) ||
        !const [0, 15, 30, 60].contains(refreshMinutes)) {
      throw const FormatException('RSS 订阅属性无效');
    }
    _publicFeedUri(endpoint);
  }
}

/// OPML extension attributes are additive; the existing parseOpmlFeeds
/// continues to understand the result, while OmniFlow keeps stable IDs.
class RssPortableOpmlCodec {
  static List<PortableRssSubscription> fromLegacyCards(
      Iterable<InfoCardConfig> cards) {
    final result = <PortableRssSubscription>[];
    for (final card in cards) {
      if (card.kind != InfoCardKind.feed) continue;
      // An empty V1 ID cannot be mapped back to its read-state key safely.
      if (card.id.isEmpty) {
        throw const FormatException('旧 RSS 缺少稳定 ID，需保留原库人工核对');
      }
      result.add(PortableRssSubscription(
        id: card.id,
        // OPML requires a display title. Full V1 source with an empty title
        // remains preserved in Config/info-cards-legacy.json.
        title: card.title.isEmpty ? Uri.parse(card.endpoint).host : card.title,
        endpoint: card.endpoint,
        folder: card.folder.isEmpty ? '未分类' : card.folder,
        refreshMinutes: card.refreshMinutes,
      ));
    }
    _validateSubscriptions(result);
    return result;
  }

  static String encode(List<PortableRssSubscription> subscriptions) {
    _validateSubscriptions(subscriptions);
    final groups = <String, List<PortableRssSubscription>>{};
    for (final feed in subscriptions) {
      groups.putIfAbsent(feed.folder, () => []).add(feed);
    }
    final builder = XmlBuilder();
    builder.processing('xml', 'version="1.0" encoding="UTF-8"');
    builder.element('opml', attributes: {'version': '2.0'}, nest: () {
      builder.element('head', nest: () {
        builder.element('title', nest: 'OmniFlow RSS subscriptions');
      });
      builder.element('body', nest: () {
        for (final group in groups.entries) {
          builder.element('outline', attributes: {'text': group.key},
              nest: () {
            for (final feed in group.value) {
              builder.element('outline', attributes: {
                'type': 'rss',
                'text': feed.title,
                'title': feed.title,
                'xmlUrl': feed.endpoint,
                'omniflowId': feed.id,
                'omniflowIdentityOrigin': feed.identityOrigin.name,
                'omniflowEnabled': feed.enabled ? 'true' : 'false',
                'omniflowRefreshMinutes': feed.refreshMinutes.toString(),
              });
            }
          });
        }
      });
    });
    final encoded = builder.buildDocument().toXmlString(pretty: true);
    if (utf8.encode(encoded).length > 256 * 1024) {
      throw const FormatException('RSS OPML 超过 256 KiB');
    }
    return encoded;
  }

  static List<PortableRssSubscription> decode(String raw) {
    // Reuse the existing bounded, no-DOCTYPE/no-ENTITY OPML preflight.
    parseOpmlFeeds(raw);
    final doc = XmlDocument.parse(raw);
    final body = doc.rootElement.childElements
        .where((element) => element.name.local == 'body').first;
    final result = <PortableRssSubscription>[];
    var outlines = 0;
    void visit(XmlElement parent, String folder, int depth) {
      if (depth > 12) throw const FormatException('OPML 文件夹过深');
      for (final node in parent.childElements) {
        if (node.name.local != 'outline') continue;
        if (++outlines > _maxSubscriptions) {
          throw const FormatException('OPML 条目超过上限');
        }
        final url = node.getAttribute('xmlUrl');
        final title = (node.getAttribute('title') ??
                node.getAttribute('text') ?? '').trim();
        if (url == null) {
          visit(node, title.isEmpty ? folder : title, depth + 1);
          continue;
        }
        // Do not silently ignore malformed or duplicate entries as a normal
        // OPML importer might; this is a lossless migration candidate.
        final endpoint = _publicFeedUri(url.trim()).toString();
        final importedId = node.getAttribute('omniflowId');
        final id = importedId ??
            'rss-${feedReadKey(HotItem('', endpoint))}';
        final origin = node.getAttribute('omniflowIdentityOrigin');
        if (origin != null && !PortableRssIdentityOrigin.values.any(
            (value) => value.name == origin)) {
          throw const FormatException('OPML 来源身份字段无效');
        }
        if (importedId == null &&
            origin == PortableRssIdentityOrigin.stored.name) {
          throw const FormatException('OPML 声称原始身份但缺少 ID');
        }
        final identityOrigin = origin == null
            ? (importedId == null
                ? PortableRssIdentityOrigin.derivedFromUrl
                : PortableRssIdentityOrigin.stored)
            : PortableRssIdentityOrigin.values.firstWhere(
                (value) => value.name == origin);
        final enabled = node.getAttribute('omniflowEnabled') ?? 'true';
        if (enabled != 'true' && enabled != 'false') {
          throw const FormatException('OPML 订阅启停值无效');
        }
        final refresh = node.getAttribute('omniflowRefreshMinutes') ?? '30';
        final refreshMinutes = int.tryParse(refresh);
        if (refreshMinutes == null) {
          throw const FormatException('OPML 刷新值无效');
        }
        result.add(PortableRssSubscription(
          id: id,
          title: title.isEmpty ? Uri.parse(endpoint).host : title,
          endpoint: endpoint,
          folder: folder,
          enabled: enabled == 'true',
          refreshMinutes: refreshMinutes,
          identityOrigin: identityOrigin,
        ));
      }
    }
    visit(body, '未分类', 0);
    _validateSubscriptions(result);
    return result;
  }
}

void _validateSubscriptions(List<PortableRssSubscription> subscriptions) {
  if (subscriptions.length > _maxSubscriptions) {
    throw const FormatException('RSS 订阅数量超过限制');
  }
  final ids = <String>{};
  for (final feed in subscriptions) {
    feed.validate();
    // Different source IDs may deliberately subscribe to the same URL in
    // separate folders; their read-state must remain independent.
    if (!ids.add(feed.id)) {
      throw const FormatException('RSS 订阅 ID 重复');
    }
  }
}

class PortableRssArticleIdentity {
  const PortableRssArticleIdentity({
    required this.readKey,
    this.guid,
    this.url,
  });

  final String readKey;
  /// Existing HotItem/FeedReadRepository does not contain a GUID. Do not
  /// fabricate one during V1 migration; this field is for newer sources.
  final String? guid;
  final String? url;

  Map<String, Object?> toJson() => {
        'readKey': readKey, 'guid': guid, 'url': url,
      };

  factory PortableRssArticleIdentity.fromJson(Map<String, dynamic> raw) {
    _onlyKeys(raw, const {'readKey', 'guid', 'url'});
    final article = PortableRssArticleIdentity(
      readKey: _string(raw['readKey'], '文章已读标记'),
      guid: _optionalString(raw['guid'], '文章 GUID'),
      url: _optionalString(raw['url'], '文章地址'),
    );
    article.validate();
    return article;
  }

  void validate() {
    _readKey(readKey);
    if ((guid == null || guid!.isEmpty) && (url == null || url!.isEmpty)) {
      throw const FormatException('文章身份必须包含 GUID 或 URL');
    }
    if (guid != null &&
        (guid!.isEmpty || guid!.length > 512 || _control(guid!) ||
            _looksLikeSecret(guid!))) {
      throw const FormatException('文章 GUID 无效');
    }
    if (url != null) _publicFeedUri(url!);
  }
}

class PortableRssReadEntry {
  const PortableRssReadEntry({
    required this.sourceId,
    required this.readKeys,
    this.articles = const [],
  });

  final String sourceId;
  final List<String> readKeys;
  final List<PortableRssArticleIdentity> articles;

  Map<String, Object?> toJson() => {
        'sourceId': sourceId, 'readKeys': readKeys,
        'articles': articles.map((article) => article.toJson()).toList(),
      };

  void validate() {
    _sourceId(sourceId);
    if (readKeys.length > _maxReadPerFeed ||
        articles.length > _maxReadPerFeed ||
        readKeys.toSet().length != readKeys.length) {
      throw const FormatException('RSS 已读标记超出限制或重复');
    }
    for (final key in readKeys) {
      _readKey(key);
    }
    final seenGuids = <String>{};
    final seenArticleKeys = <String>{};
    for (final article in articles) {
      article.validate();
      if (!readKeys.contains(article.readKey) ||
          !seenArticleKeys.add(article.readKey) ||
          (article.guid != null && !seenGuids.add(article.guid!))) {
        throw const FormatException('RSS 文章身份冲突或未标记已读');
      }
    }
  }

  factory PortableRssReadEntry.fromJson(Map<String, dynamic> raw) {
    _onlyKeys(raw, const {'sourceId', 'readKeys', 'articles'});
    final articles = _maps(raw['articles'], '文章身份');
    final markers = raw['readKeys'];
    if (markers is! List || markers.any((key) => key is! String)) {
      throw const FormatException('RSS 已读键结构错误');
    }
    final entry = PortableRssReadEntry(
      sourceId: _string(raw['sourceId'], '订阅 ID'),
      readKeys: markers.cast<String>(),
      articles: articles.map(PortableRssArticleIdentity.fromJson).toList(),
    );
    entry.validate();
    return entry;
  }
}

class RssPortableReadState {
  const RssPortableReadState(this.entries);

  static const format = 'omniflow.rss-read-state.v1';
  static const maxBytes = 96 * 1024;
  final List<PortableRssReadEntry> entries;

  /// Audits raw V1 storage before FeedReadRepository.load silently caps
  /// source count, read count, non-hex keys and malformed entries.
  /// Raw SharedPreferences source is never deleted or rewritten.
  factory RssPortableReadState.fromRawLegacy(String raw) {
    final parsed = _decodeObject(raw, maxBytes);
    // FeedReadRepository.save uses compact jsonEncode. Enforce canonical
    // source bytes before jsonDecode can hide duplicate top-level feed keys.
    if (jsonEncode(parsed) != raw.trim()) {
      throw const FormatException('旧 RSS 已读 JSON 有重复键或非规范数据');
    }
    if (parsed.length > InfoCardRepository.maxCards) {
      throw const FormatException('旧 RSS 已读来源数超过 12');
    }
    final entries = <PortableRssReadEntry>[];
    for (final pair in parsed.entries) {
      final keys = pair.value;
      if (keys is! List || keys.length > _maxReadPerFeed ||
          keys.any((value) => value is! String)) {
        throw const FormatException('旧 RSS 已读标记格式或容量异常');
      }
      final strings = keys.cast<String>();
      if (strings.toSet().length != strings.length) {
        throw const FormatException('旧 RSS 已读标记重复，拒绝有损读取');
      }
      entries.add(PortableRssReadEntry(
        sourceId: pair.key, readKeys: strings,
      ));
    }
    final result = RssPortableReadState(entries);
    result.validate();
    return result;
  }

  factory RssPortableReadState.fromLegacy(Map<String, Set<String>> data) {
    final value = RssPortableReadState([
      for (final item in data.entries)
        PortableRssReadEntry(
          sourceId: item.key, readKeys: item.value.toList(),
        ),
    ]);
    value.validate();
    return value;
  }

  Map<String, Set<String>> toLegacy() => {
        for (final entry in entries)
          entry.sourceId: entry.readKeys.toSet(),
      };

  void validate() {
    if (entries.length > _maxSubscriptions) {
      throw const FormatException('RSS 已读来源过多');
    }
    final ids = <String>{};
    for (final entry in entries) {
      entry.validate();
      if (!ids.add(entry.sourceId)) {
        throw const FormatException('RSS 已读来源 ID 重复');
      }
    }
  }

  String encode() {
    validate();
    final encoded = jsonEncode({
      'format': format, 'schemaVersion': 1,
      'feeds': entries.map((entry) => entry.toJson()).toList(),
    });
    if (utf8.encode(encoded).length > maxBytes) {
      throw const FormatException('RSS 已读文件超过 96 KiB');
    }
    return encoded;
  }

  factory RssPortableReadState.decode(String text) {
    final json = _decodeObject(text, maxBytes);
    _onlyKeys(json, const {'format', 'schemaVersion', 'feeds'});
    if (json['format'] != format || json['schemaVersion'] != 1) {
      throw const FormatException('RSS 已读格式版本无效');
    }
    final result = RssPortableReadState([
      for (final value in _maps(json['feeds'], '已读订阅'))
        PortableRssReadEntry.fromJson(value),
    ]);
    result.validate();
    return result;
  }
}

class PortableRssKeywordRule {
  const PortableRssKeywordRule({
    required this.sourceId,
    this.includeKeywords = const [],
    this.excludeKeywords = const [],
    this.blockedReadKeys = const [],
  });

  final String sourceId;
  /// Plain substring matching, NOT executable regular expressions or XPath.
  final List<String> includeKeywords;
  final List<String> excludeKeywords;
  final List<String> blockedReadKeys;

  Map<String, Object?> toJson() => {
        'sourceId': sourceId,
        'includeKeywords': includeKeywords,
        'excludeKeywords': excludeKeywords,
        'blockedReadKeys': blockedReadKeys,
      };

  void validate() {
    _sourceId(sourceId);
    if (includeKeywords.length > 20 || excludeKeywords.length > 20 ||
        blockedReadKeys.length > _maxReadPerFeed) {
      throw const FormatException('RSS 规则容量超出限制');
    }
    for (final group in [includeKeywords, excludeKeywords]) {
      if (group.map((text) => text.toLowerCase()).toSet().length !=
          group.length) {
        throw const FormatException('RSS 关键词重复');
      }
      for (final word in group) {
        if (word.trim().isEmpty || word.length > 80 ||
            _control(word) || _looksLikeSecret(word)) {
          throw const FormatException('RSS 关键词无效');
        }
      }
    }
    if (blockedReadKeys.toSet().length != blockedReadKeys.length) {
      throw const FormatException('RSS 屏蔽键重复');
    }
    for (final key in blockedReadKeys) {
      _readKey(key);
    }
  }

  bool accepts({required String title, required String readKey}) {
    final text = title.toLowerCase();
    return !blockedReadKeys.contains(readKey) &&
        (includeKeywords.isEmpty ||
            includeKeywords.any((word) => text.contains(word.toLowerCase()))) &&
        !excludeKeywords.any((word) => text.contains(word.toLowerCase()));
  }

  factory PortableRssKeywordRule.fromJson(Map<String, dynamic> json) {
    _onlyKeys(json, const {
      'sourceId', 'includeKeywords', 'excludeKeywords', 'blockedReadKeys',
    });
    final entry = PortableRssKeywordRule(
      sourceId: _string(json['sourceId'], '规则来源 ID'),
      includeKeywords: _strings(json['includeKeywords'], '包含关键词'),
      excludeKeywords: _strings(json['excludeKeywords'], '排除关键词'),
      blockedReadKeys: _strings(json['blockedReadKeys'], '屏蔽键'),
    );
    entry.validate();
    return entry;
  }
}

class RssPortableRules {
  const RssPortableRules(this.rules);

  static const format = 'omniflow.rss-rules.v1';
  final List<PortableRssKeywordRule> rules;

  void validate() {
    if (rules.length > _maxSubscriptions) {
      throw const FormatException('RSS 规则来源过多');
    }
    final ids = <String>{};
    for (final rule in rules) {
      rule.validate();
      if (!ids.add(rule.sourceId)) {
        throw const FormatException('RSS 规则来源 ID 重复');
      }
    }
  }

  String encode() {
    validate();
    final encoded = jsonEncode({
      'format': format, 'schemaVersion': 1,
      'rules': rules.map((entry) => entry.toJson()).toList(),
    });
    if (utf8.encode(encoded).length > 96 * 1024) {
      throw const FormatException('RSS 规则文件超过 96 KiB');
    }
    return encoded;
  }

  factory RssPortableRules.decode(String text) {
    final json = _decodeObject(text, 96 * 1024);
    _onlyKeys(json, const {'format', 'schemaVersion', 'rules'});
    if (json['format'] != format || json['schemaVersion'] != 1) {
      throw const FormatException('RSS 规则版本无效');
    }
    final result = RssPortableRules([
      for (final raw in _maps(json['rules'], 'RSS 规则'))
        PortableRssKeywordRule.fromJson(raw),
    ]);
    result.validate();
    return result;
  }
}

Uri _publicFeedUri(String raw) {
  if (raw.isEmpty || raw.length > 2048 || _control(raw)) {
    throw const FormatException('RSS URL 无效');
  }
  final uri = Uri.tryParse(raw);
  if (uri == null || uri.scheme != 'https' || uri.host.isEmpty ||
      uri.userInfo.isNotEmpty || uri.hasFragment || uri.hasQuery ||
      (uri.hasPort && uri.port != 443) ||
      uri.host.toLowerCase() == 'localhost' || uri.host.endsWith('.') ||
      RegExp(r'\.(local|internal|test|invalid|localhost)$',
          caseSensitive: false).hasMatch(uri.host) ||
      uri.pathSegments.any((segment) =>
          RegExp(r'^[A-Za-z0-9_-]{48,}
    // Query strings and opaque signed paths are intentionally refused. Never
    // strip them and falsely claim the resulting feed can be restored.
    throw const FormatException('RSS URL 含不安全的地址或查询信息');
  }
  return uri;
}

bool _looksLikeSecret(String value) => RegExp(
  r'(Bearer\s+\S{8,}|(?:sk-|ghp_|github_pat_)[A-Za-z0-9_-]{12,})',
  caseSensitive: false,
).hasMatch(value);

void _sourceId(String id) {
  if (id.isEmpty || id.length > 120 || _control(id)) {
    throw const FormatException('RSS 来源 ID 无效');
  }
}

void _readKey(String key) {
  if (!RegExp(r'^[0-9a-f]{16}$').hasMatch(key)) {
    throw const FormatException('RSS 已读键无效');
  }
}

bool _control(String text) =>
    text.codeUnits.any((code) => code < 32 || code == 127);

String _string(Object? raw, String label) {
  if (raw is String) return raw;
  throw FormatException('$label 不是字符串');
}

String? _optionalString(Object? raw, String label) =>
    raw == null ? null : _string(raw, label);

List<String> _strings(Object? raw, String label) {
  if (raw is! List || raw.any((value) => value is! String)) {
    throw FormatException('$label 必须是字符串列表');
  }
  return raw.cast<String>();
}

Map<String, dynamic> _decodeObject(String input, int maxBytes) {
  if (utf8.encode(input).length > maxBytes) {
    throw const FormatException('开放 RSS 配置文件过大');
  }
  Object? decoded;
  try {
    decoded = jsonDecode(input);
  } on FormatException {
    throw const FormatException('开放 RSS 配置不是有效 JSON');
  }
  if (decoded is! Map<String, dynamic>) {
    throw const FormatException('开放 RSS 配置根节点无效');
  }
  return decoded;
}

List<Map<String, dynamic>> _maps(Object? raw, String label) {
  if (raw is! List || raw.any((entry) => entry is! Map<String, dynamic>)) {
    throw FormatException('$label 必须为对象列表');
  }
  return raw.cast<Map<String, dynamic>>();
}

void _onlyKeys(Map<String, dynamic> data, Set<String> allowed) {
  for (final key in data.keys) {
    if (!allowed.contains(key)) {
      throw const FormatException('RSS 配置含未知或敏感字段');
    }
  }
}
).hasMatch(segment) ||
          _looksLikeSecret(segment)) ||
      RegExp(r'(^|[/_-])(token|api[-_]?key|credential|secret|signature|sig)([/_-]|$)',
          caseSensitive: false).hasMatch(uri.path)) {
    // Query strings and opaque signed paths are intentionally refused. Never
    // strip them and falsely claim the resulting feed can be restored.
    throw const FormatException('RSS URL 含不安全的地址或查询信息');
  }
  return uri;
}

void _sourceId(String id) {
  if (id.isEmpty || id.length > 120 || _control(id)) {
    throw const FormatException('RSS 来源 ID 无效');
  }
}

void _readKey(String key) {
  if (!RegExp(r'^[0-9a-f]{16}$').hasMatch(key)) {
    throw const FormatException('RSS 已读键无效');
  }
}

bool _control(String text) =>
    text.codeUnits.any((code) => code < 32 || code == 127);

String _string(Object? raw, String label) {
  if (raw is String) return raw;
  throw FormatException('$label 不是字符串');
}

String? _optionalString(Object? raw, String label) =>
    raw == null ? null : _string(raw, label);

List<String> _strings(Object? raw, String label) {
  if (raw is! List || raw.any((value) => value is! String)) {
    throw FormatException('$label 必须是字符串列表');
  }
  return raw.cast<String>();
}

Map<String, dynamic> _decodeObject(String input, int maxBytes) {
  if (utf8.encode(input).length > maxBytes) {
    throw const FormatException('开放 RSS 配置文件过大');
  }
  Object? decoded;
  try {
    decoded = jsonDecode(input);
  } on FormatException {
    throw const FormatException('开放 RSS 配置不是有效 JSON');
  }
  if (decoded is! Map<String, dynamic>) {
    throw const FormatException('开放 RSS 配置根节点无效');
  }
  return decoded;
}

List<Map<String, dynamic>> _maps(Object? raw, String label) {
  if (raw is! List || raw.any((entry) => entry is! Map<String, dynamic>)) {
    throw FormatException('$label 必须为对象列表');
  }
  return raw.cast<Map<String, dynamic>>();
}

void _onlyKeys(Map<String, dynamic> data, Set<String> allowed) {
  for (final key in data.keys) {
    if (!allowed.contains(key)) {
      throw const FormatException('RSS 配置含未知或敏感字段');
    }
  }
}
