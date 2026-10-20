import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() => runApp(const OmniFlowApp());

class SearchRule {
  const SearchRule({
    required this.id, required this.name, required this.alias,
    required this.urlTemplate, required this.mode,
    this.packageName, this.enabled = true,
  });
  final String id, name, alias, urlTemplate, mode;
  final String? packageName;
  final bool enabled;

  Map<String, dynamic> toJson() => {
    'id': id, 'name': name, 'alias': alias,
    'urlTemplate': urlTemplate, 'mode': mode,
    'packageName': packageName, 'enabled': enabled,
  };
  factory SearchRule.fromJson(Map<String, dynamic> m) => SearchRule(
    id: m['id'] as String, name: m['name'] as String,
    alias: m['alias'] as String, urlTemplate: m['urlTemplate'] as String,
    mode: m['mode'] as String, packageName: m['packageName'] as String?,
    enabled: m['enabled'] as bool? ?? true,
  );
}
const defaultRules = <SearchRule>[
  SearchRule(id:'google',name:'Google',alias:'g',urlTemplate:'https://www.google.com/search?q={query}',mode:'system'),
  SearchRule(id:'bing',name:'Bing',alias:'bing',urlTemplate:'https://www.bing.com/search?q={query}',mode:'system'),
  SearchRule(id:'bilibili',name:'B站',alias:'b',urlTemplate:'https://search.bilibili.com/all?keyword={query}',mode:'system'),
  SearchRule(id:'zhihu',name:'知乎',alias:'zh',urlTemplate:'https://www.zhihu.com/search?type=content&q={query}',mode:'system'),
];

String? validateRule(SearchRule rule) {
  if (rule.name.trim().isEmpty) return '名称不能为空';
  if (!RegExp(r'^[a-zA-Z0-9_-]{1,20}$').hasMatch(rule.alias)) return '前缀只能含英文字母、数字、下划线或连字符（1—20位）';
  if (!rule.urlTemplate.contains('{query}')) return 'URL 模板必须包含 {query}';
  final uri = Uri.tryParse(rule.urlTemplate.replaceAll('{query}', 'test'));
  if (uri == null || !['https','http'].contains(uri.scheme) || uri.host.isEmpty || uri.userInfo.isNotEmpty) return 'URL 模板不是有效的 HTTP(S) 地址';
  if (rule.mode == 'app' && (rule.packageName?.isEmpty ?? true)) return '请选择目标 App';
  if (!['app','system','internal'].contains(rule.mode)) return '打开方式无效';
  return null;
}

class SearchPlan {
  const SearchPlan(this.rule, this.url, this.query);
  final SearchRule rule;
  final String url, query;
}

SearchPlan resolveSearch(String input, SearchRule selected, List<SearchRule> rules, {bool honorAlias = true}) {
  var text = input.trim();
  if (text.isEmpty) throw const FormatException('请输入关键词或网址');
  final asUrl = Uri.tryParse(text);
  if (asUrl != null && ['http','https'].contains(asUrl.scheme)) {
    if (asUrl.host.isEmpty || asUrl.userInfo.isNotEmpty) throw const FormatException('URL 格式错误');
    return SearchPlan(selected, text, text);
  }
  var rule = selected;
  final match = RegExp(r'^([a-zA-Z0-9_-]{1,20})\s+([\s\S]+)$').firstMatch(text);
  if (match != null) {
    if (honorAlias) {
      for (final candidate in rules) {
        if (candidate.enabled && candidate.alias.toLowerCase() == match.group(1)!.toLowerCase()) {
          rule = candidate; text = match.group(2)!.trim(); break;
        }
      }
    } else if (match.group(1)!.toLowerCase() == selected.alias.toLowerCase()) {
      text = match.group(2)!.trim();
    }
  }
  if (text.isEmpty) throw const FormatException('关键词不能为空');
  final url = rule.urlTemplate.replaceAll('{query}', Uri.encodeComponent(text));
  if (Uri.tryParse(url)?.host.isEmpty ?? true) throw const FormatException('生成的 URL 无效');
  return SearchPlan(rule, url, text);
}

