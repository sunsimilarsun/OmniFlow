import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/route_rule.dart';
import '../services/android_router.dart';
import '../services/local_search.dart';
import '../services/route_repository.dart';
import 'accessibility_settings_page.dart';
import 'info_cards_page.dart';
import 'mail_accounts_page.dart';
import 'rule_manager_page.dart';

/// Flutter is a settings/workspace host only. Android's native
/// RouterEntryActivity is the sole search and routing UI.
class RouterSettingsPage extends StatefulWidget {
  const RouterSettingsPage({super.key, this.repository});

  /// Injected for widget tests; production uses the existing DataStore writer.
  final RuleStore? repository;

  @override
  State<RouterSettingsPage> createState() => _RouterSettingsPageState();
}

class _RouterSettingsPageState extends State<RouterSettingsPage> {
  late final RuleStore _repository;
  List<RouteRule>? _rules;
  String? _loadError;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _repository = widget.repository ?? RouteRepository();
    _reload();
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
    if (_busy || rules == null) return;
    await Navigator.of(context).push<List<RouteRule>>(
      MaterialPageRoute(
        builder: (_) => RuleManagerPage(initialRules: rules, repository: _repository),
      ),
    );
    if (mounted) await _reload();
  }

  Future<void> _exportRules() async {
    if (_busy) return;
    try {
      // Read again to export exactly what the shared repository holds.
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
      final text = clipboard?.text;
      if (text != null && text.trim().startsWith('{')) {
        field.text = text;
      }
    } catch (_) {
      // Clipboard access is optional; the user can paste manually.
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
      await _repository.save(imported);
      await _reload();
      _message('已导入 ${imported.length} 条规则');
    } catch (error) {
      _message('保存失败：$error');
      await _reload();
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
      await _repository.save(List<RouteRule>.of(defaultRules));
      await _reload();
      _message('已恢复样例规则');
    } catch (error) {
      _message('重置失败：$error');
      await _reload();
    } finally {
      if (mounted) setState(() => _busy = false);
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

  Future<void> _mailAction({required bool compose}) async {
    try {
      if (compose) {
        await AndroidRouter().composeEmail();
      } else {
        await AndroidRouter().openEmailInbox();
      }
    } on PlatformException catch (error) {
      _message(error.message ?? '没有可用的邮件客户端');
    } catch (_) {
      _message('无法调用系统邮件客户端');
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

  Future<void> _requestPermission(LocalItemKind kind) async {
    if (_busy) return;
    try {
      final granted = await const LocalSearchService().requestPermission(kind);
      _message(granted ? '授权成功' : '未获得授权，搜索功能仍可正常使用');
    } on PlatformException catch (error) {
      _message('系统授权失败：${error.message ?? error.code}');
    } catch (error) {
      _message('系统授权失败：$error');
    }
  }

  @override
  Widget build(BuildContext context) {
    final rules = _rules;
    final enabled = rules?.where((rule) => rule.enabled).length ?? 0;
    return Scaffold(
      appBar: AppBar(title: const Text('OmniFlow 设置')),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.symmetric(vertical: 8),
          children: [
            if (_busy) const LinearProgressIndicator(),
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
            const _SectionHeader('可选桌面（测试功能）'),
            ListTile(
              leading: const Icon(Icons.home_outlined),
              title: const Text('预览 OmniFlow Home'),
              subtitle: const Text('查看应用、页面和 Widgets；不自动更改默认桌面'),
              trailing: const Icon(Icons.open_in_new),
              onTap: _openHomePreview,
            ),
            const Divider(height: 28),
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
              enabled: !_busy && rules != null,
              onTap: _manageRules,
            ),
            ListTile(
              leading: const Icon(Icons.copy_all_outlined),
              title: const Text('复制规则 JSON'),
              subtitle: const Text('备份现有来源和指定 App 配置'),
              enabled: !_busy,
              onTap: _exportRules,
            ),
            ListTile(
              leading: const Icon(Icons.file_open_outlined),
              title: const Text('导入规则 JSON'),
              subtitle: const Text('先校验再确认覆盖，不执行导入规则'),
              enabled: !_busy,
              onTap: _importRules,
            ),
            ListTile(
              leading: const Icon(Icons.restore),
              title: const Text('恢复样例规则'),
              subtitle: const Text('需要二次确认；不会自动清除错误配置'),
              enabled: !_busy,
              onTap: _resetRules,
            ),
            const Divider(height: 28),
            const _SectionHeader('邮件'),
            ListTile(
              leading: const Icon(Icons.inbox_outlined),
              title: const Text('Gmail / Outlook 只读账户'),
              subtitle: const Text('主动 OAuth 授权后读取标题、发件人与未读数'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => const MailAccountsPage(),
                ),
              ),
            ),
            ListTile(
              leading: const Icon(Icons.mail_outline),
              title: const Text('打开邮件客户端'),
              subtitle: const Text('通过系统邮件应用读取收件箱，不同步账户数据'),
              onTap: () => _mailAction(compose: false),
            ),
            ListTile(
              leading: const Icon(Icons.edit_outlined),
              title: const Text('撰写邮件'),
              subtitle: const Text('交给已安装的邮件应用发送，不自动发送'),
              onTap: () => _mailAction(compose: true),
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
            const _SectionHeader('系统交互与权限'),
            ListTile(
              leading: const Icon(Icons.contacts_outlined),
              title: const Text('授权搜索联系人'),
              subtitle: const Text('仅在主动授权后读取匹配结果'),
              enabled: !_busy,
              onTap: () => _requestPermission(LocalItemKind.contact),
            ),
            ListTile(
              leading: const Icon(Icons.calendar_month_outlined),
              title: const Text('授权搜索日历'),
              subtitle: const Text('仅在主动授权后读取匹配结果'),
              enabled: !_busy,
              onTap: () => _requestPermission(LocalItemKind.calendar),
            ),
            ListTile(
              leading: const Icon(Icons.accessibility_new_outlined),
              title: const Text('无障碍服务'),
              subtitle: const Text('查看状态与打开 Android 系统授权界面'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => const AccessibilitySettingsPage(),
                ),
              ),
            ),
            const Divider(height: 28),
            const Padding(
              padding: EdgeInsets.symmetric(horizontal: 20, vertical: 8),
              child: Text(
                '搜索和路由只在原生 Kotlin 窗口中进行。'
                '此页面仅负责管理配置，不再提供第二套搜索入口。',
              ),
            ),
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
