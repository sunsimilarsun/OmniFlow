import '../content/content_client.dart';
import '../content/content_write.dart';
import 'ai_trace_run.dart';

/// Single B07-to-B05 artifact write path, shared by the live page and run
/// history. No separate persistence schema or model transport is introduced.
class AiTraceArtifactWriter {
  const AiTraceArtifactWriter({
    required this.contentClient,
    required this.runStore,
  });

  final ContentClient contentClient;
  final AiTraceRunStore runStore;

  Future<AiTraceRun> save(AiTraceRun original) async {
    if (original.artifactItemId != null) return original;
    if (original.output.trim().isEmpty) {
      throw const FormatException('There is no generated text to save');
    }
    final template = AiContentTemplate.values
        .where((item) => item.id == original.templateId).firstOrNull;
    if (template == null) {
      throw const FormatException('Unknown AI artifact template');
    }

    // The durable key must exist before the native request can start.
    // A subsequent invocation (including after process restart) checks
    // the original B05 receipt first instead of blindly issuing a new write.
    final hasPreviousKey = original.artifactWriteKey != null;
    var run = original;
    if (!hasPreviousKey) {
      run = run.copyWith(artifactWriteKey: ContentClient.newIdempotencyKey());
      await runStore.save(run);
    }
    final key = run.artifactWriteKey!;
    // Confirmed planning drafts become editable B05 notes. Keep the model
    // provenance in tags/source relation and the original B07 run.
    final planningDraft = template.isPlanningDraft;
    final incomplete = run.status != AiTraceRunStatus.complete;
    final label = 'AI · ${run.model}';
    final content = <String, Object?>{
      'kind': planningDraft ? 'note' : 'ai_summary',
      'title': template.artifactTitle(run.sourceTitle, incomplete: incomplete),
      'body': run.output,
      'bodyState': planningDraft ? 'user_authored' : 'generated',
      // Full coverage refers to the current model output, not source coverage.
      'bodyCoverage': 'full',
      'sourceLabel': label.length <= 120 ? label : label.substring(0, 120),
      'tags': <String>[
        'ai',
        if (template.isPlanningDraft) 'ai-draft',
        'ai-${run.templateId}',
        'ai-run-${run.runId}',
        if (incomplete) 'ai-incomplete',
      ],
    };
    final relations = <Map<String, Object?>>[
      {'toItemId': run.sourceItemId, 'relationType': 'derived_from'},
    ];
    final send = () => contentClient.create(
      content: content,
      relations: relations,
      idempotencyKey: key,
    );
    final writer = ContentWriteService(contentClient);
    final result = hasPreviousKey
        ? await writer.recover(method: 'create', idempotencyKey: key, send: send)
        : await writer.run(method: 'create', idempotencyKey: key, send: send);
    final saved = run.copyWith(
      artifactItemId: result.itemId,
      artifactIncomplete: incomplete,
    );
    await runStore.save(saved);
    return saved;
  }
}
