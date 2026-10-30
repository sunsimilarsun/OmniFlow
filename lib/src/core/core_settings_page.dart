import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../modules/module_center_page.dart';
import '../pages/search_configuration_surface.dart';
import '../pages/system_permissions_page.dart';
import '../services/route_repository.dart';

/// Lightweight Core control surface. Native Router remains a separate,
/// on-demand Activity; this page does not import AI/Todo/Media/RSS/Home/Notes.
class CoreSettingsPage extends StatefulWidget {
  const CoreSettingsPage({
    super.key,
    this.repository,
    this.routerChannel = const MethodChannel('dev.omniflow/router'),
  });

  final RuleStore? repository;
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
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('无法启动搜索入口：' + error.code)));
    } on MissingPluginException {
      if (!mounted) return;
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(const SnackBar(content: Text('当前版本未接入原生搜索入口')));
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
              builder: (_) => SearchConfigurationSurface(
                repository: widget.repository ?? RouteRepository(),
              ),
            ),
          ),
          icon: const Icon(Icons.tune),
          label: const Text('搜索来源与规则'),
        ),
        const SizedBox(height: 12),
        OutlinedButton.icon(
          onPressed: () => Navigator.of(context).push<void>(
            MaterialPageRoute<void>(
              builder: (_) => const SystemPermissionsPage(),
            ),
          ),
          icon: const Icon(Icons.security_outlined),
          label: const Text('权限与系统交互'),
        ),
        const SizedBox(height: 12),
        OutlinedButton.icon(
          onPressed: () => Navigator.of(context).push<void>(
            MaterialPageRoute<void>(builder: (_) => const ModuleCenterPage()),
          ),
          icon: const Icon(Icons.extension_outlined),
          label: const Text('模块中心'),
        ),
        const SizedBox(height: 16),
        const Text('管理搜索配置、系统权限和按需安装的功能模块。', textAlign: TextAlign.center),
      ],
    ),
  );
}
