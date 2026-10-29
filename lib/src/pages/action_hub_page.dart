import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../actions/action_ai_planner.dart';
import '../actions/action_context.dart';
import '../actions/action_core.dart';
import '../actions/action_engine.dart';
import '../core/action_planning_port.dart';
import '../models/route_rule.dart';
import '../services/android_router.dart';

/// Explicit user-triggered action workspace. No background planner or executor.
class ActionHubPage extends StatefulWidget {
  const ActionHubPage({
    super.key, this.initialCommand, this.initialContext,
    this.coordinator, this.planner,
  });
  final String? initialCommand;
  /// In-app context is passed by the explicit source button, never via a
  /// global pending native seed that could belong to another document.
  final ActionContext? initialContext;
  final ActionCoordinator? coordinator;
  final ActionAiPlanner? planner;
  @override State<ActionHubPage> createState() => _ActionHubPageState();
}
class _ActionHubPageState extends State<ActionHubPage> {
  late final ActionCoordinator _hub;
  late final ActionAiPlanner _planner;
  late final bool _ownsHub, _ownsPlanner;
  final _command = TextEditingController();
  final _app = TextEditingController();
  final _source = TextEditingController();
  final _query = TextEditingController();
  final _hour = TextEditingController();
  final _minute = TextEditingController();
  final _title = TextEditingController();
  final _date = TextEditingController();
  final _duration = TextEditingController();
  final _location = TextEditingController();
  final _calendarTarget = TextEditingController();
  final _body = TextEditingController();
  ActionDraft? _draft;
  ActionContext? _context;
  List<ContextActionSuggestion> _contextSuggestions = [];
  List<AndroidAppInfo> _apps = [];
  List<AndroidAppInfo> _calendarApps = [];
  List<RouteRule> _rules = [];
  String? _viewError;
  bool _aiRunning = false;
  int _requestGeneration = 0;

