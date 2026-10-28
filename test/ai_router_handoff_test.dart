import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/ai_chat_controller.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/native_router_chat_draft_store.dart';
import 'package:omniflow/src/ai/router_chat_handoff_controller.dart';
import 'package:omniflow/src/pages/ai_chat_page.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';

/// A channel-level journal fixture, including CAS and body-free terminal
/// envelopes. Production always uses the native SharedPreferences journal;
/// native persistence/permit tests separately exercise that implementation.
class _Journal {
  final records = <String, Map<String, Object?>>{};
  final writes = <String>[];
  int sequence = 0;
  bool failClaim = false;
  bool loseClaimAck = false;
  bool failAcknowledgement = false;
  Future<void> Function()? beforeClaim;

  void seed(String id, String text, {String state = 'pending'}) {
    records[id] = {
      'requestId': id,
      'revision': 1,
      'state': state,
      'rawInput': text,
      'createdAt': DateTime.utc(2026, 10, 28).toIso8601String(),
      'sourceScreen': 'router',
    };
  }

  Future<Object?> handle(MethodCall call) async {
    final args = call.arguments == null
        ? <Object?, Object?>{}
        : call.arguments as Map;
    final id = args['requestId'] as String?;
    switch (call.method) {
      case 'readRouterAiDraft':
        return records[id] == null
            ? null
            : Map<String, Object?>.from(records[id]!);
      case 'listRouterAiDrafts':
        return records.values.map(Map<String, Object?>.from).toList();
      case 'createRouterAiDraft':
        final nextId = 'router-ai-created-${++sequence}';
        seed(nextId, args['rawInput'] as String);
        final superseded = records[args['supersedesRequestId']];
        if (superseded != null &&
            const ['pending', 'blocked'].contains(superseded['state'])) {
          superseded['state'] = 'cancelled';
          superseded['rawInput'] = null;
          superseded['revision'] = (superseded['revision'] as int) + 1;
        }
        return Map<String, Object?>.from(records[nextId]!);
      case 'writeRouterAiDraft':
        final state = args['state'] as String;
        if (state == 'dispatchReserved') {
          await beforeClaim?.call();
          if (failClaim) throw PlatformException(code: 'WRITE_FAILED');
        }
        if (state == 'acknowledged' && failAcknowledgement) {
          throw PlatformException(code: 'WRITE_FAILED');
        }
        final record = records[id];
        if (record == null || record['revision'] != args['expectedRevision']) {
          throw PlatformException(code: 'DRAFT_CONFLICT');
        }
        if (state == 'dispatchReserved' && record['state'] != 'pending') {
          throw PlatformException(code: 'INVALID_TRANSITION');
        }
        if (state == 'pending')
          throw PlatformException(code: 'INVALID_TRANSITION');
        record['state'] = state;
        record['revision'] = (record['revision'] as int) + 1;
        record.remove('failureCode');
        record.remove('deliveredMessageId');
        if (args['failureCode'] != null)
          record['failureCode'] = args['failureCode'];
        if (args['deliveredMessageId'] != null)
          record['deliveredMessageId'] = args['deliveredMessageId'];
        if (state == 'acknowledged' || state == 'cancelled')
          record['rawInput'] = null;
        writes.add(state);
        if (state == 'dispatchReserved' && loseClaimAck) {
          throw PlatformException(code: 'ACK_LOST');
        }
        return Map<String, Object?>.from(record);
      default:
        throw MissingPluginException(call.method);
    }
  }
}

