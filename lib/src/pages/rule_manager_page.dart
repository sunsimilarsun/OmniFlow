import 'package:flutter/material.dart';
import '../models/route_rule.dart';
import '../services/route_repository.dart';
import '../widgets/rule_icon.dart';
import 'rule_editor_page.dart';
import 'searchevo_import_page.dart';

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
  @override
  void initState() {
    super.initState();
    _repository = widget.repository ?? RouteRepository();
    _rules = List.of(widget.initialRules);
  }

  Future<void> _persist(List<RouteRule> next) async {
    try {
      await _repository.save(next);
      if (mounted) setState(()=>_rules=next);
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:Text('保存失败：$error')));
    }
  }

  Future<void> _importSearchEvo() async {
    final result=await Navigator.of(context).push<List<RouteRule>>(
      MaterialPageRoute(builder:(_)=>SearchEvoImportPage(existingRules:_rules)));
    if(result!=null&&mounted)setState(()=>_rules=result);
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
        IconButton(
          tooltip: '导入 SearchEvo ZIP',
          icon: const Icon(Icons.file_open_outlined),
          onPressed: _importSearchEvo,
        ),
        IconButton(
          tooltip: '完成',
          icon: const Icon(Icons.done),
          onPressed: () => Navigator.pop(context, _rules),
        ),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: () => _edit(null),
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
                onChanged: (v) => _setEnabled(rule, v),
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