  @override void initState() {
    super.initState();
    _ownsHub = widget.coordinator == null;
    _ownsPlanner = widget.planner == null;
    _hub = widget.coordinator ?? ActionCoordinator();
    _planner = widget.planner ?? ActionAiPlanner();
    _hub.addListener(_update);
    _command.text = widget.initialCommand ?? '';
    if (widget.initialContext != null) {
      _context = widget.initialContext;
      _contextSuggestions = const DeterministicContextActions()
          .suggestions(_context!, clock: _hub.clock);
      final meeting = _contextSuggestions
          .where((item) => item.id == 'calendar' && item.draft != null)
          .firstOrNull;
      if (meeting != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) _applyDraft(meeting.draft!, autoPrepare: false);
        });
      }
    }
    unawaited(_hub.load());
    unawaited(_loadChoices());
    if (widget.initialContext == null && widget.initialCommand == null) {
      unawaited(_takeNativeSeed());
    }
  }
  void _update() { if (mounted) setState(() {}); }
  Future<void> _takeNativeSeed() async {
    const channel = MethodChannel('dev.omniflow/actions.v1');
    try {
      final raw = await channel.invokeMethod<Object?>('takeContext');
      if (!mounted) return;
      if (raw != null) {
        final context = ActionContext.fromNative(raw);
        final suggestions = const DeterministicContextActions()
            .suggestions(context, clock: _hub.clock);
        setState(() {
          _context = context;
          _contextSuggestions = suggestions;
          if (_command.text.isEmpty) _command.text = context.primaryText;
        });
        final meeting = suggestions
            .where((item) => item.id == 'calendar' && item.draft != null)
            .firstOrNull;
        if (meeting != null) {
          _applyDraft(meeting.draft!, autoPrepare: false);
        }
        return;
      }
    } on FormatException {
      if (mounted) {
        setState(() => _viewError =
            '系统提供的选区上下文格式无效；没有读取剪贴板或其他屏幕内容');
      }
      return;
    } catch (_) {
      // Older Android host may not expose context; fall through to command seed.
    }
    try {
      final text = await channel.invokeMethod<String>('takeCommand');
      if (mounted && text != null && text.isNotEmpty && _command.text.isEmpty) {
        setState(() => _command.text = text);
      }
    } catch (_) { /* Older Android host has no seed channel. */ }
  }

  Future<void> _loadChoices() async {
    try {
      final apps = await _hub.listApps();
      final rules = await _hub.listRules();
      final calendarApps = await _hub.listTargets(ActionIds.calendar);
      if (mounted) {
        setState(() {
          _apps = apps;
          _rules = rules;
          _calendarApps = calendarApps;
        });
      }
    } catch (_) {
      if (mounted) {
        setState(() =>
          _viewError = '无法读取应用、来源或动作能力；确定性动作暂不可执行');
      }
    }
  }

  @override void dispose() {
    ++_requestGeneration;
    _planner.cancel();
    if (_ownsHub) _hub.dispose();
    else _hub.removeListener(_update);
    if (!_ownsPlanner) { /* Caller owns its planner; cancellation already requested. */ }
    _command.dispose(); _app.dispose(); _source.dispose(); _query.dispose();
    _hour.dispose(); _minute.dispose(); _title.dispose(); _date.dispose();
    _duration.dispose(); _location.dispose(); _calendarTarget.dispose();
    _body.dispose();
    super.dispose();
  }

  void _applyDraft(ActionDraft draft, {bool autoPrepare = true}) {
    _hub.invalidatePlan();
    setState(() {
      _draft = draft;
      final v = draft.arguments;
      _app.text = (v['appName'] ?? '').toString();
      _source.text = (v['sourceName'] ?? '').toString();
      _query.text = (v['query'] ?? '').toString();
      _hour.text = (v['hour'] ?? '').toString();
      _minute.text = (v['minute'] ?? '').toString();
      _title.text = (v['title'] ?? '').toString();
      _date.text = (v['date'] ?? '').toString();
      _duration.text = (v['durationMinutes'] ?? 60).toString();
      _location.text = (v['location'] ?? '').toString();
      _calendarTarget.text = (v['targetPackage'] ?? '').toString();
      _body.text = (v['text'] ?? '').toString();
      _viewError = null;
    });
    final needsTarget = draft.actionId == ActionIds.calendar &&
        _calendarTarget.text.trim().isEmpty;
    if (autoPrepare && !needsTarget) unawaited(_prepare());
  }
  void _parse() {
    if (_hub.busy || _aiRunning) return;
    try {
      _applyDraft(_hub.parser.parse(_command.text, clock: _hub.clock));
    } on ActionInputException catch (error) {
      setState(() { _viewError = error.message; _draft = null; });
      _hub.invalidatePlan();
    }
  }

  void _changed() {
    // Editing a structured parameter invalidates the displayed approval.
    _hub.invalidatePlan();
    if (mounted) setState(() {});
  }

  void _commandChanged(String _) {
    // The command is the source of a local or AI draft. Never allow a model
    // response for the old input to overwrite newly typed instructions.
    ++_requestGeneration;
    if (_aiRunning) _planner.cancel();
    _hub.invalidatePlan();
    setState(() {
      _aiRunning = false;
      _draft = null;
      _viewError = null;
    });
  }
  int? _number(TextEditingController controller) =>
      int.tryParse(controller.text.trim());
  ActionDraft _editedDraft() {
    final id = _draft!.actionId;
    switch (id) {
      case ActionIds.openApp:
        return ActionDraft(id, {'appName': _app.text.trim()});
      case ActionIds.search:
        return ActionDraft(id, {'sourceName': _source.text.trim(),
          'query': _query.text.trim()});
      case ActionIds.alarm:
        return ActionDraft(id, {'hour': _number(_hour), 'minute': _number(_minute)});
      case ActionIds.calendar:
        return ActionDraft(id, {
          'title': _title.text.trim(), 'date': _date.text.trim(),
          'hour': _number(_hour), 'minute': _number(_minute),
          'durationMinutes': _number(_duration),
          'targetPackage': _calendarTarget.text.trim(),
          if (_location.text.trim().isNotEmpty)
            'location': _location.text.trim(),
        });
      case ActionIds.copy:
      case ActionIds.save:
        return ActionDraft(id, {'text': _body.text});
      default:
        throw const ActionInputException('动作不在白名单中');
    }
  }
  Future<void> _prepare() async {
    if (_draft == null || _hub.busy || _aiRunning) return;
    await _hub.propose(_editedDraft());
  }
  Future<void> _confirm() async {
    final plan = _hub.plan;
    if (plan == null || !_hub.ready || _hub.busy) return;
    final approval = ActionApproval.forPlan(plan);
    final yes = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('确认执行单个动作'),
        content: SingleChildScrollView(child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(plan.preview),
            const SizedBox(height: 12),
            Text('计划：${plan.planId} · 版本 ${plan.revision}',
                style: Theme.of(context).textTheme.bodySmall),
            const SizedBox(height: 8),
            const Text('执行后不提供通用撤销。打开闹钟／日历只是交接，不代表保存成功。'),
          ],
        )),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false),
              child: const Text('返回修改')),
          FilledButton(onPressed: () => Navigator.pop(context, true),
              child: const Text('确认并执行')),
        ],
      ),
    );
    if (yes == true && mounted) await _hub.executeApproved(approval);
  }
  Future<void> _generateWithAi() async {
    final instruction = _command.text.trim();
    if (instruction.isEmpty || _hub.busy || _aiRunning) return;
    final generation = ++_requestGeneration;
    bool current() => mounted && generation == _requestGeneration &&
        _command.text.trim() == instruction;
    // Mark busy before reading model settings: concurrent taps must not open
    // multiple consent dialogs or launch duplicate provider requests.
    setState(() { _aiRunning = true; _viewError = null; });
    try {
      final service = await _planner.serviceDescription();
      if (!current()) return;
    final consent = await showDialog<bool>(context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('向 AI 服务提交本次指令？'),
        content: SingleChildScrollView(child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min, children: [
            Text('服务：$service'),
            const SizedBox(height: 12),
            const Text('仅发送以下由你明确提交的内容及设备当前时间；不发送聊天历史、其他网页、RSS、日历或内容库正文。'),
            const SizedBox(height: 12),
            SelectableText(instruction),
          ],
        )),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true),
              child: const Text('允许解析')),
        ],
      ),
    );
      if (consent != true || !current()) return;
      _hub.invalidatePlan();
      final draft = await _planner.generate(instruction, userConfirmed: true);
      if (!current()) return;
      setState(() => _aiRunning = false);
      _applyDraft(draft);
    } on ActionInputException catch (error) {
      if (current()) setState(() => _viewError = error.message);
    } on ActionPlanningUnavailable catch (error) {
      if (current()) setState(() => _viewError = error.toString());
    } catch (_) {
      if (current()) {
        setState(() => _viewError =
            '模型生成失败、已停止或协议不兼容；没有执行任何动作');
      }
    } finally {
      if (current()) setState(() => _aiRunning = false);
    }
  }

  Widget _field(String title, TextEditingController controller, {
    String? hint, TextInputType? keyboard,
  }) => Padding(
    padding: const EdgeInsets.only(bottom: 10),
    child: TextField(
      controller: controller, onChanged: (_) => _changed(),
      keyboardType: keyboard, decoration: InputDecoration(
        labelText: title, hintText: hint, border: const OutlineInputBorder(),
      ),
    ),
  );
  Widget _dropdown(String title, TextEditingController controller,
      List<DropdownMenuItem<String>> items) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: DropdownButtonFormField<String>(
        isExpanded: true,
        value: items.where((item) => item.value == controller.text)
            .isNotEmpty ? controller.text : null,
        hint: Text(title), items: items,
        onChanged: (value) { if (value == null) return;
          controller.text = value; _changed();
        },
      ),
    );
  }
  Widget _parameters() {
    final draft = _draft;
    if (draft == null) return const SizedBox.shrink();
    final id = draft.actionId;
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      Text('动作参数（修改后需重新生成预览）',
          style: Theme.of(context).textTheme.titleMedium),
      const SizedBox(height: 8),
      if (id == ActionIds.openApp) ...[
        _dropdown('选择实际安装的应用', _app,
          _apps.map((item) => DropdownMenuItem(
            value: item.packageName, child: Text(
              item.label + ' · ' + item.packageName,
              overflow: TextOverflow.ellipsis))).toList()),
        _field('应用名称或包名', _app),
      ],
      if (id == ActionIds.search) ...[
        _dropdown('选择已启用的搜索来源', _source, _rules.where(
          (r) => r.enabled && r.actionType == RouteActionType.url).map(
          (r) => DropdownMenuItem(value: r.id, child: Text(r.name))).toList()),
        _field('搜索来源名称 / 规则 ID', _source),
        _field('关键词', _query),
      ],
      if (id == ActionIds.calendar) ...[
        _dropdown(
          '选择实际日历应用',
          _calendarTarget,
          _calendarApps.map((item) => DropdownMenuItem(
            value: item.packageName,
            child: Text(
              item.label + ' · ' + item.packageName,
              overflow: TextOverflow.ellipsis,
            ),
          )).toList(),
        ),
        if (_calendarApps.isEmpty)
          const Padding(
            padding: EdgeInsets.only(bottom: 10),
            child: Text('未发现可处理日历草稿的目标应用；当前动作不可执行。'),
          ),
        _field('日程标题', _title),
        _field('日期 YYYY-MM-DD（设备当地日期）', _date),
        _field('地点（可选）', _location),
      ],
      if (id == ActionIds.alarm || id == ActionIds.calendar) ...[
        Row(children: [
          Expanded(child: _field('24 小时制：时', _hour,
              keyboard: TextInputType.number)),
          const SizedBox(width: 12),
          Expanded(child: _field('分', _minute,
              keyboard: TextInputType.number)),
        ]),
      ],
      if (id == ActionIds.calendar)
        _field('时长（分钟，默认 60）', _duration,
            keyboard: TextInputType.number),
      if (id == ActionIds.alarm)
        const Text('仅将时分交给闹钟应用；不支持指定日期、重复规则，也不跳过目标应用界面。'),
      if (id == ActionIds.copy || id == ActionIds.save)
        TextField(
          controller: _body, minLines: 3, maxLines: 8,
          onChanged: (_) => _changed(),
          decoration: const InputDecoration(
            labelText: '明确选定的文字或链接（不读取剪贴板）',
            border: OutlineInputBorder(),
          ),
        ),
      const SizedBox(height: 12),
      OutlinedButton.icon(
        key: const Key('action-preview'),
        onPressed: _hub.busy || _aiRunning ? null : _prepare,
        icon: const Icon(Icons.preview_outlined), label: const Text('验证并生成预览'),
      ),
    ]);
  }

  Widget _contextPanel() {
    final context = _context;
    if (context == null) return const SizedBox.shrink();
    final preview = context.primaryText;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              context.sourceScope == 'content_library'
                  ? '已保存内容快捷动作'
                  : '当前选区快捷动作',
              style: Theme.of(this.context).textTheme.titleMedium,
            ),
            const SizedBox(height: 4),
            Text(
              context.readOnly
                  ? '只读选区 · 仅使用本次明确选中的内容'
                  : '可编辑选区 · OmniFlow 本轮不会自动回写原应用',
            ),
            if (context.sourceScope != null)
              Text('来源范围：${context.sourceScope}',
                  style: Theme.of(this.context).textTheme.bodySmall),
            if (context.contentRef != null)
              Text(
                '内容 ID：${context.contentRef} · 版本 ${context.sourceRevision ?? '未知'}',
                style: Theme.of(this.context).textTheme.bodySmall,
              ),
            if (context.navigationGeneration != null)
              Text(
                '来源代际：${context.navigationGeneration}（静态快照，返回来源后需重新选择）',
                style: Theme.of(this.context).textTheme.bodySmall,
              ),
            const SizedBox(height: 8),
            Text(
              preview.length <= 240 ? preview : '${preview.substring(0, 240)}…',
              maxLines: 5,
              overflow: TextOverflow.ellipsis,
            ),
            const Divider(),
            for (final suggestion in _contextSuggestions)
              ListTile(
                contentPadding: EdgeInsets.zero,
                dense: true,
                title: Text(suggestion.label),
                subtitle: Text(suggestion.detail),
                trailing: suggestion.enabled
                    ? TextButton(
                        onPressed: _hub.busy || _aiRunning
                            ? null
                            : () {
                                if (suggestion.ai) {
                                  unawaited(_generateWithAi());
                                } else if (suggestion.draft != null) {
                                  _applyDraft(
                                    suggestion.draft!,
                                    autoPrepare:
                                        suggestion.draft!.actionId != ActionIds.calendar,
                                  );
                                }
                              },
                        child: const Text('使用'),
                      )
                    : const Text('不可用'),
              ),
          ],
        ),
      ),
    );
  }

  String _statusText(ActionStatus status) => switch (status) {
    ActionStatus.pendingConfirmation => '等待确认',
    ActionStatus.executing => '正在交接',
    ActionStatus.launchedExternal => '已打开，等待你在目标应用继续',
    ActionStatus.confirmed => '已由程序确认完成',
    ActionStatus.userMarkedCompleted => '已由用户标记完成',
    ActionStatus.cancelled => '已取消',
    ActionStatus.failed => '失败',
    ActionStatus.unknown => '结果未知',
  };

  Widget _history() => ExpansionTile(
    title: Text('执行记录（${_hub.history.length}/50）'),
    children: [
      for (final record in _hub.history.take(20))
        ListTile(
          dense: true,
          title: Text(record.actionId + ' · ' + _statusText(record.status)),
          subtitle: Text(record.timestamp.toLocal().toString().substring(0, 16)),
          trailing: record.status == ActionStatus.unknown &&
              record.receiptKey != null
              ? TextButton(onPressed: _hub.busy ? null :
                () => _hub.recoverReceipt(record),
                child: const Text('查询原回执'))
              : null,
        ),
      TextButton.icon(
        onPressed: _hub.busy || !_hub.ready ? null :
            () async { try { await _hub.clearHistory(); }
              catch (_) { if (mounted) setState(() =>
                _viewError = '无法清理记录，旧数据保持不变'); } },
        icon: const Icon(Icons.delete_outline), label: const Text('清理执行记录'),
      ),
    ],
  );

  @override Widget build(BuildContext context) {
    final plan = _hub.plan, outcome = _hub.outcome;
    return Scaffold(
      appBar: AppBar(title: const Text('Action Hub · 系统指令')),
      body: ListView(padding: const EdgeInsets.all(16), children: [
        const Text('单动作 · 本地验证 · 明确确认后才执行。普通 AI 聊天不会触发设备动作。'),
        const SizedBox(height: 12),
        _contextPanel(),
        if (_context != null) const SizedBox(height: 12),
        TextField(
          key: const Key('action-command'), controller: _command,
          onChanged: _commandChanged,
          maxLines: 3, minLines: 2,
          decoration: const InputDecoration(
            labelText: '中文指令',
            hintText: '例如：设置下午五点的闹钟',
            border: OutlineInputBorder(),
          ),
        ),
        const SizedBox(height: 10),
        Row(children: [
          Expanded(child: FilledButton(
            key: const Key('action-parse'),
            onPressed: _hub.busy || _aiRunning ? null : _parse,
            child: const Text('本地解析'),
          )),
          const SizedBox(width: 8),
          Expanded(child: OutlinedButton(
            key: const Key('action-ai'),
            onPressed: _hub.busy || _aiRunning ? null : _generateWithAi,
            child: const Text('AI 生成草稿'),
          )),
          if (_aiRunning)
            IconButton(tooltip: '停止模型生成', onPressed: () {
              ++_requestGeneration;
              _planner.cancel();
              setState(() { _aiRunning = false; _viewError = '模型请求已取消'; });
            }, icon: const Icon(Icons.stop_circle_outlined)),
        ]),
        const SizedBox(height: 14),
        _parameters(),
        if (_viewError != null || _hub.error != null)
          Text(_viewError ?? _hub.error!,
              style: TextStyle(color: Theme.of(context).colorScheme.error)),
        if (!_hub.ready)
          const Text('正在加载审计历史；加载失败时将禁止执行。'),
        if (plan != null) ...[
          const Divider(),
          Text('待确认计划', style: Theme.of(context).textTheme.titleMedium),
          SelectableText(plan.preview),
          const SizedBox(height: 12),
          FilledButton.icon(
            key: const Key('action-confirm'),
            onPressed: !_hub.ready || _hub.busy ? null : _confirm,
            icon: const Icon(Icons.check_circle_outline),
            label: const Text('查看并确认执行'),
          ),
          TextButton(onPressed: _hub.busy ? null : _hub.cancelPlan,
              child: const Text('取消本次计划')),
        ],
        if (_hub.busy) const LinearProgressIndicator(),
        if (outcome != null) ...[
          const Divider(),
          Text('结果：${_statusText(outcome.status)}',
              style: Theme.of(context).textTheme.titleMedium),
          Text(outcome.message),
          if (outcome.status == ActionStatus.launchedExternal)
            TextButton.icon(
              onPressed: _hub.busy ? null : _hub.markLatestExternalCompleted,
              icon: const Icon(Icons.task_alt),
              label: const Text('我已在目标应用完成'),
            ),
        ],
        const Divider(),
        _history(),
      ]),
    );
  }
}
