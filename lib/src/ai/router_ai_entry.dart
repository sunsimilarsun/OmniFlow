import '../workspace/workspace_launch.dart';
import 'portable_router_ai_handoff.dart';

/// Presentation decision only. No credentials, storage writes, API send or
/// Android action dispatch takes place during Router navigation.
enum RouterAiEntryMode { chat, actionReview, clarification }

class RouterAiEntry {
  const RouterAiEntry({required this.mode, this.rawInput});

  final RouterAiEntryMode mode;
  final String? rawInput;

  static RouterAiEntry decide(WorkspaceLaunch launch, {DateTime? now}) {
    if (launch.destination != WorkspaceDestination.aiHandoff) {
      throw const FormatException('Not a Router AI destination');
    }
    final input = launch.aiInput;
    if (input == null) {
      return const RouterAiEntry(mode: RouterAiEntryMode.chat);
    }
    final classified = RouterAiHandoff.classify(
      requestId: launch.requestId,
      rawInput: input,
      sourceScreen: 'router',
      searchScope: 'all',
      createdAt: now ?? DateTime.now().toUtc(),
    );
    return RouterAiEntry(
      mode: switch (classified.classification) {
        RouterAiClassification.ordinaryQuestion => RouterAiEntryMode.chat,
        RouterAiClassification.knownCommand => RouterAiEntryMode.actionReview,
        RouterAiClassification.needsClarification =>
          RouterAiEntryMode.clarification,
      },
      rawInput: classified.rawInput,
    );
  }
}
