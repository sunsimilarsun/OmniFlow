import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/route_rule.dart';
import '../services/android_router.dart';

class RuleEditorPage extends StatefulWidget {
  const RuleEditorPage({super.key, this.original});
  final RouteRule? original;
  @override
  State<RuleEditorPage> createState() => _RuleEditorPageState();
}

class _RuleEditorPageState extends State<RuleEditorPage> {
  late final TextEditingController _name;
  late final TextEditingController _alias;
  late final TextEditingController _template;
  late OpenMode _mode;
  late RouteActionType _actionType;
  late final TextEditingController _targetClass;
  late String _icon;
  String? _packageName;
  String? _appLabel;
  bool _enabled = true;

  @override
  void initState() {
    super.initState();
    final rule = widget.original;
    _name = TextEditingController(text: rule?.name ?? '');
    _alias = TextEditingController(text: rule?.alias ?? '');
    _template = TextEditingController(text: rule?.urlTemplate ?? 'https://www.google.com/search?q={query}');
    _mode = rule?.mode ?? OpenMode.system;
    _actionType=rule?.actionType ?? RouteActionType.url;
    _targetClass=TextEditingController(text:rule?.targetClass ?? '');
    _packageName = rule?.packageName;
    _appLabel = rule?.packageName;
    _icon = rule?.iconKey ?? 'search';
    _enabled = rule?.enabled ?? true;
  }

  @override
  void dispose() {
    _name.dispose(); _alias.dispose(); _template.dispose(); _targetClass.dispose();
    super.dispose();
  }

