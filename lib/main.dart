import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'src/workspace/full_workspace_pages.dart';
import 'src/workspace/workspace_bridge.dart';
import 'src/workspace/workspace_launch.dart';
import 'src/design/omniflow_theme.dart';
import 'src/services/search_ui_preferences.dart';

// Kotlin Router remains the only search UI. Construct the Flutter host only
// after an explicit workspace request. No legacy cleanup runs on startup.
const MethodChannel _workspaceChannel = MethodChannel('dev.omniflow/router');

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  FullWorkspacePages.configure();
  final bridge = WorkspaceBridge(_workspaceChannel);
  final destination = await bridge.bootstrap();
  runApp(OmniFlowApp(initialDestination: destination,
      initialLaunch: bridge.initialLaunch, workspaceBridge: bridge));
}

class OmniFlowApp extends StatefulWidget {
  const OmniFlowApp({
    super.key,
    this.initialInfoHub = false,
    this.initialSearchConfig = false,
    this.initialDestination,
    this.initialLaunch,
    this.workspaceBridge,
  });
  // Retained local test/embedding constructors, not extra search UI instances.
  final bool initialInfoHub;
  final bool initialSearchConfig;
  final WorkspaceDestination? initialDestination;
  final WorkspaceLaunch? initialLaunch;
  final WorkspaceBridge? workspaceBridge;

  @override
  State<OmniFlowApp> createState() => _OmniFlowAppState();
}

