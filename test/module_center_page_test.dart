import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/modules/module_center_page.dart';

class FakeModuleControl extends ModuleControl {
  FakeModuleControl();
  bool enabled = true;
  bool fail = false;
  String? lastInstall;

  List<ModuleState> get states => [
    ModuleState(id: 'browser', title: '浏览器', summary: '网页',
      enabled: enabled, installed: true, canDisable: true, delivery: 'built_in'),
    const ModuleState(id: 'home', title: '桌面', summary: '启动器',
      enabled: true, installed: true, canDisable: false, delivery: 'built_in'),
    const ModuleState(id: 'media', title: '媒体', summary: '播放器',
      enabled: false, installed: false, canDisable: false, delivery: 'not_installed'),
  ];

  @override
  Future<List<ModuleState>> load() async => states;

  @override
  Future<void> installLocal(String moduleId) async { lastInstall = moduleId; }

  @override
  Future<List<ModuleState>> setEnabled(String id, bool value) async {
    if (fail) throw StateError('write failed');
    if (id != 'browser') throw StateError('module locked');
    enabled = value;
    return states;
  }
}

void main() {
  test('rejects malformed native descriptors', () {
    expect(() => ModuleState.fromWire({'id': 'browser'}), throwsFormatException);
    final state = ModuleState.fromWire({
      'id': 'browser', 'title': '浏览器', 'summary': '网页',
      'enabled': false, 'installed': true, 'canDisable': true,
      'delivery': 'built_in',
    });
    expect(state.enabled, isFalse);
    expect(state.canDisable, isTrue);
  });

  test('installed native split is not incorrectly called built_in', () {
    final state = ModuleState.fromWire({
      'id': 'media', 'title': '媒体', 'summary': '播放',
      'enabled': true, 'installed': true, 'canDisable': false,
      'delivery': 'dynamic_split',
    });
    expect(state.delivery, 'dynamic_split');
    expect(() => ModuleState.fromWire({
      'id': 'media', 'title': '媒体', 'summary': '播放',
      'enabled': false, 'installed': false, 'canDisable': false,
      'delivery': 'dynamic_split',
    }), throwsFormatException);
  });

  test('Core-only delivery distinguishes missing modules from disabled modules', () {
    final notInstalled = ModuleState.fromWire({
      'id': 'browser', 'title': '浏览器', 'summary': '网页',
      'enabled': false, 'installed': false, 'canDisable': true,
      'delivery': 'not_installed',
    });
    expect(notInstalled.installed, isFalse);
    expect(notInstalled.enabled, isFalse);
    expect(notInstalled.delivery, 'not_installed');
    expect(() => ModuleState.fromWire({
      'id': 'browser', 'title': '浏览器', 'summary': '网页',
      'enabled': true, 'installed': false, 'canDisable': true,
      'delivery': 'built_in',
    }), throwsFormatException);
  });

  testWidgets('missing module opens installer but remains uninstalled',
      (tester) async {
    final control = FakeModuleControl();
    await tester.pumpWidget(MaterialApp(home: ModuleCenterPage(control: control)));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('install-media')), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('install-media')));
    await tester.pumpAndSettle();
    expect(control.lastInstall, 'media');
    expect(control.states.last.installed, isFalse);
  });

  testWidgets('only wired module can toggle; rejected write leaves state',
      (tester) async {
    final control = FakeModuleControl();
    await tester.pumpWidget(MaterialApp(home: ModuleCenterPage(control: control)));
    await tester.pumpAndSettle();
    expect(find.byType(Switch), findsOneWidget);
    expect(find.byKey(const ValueKey('toggle-browser')), findsOneWidget);
    expect(find.byKey(const ValueKey('toggle-home')), findsNothing);

    control.fail = true;
    await tester.tap(find.byKey(const ValueKey('toggle-browser')));
    await tester.pumpAndSettle();
    expect(control.enabled, isTrue);
    expect(tester.widget<Switch>(find.byType(Switch)).value, isTrue);

    control.fail = false;
    await tester.tap(find.byKey(const ValueKey('toggle-browser')));
    await tester.pumpAndSettle();
    expect(control.enabled, isFalse);
    expect(tester.widget<Switch>(find.byType(Switch)).value, isFalse);
  });
}
