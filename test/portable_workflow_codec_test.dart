import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/workflows/operation_checkpoint.dart';
import 'package:omniflow/src/workflows/portable_workflow_codec.dart';

void main() {
  final now = DateTime.utc(2026, 10, 27, 8);

  OperationCheckpoint sample({
    OperationStage stage = OperationStage.running,
  }) => OperationCheckpoint(
    operationId: 'ai-trace-001',
    sourceItemId: '11111111-1111-1111-1111-111111111111',
    sourceRevision: 7,
    sourceFingerprint: 'sha256bodyhash123',
    traceRunId: 'trace-001',
    stage: stage,
    updatedAt: now,
    artifactRefs: const [
      'b07-run:trace-001', 'b05-item:item-007',
    ],
  );

  test('pointer-only workflow resumes as interrupted and never executes', () {
    final text = PortableWorkflowCodec.encode(sample());
    expect(text, isNot(contains('apiKey')));
    expect(text, isNot(contains('Authorization')));
    expect(text, isNot(contains('approval')));
    expect(text, isNot(contains('Bearer')));
    expect(text, isNot(contains('snapshotText')));
    expect(text, isNot(contains('output')));
    final imported = PortableWorkflowCodec.decode(
      text, revokedSourceIds: const {},
    );
    expect(imported.operationId, 'ai-trace-001');
    expect(imported.sourceRevision, 7);
    expect(imported.stage, OperationStage.interrupted);
    expect(imported.canContinueManually, isTrue);
    expect(imported.canReplayAutomatically, isFalse);
  });

  test('backup cannot restore a source-deleted workflow pointer', () {
    final text = PortableWorkflowCodec.encode(sample());
    expect(() => PortableWorkflowCodec.decode(
      text, revokedSourceIds: {
        '11111111-1111-1111-1111-111111111111',
      },
    ), throwsA(isA<PortableWorkflowSourceRevoked>()));
  });

  test('unknown root, approval, credential, or raw URL-shaped artifact fails', () {
    final json = jsonDecode(PortableWorkflowCodec.encode(sample()))
        as Map<String, dynamic>;
    json['approval'] = true;
    expect(() => PortableWorkflowCodec.decode(
      jsonEncode(json), revokedSourceIds: const {},
    ), throwsFormatException);
    json.remove('approval');
    (json['checkpoint'] as Map<String, dynamic>)['token'] = 'secret';
    expect(() => PortableWorkflowCodec.decode(
      jsonEncode(json), revokedSourceIds: const {},
    ), throwsFormatException);
    (json['checkpoint'] as Map<String, dynamic>).remove('token');
    (json['checkpoint'] as Map<String, dynamic>)['artifactRefs'] =
        ['https://example.com/signed?token=secret'];
    expect(() => PortableWorkflowCodec.decode(
      jsonEncode(json), revokedSourceIds: const {},
    ), throwsFormatException);
  });

  test('unknown, completed and cancelled stages are never auto-replayed', () {
    for (final stage in [
      OperationStage.externalResultUnknown,
      OperationStage.complete,
      OperationStage.cancelled,
    ]) {
      final restored = PortableWorkflowCodec.decode(
        PortableWorkflowCodec.encode(sample(stage: stage)),
        revokedSourceIds: const {},
      );
      expect(restored.stage, stage);
      expect(restored.canReplayAutomatically, isFalse);
      expect(restored.canContinueManually, isFalse);
    }
  });

  test('reject unsupported schema and resume policy rather than reset', () {
    final json = jsonDecode(PortableWorkflowCodec.encode(sample()))
        as Map<String, dynamic>;
    json['schemaVersion'] = 3;
    expect(() => PortableWorkflowCodec.decode(
      jsonEncode(json), revokedSourceIds: const {},
    ), throwsFormatException);
    json['schemaVersion'] = 1;
    (json['checkpoint'] as Map<String, dynamic>)['resumePolicy'] = 'auto';
    expect(() => PortableWorkflowCodec.decode(
      jsonEncode(json), revokedSourceIds: const {},
    ), throwsFormatException);
  });
}
