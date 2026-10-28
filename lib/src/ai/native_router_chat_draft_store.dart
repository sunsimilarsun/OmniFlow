import 'package:flutter/services.dart';

import 'portable_ai_draft.dart';
import 'portable_router_ai_handoff.dart';

/// The native journal owns identity, immutable input and conditional revisions.
/// Terminal records may discard input while retaining their opaque identity.
class RouterDraftSnapshot {
  const RouterDraftSnapshot({
    required this.requestId,
    required this.revision,
    required this.state,
    required this.createdAt,
    this.rawInput,
    this.failureCode,
    this.deliveredMessageId,
  });

  final String requestId;
  final int revision;
  final PortableAiDraftState state;
  final DateTime createdAt;
  final String? rawInput;
  final String? failureCode;
  final String? deliveredMessageId;

  factory RouterDraftSnapshot.fromWire(Object? input) {
    if (input is! Map ||
        input['requestId'] is! String ||
        !_validId(input['requestId'] as String) ||
        input['revision'] is! int ||
        (input['revision'] as int) < 1 ||
        input['createdAt'] is! String ||
        input['sourceScreen'] != 'router') {
      throw const FormatException('Invalid native Router draft');
    }
    final created = DateTime.tryParse(input['createdAt'] as String);
    final state = PortableAiDraftState.values
        .where((s) => s.name == input['state'])
        .firstOrNull;
    final raw = input['rawInput'];
    final failure = input['failureCode'];
    final delivered = input['deliveredMessageId'];
    if (created == null ||
        !created.isUtc ||
        !(input['createdAt'] as String).endsWith('Z') ||
        state == null ||
        (raw != null &&
            (raw is! String ||
                raw.trim().isEmpty ||
                raw.length > 16000 ||
                raw.contains('\u0000'))) ||
        (raw == null &&
            state != PortableAiDraftState.acknowledged &&
            state != PortableAiDraftState.cancelled &&
            state != PortableAiDraftState.blocked) ||
        (failure != null && failure is! String) ||
        (delivered != null &&
            (delivered is! String || !_validId(delivered, 100))) ||
        (state == PortableAiDraftState.acknowledged && delivered == null) ||
        (state != PortableAiDraftState.acknowledged && delivered != null)) {
      throw const FormatException('Invalid native Router draft fields');
    }
    final result = RouterDraftSnapshot(
      requestId: input['requestId'] as String,
      revision: input['revision'] as int,
      state: state,
      createdAt: created,
      rawInput: raw as String?,
      failureCode: failure as String?,
      deliveredMessageId: delivered as String?,
    );
    // Reuse S07's bounded format and state validation whenever text exists.
    result.draft?.toMarkdown();
    return result;
  }

  PortableAiDraft? get draft => rawInput == null
      ? null
      : PortableAiDraft(
          requestId: requestId,
          rawInput: rawInput!,
          sourceScreen: 'router',
          searchScope: 'all',
          createdAt: createdAt,
          state: state == PortableAiDraftState.dispatchReserved
              ? PortableAiDraftState.deliveryUnknown
              : state,
          failureCode: failureCode,
          deliveredMessageId: deliveredMessageId,
        );
}

bool _validId(String id, [int max = 128]) =>
    id.isNotEmpty &&
    id.length <= max &&
    RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(id);

class NativeRouterChatDraftStore implements RouterChatDraftStore {
  NativeRouterChatDraftStore({MethodChannel? channel})
    : _channel = channel ?? const MethodChannel(channelName);

  static const channelName = 'dev.omniflow/router_ai_drafts.v1';
  final MethodChannel _channel;
  final _revisions = <String, int>{};

  static String describeFailure(Object error) {
    if (error is PlatformException) {
      switch (error.code) {
        case 'DRAFT_ACTIVE_LIMIT':
          return '含原文的草稿已达64条上限；请先在Router草稿中处理已有记录。输入仍保留。';
        case 'DRAFT_CAPACITY':
          return '草稿身份记录已达容量上限；不会删除旧身份来放行新请求。输入仍保留。';
        case 'DRAFT_REVISION_CONFLICT':
          return '草稿状态已在其他入口改变；请重新核对，不会自动重发。';
        case 'DRAFT_CORRUPT':
          return '持久草稿未通过完整性检查；原记录未被覆盖，不会自动重发。';
      }
    }
    return '草稿保存或状态核对失败；输入保留，不会自动重发。';
  }

  RouterDraftSnapshot _accept(Object? input, {String? expectedId}) {
    final result = RouterDraftSnapshot.fromWire(input);
    if (expectedId != null && result.requestId != expectedId) {
      throw const FormatException('Router draft identity mismatch');
    }
    _revisions[result.requestId] = result.revision;
    return result;
  }

  Future<RouterDraftSnapshot?> readSnapshot(String requestId) async {
    if (!_validId(requestId)) throw const FormatException('Invalid request ID');
    final raw = await _channel.invokeMethod<Object?>('readRouterAiDraft', {
      'requestId': requestId,
    });
    return raw == null ? null : _accept(raw, expectedId: requestId);
  }

  Future<List<RouterDraftSnapshot>> list() async {
    final raw = await _channel.invokeMethod<Object?>('listRouterAiDrafts');
    if (raw is! List || raw.length > 256) {
      throw const FormatException('Invalid Router draft list');
    }
    return List.unmodifiable(raw.map((value) => _accept(value)));
  }

  /// Called only after an explicit user send/new-request confirmation. Native
  /// generates the identity; this method cannot revive a caller-supplied ID.
  Future<RouterDraftSnapshot> create(
    String rawInput, {
    String? supersedesRequestId,
  }) async {
    if (rawInput.trim().isEmpty ||
        rawInput.length > 16000 ||
        rawInput.contains('\u0000') ||
        (supersedesRequestId != null && !_validId(supersedesRequestId))) {
      throw const FormatException('Invalid Router draft input');
    }
    final result = _accept(
      await _channel.invokeMethod<Object?>('createRouterAiDraft', {
        'rawInput': rawInput,
        if (supersedesRequestId != null)
          'supersedesRequestId': supersedesRequestId,
      }),
    );
    if (result.state != PortableAiDraftState.pending ||
        result.rawInput != rawInput) {
      throw const FormatException('New Router draft was not durably pending');
    }
    return result;
  }

  @override
  Future<PortableAiDraft?> read(String requestId) async =>
      (await readSnapshot(requestId))?.draft;

  @override
  Future<void> write(PortableAiDraft value) async {
    final expected = _revisions[value.requestId];
    if (expected == null)
      throw StateError('Router draft must be read before CAS');
    final result = _accept(
      await _channel.invokeMethod<Object?>('writeRouterAiDraft', {
        'requestId': value.requestId,
        'expectedRevision': expected,
        'state': value.state.name,
        if (value.failureCode != null) 'failureCode': value.failureCode,
        if (value.deliveredMessageId != null)
          'deliveredMessageId': value.deliveredMessageId,
      }),
      expectedId: value.requestId,
    );
    if (result.revision <= expected ||
        result.state != value.state ||
        (result.rawInput != null && result.rawInput != value.rawInput) ||
        result.deliveredMessageId != value.deliveredMessageId) {
      throw const FormatException('Router draft transition was not verified');
    }
  }
}