class OmniFlowApp extends StatelessWidget {
  const OmniFlowApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
    title:'OmniFlow Router', debugShowCheckedModeBanner:false,
    theme:ThemeData(colorSchemeSeed:Colors.teal, useMaterial3:true),
    home:const RouterHome(),
  );
}

class RouterHome extends StatefulWidget {
  const RouterHome({super.key});
  @override
  State<RouterHome> createState() => _RouterHomeState();
}

class _RouterHomeState extends State<RouterHome> {
  static const native = MethodChannel('dev.omniflow/router');
  final input = TextEditingController();
  List<SearchRule> rules = List.of(defaultRules);
  String selectedId = 'google';
  bool busy = false;
  @override
  void initState() { super.initState(); load(); }
  @override
  void dispose() { input.dispose(); super.dispose(); }

  Future<void> load() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      final raw = prefs.getString('rules.v1');
      if (raw == null) return;
      final arr = jsonDecode(raw) as List<dynamic>;
      final next = arr.map((e) => SearchRule.fromJson(Map<String,dynamic>.from(e as Map))).toList();
      if (next.isEmpty || next.any((r) => validateRule(r) != null)) throw const FormatException('规则配置异常');
      if (mounted) setState(() { rules = next; selectedId = next.first.id; });
    } catch (e) {
      if (mounted) message('读取规则失败：' + e.toString());
    }
  }
  Future<void> save(List<SearchRule> next) async {
    if (next.isEmpty) throw const FormatException('至少需要一条规则');
    if (next.any((r) => validateRule(r) != null)) throw const FormatException('规则校验失败');
    final keys = <String>{};
    for (final rule in next) {
      if (!keys.add(rule.alias.toLowerCase())) throw const FormatException('前缀不能重复');
    }
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString('rules.v1', jsonEncode(next.map((r) => r.toJson()).toList()));
    if (mounted) setState(() { rules = next; if (!next.any((r) => r.id == selectedId && r.enabled)) selectedId = next.first.id; });
  }
  void message(String text) {
    if (mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:Text(text)));
  }
  SearchRule get selected => rules.firstWhere((r) => r.id == selectedId, orElse: () => rules.first);
  Future<void> execute(SearchRule rule, {bool honorAlias=false}) async {
    if (busy) return;
    SearchPlan plan;
    try { plan = resolveSearch(input.text, rule, rules, honorAlias:honorAlias); }
    on FormatException catch (e) { message(e.message); return; }
    if (mounted) setState(() => busy=true);
    try {
      if (plan.rule.mode == 'internal') {
        await Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => BrowserScreen(url:plan.url)));
      } else {
        await native.invokeMethod('openUrl', {
          'url':plan.url,
          'packageName':plan.rule.mode=='app' ? plan.rule.packageName : null
        });
      }
    } on PlatformException catch (e) {
      if (mounted) await showDialog<void>(context:context, builder:(ctx)=>AlertDialog(
        title:const Text('无法打开 URL'),
        content:Column(mainAxisSize:MainAxisSize.min,crossAxisAlignment:CrossAxisAlignment.start,children:[
          Text('错误：' + e.code + (e.message==null?'':' · '+e.message!)),
          const SizedBox(height:8),SelectableText(plan.url),
          const SizedBox(height:8),const Text('不会自动改用其他 App。'),
        ]),
        actions:[
          TextButton(onPressed:(){Clipboard.setData(ClipboardData(text:plan.url));Navigator.pop(ctx);},child:const Text('复制链接')),
          TextButton(onPressed:()=>Navigator.pop(ctx),child:const Text('关闭')),
        ],
      ));
    } catch (e) { message('启动失败：' + e.toString()); }
    finally { if (mounted) setState(()=>busy=false); }
  }
  Future<void> manage() async {
    final next = await Navigator.push<List<SearchRule>>(context,
      MaterialPageRoute(builder: (_) => RuleManager(initial:rules)));
    if (next != null) {
      try { await save(next); }
      catch (e) { message('保存失败：' + e.toString()); }
    }
  }
  Future<void> exportRules() async {
    await Clipboard.setData(ClipboardData(text:jsonEncode(rules.map((r)=>r.toJson()).toList())));
    message('规则 JSON 已复制');
  }
  Future<void> importRules() async {
    final edit=TextEditingController();
    final clip=await Clipboard.getData('text/plain');
    if (clip?.text != null && clip!.text!.trim().startsWith('[')) edit.text=clip.text!;
    if (!mounted) { edit.dispose(); return; }
    final raw=await showDialog<String>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('导入规则 JSON'),
      content:TextField(controller:edit,minLines:4,maxLines:8,decoration:const InputDecoration(border:OutlineInputBorder())),
      actions:[TextButton(onPressed:()=>Navigator.pop(ctx),child:const Text('取消')),
        FilledButton(onPressed:()=>Navigator.pop(ctx,edit.text),child:const Text('覆盖现有规则'))]));
    edit.dispose();
    if (raw==null) return;
    try {
      final arr=jsonDecode(raw) as List<dynamic>;
      await save(arr.map((e)=>SearchRule.fromJson(Map<String,dynamic>.from(e as Map))).toList());
    } catch (e) { message('导入失败：' + e.toString()); }
  }

  @override
  Widget build(BuildContext context) {
    final enabled=rules.where((r)=>r.enabled).toList();
    return Scaffold(
      appBar:AppBar(title:const Text('OmniFlow · 路由'),actions:[
        PopupMenuButton<String>(
          onSelected:(v) { if(v=='manage') manage(); if(v=='export') exportRules(); if(v=='import') importRules(); },
          itemBuilder:(_)=>const [
            PopupMenuItem(value:'manage',child:Text('编辑快捷方式')),
            PopupMenuItem(value:'export',child:Text('复制规则 JSON')),
            PopupMenuItem(value:'import',child:Text('导入规则 JSON')),
          ]),
      ]),
      body:SafeArea(child:Padding(padding:const EdgeInsets.all(18),child:Column(
        crossAxisAlignment:CrossAxisAlignment.start,children:[
          const SizedBox(height:24),
          Text('统一搜索入口',style:Theme.of(context).textTheme.headlineSmall),
          const SizedBox(height:16),
          TextField(controller:input,autofocus:true,
            decoration:InputDecoration(labelText:'关键词、网址或命令',border:const OutlineInputBorder(),
              prefixIcon:const Icon(Icons.search),
              suffixIcon:IconButton(icon:const Icon(Icons.arrow_forward),
                onPressed:busy?null:()=>execute(selected,honorAlias:true))),
            onSubmitted:(_){if(!busy) execute(selected,honorAlias:true);}),
          const SizedBox(height:18),
          Row(children:[
            Text('快捷搜索方式',style:Theme.of(context).textTheme.titleMedium),
            const Spacer(),TextButton(onPressed:manage,child:const Text('管理')),
          ]),
          SizedBox(height:94,child:ListView.separated(
            scrollDirection:Axis.horizontal,itemCount:enabled.length,
            separatorBuilder:(_,__)=>const SizedBox(width:8),
            itemBuilder:(_,i) {
              final rule=enabled[i];
              return SizedBox(width:84,child:OutlinedButton(
                onPressed:busy?null:(){setState(()=>selectedId=rule.id);execute(rule);},
                style:OutlinedButton.styleFrom(
                  padding:const EdgeInsets.all(6),
                  backgroundColor:selectedId==rule.id?Theme.of(context).colorScheme.primaryContainer:null),
                child:Column(mainAxisAlignment:MainAxisAlignment.center,children:[
                  const Icon(Icons.travel_explore),const SizedBox(height:4),
                  Text(rule.name,maxLines:1,overflow:TextOverflow.ellipsis),
                  Text(rule.alias,style:Theme.of(context).textTheme.labelSmall),
                ]),
              ));
            },
          )),
          const SizedBox(height:18),
          Card(child:Padding(padding:const EdgeInsets.all(14),child:Column(
            crossAxisAlignment:CrossAxisAlignment.start,children:[
              Text('目标：'+ selected.name,style:Theme.of(context).textTheme.titleMedium),
              Text(selected.mode=='app'?'指定 App：'+(selected.packageName??''):
                selected.mode=='internal'?'内置浏览器':'系统默认'),
              Text(selected.urlTemplate,maxLines:2,overflow:TextOverflow.ellipsis),
            ],
          ))),
          const Spacer(),
          const Text('仅使用用户选定的应用打开。启动失败直接报错，不自动降级。',
            textAlign:TextAlign.center),
        ],
      ))),
    );
  }
}

