import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../ai/ai_chat_controller.dart';
import '../ai/ai_context.dart';
import '../ai/ai_credentials.dart';
import '../ai/ai_models.dart';
import '../ai/ai_trace_run.dart';
import '../ai/ai_trace_artifact_writer.dart';
import '../ai/widgets/ai_model_settings_sheet.dart';
import '../content/content_client.dart';
import '../content/content_write.dart';
import '../security/ai_credential_adapter.dart';
import '../workflows/operation_checkpoint.dart';

/// An AI plan is text, not an authorization to schedule or execute anything.
/// The same review gate applies to live runs and history/recovery entrypoints.
Future<bool> _reviewPlanningDraft(BuildContext context, AiTraceRun run) async {
  final template = AiContentTemplate.values
      .where((item) => item.id == run.templateId).firstOrNull;
  if (template == null || !template.isPlanningDraft) return true;
  return await showDialog<bool>(
    context: context,
    builder: (dialogContext) => AlertDialog(
      title: const Text('核对 AI 草稿后另存'),
      content: SizedBox(
        width: 620,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('来源：${run.sourceTitle}'),
              Text('类型：${template.label}'),
              const SizedBox(height: 8),
              const Text('确认后将另存为带 AI 来源标签的可编辑备忘录，'
                  '不会创建待办、提醒、闹钟或日历事件。'
                  '请先核对文本，再由你决定是否保存。'),
              const SizedBox(height: 10),
              ConstrainedBox(
                constraints: const BoxConstraints(maxHeight: 320),
                child: SingleChildScrollView(
                  child: SelectableText(run.output),
                ),
              ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(dialogContext, false),
          child: const Text('取消'),
        ),
        FilledButton(
          key: const Key('ai-draft-confirm-save'),
          onPressed: () => Navigator.pop(dialogContext, true),
          child: const Text('确认另存草稿'),
        ),
      ],
    ),
  ) ?? false;
}

class AiContentProcessPage extends StatefulWidget {
  const AiContentProcessPage({
    super.key,
    required this.source,
    required this.contentClient,
    this.credentialStore,
    this.controller,
    this.runStore,
    this.resumeFromRun,
  });

  final ContentEntry source;
  final ContentClient contentClient;
  final AiCredentialStore? credentialStore;
  final AiChatController? controller;
  final AiTraceRunStore? runStore;
  /// An explicit retry retains the previous output but not its approval.
  final AiTraceRun? resumeFromRun;

  @override
  State<AiContentProcessPage> createState() => _AiContentProcessPageState();
}

class _AiContentProcessPageState extends State<AiContentProcessPage> {
  static const _maxSnapshotChars = 12000;

  late ContentEntry _source;
  late final AiChatController _controller;
  late final bool _ownsController;
  late final AiTraceRunStore _runStore;
  final _rangeStart = TextEditingController();
  final _rangeEnd = TextEditingController();
  final _targetLanguage = TextEditingController(text: '简体中文');
  AiContentTemplate _template = AiContentTemplate.summary;
  AiTraceRun? _run;
  String? _error;
  bool _running = false;
  bool _previewBusy = false;
  bool _savingArtifact = false;
  bool _artifactWriteUncertain = false;

  @override
  void initState() {
    super.initState();
    _source = widget.source;
    _ownsController = widget.controller == null;
    _controller = widget.controller ??
        AiChatController(credentialStore: widget.credentialStore);
    _runStore = widget.runStore ?? CheckpointingAiTraceRunStore(
      delegate: PreferencesAiTraceRunStore(),
      checkpoints: OperationCheckpointStore(),
    );
    _resetRangeForSource();
    _prefillReviewedInput();
    unawaited(_controller.load());
  }

  @override
  void dispose() {
    if (_ownsController) {
      _controller.dispose();
    } else {
      _controller.cancelAll();
      unawaited(_controller.stop());
    }
    _rangeStart.dispose();
    _rangeEnd.dispose();
    _targetLanguage.dispose();
    super.dispose();
  }

  void _resetRangeForSource() {
    _rangeStart.text = '0';
    _rangeEnd.text = _source.body.length <= _maxSnapshotChars
        ? _source.body.length.toString()
        : '0';
  }

  /// Only a matching source/body/UTF-16 selection can prefill a new run.
  /// A stale input always starts with a fresh user-selected range.
  void _prefillReviewedInput() {
    final previous = widget.resumeFromRun;
    if (previous == null ||
        AiResumePolicy.inspect(previous, _source) != AiResumeInputState.ready) {
      return;
    }
    final template = AiContentTemplate.values
        .where((item) => item.id == previous.templateId).firstOrNull;
    if (template != null) _template = template;
    _rangeStart.text = previous.rangeStart.toString();
    _rangeEnd.text = previous.rangeEnd.toString();
  }

  String? get _sourceBodyHash => _source.fields['bodyHash'] as String?;

  String _providerOrigin() {
    final uri = Uri.tryParse(_controller.settings.baseUrl.trim());
    return uri?.origin ?? _controller.settings.baseUrl.trim();
  }

  void _setError(String message) {
    if (!mounted) return;
    setState(() => _error = message);
  }

  Future<void> _openSettings() async {
    if (!_controller.ready || _controller.sending || _controller.preparing) return;
    await showDialog<void>(
      context: context,
      builder: (_) => AiModelSettingsSheet(controller: _controller),
    );
    if (mounted) setState(() {});
  }

