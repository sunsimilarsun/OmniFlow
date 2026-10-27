/// Router -> S07/B10 data only. No model inference, action execution,
/// automatic chat send, or durable approval occurs in this DTO.
class RouterAiHandoff {
  RouterAiHandoff({
    required this.requestId,
    required this.input,
    this.sourceRuleId,
  }) {
    if (!_requestId.hasMatch(requestId) ||
        input.trim().isEmpty || input.length > 8192 ||
        (sourceRuleId != null &&
            (sourceRuleId!.isEmpty || sourceRuleId!.length > 200))) {
      throw const FormatException('Router AI 交接字段无效');
    }
  }

  static final _requestId = RegExp(r'^[A-Za-z0-9._:-]{1,128}$');

  /// Opaque idempotency key created by B10; unchanged through S07 handoff.
  final String requestId;

  /// Exactly what the user entered. S07 decides command vs ordinary question.
  final String input;
  final String? sourceRuleId;

  Map<String, Object?> toWire() => {
    'schemaVersion': 1,
    'origin': 'router',
    'trigger': 'explicit_ai_tap',
    'requestId': requestId,
    'input': input,
    'sourceRuleId': sourceRuleId,
  };

  factory RouterAiHandoff.fromWire(Object? raw) {
    if (raw is! Map ||
        raw.keys.any((key) => !{
          'schemaVersion', 'origin', 'trigger', 'requestId', 'input',
          'sourceRuleId',
        }.contains(key)) ||
        raw['schemaVersion'] != 1 ||
        raw['origin'] != 'router' ||
        raw['trigger'] != 'explicit_ai_tap' ||
        raw['requestId'] is! String ||
        raw['input'] is! String ||
        (raw['sourceRuleId'] != null && raw['sourceRuleId'] is! String)) {
      throw const FormatException('Router AI 交接格式无效');
    }
    return RouterAiHandoff(
      requestId: raw['requestId'] as String,
      input: raw['input'] as String,
      sourceRuleId: raw['sourceRuleId'] as String?,
    );
  }
}
