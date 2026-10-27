import 'dart:convert';
import 'dart:math' as math;

import 'package:flutter/services.dart';

import '../content/content_client.dart';

/// B10 v1 adapter over the existing B05 source_link + content_relation tables.
/// No parallel notes database and no uncoordinated Room schema migration.
///
/// Offsets refer to the *saved B05 body* in UTF-16 code units, never the
/// original remote page. The body hash is B05's SHA-256 of that saved body.
class ExcerptAnchor {
  const ExcerptAnchor({
    required this.itemId,
    required this.bodyHash,
    required this.start,
    required this.end,
    required this.quote,
    required this.before,
    required this.after,
  });

  static const owner = 'b10_excerpt';
  static const tag = 'b10_excerpt';
  static const relationType = 'excerpt_of';
  static const _prefix = 'b10:excerpt:v1:';
  static final _uuid = RegExp(
    r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
  );
  static final _hash = RegExp(r'^[0-9a-f]{64}$');

  final String itemId;
  final String bodyHash;
  final int start;
  final int end;
  final String quote;
  final String before;
  final String after;

  static bool _splitSurrogate(String text, int offset) {
    if (offset <= 0 || offset >= text.length) return false;
    final prior = text.codeUnitAt(offset - 1);
    final next = text.codeUnitAt(offset);
    return prior >= 0xD800 && prior <= 0xDBFF &&
        next >= 0xDC00 && next <= 0xDFFF;
  }

  static int _safeStart(String text, int offset) =>
      _splitSurrogate(text, offset) ? offset - 1 : offset;

  static int _safeEnd(String text, int offset) =>
      _splitSurrogate(text, offset) ? offset + 1 : offset;

  /// A selection captured from a read-only Flutter TextField. TextSelection
  /// offsets are UTF-16, just like String.substring and B05 search anchors.
  factory ExcerptAnchor.capture(ContentEntry source, TextSelection selection) {
    final hash = source.fields['bodyHash'];
    if (hash is! String || !_hash.hasMatch(hash) ||
        source.body.isEmpty || source.bodyState == 'link_only' ||
        source.bodyState == 'unavailable' || selection.isCollapsed) {
      throw const FormatException('此正文暂不支持摘录');
    }
    final start = math.min(selection.baseOffset, selection.extentOffset);
    final end = math.max(selection.baseOffset, selection.extentOffset);
    if (start < 0 || end > source.body.length || end <= start ||
        end - start > 2048 || _splitSurrogate(source.body, start) ||
        _splitSurrogate(source.body, end)) {
      throw const FormatException('请选择不超过 2048 个 UTF-16 单位的完整文字');
    }
    final body = source.body;
    return ExcerptAnchor(
      itemId: source.itemId,
      bodyHash: hash,
      start: start,
      end: end,
      quote: body.substring(start, end),
      before: body.substring(_safeStart(body, math.max(0, start - 48)), start),
      after: body.substring(end, _safeEnd(body, math.min(body.length, end + 72))),
    );
  }

  void _validate() {
    if (!_uuid.hasMatch(itemId) || !_hash.hasMatch(bodyHash) ||
        start < 0 || end <= start || end - start != quote.length ||
        quote.isEmpty || quote.length > 2048 ||
        before.length > 49 || after.length > 73 ||
        before.length > start) {
      throw const FormatException('摘录引用锚点无效');
    }
  }

  /// sourceKey contains only URL-safe base64; quote/context are recoverable
  /// solely from B05's existing source_link row and remain bounded.
  String get sourceKey {
    _validate();
    final encoded = base64Url.encode(utf8.encode(jsonEncode(<String, Object>{
      'unit': 'utf16',
      'itemId': itemId,
      'bodyHash': bodyHash,
      'start': start,
      'end': end,
      'quote': quote,
      'before': before,
      'after': after,
    }))).replaceAll('=', '');
    final key = '$_prefix$encoded';
    if (utf8.encode(key).length > 16000) {
      throw const FormatException('选区含有过多多字节字符，请缩短选区');
    }
    return key;
  }

