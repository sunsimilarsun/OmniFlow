import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/route_rule.dart';
import '../services/android_router.dart';
import '../services/route_repository.dart';
import 'system_permissions_page.dart';
import 'info_cards_page.dart';
import '../widgets/mail_retirement_status.dart';
import 'rule_manager_page.dart';
import 'search_configuration_surface.dart';
import '../services/search_ui_preferences.dart';
import 'ai_chat_page.dart';
import '../todos/todos_page.dart';
import '../content/content_library_page.dart';
import '../content/primary_markdown_notes_page.dart';
import '../security/ai_credential_adapter.dart';

/// Flutter is a settings/workspace host only. Android's native
/// RouterEntryActivity is the sole search and routing UI.
class RouterSettingsPage extends StatefulWidget {
  const RouterSettingsPage({super.key, this.repository, this.searchOnly = false});

  /// A focused configuration view, not a second Router or a second rule store.
  final bool searchOnly;

  /// Injected for widget tests; production uses the existing DataStore writer.
  final RuleStore? repository;

  @override
  State<RouterSettingsPage> createState() => _RouterSettingsPageState();
}

class _RouterSettingsPageState extends State<RouterSettingsPage> {
  late final RuleStore _repository;
  List<RouteRule>? _rules;
  String? _loadError;
  bool _autoShowKeyboard = true;
  bool _savingKeyboard = false;
  bool _managingRules = false;

  @override
  void initState() {
    super.initState();
    _repository = widget.repository ?? RouteRepository();
    if (widget.searchOnly) return; // The focused configuration owns its own loading.
    _reload();
    _loadKeyboardSetting();
  }

  Future<void> _loadKeyboardSetting() async {
    try {
      final enabled = await AndroidRouter().getRouterAutoKeyboard();
      if (mounted) setState(() => _autoShowKeyboard = enabled);
    } catch (_) {
      // An unavailable older host leaves the default on; it does not block settings.
    }
  }

  Future<void> _setAutoShowKeyboard(bool value) async {
    if (_savingKeyboard) return;
    final previous = _autoShowKeyboard;
    setState(() {
      _autoShowKeyboard = value;
      _savingKeyboard = true;
    });
    try {
      await AndroidRouter().setRouterAutoKeyboard(value);
    } catch (error) {
      if (mounted) {
        setState(() => _autoShowKeyboard = previous);
        _message('保存键盘设置失败：$error');
      }
    } finally {
      if (mounted) setState(() => _savingKeyboard = false);
    }
  }

  Future<void> _reload() async {
    try {
      final rules = await _repository.load();
      if (!mounted) return;
      setState(() {
        _rules = rules;
        _loadError = null;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _rules = null;
        _loadError = error.toString();
      });
    }
  }

