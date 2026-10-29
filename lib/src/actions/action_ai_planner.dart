import '../core/action_planning_port.dart';
import 'action_core.dart';

/// B09 validates proposals locally; its optional model transport belongs to AI.
class ActionAiPlanner {
  ActionAiPlanner({ActionPlanningSession? provider, ActionClock? clock})
    : _provider = provider,
      _clock = clock ?? DateTime.now;
  ActionPlanningSession? _provider;
  final ActionClock _clock;
  ActionPlanningSession get _session =>
      _provider ??= ActionPlanningPort.create();
  bool get planning => _provider?.planning ?? false;
  void cancel() => _provider?.cancel();
  Future<String> serviceDescription() async => _session.serviceDescription();

  Future<ActionDraft> generate(
    String instruction, {
    bool userConfirmed = false,
  }) async {
    if (!userConfirmed) {
      throw const ActionInputException('须先明确允许向 AI 服务提交本次指令');
    }
    if (instruction.trim().isEmpty || instruction.length > 4000) {
      throw const ActionInputException('AI 指令长度须在 1—4000 字之间');
    }
    final raw = await _session.generate(
      ActionPlanningRequest(
        instruction: instruction,
        localTime: _clock().toLocal(),
        userConfirmed: true,
      ),
    );
    return ActionRegistry.fromModelJson(raw);
  }
}
