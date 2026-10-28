import 'dart:convert';

import 'ai_models.dart';
import 'ai_source_purge_guard.dart';

/// Portable AI content, not an API configuration or a provider-side transcript.
/// All object keys are allowlisted. User-authored message text remains visible
/// in the open file; callers must obtain explicit export/storage consent.
class PortableAiSourceRef {
  const PortableAiSourceRef({
    required this.module,
    required this.nativeId,
    this.kind,
    this.revision,
    this.contentHash,
  });

  final String module;
  final String nativeId;
  final String? kind;
  final int? revision;
  final String? contentHash;

  String get identityKey => module + ':' + nativeId;

  Map<String, Object?> toJson() => {
    'module': module,
    'nativeId': nativeId,
    if (kind != null) 'kind': kind,
    if (revision != null) 'revision': revision,
    if (contentHash != null) 'contentHash': contentHash,
  };

  factory PortableAiSourceRef.fromJson(Object? input) {
    final m = _asMap(input, {'module', 'nativeId', 'kind', 'revision', 'contentHash'});
    final module = _limitedId(m['module'], 24);
    if (!const {'b05', 'todo', 'rss', 'browser', 'ai', 'home', 'media', 'router'}
        .contains(module)) {
      throw const FormatException('Unknown AI source module');
    }
    final id = _limitedId(m['nativeId'], 512);
    final kind = m['kind'] == null ? null : _limitedId(m['kind'], 40);
    final revision = m['revision'];
    if (revision != null && (revision is! int || revision < 1)) {
      throw const FormatException('Invalid source revision');
    }
    final hash = m['contentHash'] == null
        ? null : _limitedId(m['contentHash'], 128);
    return PortableAiSourceRef(
      module: module, nativeId: id, kind: kind,
      revision: revision as int?, contentHash: hash,
    );
  }
}

class PortableAiMessage {
  const PortableAiMessage({
    required this.id,
    required this.role,
    required this.text,
    required this.state,
    this.createdAt,
    this.modelId,
    this.reason,
    this.sources = const [],
  });

  final String id;
  final AiRole role;
  final String text;
  final AiMessageState state;
  /// Null for legacy messages: B07 did not record a per-message timestamp.
  final DateTime? createdAt;
  /// Null for legacy messages: the current configured model is not proof of
  /// the model which generated an older assistant response.
  final String? modelId;
  /// A bounded code, never an exception message, token, URL or HTTP header.
  final String? reason;
  final List<PortableAiSourceRef> sources;

  Map<String, Object?> toJson() => {
    'id': id, 'role': role.name, 'text': text, 'state': state.name,
    if (createdAt != null) 'createdAt': createdAt!.toUtc().toIso8601String(),
    if (modelId != null) 'modelId': modelId,
    if (reason != null) 'reason': reason,
    'sourceRefs': sources.map((s) => s.toJson()).toList(),
  };

  factory PortableAiMessage.fromJson(Object? input) {
    final m = _asMap(input, {
      'id', 'role', 'text', 'state', 'createdAt', 'modelId', 'reason', 'sourceRefs',
    });
    final role = AiRole.values.where((v) => v.name == m['role']).firstOrNull;
    final state = AiMessageState.values
        .where((v) => v.name == m['state']).firstOrNull;
    final refs = m['sourceRefs'];
    if (role == null || state == null ||
        m['text'] is! String || (m['text'] as String).length > 120000 ||
        refs is! List || refs.length > 8) {
      throw const FormatException('Invalid portable AI message');
    }
    final reason = m['reason'];
    if (reason != null && !const {
      'offline', 'missing_model', 'missing_key', 'timeout',
      'cancelled', 'stream_interrupted', 'transport_failed',
      'storage_failed', 'source_revoked', 'unknown',
    }.contains(reason)) {
      throw const FormatException('Invalid AI failure code');
    }
    return PortableAiMessage(
      id: _limitedId(m['id'], 100),
      role: role,
      text: m['text'] as String,
      state: state == AiMessageState.streaming
          ? AiMessageState.interrupted : state,
      createdAt: _optionalTime(m['createdAt']),
      modelId: m['modelId'] == null ? null : _modelId(m['modelId']),
      reason: reason as String?,
      sources: List.unmodifiable(refs.map(PortableAiSourceRef.fromJson)),
    );
  }
}

