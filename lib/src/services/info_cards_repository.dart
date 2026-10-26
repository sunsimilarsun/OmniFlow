import 'dart:convert';
import 'dart:io';

import 'package:shared_preferences/shared_preferences.dart';
import 'package:xml/xml.dart';

/// An explicitly configured card. Remote sources use public HTTPS JSON or XML.
enum InfoCardKind { hotlist, quota, note, feed }

class InfoCardConfig {
  const InfoCardConfig({
    required this.id,
    required this.kind,
    required this.title,
    this.endpoint = '',
    this.listPath = 'data',
    this.itemTitlePath = 'title',
    this.itemUrlPath = 'url',
    this.remainingPath = 'data.remaining',
    this.totalPath = 'data.total',
    this.unit = '',
    this.manualRemaining = '',
    this.manualTotal = '',
    this.note = '',
    this.refreshMinutes = 30,
  });

  final String id;
  final InfoCardKind kind;
  final String title;
  final String endpoint;
  final String listPath;
  final String itemTitlePath;
  final String itemUrlPath;
  final String remainingPath;
  final String totalPath;
  final String unit;
  final String manualRemaining;
  final String manualTotal;
  final String note;
  final int refreshMinutes;

  bool get isRemote => kind != InfoCardKind.note && endpoint.trim().isNotEmpty;

  Map<String, Object?> toJson() => {
    'id': id,
    'kind': kind.name,
    'title': title,
    'endpoint': endpoint,
    'listPath': listPath,
    'itemTitlePath': itemTitlePath,
    'itemUrlPath': itemUrlPath,
    'remainingPath': remainingPath,
    'totalPath': totalPath,
    'unit': unit,
    'manualRemaining': manualRemaining,
    'manualTotal': manualTotal,
    'note': note,
    'refreshMinutes': refreshMinutes,
  };

  factory InfoCardConfig.fromJson(Map<String, dynamic> json) {
    final name = json['kind']?.toString() ?? '';
    return InfoCardConfig(
      id: json['id']?.toString() ?? '',
      kind: InfoCardKind.values.firstWhere(
        (kind) => kind.name == name,
        orElse: () => InfoCardKind.note,
      ),
      title: json['title']?.toString() ?? '',
      endpoint: json['endpoint']?.toString() ?? '',
      listPath: json['listPath']?.toString() ?? 'data',
      itemTitlePath: json['itemTitlePath']?.toString() ?? 'title',
      itemUrlPath: json['itemUrlPath']?.toString() ?? 'url',
      remainingPath: json['remainingPath']?.toString() ?? 'data.remaining',
      totalPath: json['totalPath']?.toString() ?? 'data.total',
      unit: json['unit']?.toString() ?? '',
      manualRemaining: json['manualRemaining']?.toString() ?? '',
      manualTotal: json['manualTotal']?.toString() ?? '',
      note: json['note']?.toString() ?? '',
      // The editor only offers these choices. An imported arbitrary integer
      // otherwise trips DropdownButtonFormField's exactly-one-item assertion.
      refreshMinutes: json['refreshMinutes'] is int &&
              const [0, 15, 30, 60].contains(json['refreshMinutes'])
          ? json['refreshMinutes'] as int
          : 30,
    );
  }
}

class HotItem {
  const HotItem(this.title, this.url, {this.published});
  final String title;
  final String? url;
  final String? published;

  Map<String, Object?> toJson() => {
    'title': title,
    'url': url,
    if (published != null) 'published': published,
  };

  factory HotItem.fromJson(Map<String, dynamic> json) =>
      HotItem(
        json['title']?.toString() ?? '',
        json['url']?.toString(),
        published: json['published']?.toString(),
      );
}

class InfoCardSnapshot {
  const InfoCardSnapshot({
    required this.fetchedAt,
    this.remaining,
    this.total,
    this.items = const [],
  });

  final DateTime fetchedAt;
  final String? remaining;
  final String? total;
  final List<HotItem> items;

  Map<String, Object?> toJson() => {
    'fetchedAt': fetchedAt.millisecondsSinceEpoch,
    'remaining': remaining,
    'total': total,
    'items': items.map((item) => item.toJson()).toList(),
  };

  factory InfoCardSnapshot.fromJson(Map<String, dynamic> json) =>
      InfoCardSnapshot(
        fetchedAt: DateTime.fromMillisecondsSinceEpoch(
          (json['fetchedAt'] as num?)?.toInt() ?? 0,
        ),
        remaining: json['remaining']?.toString(),
        total: json['total']?.toString(),
        items: [
          for (final value in (json['items'] is List
              ? json['items'] as List
              : const []))
            if (value is Map<String, dynamic>) HotItem.fromJson(value),
        ],
      );
}

