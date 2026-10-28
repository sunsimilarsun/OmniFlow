import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'src/pages/router_settings_page.dart';
import 'src/content/content_search_target_page.dart';
import 'src/pages/info_cards_page.dart';
import 'src/pages/action_hub_page.dart';
import 'src/pages/ai_chat_page.dart';
import 'src/ai/router_ai_entry.dart';
import 'src/ai/router_ai_drafts_page.dart';
import 'src/security/ai_credential_adapter.dart';
import 'src/todos/todos_page.dart';
import 'src/pages/retired_mail_page.dart';
import 'src/services/legacy_mail_retirement.dart';
import 'src/workspace/workspace_bridge.dart';
import 'src/workspace/workspace_launch.dart';
import 'src/design/omniflow_theme.dart';
import 'src/services/search_ui_preferences.dart';
import 'src/widgets/media_mini_player.dart';

// Kotlin Router remains the only search UI. Construct the Flutter host only
// after an explicit workspace request. Retirement never runs on Router/Home.
const MethodChannel _workspaceChannel = MethodChannel('dev.omniflow/router');

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final bridge = WorkspaceBridge(_workspaceChannel);
  final destination = await bridge.bootstrap();
  runApp(OmniFlowApp(initialDestination: destination,
      initialLaunch: bridge.initialLaunch, workspaceBridge: bridge));
  WidgetsBinding.instance.addPostFrameCallback((_) {
    unawaited(LegacyMailRetirement.instance.run());
  });
}

class OmniFlowApp extends StatefulWidget {
  const OmniFlowApp({
    super.key,
    this.initialInfoHub = false,
    this.initialRetiredMail = false,
    this.initialSearchConfig = false,
    this.initialDestination,
    this.initialLaunch,
    this.workspaceBridge,
  });
  // Retained local test/embedding constructors, not extra search UI instances.
  final bool initialInfoHub;
  final bool initialRetiredMail;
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

  // Native mailbox carries the exact B05 ID or explicit Router AI draft.
  // Neither path inspects clipboard nor executes an action on navigation.
  Future<bool> _navigateLaunch(WorkspaceLaunch launch) {
    if (launch.destination != WorkspaceDestination.contentDetail &&
        launch.destination != WorkspaceDestination.todos &&
        launch.destination != WorkspaceDestination.aiHandoff) {
      return _navigate(launch.destination);
    }
    final id = launch.contentItemId;
    if (launch.destination == WorkspaceDestination.contentDetail && id == null) {
      return Future<bool>.value(false);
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
            launch.destination == WorkspaceDestination.contentDetail
              ? ContentSearchTargetPage(itemId: id!)
              : launch.destination == WorkspaceDestination.todos
                ? TodosPage(initialItemId: launch.todoItemId)
              : _routerAiPage(launch)),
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

  /// Reuse S07's bounded deterministic classifier, B09's human review and
  /// B07's durable send gate. Only a fresh native Router permit allows an attempt.
  void _openRouterDrafts() => _navigator.currentState?.push<void>(
    MaterialPageRoute<void>(builder: (_) => const RouterAiDraftsPage()));

  void _reviewRouterCommand(String input) => _navigator.currentState?.push<void>(
    MaterialPageRoute<void>(builder: (_) => ActionHubPage(initialCommand: input)));

  Widget _routerAiPage(WorkspaceLaunch? launch) {
    if (launch == null) return AiChatPage(credentialStore: SecureAiCredentialAdapter(),
      onOpenRouterDrafts: _openRouterDrafts, onReviewRouterCommand: _reviewRouterCommand);
    try {
      final decision = RouterAiEntry.decide(launch);
      return switch (decision.mode) {
        RouterAiEntryMode.chat =>
          AiChatPage(initialComposerText: decision.rawInput,
            routerRequestId: launch.aiRequestId,
            autoSendRouterDraft: launch.aiAutoSendAllowed,
            onOpenRouterDrafts: _openRouterDrafts,
            onReviewRouterCommand: _reviewRouterCommand,
            credentialStore: SecureAiCredentialAdapter()),
        RouterAiEntryMode.actionReview ||
        RouterAiEntryMode.clarification =>
          ActionHubPage(initialCommand: decision.rawInput),
      };
    } on FormatException {
      return const _UnsupportedWorkspacePage();
    }
  }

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
        (widget.initialRetiredMail ? WorkspaceDestination.retiredMail :
         widget.initialSearchConfig ? WorkspaceDestination.searchConfig :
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
          const MediaMiniPlayer(),
        ],
      ),
      // Only the requested root is built. No default named-route expansion.
      home: switch (destination) {
        WorkspaceDestination.settings => const RouterSettingsPage(),
        WorkspaceDestination.searchConfig => const RouterSettingsPage(searchOnly: true),
        WorkspaceDestination.infoHub => const InfoCardsPage(),
        WorkspaceDestination.todos => TodosPage(initialItemId: widget.initialLaunch?.todoItemId),
        WorkspaceDestination.actionHub => const ActionHubPage(),
        WorkspaceDestination.aiHandoff => _routerAiPage(widget.initialLaunch),
        WorkspaceDestination.contentDetail => widget.initialLaunch?.contentItemId == null
            ? const _UnsupportedWorkspacePage()
            : ContentSearchTargetPage(itemId: widget.initialLaunch!.contentItemId!),
        WorkspaceDestination.retiredMail => const RetiredMailPage(),
        WorkspaceDestination.unsupported => const _UnsupportedWorkspacePage(),
      },
      routes: {
        '/settings': (_) => const RouterSettingsPage(),
        '/search-config': (_) => const RouterSettingsPage(searchOnly: true),
        '/info': (_) => const InfoCardsPage(),
        '/todos': (_) => const TodosPage(),
        '/actions': (_) => const ActionHubPage(),
        '/ai-handoff': (_) => _routerAiPage(null),
        '/mail': (_) => const RetiredMailPage(),
        '/unsupported': (_) => const _UnsupportedWorkspacePage(),
      },
    );
  }
}

class _UnsupportedWorkspacePage extends StatelessWidget {
  const _UnsupportedWorkspacePage();

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('入口不可用')),
    body: Center(child: Padding(
      padding: const EdgeInsets.all(24),
      child: Column(mainAxisSize: MainAxisSize.min, children: [
        const Text('当前版本无法打开此工作区。没有自动改用其他应用或修改配置。'),
        const SizedBox(height: 16),
        FilledButton(
          onPressed: () => Navigator.of(context).pushNamedAndRemoveUntil(
            '/settings', (route) => false,
          ),
          child: const Text('打开设置'),
        ),
        TextButton(
          onPressed: () => SystemNavigator.pop(),
          child: const Text('返回'),
        ),
      ]),
    )),
  );
}
