/// Approval covers one planning request; it never approves its proposed action.
class ActionPlanningRequest {
  const ActionPlanningRequest({
    required this.instruction,
    required this.localTime,
    required this.userConfirmed,
  });
  final String instruction;
  final DateTime localTime;
  final bool userConfirmed;
}

abstract interface class ActionPlanningSession {
  bool get planning;
  Future<String> serviceDescription();
  Future<String> generate(ActionPlanningRequest request);
  void cancel();
}

class ActionPlanningUnavailable implements Exception {
  const ActionPlanningUnavailable();
  @override
  String toString() => 'AI 模块未安装、已停用或未提供指令解析服务';
}

/// The signed composition root registers its compiled adapter. Core does not
/// construct AI clients, read credentials or load feature code.
class ActionPlanningPort {
  ActionPlanningPort._();
  static ActionPlanningSession Function()? _factory;
  static void register(ActionPlanningSession Function() factory) {
    _factory = factory;
  }

  static ActionPlanningSession create() {
    final factory = _factory;
    if (factory == null) throw const ActionPlanningUnavailable();
    return factory();
  }
}