/// A restricted dotted JSON path, e.g. data.items.0.title. No scripts/eval.
Object? readInfoPath(Object? root, String path) {
  if (path.trim().isEmpty) return root;
  Object? current = root;
  for (final part in path.split('.')) {
    if (part.isEmpty) return null;
    if (current is Map) {
      current = current[part];
    } else if (current is List) {
      final index = int.tryParse(part);
      if (index == null || index < 0 || index >= current.length) return null;
      current = current[index];
    } else {
      return null;
    }
  }
  return current;
}

String? safeHotItemUrl(Object? value) {
  final raw = value?.toString();
  if (raw == null || raw.isEmpty || raw.length > 2048) return null;
  final uri = Uri.tryParse(raw);
  if (uri == null ||
      uri.scheme != 'https' ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty) {
    return null;
  }
  return uri.toString();
}

/// Parse and retain only the fields needed for display, not the full response.
InfoCardSnapshot extractInfoSnapshot(
  InfoCardConfig card,
  Object? response, {
  DateTime? fetchedAt,
}) {
  if (card.kind == InfoCardKind.hotlist) {
    final rows = readInfoPath(response, card.listPath);
    if (rows is! List) {
      throw const FormatException('榜单路径未对应 JSON 数组');
    }
    final items = <HotItem>[];
    for (final row in rows.take(10)) {
      final text = readInfoPath(row, card.itemTitlePath)?.toString().trim();
      if (text == null || text.isEmpty) continue;
      items.add(HotItem(
        text.length > 150 ? text.substring(0, 150) : text,
        safeHotItemUrl(readInfoPath(row, card.itemUrlPath)),
      ));
    }
    return InfoCardSnapshot(
      fetchedAt: fetchedAt ?? DateTime.now(),
      items: items,
    );
  }
  if (card.kind == InfoCardKind.quota) {
    final remaining = readInfoPath(response, card.remainingPath);
    if (remaining == null) throw const FormatException('找不到剩余额度字段');
    return InfoCardSnapshot(
      fetchedAt: fetchedAt ?? DateTime.now(),
      remaining: remaining.toString(),
      total: readInfoPath(response, card.totalPath)?.toString(),
    );
  }
  throw const FormatException('手动卡片不需要请求接口');
}

/// Parse RSS 2.0 and Atom 1.0 without running scripts or loading remote XML entities.
///
/// Relative article links resolve against the feed URL. Only resulting HTTPS
/// links are offered for opening. No HTML description or enclosures are loaded.
InfoCardSnapshot extractFeedSnapshot(
  String rawXml,
  Uri feedUri, {
  DateTime? fetchedAt,
}) {
  // Feeds do not require DTDs. Reject them to rule out entity expansion,
  // external declarations and other unsafe XML complexity in user sources.
  if (RegExp(r'<!\s*(?:DOCTYPE|ENTITY)', caseSensitive: false)
      .hasMatch(rawXml)) {
    throw const FormatException('不接受含 DTD 或 ENTITY 声明的订阅源');
  }
  final XmlElement root;
  try {
    root = XmlDocument.parse(rawXml).rootElement;
  } on XmlException {
    throw const FormatException('RSS / Atom XML 无法解析');
  }

  Iterable<XmlElement> entries;
  bool atom;
  if (root.name.local == 'rss') {
    final channel = _feedChild(root, 'channel');
    if (channel == null) throw const FormatException('RSS 缺少 channel');
    entries = channel.childElements.where((item) => item.name.local == 'item');
    atom = false;
  } else if (root.name.local == 'feed') {
    entries = root.childElements.where((item) => item.name.local == 'entry');
    atom = true;
  } else if (root.name.local == 'RDF') {
    // RSS 1.0 frequently uses rdf:RDF and direct item descendants.
    entries = root.childElements.where((item) => item.name.local == 'item');
    atom = false;
  } else {
    throw const FormatException('不是受支持的 RSS / Atom 订阅源');
  }

  final items = <HotItem>[];
  for (final entry in entries) {
    if (items.length == 10) break;
    final title = _feedChild(entry, 'title')?.innerText.trim();
    if (title == null || title.isEmpty) continue;

    String? link;
    if (atom) {
      final linkElement = entry.childElements
          .where((child) => child.name.local == 'link')
          .where((child) => (child.getAttribute('rel') ?? 'alternate') == 'alternate')
          .firstOrNull;
      link = linkElement?.getAttribute('href');
    } else {
      link = _feedChild(entry, 'link')?.innerText.trim();
    }

    final linkUri = link == null || link.isEmpty ? null : Uri.tryParse(link);
    final safeLink = linkUri == null
        ? null : safeHotItemUrl(feedUri.resolveUri(linkUri).toString());
    final published = _feedChild(entry, atom ? 'published' : 'pubDate')
            ?.innerText.trim() ??
        (atom ? _feedChild(entry, 'updated')?.innerText.trim() : null);

    items.add(HotItem(
      title.length > 150 ? title.substring(0, 150) : title,
      safeLink,
      published: published == null || published.isEmpty
          ? null
          : (published.length > 60 ? published.substring(0, 60) : published),
    ));
  }

  return InfoCardSnapshot(
    fetchedAt: fetchedAt ?? DateTime.now(),
    items: items,
  );
}

