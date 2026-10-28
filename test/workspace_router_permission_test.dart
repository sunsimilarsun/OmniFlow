import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/workspace/workspace_launch.dart';

void main() {
  const id = 'router-ai-123e4567-e89b-12d3-a456-426614174000';
  Map<String, Object?> envelope() => {
    'schemaVersion': 1,
    'requestId': 'nav:1',
    'destination': 'ai_handoff',
    'aiRequestId': id,
    'aiInput': '为什么天空是蓝的？',
  };
  test(
    'recovery defaults to no automatic permission and preserves durable identity',
    () {
      final parsed = WorkspaceLaunch.parse(envelope());
      expect(parsed.aiRequestId, id);
      expect(parsed.aiAutoSendAllowed, false);
      expect(
        WorkspaceLaunch.parse({
          ...envelope(),
          'aiAutoSendAllowed': true,
        }).aiAutoSendAllowed,
        true,
      );
    },
  );
  test(
    'permission rejects missing identity, body, wrong route and coercion',
    () {
      for (final value in [
        {...envelope(), 'aiRequestId': null, 'aiAutoSendAllowed': true},
        {...envelope(), 'aiInput': null, 'aiAutoSendAllowed': true},
        {...envelope(), 'destination': 'settings'},
        {...envelope(), 'aiAutoSendAllowed': 'true'},
        {...envelope(), 'aiRequestId': '../untrusted'},
      ]) {
        expect(() => WorkspaceLaunch.parse(value), throwsFormatException);
      }
    },
  );
}
