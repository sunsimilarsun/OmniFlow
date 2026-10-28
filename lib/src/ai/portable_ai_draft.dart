import 'dart:convert';

import 'portable_ai_archive.dart';

enum PortableAiDraftState {
  pending,
  dispatchReserved,
  deliveryUnknown,
  acknowledged,
  cancelled,
  blocked,
}

/// One user-initiated Router -> B07 chat handoff.
/// Path proposal: AI/drafts/<requestId>.md, resolved by S00 in B2.
/// This codec never reads/writes Android Documents or a second local database.
class PortableAiDraft {
  const PortableAiDraft({
    required this.requestId,
    required this.rawInput,
    required this.sourceScreen,
    required this.createdAt,
    this.searchScope,
    this.conversationId,
    this.state = PortableAiDraftState.pending,
    this.failureCode,
    this.deliveredMessageId,
    this.sourceRefs = const [],
  });

  static const format = 'omniflow.ai-draft.v1';
  static const _prefix = '<!-- omniflow.ai-draft.v1\n';
  static const _separator = '\n-->\n\n';

  final String requestId;
  /// Whitespace/Unicode are retained exactly as typed, not normalized.
  final String rawInput;
  final String sourceScreen;
  final String? searchScope;
  final String? conversationId;
  final DateTime createdAt;
  final PortableAiDraftState state;
  final String? failureCode;
  final String? deliveredMessageId;
  final List<PortableAiSourceRef> sourceRefs;

  bool get isPending => state == PortableAiDraftState.pending;
  bool get mustNotAutoSend => state != PortableAiDraftState.pending;
  bool get isDelivered => state == PortableAiDraftState.acknowledged;
  bool referencesRevokedSources(Set<String> revoked) =>
      sourceRefs.any((ref) => revoked.contains(ref.identityKey));

  PortableAiDraft withState(
    PortableAiDraftState next, {
    String? failureCode,
    String? deliveredMessageId,
  }) => PortableAiDraft(
    requestId: requestId, rawInput: rawInput,
    sourceScreen: sourceScreen, createdAt: createdAt,
    searchScope: searchScope, conversationId: conversationId,
    state: next, failureCode: failureCode,
    deliveredMessageId: deliveredMessageId,
    sourceRefs: sourceRefs,
  );

  String toMarkdown() {
    final metadata = <String, Object?>{
      'format': format,
      'schemaVersion': 1,
      'requestId': requestId,
      'sourceScreen': sourceScreen,
      if (searchScope != null) 'searchScope': searchScope,
      if (conversationId != null) 'conversationId': conversationId,
      'createdAt': createdAt.toUtc().toIso8601String(),
      'state': state.name,
      if (failureCode != null) 'failureCode': failureCode,
      if (deliveredMessageId != null)
        'deliveredMessageId': deliveredMessageId,
      'sourceRefs': sourceRefs.map((ref) => ref.toJson()).toList(),
    };
    final markdown = _prefix + jsonEncode(metadata) +
        _separator + rawInput;
    // Prevent invalid callers from publishing a broken or unsafe header.
    PortableAiDraft.fromMarkdown(markdown);
    return markdown;
  }

  /// Backup/import readers MUST check current source tombstones. A draft
  /// referring to revoked user content is rejected, not silently revived.
  static PortableAiDraft restoreFromMarkdown(
    String markdown, {
    required Set<String> revokedSourceKeys,
  }) {
    final draft = PortableAiDraft.fromMarkdown(markdown);
    if (draft.referencesRevokedSources(revokedSourceKeys)) {
      throw const PortableAiDraftSourceRevoked();
    }
    return draft;
  }

  factory PortableAiDraft.fromMarkdown(String markdown) {
    if (utf8.encode(markdown).length > 128 * 1024 ||
        !markdown.startsWith(_prefix)) {
      throw const FormatException('Unsupported AI draft document');
    }
    final boundary = markdown.indexOf(_separator, _prefix.length);
    if (boundary < 0 || boundary - _prefix.length > 8192) {
      throw const FormatException('Invalid AI draft metadata boundary');
    }
    final Object? decoded = jsonDecode(
      markdown.substring(_prefix.length, boundary),
    );
    if (decoded is! Map ||
        decoded.keys.any((key) => key is! String ||
        !const {
          'format', 'schemaVersion', 'requestId', 'sourceScreen',
          'searchScope', 'conversationId', 'createdAt', 'state',
          'failureCode', 'deliveredMessageId', 'sourceRefs',
        }.contains(key))) {
      throw const FormatException('Unsafe AI draft metadata');
    }
    final m = decoded.cast<String, Object?>();
    final text = markdown.substring(boundary + _separator.length);
    final requestId = m['requestId'];
    final screen = m['sourceScreen'];
    final scope = m['searchScope'];
    final conversationId = m['conversationId'];
    final deliveredId = m['deliveredMessageId'];
    final createdRaw = m['createdAt'];
    final created = createdRaw is String
        ? DateTime.tryParse(createdRaw) : null;
    final draftState = PortableAiDraftState.values.where(
        (s) => s.name == m['state']).firstOrNull;
    final failureCode = m['failureCode'];
    final sourceRefs = m['sourceRefs'];
    if (m['format'] != format || m['schemaVersion'] != 1 ||
        !_validId(requestId, 128) ||
        !const {'router', 'search', 'home', 'browser'}.contains(screen) ||
        (scope != null && !_validId(scope, 120)) ||
        (conversationId != null && !_validId(conversationId, 100)) ||
        (deliveredId != null && !_validId(deliveredId, 100)) ||
        created == null || !created.isUtc ||
        !(createdRaw as String).endsWith('Z') ||
        draftState == null || text.trim().isEmpty || text.length > 16000 ||
        (failureCode != null && !const {
          'offline', 'missing_model', 'missing_key', 'timeout',
          'cancelled', 'storage_failed', 'transport_failed',
          'source_revoked', 'unknown',
        }.contains(failureCode)) ||
        sourceRefs is! List || sourceRefs.length > 8 ||
        (draftState == PortableAiDraftState.acknowledged &&
            deliveredId == null) ||
        (draftState != PortableAiDraftState.acknowledged &&
            deliveredId != null)) {
      throw const FormatException('Invalid AI draft fields');
    }

    return PortableAiDraft(
      requestId: requestId as String,
      rawInput: text,
      sourceScreen: screen as String,
      searchScope: scope as String?,
      conversationId: conversationId as String?,
      createdAt: created.toUtc(),
      // After process death an outstanding HTTP attempt may have reached B07.
      // Never silently re-send the same request from a restored file.
      state: draftState == PortableAiDraftState.dispatchReserved
          ? PortableAiDraftState.deliveryUnknown : draftState,
      failureCode: failureCode as String?,
      deliveredMessageId: deliveredId as String?,
      sourceRefs: List.unmodifiable(
        sourceRefs.map(PortableAiSourceRef.fromJson),
      ),
    );
  }
}

bool _validId(Object? value, int maxLength) =>
    value is String && value.length <= maxLength &&
    RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(value);

class PortableAiDraftSourceRevoked implements Exception {
  const PortableAiDraftSourceRevoked();

  @override
  String toString() => 'AI draft source revoked; cannot restore content';
}
