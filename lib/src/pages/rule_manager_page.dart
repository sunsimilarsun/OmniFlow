import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/route_rule.dart';
import '../services/route_repository.dart';
import '../widgets/rule_icon.dart';
import 'rule_editor_page.dart';

class RuleManagerPage extends StatefulWidget {
  const RuleManagerPage({
    super.key,
    required this.initialRules,
    this.repository,
  });
  final List<RouteRule> initialRules;
  final RuleStore? repository;
  @override
  State<RuleManagerPage> createState() => _RuleManagerPageState();
}

class _RuleManagerPageState extends State<RuleManagerPage> {
  late List<RouteRule> _rules;
  late final RuleStore _repository;
  bool _busy = false;
  @override
  void initState() {
    super.initState();
    _repository = widget.repository ?? RouteRepository();
    _rules = List.of(widget.initialRules);
  }

  Future<bool> _persist(List<RouteRule> next) async {
    try {
      await _repository.save(next);
      if (mounted) setState(() => _rules = next);
      return true;
    } catch (error) {
      _message('保存失败：$error');
      return false;
    }
  }

  void _message(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(message)),
    );
  }

  Future<void> _exportRules() async {
    if (_busy) return;
    try {
      final rules = await _repository.load();
      await Clipboard.setData(
        ClipboardData(text: RouteRepository.encode(rules)),
      );
      _message('已复制规则 JSON，请妥善保存');
    } catch (error) {
      _message('导出失败：$error');
    }
  }

  Future<void> _importRules() async {
    if (_busy) return;
    final field = TextEditingController();
    try {
      final clipboard = await Clipboard.getData('text/plain');
      final value = clipboard?.text;
      if (value != null && value.trim().startsWith('{')) field.text = value;
    } catch (_) {
      // The user can paste JSON manually.
    }
    if (!mounted) {
      field.dispose();
      return;
    }
    final dialogRoute = DialogRoute<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('导入规则 JSON'),
        content: SizedBox(
          width: 480,
          child: TextField(
            controller: field,
            minLines: 5,
            maxLines: 10,
            decoration: const InputDecoration(
              hintText: '粘贴 OmniFlow 导出的规则 JSON',
              border: OutlineInputBorder(),
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, field.text),
            child: const Text('校验数据'),
          ),
        ],
      ),
    );
    final raw = await Navigator.of(context, rootNavigator: true)
        .push<String>(dialogRoute);
    await dialogRoute.completed;
    field.dispose();
    if (raw == null || !mounted) return;

    List<RouteRule> imported;
    try {
      imported = RouteRepository.decode(raw);
    } catch (error) {
      _message('导入校验失败：$error');
      return;
    }
    final accepted = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('覆盖全部搜索规则？'),
        content: Text(
          '将以 ${imported.length} 条导入规则替换当前配置。'
          '请先通过“复制规则 JSON”备份原配置。此操作不会自动备份。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('确认覆盖'),
          ),
        ],
      ),
    );
    if (accepted != true || !mounted) return;
    setState(() => _busy = true);
    try {
      if (await _persist(imported)) {
        _message('已导入 ${imported.length} 条规则');
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _resetRules() async {
    if (_busy) return;
    final accepted = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('恢复样例规则？'),
        content: const Text(
          '将覆盖全部现有规则。请先使用“复制规则 JSON”备份原配置。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('确认重置'),
          ),
        ],
      ),
    );
    if (accepted != true || !mounted) return;
    setState(() => _busy = true);
    try {
      if (await _persist(List<RouteRule>.of(defaultRules))) {
        _message('已恢复样例规则');
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _edit(RouteRule? existing) async {
    final updated = await Navigator.of(context).push<RouteRule>(MaterialPageRoute(builder:(context)=>RuleEditorPage(original:existing)));
    if (updated==null) return;
    final next = List<RouteRule>.of(_rules);
    if (existing == null) { next.add(updated); }
    else { final idx = next.indexWhere((r)=>r.id==existing.id); if(idx>=0) next[idx]=updated; }
    await _persist(next);
  }

  Future<void> _delete(RouteRule rule) async {
    if (_rules.length<=1) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('至少保留一条规则'))); return;
    }
    final yes=await showDialog<bool>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('删除快捷方式？'),content:Text('删除「${rule.name}」后将无法恢复，除非重新导入配置。'),
      actions:[TextButton(onPressed:()=>Navigator.pop(ctx,false),child:const Text('取消')),
        FilledButton(onPressed:()=>Navigator.pop(ctx,true),child:const Text('删除'))]));
    if(yes==true) await _persist(_rules.where((r)=>r.id!=rule.id).toList());
  }

  Future<void> _setEnabled(RouteRule rule, bool enabled) async {
    final updated = _rules.map((r) =>
      r.id == rule.id ? r.copyWith(enabled: enabled) : r).toList();
    await _persist(updated);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('搜索来源'),
      actions: [
        PopupMenuButton<String>(
          tooltip: '规则导入导出',
          enabled: !_busy,
          onSelected: (action) {
            switch (action) {
              case 'export':
                _exportRules();
                break;
              case 'import':
                _importRules();
                break;
              case 'reset':
                _resetRules();
                break;
            }
          },
          itemBuilder: (_) => const [
            PopupMenuItem(value: 'export', child: Text('复制规则 JSON')),
            PopupMenuItem(value: 'import', child: Text('导入规则 JSON')),
            PopupMenuItem(value: 'reset', child: Text('恢复样例规则')),
          ],
        ),
        IconButton(
          tooltip: '完成',
          icon: const Icon(Icons.done),
          onPressed: () => Navigator.pop(context, _rules),
        ),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _busy ? null : () => _edit(null),
      icon: const Icon(Icons.add),
      label: const Text('添加来源'),
    ),
    body: Column(children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(18, 8, 18, 8),
        child: Align(
          alignment: Alignment.centerLeft,
          child: Text(
            '点击编辑 · 长按拖动排序 · 开关控制首页显示',
            style: Theme.of(context).textTheme.bodySmall,
          ),
        ),
      ),
      Expanded(child: ReorderableListView.builder(
        padding: const EdgeInsets.only(bottom: 92),
        itemCount: _rules.length,
        onReorder: (oldIndex, newIndex) {
          if (_busy) return;
          final items = List<RouteRule>.of(_rules);
          if (newIndex > oldIndex) newIndex--;
          final rule = items.removeAt(oldIndex);
          items.insert(newIndex, rule);
          _persist(items);
        },
        itemBuilder: (context, index) {
          final rule = _rules[index];
          final theme = Theme.of(context);
          final target = rule.mode == OpenMode.specifiedApp
              ? (rule.packageName ?? '指定 App')
              : rule.mode == OpenMode.internalBrowser
                  ? '内置浏览器'
                  : '系统默认';
          return ListTile(
            key: ValueKey(rule.id),
            leading: CircleAvatar(
              radius: 22,
              backgroundColor: theme.colorScheme.surfaceContainerHighest,
              child: Icon(iconForKey(rule.iconKey),
                color: theme.colorScheme.onSurface, size: 23),
            ),
            title: Text(rule.name, maxLines: 1,
              overflow: TextOverflow.ellipsis),
            subtitle: Text(
              rule.alias.isEmpty ? target : '$target · ${rule.alias}',
              maxLines: 1, overflow: TextOverflow.ellipsis,
            ),
            trailing: Row(mainAxisSize: MainAxisSize.min, children: [
              Switch.adaptive(
                value: rule.enabled,
                onChanged: _busy ? null : (v) => _setEnabled(rule, v),
              ),
              PopupMenuButton<String>(
                tooltip: '更多操作',
                icon: const Icon(Icons.more_vert),
                onSelected: (action) {
                  if (action == 'edit') _edit(rule);
                  if (action == 'delete') _delete(rule);
                },
                itemBuilder: (_) => const [
                  PopupMenuItem(value: 'edit', child: Text('编辑规则')),
                  PopupMenuItem(value: 'delete', child: Text('删除规则')),
                ],
              ),
            ]),
            onTap: () => _edit(rule),
          );
        },
      )),
    ]),
  );
}