class PortableAiConversation {
  const PortableAiConversation({
    required this.id, required this.title,
    required this.updatedAt, required this.messages,
  });

  final String id;
  final String title;
  final DateTime updatedAt;
  final List<PortableAiMessage> messages;

  Map<String, Object?> toJson() => {
    'id': id, 'title': title,
    'updatedAt': updatedAt.toUtc().toIso8601String(),
    'messages': messages.map((m) => m.toJson()).toList(),
  };

  factory PortableAiConversation.fromJson(Object? input) {
    final m = _asMap(input, {'id', 'title', 'updatedAt', 'messages'});
    final title = m['title'];
    final messages = m['messages'];
    if (title is! String || title.length > 120 ||
        messages is! List || messages.length > 600) {
      throw const FormatException('Invalid portable AI conversation');
    }
    final parsed = messages.map(PortableAiMessage.fromJson).toList();
    if (parsed.map((e) => e.id).toSet().length != parsed.length) {
      throw const FormatException('Duplicate message IDs');
    }
    return PortableAiConversation(
      id: _limitedId(m['id'], 100), title: title,
      updatedAt: _requiredTime(m['updatedAt']),
      messages: List.unmodifiable(parsed),
    );
  }
}

/// A candidate representation under AI/conversations.json, not an S00 SAF
/// authority implementation. No endpoint, headers, credentials or approval.
class PortableAiArchive {
  const PortableAiArchive({
    required this.conversations,
    this.activeConversationId,
    this.configuredModelId,
  });

  static const format = 'omniflow.ai.conversations.v1';
  final List<PortableAiConversation> conversations;
  final String? activeConversationId;
  /// Current configured model label only; not historical per-message proof.
  final String? configuredModelId;

  Map<String, Object?> toJson() => {
    'format': format, 'schemaVersion': 1,
    if (activeConversationId != null)
      'activeConversationId': activeConversationId,
    if (configuredModelId != null)
      'configuredModelId': configuredModelId,
    'conversations': conversations.map((c) => c.toJson()).toList(),
  };

  String encode() {
    final result = jsonEncode(toJson());
    // Validate constructors supplied by consumers as well as decoded files.
    PortableAiArchive.decode(result);
    return result;
  }

  static PortableAiArchive decode(String input) {
    if (utf8.encode(input).length > 16 * 1024 * 1024) {
      throw const FormatException('AI archive exceeds byte limit');
    }
    final m = _asMap(jsonDecode(input), {
      'format', 'schemaVersion', 'activeConversationId',
      'configuredModelId', 'conversations',
    });
    if (m['format'] != format || m['schemaVersion'] != 1 ||
        m['conversations'] is! List ||
        (m['conversations'] as List).length > 80) {
      throw const FormatException('Unsupported portable AI archive');
    }
    final conversations = (m['conversations'] as List)
        .map(PortableAiConversation.fromJson).toList();
    final ids = conversations.map((c) => c.id).toSet();
    if (ids.length != conversations.length) {
      throw const FormatException('Duplicate AI conversation IDs');
    }
    final active = m['activeConversationId'];
    if (active != null && (active is! String || !ids.contains(active))) {
      throw const FormatException('Unknown active conversation ID');
    }
    return PortableAiArchive(
      conversations: List.unmodifiable(conversations),
      activeConversationId: active as String?,
      configuredModelId: m['configuredModelId'] == null
          ? null : _modelId(m['configuredModelId']),
    );
  }

  /// The import/backup entrypoint. Callers must supply current durable
  /// tombstones and permission-revoked source identities before displaying or
  /// activating restored conversations. A bare decode is format parsing only.
  static PortableAiArchive decodeForRestore(
    String input, {
    required Set<String> revokedSourceKeys,
  }) => decode(input).withoutRevokedSources(revokedSourceKeys);

