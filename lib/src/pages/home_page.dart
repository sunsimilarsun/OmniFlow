import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/route_rule.dart';
import '../services/android_router.dart';
import '../services/route_engine.dart';
import '../services/route_repository.dart';
import '../services/local_search.dart';
import '../widgets/rule_icon.dart';
import '../widgets/glass_surface.dart';
import '../widgets/keyboard_dock.dart';
import '../widgets/local_results_panel.dart';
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
  final _localSearch=const LocalSearchService();
  LocalSearchResponse? _localResponse;
  String? _localError;
  bool _localBusy=false;
  Timer? _debounce;
  int _localGeneration=0;
  List<RouteRule> _rules=[];
  String? _selectedId;
  String? _loadError;
  bool _busy=false;
  double? _unobscuredBodyHeight;

  @override
  void initState() { super.initState(); _load(); }
  @override
  void dispose() {
    _debounce?.cancel();
    _localGeneration++;
    _controller.dispose();
    super.dispose();
  }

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

  RouteRule? get _visibleRule =>
      _engine.aliasForInput(_controller.text, _rules) ?? _selected;

  void _onQueryChanged(String _) {
    setState(() {});
    _debounce?.cancel();
    final serial = ++_localGeneration;
    final query = _controller.text.trim();
    if (query.isEmpty) {
      setState(() {
        _localBusy = false;
        _localResponse = null;
        _localError = null;
      });
      return;
    }
    setState(() {
      _localBusy = true;
      _localResponse = null;
      _localError = null;
    });
    _debounce = Timer(const Duration(milliseconds: 220), () {
      _searchDevice(query, serial);
    });
  }

  Future<void> _searchDevice(String query, int serial) async {
    try {
      final response = await _localSearch.search(query);
      if (!mounted || serial != _localGeneration) return;
      setState(() {
        _localResponse = response;
        _localBusy = false;
        _localError = null;
      });
    } catch (error) {
      if (!mounted || serial != _localGeneration) return;
      setState(() {
        _localBusy = false;
        _localResponse = null;
        _localError = error.toString();
      });
    }
  }

  Future<void> _requestLocalPermission(LocalItemKind kind) async {
    try {
      final granted = await _localSearch.requestPermission(kind);
      if (!mounted) return;
      if (!granted) {
        _showMessage('尚未获得${kind == LocalItemKind.contact ? '联系人' : '日历'}访问授权');
        return;
      }
      _onQueryChanged(_controller.text);
    } on PlatformException catch (e) {
      if (mounted) _showMessage('授权失败：${e.message ?? e.code}');
    }
  }

  Future<void> _openLocalResult(LocalSearchItem result) async {
    try {
      await _localSearch.open(result);
    } on PlatformException catch (e) {
      if (mounted) _showMessage('无法打开：${e.message ?? e.code}');
    } catch (e) {
      if (mounted) _showMessage('无法打开：$e');
    }
  }

  Future<void> _execute(RouteRule chosen,{bool honorAliases=false}) async {
    if(_busy)return;
    // A standalone alias switches the source without attempting an empty web
    // search. This keeps source changes single-step from the IME search key.
    if (honorAliases && chosen.alias.isNotEmpty &&
        _controller.text.trim().toLowerCase() == chosen.alias.toLowerCase()) {
      setState(() => _selectedId = chosen.id);
      _controller.clear();
      _onQueryChanged('');
      _showMessage('已切换到${chosen.name}');
      return;
    }
    ResolvedRoute resolved;
    try {
      resolved=_engine.resolve(_controller.text,chosen,_rules,honorAliases:honorAliases);
    } on FormatException catch(e) {
      _showMessage(e.message);
      return;
    }
    // A typed alias (e.g. "g matrix") changes the active source icon even
    // after navigation, but a quick-source tile never changes the selection.
    setState(() {
      _busy=true;
      if (honorAliases && resolved.rule.id != _selectedId) {
        _selectedId = resolved.rule.id;
      }
    });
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
      if (mounted) _onQueryChanged(text);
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
    final selected = _visibleRule;
    final keyboardVisible = MediaQuery.viewInsetsOf(context).bottom > 0;

    return Scaffold(
      backgroundColor: Colors.transparent,
      resizeToAvoidBottomInset: false,
      body: SafeArea(
        bottom: false,
        child: _loadError != null
          ? Center(child: GlassSurface(
              padding: const EdgeInsets.all(20),
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                const Icon(Icons.error_outline, size: 42),
                const SizedBox(height: 12),
                Text('读取本地规则失败：$_loadError',
                    textAlign: TextAlign.center),
                const SizedBox(height: 12),
                const Text('不会自动覆盖有问题的规则文件。'),
                OutlinedButton(onPressed: _resetDefaults,
                    child: const Text('确认重置为样例规则')),
              ]),
            ))
          : _rules.isEmpty
            ? const Center(child: CircularProgressIndicator())
            : LayoutBuilder(builder: (context, constraints) {
                if (!keyboardVisible && constraints.hasBoundedHeight) {
                  _unobscuredBodyHeight = constraints.maxHeight;
                }
                return Padding(
                  padding: const EdgeInsets.fromLTRB(12, 8, 12, 0),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      GlassSurface(
                        radius: 22,
                        blur: 18,
                        child: SizedBox(
                          height: 62,
                          child: Row(children: [
                            IconButton(
                              tooltip: selected == null ? '管理搜索来源'
                                : '当前来源：${selected.name}，点击管理',
                              onPressed: _manage,
                              icon: Icon(selected == null ? Icons.search
                                : iconForKey(selected.iconKey),
                                color: scheme.primary),
                            ),
                            Container(height: 24, width: 1,
                                color: scheme.outlineVariant),
                            const SizedBox(width: 8),
                            Expanded(child: TextField(
                              controller: _controller,
                              autofocus: false,
                              maxLines: 1,
                              onChanged: _onQueryChanged,
                              decoration: const InputDecoration(
                                border: InputBorder.none,
                                isDense: true,
                                hintText: '搜索应用、联系人、日历或输入关键词',
                              ),
                              textInputAction: TextInputAction.search,
                              onSubmitted: (_) {
                                if (!_busy && selected != null) {
                                  _execute(selected, honorAliases: true);
                                }
                              },
                            )),
                            if (_controller.text.isNotEmpty)
                              IconButton(
                                tooltip: '清空',
                                onPressed: () {
                                  _controller.clear();
                                  _onQueryChanged('');
                                },
                                icon: const Icon(Icons.close, size: 20),
                              )
                            else
                              IconButton(
                                tooltip: '粘贴',
                                onPressed: _pasteFromClipboard,
                                icon: const Icon(Icons.content_paste_outlined, size: 21),
                              ),
                            PopupMenuButton<String>(
                              tooltip: '设置与来源管理',
                              icon: const Icon(Icons.settings_outlined),
                              onSelected: (value) {
                                switch (value) {
                                  case 'manage': _manage(); break;
                                  case 'contacts': _requestLocalPermission(LocalItemKind.contact); break;
                                  case 'calendar': _requestLocalPermission(LocalItemKind.calendar); break;
                                  case 'accessibility':
                                    Navigator.of(context).push(MaterialPageRoute<void>(
                                      builder: (_) => const AccessibilitySettingsPage()));
                                    break;
                                  case 'export': _exportRules(); break;
                                  case 'import': _importRules(); break;
                                  case 'reset': _resetDefaults(); break;
                                }
                              },
                              itemBuilder: (_) => const [
                                PopupMenuItem(value: 'manage', child: Text('搜索来源 · 编辑与排序')),
                                PopupMenuDivider(),
                                PopupMenuItem(value: 'contacts', child: Text('授权搜索联系人')),
                                PopupMenuItem(value: 'calendar', child: Text('授权搜索日历')),
                                PopupMenuItem(value: 'accessibility', child: Text('无障碍授权')),
                                PopupMenuDivider(),
                                PopupMenuItem(value: 'export', child: Text('复制规则 JSON')),
                                PopupMenuItem(value: 'import', child: Text('导入规则 JSON')),
                                PopupMenuItem(value: 'reset', child: Text('恢复样例规则')),
                              ],
                            ),
                            const SizedBox(width: 4),
                          ]),
                        ),
                      ),
                      const SizedBox(height: 8),
                      Expanded(
                        child: _controller.text.trim().isEmpty
                          ? const SizedBox.shrink()
                          : LocalResultsPanel(
                              response: _localResponse,
                              loading: _localBusy,
                              error: _localError,
                              onOpen: _openLocalResult,
                              onRequest: _requestLocalPermission,
                            ),
                      ),
                      KeyboardDock(
                        availableHeight: constraints.maxHeight,
                        unobscuredHeight: _unobscuredBodyHeight,
                        reservedTopHeight: 82,
                        dockHeight: 84,
                        child: GlassSurface(
                          radius: 24,
                          blur: 18,
                          padding: const EdgeInsets.symmetric(
                            horizontal: 7, vertical: 8),
                          child: SizedBox(
                            height: 68,
                            child: enabled.isEmpty
                              ? const Center(child: Text('请在设置中启用搜索来源'))
                              : ListView.separated(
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
                                      disabled: _busy,
                                      onTap: () => _execute(rule),
                                    );
                                  },
                                ),
                          ),
                        ),
                      ),
                    ],
                  ),
                );
              }),
      ),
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
