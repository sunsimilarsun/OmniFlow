import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../ai/router_ai_entry.dart';
import '../ai/action_planning_adapter.dart';
import '../ai/router_ai_drafts_page.dart';
import '../content/primary_markdown_notes_page.dart';
import '../pages/action_hub_page.dart';
import '../pages/ai_chat_page.dart';
import '../pages/info_cards_page.dart';
import '../pages/router_settings_page.dart';
import '../pages/system_permissions_page.dart';
import '../modules/module_center_page.dart';
import '../security/ai_credential_adapter.dart';
import '../todos/todos_page.dart';
import '../widgets/media_mini_player.dart';
import 'workspace_launch.dart';

/// Full-package composition root. This file, rather than the Core entrypoint,
/// owns imports and UI constructors for the optional feature modules.
///
/// The alternative lib/main_core.dart NEVER imports this file. Do not add
/// feature imports to lib/main_core.dart or the core-only configuration.
class FullWorkspacePages {
  const FullWorkspacePages._();

  static void configure() => registerAiActionPlanning();

  static Future<void> _openNotes(BuildContext context, String noteId) async {
    await Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (_) => const PrimaryMarkdownNotesPage(),
    ));
  }

  static Future<void> _createNote(BuildContext context, String title, String body) async {
    await Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (_) => PrimaryMarkdownNotesPage(draftTitle: title, draftBody: body),
    ));
  }

  static Future<void> _reviewCommand(BuildContext context, String input) async {
    await Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (_) => ActionHubPage(initialCommand: input),
    ));
  }

  static Widget miniPlayer() => const MediaMiniPlayer();

  static Widget routerDrafts() => RouterAiDraftsPage(onReviewCommand: _reviewCommand);

  static Widget reviewRouterCommand(String input) =>
      ActionHubPage(initialCommand: input);

  static Widget withLaunch(
    WorkspaceLaunch launch, {
    required VoidCallback onOpenRouterDrafts,
    required ValueChanged<String> onReviewRouterCommand,
  }) {
    return switch (launch.destination) {
      WorkspaceDestination.todos =>
        TodosPage(initialItemId: launch.todoItemId, onOpenNotes: _openNotes),
      WorkspaceDestination.aiHandoff => aiPage(launch,
          onOpenRouterDrafts: onOpenRouterDrafts,
          onReviewRouterCommand: onReviewRouterCommand),
      _ => destination(launch.destination, launch: launch,
          onOpenRouterDrafts: onOpenRouterDrafts,
          onReviewRouterCommand: onReviewRouterCommand),
    };
  }

  static Widget destination(
    WorkspaceDestination destination, {
    WorkspaceLaunch? launch,
    required VoidCallback onOpenRouterDrafts,
    required ValueChanged<String> onReviewRouterCommand,
  }) {
    return switch (destination) {
      WorkspaceDestination.settings => const RouterSettingsPage(),
      WorkspaceDestination.searchConfig =>
        const RouterSettingsPage(searchOnly: true),
      WorkspaceDestination.searchPermissions => const SystemPermissionsPage(),
      WorkspaceDestination.modules => const ModuleCenterPage(),
      WorkspaceDestination.infoHub => InfoCardsPage(onCreateNote: _createNote),
      WorkspaceDestination.todos =>
        TodosPage(initialItemId: launch?.todoItemId, onOpenNotes: _openNotes),
      WorkspaceDestination.actionHub => const ActionHubPage(),
      WorkspaceDestination.aiHandoff => aiPage(launch,
          onOpenRouterDrafts: onOpenRouterDrafts,
          onReviewRouterCommand: onReviewRouterCommand),
      WorkspaceDestination.unsupported => const UnsupportedWorkspacePage(),
    };
  }

  static Widget aiPage(
    WorkspaceLaunch? launch, {
    required VoidCallback onOpenRouterDrafts,
    required ValueChanged<String> onReviewRouterCommand,
  }) {
    if (launch == null) {
      return AiChatPage(
        credentialStore: SecureAiCredentialAdapter(),
        onOpenRouterDrafts: onOpenRouterDrafts,
        onReviewRouterCommand: onReviewRouterCommand,
      );
    }
    try {
      final decision = RouterAiEntry.decide(launch);
      return switch (decision.mode) {
        RouterAiEntryMode.chat => AiChatPage(
          initialComposerText: decision.rawInput,
          routerRequestId: launch.aiRequestId,
          autoSendRouterDraft: launch.aiAutoSendAllowed,
          onOpenRouterDrafts: onOpenRouterDrafts,
          onReviewRouterCommand: onReviewRouterCommand,
          credentialStore: SecureAiCredentialAdapter(),
        ),
        RouterAiEntryMode.actionReview ||
        RouterAiEntryMode.clarification =>
          ActionHubPage(initialCommand: decision.rawInput),
      };
    } on FormatException {
      return const UnsupportedWorkspacePage();
    }
  }
}

class UnsupportedWorkspacePage extends StatelessWidget {
  const UnsupportedWorkspacePage({super.key});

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
