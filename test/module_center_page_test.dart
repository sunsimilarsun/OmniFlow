import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/modules/module_center_page.dart';

class FakeModuleControl extends ModuleControl {
  FakeModuleControl();
  bool enabled = true;
  bool browserInstalled = true;
  bool browserZip = false;
  bool fail = false;
  String? lastInstall;
  String? lastOpen;
  bool mediaInstalled = false;
  bool failOpen = false;
  bool zipOpened = false;
  Map<String, dynamic> zipState = {
    'eligible': true,
    'busy': false,
    'code': 'NOT_INSTALLED',
    'message': '尚未安装 Z1 测试模块',
    'registeredVersion': null,
  };
  bool failZipState = false;

  @override
  Future<ZipProbeState> loadZipProbe() async {
    if (failZipState) throw StateError('ZIP state unavailable');
    return ZipProbeState.fromWire(zipState);
  }

  List<ModuleState> get states => [
    ModuleState(
      id: 'browser',
      title: '浏览器',
      summary: '网页',
      enabled: enabled,
      installed: browserInstalled,
      canDisable: true,
      delivery: browserInstalled
          ? (browserZip ? 'signed_zip' : 'built_in')
          : 'not_installed',
    ),
    const ModuleState(
      id: 'home',
      title: '桌面',
      summary: '启动器',
      enabled: true,
      installed: true,
      canDisable: false,
      delivery: 'built_in',
    ),
    ModuleState(
      id: 'media',
      title: '媒体',
      summary: '播放器',
      enabled: mediaInstalled,
      installed: mediaInstalled,
      canDisable: false,
      delivery: mediaInstalled ? 'built_in' : 'not_installed',
    ),
  ];

  @override
  Future<List<ModuleState>> load() async => states;

  @override
  Future<void> openZipProbe() async {
    zipOpened = true;
  }

  @override
  Future<void> installLocal(String moduleId) async {
    lastInstall = moduleId;
  }

  @override
  Future<void> openNative(String moduleId) async {
    if (failOpen) throw PlatformException(code: 'MODULE_INCOMPATIBLE');
    lastOpen = moduleId;
  }

  @override
  Future<List<ModuleState>> setEnabled(String id, bool value) async {
    if (fail) throw StateError('write failed');
    if (id != 'browser') throw StateError('module locked');
    enabled = value;
    return states;
  }
}

class DefaultHomeModuleControl extends FakeModuleControl {
  @override
  List<ModuleState> get states => const [
    ModuleState(
      id: 'home',
      title: '桌面',
      summary: '启动器',
      enabled: true,
      installed: true,
      canDisable: true,
      delivery: 'signed_zip',
    ),
  ];

