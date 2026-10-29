import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../services/local_search.dart';
import 'accessibility_settings_page.dart';

/// Permission operations are opt-in and live one level below main Settings.
class SystemPermissionsPage extends StatefulWidget {
  const SystemPermissionsPage({super.key});

  @override
  State<SystemPermissionsPage> createState() => _SystemPermissionsPageState();
}

class _SystemPermissionsPageState extends State<SystemPermissionsPage> {
  bool _busy = false;

  void _message(String text) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));
  }

  Future<void> _requestPermission(LocalItemKind kind) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      final granted = await const LocalSearchService().requestPermission(kind);
      _message(granted ? '授权成功' : '未获得授权，搜索功能仍可正常使用');
    } on PlatformException catch (error) {
      _message('系统授权失败：${error.message ?? error.code}');
    } catch (error) {
      _message('系统授权失败：$error');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('权限与系统交互')),
    body: ListView(
      children: [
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
        const ListTile(
          leading: Icon(Icons.touch_app_outlined),
          title: Text('应用快捷方式'),
          subtitle: Text(
            '可搜索自己配置的应用入口。Android 系统快捷方式仅在系统允许当前应用访问时显示；不需要为普通应用搜索开启无障碍。',
          ),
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
      ],
    ),
  );
}
