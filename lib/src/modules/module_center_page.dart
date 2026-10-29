import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// Android PackageManager and the signed base profile own module presence.
/// Dart never installs APKs or downloads executable code.
class ModuleState {
  const ModuleState({
    required this.id,
    required this.title,
    required this.summary,
    required this.enabled,
    required this.installed,
    required this.canDisable,
    required this.delivery,
  });

  final String id;
  final String title;
  final String summary;
  final bool enabled;
  final bool installed;
  final bool canDisable;
  final String delivery;

  factory ModuleState.fromWire(Map<dynamic, dynamic> value) {
    final id = value['id'];
    final title = value['title'];
    final summary = value['summary'];
    if (id is! String ||
        id.isEmpty ||
        title is! String ||
        summary is! String ||
        value['enabled'] is! bool ||
        value['installed'] is! bool ||
        value['canDisable'] is! bool ||
        (value['delivery'] != 'built_in' &&
            value['delivery'] != 'not_installed' &&
            value['delivery'] != 'dynamic_split') ||
        (value['installed'] == true) ==
            (value['delivery'] == 'not_installed')) {
      throw const FormatException('Invalid module descriptor from Android');
    }
    return ModuleState(
      id: id,
      title: title,
      summary: summary,
      enabled: value['enabled'] as bool,
      installed: value['installed'] as bool,
      canDisable: value['canDisable'] as bool,
      delivery: value['delivery'] as String,
    );
  }
}

class ModuleControl {
  const ModuleControl();
  static const _channel = MethodChannel('dev.omniflow/router');
  static const _nativeOpenMethods = {
    'media': 'openMediaLibrary',
    'browser': 'openNativeBrowser',
    'home': 'openHomePreview',
  };

  bool canOpenNative(String moduleId) =>
      _nativeOpenMethods.containsKey(moduleId);

  bool hasNativeSplitCandidate(String moduleId) =>
      const {'media', 'browser', 'home'}.contains(moduleId);

  /// Z1: launches a Core-only signed ZIP probe, never PackageInstaller.
  Future<void> openZipProbe() =>
      _channel.invokeMethod<void>('openZipProbeInstaller');

  Future<void> openNative(String moduleId) async {
    final method = _nativeOpenMethods[moduleId];
    if (method == null) throw UnsupportedError('模块尚无原生入口');
    await _channel.invokeMethod<void>(method);
  }

  Future<List<ModuleState>> load() async {
    final result = await _channel.invokeMethod<List<dynamic>>(
      'getModuleStates',
    );
    if (result == null) throw const FormatException('Module state unavailable');
    return result.map((item) => ModuleState.fromWire(item as Map)).toList();
  }

  /// Opens the Core-owned native installer; does not report install success.
  Future<void> installLocal(String moduleId) async {
    await _channel.invokeMethod<void>('openModuleInstaller', {
      'moduleId': moduleId,
    });
  }

  Future<List<ModuleState>> setEnabled(String id, bool enabled) async {
    final result = await _channel.invokeMethod<List<dynamic>>(
      'setModuleEnabled',
      {'id': id, 'enabled': enabled},
    );
    if (result == null)
      throw const FormatException('Module update unconfirmed');
    return result.map((item) => ModuleState.fromWire(item as Map)).toList();
  }
}

/// Native installer handles SAF, user confirmation and PackageInstaller.
/// This page never treats opening the installer as successful installation.
class ModuleCenterPage extends StatefulWidget {
  const ModuleCenterPage({super.key, this.control = const ModuleControl()});
  final ModuleControl control;

  @override
  State<ModuleCenterPage> createState() => _ModuleCenterPageState();
}