XmlElement? _feedChild(XmlElement parent, String local) {
  for (final child in parent.childElements) {
    if (child.name.local == local) return child;
  }
  return null;
}

/// Reject address families/ranges unsuitable for user-configured remote cards.
bool isUnsafeInfoCardAddress(InternetAddress address) {
  if (address.isLoopback || address.isLinkLocal || address.isMulticast) {
    return true;
  }
  final bytes = address.rawAddress;
  if (address.type == InternetAddressType.IPv4 && bytes.length == 4) {
    final a = bytes[0];
    final b = bytes[1];
    return a == 0 || a == 10 || a >= 224 ||
        (a == 100 && b >= 64 && b <= 127) ||
        (a == 127) ||
        (a == 169 && b == 254) ||
        (a == 172 && b >= 16 && b <= 31) ||
        (a == 192 && b == 168) ||
        (a == 192 && b == 0 && (bytes[2] == 0 || bytes[2] == 2)) ||
        (a == 192 && b == 88 && bytes[2] == 99) ||
        (a == 198 && (b == 18 || b == 19 || (b == 51 && bytes[2] == 100))) ||
        (a == 203 && b == 0 && bytes[2] == 113);
  }
  if (address.type == InternetAddressType.IPv6 && bytes.length == 16) {
    final mappedV4 = bytes.sublist(0, 10).every((b) => b == 0) &&
        bytes[10] == 255 && bytes[11] == 255;
    if (mappedV4) {
      return isUnsafeInfoCardAddress(
        InternetAddress.fromRawAddress(bytes.sublist(12)));
    }
    return (bytes[0] & 0xfe) == 0xfc || // IPv6 unique-local
        (bytes[0] == 0 && bytes.every((b) => b == 0)) ||
        (bytes[0] == 0x20 && bytes[1] == 0x01 &&
         bytes[2] == 0x0d && bytes[3] == 0xb8); // documentation prefix
  }
  return false;
}

