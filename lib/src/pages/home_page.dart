import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/route_rule.dart';
import '../services/android_router.dart';
import '../services/route_engine.dart';
import '../services/route_repository.dart';
import '../widgets/rule_icon.dart';
import 'accessibility_settings_page.dart';
import 'browser_page.dart';
import 'rule_manager_page.dart';

class HomePage extends StatefulWidget {
  const HomePage({super.key});
  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  final _controller=TextEditingController();
  final _engine=const RouteEngine();
  final _repository=RouteRepository();
  final _router=AndroidRouter();
  List<RouteRule> _rules=[];
  String? _selectedId;
  String? _loadError;
  bool _busy=false;

  @override
  void initState() { super.initState(); _load(); }
  @override
  void dispose() { _controller.dispose(); super.dispose(); }

  Future<void> _load() async {
    try {
      final data=await _repository.load();
      if(mounted) setState(() { _rules=data;_selectedId=data.first.id;_loadError=null; });
    } catch(error) {
      if(mounted) setState(()=>_loadError='$error');
    }
  }

  RouteRule? get _selected {
    if(_rules.isEmpty)return null;
    for(final r in _rules){ if(r.id==_selectedId && r.enabled)return r; }
    for(final r in _rules){ if(r.enabled)return r; }
    return null;
  }

  Future<void> _execute(RouteRule chosen,{bool honorAliases=false}) async {
    if(_busy)return;
    ResolvedRoute resolved;
    try {
      resolved=_engine.resolve(_controller.text,chosen,_rules,honorAliases:honorAliases);
    } on FormatException catch(e) {
      _showMessage(e.message);
      return;
    }
    setState(()=>_busy=true);
    try {
      if(resolved.rule.actionType==RouteActionType.activity){
        await _router.openActivity(resolved.rule.packageName!,resolved.rule.targetClass!);
      }else if(resolved.rule.mode==OpenMode.internalBrowser){
        if(mounted) await Navigator.of(context).push(MaterialPageRoute(
          builder:(_)=>BrowserPage(url:resolved.url)));
      }else{
        await _router.openUrl(resolved.url,
          packageName: resolved.rule.mode==OpenMode.specifiedApp ? resolved.rule.packageName : null,
          targetClass: resolved.rule.targetClass);
      }
    } on PlatformException catch(e) {
      if(mounted) await _showLaunchError(resolved,e.code,e.message);
    } catch(e) {
      if(mounted) await _showLaunchError(resolved,'UNKNOWN',e.toString());
    } finally {
      if(mounted) setState(()=>_busy=false);
    }
  }