  Future<void> _chooseApp() async {
    List<AndroidAppInfo> apps;
    try {
      apps = await AndroidRouter().getLaunchableApps();
    } on PlatformException catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('应用列表获取失败：${e.message ?? e.code}')));
      return;
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('应用列表获取失败：$e')));
      return;
    }
    if (!mounted) return;
    final selected = await showDialog<AndroidAppInfo>(context: context,
      builder: (context) => _AppPickerDialog(apps: apps));
    if (selected != null && mounted) {
      setState(() { _packageName = selected.packageName; _appLabel = selected.label; });
    }
  }

  void _save() {
    final rule = RouteRule(
      id: widget.original?.id ?? 'custom_${DateTime.now().microsecondsSinceEpoch}',
      name: _name.text.trim(),
      alias: _alias.text.trim(),
      urlTemplate: _actionType==RouteActionType.activity ? '' : _template.text.trim(),
      mode: _actionType==RouteActionType.activity ? OpenMode.specifiedApp : _mode,
      actionType: _actionType,
      targetClass:(_mode != OpenMode.specifiedApp && _actionType != RouteActionType.activity) || _targetClass.text.trim().isEmpty?null:_targetClass.text.trim(),
      packageName: (_mode == OpenMode.specifiedApp || _actionType == RouteActionType.activity) ? _packageName : null,
      iconKey: _icon,
      enabled: _enabled,
    );
    final error = RouteRule.validationError(rule);
    if (error != null) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(error)));
      return;
    }
    Navigator.of(context).pop(rule);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(widget.original == null ? '添加搜索快捷方式' : '编辑搜索快捷方式')),
      body: ListView(padding: const EdgeInsets.all(20), children: [
        TextField(controller: _name, decoration: const InputDecoration(labelText: '名称', hintText: '例如：B站', border: OutlineInputBorder())),
        const SizedBox(height: 14),
        TextField(controller: _alias, decoration: const InputDecoration(labelText: '命令前缀', hintText: '可留空，例如：b', border: OutlineInputBorder())),
        const SizedBox(height: 14),
        DropdownButtonFormField<RouteActionType>(
          value:_actionType,decoration:const InputDecoration(labelText:'动作类型',border:OutlineInputBorder()),
          items:const [
            DropdownMenuItem(value:RouteActionType.url,child:Text('搜索 URL / 自定义 Scheme')),
            DropdownMenuItem(value:RouteActionType.activity,child:Text('启动指定 Activity（不会传递搜索词）')),
          ],
          onChanged:(value){if(value!=null)setState(() { _actionType=value; if(value==RouteActionType.activity)_mode=OpenMode.specifiedApp; });},
        ),
        const SizedBox(height:14),
        if(_actionType==RouteActionType.url)TextField(controller: _template, maxLines: 2, decoration: const InputDecoration(
          labelText: 'URL / Scheme 模板', helperText: '可用 {query} 标记搜索词，支持 bilibili:// 等 Scheme',
          border: OutlineInputBorder())),
        const SizedBox(height: 14),
        if(_actionType==RouteActionType.url)DropdownButtonFormField<OpenMode>(
          value: _mode,
          decoration: const InputDecoration(labelText: '打开方式', border: OutlineInputBorder()),
          items: const [
            DropdownMenuItem(value: OpenMode.system, child: Text('系统默认应用')),
            DropdownMenuItem(value: OpenMode.specifiedApp, child: Text('指定 Android App')),
            DropdownMenuItem(value: OpenMode.internalBrowser, child: Text('OmniFlow 简易浏览器')),
          ],
          onChanged: (value) { if(value != null) setState(() => _mode = value); },
        ),
        if (_mode == OpenMode.specifiedApp || _actionType==RouteActionType.activity) ...[
          const SizedBox(height: 12),
          ListTile(
            title: Text(_appLabel ?? '尚未选择应用'),
            subtitle: Text(_packageName ?? '从可发现的已安装应用中选择'),
            leading: const Icon(Icons.apps),
            trailing: const Icon(Icons.chevron_right),
            onTap: _chooseApp,
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12), side: BorderSide(color: Theme.of(context).dividerColor)),
          ),
          const SizedBox(height: 6),
          TextField(controller:_targetClass,decoration:const InputDecoration(
            labelText:'Activity 类名（可选，显式启动）',border:OutlineInputBorder())),
          const SizedBox(height: 6),
          const Text('只尝试选中的应用；失败直接报错，不自动切换。'),
        ],
        const SizedBox(height: 14),
        DropdownButtonFormField<String>(
          value: _icon,
          decoration: const InputDecoration(labelText: '快捷键图标', border: OutlineInputBorder()),
          items: const [
            DropdownMenuItem(value:'search',child:Text('搜索')),
            DropdownMenuItem(value:'globe',child:Text('网页')),
            DropdownMenuItem(value:'play',child:Text('视频')),
            DropdownMenuItem(value:'article',child:Text('文章')),
            DropdownMenuItem(value:'shopping',child:Text('购物')),
            DropdownMenuItem(value:'robot',child:Text('AI（预留）')),
          ],
          onChanged:(value) { if(value!=null) setState(() => _icon=value); },
        ),
        SwitchListTile(value:_enabled, title: const Text('启用此快捷方式'), onChanged:(v)=>setState(()=>_enabled=v)),
        const SizedBox(height: 20),
        FilledButton.icon(onPressed:_save, icon:const Icon(Icons.save_outlined),label:const Text('保存规则')),
      ]),
    );
  }
}

class _AppPickerDialog extends StatefulWidget {
  const _AppPickerDialog({required this.apps});
  final List<AndroidAppInfo> apps;
  @override
  State<_AppPickerDialog> createState() => _AppPickerDialogState();
}

class _AppPickerDialogState extends State<_AppPickerDialog> {
  String _filter = '';
  @override
  Widget build(BuildContext context) {
    final visible = widget.apps.where((a) => a.label.toLowerCase().contains(_filter.toLowerCase()) ||
        a.packageName.toLowerCase().contains(_filter.toLowerCase())).toList();
    return AlertDialog(
      title: const Text('选择目标 App'),
      content: SizedBox(width: 460, height: 430, child: Column(children: [
        TextField(autofocus: true, decoration: const InputDecoration(prefixIcon:Icon(Icons.search),hintText:'搜索应用名称或包名'),
          onChanged:(v)=>setState(()=>_filter=v)),
        const SizedBox(height:10),
        Expanded(child: ListView.builder(itemCount:visible.length,itemBuilder:(context,index) {
          final item = visible[index];
          return ListTile(title:Text(item.label),subtitle:Text(item.packageName, maxLines:1,overflow:TextOverflow.ellipsis),
            onTap:()=>Navigator.of(context).pop(item));
        })),
      ])),
      actions:[TextButton(onPressed:()=>Navigator.of(context).pop(),child:const Text('取消'))],
    );
  }
}