/// Does not send app cookies or authorization headers and never follows redirects.
Future<InfoCardSnapshot> fetchInfoCard(InfoCardConfig card) async {
  if (!card.isRemote) throw const FormatException('缺少数据源');
  final uri = Uri.tryParse(card.endpoint.trim());
  if (uri == null ||
      uri.scheme != 'https' ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty ||
      uri.fragment.isNotEmpty ||
      (uri.hasPort && uri.port != 443)) {
    throw const FormatException('仅支持公开 HTTPS JSON / RSS / Atom 数据源（443 端口）');
  }

  final addresses = await InternetAddress.lookup(uri.host)
      .timeout(const Duration(seconds: 5));
  if (addresses.isEmpty || addresses.any(isUnsafeInfoCardAddress)) {
    throw const FormatException('不允许访问本机、内网或保留地址');
  }

  // Connect to the vetted IP rather than resolving the hostname a second time.
  // TLS still verifies the requested HTTPS hostname (SNI and certificate).
  // Proxy routing is forbidden because it could defeat the IP restriction.
  final pinnedAddress = addresses.firstWhere(
    (address) => address.type == InternetAddressType.IPv4,
    orElse: () => addresses.first,
  );
  final client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 5)
    ..findProxy = (_) {
      return 'DIRECT';
    }
    ..connectionFactory = (connectUri, proxyHost, proxyPort) {
      if (proxyHost != null || proxyPort != null ||
          connectUri.scheme != uri.scheme || connectUri.host != uri.host ||
          connectUri.port != uri.port) {
        throw const FormatException('不允许通过代理或其他地址请求卡片接口');
      }
      // HttpClient.connectionFactory uses the returned socket directly.
      // A plain TCP Socket would send unencrypted HTTP to port 443.
      // Establish TLS against the ORIGINAL hostname (SNI + certificate
      // verification), while TCP connects only to the previously checked IP.
      return Socket.startConnect(pinnedAddress, connectUri.port).then((tcp) {
        final secure = tcp.socket.then<Socket>((socket) =>
            SecureSocket.secure(socket, host: connectUri.host,
                supportedProtocols: const ['http/1.1']));
        return ConnectionTask.fromSocket<Socket>(secure, tcp.cancel);
      });
    };
  try {
    final request = await client.getUrl(uri).timeout(const Duration(seconds: 8));
    request.followRedirects = false;
    request.headers.set(
      HttpHeaders.acceptHeader,
      card.kind == InfoCardKind.feed
          ? 'application/rss+xml, application/atom+xml, application/xml, text/xml'
          : 'application/json',
    );
    final response = await request.close().timeout(const Duration(seconds: 8));
    if (response.statusCode != 200) {
      throw HttpException('接口 HTTP ' + response.statusCode.toString());
    }
    final maxBytes = card.kind == InfoCardKind.feed ? 512 * 1024 : 128 * 1024;
    // Enforce both a decompressed byte limit and an overall response time
    // limit: a slow-drip server must not keep the page refresh alive forever.
    final bytes = await response.fold<List<int>>(<int>[], (buffer, chunk) {
      if (chunk.length > maxBytes - buffer.length) {
        throw const FormatException('订阅源或接口响应超过大小限制');
      }
      buffer.addAll(chunk);
      return buffer;
    }).timeout(const Duration(seconds: 20));
    final body = utf8.decode(bytes);
    if (card.kind == InfoCardKind.feed) {
      return extractFeedSnapshot(body, uri);
    }
    final decoded = jsonDecode(body);
    return extractInfoSnapshot(card, decoded);
  } finally {
    client.close(force: true);
  }
}

class InfoCardRepository {
  static const maxCards = 12;
  static const _cardsKey = 'omniflow_info_cards_v1';
  static const _cacheKey = 'omniflow_info_cards_cache_v1';

  Future<List<InfoCardConfig>> load() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(_cardsKey);
    if (raw == null || raw.isEmpty) return [];
    final data = jsonDecode(raw);
    if (data is! List) throw const FormatException('卡片配置格式错误');
    return [
      for (final item in data.take(maxCards))
        if (item is Map<String, dynamic>) InfoCardConfig.fromJson(item),
    ];
  }

  Future<void> save(List<InfoCardConfig> cards) async {
    if (cards.length > maxCards) {
      throw const FormatException('最多添加 12 张卡片');
    }
    final prefs = await SharedPreferences.getInstance();
    final encoded = jsonEncode(cards.map((card) => card.toJson()).toList());
    if (encoded.length > 100 * 1024) {
      throw const FormatException('卡片配置超出大小限制');
    }
    if (!await prefs.setString(_cardsKey, encoded)) {
      throw const FileSystemException('卡片配置保存失败');
    }
  }

  Future<Map<String, InfoCardSnapshot>> loadCache() async {
    final prefs = await SharedPreferences.getInstance();
    try {
      final decoded = jsonDecode(prefs.getString(_cacheKey) ?? '{}');
      if (decoded is! Map<String, dynamic>) return {};
      return {
        for (final entry in decoded.entries)
          if (entry.value is Map<String, dynamic>)
            entry.key: InfoCardSnapshot.fromJson(entry.value as Map<String, dynamic>),
      };
    } catch (_) {
      return {};
    }
  }

  Future<void> saveCache(Map<String, InfoCardSnapshot> cache) async {
    final prefs = await SharedPreferences.getInstance();
    final encoded = jsonEncode(cache.map(
      (id, snapshot) => MapEntry(id, snapshot.toJson()),
    ));
    // Keep optional card data bounded. Even unusually long feed item links
    // should not bloat persistent application preferences.
    if (utf8.encode(encoded).length > 256 * 1024) {
      throw const FormatException('卡片显示缓存超过 256 KiB，请缩短数据源链接');
    }
    if (!await prefs.setString(_cacheKey, encoded)) {
      throw const FileSystemException('卡片缓存保存失败');
    }
  }
}
import 'dart:convert';
import 'dart:io';

import 'package:shared_preferences/shared_preferences.dart';
import 'package:xml/xml.dart';