  bool _isUtf16Boundary(String text, int index) {
    if (index <= 0 || index >= text.length) return true;
    final previous = text.codeUnitAt(index - 1);
    final current = text.codeUnitAt(index);
    final previousIsHigh = previous >= 0xD800 && previous <= 0xDBFF;
    final currentIsLow = current >= 0xDC00 && current <= 0xDFFF;
    return !(previousIsHigh && currentIsLow);
  }

  int _safeBoundaryAtOrBefore(String text, int index) {
    var value = index.clamp(0, text.length).toInt();
    if (!_isUtf16Boundary(text, value)) value--;
    return value;
  }

  int _safeBoundaryAtOrAfter(String text, int index) {
    var value = index.clamp(0, text.length).toInt();
    if (!_isUtf16Boundary(text, value)) value++;
    return value.clamp(0, text.length).toInt();
  }

  ({int start, int end})? _selectedRange() {
    final start = int.tryParse(_rangeStart.text.trim());
    final end = int.tryParse(_rangeEnd.text.trim());
    if (start == null || end == null || start < 0 || end <= start ||
        end > _source.body.length) {
      _setError('请输入有效的正文文本范围。');
      return null;
    }
    if (!_isUtf16Boundary(_source.body, start) ||
        !_isUtf16Boundary(_source.body, end)) {
      _setError('范围边界不能切在同一个 Unicode 字符中间。');
      return null;
    }
    if (end - start > _maxSnapshotChars) {
      _setError('单次外发正文最多 $_maxSnapshotChars 个 UTF-16 代码单元；请明确缩小片段范围。');
      return null;
    }
    if (_source.body.substring(start, end).trim().isEmpty) {
      _setError('选择的正文片段不能为空。');
      return null;
    }
    return (start: start, end: end);
  }

  void _selectFirstChunk() {
    setState(() {
      _rangeStart.text = '0';
      _rangeEnd.text = _safeBoundaryAtOrBefore(
        _source.body, _source.body.length.clamp(0, _maxSnapshotChars).toInt(),
      ).toString();
      _error = null;
    });
  }

  void _selectLastChunk() {
    final end = _source.body.length;
    final start = _safeBoundaryAtOrAfter(
      _source.body, (end - _maxSnapshotChars).clamp(0, end).toInt(),
    );
    setState(() {
      _rangeStart.text = start.toString();
      _rangeEnd.text = end.toString();
      _error = null;
    });
  }

