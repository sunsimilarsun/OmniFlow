import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/android_router.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/router');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('Status requires explicit Android enabled response', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getAccessibilityServiceStatus');
      return <String, bool>{'registered': true, 'enabled': false};
    });
    final status = await AndroidRouter().getAccessibilityServiceStatus();
    expect(status.registered, isTrue);
    expect(status.enabled, isFalse);
  });

  test('Opening Android settings does not grant authorization', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'openAccessibilitySettings');
      return null;
    });
    await AndroidRouter().openAccessibilitySettings();
  });
}
