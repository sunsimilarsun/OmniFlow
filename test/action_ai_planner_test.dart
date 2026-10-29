import 'dart:async';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_ai_planner.dart';
import 'package:omniflow/src/actions/action_core.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/action_planning_adapter.dart';
import 'package:omniflow/src/core/action_planning_port.dart';
import 'package:omniflow/src/ai/ai_credentials.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';

class _History implements AiHistoryStore {
  _History({this.hold});
  final Future<void>? hold;
  int reads = 0;
  @override
  Future<AiChatData> load() async {
    reads++;
    if (hold != null) await hold;
    return const AiChatData();
  }

  @override
  Future<void> save(AiChatData data) async {}
}

class _Credentials implements AiCredentialStore {
  _Credentials(this.key, {this.hold});
  final String? key;
  final Future<void>? hold;
  int reads = 0;
  @override
  Future<String?> read(String id) async {
    reads++;
    if (hold != null) await hold;
    return key;
  }

  @override
  Future<void> write(String id, String key) async {}
  @override
  Future<void> delete(String id) async {}
}

class _Api implements AiChatApi {
  _Api(this.payload);
  final String payload;
  List<AiPromptMessage>? lastMessages;
  int calls = 0;
  bool stall = false;
  Completer<void> barrier = Completer<void>();
  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) async {
    calls++;
    lastMessages = messages;
    if (stall) await barrier.future;
    cancelToken.throwIfCancelled();
    onDelta(payload);
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

ActionAiPlanner _planner({
  required AiChatApi api,
  required AiHistoryStore history,
  required AiCredentialStore credentials,
  ActionClock? clock,
}) => ActionAiPlanner(
  provider: AiActionPlanningAdapter(
    api: api,
    history: history,
    credentials: credentials,
    available: () async => true,
  ),
  clock: clock,
);

void main() {
  test('an unregistered AI provider is explicitly unavailable', () async {
    final planner = ActionAiPlanner();
    await expectLater(
      planner.serviceDescription(),
      throwsA(isA<ActionPlanningUnavailable>()),
    );
  });

  test('unconfirmed request never reads settings, keys or model', () async {
    final api = _Api('{}');
    final history = _History();
    final credentials = _Credentials('fixture-key');
    final planner = _planner(
      api: api,
      history: history,
      credentials: credentials,
    );
    await expectLater(
      planner.generate('复制abc'),
      throwsA(isA<ActionInputException>()),
    );
    expect(history.reads, 0);
    expect(credentials.reads, 0);
    expect(api.calls, 0);
  });

  test('disabled AI provider refuses before settings, keys or model', () async {
    final api = _Api('{}');
    final history = _History();
    final credentials = _Credentials('fixture-key');
    final planner = ActionAiPlanner(
      provider: AiActionPlanningAdapter(
        api: api,
        history: history,
        credentials: credentials,
        available: () async => false,
      ),
    );
    await expectLater(
      planner.generate('复制abc', userConfirmed: true),
      throwsA(isA<ActionPlanningUnavailable>()),
    );
    expect(history.reads, 0);
    expect(credentials.reads, 0);
    expect(api.calls, 0);
  });

  test(
    'AI planner sends only selected instruction, time and fixed system prompt',
    () async {
      final api = _Api('{"actionId":"copy_text","arguments":{"text":"abc"}}');
      final planner = _planner(
        api: api,
        history: _History(),
        credentials: _Credentials('fixture-key'),
        clock: () => DateTime(2026, 10, 27, 9),
      );
      final draft = await planner.generate('复制abc', userConfirmed: true);
      expect(draft.actionId, ActionIds.copy);
      expect(api.calls, 1);
      expect(api.lastMessages!.length, 2);
      expect(api.lastMessages!.last.content, contains('复制abc'));
      expect(api.lastMessages!.last.content, contains('2026-10-27'));
    },
  );
  test('absent credential never invokes provider', () async {
    final api = _Api('{}');
    final planner = _planner(
      api: api,
      history: _History(),
      credentials: _Credentials(null),
    );
    await expectLater(
      planner.generate('打开时钟', userConfirmed: true),
      throwsA(isA<ActionInputException>()),
    );
    expect(api.calls, 0);
  });
  test('injected malformed/unknown structured proposal is blocked', () async {
    final api = _Api('{"actionId":"shell","arguments":{"command":"rm"}}');
    final planner = _planner(
      api: api,
      history: _History(),
      credentials: _Credentials('fixture-key'),
    );
    await expectLater(
      planner.generate('执行危险程序', userConfirmed: true),
      throwsA(isA<ActionInputException>()),
    );
  });
  test(
    'cancel during history read never reads key or dispatches HTTP',
    () async {
      final gate = Completer<void>();
      final history = _History(hold: gate.future);
      final credentials = _Credentials('fixture-key');
      final api = _Api('{"actionId":"copy_text","arguments":{"text":"x"}}');
      final planner = _planner(
        api: api,
        history: history,
        credentials: credentials,
      );
      final task = planner.generate('复制x', userConfirmed: true);
      expect(planner.planning, isTrue);
      await Future<void>.delayed(Duration.zero);
      planner.cancel();
      gate.complete();
      await expectLater(task, throwsA(isA<AiApiException>()));
      expect(credentials.reads, 0);
      expect(api.calls, 0);
      expect(planner.planning, isFalse);
    },
  );

  test('cancel during credential read prevents late model request', () async {
    final gate = Completer<void>();
    final credentials = _Credentials('fixture-key', hold: gate.future);
    final api = _Api('{"actionId":"copy_text","arguments":{"text":"x"}}');
    final planner = _planner(
      api: api,
      history: _History(),
      credentials: credentials,
    );
    final task = planner.generate('复制x', userConfirmed: true);
    await Future<void>.delayed(Duration.zero);
    await Future<void>.delayed(Duration.zero);
    expect(credentials.reads, 1);
    planner.cancel();
    gate.complete();
    await expectLater(task, throwsA(isA<AiApiException>()));
    expect(api.calls, 0);
  });

  test(
    'stop cancels B07 token and cannot produce an actionable draft',
    () async {
      final api = _Api('{"actionId":"open_app","arguments":{"appName":"时钟"}}')
        ..stall = true;
      final planner = _planner(
        api: api,
        history: _History(),
        credentials: _Credentials('fixture-key'),
      );
      final task = planner.generate('打开时钟', userConfirmed: true);
      // Allow load and API dispatch to progress; then cancel the exact token.
      await Future<void>.delayed(Duration.zero);
      await Future<void>.delayed(Duration.zero);
      planner.cancel();
      api.barrier.complete();
      await expectLater(task, throwsA(isA<AiApiException>()));
    },
  );
}
