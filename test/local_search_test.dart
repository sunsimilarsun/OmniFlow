import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/local_search.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const bridge = LocalSearchService.channel;
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(bridge, null));

  test('parse mixed app, contact and calendar search results', () {
    final r = LocalSearchResponse.fromMap({
      'contactsGranted': false,
      'calendarGranted': true,
      'items': [
        {'kind': 'app', 'title': '日历', 'subtitle': '应用',
          'packageName': 'com.android.calendar'},
        {'kind': 'contact', 'title': '张三', 'subtitle': '联系人', 'id': 21},
        {'kind': 'calendar', 'title': '数学课', 'subtitle': '日历事件',
          'id': 4, 'startMillis': 1800000000000},
      ],
    });
    expect(r.items.length, 3);
    expect(r.items[1].kind, LocalItemKind.contact);
    expect(r.items[2].startMillis, 1800000000000);
    expect(r.contactsGranted, false);
  });

  test('search sends current input and never requests permission silently', () async {
    final calls = <String>[];
    messenger.setMockMethodCallHandler(bridge, (call) async {
      calls.add(call.method);
      expect(call.arguments, {'query': '数学'});
      return <String, Object>{
        'items': <Object>[], 'contactsGranted': false,
        'calendarGranted': false,
      };
    });
    final result = await const LocalSearchService().search('数学');
    expect(result.items, isEmpty);
    expect(calls, ['searchLocalContent']);
  });

  test('permission only requested after explicit call', () async {
    messenger.setMockMethodCallHandler(bridge, (call) async {
      expect(call.method, 'requestLocalPermission');
      expect(call.arguments, {'kind': 'contact'});
      return true;
    });
    expect(await const LocalSearchService().requestPermission(LocalItemKind.contact),
      isTrue);
  });
}
