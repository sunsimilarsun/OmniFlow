import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_trace_artifact_writer.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';
import 'package:omniflow/src/content/content_client.dart';

class _MemoryTraceStore implements AiTraceRunStore {
  final values = <String, AiTraceRun>{};

  @override
  Future<void> save(AiTraceRun run) async => values[run.runId] = run;
  @override
  Future<AiTraceRun?> read(String runId) async => values[runId];
  @override
  Future<List<AiTraceRun>> listForSource(String itemId) async =>
      values.values.where((run) => run.sourceItemId == itemId).toList();
  @override
  Future<void> delete(String runId) async => values.remove(runId);
}

AiTraceRun _sample(AiContentTemplate template) => AiTraceRun(
  runId: 'r3-draft-${template.id}',
  sourceItemId: '11111111-1111-1111-1111-111111111111',
  sourceRevision: 3,
  sourceBodyHash: 'source-body-hash',
  sourceTitle: '备忘录',
  sourceKind: 'note',
  snapshotText: '原文摘录',
  rangeStart: 0,
  rangeEnd: 4,
  providerOrigin: 'https://api.example.com',
  model: 'test-model',
  templateId: template.id,
  templateVersion: template.version,
  createdAt: DateTime.utc(2026, 10, 27),
  status: AiTraceRunStatus.complete,
  output: '- [ ] 查看并确认',
);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('new planning templates preserve legacy versions and never authorize actions', () {
    expect(AiContentTemplate.summary.version, 'b07-p1-v1');
    expect(AiContentTemplate.translate.version, 'b07-p1-v1');
    for (final template in [
      AiContentTemplate.actionItems,
      AiContentTemplate.scheduleDraft,
    ]) {
      expect(template.isPlanningDraft, isTrue);
      expect(template.version, 'r3-draft-v1');
      expect(template.instruction(), contains('草稿'));
      expect(template.instruction(), contains('不得'));
      final restored = AiTraceRun.fromJson(_sample(template).toJson());
      expect(restored.templateId, template.id);
      expect(restored.templateVersion, template.version);
      expect(template.artifactTitle('备忘录'), contains('草稿'));
    }
  });

  for (final template in [
    AiContentTemplate.actionItems,
    AiContentTemplate.scheduleDraft,
  ]) {
    test('${template.id} saves an editable B05 note with AI provenance',
        () async {
      final store = _MemoryTraceStore();
      final calls = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call.method);
        expect(call.method, 'create');
        final args = call.arguments as Map;
        final content = args['content'] as Map;
        expect(content['kind'], 'note');
        expect(content['bodyState'], 'user_authored');
        expect(content['title'], startsWith(
          template == AiContentTemplate.actionItems ? '行动项草稿' : '日程草稿',
        ));
        expect((content['tags'] as List), contains('ai-draft'));
        expect(content['body'], '- [ ] 查看并确认');
        expect((args['relations'] as List).single, {
          'toItemId': '11111111-1111-1111-1111-111111111111',
          'relationType': 'derived_from',
        });
        return <String, Object?>{
          'protocolVersion': 1,
          'requestId': (call.arguments as Map)['requestId'],
          'data': <String, Object?>{
            'itemId': '22222222-2222-2222-2222-222222222222',
            'revision': 1,
            'created': true,
          },
        };
      });
      final saved = await AiTraceArtifactWriter(
        contentClient: ContentClient(channel: channel),
        runStore: store,
      ).save(_sample(template));
      expect(saved.artifactItemId, isNotNull);
      expect(calls, <String>['create']);
      expect(store.values[saved.runId]!.artifactWriteKey, isNotNull);
    });
  }
}