class RuleManager extends StatefulWidget {
  const RuleManager({super.key,required this.initial});
  final List<SearchRule> initial;
  @override State<RuleManager> createState()=>_RuleManagerState();
}
class _RuleManagerState extends State<RuleManager> {
  late List<SearchRule> list;
  @override void initState(){super.initState();list=List.of(widget.initial);}
  Future<void> edit(SearchRule? existing) async {
    final rule=await Navigator.push<SearchRule>(context,
      MaterialPageRoute(builder:(_)=>RuleEditor(original:existing)));
    if(rule==null) return;
    final next=List<SearchRule>.of(list);
    final idx=next.indexWhere((r)=>r.id==rule.id);
    if(idx<0) next.add(rule); else next[idx]=rule;
    if(next.where((r)=>r.alias.toLowerCase()==rule.alias.toLowerCase()).length>1){
      if(mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content:Text('前缀不能重复')));
      return;
    }
    setState(()=>list=next);
  }
  @override Widget build(BuildContext context)=>Scaffold(
    appBar:AppBar(title:const Text('快捷方式'),actions:[
      TextButton(onPressed:()=>Navigator.pop(context,list),child:const Text('完成')),
    ]),
    floatingActionButton:FloatingActionButton(onPressed:()=>edit(null),child:const Icon(Icons.add)),
    body:ReorderableListView.builder(
      itemCount:list.length,
      onReorder:(oldIndex,newIndex){setState((){
        if(newIndex>oldIndex) newIndex--;
        final rule=list.removeAt(oldIndex);list.insert(newIndex,rule);
      });},
      itemBuilder:(_,i){
        final rule=list[i];
        return ListTile(key:ValueKey(rule.id),title:Text(rule.name+' · '+rule.alias),
          subtitle:Text(rule.mode=='app'?rule.packageName??'未指定 App':rule.mode),
          onTap:()=>edit(rule),
          trailing:Row(mainAxisSize:MainAxisSize.min,children:[
            IconButton(icon:const Icon(Icons.edit),onPressed:()=>edit(rule)),
            IconButton(icon:const Icon(Icons.delete),onPressed:(){
              if(list.length<2)return;
              setState(()=>list.removeAt(i));
            }),
            const Icon(Icons.drag_handle),
          ]));
      },
    ),
  );
}

