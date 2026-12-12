import 'dart:async';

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
            value['delivery'] != 'signed_zip') ||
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

/// Diagnostic receipt only; a registered probe is not a business module.
class ZipProbeState {
  const ZipProbeState({
    required this.eligible,
    required this.busy,
    required this.code,
    required this.message,
    required this.registeredVersion,
    this.moduleId = 'z1_probe',
  });

  final bool eligible;
  final bool busy;
  final String code;
  final String message;
  final int? registeredVersion;
  final String moduleId;

  factory ZipProbeState.fromWire(Map<dynamic, dynamic> value) {
    final version = value['registeredVersion'];
    if (value['eligible'] is! bool ||
        value['busy'] is! bool ||
        value['code'] is! String ||
        (value['code'] as String).isEmpty ||
        value['message'] is! String ||
        (version != null && (version is! int || version <= 0))) {
      throw const FormatException('Invalid ZIP diagnostic receipt');
    }
    return ZipProbeState(
      eligible: value['eligible'] as bool,
      busy: value['busy'] as bool,
      code: value['code'] as String,
      message: value['message'] as String,
      registeredVersion: version as int?,
      moduleId: value['moduleId'] as String? ?? 'z1_probe',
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

  // Core v11 provides one verified native UI host for all five modules.
  // The installed ZIP must implement the same signed HostedModule ABI.
  static const _genericScreenRoutes = {
    'rss': 'feeds',
    'notes': 'library',
    'todo': 'list',
    'ai': 'chat',
    'actions': 'review',
  };

  bool canOpenNative(String moduleId) =>
      _nativeOpenMethods.containsKey(moduleId) ||
      _genericScreenRoutes.containsKey(moduleId);

  bool hasZipCandidate(String moduleId) => const {
    'browser',
    'media',
    'rss',
    'notes',
    'todo',
    'ai',
    'actions',
    'home',
  }.contains(moduleId);

  /// Z1: launches a Core-only signed ZIP probe, never PackageInstaller.
  Future<void> openZipProbe() =>
      _channel.invokeMethod<void>('openZipProbeInstaller');

  Future<ZipProbeState> loadZipProbe() async {
    final result = await _channel.invokeMapMethod<dynamic, dynamic>(
      'getZipProbeState',
    );
    if (result == null) throw const FormatException('ZIP state unavailable');
    return ZipProbeState.fromWire(result);
  }

  Future<void> openNative(String moduleId) async {
    final route = _genericScreenRoutes[moduleId];
    if (route != null) {
      await _channel.invokeMethod<void>('openHostedModule', {
        'moduleId': moduleId,
        'route': route,
      });
      return;
    }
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

  /// Opens the Core-owned ZIP installer; does not report install success.
  Future<void> installLocal(String moduleId) async {
    await _channel.invokeMethod<void>('openZipProbeInstaller', {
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

/// Native installer handles SAF, signed ZIP verification and registration.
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
  ZipProbeState? _zipState;
  String? _zipError;
  Timer? _zipRefresh;
  int _zipRequest = 0;
  bool _foreground = true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _reload();
    _reloadZip();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _zipRefresh?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _foreground = state == AppLifecycleState.resumed;
    _zipRefresh?.cancel();
    if (_foreground) {
      _reload();
      _reloadZip();
    }
  }

  Future<void> _reloadZip() async {
    _zipRefresh?.cancel();
    final request = ++_zipRequest;
    try {
      final state = await widget.control.loadZipProbe();
      if (!mounted || request != _zipRequest) return;
      setState(() {
        _zipState = state;
        _zipError = null;
      });
      // The native task can finish after the user returns to this page.
      if (state.busy && _foreground) {
        _zipRefresh = Timer(const Duration(seconds: 1), _reloadZip);
      }
    } catch (_) {
      if (!mounted || request != _zipRequest) return;
      setState(() {
        _zipState = null;
        _zipError = 'ZIP 状态读取失败，请重试或打开安装页查看';
      });
    }
  }

  Future<void> _install(ModuleState module) async {
    if (_saving) return;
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
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('无法打开 ZIP 实验安装器：$error')));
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
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            error is PlatformException &&
                    (error.code == 'HOME_DEFAULT_ACTIVE' ||
                        error.code == 'HOME_ROLE_UNRESOLVED')
                ? (error.message ?? '请先在系统设置中选择其他默认桌面，再重试。')
                : '无法确认模块保存结果，已尝试重新读取：$error',
          ),
        ),
      );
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
            '业务模块仅通过签名 ZIP 安装。Core 已预留通用原生宿主，'
            '不代表所有业务 ZIP 均已发布。Z1 仅供诊断。',
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 6),
          child: Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('最近 ZIP 操作结果'),
                  const Text('浏览器安装与管理见下方；Z1 入口仅用于诊断。'),
                  const SizedBox(height: 8),
                  if (_zipError != null)
                    Text(_zipError!)
                  else if (_zipState == null)
                    const Text('正在读取 ZIP 状态…')
                  else ...[
                    Text(
                      '${_zipState!.moduleId} · ${_zipState!.code}：${_zipState!.message}',
                    ),
                    if (_zipState!.registeredVersion != null)
                      Text('登记版本：v${_zipState!.registeredVersion} · 可在安装页重新验证'),
                    if (!_zipState!.eligible)
                      const Text('当前安装包不支持 ZIP 实验，请使用 Core 测试包。'),
                  ],
                  Wrap(
                    spacing: 8,
                    children: [
                      OutlinedButton.icon(
                        onPressed: _saving || _zipState?.eligible == false
                            ? null
                            : _openZipProbe,
                        icon: const Icon(Icons.folder_zip_outlined),
                        label: Text(
                          _zipState?.busy == true
                              ? '查看 ZIP 安装进度'
                              : 'ZIP 模块安装实验（Z1）',
                        ),
                      ),
                      TextButton(
                        key: const ValueKey('refresh-zip-state'),
                        onPressed: _reloadZip,
                        child: const Text('刷新状态'),
                      ),
                    ],
                  ),
                ],
              ),
            ),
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
                  ? (widget.control.hasZipCandidate(module.id) ? "未安装 · 可选择同签名 ZIP（需已发行适配模块）" : "未安装 · 无对应 ZIP 宿主")
                  : module.delivery == "signed_zip"
                  ? "ZIP 已登记 · 打开时重新验签"
                  : module.canDisable
                  ? "可停用 · 内置模块"
                  : "暂未开放停用"}',
            ),
            isThreeLine: true,
            trailing: !module.installed
                ? widget.control.hasZipCandidate(module.id)
                      ? OutlinedButton(
                          key: ValueKey('install-${module.id}'),
                          onPressed: _saving ? null : () => _install(module),
                          child: const Text('安装 ZIP'),
                        )
                      : const Text('待交付')
                : Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (module.delivery == 'signed_zip')
                        TextButton(
                          key: ValueKey('manage-${module.id}'),
                          onPressed: _saving ? null : () => _install(module),
                          child: const Text('管理 ZIP'),
                        ),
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