  @override
  Future<List<ModuleState>> setEnabled(String id, bool value) async =>
      throw PlatformException(
        code: 'HOME_DEFAULT_ACTIVE',
        message: '请先在系统设置中选择其他默认桌面；Home 保持不变。',
      );
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets(
    'default HOME refusal preserves toggle and explains required action',
    (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: ModuleCenterPage(control: DefaultHomeModuleControl()),
        ),
      );
      await tester.pumpAndSettle();
      final toggle = find.byKey(const ValueKey('toggle-home'));
      await tester.ensureVisible(toggle);
      await tester.tap(toggle);
      await tester.pumpAndSettle();
      expect(tester.widget<Switch>(toggle).value, isTrue);
      expect(find.text('请先在系统设置中选择其他默认桌面；Home 保持不变。'), findsOneWidget);
      expect(find.textContaining('无法确认模块保存结果'), findsNothing);
    },
  );

  test(
    'native module actions use the existing explicit channel methods',
    () async {
      const channel = MethodChannel('dev.omniflow/router');
      final calls = <String>[];
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call.method);
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
      const control = ModuleControl();
      await control.openNative('media');
      await control.openNative('browser');
      await control.openNative('home');
      expect(calls, [
        'openMediaLibrary',
        'openNativeBrowser',
        'openHomePreview',
      ]);
      expect(control.canOpenNative('rss'), isTrue);
      await control.openNative('rss');
      expect(calls.last, 'openHostedModule');
      await expectLater(
        control.openNative('not_a_module'),
        throwsUnsupportedError,
      );
      expect(calls, hasLength(4));
    },
  );

  test(
    'generic ZIP screens use one fixed MethodChannel entry and route',
    () async {
      const channel = MethodChannel('dev.omniflow/router');
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      final calls = <MethodCall>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
      const control = ModuleControl();
      for (final item in <String, String>{
        'rss': 'feeds',
        'notes': 'library',
        'todo': 'list',
        'ai': 'chat',
        'actions': 'review',
      }.entries) {
        expect(control.hasZipCandidate(item.key), isTrue);
        await control.openNative(item.key);
        final call = calls.last;
        expect(call.method, 'openHostedModule');
        expect(call.arguments, {'moduleId': item.key, 'route': item.value});
      }
      expect(calls, hasLength(5));
    },
  );

  test('rejects malformed native descriptors', () {
    expect(
      () => ModuleState.fromWire({'id': 'browser'}),
      throwsFormatException,
    );
    final state = ModuleState.fromWire({
      'id': 'browser',
      'title': '浏览器',
      'summary': '网页',
      'enabled': false,
      'installed': true,
      'canDisable': true,
      'delivery': 'built_in',
    });
    expect(state.enabled, isFalse);
    expect(state.canDisable, isTrue);
  });

  test('registered signed ZIP is not incorrectly called built_in', () {
    final state = ModuleState.fromWire({
      'id': 'media',
      'title': '媒体',
      'summary': '播放',
      'enabled': true,
      'installed': true,
      'canDisable': false,
      'delivery': 'signed_zip',
    });
    expect(state.delivery, 'signed_zip');
    expect(
      () => ModuleState.fromWire({
        'id': 'media',
        'title': '媒体',
        'summary': '播放',
        'enabled': false,
        'installed': false,
        'canDisable': false,
        'delivery': 'signed_zip',
      }),
      throwsFormatException,
    );
  });

  test(
    'Core-only delivery distinguishes missing modules from disabled modules',
    () {
      final notInstalled = ModuleState.fromWire({
        'id': 'browser',
        'title': '浏览器',
        'summary': '网页',
        'enabled': false,
        'installed': false,
        'canDisable': true,
        'delivery': 'not_installed',
      });
      expect(notInstalled.installed, isFalse);
      expect(notInstalled.enabled, isFalse);
      expect(notInstalled.delivery, 'not_installed');
      expect(
        () => ModuleState.fromWire({
          'id': 'browser',
          'title': '浏览器',
          'summary': '网页',
          'enabled': true,
          'installed': false,
          'canDisable': true,
          'delivery': 'built_in',
        }),
        throwsFormatException,
      );
    },
  );

  testWidgets('ZIP probe opens a distinct Core-only installation flow', (
    tester,
  ) async {
    final control = FakeModuleControl();
    await tester.pumpWidget(
      MaterialApp(home: ModuleCenterPage(control: control)),
    );
    await tester.pumpAndSettle();
    final zipButton = find.text('ZIP 模块安装实验（Z1）');
    await tester.ensureVisible(zipButton);
    await tester.tap(zipButton);
    await tester.pumpAndSettle();
    expect(control.zipOpened, isTrue);
    expect(control.states.last.installed, isFalse);
  });

  test('native ZIP entry uses a separate channel command', () async {
    const channel = MethodChannel('dev.omniflow/router');
    final calls = <String>[];
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    await const ModuleControl().openZipProbe();
    expect(calls, ['openZipProbeInstaller']);
  });

  test(
    'ZIP state uses a read-only command and rejects malformed receipts',
    () async {
      const channel = MethodChannel('dev.omniflow/router');
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(channel, (call) async {
        expect(call.method, 'getZipProbeState');
        return FakeModuleControl().zipState;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
      final state = await const ModuleControl().loadZipProbe();
      expect(state.registeredVersion, isNull);
      expect(state.busy, isFalse);
      expect(
        () => ZipProbeState.fromWire({'code': 'PROBE_OK'}),
        throwsFormatException,
      );
    },
  );

  testWidgets(
    'returning from ZIP installer shows receipt without installing business modules',
    (tester) async {
      final control = FakeModuleControl();
      await tester.pumpWidget(
        MaterialApp(home: ModuleCenterPage(control: control)),
      );
      await tester.pumpAndSettle();
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      control.zipState = {
        'eligible': true,
        'busy': false,
        'code': 'PROBE_OK',
        'message': '测试模块自检通过',
        'registeredVersion': 1,
      };
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pumpAndSettle();
      expect(find.textContaining('PROBE_OK'), findsOneWidget);
      expect(find.textContaining('测试模块自检通过'), findsOneWidget);
      expect(find.textContaining('登记版本：v1'), findsOneWidget);
      expect(control.mediaInstalled, isFalse);
      expect(find.byKey(const ValueKey('open-media')), findsNothing);
    },
  );

  testWidgets(
    'pending ZIP receipt refreshes while module center is visible and clears stale state on failure',
    (tester) async {
      final control = FakeModuleControl();
      control.zipState.addAll({
        'busy': true,
        'code': 'READING',
        'message': '正在读取 ZIP',
      });
      await tester.pumpWidget(
        MaterialApp(home: ModuleCenterPage(control: control)),
      );
      await tester.pump();
      expect(find.textContaining('READING'), findsOneWidget);
      control.zipState.addAll({
        'busy': false,
        'code': 'SIGNER_MISMATCH',
        'message': 'ZIP 签名不匹配',
      });
      await tester.pump(const Duration(seconds: 2));
      await tester.pump();
      expect(find.textContaining('SIGNER_MISMATCH'), findsOneWidget);
      control.failZipState = true;
      await tester.tap(find.byKey(const ValueKey('refresh-zip-state')));
      await tester.pumpAndSettle();
      expect(find.textContaining('ZIP 状态读取失败'), findsOneWidget);
      expect(find.textContaining('SIGNER_MISMATCH'), findsNothing);
      expect(find.byKey(const ValueKey('toggle-browser')), findsOneWidget);
    },
  );

  testWidgets('missing module opens installer but remains uninstalled', (
    tester,
  ) async {
    final control = FakeModuleControl()..browserInstalled = false;
    await tester.pumpWidget(
      MaterialApp(home: ModuleCenterPage(control: control)),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('install-browser')), findsOneWidget);
    expect(find.byKey(const ValueKey('open-browser')), findsNothing);
    await tester.ensureVisible(find.byKey(const ValueKey('install-browser')));
    await tester.tap(find.byKey(const ValueKey('install-browser')));
    await tester.pumpAndSettle();
    expect(control.lastInstall, 'browser');
    expect(control.states.first.installed, isFalse);
  });

  testWidgets('installed browser ZIP can be managed even when disabled', (
    tester,
  ) async {
    final control = FakeModuleControl()
      ..browserZip = true
      ..enabled = false;
    await tester.pumpWidget(
      MaterialApp(home: ModuleCenterPage(control: control)),
    );
    await tester.pumpAndSettle();
    final manage = find.byKey(const ValueKey('manage-browser'));
    await tester.ensureVisible(manage);
    await tester.tap(manage);
    await tester.pumpAndSettle();
    expect(control.lastInstall, 'browser');
    expect(find.text('Split APK'), findsNothing);
    expect(
      tester
          .widget<TextButton>(find.byKey(const ValueKey('open-browser')))
          .onPressed,
      isNull,
    );
  });

  testWidgets(
    'installed built-in Media opens its native library and reports failure',
    (tester) async {
      final control = FakeModuleControl()..mediaInstalled = true;
      await tester.pumpWidget(
        MaterialApp(home: ModuleCenterPage(control: control)),
      );
      await tester.pumpAndSettle();
      final open = find.byKey(const ValueKey('open-media'));
      await tester.ensureVisible(open);
      await tester.tap(open);
      await tester.pumpAndSettle();
      expect(control.lastOpen, 'media');
      expect(find.byKey(const ValueKey('install-media')), findsNothing);
      control.failOpen = true;
      await tester.tap(open);
      await tester.pumpAndSettle();
      expect(find.textContaining('无法打开媒体'), findsOneWidget);
      expect(find.textContaining('模块与当前 Core 不兼容'), findsOneWidget);
    },
  );

  testWidgets('only wired module can toggle; rejected write leaves state', (
    tester,
  ) async {
    final control = FakeModuleControl();
    await tester.pumpWidget(
      MaterialApp(home: ModuleCenterPage(control: control)),
    );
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
    expect(
      tester
          .widget<TextButton>(find.byKey(const ValueKey('open-browser')))
          .onPressed,
      isNull,
    );
  });
}