class RuleEditor extends StatefulWidget {
  const RuleEditor({super.key,this.original});
  final SearchRule? original;
  @override State<RuleEditor> createState()=>_RuleEditorState();
}
class _RuleEditorState extends State<RuleEditor> {
  late TextEditingController name, alias, url;
  late String mode;
  String? packageName;
  String? appName;
  bool enabled=true;
  static const native=MethodChannel('dev.omniflow/router');
  @override void initState() {
    super.initState();
    final r=widget.original;
    name=TextEditingController(text:r?.name??'');
    alias=TextEditingController(text:r?.alias??'');
    url=TextEditingController(text:r?.urlTemplate??'https://www.google.com/search?q={query}');
    mode=r?.mode??'system';packageName=r?.packageName;appName=packageName;enabled=r?.enabled??true;
  }
  @override void dispose(){name.dispose();alias.dispose();url.dispose();super.dispose();}
  Future<void> chooseApp() async {
    try {
      final data=await native.invokeMethod<List<dynamic>>('getLaunchableApps');
      if(!mounted)return;
      final apps=(data??[]).map((e)=>Map<String,dynamic>.from(e as Map)).toList();
      final item=await showDialog<Map<String,dynamic>>(context:context,builder:(_)=>AppPicker(apps:apps));
      if(item!=null&&mounted)setState((){
        packageName=item['packageName'] as String?;
        appName=item['label'] as String?;
      });
    } catch(e) {
      if(mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:Text('获取 App 列表失败：'+e.toString())));
    }
  }
  void submit() {
    final rule=SearchRule(
      id:widget.original?.id??DateTime.now().microsecondsSinceEpoch.toString(),
      name:name.text.trim(),alias:alias.text.trim(),urlTemplate:url.text.trim(),
      mode:mode,packageName:mode=='app'?packageName:null,enabled:enabled,
    );
    final err=validateRule(rule);
    if(err!=null) { ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:Text(err))); return; }
    Navigator.pop(context,rule);
  }
  @override Widget build(BuildContext context)=>Scaffold(
    appBar:AppBar(title:Text(widget.original==null?'新增快捷方式':'编辑快捷方式')),
    body:ListView(padding:const EdgeInsets.all(20),children:[
      TextField(controller:name,decoration:const InputDecoration(labelText:'名称')),
      TextField(controller:alias,decoration:const InputDecoration(labelText:'前缀')),
      TextField(controller:url,maxLines:2,decoration:const InputDecoration(labelText:'搜索 URL 模板（{query}）')),
      const SizedBox(height:14),
      DropdownButton<String>(value:mode,isExpanded:true,items:const [
        DropdownMenuItem(value:'system',child:Text('系统默认 App')),
        DropdownMenuItem(value:'app',child:Text('指定 App')),
        DropdownMenuItem(value:'internal',child:Text('内置浏览器')),
      ],onChanged:(v){if(v!=null)setState(()=>mode=v);}),
      if(mode=='app') ListTile(title:Text(appName??'选择已安装 App'),
        subtitle:Text(packageName??'尚未指定'),onTap:chooseApp,
        trailing:const Icon(Icons.chevron_right)),
      SwitchListTile(title:const Text('启用快捷方式'),value:enabled,onChanged:(v)=>setState(()=>enabled=v)),
      const SizedBox(height:20),
      FilledButton(onPressed:submit,child:const Text('保存')),
    ]),
  );
}
class AppPicker extends StatefulWidget {
  const AppPicker({super.key,required this.apps});
  final List<Map<String,dynamic>> apps;
  @override State<AppPicker> createState()=>_AppPickerState();
}
class _AppPickerState extends State<AppPicker> {
  String filter='';
  @override Widget build(BuildContext context) {
    final shown=widget.apps.where((a)=>(a['label'] as String).toLowerCase().contains(filter.toLowerCase()) ||
      (a['packageName'] as String).toLowerCase().contains(filter.toLowerCase())).toList();
    return AlertDialog(title:const Text('指定打开的 App'),
      content:SizedBox(height:400,width:450,child:Column(children:[
        TextField(onChanged:(v)=>setState(()=>filter=v),
          decoration:const InputDecoration(hintText:'按应用名称搜索')),
        Expanded(child:ListView.builder(itemCount:shown.length,itemBuilder:(_,i)=>
          ListTile(title:Text(shown[i]['label'] as String),
            subtitle:Text(shown[i]['packageName'] as String),
            onTap:()=>Navigator.pop(context,shown[i])))),
      ])),
      actions:[TextButton(onPressed:()=>Navigator.pop(context),child:const Text('取消'))]);
  }
}
class BrowserScreen extends StatelessWidget {
  const BrowserScreen({super.key,required this.url});
  final String url;
  @override Widget build(BuildContext context)=>Scaffold(
    appBar:AppBar(title:const Text('OmniFlow 浏览器')),
    body:InAppWebView(initialUrlRequest:URLRequest(url:WebUri(url))),
  );
}