/// An explicitly configured card. Remote sources use public HTTPS JSON or XML.
enum InfoCardKind { hotlist, quota, note, feed }

String _safeFeedFolder(Object? value) {
  final raw = value?.toString().trim() ?? '';
  if (raw.isEmpty) return '未分类';
  return raw.length > 40 ? raw.substring(0, 40) : raw;
}

class InfoCardConfig {
  const InfoCardConfig({
    required this.id,
    required this.kind,
    required this.title,
    this.folder = '未分类',
    this.endpoint = '',
    this.listPath = 'data',
    this.itemTitlePath = 'title',
    this.itemUrlPath = 'url',
    this.remainingPath = 'data.remaining',
    this.totalPath = 'data.total',
    this.unit = '',
    this.manualRemaining = '',
    this.manualTotal = '',
    this.note = '',
    this.refreshMinutes = 30,
  });

  final String id;
  final InfoCardKind kind;
  final String title;
  final String folder;
  final String endpoint;
  final String listPath;
  final String itemTitlePath;
  final String itemUrlPath;
  final String remainingPath;
  final String totalPath;
  final String unit;
  final String manualRemaining;
  final String manualTotal;
  final String note;
  final int refreshMinutes;

  bool get isRemote => kind != InfoCardKind.note && endpoint.trim().isNotEmpty;

  Map<String, Object?> toJson() => {
    'id': id,
    'kind': kind.name,
    'title': title,
    'folder': folder,
    'endpoint': endpoint,
    'listPath': listPath,
    'itemTitlePath': itemTitlePath,
    'itemUrlPath': itemUrlPath,
    'remainingPath': remainingPath,
    'totalPath': totalPath,
    'unit': unit,
    'manualRemaining': manualRemaining,
    'manualTotal': manualTotal,
    'note': note,
    'refreshMinutes': refreshMinutes,
  };

  factory InfoCardConfig.fromJson(Map<String, dynamic> json) {
    final name = json['kind']?.toString() ?? '';
    return InfoCardConfig(
      id: json['id']?.toString() ?? '',
      kind: InfoCardKind.values.firstWhere(
        (kind) => kind.name == name,
        orElse: () => InfoCardKind.note,
      ),
      title: json['title']?.toString() ?? '',
      folder: _safeFeedFolder(json['folder']),
      endpoint: json['endpoint']?.toString() ?? '',
      listPath: json['listPath']?.toString() ?? 'data',
      itemTitlePath: json['itemTitlePath']?.toString() ?? 'title',
      itemUrlPath: json['itemUrlPath']?.toString() ?? 'url',
      remainingPath: json['remainingPath']?.toString() ?? 'data.remaining',
      totalPath: json['totalPath']?.toString() ?? 'data.total',
      unit: json['unit']?.toString() ?? '',
      manualRemaining: json['manualRemaining']?.toString() ?? '',
      manualTotal: json['manualTotal']?.toString() ?? '',
      note: json['note']?.toString() ?? '',
      // The editor only offers these choices. An imported arbitrary integer
      // otherwise trips DropdownButtonFormField's exactly-one-item assertion.
      refreshMinutes: json['refreshMinutes'] is int &&
              const [0, 15, 30, 60].contains(json['refreshMinutes'])
          ? json['refreshMinutes'] as int
          : 30,
    );
  }
}

class HotItem {
  const HotItem(this.title, this.url, {this.published});
  final String title;
  final String? url;
  final String? published;

  Map<String, Object?> toJson() => {
    'title': title,
    'url': url,
    if (published != null) 'published': published,
  };

  factory HotItem.fromJson(Map<String, dynamic> json) =>
      HotItem(
        json['title']?.toString() ?? '',
        json['url']?.toString(),
        published: json['published']?.toString(),
      );
}

class InfoCardSnapshot {
  const InfoCardSnapshot({
    required this.fetchedAt,
    this.remaining,
    this.total,
    this.items = const [],
  });

  final DateTime fetchedAt;
  final String? remaining;
  final String? total;
  final List<HotItem> items;

  Map<String, Object?> toJson() => {
    'fetchedAt': fetchedAt.millisecondsSinceEpoch,
    'remaining': remaining,
    'total': total,
    'items': items.map((item) => item.toJson()).toList(),
  };

