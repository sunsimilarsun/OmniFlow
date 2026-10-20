import 'package:flutter/material.dart';
import '../models/route_rule.dart';
import '../services/route_repository.dart';
import '../widgets/rule_icon.dart';
import 'rule_editor_page.dart';
import 'searchevo_import_page.dart';

class RuleManagerPage extends StatefulWidget {
  const RuleManagerPage({super.key,required this.initialRules});
  final List<RouteRule> initialRules;
  @override
  State<RuleManagerPage> createState() => _RuleManagerPageState();
}

class _RuleManagerPageState extends State<RuleManagerPage> {
  late List<RouteRule> _rules;
  final _repository = RouteRepository();
  @override
  void initState() { super.initState(); _rules = List.of(widget.initialRules); }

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

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar:AppBar(title:const Text('管理搜索快捷方式'),actions:[IconButton(tooltip:'导入 SearchEvo ZIP',icon:const Icon(Icons.file_open),onPressed:_importSearchEvo),IconButton(tooltip:'完成',icon:const Icon(Icons.done),onPressed:()=>Navigator.pop(context,_rules))]),
    floatingActionButton:FloatingActionButton.extended(onPressed:()=>_edit(null),icon:const Icon(Icons.add),label:const Text('添加')),
    body:ReorderableListView.builder(
      padding:const EdgeInsets.only(bottom:90),
      itemCount:_rules.length,
      onReorder:(oldIndex,newIndex) {
        final items=List<RouteRule>.of(_rules);
        if(newIndex>oldIndex) newIndex--;
        final item=items.removeAt(oldIndex);
        items.insert(newIndex,item);
        _persist(items);
      },
      itemBuilder:(context,index) {
        final rule=_rules[index];
        return ListTile(
          key:ValueKey(rule.id),
          leading:Icon(iconForKey(rule.iconKey)),
          title:Text(rule.alias.isEmpty ? rule.name : '${rule.name}   ·   ${rule.alias}'),
          subtitle:Text('${rule.mode.name} · ${rule.packageName??'未指定包名'}',maxLines:1,overflow:TextOverflow.ellipsis),
          trailing:Row(mainAxisSize:MainAxisSize.min,children:[
            IconButton(icon:const Icon(Icons.edit_outlined),tooltip:'编辑',onPressed:()=>_edit(rule)),
            IconButton(icon:const Icon(Icons.delete_outline),tooltip:'删除',onPressed:()=>_delete(rule)),
            const Icon(Icons.drag_handle),
          ]),
          onTap:()=>_edit(rule),
        );
      },
    ),
  );
}
