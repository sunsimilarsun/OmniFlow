import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../modules/module_center_page.dart';

/// Lightweight Core control surface. Native Router remains a separate,
/// on-demand Activity; this page does not import AI/Todo/Media/RSS/Home/Notes.
class CoreSettingsPage extends StatefulWidget {
  const CoreSettingsPage({super.key, this.routerChannel =
      const MethodChannel('dev.omniflow/router')});

  final MethodChannel routerChannel;

  @override
  State<CoreSettingsPage> createState() => _CoreSettingsPageState();
}

class _CoreSettingsPageState extends State<CoreSettingsPage> {
  bool _opening = false;

  Future<void> _openRouter() async {
    if (_opening) return;
    setState(() => _opening = true);
    try {
      await widget.routerChannel.invokeMethod<void>('openNativeRouter');
    } on PlatformException catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('无法启动搜索入口：' + error.code)),
      );
    } on MissingPluginException {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('当前版本未接入原生搜索入口')),
      );
    } finally {
      if (mounted) setState(() => _opening = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('OmniFlow Core')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const ListTile(
          leading: Icon(Icons.hub_outlined),
          title: Text('核心服务'),
          subtitle: Text('搜索、路由、模块中心、基础设置'),
        ),
        const SizedBox(height: 12),
        FilledButton.icon(
          onPressed: _opening ? null : _openRouter,
          icon: const Icon(Icons.search),
          label: const Text('打开快速搜索'),
        ),
        const SizedBox(height: 12),
        OutlinedButton.icon(
          onPressed: () => Navigator.of(context).push<void>(
            MaterialPageRoute<void>(
              builder: (_) => const ModuleCenterPage(),
            ),
          ),
          icon: const Icon(Icons.extension_outlined),
          label: const Text('模块中心'),
        ),
        const SizedBox(height: 16),
        const Text(
          '这是用于验证 Core-only 构建的最小工作区。'
          '尚未安装的功能模块不会在此版本中运行。',
          textAlign: TextAlign.center,
        ),
      ],
    ),
  );
}
