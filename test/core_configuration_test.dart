import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/main_core.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/pages/rule_manager_page.dart';
import 'package:omniflow/src/pages/search_configuration_surface.dart';
import 'package:omniflow/src/services/route_repository.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';
import 'package:omniflow/src/workspace/workspace_bridge.dart';

class _Rules implements RuleStore {
  int reads = 0;
  List<RouteRule> rules = List.of(defaultRules);
  @override
  Future<List<RouteRule>> load() async {
    reads++;
    return List.of(rules);
  }

  @override
  Future<void> save(List<RouteRule> value) async {
    rules = List.of(value);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/router');
  Map<String, Object?>? pending;
  late List<String> acknowledgements;
  late List<Map<Object?, Object?>> hostRequests;
  var hostAvailable = false;

  setUp(() {
    pending = null;
    acknowledgements = [];
    hostRequests = [];
    hostAvailable = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          switch (call.method) {
            case 'getModuleStates':
              return <Object>[];
            case 'getZipProbeState':
              return {
                'eligible': false,
                'busy': false,
                'code': 'NOT_INSTALLED',
                'message': '',
                'registeredVersion': null,
              };
            case 'getWorkspaceLaunch':
              return pending;
            case 'ackWorkspaceLaunch':
              acknowledgements.add(
                (call.arguments as Map)['requestId'] as String,
              );
              pending = null;
              return true;
            case 'getSearchUiPreferences':
              return const SearchUiPreferences().toWire();
            case 'getRouterAutoKeyboard':
              return true;
            case 'openHostedModule':
              hostRequests.add(
                Map<Object?, Object?>.from(call.arguments as Map),
              );
              if (!hostAvailable) {
                throw PlatformException(code: 'MODULE_NOT_INSTALLED');
              }
              return null;
            default:
              throw PlatformException(
                code: 'UNEXPECTED_CALL',
                message: call.method,
              );
          }
        });
  });

  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null),
  );

  testWidgets(
    'Core does not load rules until settings is opened and exposes rule management',
    (tester) async {
      final rules = _Rules();
      await tester.pumpWidget(OmniFlowCoreApp(repository: rules));
      await tester.pumpAndSettle();
      expect(rules.reads, 0);
      await tester.tap(find.text('搜索来源与规则'));
      await tester.pumpAndSettle();
      expect(find.byType(SearchConfigurationSurface), findsOneWidget);
      expect(rules.reads, 1);
      final manage = find.text('编辑来源、URL 与规则备份');
      await tester.ensureVisible(manage);
      await tester.tap(manage);
      await tester.pumpAndSettle();
      expect(find.byType(RuleManagerPage), findsOneWidget);
    },
  );

  testWidgets(
    'native search configuration is displayed before acknowledging its request',
    (tester) async {
      pending = {
        'schemaVersion': 1,
        'requestId': 'core:1',
        'destination': 'search_config',
      };
      await tester.pumpWidget(
        OmniFlowCoreApp(
          repository: _Rules(),
          workspaceBridge: WorkspaceBridge(channel),
        ),
      );
      expect(acknowledgements, isEmpty);
      await tester.pump();
      await tester.pumpAndSettle();
      expect(find.byType(SearchConfigurationSurface), findsOneWidget);
      expect(acknowledgements, ['core:1']);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Core preserves a missing business launch until a successful explicit retry',
    (tester) async {
      pending = {
        'schemaVersion': 1,
        'requestId': 'core:2',
        'destination': 'todos',
      };
      final bridge = WorkspaceBridge(channel);
      await tester.pumpWidget(
        OmniFlowCoreApp(repository: _Rules(), workspaceBridge: bridge),
      );
      await tester.pump();
      await tester.pumpAndSettle();
      expect(acknowledgements, isEmpty);
      expect(pending?['requestId'], 'core:2');
      expect(find.textContaining('请求的入口尚未就绪'), findsOneWidget);
      hostAvailable = true;
      final retry = bridge.retry();
      await tester.pumpAndSettle();
      await retry;
      expect(acknowledgements, ['core:2']);
      expect(pending, isNull);
      await tester.pumpWidget(const SizedBox());
    },
  );

  for (final target in [
    {'destination': 'info_hub', 'moduleId': 'rss', 'route': 'feeds'},
    {'destination': 'todos', 'moduleId': 'todo', 'route': 'list'},
    {
      'destination': 'todos',
      'moduleId': 'todo',
      'route': 'detail',
      'todoItemId': '123e4567-e89b-12d3-a456-426614174000',
    },
    {'destination': 'action_hub', 'moduleId': 'actions', 'route': 'review'},
    {'destination': 'ai_handoff', 'moduleId': 'ai', 'route': 'chat'},
  ]) {
    testWidgets(
      'Core forwards ${target['moduleId']}/${target['route']} by native mailbox identity',
      (tester) async {
        hostAvailable = true;
        pending = {
          'schemaVersion': 1,
          'requestId': 'hosted:1',
          'destination': target['destination'],
          if (target.containsKey('todoItemId'))
            'todoItemId': target['todoItemId'],
          if (target['moduleId'] == 'ai') ...{
            'aiInput': '只允许原生邮箱保存的输入',
            'aiRequestId': 'router-ai-123e4567-e89b-12d3-a456-426614174000',
            'aiAutoSendAllowed': true,
          },
        };
        await tester.pumpWidget(
          OmniFlowCoreApp(
            repository: _Rules(),
            workspaceBridge: WorkspaceBridge(channel),
          ),
        );
        expect(acknowledgements, isEmpty);
        await tester.pump();
        await tester.pumpAndSettle();
        expect(hostRequests, [
          {
            'workspaceRequestId': 'hosted:1',
            'moduleId': target['moduleId'],
            'route': target['route'],
          },
        ]);
        expect(acknowledgements, ['hosted:1']);
        await tester.pumpWidget(const SizedBox());
      },
    );
  }

  for (final target in const {
    'search_permissions': '权限与系统交互',
    'modules': '模块中心',
  }.entries) {
    testWidgets('search menu opens ${target.key} before exact ACK', (
      tester,
    ) async {
      pending = {
        'schemaVersion': 1,
        'requestId': 'menu:1',
        'destination': target.key,
      };
      await tester.pumpWidget(
        OmniFlowCoreApp(
          repository: _Rules(),
          workspaceBridge: WorkspaceBridge(channel),
        ),
      );
      expect(acknowledgements, isEmpty);
      await tester.pump();
      await tester.pumpAndSettle();
      expect(find.text(target.value), findsOneWidget);
      expect(acknowledgements, ['menu:1']);
      expect(hostRequests, isEmpty);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('Core never acknowledges an unsupported native destination', (
    tester,
  ) async {
    hostAvailable = true;
    pending = {
      'schemaVersion': 1,
      'requestId': 'unknown:1',
      'destination': 'unsupported',
    };
    await tester.pumpWidget(
      OmniFlowCoreApp(
        repository: _Rules(),
        workspaceBridge: WorkspaceBridge(channel),
      ),
    );
    await tester.pump();
    await tester.pumpAndSettle();
    expect(hostRequests, isEmpty);
    expect(acknowledgements, isEmpty);
    expect(pending?['requestId'], 'unknown:1');
    await tester.pumpWidget(const SizedBox());
  });
}