  factory InfoCardSnapshot.fromJson(Map<String, dynamic> json) =>
      InfoCardSnapshot(
        fetchedAt: DateTime.fromMillisecondsSinceEpoch(
          (json['fetchedAt'] as num?)?.toInt() ?? 0,
        ),
        remaining: json['remaining']?.toString(),
        total: json['total']?.toString(),
        items: [
          for (final value in (json['items'] is List
              ? json['items'] as List
              : const []))
            if (value is Map<String, dynamic>) HotItem.fromJson(value),
        ],
      );
}

/// A restricted dotted JSON path, e.g. data.items.0.title. No scripts/eval.
Object? readInfoPath(Object? root, String path) {
  if (path.trim().isEmpty) return root;
  Object? current = root;
  for (final part in path.split('.')) {
    if (part.isEmpty) return null;
    if (current is Map) {
      current = current[part];
    } else if (current is List) {
      final index = int.tryParse(part);
      if (index == null || index < 0 || index >= current.length) return null;
      current = current[index];
    } else {
      return null;
    }
  }
  return current;
}

String? safeHotItemUrl(Object? value) {
  final raw = value?.toString();
  if (raw == null || raw.isEmpty || raw.length > 2048) return null;
  final uri = Uri.tryParse(raw);
  if (uri == null ||
      uri.scheme != 'https' ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty) {
    return null;
  }
  return uri.toString();
}

/// Parse and retain only the fields needed for display, not the full response.
InfoCardSnapshot extractInfoSnapshot(
  InfoCardConfig card,
  Object? response, {
  DateTime? fetchedAt,
}) {
  if (card.kind == InfoCardKind.hotlist) {
    final rows = readInfoPath(response, card.listPath);
    if (rows is! List) {
      throw const FormatException('榜单路径未对应 JSON 数组');
    }
    final items = <HotItem>[];
    for (final row in rows.take(10)) {
      final text = readInfoPath(row, card.itemTitlePath)?.toString().trim();
      if (text == null || text.isEmpty) continue;
      items.add(HotItem(
        text.length > 150 ? text.substring(0, 150) : text,
        safeHotItemUrl(readInfoPath(row, card.itemUrlPath)),
      ));
    }
    return InfoCardSnapshot(
      fetchedAt: fetchedAt ?? DateTime.now(),
      items: items,
    );
  }
  if (card.kind == InfoCardKind.quota) {
    final remaining = readInfoPath(response, card.remainingPath);
    if (remaining == null) throw const FormatException('找不到剩余额度字段');
    return InfoCardSnapshot(
      fetchedAt: fetchedAt ?? DateTime.now(),
      remaining: remaining.toString(),
      total: readInfoPath(response, card.totalPath)?.toString(),
    );
  }
  throw const FormatException('手动卡片不需要请求接口');
}

/// Parse RSS 2.0 and Atom 1.0 without running scripts or loading remote XML entities.
///
/// Relative article links resolve against the feed URL. Only resulting HTTPS
/// links are offered for opening. No HTML description or enclosures are loaded.
InfoCardSnapshot extractFeedSnapshot(
  String rawXml,
  Uri feedUri, {
  DateTime? fetchedAt,
}) {
  // Feeds do not require DTDs. Reject them to rule out entity expansion,
  // external declarations and other unsafe XML complexity in user sources.
  if (RegExp(r'<!\s*(?:DOCTYPE|ENTITY)', caseSensitive: false)
      .hasMatch(rawXml)) {
    throw const FormatException('不接受含 DTD 或 ENTITY 声明的订阅源');
  }
  final XmlElement root;
  try {
    root = XmlDocument.parse(rawXml).rootElement;
  } on XmlException {
    throw const FormatException('RSS / Atom XML 无法解析');
  }

  Iterable<XmlElement> entries;
  bool atom;
  if (root.name.local == 'rss') {
    final channel = _feedChild(root, 'channel');
    if (channel == null) throw const FormatException('RSS 缺少 channel');
    entries = channel.childElements.where((item) => item.name.local == 'item');
    atom = false;
  } else if (root.name.local == 'feed') {
    entries = root.childElements.where((item) => item.name.local == 'entry');
    atom = true;
  } else if (root.name.local == 'RDF') {
    // RSS 1.0 frequently uses rdf:RDF and direct item descendants.
    entries = root.childElements.where((item) => item.name.local == 'item');
    atom = false;
  } else {
    throw const FormatException('不是受支持的 RSS / Atom 订阅源');
  }

  final items = <HotItem>[];
  for (final entry in entries) {
    if (items.length == 10) break;
    final title = _feedChild(entry, 'title')?.innerText.trim();
    if (title == null || title.isEmpty) continue;

    String? link;
    if (atom) {
      final linkElement = entry.childElements
          .where((child) => child.name.local == 'link')
          .where((child) => (child.getAttribute('rel') ?? 'alternate') == 'alternate')
          .firstOrNull;
      link = linkElement?.getAttribute('href');
    } else {
      link = _feedChild(entry, 'link')?.innerText.trim();
    }

    final linkUri = link == null || link.isEmpty ? null : Uri.tryParse(link);
    final safeLink = linkUri == null
        ? null : safeHotItemUrl(feedUri.resolveUri(linkUri).toString());
    final published = _feedChild(entry, atom ? 'published' : 'pubDate')
            ?.innerText.trim() ??
        (atom ? _feedChild(entry, 'updated')?.innerText.trim() : null);

    items.add(HotItem(
      title.length > 150 ? title.substring(0, 150) : title,
      safeLink,
      published: published == null || published.isEmpty
          ? null
          : (published.length > 60 ? published.substring(0, 60) : published),
    ));
  }

  return InfoCardSnapshot(
    fetchedAt: fetchedAt ?? DateTime.now(),
    items: items,
  );
}

