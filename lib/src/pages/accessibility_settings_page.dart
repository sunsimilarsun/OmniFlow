import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/android_router.dart';

class AccessibilitySettingsPage extends StatefulWidget {
  const AccessibilitySettingsPage({super.key});
  @override
  State<AccessibilitySettingsPage> createState() => _AccessibilitySettingsPageState();
}

class _AccessibilitySettingsPageState extends State<AccessibilitySettingsPage>
    with WidgetsBindingObserver {
  final AndroidRouter _router = AndroidRouter();
  AndroidAccessibilityStatus? _status;
  String? _error;
  bool _loading = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }
  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    if (_loading) return;
    setState(() => _loading = true);
    try {
      final result = await _router.getAccessibilityServiceStatus();
      if (mounted) setState(() { _status = result; _error = null; });
    } on PlatformException catch (e) {
      if (mounted) setState(() => _error = '${e.code}：${e.message ?? '系统查询失败'}');
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }
  Future<void> _openSettings() async {
    try {
      await _router.openAccessibilitySettings();
    } on PlatformException catch (e) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('无法打开系统设置：${e.message ?? e.code}')),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final status = _status;
    final registered = status?.registered ?? false;
    final enabled = status?.enabled ?? false;
    return Scaffold(
      appBar: AppBar(title: const Text('系统交互 · 无障碍授权')),
      body: SafeArea(child: ListView(padding: const EdgeInsets.all(20), children: [
        Card(child: Padding(padding: const EdgeInsets.all(18), child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('OmniFlow 无障碍服务', style: Theme.of(context).textTheme.titleLarge),
            const SizedBox(height: 12),
            if (_loading && status == null)
              const LinearProgressIndicator()
            else if (_error != null)
              Text('状态读取失败：$_error',
                style: TextStyle(color: Theme.of(context).colorScheme.error))
            else
              Row(children: [
                Icon(enabled ? Icons.check_circle : Icons.info_outline,
                  color: enabled ? Colors.green : Theme.of(context).colorScheme.secondary),
                const SizedBox(width: 10),
                Expanded(child: Text(!registered ? '服务未注册：请安装 v0.2.1 或更高版本 APK'
                  : enabled ? '服务已由用户启用' : '服务已注册，尚未授权')),
              ]),
            const SizedBox(height: 12),
            const Text('此版本只注册服务并检测授权状态。不读取屏幕、不记录页面事件、不点击、滚动或执行 AI 操作。'),
            const SizedBox(height: 16),
            FilledButton.icon(
              onPressed: registered ? _openSettings : null,
              icon: const Icon(Icons.settings_accessibility),
              label: const Text('前往 Android 无障碍设置'),
            ),
            TextButton.icon(
              onPressed: _loading ? null : _refresh,
              icon: const Icon(Icons.refresh),
              label: const Text('刷新授权状态'),
            ),
          ],
        ))),
        const SizedBox(height: 12),
        const Text('进入系统无障碍设置，找到“已下载的应用”或“已安装的服务”，选择“OmniFlow 无障碍服务”，由你手动开启。'),
        const SizedBox(height: 12),
        const Text('部分 Android 13+ 设备对侧载 APK 有“受限制的设置”保护；仅在确认安装包可信时，按系统提示处理。'),
        const SizedBox(height: 12),
        const Text('不授权也不影响 OmniFlow 的搜索或 URL 跳转功能。'),
      ])),
    );
  }
}