  Future<bool> _showOutboundPreview({
    required ContentEntry current,
    required String snapshot,
    required int start,
    required int end,
    required String bodyHash,
    required String providerOrigin,
    required String model,
    required AiContentTemplate template,
    required String actualWireMessage,
  }) async {
    return await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('确认外发范围'),
        content: SizedBox(
          width: 680,
          child: SingleChildScrollView(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                Text('目标服务：$providerOrigin'),
                Text('模型：$model'),
                Text('模板：${template.label} · ${template.version}'),
                Text('来源：${current.title}'),
                Text('正文范围：$start–$end / ${current.body.length}（UTF-16 索引）'),
                Text('正文 hash：$bodyHash'),
                const SizedBox(height: 10),
                const Text('实际发送的用户消息（不含鉴权请求头）：'),
                const SizedBox(height: 6),
                Container(
                  constraints: const BoxConstraints(maxHeight: 320),
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    border: Border.all(color: Theme.of(dialogContext).colorScheme.outlineVariant),
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: SingleChildScrollView(child: SelectableText(actualWireMessage)),
                ),
                const SizedBox(height: 8),
                Text('本次正文快照为 $start–$end，共 ${snapshot.length} 个 UTF-16 代码单元。'),
                const Text('新建独立 AI 会话，不自动附加既往聊天或其他资料。'),
                const Text('引用材料只作为待处理文本，不授予工具或系统动作权限。'),
              ],
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消'),
          ),
          FilledButton(
            key: const Key('ai-trace-confirm-send'),
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('确认并发送'),
          ),
        ],
      ),
    ) ?? false;
  }

  Future<void> _previewAndRun() async {
    if (_running || _savingArtifact || _previewBusy ||
        _controller.sending || _controller.preparing || _controller.testing) return;
    setState(() { _previewBusy = true; _error = null; });
    try {
      await _previewAndRunOnce();
    } finally {
      if (mounted) setState(() => _previewBusy = false);
    }
  }

  Future<void> _previewAndRunOnce() async {
    if (!_controller.ready) {
      _setError(_controller.loadError ?? 'AI 配置尚未加载完成。');
      return;
    }
    if (!_controller.hasApiKey) {
      _setError('请先配置模型 API Key，再执行真实请求。');
      return;
    }
    if (_controller.settings.validate() != null) {
      _setError('模型配置无效，请先检查 API 地址与参数。');
      return;
    }
    final template = _template;
    final targetLanguage = _targetLanguage.text.trim();
    if (template == AiContentTemplate.translate &&
        (targetLanguage.isEmpty || targetLanguage.length > 40 ||
         RegExp(r'[\r\n]').hasMatch(targetLanguage))) {
      _setError('目标语言只能填写 1–40 个字符，不能包含换行。');
      return;
    }
    final modelSettings = jsonEncode(_controller.settings.toJson());
    final range = _selectedRange();
    if (range == null) return;

    ContentEntry latest;
    try {
      latest = await widget.contentClient.get(_source.itemId);
    } on PlatformException catch (error) {
      _setError('发送前无法复核来源（${error.code}）。');
      return;
    } catch (_) {
      _setError('发送前无法重新读取来源。');
      return;
    }
    if (!mounted) return;
    final latestHash = latest.fields['bodyHash'] as String?;
    if (latestHash == null || latestHash.isEmpty) {
      _setError('来源缺少正文 hash，不能建立可追溯快照。');
      return;
    }
    final previousHash = _sourceBodyHash;
    if (previousHash != null && latestHash != previousHash) {
      if (!mounted) return;
      setState(() {
        _source = latest;
        _resetRangeForSource();
        _error = '原文正文已变化。已重新载入，请重新选择范围并预览后再发送。';
      });
      return;
    }
    if (range.end > latest.body.length) {
      if (!mounted) return;
      setState(() {
        _source = latest;
        _resetRangeForSource();
        _error = '原文长度已变化，请重新选择片段。';
      });
      return;
    }
    final snapshot = latest.body.substring(range.start, range.end);
    final providerOrigin = _providerOrigin();
    final model = _controller.settings.model.trim();
    if (jsonEncode(_controller.settings.toJson()) != modelSettings) {
      _setError('模型配置已发生变化，请重新预览。');
      return;
    }
    final selectedContext = AiChatContext(
      kind: 'content_snapshot',
      referenceId: 'content:${latest.itemId}:$latestHash:${range.start}-${range.end}',
      title: latest.title,
      excerpt: snapshot,
    );
    final prompt = '${template.instruction(targetLanguage: targetLanguage)}\n\n'
        '本次只处理已明确选择并预览的引用快照。';
    final wireMessage = AiChatMessage(
      id: 'preview', role: AiRole.user, content: prompt,
      contexts: [selectedContext],
    ).wireContent;
    final approved = await _showOutboundPreview(
      current: latest,
      snapshot: snapshot,
      start: range.start,
      end: range.end,
      bodyHash: latestHash,
      providerOrigin: providerOrigin,
      model: model,
      template: template,
      actualWireMessage: wireMessage,
    );
    if (!approved || !mounted) return;

    // Freeze both the source body and model target after the preview. A changed
    // source is not silently re-sent, and a changed provider requires a new preview.
    ContentEntry beforeSend;
    try {
      beforeSend = await widget.contentClient.get(latest.itemId);
    } on PlatformException catch (error) {
      _setError('确认后无法再次复核来源（${error.code}），本次未发送。');
      return;
    } catch (_) {
      _setError('确认后无法再次复核来源，本次未发送。');
      return;
    }
    final beforeHash = beforeSend.fields['bodyHash'] as String?;
    if (beforeHash != latestHash ||
        beforeSend.title != latest.title || beforeSend.kind != latest.kind ||
        range.end > beforeSend.body.length ||
        beforeSend.body.substring(range.start, range.end) != snapshot) {
      if (mounted) setState(() {
        _source = beforeSend;
        _resetRangeForSource();
        _error = '原文在确认后发生变化，本次未发送。请重新选择并预览。';
      });
      return;
    }
    if (jsonEncode(_controller.settings.toJson()) != modelSettings ||
        _providerOrigin() != providerOrigin ||
        _controller.settings.model.trim() != model ||
        !_controller.hasApiKey) {
      _setError('模型或服务地址在预览后发生变化，本次未发送；请重新预览。');
      return;
    }
    await _runSnapshot(
      source: beforeSend,
      snapshot: snapshot,
      start: range.start,
      end: range.end,
      bodyHash: latestHash,
      providerOrigin: providerOrigin,
      model: model,
      frozenSettings: modelSettings,
      template: template,
      prompt: prompt,
      selectedContext: selectedContext,
    );
  }

  Future<void> _runSnapshot({
    required ContentEntry source,
    required String snapshot,
    required int start,
    required int end,
    required String bodyHash,
    required String providerOrigin,
    required String model,
    required String frozenSettings,
    required AiContentTemplate template,
    required String prompt,
    required AiChatContext selectedContext,
  }) async {
    setState(() {
      _running = true;
      _error = null;
      _artifactWriteUncertain = false;
    });
    AiTraceRun? run;
    String? failure;
    String? conversationId;
    try {
      final previousId = _controller.selectedConversation?.id;
      await _controller.createConversation();
      final newConversation = _controller.selectedConversation;
      if (newConversation == null || newConversation.id == previousId ||
          newConversation.messages.isNotEmpty) {
        throw StateError('cannot allocate isolated conversation');
      }
      conversationId = newConversation.id;
      final runId = PreferencesAiTraceRunStore.newRunId();
      run = AiTraceRun(
        runId: runId,
        sourceItemId: source.itemId,
        sourceRevision: source.revision,
        sourceBodyHash: bodyHash,
        sourceTitle: source.title,
        sourceKind: source.kind,
        snapshotText: snapshot,
        rangeStart: start,
        rangeEnd: end,
        providerOrigin: providerOrigin,
        model: model,
        templateId: template.id,
        templateVersion: template.version,
        createdAt: DateTime.now(),
        status: AiTraceRunStatus.prepared,
      );
      await _runStore.save(run);
      if (jsonEncode(_controller.settings.toJson()) != frozenSettings ||
          !_controller.hasApiKey || !mounted) {
        failure = '外发配置或页面状态在准备期间发生变化，本次未发送。';
      } else {
        run = run.copyWith(status: AiTraceRunStatus.running);
        await _runStore.save(run);
        if (mounted) setState(() => _run = run);
        await _controller.send(prompt, selectedContexts: [selectedContext]);
      }
    } catch (_) {
      failure ??= 'AI 处理流程发生异常，请核对本地追溯记录和聊天历史。';
    } finally {
      if (run != null) {
        final conversation = _controller.selectedConversation;
        AiChatMessage? response;
        if (conversationId != null && conversation?.id == conversationId &&
            conversation!.messages.isNotEmpty) {
          final last = conversation.messages.last;
          if (last.role == AiRole.assistant) response = last;
        }
        final status = switch (response?.state) {
          AiMessageState.complete => AiTraceRunStatus.complete,
          AiMessageState.interrupted => AiTraceRunStatus.interrupted,
          AiMessageState.failed => AiTraceRunStatus.failed,
          _ => mounted ? AiTraceRunStatus.failed : AiTraceRunStatus.interrupted,
        };
        run = run.copyWith(status: status, output: response?.content ?? '');
        try {
          await _runStore.save(run);
        } catch (_) {
          failure = '本地追溯状态保存失败；不能认定本次处理已完整留痕。';
        }
      }
      if (mounted) setState(() {
        _run = run;
        _running = false;
        if (failure != null) {
          _error = failure;
        } else if (run?.status == AiTraceRunStatus.failed) {
          _error = _controller.error ?? '处理失败；可查看 AI 聊天历史与本地追溯记录。';
        }
        if (_runStore is CheckpointingAiTraceRunStore &&
            (_runStore as CheckpointingAiTraceRunStore).checkpointWriteFailed) {
          _error = 'B11 检查点索引保存失败；B07 原有追溯记录仍保留。';
        }
      });
    }
  }

  String _liveOutput() {
    final conversation = _controller.selectedConversation;
    if (conversation == null || conversation.messages.isEmpty) return '';
    final last = conversation.messages.last;
    return last.role == AiRole.assistant ? last.content : '';
  }

  Future<AiTraceRun?> _readPendingRun(String runId) async {
    try {
      return await _runStore.read(runId);
    } catch (_) {
      return null;
    }
  }

  Future<void> _saveArtifact({bool recover = false}) async {
    final run = _run;
    if (run == null || run.output.trim().isEmpty || _savingArtifact ||
        run.artifactItemId != null || (_artifactWriteUncertain && !recover)) return;
    if (!await _reviewPlanningDraft(context, run) || !mounted) return;
    final incomplete = run.status != AiTraceRunStatus.complete;
    setState(() {
      _savingArtifact = true;
      _artifactWriteUncertain = false;
      _error = null;
    });
    try {
      final saved = await AiTraceArtifactWriter(
        contentClient: widget.contentClient,
        runStore: _runStore,
      ).save(run);
      if (!mounted) return;
      setState(() { _run = saved; _artifactWriteUncertain = false; });
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(incomplete
            ? '已另存不完整产物，并保留中断/失败标记。'
            : 'AI 产物已另存到内容库。'),
      ));
    } on ContentWriteUncertain {
      final pending = await _readPendingRun(run.runId);
      if (mounted) setState(() {
        _run = pending ?? run;
        _artifactWriteUncertain = true;
        _error = '产物回执尚未确认；可用已持久化的原幂等键核对。';
      });
    } on PlatformException catch (error) {
      final pending = await _readPendingRun(run.runId);
      if (mounted) setState(() {
        _run = pending ?? run;
        _error = '另存内容失败（${error.code}）。原幂等键已保留供再次核对。';
      });
    } catch (_) {
      final pending = await _readPendingRun(run.runId);
      if (mounted) setState(() {
        _run = pending ?? run;
        _artifactWriteUncertain = pending?.artifactWriteKey != null;
        _error = _artifactWriteUncertain
            ? '另存状态尚未确认，请先查原回执；不要生成新键重复提交。'
            : '本地准备或另存失败，未确认有任何远端写入。';
      });
    } finally {
      if (mounted) setState(() => _savingArtifact = false);
    }
  }

  Future<void> _openTrace(AiTraceRun run) async {
    await Navigator.of(context).push<void>(MaterialPageRoute(
      builder: (_) => AiTraceSnapshotPage(
        runId: run.runId,
        contentClient: widget.contentClient,
        runStore: _runStore,
      ),
    ));
  }

  Future<void> _openHistory() async {
    if (_running || _previewBusy || _savingArtifact) return;
    await Navigator.of(context).push<void>(MaterialPageRoute(
      builder: (_) => AiTraceHistoryPage(
        sourceItemId: _source.itemId,
        contentClient: widget.contentClient,
        runStore: _runStore,
      ),
    ));
  }

  Widget _rangeEditor(BuildContext context) {
    final tooLong = _source.body.length > _maxSnapshotChars;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('外发正文范围', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 6),
          Text('已保存正文长度：${_source.body.length} 个 UTF-16 代码单元；单次最多 $_maxSnapshotChars。'),
          if (tooLong)
            const Padding(
              padding: EdgeInsets.only(top: 6),
              child: Text('全文超过预算，不会静默截断。请明确选择一个片段后再预览。'),
            ),
          const SizedBox(height: 10),
          Row(children: [
            Expanded(child: TextField(
              key: const Key('ai-trace-range-start'),
              controller: _rangeStart,
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(labelText: '开始字符', border: OutlineInputBorder()),
            )),
            const SizedBox(width: 10),
            Expanded(child: TextField(
              key: const Key('ai-trace-range-end'),
              controller: _rangeEnd,
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(labelText: '结束字符（不含）', border: OutlineInputBorder()),
            )),
          ]),
          if (tooLong) ...[
            const SizedBox(height: 8),
            Wrap(spacing: 8, children: [
              OutlinedButton(onPressed: _selectFirstChunk, child: const Text('选择前 12000 字符')),
              OutlinedButton(onPressed: _selectLastChunk, child: const Text('选择后 12000 字符')),
            ]),
          ],
        ]),
      ),
    );
  }

  Widget _resultCard(BuildContext context) {
    final run = _run;
    final live = _running ? _liveOutput() : (run?.output ?? '');
    if (run == null && live.isEmpty) return const SizedBox.shrink();
    final statusText = _running
        ? '生成中'
        : switch (run?.status) {
            AiTraceRunStatus.complete => '已完成',
            AiTraceRunStatus.interrupted => '已停止 · 结果不完整',
            AiTraceRunStatus.failed => '生成失败 · 可能包含部分结果',
            AiTraceRunStatus.prepared => '已准备',
            AiTraceRunStatus.running => '生成中',
            null => '未知',
          };
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Expanded(child: Text('模型产物 · $statusText',
                style: Theme.of(context).textTheme.titleMedium)),
            if (_running)
              FilledButton.tonalIcon(
                key: const Key('ai-trace-stop'),
                onPressed: () => unawaited(_controller.stop()),
                icon: const Icon(Icons.stop),
                label: const Text('停止'),
              ),
          ]),
          const SizedBox(height: 8),
          if (live.isEmpty)
            const Text('尚未收到文本。')
          else
            SelectableText(live),
          if (run != null &&
              (AiContentTemplate.values
                  .where((item) => item.id == run.templateId)
                  .firstOrNull?.isPlanningDraft ?? false))
            const Padding(
              padding: EdgeInsets.only(top: 8),
              child: Text('AI 生成草稿 · 尚未创建任何系统待办、提醒或日历事项。'),
            ),
          if (run != null && !_running) ...[
            const SizedBox(height: 12),
            Wrap(spacing: 8, runSpacing: 8, children: [
              OutlinedButton.icon(
                onPressed: () => _openTrace(run),
                icon: const Icon(Icons.link_outlined),
                label: const Text('查看当次输入引用'),
              ),
              if (run.output.isNotEmpty && run.artifactItemId == null &&
                  !_artifactWriteUncertain)
                FilledButton.icon(
                  key: const Key('ai-trace-save-artifact'),
                  onPressed: _savingArtifact ? null : () => _saveArtifact(),
                  icon: const Icon(Icons.save_alt),
                  label: Text(_savingArtifact ? '正在另存' : '另存到内容库'),
                ),
              if (_artifactWriteUncertain)
                OutlinedButton(
                  onPressed: _savingArtifact ? null : () => _saveArtifact(recover: true),
                  child: const Text('查询原回执并重试'),
                ),
              if (run.artifactItemId != null)
                const Chip(label: Text('已另存到内容库')),
            ]),
          ],
        ]),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _controller,
      builder: (context, _) => Scaffold(
        appBar: AppBar(title: const Text('AI 处理已保存内容')),
        body: SafeArea(child: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            Text(_source.title, style: Theme.of(context).textTheme.headlineSmall),
            const SizedBox(height: 4),
            Text('来源类型：${_source.kind} · 保存范围：${_source.bodyCoverage}'),
            const SizedBox(height: 8),
            Align(
              alignment: Alignment.centerLeft,
              child: OutlinedButton.icon(
                key: const Key('ai-trace-open-history'),
                onPressed: _running || _previewBusy ? null : _openHistory,
                icon: const Icon(Icons.history_outlined),
                label: const Text('查看本篇处理记录'),
              ),
            ),
            const SizedBox(height: 14),
            if (!_controller.ready)
              Card(child: Padding(
                padding: const EdgeInsets.all(16),
                child: Row(children: [
                  if (_controller.loading) const SizedBox(
                    width: 18, height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  ),
                  const SizedBox(width: 10),
                  Expanded(child: Text(_controller.loadError ?? '正在读取 AI 设置与凭据…')),
                ]),
              )),
            if (_controller.ready) ...[
              Card(child: Padding(
                padding: const EdgeInsets.all(14),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('目标服务', style: Theme.of(context).textTheme.titleMedium),
                  const SizedBox(height: 6),
                  Text(_providerOrigin()),
                  Text('模型：${_controller.settings.model}'),
                  if (!_controller.hasApiKey)
                    const Padding(
                      padding: EdgeInsets.only(top: 6),
                      child: Text('尚未配置可用 API Key；不会发送请求。'),
                    ),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    onPressed: _running || _previewBusy ? null : _openSettings,
                    icon: const Icon(Icons.tune),
                    label: const Text('模型与 API 设置'),
                  ),
                ]),
              )),
              const SizedBox(height: 10),
              DropdownButtonFormField<AiContentTemplate>(
                key: const Key('ai-trace-template'),
                value: _template,
                decoration: const InputDecoration(labelText: '处理模板', border: OutlineInputBorder()),
                items: [
                  for (final item in AiContentTemplate.values)
                    DropdownMenuItem(value: item, child: Text(item.label)),
                ],
                onChanged: _running || _previewBusy ? null : (value) {
                  if (value != null) setState(() => _template = value);
                },
              ),
              if (_template.isPlanningDraft) ...[
                const SizedBox(height: 8),
                const Text('只生成可核对的文字草稿，不会直接创建待办、提醒或日历事件。'),
              ],
              if (_template == AiContentTemplate.translate) ...[
                const SizedBox(height: 10),
                TextField(
                  controller: _targetLanguage,
                  maxLength: 40,
                  decoration: const InputDecoration(
                    labelText: '目标语言',
                    border: OutlineInputBorder(),
                  ),
                ),
              ],
              const SizedBox(height: 10),
              if (widget.resumeFromRun != null) ...[
                ExpansionTile(
                  key: const Key('ai-resume-previous-output'),
                  title: const Text('上次处理的输入与部分结果仍保留'),
                  subtitle: const Text('本次会新建运行；必须再次预览并确认外发'),
                  children: [
                    Padding(
                      padding: const EdgeInsets.all(12),
                      child: SelectableText(widget.resumeFromRun!.output.isEmpty
                          ? '上次没有已持久化的输出' : widget.resumeFromRun!.output),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
              ],
              _rangeEditor(context),
              const SizedBox(height: 10),
              if (_error != null)
                Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: Text(_error!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
                ),
              FilledButton.icon(
                key: const Key('ai-trace-preview'),
                onPressed: _running || _savingArtifact || _previewBusy ? null : _previewAndRun,
                icon: const Icon(Icons.visibility_outlined),
                label: const Text('预览外发范围'),
              ),
              const SizedBox(height: 10),
              _resultCard(context),
            ],
          ],
        )),
      ),
    );
  }
}