class _Api implements AiChatApi {
  final calls = <List<AiPromptMessage>>[];
  Future<void> Function()? beforeComplete;
  bool fail = false;
  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) async {
    calls.add(messages);
    await beforeComplete?.call();
    if (fail) throw const AiApiException(AiApiErrorKind.network, '连接失败');
    cancelToken.throwIfCancelled();
    onDelta('answer');
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

class _FaultHistory extends PreferencesAiHistoryStore {
  bool failBefore = false;
  bool failAfter = false;
  @override
  Future<AiChatData> update(
    AiChatData Function(AiChatData current) change,
  ) async {
    if (failBefore) throw StateError('history write failed');
    final saved = await super.update(change);
    if (failAfter) throw StateError('history write ACK lost');
    return saved;
  }
}

Future<void> _pumpUntil(WidgetTester tester, bool Function() condition) async {
  for (var i = 0; i < 80 && !condition(); i++) {
    await tester.pump(const Duration(milliseconds: 10));
  }
  expect(condition(), isTrue, reason: 'bounded handoff phase did not complete');
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(NativeRouterChatDraftStore.channelName);
  late _Journal journal;
  setUp(() {
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
    journal = _Journal();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, journal.handle);
    addTearDown(
      () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null),
    );
  });

  Future<AiChatController> chat(_Api api, {bool key = true}) async {
    final controller = AiChatController(
      historyStore: PreferencesAiHistoryStore(),
      api: api,
    );
    await controller.load();
    if (key)
      await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
    addTearDown(controller.dispose);
    return controller;
  }

  test(
    'B07 persistence failure after native claim keeps draft unknown and never auto-replays',
    () async {
      journal.seed('b07-failed', '保留失败原文');
      final history = _FaultHistory(), api = _Api();
      final controller = AiChatController(historyStore: history, api: api);
      await controller.load();
      await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
      addTearDown(controller.dispose);
      history.failBefore = true;
      final handoff = RouterChatHandoffController(chat: controller);
      expect(
        (await handoff.open('b07-failed', sendIfPending: true)).status,
        RouterChatHandoffStatus.uncertain,
      );
      expect(journal.records['b07-failed']!['state'], 'deliveryUnknown');
      expect(journal.records['b07-failed']!['rawInput'], '保留失败原文');
      history.failBefore = false;
      await handoff.open('b07-failed', sendIfPending: true);
      expect(api.calls, isEmpty);
      expect(await controller.receiptForRequest('b07-failed'), isNull);
    },
  );

  test('lost B07 write ACK is reconciled without any provider call', () async {
    journal.seed('b07-ack-lost', '保留未知原文');
    final history = _FaultHistory(), api = _Api();
    final controller = AiChatController(historyStore: history, api: api);
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
    addTearDown(controller.dispose);
    history.failAfter = true;
    final handoff = RouterChatHandoffController(chat: controller);
    await handoff.open('b07-ack-lost', sendIfPending: true);
    history.failAfter = false;
    final recovered = await handoff.open('b07-ack-lost', sendIfPending: true);
    expect(recovered.receipt!.state, AiSendState.deliveryUnknown);
    expect(api.calls, isEmpty);
    expect(journal.records['b07-ack-lost']!['state'], 'acknowledged');
    expect(controller.selectedConversation!.messages.first.content, '保留未知原文');
  });

  test(
    'network failure preserves saved input and recovery only opens the unknown attempt',
    () async {
      const original = ' \n网络失败仍保留 😀\n ';
      journal.seed('network-failed', original);
      final api = _Api()..fail = true;
      final controller = await chat(api);
      final handoff = RouterChatHandoffController(chat: controller);
      final failed = await handoff.open('network-failed', sendIfPending: true);
      expect(failed.receipt!.state, AiSendState.deliveryUnknown);
      expect(failed.status, RouterChatHandoffStatus.saved);
      expect(controller.selectedConversation!.messages.first.content, original);
      expect(api.calls.single.single.content, original);
      final recovered = await handoff.open(
        'network-failed',
        sendIfPending: true,
      );
      expect(recovered.receipt!.attemptId, failed.receipt!.attemptId);
      expect(api.calls.length, 1);
    },
  );

  test(
    'native CAS precedes B07 reservation and one automatic request uses an isolated conversation',
    () async {
      journal.seed('router-ai-one', '解释双曲线渐近线');
      final api = _Api(), controller = await chat(_Api());
      await controller.send('previous private history');
      final actual = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: api,
      );
      await actual.load();
      await actual.saveSettings(const AiModelSettings(), newApiKey: 'key');
      addTearDown(actual.dispose);
      api.beforeComplete = () async {
        expect(journal.records['router-ai-one']!['state'], 'dispatchReserved');
        expect(
          (await actual.receiptForRequest('router-ai-one'))!.state,
          AiSendState.deliveryUnknown,
        );
      };
      final result = await RouterChatHandoffController(
        chat: actual,
      ).open('router-ai-one', sendIfPending: true, expectedInput: '解释双曲线渐近线');
      expect(result.status, RouterChatHandoffStatus.complete);
      expect(api.calls.single.length, 1);
      expect(api.calls.single.single.content, '解释双曲线渐近线');
      expect(actual.data.conversations.length, 2);
      expect(journal.records['router-ai-one']!['state'], 'acknowledged');
      expect(journal.records['router-ai-one']!['rawInput'], isNull);
      expect(
        journal.records['router-ai-one']!['deliveredMessageId'],
        result.receipt!.userMessageId,
      );
      final repeated = await RouterChatHandoffController(
        chat: actual,
      ).open('router-ai-one', sendIfPending: true);
      expect(repeated.receipt!.userMessageId, result.receipt!.userMessageId);
      expect(api.calls.length, 1);
    },
  );

  test(
    'recovered pending and claimed/unknown/missing requests never auto-send',
    () async {
      final api = _Api(), controller = await chat(_Api());
      final actual = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: api,
      );
      await actual.load();
      await actual.saveSettings(const AiModelSettings(), newApiKey: 'key');
      addTearDown(actual.dispose);
      final handoff = RouterChatHandoffController(chat: actual);
      journal.seed('pending', '计算椭圆离心率');
      expect(
        (await handoff.open('pending', sendIfPending: false)).status,
        RouterChatHandoffStatus.pendingReview,
      );
      for (final state in ['dispatchReserved', 'deliveryUnknown']) {
        journal.seed(state, '计算椭圆离心率', state: state);
        expect(
          (await handoff.open(state, sendIfPending: true)).status,
          RouterChatHandoffStatus.uncertain,
        );
      }
      expect(
        (await handoff.open('missing', sendIfPending: true)).status,
        RouterChatHandoffStatus.blocked,
      );
      expect(api.calls, isEmpty);
      expect(journal.writes, isEmpty);
      expect(controller.ready, isTrue);
    },
  );

  test(
    'missing Key preserves native pending text and does not reserve',
    () async {
      journal.seed('no-key', '请保留这个问题');
      final api = _Api(), controller = await chat(api, key: false);
      final result = await RouterChatHandoffController(
        chat: controller,
      ).open('no-key', sendIfPending: true);
      expect(result.status, RouterChatHandoffStatus.missingKey);
      expect(journal.records['no-key']!['state'], 'pending');
      expect(journal.records['no-key']!['rawInput'], '请保留这个问题');
      expect(api.calls, isEmpty);
      expect(journal.writes, isEmpty);
    },
  );

  test(
    'failed and unacknowledged native reservations never call B07',
    () async {
      final api = _Api(), controller = await chat(_Api());
      final actual = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: api,
      );
      await actual.load();
      await actual.saveSettings(const AiModelSettings(), newApiKey: 'key');
      addTearDown(actual.dispose);
      final handoff = RouterChatHandoffController(chat: actual);
      journal.seed('write-failed', '原文一');
      journal.failClaim = true;
      expect(
        (await handoff.open('write-failed', sendIfPending: true)).status,
        RouterChatHandoffStatus.uncertain,
      );
      expect(journal.records['write-failed']!['state'], 'pending');
      journal.failClaim = false;
      journal.loseClaimAck = true;
      journal.seed('ack-lost', '原文二');
      await handoff.open('ack-lost', sendIfPending: true);
      journal.loseClaimAck = false;
      await handoff.open('ack-lost', sendIfPending: true);
      expect(journal.records['ack-lost']!['state'], 'dispatchReserved');
      expect(api.calls, isEmpty);
      expect(await controller.receiptForRequest('ack-lost'), isNull);
    },
  );

  test(
    'lost native final ACK reconciles the saved message without repeating HTTP',
    () async {
      journal.seed('finish-ack-lost', '解释函数单调性');
      final api = _Api(), controller = await chat(api);
      final handoff = RouterChatHandoffController(chat: controller);
      journal.failAcknowledgement = true;
      expect(
        (await handoff.open('finish-ack-lost', sendIfPending: true)).status,
        RouterChatHandoffStatus.uncertain,
      );
      journal.failAcknowledgement = false;
      final recovered = await handoff.open(
        'finish-ack-lost',
        sendIfPending: false,
      );
      expect(recovered.status, RouterChatHandoffStatus.complete);
      expect(api.calls.length, 1);
      expect(journal.records['finish-ack-lost']!['rawInput'], isNull);
    },
  );

  test(
    'retired request cannot replay even from a stale native pending snapshot',
    () async {
      journal.seed('retired', '删除这个问题');
      final api = _Api(), controller = await chat(api);
      final handoff = RouterChatHandoffController(chat: controller);
      await handoff.open('retired', sendIfPending: true);
      await controller.deleteConversation(controller.selectedConversation!.id);
      journal.seed('retired', '删除这个问题'); // stale restored envelope
      expect(
        (await handoff.open('retired', sendIfPending: true)).status,
        RouterChatHandoffStatus.blocked,
      );
      expect(api.calls.length, 1);
      expect(controller.data.conversations, isEmpty);
    },
  );

  test(
    'finite commands and changed raw input cannot take the automatic chat path',
    () async {
      final api = _Api(), controller = await chat(api);
      final handoff = RouterChatHandoffController(chat: controller);
      journal.seed('command', '打开微信');
      expect(
        (await handoff.open('command', sendIfPending: true)).status,
        RouterChatHandoffStatus.blocked,
      );
      journal.seed('changed', '原始问题');
      expect(
        (await handoff.open(
          'changed',
          sendIfPending: true,
          expectedInput: '修改后的问题',
        )).status,
        RouterChatHandoffStatus.pendingReview,
      );
      expect(api.calls, isEmpty);
      expect(journal.writes, isEmpty);
    },
  );

  test(
    'two coordinator instances compete through native CAS and send once',
    () async {
      journal.seed('shared-native', '共同请求');
      final apiA = _Api(), apiB = _Api();
      final a = await chat(apiA), b = await chat(apiB);
      await Future.wait([
        RouterChatHandoffController(
          chat: a,
        ).open('shared-native', sendIfPending: true),
        RouterChatHandoffController(
          chat: b,
        ).open('shared-native', sendIfPending: true),
      ]);
      expect(apiA.calls.length + apiB.calls.length, 1);
      expect(
        (await PreferencesAiHistoryStore().load()).conversations.length,
        1,
      );
    },
  );

  testWidgets(
    'fresh page sends once while a recovery page only presents pending input',
    (tester) async {
      journal.seed('fresh-page', '自动单次提问');
      final api = _Api(), controller = await chat(api);
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(
            controller: controller,
            routerRequestId: 'fresh-page',
            autoSendRouterDraft: true,
          ),
        ),
      );
      await _pumpUntil(
        tester,
        () => journal.records['fresh-page']!['state'] == 'acknowledged',
      );
      await tester.pumpAndSettle();
      expect(api.calls.length, 1);
      expect(
        tester
            .widget<TextField>(find.byKey(const Key('ai-compose')))
            .controller!
            .text,
        isEmpty,
      );
      await tester.pumpWidget(const SizedBox());
      journal.seed('recovered-page', '恢复后需手动发送');
      final next = await chat(api);
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(controller: next, routerRequestId: 'recovered-page'),
        ),
      );
      await tester.pumpAndSettle();
      expect(api.calls.length, 1);
      expect(
        tester
            .widget<TextField>(find.byKey(const Key('ai-compose')))
            .controller!
            .text,
        '恢复后需手动发送',
      );
      await tester.tap(find.byKey(const Key('ai-send')));
      await tester.pumpAndSettle();
      expect(api.calls.length, 2);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'editing a restored draft creates a new native identity before sending',
    (tester) async {
      journal.seed('editable', '旧问题');
      final api = _Api(), controller = await chat(api);
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(controller: controller, routerRequestId: 'editable'),
        ),
      );
      await tester.pumpAndSettle();
      await tester.enterText(find.byKey(const Key('ai-compose')), '修改后的新问题');
      await tester.pump();
      await tester.tap(find.byKey(const Key('ai-send')));
      await tester.pumpAndSettle();
      expect(api.calls.single.single.content, '修改后的新问题');
      expect(journal.records['editable']!['state'], 'cancelled');
      expect(journal.records['editable']!['rawInput'], isNull);
      expect(journal.records['router-ai-created-1']!['state'], 'acknowledged');
      expect(await controller.receiptForRequest('editable'), isNull);
      expect(
        await controller.receiptForRequest('router-ai-created-1'),
        isNotNull,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'editing while native reservation waits cancels automatic sending',
    (tester) async {
      journal.seed('edit-race', '初始问题');
      final entered = Completer<void>(), release = Completer<void>();
      journal.beforeClaim = () async {
        entered.complete();
        await release.future;
      };
      final api = _Api(), controller = await chat(api);
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(
            controller: controller,
            routerRequestId: 'edit-race',
            autoSendRouterDraft: true,
          ),
        ),
      );
      await _pumpUntil(tester, () => entered.isCompleted);
      await tester.enterText(find.byKey(const Key('ai-compose')), '用户修改');
      release.complete();
      await tester.pumpAndSettle();
      expect(api.calls, isEmpty);
      expect(journal.records['edit-race']!['state'], 'deliveryUnknown');
      expect(
        tester
            .widget<TextField>(find.byKey(const Key('ai-compose')))
            .controller!
            .text,
        '用户修改',
      );
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'saving a missing Key does not automatically resume a pending draft',
    (tester) async {
      journal.seed('key-added-later', '缺少Key保留原文');
      final api = _Api(), controller = await chat(api, key: false);
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(
            controller: controller,
            routerRequestId: 'key-added-later',
            autoSendRouterDraft: true,
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(journal.records['key-added-later']!['state'], 'pending');
      expect(controller.data.conversations, isEmpty);
      await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
      await tester.pumpAndSettle();
      expect(journal.records['key-added-later']!['state'], 'pending');
      expect(controller.data.conversations, isEmpty);
      expect(api.calls, isEmpty);
      await tester.tap(find.byKey(const Key('ai-send')));
      await tester.pumpAndSettle();
      expect(journal.records['key-added-later']!['state'], 'acknowledged');
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'editing into a command delegates to B09 review without chat HTTP',
    (tester) async {
      journal.seed('question-to-command', '普通问题');
      final api = _Api(), controller = await chat(api);
      final commands = <String>[];
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(
            controller: controller,
            routerRequestId: 'question-to-command',
            onReviewRouterCommand: commands.add,
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.enterText(find.byKey(const Key('ai-compose')), '打开微信');
      await tester.pump();
      await tester.tap(find.byKey(const Key('ai-send')));
      await tester.pumpAndSettle();
      expect(commands, ['打开微信']);
      expect(api.calls, isEmpty);
      expect(journal.records['router-ai-created-1']!['state'], 'blocked');
      expect(journal.records['question-to-command']!['state'], 'cancelled');
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'leaving during native claim preserves uncertainty without late HTTP',
    (tester) async {
      journal.seed('leave-during-claim', '页面关闭保留原文');
      final entered = Completer<void>(), release = Completer<void>();
      journal.beforeClaim = () async {
        entered.complete();
        await release.future;
      };
      final api = _Api(), controller = await chat(api);
      await tester.pumpWidget(
        MaterialApp(
          home: AiChatPage(
            controller: controller,
            routerRequestId: 'leave-during-claim',
            autoSendRouterDraft: true,
          ),
        ),
      );
      await _pumpUntil(tester, () => entered.isCompleted);
      await tester.pumpWidget(const SizedBox());
      release.complete();
      await tester.pumpAndSettle();
      expect(api.calls, isEmpty);
      expect(
        journal.records['leave-during-claim']!['state'],
        'deliveryUnknown',
      );
      expect(journal.records['leave-during-claim']!['rawInput'], '页面关闭保留原文');
      expect(tester.takeException(), isNull);
    },
  );

  test(
    'body-free terminal cancellation never becomes a new automatic request',
    () async {
      journal.seed('terminal-cancelled', 'discarded', state: 'cancelled');
      journal.records['terminal-cancelled']!['rawInput'] = null;
      final api = _Api(), controller = await chat(api);
      final result = await RouterChatHandoffController(
        chat: controller,
      ).open('terminal-cancelled', sendIfPending: true);
      expect(result.status, RouterChatHandoffStatus.uncertain);
      expect(api.calls, isEmpty);
      expect(journal.sequence, 0);
    },
  );
}
