import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../models/route_rule.dart';
import '../services/route_repository.dart';
import '../services/android_router.dart';
import '../services/search_ui_preferences.dart';
import 'rule_manager_page.dart';
import 'system_permissions_page.dart';
import '../modules/module_center_page.dart';
import 'search_icon_picker.dart';

/// Configuration only, NOT a Flutter Router. Existing rules stay in RuleStore.
class SearchConfigurationSurface extends StatefulWidget {
  const SearchConfigurationSurface({
    super.key,
    required this.repository,
    this.settingsBuilder,
  });
  final RuleStore repository;
  final WidgetBuilder? settingsBuilder;
  @override
  State<SearchConfigurationSurface> createState() =>
      _SearchConfigurationSurfaceState();
}

class _SearchConfigurationSurfaceState extends State<SearchConfigurationSurface>
    with WidgetsBindingObserver {
  List<RouteRule> _rules = [];
  bool _loading = true, _busy = false, _autoKeyboard = true;
  String? _error;
  int _tab = 0;
  final _appearance = SearchAppearance.instance;
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed &&
        mounted &&
        ModalRoute.of(context)?.isCurrent == true) {
      invalidateSearchIconPreviews();
      _load();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  void _message(String text) {
    if (mounted)
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));
  }

  Future<void> _load() async {
    try {
      final rules = await widget.repository.load();
      await _appearance.load();
      final auto = await AndroidRouter().getRouterAutoKeyboard();
      if (mounted)
        setState(() {
          _rules = rules;
          _autoKeyboard = auto;
          _loading = false;
          _error = null;
        });
    } catch (_) {
      if (mounted)
        setState(() {
          _loading = false;
          _error = '配置读取失败；不会覆盖既有规则。';
        });
    }
  }

  Future<void> _save(
    SearchUiPreferences Function(SearchUiPreferences) change,
  ) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await _appearance.update(change);
      if (mounted) setState(() {});
    } catch (_) {
      _message('配置保存未确认，请重新读取后核对。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _manage() async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await Navigator.of(context).push(
        MaterialPageRoute<void>(
          builder: (_) => RuleManagerPage(
            initialRules: _rules,
            repository: widget.repository,
          ),
        ),
      );
      if (mounted) await _load();
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _toggle(RouteRule rule, bool enabled) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await widget.repository.save(
        _rules
            .map((r) => r.id == rule.id ? r.copyWith(enabled: enabled) : r)
            .toList(),
      );
      if (mounted) await _load();
    } catch (_) {
      _message('入口保存失败，原配置未重置。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _move(RouteRule rule, int direction) async {
    if (_busy) return;
    final next = List<RouteRule>.of(_rules);
    final at = next.indexWhere((r) => r.id == rule.id), target = at + direction;
    if (at < 0 || target < 0 || target >= next.length) return;
    next.insert(target, next.removeAt(at));
    setState(() => _busy = true);
    try {
      await widget.repository.save(next);
      if (mounted) await _load();
    } catch (_) {
      _message('排序保存失败。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _icon(RouteRule rule) async {
    final choice = await showSearchIconPicker(
      context,
      rule: rule,
      selected: _appearance.value.sourceIcons[rule.id] ?? rule.iconKey,
    );
    if (choice != null && mounted) {
      await _save(
        (p) => p.copyWith(sourceIcons: {...p.sourceIcons, rule.id: choice}),
      );
    }
  }

  void _back() {
    final navigator = Navigator.of(context);
    if (navigator.canPop())
      navigator.pop();
    else
      SystemNavigator.pop();
  }

  Widget _card(Widget child) => Card(
    elevation: 0,
    shape: RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(18),
      side: BorderSide(color: Theme.of(context).colorScheme.outlineVariant),
    ),
    child: child,
  );
  @override
  Widget build(BuildContext context) {
    final prefs = _appearance.value;
    final apps = _rules
        .where((r) => r.actionType == RouteActionType.activity)
        .toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('快捷搜索设置'),
        leading: BackButton(onPressed: _back),
      ),
      body: SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: Row(
                children: [
                  ChoiceChip(
                    label: const Text('来源与图标'),
                    selected: _tab == 0,
                    onSelected: (_) => setState(() => _tab = 0),
                  ),
                  const SizedBox(width: 8),
                  ChoiceChip(
                    label: const Text('应用入口'),
                    selected: _tab == 1,
                    onSelected: (_) => setState(() => _tab = 1),
                  ),
                ],
              ),
            ),
            Expanded(
              child: _loading
                  ? const Center(child: CircularProgressIndicator())
                  : ListView(
                      padding: const EdgeInsets.all(16),
                      children: [
                        if (_error != null)
                          _card(
                            Padding(
                              padding: const EdgeInsets.all(16),
                              child: Column(
                                children: [
                                  Text(_error!),
                                  TextButton(
                                    onPressed: _load,
                                    child: const Text('重新读取'),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        if (_error == null && _tab == 0) ...[
                          Text(
                            '默认搜索来源',
                            style: Theme.of(context).textTheme.titleMedium,
                          ),
                          if (prefs.defaultRuleId != null &&
                              !_rules.any(
                                (r) => r.id == prefs.defaultRuleId && r.enabled,
                              ))
                            const Padding(
                              padding: EdgeInsets.all(12),
                              child: Text('原默认来源已停用或不可用，请手动选择；不会自动切换目标。'),
                            ),
                          _card(
                            Column(
                              children: _rules
                                  .where((r) => r.enabled)
                                  .map(
                                    (rule) => ListTile(
                                      leading: IconButton(
                                        tooltip: '更改 ${rule.name} 图标',
                                        onPressed: _busy
                                            ? null
                                            : () => _icon(rule),
                                        icon: SearchIconPreview(
                                          value:
                                              prefs.sourceIcons[rule.id] ??
                                              rule.iconKey,
                                          rule: rule,
                                        ),
                                      ),
                                      title: Text(rule.name),
                                      subtitle: Text(
                                        rule.id == prefs.defaultRuleId
                                            ? '默认来源'
                                            : rule.packageName ?? '按现有路由规则打开',
                                      ),
                                      trailing: Icon(
                                        rule.id == prefs.defaultRuleId
                                            ? Icons.check_circle_outline
                                            : Icons.radio_button_unchecked,
                                      ),
                                      onTap: _busy
                                          ? null
                                          : () => _save(
                                              (p) => p.copyWith(
                                                defaultRuleId: rule.id,
                                              ),
                                            ),
                                    ),
                                  )
                                  .toList(),
                            ),
                          ),
                          const Padding(
                            padding: EdgeInsets.all(12),
                            child: Text(
                              '临时切换只影响本次搜索。URL、指定应用、排序和 JSON 沿用现有来源管理。',
                            ),
                          ),
                          _card(
                            ListTile(
                              leading: const Icon(Icons.tune),
                              title: const Text('编辑来源、URL 与规则备份'),
                              trailing: const Icon(Icons.chevron_right),
                              onTap: _busy ? null : _manage,
                            ),
                          ),
                          const SizedBox(height: 12),
                          Text(
                            '本机搜索范围',
                            style: Theme.of(context).textTheme.titleMedium,
                          ),
                          _card(
                            Column(
                              children: [
                                SwitchListTile(
                                  title: const Text('应用、快捷方式与系统设置'),
                                  subtitle: const Text(
                                    '按名称或拼音搜索；系统快捷方式取决于 Android 访问权限',
                                  ),
                                  value: prefs.apps,
                                  onChanged: _busy
                                      ? null
                                      : (v) =>
                                            _save((p) => p.copyWith(apps: v)),
                                ),
                                SwitchListTile(
                                  title: const Text('联系人'),
                                  subtitle: const Text('仍需 Android 授权；关闭后不查询'),
                                  value: prefs.contacts,
                                  onChanged: _busy
                                      ? null
                                      : (v) => _save(
                                          (p) => p.copyWith(contacts: v),
                                        ),
                                ),
                                SwitchListTile(
                                  title: const Text('日程'),
                                  subtitle: const Text('仍需 Android 授权；关闭后不查询'),
                                  value: prefs.calendar,
                                  onChanged: _busy
                                      ? null
                                      : (v) => _save(
                                          (p) => p.copyWith(calendar: v),
                                        ),
                                ),
                                const ListTile(
                                  title: Text('新文件笔记'),
                                  subtitle: Text(
                                    '请在“备忘录”页面搜索；旧 Room 内容及迁移入口已退出 Router 搜索。',
                                  ),
                                ),
                                SwitchListTile(
                                  title: const Text('待办事项'),
                                  subtitle: const Text('按需检索本机待办标题；拼音只匹配有限候选'),
                                  value: prefs.todos,
                                  onChanged: _busy
                                      ? null
                                      : (v) =>
                                            _save((p) => p.copyWith(todos: v)),
                                ),
                                const ListTile(
                                  leading: Icon(Icons.calculate_outlined),
                                  title: Text('即时计算'),
                                  subtitle: Text('输入算式即可得到结果；本机计算，可点击复制。'),
                                ),
                                ListTile(
                                  title: const Text('权限与系统交互'),
                                  onTap: () => Navigator.of(context).push(
                                    MaterialPageRoute<void>(
                                      builder: (_) =>
                                          const SystemPermissionsPage(),
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          _card(
                            SwitchListTile(
                              title: const Text('自动显示输入法'),
                              subtitle: const Text('来源栏紧贴系统输入法上方'),
                              value: _autoKeyboard,
                              onChanged: _busy
                                  ? null
                                  : (v) async {
                                      setState(() => _busy = true);
                                      try {
                                        await AndroidRouter()
                                            .setRouterAutoKeyboard(v);
                                        if (mounted)
                                          setState(() => _autoKeyboard = v);
                                      } catch (_) {
                                        _message('保存失败');
                                      } finally {
                                        if (mounted)
                                          setState(() => _busy = false);
                                      }
                                    },
                            ),
                          ),
                          const AppearancePreference(),
                          ListTile(
                            title: Text(
                              widget.settingsBuilder == null ? '模块中心' : '全部设置',
                            ),
                            leading: const Icon(Icons.settings_outlined),
                            onTap: () => Navigator.of(context).push(
                              MaterialPageRoute<void>(
                                builder:
                                    widget.settingsBuilder ??
                                    ((_) => const ModuleCenterPage()),
                              ),
                            ),
                          ),
                        ],
                        if (_error == null && _tab == 1) ...[
                          const Text(
                            '这里只显示已配置的明确 Activity 入口；不预填未经验证的微信扫码或付款地址。',
                          ),
                          const SizedBox(height: 12),
                          if (apps.isEmpty)
                            _card(
                              const Padding(
                                padding: EdgeInsets.all(20),
                                child: Text('尚无应用入口。可在来源管理中选择目标应用与 Activity。'),
                              ),
                            ),
                          ...apps.map(
                            (rule) => _card(
                              Column(
                                children: [
                                  ListTile(
                                    title: Text(rule.name),
                                    subtitle: Text(rule.packageName ?? ''),
                                  ),
                                  Row(
                                    mainAxisAlignment: MainAxisAlignment.end,
                                    children: [
                                      IconButton(
                                        tooltip: '上移',
                                        onPressed: _busy
                                            ? null
                                            : () => _move(rule, -1),
                                        icon: const Icon(Icons.arrow_upward),
                                      ),
                                      IconButton(
                                        tooltip: '下移',
                                        onPressed: _busy
                                            ? null
                                            : () => _move(rule, 1),
                                        icon: const Icon(Icons.arrow_downward),
                                      ),
                                      Switch(
                                        value: rule.enabled,
                                        onChanged: _busy
                                            ? null
                                            : (v) => _toggle(rule, v),
                                      ),
                                    ],
                                  ),
                                ],
                              ),
                            ),
                          ),
                          FilledButton.icon(
                            onPressed: _busy ? null : _manage,
                            icon: const Icon(Icons.add),
                            label: const Text('管理应用入口'),
                          ),
                        ],
                      ],
                    ),
            ),
          ],
        ),
      ),
    );
  }
}