class AiTraceSnapshotPage extends StatefulWidget {
  const AiTraceSnapshotPage({
    super.key,
    required this.runId,
    required this.contentClient,
    this.runStore,
    this.checkpointStore,
    this.resumeController,
  });

  final String runId;
  final ContentClient contentClient;
  final AiTraceRunStore? runStore;
  final OperationCheckpointStore? checkpointStore;
  /// Optional injected controller for widget tests; no implicit send.
  final AiChatController? resumeController;

  @override
  State<AiTraceSnapshotPage> createState() => _AiTraceSnapshotPageState();
}

class _AiTraceSnapshotPageState extends State<AiTraceSnapshotPage> {
  late final AiTraceRunStore _store;
  late final OperationCheckpointStore _checkpoints;
  AiTraceRun? _run;
  String? _error;
  String? _currentBodyHash;
  bool _sourceMissing = false;
  bool _sourceVerificationUnavailable = false;
  bool _loading = true;
  bool _savingArtifact = false;
  bool _resumeBusy = false;

  @override
  void initState() {
    super.initState();
    _store = widget.runStore ?? PreferencesAiTraceRunStore();
    _checkpoints = widget.checkpointStore ?? OperationCheckpointStore();
    unawaited(_load());
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
      _run = null;
      _currentBodyHash = null;
      _sourceMissing = false;
      _sourceVerificationUnavailable = false;
    });
    try {
      final run = await _store.read(widget.runId);
      if (run == null) {
        if (mounted) setState(() => _error = '找不到这次 AI 处理的本地追溯记录。');
        return;
      }
      String? hash;
      var missing = false;
      var unknown = false;
      try {
        final current = await widget.contentClient.get(run.sourceItemId);
        hash = current.fields['bodyHash'] as String?;
        unknown = hash == null || hash.isEmpty;
      } on PlatformException catch (error) {
        if (error.code == 'ITEM_NOT_FOUND' || error.code == 'ITEM_DELETED') {
          missing = true;
        } else {
          unknown = true;
        }
      } catch (_) {
        unknown = true;
      }
      if (!mounted) return;
      setState(() {
        _run = run;
        _currentBodyHash = hash;
        _sourceMissing = missing;
        _sourceVerificationUnavailable = unknown;
      });
    } catch (_) {
      if (mounted) setState(() => _error = '无法读取追溯记录或当前来源。');
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  /// Refetch B05 on every user click. Network resend remains behind the
  /// existing B07 outbound preview and explicit confirmation.
  Future<void> _manualResume() async {
    final shown = _run;
    if (shown == null || _resumeBusy || _savingArtifact ||
        !(shown.status == AiTraceRunStatus.prepared ||
          shown.status == AiTraceRunStatus.interrupted ||
          shown.status == AiTraceRunStatus.failed)) return;
    setState(() { _resumeBusy = true; _error = null; });
    try {
      final run = await _store.read(widget.runId);
      if (run == null || !(run.status == AiTraceRunStatus.prepared ||
          run.status == AiTraceRunStatus.interrupted ||
          run.status == AiTraceRunStatus.failed)) {
        if (mounted) setState(() => _error = '处理状态已经变化，请先刷新记录。');
        return;
      }
      await _checkpoints.save(OperationCheckpoint.fromAiRun(run));
      final current = await widget.contentClient.get(run.sourceItemId);
      final inputState = AiResumePolicy.inspect(run, current);
      if (!mounted) return;
      if (inputState == AiResumeInputState.unavailable) {
        setState(() => _error = '无法复核原文，请从内容库重新选择来源。');
        return;
      }
      await Navigator.of(context).push<void>(MaterialPageRoute(
        builder: (_) => AiContentProcessPage(
          source: current,
          contentClient: widget.contentClient,
          controller: widget.resumeController,
          credentialStore: widget.resumeController == null
              ? SecureAiCredentialAdapter() : null,
          runStore: CheckpointingAiTraceRunStore(
            delegate: _store, checkpoints: _checkpoints,
          ),
          resumeFromRun: inputState == AiResumeInputState.ready ? run : null,
        ),
      ));
      if (mounted) await _load();
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error =
          '无法重新读取原文（' + error.code + '），不会重新发送。');
    } catch (_) {
      if (mounted) setState(() => _error =
          '无法保存检查点或复核原文；没有重发任何请求。');
    } finally {
      if (mounted) setState(() => _resumeBusy = false);
    }
  }

  Future<void> _saveFromTrace() async {
    final run = _run;
    if (run == null || run.artifactItemId != null ||
        run.output.trim().isEmpty || _savingArtifact) return;
    if (!await _reviewPlanningDraft(context, run) || !mounted) return;
    setState(() { _savingArtifact = true; _error = null; });
    try {
      final saved = await AiTraceArtifactWriter(
        contentClient: widget.contentClient, runStore: _store,
      ).save(run);
      if (mounted) setState(() => _run = saved);
    } on ContentWriteUncertain {
      AiTraceRun? pending;
      try { pending = await _store.read(run.runId); } catch (_) {}
      if (mounted) setState(() {
        _run = pending ?? run;
        _error = '另存回执尚未确认。再次点击将先查询原幂等回执。';
      });
    } on PlatformException catch (error) {
      AiTraceRun? pending;
      try { pending = await _store.read(run.runId); } catch (_) {}
      if (mounted) setState(() {
        _run = pending ?? run;
        _error = '另存失败（${error.code}）。原幂等键已保留。';
      });
    } catch (_) {
      AiTraceRun? pending;
      try { pending = await _store.read(run.runId); } catch (_) {}
      if (mounted) setState(() {
        _run = pending ?? run;
        _error = '本地记录或产物另存失败。若已有幂等键，再试会先查询原回执。';
      });
    } finally {
      if (mounted) setState(() => _savingArtifact = false);
    }
  }

  Future<void> _deleteTrace() async {
    final approved = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('删除这次追溯记录？'),
        content: const Text('将删除本地保存的当次输入快照和 run 元数据；已经另存到内容库的 AI 产物不会自动删除。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
              child: const Text('删除追溯记录')),
        ],
      ),
    );
    if (approved != true || !mounted) return;
    try {
      await _store.delete(widget.runId);
      await _checkpoints.delete(OperationCheckpoint.idForAiRun(widget.runId));
      if (mounted) Navigator.pop(context);
    } catch (_) {
      if (mounted) setState(() => _error = '删除本地追溯记录失败。');
    }
  }

  @override
  Widget build(BuildContext context) {
    final run = _run;
    return Scaffold(
      appBar: AppBar(
        title: const Text('当次输入引用'),
        actions: [
          IconButton(
            tooltip: '删除本次追溯记录',
            onPressed: run == null && _error == null ? null : _deleteTrace,
            icon: const Icon(Icons.delete_outline),
          ),
        ],
      ),
      body: _loading && run == null
          ? const Center(child: CircularProgressIndicator())
          : run == null
              ? Center(child: Column(mainAxisSize: MainAxisSize.min, children: [
                  Text(_error ?? '追溯记录不可用'),
                  TextButton(onPressed: _load, child: const Text('重试')),
                  if (_error != null)
                    TextButton(
                      onPressed: _deleteTrace,
                      child: const Text('删除无法读取的本地快照'),
                    ),
                ]))
              : SafeArea(child: ListView(
                  padding: const EdgeInsets.all(18),
                  children: [
                    Text(run.sourceTitle, style: Theme.of(context).textTheme.headlineSmall),
                    const SizedBox(height: 8),
                    Text('Run ID：${run.runId}'),
                    Text('模板：${run.templateId} · ${run.templateVersion}'),
                    Text('模型：${run.model}'),
                    Text('目标服务：${run.providerOrigin}'),
                    Text('发送时间：${run.createdAt.toLocal()}'),
                    Text('输入范围：${run.rangeStart}–${run.rangeEnd}'),
                    const SizedBox(height: 10),
                    if (_sourceMissing)
                      const _TraceNotice(
                        icon: Icons.delete_outline,
                        text: '来源当前已删除或不可读取。下面仅显示当次实际发送的本地快照；'
                            '本切片尚未接到 B05 的彻底删除联动，需由统一删除策略继续收口。',
                      )
                    else if (_sourceVerificationUnavailable)
                      const _TraceNotice(
                        icon: Icons.help_outline,
                        text: '当前无法核对来源正文；不能判断引用是否过期。以下快照只代表当次输入。',
                      )
                    else if (run.isStaleForBodyHash(_currentBodyHash))
                      const _TraceNotice(
                        icon: Icons.warning_amber_rounded,
                        text: '原文正文 hash 已变化：该产物需要复核。收藏、标签或已读变化本身不会触发此提示。',
                      )
                    else
                      const _TraceNotice(
                        icon: Icons.verified_outlined,
                        text: '当前正文 hash 与当次输入一致。这里只说明引用仍可对照，不代表模型结论已经外部核实。',
                      ),
                    const Divider(height: 28),
                    Text('当次输入快照（原文）', style: Theme.of(context).textTheme.titleMedium),
                    const SizedBox(height: 8),
                    SelectableText(run.snapshotText),
                    const Divider(height: 28),
                    Text('模型产物', style: Theme.of(context).textTheme.titleMedium),
                    const SizedBox(height: 6),
                    Text('状态：${run.status.name}${run.artifactIncomplete ? ' · 已另存为不完整产物' : ''}'),
                    if (AiContentTemplate.values
                        .where((item) => item.id == run.templateId)
                        .firstOrNull?.isPlanningDraft ?? false)
                      const Text('此结果仅为 AI 生成草稿；没有创建待办、提醒、闹钟或日历事件。'),
                    const SizedBox(height: 8),
                    SelectableText(run.output.isEmpty ? '没有保存到可展示的模型文本。' : run.output),
                    if ((run.status == AiTraceRunStatus.prepared ||
                         run.status == AiTraceRunStatus.interrupted ||
                         run.status == AiTraceRunStatus.failed) &&
                        !_sourceMissing) ...[
                      const SizedBox(height: 12),
                      FilledButton.tonalIcon(
                        key: const Key('ai-resume-manual'),
                        onPressed: _resumeBusy || _sourceVerificationUnavailable
                            ? null : _manualResume,
                        icon: const Icon(Icons.restart_alt),
                        label: Text(_resumeBusy ? '正在复核原文' :
                            run.isStaleForBodyHash(_currentBodyHash)
                                ? '原文已变化 · 重新选择处理范围'
                                : '继续处理 · 重新确认外发'),
                      ),
                      const Text('历史输入与部分产物不会被覆盖；继续会生成独立的新运行。'),
                    ],
                    if (run.artifactItemId == null && run.output.trim().isNotEmpty) ...[
                      const SizedBox(height: 12),
                      if (run.status != AiTraceRunStatus.complete)
                        const Text('此结果未完整生成；另存后会保留“不完整”标记。'),
                      const SizedBox(height: 8),
                      FilledButton.tonalIcon(
                        key: const Key('ai-trace-restore-artifact'),
                        onPressed: _savingArtifact ? null : _saveFromTrace,
                        icon: const Icon(Icons.save_alt),
                        label: Text(_savingArtifact ? '正在核对或另存' :
                            run.artifactWriteKey == null ? '另存此结果到内容库' :
                            '核对原回执并恢复另存'),
                      ),
                    ],
                    if (run.artifactItemId != null) ...[
                      const SizedBox(height: 12),
                      Text('内容库产物 ID：${run.artifactItemId}'),
                    ],
                    if (_error != null) ...[
                      const SizedBox(height: 10),
                      Text(_error!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
                    ],
                  ],
                )),
    );
  }
}