  void _message(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(message)),
    );
  }

  Future<void> _manageRules() async {
    final rules = _rules;
    if (rules == null || _managingRules) return;
    setState(() => _managingRules = true);
    try {
      await Navigator.of(context).push<List<RouteRule>>(
        MaterialPageRoute(
          builder: (_) => RuleManagerPage(initialRules: rules, repository: _repository),
        ),
      );
      if (mounted) await _reload();
    } finally {
      if (mounted) setState(() => _managingRules = false);
    }
  }

  Future<void> _openHomePreview() async {
    try {
      await AndroidRouter().openHomePreview();
    } on PlatformException catch (error) {
      _message('无法预览桌面：${error.message ?? error.code}');
    } catch (error) {
      _message('无法预览桌面：$error');
    }
  }

  Future<void> _openBrowser() async {
    try {
      await AndroidRouter().openNativeBrowser();
    } on PlatformException catch (error) {
      _message('无法打开浏览器：${error.message ?? error.code}');
    } catch (error) {
      _message('无法打开浏览器：$error');
    }
  }

  @override
  Widget build(BuildContext context) {
    if (widget.searchOnly) return SearchConfigurationSurface(repository: _repository);
    final rules = _rules;
    final enabled = rules?.where((rule) => rule.enabled).length ?? 0;
    return Scaffold(
      appBar: AppBar(
        title: Text(widget.searchOnly ? '搜索配置' : 'OmniFlow 设置'),
        leading: widget.searchOnly ? BackButton(onPressed: () {
          final navigator = Navigator.of(context);
          if (navigator.canPop()) {
            navigator.pop();
          } else {
            // Return to the still-alive native Router, preserving its input.
            SystemNavigator.pop();
          }
        }) : null,
      ),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.symmetric(vertical: 8),
          children: [
            if (_loadError != null)
              Padding(
                padding: const EdgeInsets.all(16),
                child: Card(
                  child: Padding(
                    padding: const EdgeInsets.all(16),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text('读取本地搜索规则失败'),
                        const SizedBox(height: 6),
                        Text(_loadError!),
                        const SizedBox(height: 6),
                        const Text('不会自动覆盖原有规则。'),
                        TextButton(
                          onPressed: _reload,
                          child: const Text('重新读取'),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            if (!widget.searchOnly) ...[
            const _SectionHeader('可选桌面（测试功能）'),
            ListTile(
              leading: const Icon(Icons.home_outlined),
              title: const Text('预览 OmniFlow Home'),
              subtitle: const Text('查看应用、页面和 Widgets；不自动更改默认桌面'),
              trailing: const Icon(Icons.open_in_new),
              onTap: _openHomePreview,
            ),
            const Divider(height: 28),
            ],
            const AppearancePreference(),
            ListTile(
              leading: const Icon(Icons.manage_search),
              title: const Text('快捷搜索设置'),
              subtitle: const Text('默认来源、图标、搜索范围与应用入口'),
              onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                builder: (_) => RouterSettingsPage(searchOnly: true, repository: _repository),
              )),
            ),
            const _SectionHeader('搜索规则'),
            ListTile(
              leading: const Icon(Icons.manage_search),
              title: const Text('搜索来源 · 编辑与排序'),
              subtitle: Text(
                rules == null
                    ? '正在读取原有规则或等待修复'
                    : '共 ${rules.length} 条 · 已启用 $enabled 条',
              ),
              trailing: const Icon(Icons.chevron_right),
              enabled: rules != null && !_managingRules,
              onTap: _manageRules,
            ),
            SwitchListTile.adaptive(
              secondary: const Icon(Icons.keyboard_outlined),
              title: const Text('打开搜索时自动唤起输入法'),
              subtitle: const Text('只影响搜索入口，不改变桌面或浏览器的键盘行为'),
              value: _autoShowKeyboard,
              onChanged: _savingKeyboard ? null : _setAutoShowKeyboard,
            ),
            const Divider(height: 28),
            if (!widget.searchOnly) ...[
            const _SectionHeader('待办与提醒'),
            ListTile(
              leading: const Icon(Icons.task_alt_outlined),
              title: const Text('待办与提醒'),
              subtitle: const Text('今天、逾期、清单、子任务、重复事项及本机提醒'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                builder: (_) => const TodosPage(),
              )),
            ),
            const Divider(height: 28),
            const _SectionHeader('内容库'),
            ListTile(
              leading: const Icon(Icons.collections_bookmark_outlined),
              title: const Text('我的内容库'),
              subtitle: const Text('笔记、稍后阅读、收藏、标签与标题搜索'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                builder: (_) => const ContentLibraryPage(),
              )),
            ),
            ListTile(
              leading: const Icon(Icons.edit_note_outlined),
              title: const Text('备忘录'),
              subtitle: const Text('新建 Markdown 文件笔记、正文搜索与归档'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                builder: (_) => const PrimaryMarkdownNotesPage(),
              )),
            ),
            const Divider(height: 28),
            const _SectionHeader('RSS 与信息面板'),
            ListTile(
              leading: const Icon(Icons.rss_feed),
              title: const Text('RSS 订阅与信息卡片'),
              subtitle: const Text('RSS/Atom、热榜、套餐余量和本地文字'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => const InfoCardsPage(),
                ),
              ),
            ),
            const Divider(height: 28),
            const _SectionHeader('浏览器'),
            ListTile(
              leading: const Icon(Icons.language_outlined),
              title: const Text('打开内置浏览器'),
              subtitle: const Text('独立网页工作空间 · 地址栏、标签与浏览历史'),
              trailing: const Icon(Icons.open_in_new),
              onTap: _openBrowser,
            ),
            const Divider(height: 28),
            const _SectionHeader('AI 助手'),
            ListTile(
              leading: const Icon(Icons.smart_toy_outlined),
              title: const Text('AI API 聊天'),
              subtitle: const Text('自定义 Chat Completions API、流式回复与历史记录'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                builder: (_) => AiChatPage(
                  credentialStore: SecureAiCredentialAdapter(),
                ),
              )),
            ),
            const Divider(height: 28),
            const _SectionHeader('高级设置'),
            const MailRetirementStatus(),
            ListTile(
              leading: const Icon(Icons.admin_panel_settings_outlined),
              title: const Text('权限与系统交互'),
              subtitle: const Text('联系人、日历与无障碍服务'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => const SystemPermissionsPage(),
                ),
              ),
            ),
            ],
            if (widget.searchOnly) ...[
              const Padding(
                padding: EdgeInsets.symmetric(horizontal: 20, vertical: 12),
                child: Text('来源的 URL、指定应用、排序和 JSON 备份均在来源管理中设置。'
                    '指定目标无法处理时只报错，不自动切换其他应用。'),
              ),
              ListTile(
                leading: const Icon(Icons.settings_outlined),
                title: const Text('全部设置'),
                trailing: const Icon(Icons.chevron_right),
                onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                  builder: (_) => RouterSettingsPage(repository: _repository),
                )),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _SectionHeader extends StatelessWidget {
  const _SectionHeader(this.title);
  final String title;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.fromLTRB(20, 12, 20, 6),
    child: Text(title, style: Theme.of(context).textTheme.titleMedium),
  );
}