XmlElement? _feedChild(XmlElement parent, String local) {
  for (final child in parent.childElements) {
    if (child.name.local == local) return child;
  }
  return null;
}

/// Reject address families/ranges unsuitable for user-configured remote cards.
bool isUnsafeInfoCardAddress(InternetAddress address) {
  if (address.isLoopback || address.isLinkLocal || address.isMulticast) {
    return true;
  }
  final bytes = address.rawAddress;
  if (address.type == InternetAddressType.IPv4 && bytes.length == 4) {
    final a = bytes[0];
    final b = bytes[1];
    return a == 0 || a == 10 || a >= 224 ||
        (a == 100 && b >= 64 && b <= 127) ||
        (a == 127) ||
        (a == 169 && b == 254) ||
        (a == 172 && b >= 16 && b <= 31) ||
        (a == 192 && b == 168) ||
        (a == 192 && b == 0 && (bytes[2] == 0 || bytes[2] == 2)) ||
        (a == 192 && b == 88 && bytes[2] == 99) ||
        (a == 198 && (b == 18 || b == 19 || (b == 51 && bytes[2] == 100))) ||
        (a == 203 && b == 0 && bytes[2] == 113);
  }
  if (address.type == InternetAddressType.IPv6 && bytes.length == 16) {
    final mappedV4 = bytes.sublist(0, 10).every((b) => b == 0) &&
        bytes[10] == 255 && bytes[11] == 255;
    if (mappedV4) {
      return isUnsafeInfoCardAddress(
        InternetAddress.fromRawAddress(bytes.sublist(12)));
    }
    return (bytes[0] & 0xfe) == 0xfc || // IPv6 unique-local
        (bytes[0] == 0 && bytes.every((b) => b == 0)) ||
        (bytes[0] == 0x20 && bytes[1] == 0x01 &&
         bytes[2] == 0x0d && bytes[3] == 0xb8); // documentation prefix
  }
  return false;
}