class _OmniFlowAppState extends State<OmniFlowApp>
    with WidgetsBindingObserver {
  final _navigator = GlobalKey<NavigatorState>();
  final _messenger = GlobalKey<ScaffoldMessengerState>();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    SearchAppearance.instance.addListener(_onAppearanceChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(_loadAppearance());
      unawaited(widget.workspaceBridge?.attach(
        navigate: _navigate,
        navigateLaunch: _navigateLaunch,
        onFailure: _navigationFailure,
      ));
    });
  }

  void _onAppearanceChanged() { if (mounted) setState(() {}); }

  Future<void> _loadAppearance() async {
    try { await SearchAppearance.instance.load(); }
    catch (_) { /* Read-only failure: keep current theme; configuration offers retry. */ }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(widget.workspaceBridge?.retry());
      unawaited(_loadAppearance());
    }
  }

  void _navigationFailure() {
    if (!mounted) return;
    _messenger.currentState?.showSnackBar(SnackBar(
      content: const Text('工作区跳转未完成；可重试，原有配置未修改。'),
      action: SnackBarAction(label: '重试', onPressed: () {
        unawaited(widget.workspaceBridge?.retry());
      }),
    ));
  }

  Future<bool> _navigate(WorkspaceDestination destination) {
    final done = Completer<bool>();
    final binding = WidgetsBinding.instance;
    binding.addPostFrameCallback((_) {
      final navigator = _navigator.currentState;
      if (!mounted || navigator == null) {
        done.complete(false);
        return;
      }
      // Replace the workspace root instead of leaving hidden Settings/RSS pages.
      // Do not await pushNamedAndRemoveUntil: its Future ends when a route pops.
      try {
        navigator.pushNamedAndRemoveUntil<void>(destination.route, (route) => false);
        binding.addPostFrameCallback((_) => done.complete(mounted));
        binding.scheduleFrame();
      } catch (_) {
        done.complete(false);
      }
    });
    binding.scheduleFrame();
    return done.future;
  }

  // Only Todo and AI require an exact launch envelope; all other modules
  // use ordinary typed destination navigation, not retired Room identities.
  Future<bool> _navigateLaunch(WorkspaceLaunch launch) {
    if (launch.destination != WorkspaceDestination.todos &&
        launch.destination != WorkspaceDestination.aiHandoff) {
      return _navigate(launch.destination);
    }
    final done = Completer<bool>();
    final binding = WidgetsBinding.instance;
    binding.addPostFrameCallback((_) {
      final navigator = _navigator.currentState;
      if (!mounted || navigator == null) {
        done.complete(false);
        return;
      }
      try {
        navigator.pushAndRemoveUntil<void>(
          MaterialPageRoute<void>(builder: (_) =>
            FullWorkspacePages.withLaunch(
              launch,
              onOpenRouterDrafts: _openRouterDrafts,
              onReviewRouterCommand: _reviewRouterCommand,
            )),
          (route) => false,
        );
        binding.addPostFrameCallback((_) => done.complete(mounted));
        binding.scheduleFrame();
      } catch (_) {
        done.complete(false);
      }
    });
    binding.scheduleFrame();
    return done.future;
  }

  // Full-package module constructors live outside the Core Flutter shell.
  void _openRouterDrafts() => _navigator.currentState?.push<void>(
    MaterialPageRoute<void>(builder: (_) => FullWorkspacePages.routerDrafts()));

  void _reviewRouterCommand(String input) => _navigator.currentState?.push<void>(
    MaterialPageRoute<void>(builder: (_) => FullWorkspacePages.reviewRouterCommand(input)));

  Widget _routerAiPage(WorkspaceLaunch? launch) => FullWorkspacePages.aiPage(
    launch,
    onOpenRouterDrafts: _openRouterDrafts,
    onReviewRouterCommand: _reviewRouterCommand,
  );

  @override
  void dispose() {
    SearchAppearance.instance.removeListener(_onAppearanceChanged);
    WidgetsBinding.instance.removeObserver(this);
    widget.workspaceBridge?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final destination = widget.initialDestination ??
        (widget.initialSearchConfig ? WorkspaceDestination.searchConfig :
         widget.initialInfoHub ? WorkspaceDestination.infoHub :
         WorkspaceDestination.settings);
    return MaterialApp(
      title: 'OmniFlow 设置',
      navigatorKey: _navigator,
      scaffoldMessengerKey: _messenger,
      debugShowCheckedModeBanner: false,
      initialRoute: '/',
      theme: OmniFlowTheme.build(Brightness.light),
      darkTheme: OmniFlowTheme.build(Brightness.dark),
      themeMode: SearchAppearance.instance.value.theme.mode,
      // Reserve an in-app slot; this is not an overlay and therefore never
      // covers Dock/page content/IME. A no-session read stays lazy and empty.
      builder: (context, child) => Column(
        children: [
          Expanded(child: child ?? const SizedBox.shrink()),
          FullWorkspacePages.miniPlayer(),
        ],
      ),
      // Only the requested root is built. No default named-route expansion.
      home: FullWorkspacePages.destination(
        destination,
        launch: widget.initialLaunch,
        onOpenRouterDrafts: _openRouterDrafts,
        onReviewRouterCommand: _reviewRouterCommand,
      ),
      routes: {
        '/settings': (_) => FullWorkspacePages.destination(
          WorkspaceDestination.settings,
          onOpenRouterDrafts: _openRouterDrafts,
          onReviewRouterCommand: _reviewRouterCommand,
        ),
        '/search-config': (_) => FullWorkspacePages.destination(
          WorkspaceDestination.searchConfig,
          onOpenRouterDrafts: _openRouterDrafts,
          onReviewRouterCommand: _reviewRouterCommand,
        ),
        '/info': (_) => FullWorkspacePages.destination(
          WorkspaceDestination.infoHub,
          onOpenRouterDrafts: _openRouterDrafts,
          onReviewRouterCommand: _reviewRouterCommand,
        ),
        '/todos': (_) => FullWorkspacePages.destination(
          WorkspaceDestination.todos,
          onOpenRouterDrafts: _openRouterDrafts,
          onReviewRouterCommand: _reviewRouterCommand,
        ),
        '/actions': (_) => FullWorkspacePages.destination(
          WorkspaceDestination.actionHub,
          onOpenRouterDrafts: _openRouterDrafts,
          onReviewRouterCommand: _reviewRouterCommand,
        ),
        '/ai-handoff': (_) => _routerAiPage(null),
        '/unsupported': (_) => const UnsupportedWorkspacePage(),
      },
    );
  }
}