  /// A revoked source invalidates the entire associated conversation, not
  /// merely its link: follow-up answers may contain copies of the source.
  PortableAiArchive withoutRevokedSources(Set<String> sourceKeys) {
    final kept = conversations.where((c) => !c.messages.any((message) =>
        message.sources.any((source) =>
            sourceKeys.contains(source.identityKey)))).toList();
    final ids = kept.map((c) => c.id).toSet();
    return PortableAiArchive(
      conversations: List.unmodifiable(kept),
      activeConversationId: ids.contains(activeConversationId)
          ? activeConversationId : null,
      configuredModelId: configuredModelId,
    );
  }
}

/// B07 legacy history has no per-message model/timestamp and may contain
/// selected reference snapshots with plaintext excerpts. Those conversations
/// are explicitly BLOCKED rather than silently producing a lossy export.
class LegacyAiPortablePreview {
  const LegacyAiPortablePreview({
    required this.candidate,
    required this.blockedConversationIds,
    required this.purgedConversationCount,
  });

  final PortableAiArchive candidate;
  final List<String> blockedConversationIds;
  final int purgedConversationCount;

  bool get isComplete =>
      blockedConversationIds.isEmpty && purgedConversationCount == 0;

  static LegacyAiPortablePreview inspect(
    AiChatData legacy, {
    required Set<String> purgedSourceIds,
  }) {
    final filtered = AiSourcePurgeGuard.withoutSources(
      legacy, purgedSourceIds,
    );
    final blocked = <String>[];
    final safe = <PortableAiConversation>[];
    for (final c in filtered.conversations) {
      if (c.messages.any((m) => m.contexts.isNotEmpty)) {
        blocked.add(c.id);
        continue;
      }
      safe.add(PortableAiConversation(
        id: c.id, title: c.title, updatedAt: c.updatedAt,
        messages: List.unmodifiable(c.messages.map((m) =>
          PortableAiMessage(
            id: m.id, role: m.role, text: m.content,
            state: m.state == AiMessageState.streaming
                ? AiMessageState.interrupted : m.state,
          ),
        )),
      ));
    }
    final active = safe.any((c) => c.id == filtered.activeConversationId)
        ? filtered.activeConversationId : null;
    final candidate = PortableAiArchive(
      conversations: List.unmodifiable(safe),
      activeConversationId: active,
      configuredModelId: legacy.settings.model,
    );
    candidate.encode();
    return LegacyAiPortablePreview(
      candidate: candidate,
      blockedConversationIds: List.unmodifiable(blocked),
      purgedConversationCount:
          legacy.conversations.length - filtered.conversations.length,
    );
  }
}

Map<String, Object?> _asMap(Object? input, Set<String> allowed) {
  if (input is! Map || input.keys.any(
      (key) => key is! String || !allowed.contains(key))) {
    throw const FormatException('Unknown portable AI metadata field');
  }
  return input.cast<String, Object?>();
}

String _limitedId(Object? value, int max) {
  if (value is! String || value.length > max ||
      !RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(value)) {
    throw const FormatException('Invalid portable AI identifier');
  }
  return value;
}

String _modelId(Object? value) {
  if (value is! String || value.length > 128 ||
      !RegExp(r'^[A-Za-z0-9._:/-]+$').hasMatch(value) ||
      value.contains('://')) {
    throw const FormatException('Invalid portable model identifier');
  }
  return value;
}

DateTime _requiredTime(Object? value) {
  if (value is! String) throw const FormatException('Invalid AI timestamp');
  final parsed = DateTime.tryParse(value);
  if (parsed == null || !parsed.isUtc ||
      !value.endsWith('Z')) {
    throw const FormatException('Expected explicit UTC timestamp');
  }
  return parsed.toUtc();
}

DateTime? _optionalTime(Object? value) =>
    value == null ? null : _requiredTime(value);