  void _showMessage(String text){
    if(mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:Text(text)));
  }

  Future<void> _showLaunchError(ResolvedRoute route,String code,String? details) async {
    final reason=switch(code){
      'NO_HANDLER'=>'系统找不到能够处理此 URL 的指定应用入口（可能未安装或不支持链接）',
      'SECURITY'=>'目标应用不允许该启动请求',
      'INVALID_URL'=>'URL 格式无效',
      _=>'Android 未能启动指定目标',
    };
    await showDialog<void>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('无法打开链接'),
      content:SingleChildScrollView(child:Column(crossAxisAlignment:CrossAxisAlignment.start,
        mainAxisSize:MainAxisSize.min,children:[
          Text(reason),const SizedBox(height:10),
          SelectableText(route.url,style:Theme.of(ctx).textTheme.bodySmall),
          if(details!=null) Padding(padding:const EdgeInsets.only(top:8),child:Text('错误：$code · $details',style:Theme.of(ctx).textTheme.bodySmall)),
          const SizedBox(height:8),const Text('不会自动改用其他应用。'),
        ])),
      actions:[TextButton(onPressed:(){Clipboard.setData(ClipboardData(text:route.url));Navigator.pop(ctx);},child:const Text('复制 URL')),
        FilledButton(onPressed:()=>Navigator.pop(ctx),child:const Text('关闭'))],
    ));
  }

  Future<void> _manage() async {
    if(_rules.isEmpty)return;
    final returned=await Navigator.of(context).push<List<RouteRule>>(MaterialPageRoute(builder:(_)=>RuleManagerPage(initialRules:_rules)));
    // 页面左上角返回也会保留规则到存储；这里重新读取确保状态同步。
    if(returned!=null){
      setState(() { _rules=returned; if(!_rules.any((r)=>r.id==_selectedId&&r.enabled)) _selectedId=_rules.first.id; });
    } else { await _load(); }
  }

  Future<void> _exportRules() async {
    try {
      final json=RouteRepository.encode(_rules);
      await Clipboard.setData(ClipboardData(text:json));
      _showMessage('配置 JSON 已复制到剪贴板');
    } catch(e) { _showMessage('导出失败：$e'); }
  }

  Future<void> _importRules() async {
    final field=TextEditingController();
    try {
      final pasted=await Clipboard.getData('text/plain');
      if(pasted?.text!=null && pasted!.text!.trim().startsWith('{')) field.text=pasted.text!;
    } catch (_) {}
    if(!mounted){field.dispose();return;}
    final raw=await showDialog<String>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('导入规则 JSON'),
      content:SizedBox(width:480,child:TextField(controller:field,minLines:5,maxLines:10,
        decoration:const InputDecoration(hintText:'粘贴从 OmniFlow 导出的规则 JSON',border:OutlineInputBorder()))),
      actions:[TextButton(onPressed:()=>Navigator.pop(ctx),child:const Text('取消')),
        FilledButton(onPressed:()=>Navigator.pop(ctx,field.text),child:const Text('继续'))],
    ));
    field.dispose();
    if(raw==null||!mounted)return;
    List<RouteRule> imported;
    try { imported=RouteRepository.decode(raw); }
    catch(e){_showMessage('导入校验失败：$e');return;}
    final yes=await showDialog<bool>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('覆盖全部现有规则？'),
      content:Text('将使用 ${imported.length} 条导入规则替换全部当前快捷键。此操作不会自动备份。'),
      actions:[TextButton(onPressed:()=>Navigator.pop(ctx,false),child:const Text('取消')),
        FilledButton(onPressed:()=>Navigator.pop(ctx,true),child:const Text('确认覆盖'))],
    ));
    if(yes!=true)return;
    try {
      await _repository.save(imported);
      if(mounted)setState((){_rules=imported;_selectedId=imported.first.id;});
      _showMessage('已导入 ${imported.length} 条规则');
    }catch(e){_showMessage('保存失败：$e');}
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar:AppBar(title:const Text('OmniFlow · 路由'),actions:[
        PopupMenuButton<String>(onSelected:(value){switch(value){
          case 'accessibility':Navigator.of(context).push(MaterialPageRoute<void>(builder:(_)=>const AccessibilitySettingsPage()));break;
          case 'manage':_manage();break;
          case 'export':_exportRules();break;
          case 'import':_importRules();break;
          case 'reset':_resetDefaults();break;
        }},itemBuilder:(ctx)=>const [
          PopupMenuItem(value:'accessibility',child:Text('无障碍授权设置')),
          PopupMenuItem(value:'manage',child:Text('管理快捷键')),
          PopupMenuItem(value:'export',child:Text('复制规则 JSON')),
          PopupMenuItem(value:'import',child:Text('导入规则 JSON')),
          PopupMenuItem(value:'reset',child:Text('恢复样例规则')),
        ]),
      ]),
      body:_loadError!=null ? Center(child:Padding(padding:const EdgeInsets.all(24),child:Column(mainAxisSize:MainAxisSize.min,children:[
        const Icon(Icons.error_outline,size:42),
        const SizedBox(height:12),Text('读取本地规则失败：$_loadError',textAlign:TextAlign.center),
        const SizedBox(height:12),const Text('为保护现有配置，不会自动覆盖错误数据。'),
        const SizedBox(height:12),OutlinedButton(onPressed:_resetDefaults,child:const Text('确认重置为样例规则')),
      ]))) : _rules.isEmpty ? const Center(child:CircularProgressIndicator()) :
      SafeArea(child:Padding(padding:const EdgeInsets.all(18),child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        const SizedBox(height:20),
        Text('统一搜索入口',style:Theme.of(context).textTheme.headlineSmall),
        const SizedBox(height:8),
        const Text('输入关键词或前缀，例如 b 圆锥曲线。点击下方快捷键将按指定搜索方式执行。'),
        const SizedBox(height:18),
        TextField(
          controller:_controller,
          autofocus:true,
          decoration:InputDecoration(
            hintText:'关键词、网址或命令',border:const OutlineInputBorder(),
            prefixIcon:const Icon(Icons.search),
            suffixIcon:IconButton(icon:const Icon(Icons.arrow_forward),tooltip:'按前缀执行',
              onPressed:(!_busy&&_selected!=null)?()=>_execute(_selected!,honorAliases:true):null),
          ),
          textInputAction:TextInputAction.search,
          onSubmitted: (_) { if (!_busy && _selected != null) _execute(_selected!, honorAliases: true); },
        ),
        const SizedBox(height:16),
        Row(mainAxisAlignment:MainAxisAlignment.spaceBetween,children:[
          Text('快捷搜索方式',style:Theme.of(context).textTheme.titleMedium),
          TextButton.icon(onPressed:_manage,icon:const Icon(Icons.tune,size:18),label:const Text('编辑')),
        ]),
        SizedBox(height:98,child:ListView.separated(
          scrollDirection:Axis.horizontal,
          itemCount:_rules.where((r)=>r.enabled).length,
          separatorBuilder:(_,__)=>const SizedBox(width:8),
          itemBuilder:(context,index){
            final rule=_rules.where((r)=>r.enabled).elementAt(index);
            final selected=rule.id==_selectedId;
            return SizedBox(width:84,child:OutlinedButton(
              style:OutlinedButton.styleFrom(padding:const EdgeInsets.all(6),
                backgroundColor:selected?Theme.of(context).colorScheme.primaryContainer:null,
                shape:RoundedRectangleBorder(borderRadius:BorderRadius.circular(12))),
              onPressed:_busy?null:(){setState(()=>_selectedId=rule.id);_execute(rule);},
              child:Column(mainAxisAlignment:MainAxisAlignment.center,children:[
                Icon(iconForKey(rule.iconKey),size:26),const SizedBox(height:6),
                Text(rule.name,maxLines:1,overflow:TextOverflow.ellipsis,style:const TextStyle(fontSize:12)),
                Text(rule.alias.isEmpty?'':rule.alias,style:Theme.of(context).textTheme.labelSmall),
              ])));
          },
        )),
        const SizedBox(height:16),
        if(_selected!=null) Card(child:Padding(padding:const EdgeInsets.all(14),child:Column(
          crossAxisAlignment:CrossAxisAlignment.start,children:[
            Text('当前选中：${_selected!.name}',style:Theme.of(context).textTheme.titleSmall),
            const SizedBox(height:5),
            Text(_selected!.mode==OpenMode.specifiedApp?'指定 App：${_selected!.packageName}':
              _selected!.mode==OpenMode.system?'系统默认应用':'OmniFlow 内置简易浏览器',
              style:Theme.of(context).textTheme.bodySmall),
            Text(_selected!.urlTemplate,style:Theme.of(context).textTheme.bodySmall,maxLines:2,overflow:TextOverflow.ellipsis),
          ]))),
        const Spacer(),
        Text('v0.2.1：无障碍仅用于授权状态检查；搜索仍按指定目标执行，失败直接报错。',
          textAlign:TextAlign.center,style:Theme.of(context).textTheme.bodySmall),
        const SizedBox(height:10),
      ]))),
    );
  }

  Future<void> _resetDefaults() async {
    final yes=await showDialog<bool>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('恢复样例规则'),
      content:const Text('这会覆盖当前本地规则。如果需要保留，请先复制导出 JSON。'),
      actions:[TextButton(onPressed:()=>Navigator.pop(ctx,false),child:const Text('取消')),
        FilledButton(onPressed:()=>Navigator.pop(ctx,true),child:const Text('确认重置'))]));
    if(yes!=true)return;
    try {
      await _repository.save(defaultRules);
      if(mounted)setState((){_rules=List.of(defaultRules);_selectedId=_rules.first.id;_loadError=null;});
    }catch(e){_showMessage('重置失败：$e');}
  }
}