  static ExcerptAnchor parse(String sourceKey) {
    if (!sourceKey.startsWith(_prefix) || sourceKey.length > 16000) {
      throw const FormatException('不支持的摘录锚点版本');
    }
    try {
      final bytes = base64Url.decode(base64Url.normalize(
          sourceKey.substring(_prefix.length)));
      final raw = jsonDecode(utf8.decode(bytes));
      if (raw is! Map || raw['unit'] != 'utf16') {
        throw const FormatException('摘录锚点编码无效');
      }
      final anchor = ExcerptAnchor(
        itemId: raw['itemId'] as String,
        bodyHash: raw['bodyHash'] as String,
        start: raw['start'] as int,
        end: raw['end'] as int,
        quote: raw['quote'] as String,
        before: raw['before'] as String,
        after: raw['after'] as String,
      );
      anchor._validate();
      if (anchor.sourceKey != sourceKey) {
        throw const FormatException('摘录锚点非规范编码');
      }
      return anchor;
    } on FormatException {
      rethrow;
    } catch (_) {
      throw const FormatException('摘录锚点编码无效');
    }
  }

  /// Exact match only. A changed body hash is stale even if the same quote
  /// occurs uniquely elsewhere. No fuzzy search or guessed relocation.
  bool matches(ContentEntry source) {
    if (source.itemId != itemId || source.fields['bodyHash'] != bodyHash ||
        source.bodyState == 'link_only' || source.bodyState == 'unavailable' ||
        end > source.body.length || before.length > start ||
        end + after.length > source.body.length) {
      return false;
    }
    return source.body.substring(start, end) == quote &&
        source.body.substring(start - before.length, start) == before &&
        source.body.substring(end, end + after.length) == after;
  }

  Map<String, Object?> get detailAnchor => {
    'bodyHash': bodyHash, 'start': start, 'end': end,
    'quote': quote, 'unit': 'utf16',
    // B05 search hits retain their existing best-effort unique relocation.
    // B10's durable citations never do.
    'requireExactHash': true,
  };

  Map<String, Object?> get sourceLink => {
    'owner': owner,
    'sourceKey': sourceKey,
    'sourceRevision': bodyHash,
  };

  List<Map<String, Object?>> get relations => [
    {'toItemId': itemId, 'relationType': relationType},
  ];

  /// The excerpt itself is a normal, searchable B05 note. Its citation is
  /// structured in source_link, and the source edge is created atomically.
  Map<String, Object?> noteDraft(String sourceTitle, String annotation) {
    final safeTitle = String.fromCharCodes(sourceTitle.runes.take(130));
    final cleanNote = annotation.trim();
    return {
      'kind': 'note',
      'title': '摘录：$safeTitle',
      'body': '【原文】\n$quote' +
          (cleanNote.isEmpty ? '' : '\n\n【批注】\n$cleanNote'),
      'bodyState': 'user_authored',
      'bodyCoverage': 'full',
      'sourceLabel': '来自：$safeTitle',
      'tags': [tag],
    };
  }

  /// Survives source deletion because B05 deletes the relation but keeps the
  /// excerpt note/source_link. Deletion must be displayed as a broken citation.
  static ExcerptAnchor? fromNote(ContentEntry note) {
    if (note.kind != 'note') return null;
    final sources = note.fields['sources'];
    if (sources is! List) return null;
    for (final value in sources) {
      if (value is! Map || value['owner'] != owner ||
          value['sourceKey'] is! String) continue;
      try {
        final anchor = ExcerptAnchor.parse(value['sourceKey'] as String);
        if (value['sourceRevision'] != anchor.bodyHash) return null;
        return anchor;
      } on FormatException {
        return null;
      }
    }
    return null;
  }

  bool linkedFrom(ContentEntry note) {
    final edges = note.fields['relations'];
    return edges is List && edges.any((edge) =>
      edge is Map && edge['relationType'] == relationType &&
      edge['toItemId'] == itemId);
  }
}