class _ModuleCenterPageState extends State<ModuleCenterPage>
    with WidgetsBindingObserver {
  List<ModuleState>? _modules;
  String? _error;
  bool _saving = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _reload();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _reload();
  }

  Future<void> _install(ModuleState module) async {
    if (_saving || module.installed) return;
    setState(() => _saving = true);
    try {
      await widget.control.installLocal(module.id);
      // A native Activity was opened, not a confirmation of installation.
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('无法启动模块安装：$error')));
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _openZipProbe() async {
    if (_saving) return;
    setState(() => _saving = true);
    try {
      await widget.control.openZipProbe();
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('无法打开 ZIP 实验安装器：$error')),
      );
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _open(ModuleState module) async {
    if (_saving || !module.installed || !module.enabled) return;
    setState(() => _saving = true);
    try {
      await widget.control.openNative(module.id);
    } catch (error) {
      if (!mounted) return;
      final reason = error is PlatformException
          ? switch (error.code) {
              'MODULE_NOT_INSTALLED' => '模块入口尚不可用，请重新启动 OmniFlow 后核对安装状态',
              'MODULE_DISABLED' => '模块已停用，请先启用',
              'MODULE_INCOMPATIBLE' => '模块与当前 Core 不兼容，请核对安装包版本',
              _ => error.message ?? '模块入口未能启动',
            }
          : '模块入口未能启动';
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('无法打开${module.title}：$reason')));
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _reload() async {
    try {
      final modules = await widget.control.load();
      if (!mounted) return;
      setState(() {
        _modules = modules;
        _error = null;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _error = error.toString();
        _modules = null; // Never show stale switches after an unreadable state.
      });
    }
  }

  Future<void> _toggle(ModuleState module, bool enabled) async {
    if (_saving || !module.canDisable || !module.installed) return;
    setState(() => _saving = true);
    try {
      final modules = await widget.control.setEnabled(module.id, enabled);
      if (!mounted) return;
      setState(() {
        _modules = modules;
        _error = null;
      });
    } catch (error) {
      // SharedPreferences.commit may fail after an in-memory change. Always
      // reload the authoritative state rather than claiming a rollback.
      if (mounted) await _reload();
      if (!mounted) return;
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('无法确认模块保存结果，已尝试重新读取：$error')));
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('模块中心')),
    body: ListView(
      padding: const EdgeInsets.symmetric(vertical: 12),
      children: [
        const Padding(
          padding: EdgeInsets.symmetric(horizontal: 20, vertical: 8),
          child: Text(
            'Core 搜索与路由始终可用。关闭模块不删除笔记、规则、下载或其他文件。'
            '现有 Split APK 安装仍保留为回退方案。ZIP 动态加载仅开放 Z1 签名测试，'
          '并不代表 Browser、Media 或其他业务模块已可通过 ZIP 安装。',
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 6),
          child: OutlinedButton.icon(
            onPressed: _saving ? null : _openZipProbe,
            icon: const Icon(Icons.folder_zip_outlined),
            label: const Text('ZIP 模块安装实验（Z1）'),
          ),
        ),
        if (_error != null)
          ListTile(
            title: const Text('模块状态读取失败'),
            subtitle: Text(_error!),
            trailing: TextButton(onPressed: _reload, child: const Text('重试')),
          ),
        if (_modules == null && _error == null)
          const Center(
            child: Padding(
              padding: EdgeInsets.all(24),
              child: CircularProgressIndicator(),
            ),
          ),
        for (final module in _modules ?? const <ModuleState>[])
          ListTile(
            key: ValueKey('module-${module.id}'),
            title: Text(module.title),
            subtitle: Text(
              '${module.summary}\n'
              '${!module.installed
                  ? (widget.control.hasNativeSplitCandidate(module.id)
                      ? "未安装 · 原生 Split APK 候选（非 ZIP）"
                      : "未安装 · 暂无完整可安装模块")
                  : module.delivery == "dynamic_split"
                  ? "系统 Split 已安装 · 需验证功能"
                  : module.canDisable
                  ? "可停用 · 内置模块"
                  : "暂未开放停用"}',
            ),
            isThreeLine: true,
            trailing: !module.installed
                ? widget.control.hasNativeSplitCandidate(module.id)
                    ? OutlinedButton(
                        key: ValueKey('install-${module.id}'),
                        onPressed: _saving ? null : () => _install(module),
                        child: const Text('Split APK'),
                      )
                    : const Text('待交付')
                : Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (widget.control.canOpenNative(module.id))
                        TextButton(
                          key: ValueKey('open-${module.id}'),
                          onPressed: _saving || !module.enabled
                              ? null
                              : () => _open(module),
                          child: Text(module.id == 'home' ? '预览' : '打开'),
                        ),
                      if (module.canDisable)
                        Switch.adaptive(
                          key: ValueKey('toggle-${module.id}'),
                          value: module.enabled,
                          onChanged: _saving
                              ? null
                              : (value) => _toggle(module, value),
                        )
                      else
                        const Icon(Icons.lock_outline, size: 18),
                    ],
                  ),
          ),
        const Padding(
          padding: EdgeInsets.symmetric(horizontal: 20, vertical: 16),
          child: Text(
            '浏览器关闭后，新的内置浏览器入口会明确报错；已打开的浏览器'
            '在重新进入前台时退出。RSS 基础阅读与指定第三方 App 路由不受影响。'
            '其他模块逐个完成入口和后台任务审计后，再开放开关。',
          ),
        ),
      ],
    ),
  );
}