/// On-demand source-scoped history. No cross-library startup enumeration.
class AiTraceHistoryPage extends StatefulWidget {
  const AiTraceHistoryPage({
    super.key,
    required this.sourceItemId,
    required this.contentClient,
    this.runStore,
  });

  final String sourceItemId;
  final ContentClient contentClient;
  final AiTraceRunStore? runStore;

  @override
  State<AiTraceHistoryPage> createState() => _AiTraceHistoryPageState();
}

class _AiTraceHistoryPageState extends State<AiTraceHistoryPage> {
  late final AiTraceRunStore _store;
  List<AiTraceRun> _runs = const [];
  bool _loading = true;
  String? _error;

  @override
  void initState() {
    super.initState();
    _store = widget.runStore ?? PreferencesAiTraceRunStore();
    unawaited(_load());
  }

  Future<void> _load() async {
    if (!mounted) return;
    setState(() { _loading = true; _error = null; });
    try {
      final runs = await _store.listForSource(widget.sourceItemId);
      if (!mounted) return;
      setState(() => _runs = runs);
    } catch (_) {
      if (mounted) setState(() => _error = '读取处理记录失败，原有记录未清除。');
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _open(AiTraceRun run) async {
    await Navigator.of(context).push<void>(MaterialPageRoute(
      builder: (_) => AiTraceSnapshotPage(
        runId: run.runId,
        contentClient: widget.contentClient,
        runStore: _store,
      ),
    ));
    if (mounted) await _load();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('本篇 AI 处理记录'),
      actions: [
        IconButton(onPressed: _loading ? null : _load,
          icon: const Icon(Icons.refresh), tooltip: '刷新处理记录'),
      ],
    ),
    body: _loading && _runs.isEmpty
        ? const Center(child: CircularProgressIndicator())
        : _error != null && _runs.isEmpty
            ? Center(child: Column(mainAxisSize: MainAxisSize.min, children: [
                Text(_error!),
                TextButton(onPressed: _load, child: const Text('重试')),
              ]))
            : _runs.isEmpty
                ? const Center(child: Text('本篇尚无 AI 处理记录'))
                : ListView.builder(
                    itemCount: _runs.length,
                    itemBuilder: (context, index) {
                      final run = _runs[index];
                      return ListTile(
                        key: ValueKey('ai-trace-run-${run.runId}'),
                        title: Text('${run.templateId} · ${run.model}'),
                        subtitle: Text('${run.createdAt.toLocal()} · '
                            '${run.status.name}'
                            '${run.artifactItemId == null ? '' : ' · 已另存'}'),
                        trailing: const Icon(Icons.chevron_right),
                        onTap: () => _open(run),
                      );
                    },
                  ),
  );
}

class _TraceNotice extends StatelessWidget {
  const _TraceNotice({required this.icon, required this.text});
  final IconData icon;
  final String text;

  @override
  Widget build(BuildContext context) => Card(
    child: Padding(
      padding: const EdgeInsets.all(12),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Icon(icon),
        const SizedBox(width: 10),
        Expanded(child: Text(text)),
      ]),
    ),
  );
}
