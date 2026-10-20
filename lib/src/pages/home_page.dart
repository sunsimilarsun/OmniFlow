import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/route_rule.dart';
import '../services/android_router.dart';
import '../services/route_engine.dart';
import '../services/route_repository.dart';
import '../widgets/rule_icon.dart';
import '../widgets/glass_surface.dart';
import '../widgets/keyboard_dock.dart';
import '../widgets/search_source_tile.dart';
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

  Future<void> _chooseSource() async {
    final enabled = _rules.where((r) => r.enabled).toList();
    if (enabled.isEmpty) {
      _showMessage('没有已启用的搜索来源，请先到规则管理中启用。');
      return;
    }
    final choice = await showModalBottomSheet<RouteRule>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (ctx) => SafeArea(
        child: SizedBox(
          height: MediaQuery.sizeOf(ctx).height * 0.62,
          child: Column(children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 4, 12, 8),
              child: Row(children: [
                Text('选择搜索来源', style: Theme.of(ctx).textTheme.titleLarge),
                const Spacer(),
                IconButton(
                  tooltip: '关闭',
                  onPressed: () => Navigator.of(ctx).pop(),
                  icon: const Icon(Icons.close),
                ),
              ]),
            ),
            Expanded(child: ListView.builder(
              itemCount: enabled.length,
              itemBuilder: (ctx, i) {
                final rule = enabled[i];
                return ListTile(
                  leading: Icon(iconForKey(rule.iconKey)),
                  title: Text(rule.name),
                  subtitle: Text(rule.mode == OpenMode.specifiedApp
                    ? '指定 App · ${rule.packageName ?? ''}'
                    : rule.mode == OpenMode.internalBrowser
                      ? 'OmniFlow 内置浏览器' : '使用系统默认应用',
                    maxLines: 1, overflow: TextOverflow.ellipsis),
                  trailing: rule.id == _selectedId
                    ? const Icon(Icons.check_circle_outline) : null,
                  onTap: () => Navigator.of(ctx).pop(rule),
                );
              },
            )),
          ]),
        ),
      ),
    );
    if (choice != null && mounted) {
      setState(() => _selectedId = choice.id);
    }
  }

  Future<void> _pasteFromClipboard() async {
    try {
      final clipboard = await Clipboard.getData('text/plain');
      final text = clipboard?.text;
      if (text == null || text.isEmpty) {
        _showMessage('剪贴板没有文本内容');
        return;
      }
      _controller.value = TextEditingValue(
        text: text,
        selection: TextSelection.collapsed(offset: text.length),
      );
      if (mounted) setState(() {});
    } on PlatformException catch (error) {
      _showMessage('无法读取剪贴板：${error.message ?? error.code}');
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
    final scheme = Theme.of(context).colorScheme;
    final enabled = _rules.where((r) => r.enabled).toList();
    final selected = _selected;
    final keyboardVisible = MediaQuery.viewInsetsOf(context).bottom > 0;

    return Scaffold(
      // The window background is translucent on Android. Prevent opaque Flutter
      // Scaffold paint from hiding the underlying app/launcher.
      backgroundColor: Colors.transparent,
      resizeToAvoidBottomInset: false,
      appBar: AppBar(
        backgroundColor: Colors.transparent,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        title: const Text('OmniFlow'),
        actions: [
          IconButton(
            tooltip: '管理搜索来源',
            onPressed: _rules.isEmpty ? null : _manage,
            icon: const Icon(Icons.tune),
          ),
          PopupMenuButton<String>(
            tooltip: '更多设置',
            onSelected: (value) {
              switch (value) {
                case 'accessibility':
                  Navigator.of(context).push(MaterialPageRoute<void>(
                    builder: (_) => const AccessibilitySettingsPage()));
                  break;
                case 'manage': _manage(); break;
                case 'export': _exportRules(); break;
                case 'import': _importRules(); break;
                case 'reset': _resetDefaults(); break;
              }
            },
            itemBuilder: (ctx) => const [
              PopupMenuItem(value: 'manage', child: Text('管理搜索来源')),
              PopupMenuItem(value: 'accessibility', child: Text('无障碍授权设置')),
              PopupMenuDivider(),
              PopupMenuItem(value: 'export', child: Text('复制规则 JSON')),
              PopupMenuItem(value: 'import', child: Text('导入规则 JSON')),
              PopupMenuItem(value: 'reset', child: Text('恢复样例规则')),
            ],
          ),
        ],
      ),
      body: _loadError != null
          ? Center(child: GlassSurface(
              padding: const EdgeInsets.all(20),
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                const Icon(Icons.error_outline, size: 42),
                const SizedBox(height: 12),
                Text('读取本地规则失败：$_loadError', textAlign: TextAlign.center),
                const SizedBox(height: 12),
                const Text('为保护现有配置，不会自动覆盖错误数据。'),
                OutlinedButton(onPressed: _resetDefaults,
                    child: const Text('确认重置为样例规则')),
              ]),
            ))
          : _rules.isEmpty
              ? const Center(child: CircularProgressIndicator())
              : Stack(children: [
                  // This tint never paints a fully opaque fullscreen background.
                  Positioned.fill(child: IgnorePointer(child: DecoratedBox(
                    decoration: BoxDecoration(gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [
                        scheme.surface.withValues(alpha: 0.28),
                        scheme.surface.withValues(alpha: 0.07),
                        scheme.surface.withValues(alpha: 0.14),
                      ],
                    )),
                  ))),
                  SafeArea(
                    bottom: false,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(12, 12, 12, 0),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          GlassSurface(
                            radius: 22,
                            blur: 18,
                            child: SizedBox(
                              height: 64,
                              child: Row(children: [
                                IconButton(
                                  tooltip: selected == null ? '选择搜索来源'
                                    : '搜索来源：${selected.name}',
                                  onPressed: enabled.isEmpty ? null : _chooseSource,
                                  icon: Icon(selected == null ? Icons.search
                                      : iconForKey(selected.iconKey),
                                    color: scheme.primary),
                                ),
                                Container(height: 26, width: 1,
                                    color: scheme.outlineVariant),
                                const SizedBox(width: 10),
                                Expanded(child: TextField(
                                  controller: _controller,
                                  autofocus: true,
                                  maxLines: 1,
                                  onChanged: (_) => setState(() {}),
                                  decoration: const InputDecoration(
                                    border: InputBorder.none,
                                    isDense: true,
                                    hintText: '搜索关键词、网址或命令',
                                  ),
                                  textInputAction: TextInputAction.search,
                                  onSubmitted: (_) {
                                    if (!_busy && selected != null) {
                                      _execute(selected, honorAliases: true);
                                    }
                                  },
                                )),
                                IconButton(
                                  tooltip: '粘贴剪贴板文本',
                                  onPressed: _pasteFromClipboard,
                                  icon: const Icon(Icons.content_paste_outlined),
                                ),
                                if (_controller.text.isNotEmpty)
                                  IconButton(
                                    tooltip: '清空输入',
                                    onPressed: () {
                                      _controller.clear();
                                      setState(() {});
                                    },
                                    icon: const Icon(Icons.close, size: 20),
                                  ),
                                IconButton.filledTonal(
                                  tooltip: '使用当前来源搜索',
                                  onPressed: _busy || selected == null
                                      ? null : () => _execute(selected, honorAliases: true),
                                  icon: const Icon(Icons.arrow_forward, size: 22),
                                ),
                                const SizedBox(width: 6),
                              ]),
                            ),
                          ),
                          const SizedBox(height: 12),
                          Align(
                            alignment: Alignment.centerLeft,
                            child: GlassSurface(
                              radius: 14,
                              blur: 12,
                              padding: const EdgeInsets.symmetric(
                                horizontal: 12, vertical: 7),
                              child: Text(
                                selected == null ? '请先启用搜索来源'
                                    : '当前：${selected.name} · ${selected.mode == OpenMode.specifiedApp ? '指定 App' : selected.mode == OpenMode.internalBrowser ? '内置浏览器' : '系统默认'}',
                                style: Theme.of(context).textTheme.labelSmall,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                  // The floating strip is independent from main layout. Do not
                  // place it inside a resizing Column or SafeArea bottom slot.
                  KeyboardDock(
                    child: GlassSurface(
                      radius: 24,
                      blur: 18,
                      padding: const EdgeInsets.symmetric(
                        horizontal: 7, vertical: 8),
                      child: SizedBox(
                        height: 68,
                        child: Row(children: [
                          if (enabled.isEmpty)
                            const Expanded(child: Padding(
                              padding: EdgeInsets.symmetric(horizontal: 12),
                              child: Text('暂无启用的快捷搜索来源'),
                            ))
                          else
                            Expanded(child: ListView.separated(
                              scrollDirection: Axis.horizontal,
                              itemCount: enabled.length,
                              separatorBuilder: (_, __) =>
                                  const SizedBox(width: 7),
                              itemBuilder: (ctx, i) {
                                final rule = enabled[i];
                                return SearchSourceTile(
                                  key: ValueKey(rule.id),
                                  rule: rule,
                                  compact: true,
                                  selected: rule.id == selected?.id,
                                  disabled: _busy,
                                  onTap: () {
                                    setState(() => _selectedId = rule.id);
                                    _execute(rule);
                                  },
                                  onLongPress: _manage,
                                );
                              },
                            )),
                          const SizedBox(width: 4),
                          Container(height: 35, width: 1,
                              color: scheme.outlineVariant),
                          IconButton(
                            tooltip: '全部来源',
                            onPressed: _chooseSource,
                            icon: const Icon(Icons.apps_rounded),
                          ),
                        ]),
                      ),
                    ),
                  ),
                  // Keyboard appearance never shifts the search box. Only the
                  // bottom dock changes position, with the keyboard inset.
                  if (!keyboardVisible)
                    const Positioned(
                      bottom: 110,
                      left: 0,
                      right: 0,
                      child: IgnorePointer(child: Text(
                        '点击快捷来源立即搜索 · 长按管理',
                        textAlign: TextAlign.center,
                      )),
                    ),
                ]),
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