/// Does not send app cookies or authorization headers and never follows redirects.
Future<InfoCardSnapshot> fetchInfoCard(InfoCardConfig card) async {
  if (!card.isRemote) throw const FormatException('缺少数据源');
  final uri = Uri.tryParse(card.endpoint.trim());
  if (uri == null ||
      uri.scheme != 'https' ||
      uri.host.isEmpty ||
      uri.userInfo.isNotEmpty ||
      uri.fragment.isNotEmpty ||
      (uri.hasPort && uri.port != 443)) {
    throw const FormatException('仅支持公开 HTTPS JSON / RSS / Atom 数据源（443 端口）');
  }

  final addresses = await InternetAddress.lookup(uri.host)
      .timeout(const Duration(seconds: 5));
  if (addresses.isEmpty || addresses.any(isUnsafeInfoCardAddress)) {
    throw const FormatException('不允许访问本机、内网或保留地址');
  }

  // Connect to the vetted IP rather than resolving the hostname a second time.
  // TLS still verifies the requested HTTPS hostname (SNI and certificate).
  // Proxy routing is forbidden because it could defeat the IP restriction.
  final pinnedAddress = addresses.firstWhere(
    (address) => address.type == InternetAddressType.IPv4,
    orElse: () => addresses.first,
  );
  final client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 5)
    ..findProxy = (_) => 'DIRECT'
    ..connectionFactory = (connectUri, proxyHost, proxyPort) {
      if (proxyHost != null || proxyPort != null ||
          connectUri.scheme != uri.scheme || connectUri.host != uri.host ||
          connectUri.port != uri.port) {
        throw const FormatException('不允许通过代理或其他地址请求卡片接口');
      }
      // HttpClient.connectionFactory uses the returned socket directly.
      // A plain TCP Socket would send unencrypted HTTP to port 443.
      // Establish TLS against the ORIGINAL hostname (SNI + certificate
      // verification), while TCP connects only to the previously checked IP.
      return Socket.startConnect(pinnedAddress, connectUri.port).then((tcp) {
        final secure = tcp.socket.then<Socket>((socket) =>
            SecureSocket.secure(socket, host: connectUri.host,
                supportedProtocols: const ['http/1.1']));
        return ConnectionTask.fromSocket<Socket>(secure, tcp.cancel);
      });
    };
  try {
    final request = await client.getUrl(uri).timeout(const Duration(seconds: 8));
    request.followRedirects = false;
    request.headers.set(
      HttpHeaders.acceptHeader,
      card.kind == InfoCardKind.feed
          ? 'application/rss+xml, application/atom+xml, application/xml, text/xml'
          : 'application/json',
    );
    final response = await request.close().timeout(const Duration(seconds: 8));
    if (response.statusCode != 200) {
      throw HttpException('接口 HTTP ' + response.statusCode.toString());
    }
    final maxBytes = card.kind == InfoCardKind.feed ? 512 * 1024 : 128 * 1024;
    // Enforce both a decompressed byte limit and an overall response time
    // limit: a slow-drip server must not keep the page refresh alive forever.
    final bytes = await response.fold<List<int>>(<int>[], (buffer, chunk) {
      if (chunk.length > maxBytes - buffer.length) {
        throw const FormatException('订阅源或接口响应超过大小限制');
      }
      buffer.addAll(chunk);
      return buffer;
    }).timeout(const Duration(seconds: 20));
    final body = utf8.decode(bytes);
    if (card.kind == InfoCardKind.feed) {
      return extractFeedSnapshot(body, uri);
    }
    final decoded = jsonDecode(body);
    return extractInfoSnapshot(card, decoded);
  } finally {
    client.close(force: true);
  }
}

class InfoCardRepository {
  static const maxCards = 12;
  static const _cardsKey = 'omniflow_info_cards_v1';
  static const _cacheKey = 'omniflow_info_cards_cache_v1';

  Future<List<InfoCardConfig>> load() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(_cardsKey);
    if (raw == null || raw.isEmpty) return [];
    final data = jsonDecode(raw);
    if (data is! List) throw const FormatException('卡片配置格式错误');
    return [
      for (final item in data.take(maxCards))
        if (item is Map<String, dynamic>) InfoCardConfig.fromJson(item),
    ];
  }

  Future<void> save(List<InfoCardConfig> cards) async {
    if (cards.length > maxCards) {
      throw const FormatException('最多添加 12 张卡片');
    }
    final prefs = await SharedPreferences.getInstance();
    final encoded = jsonEncode(cards.map((card) => card.toJson()).toList());
    if (encoded.length > 100 * 1024) {
      throw const FormatException('卡片配置超出大小限制');
    }
    if (!await prefs.setString(_cardsKey, encoded)) {
      throw const FileSystemException('卡片配置保存失败');
    }
  }

  Future<Map<String, InfoCardSnapshot>> loadCache() async {
    final prefs = await SharedPreferences.getInstance();
    try {
      final decoded = jsonDecode(prefs.getString(_cacheKey) ?? '{}');
      if (decoded is! Map<String, dynamic>) return {};
      return {
        for (final entry in decoded.entries)
          if (entry.value is Map<String, dynamic>)
            entry.key: InfoCardSnapshot.fromJson(entry.value as Map<String, dynamic>),
      };
    } catch (_) {
      return {};
    }
  }

  Future<void> saveCache(Map<String, InfoCardSnapshot> cache) async {
    final prefs = await SharedPreferences.getInstance();
    final encoded = jsonEncode(cache.map(
      (id, snapshot) => MapEntry(id, snapshot.toJson()),
    ));
    // Keep optional card data bounded. Even unusually long feed item links
    // should not bloat persistent application preferences.
    if (utf8.encode(encoded).length > 256 * 1024) {
      throw const FormatException('卡片显示缓存超过 256 KiB，请缩短数据源链接');
    }
    if (!await prefs.setString(_cacheKey, encoded)) {
      throw const FileSystemException('卡片缓存保存失败');
    }
  }
}
