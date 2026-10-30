import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'src/core/core_settings_page.dart';
import 'src/pages/search_configuration_surface.dart';
import 'src/pages/system_permissions_page.dart';
import 'src/modules/module_center_page.dart';
import 'src/services/route_repository.dart';
import 'src/workspace/workspace_bridge.dart';
import 'src/workspace/workspace_launch.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(
    OmniFlowCoreApp(
      workspaceBridge: WorkspaceBridge(
        const MethodChannel('dev.omniflow/router'),
      ),
    ),
  );
}

/// Native Router starts independently. Settings reads its navigation mailbox
/// only after rendering; no optional business page is imported by this shell.
class OmniFlowCoreApp extends StatefulWidget {
  const OmniFlowCoreApp({super.key, this.workspaceBridge, this.repository});
  final WorkspaceBridge? workspaceBridge;
  final RuleStore? repository;

  @override
  State<OmniFlowCoreApp> createState() => _OmniFlowCoreAppState();
}

class _OmniFlowCoreAppState extends State<OmniFlowCoreApp>
    with WidgetsBindingObserver {
  final _navigator = GlobalKey<NavigatorState>();
  final _messenger = GlobalKey<ScaffoldMessengerState>();
  late final RuleStore _repository = widget.repository ?? RouteRepository();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) unawaited(_attachBridge());
    });
  }

  Future<void> _attachBridge() async {
    final bridge = widget.workspaceBridge;
    if (bridge == null) return;
    await bridge.bootstrap();
    if (!mounted) return;
    await bridge.attach(
      navigate: _navigate,
      navigateLaunch: _navigateLaunch,
      onFailure: _navigationFailure,
      initialAlreadyRendered: false,
    );
  }

  Future<bool> _navigateLaunch(WorkspaceLaunch launch) async {
    if (!mounted) return false;
    final target = switch (launch.destination) {
      WorkspaceDestination.infoHub => ('rss', 'feeds'),
      WorkspaceDestination.todos => (
        'todo',
        launch.todoItemId == null ? 'list' : 'detail',
      ),
      WorkspaceDestination.actionHub => ('actions', 'review'),
      WorkspaceDestination.aiHandoff => ('ai', 'chat'),
      _ => null,
    };
    if (target == null) return _navigate(launch.destination);
    final bridge = widget.workspaceBridge;
    if (bridge == null) return false;
    try {
      // Native matches the exact mailbox ID and fixed route, then forwards its
      // own validated envelope. Dart never supplies text or send permission.
      await bridge.channel.invokeMethod<void>('openHostedModule', {
        'workspaceRequestId': launch.requestId,
        'moduleId': target.$1,
        'route': target.$2,
      });
      return mounted;
    } on PlatformException {
      return false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> _navigate(WorkspaceDestination destination) async {
    if (!mounted ||
        (destination != WorkspaceDestination.settings &&
            destination != WorkspaceDestination.searchConfig &&
            destination != WorkspaceDestination.searchPermissions &&
            destination != WorkspaceDestination.modules))
      return false;
    final navigator = _navigator.currentState;
    if (navigator == null) return false;
    navigator.pushNamedAndRemoveUntil<void>(destination.route, (_) => false);
    // ACK the exact native request after the requested page has a real frame.
    await WidgetsBinding.instance.endOfFrame;
    return mounted;
  }

  void _navigationFailure() {
    if (!mounted) return;
    _messenger.currentState?.showSnackBar(
      SnackBar(
        content: const Text('请求的入口尚未就绪，请核对模块安装状态后重试。'),
        action: SnackBarAction(
          label: '重试',
          onPressed: () {
            unawaited(widget.workspaceBridge?.retry());
          },
        ),
      ),
    );
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(widget.workspaceBridge?.retry());
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    widget.workspaceBridge?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => MaterialApp(
    navigatorKey: _navigator,
    scaffoldMessengerKey: _messenger,
    title: 'OmniFlow Core',
    debugShowCheckedModeBanner: false,
    theme: ThemeData(
      colorSchemeSeed: const Color(0xff275c66),
      useMaterial3: true,
    ),
    onGenerateRoute: (settings) => MaterialPageRoute<void>(
      settings: settings,
      builder: (_) => switch (settings.name) {
        '/search-config' => SearchConfigurationSurface(repository: _repository),
        '/search-permissions' => const SystemPermissionsPage(),
        '/modules' => const ModuleCenterPage(),
        _ => CoreSettingsPage(repository: widget.repository),
      },
    ),
  );
}
