/// An input-only request created by the native Router after an EXPLICIT AI tap.
/// S07 owns the only RouterAiHandoff classifier. This DTO cannot infer, approve,
/// dispatch, or persist a command or send a Chat message.
///
/// B10 mapping to S07:
/// RouterAiHandoff.classify(requestId: request.requestId,
///   rawInput: request.rawInput, sourceScreen: 'router',
///   createdAt: capturedUtcTime, searchScope: currentSearchScope).
/// The selected sourceRuleId is Router UI context, NOT S07 searchScope.
class RouterAiLaunchRequest {
  RouterAiLaunchRequest({
    required this.requestId,
    required this.rawInput,
    this.sourceRuleId,
  }) {
    if (!_requestId.hasMatch(requestId) ||
        rawInput.trim().isEmpty || rawInput.length > 16000 ||
        (sourceRuleId != null &&
            (sourceRuleId!.isEmpty || sourceRuleId!.length > 200))) {
      throw const FormatException('Router AI 启动请求字段无效');
    }
  }

  static const format = 'omniflow.router-ai-launch.v1';
  static final _requestId = RegExp(r'^[A-Za-z0-9._:-]{1,128}$');

  /// Created by B10 per logical user tap; rapid duplicate callbacks reuse it.
  final String requestId;
  final String rawInput;
  final String? sourceRuleId;

  Map<String, Object?> toWire() => {
    'format': format,
    'schemaVersion': 1,
    'sourceScreen': 'router',
    'trigger': 'explicit_ai_tap',
    'requestId': requestId,
    'rawInput': rawInput,
    'sourceRuleId': sourceRuleId,
  };

  factory RouterAiLaunchRequest.fromWire(Object? raw) {
    if (raw is! Map ||
        raw.keys.any((key) => key is! String || !{
          'format', 'schemaVersion', 'sourceScreen', 'trigger',
          'requestId', 'rawInput', 'sourceRuleId',
        }.contains(key)) ||
        raw['format'] != format ||
        raw['schemaVersion'] != 1 ||
        raw['sourceScreen'] != 'router' ||
        raw['trigger'] != 'explicit_ai_tap' ||
        raw['requestId'] is! String ||
        raw['rawInput'] is! String ||
        (raw['sourceRuleId'] != null && raw['sourceRuleId'] is! String)) {
      throw const FormatException('Router AI 启动请求格式无效');
    }
    return RouterAiLaunchRequest(
      requestId: raw['requestId'] as String,
      rawInput: raw['rawInput'] as String,
      sourceRuleId: raw['sourceRuleId'] as String?,
    );
  }
}
