import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/ai_chat_controller.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/design/omniflow_theme.dart';
import 'package:omniflow/src/pages/ai_chat_page.dart';

class _MemoryHistory implements AiHistoryStore {
  AiChatData value = const AiChatData();
  bool failWrites = false;
  @override
  Future<AiChatData> load() async => AiChatData.fromJson(value.toJson());
  @override
  Future<void> save(AiChatData data) async {
    if (failWrites) throw StateError('save failed');
    value = AiChatData.fromJson(data.toJson());
  }
}

class _UiApi implements AiChatApi {
  _UiApi({this.streaming = false});
  final bool streaming;
  final Completer<void> started = Completer<void>();
  final Completer<void> release = Completer<void>();
  int tests = 0;

  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) async {
    onDelta('真实流片段');
    if (!started.isCompleted) started.complete();
    if (streaming) await release.future;
    cancelToken.throwIfCancelled();
    onDelta(' 完成');
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {
    tests++;
  }
}

void main() {
  testWidgets(
    'save failure retains composer and retry saves one user message',
    (tester) async {
      final store = _MemoryHistory();
      final api = _UiApi();
      final controller = AiChatController(historyStore: store, api: api);
      await controller.load();
      await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
      store.failWrites = true;
      await tester.pumpWidget(
        MaterialApp(home: AiChatPage(controller: controller)),
      );
      await tester.pumpAndSettle();
      await tester.enterText(find.byKey(const Key('ai-compose')), '不要丢失原文');
      await tester.pump();
      await tester.tap(find.byKey(const Key('ai-send')));
      await tester.pumpAndSettle();
      expect(api.started.isCompleted, isFalse);
      expect(
        tester
            .widget<TextField>(find.byKey(const Key('ai-compose')))
            .controller!
            .text,
        '不要丢失原文',
      );
      expect(find.textContaining('保存聊天历史失败'), findsOneWidget);
      store.failWrites = false;
      await tester.tap(find.byKey(const Key('ai-send')));
      await tester.pumpAndSettle();
      expect(api.started.isCompleted, isTrue);
      expect(
        tester
            .widget<TextField>(find.byKey(const Key('ai-compose')))
            .controller!
            .text,
        isEmpty,
      );
      expect(
        store.value.conversations.single.messages
            .where((m) => m.role == AiRole.user)
            .length,
        1,
      );
      await tester.pumpWidget(const SizedBox());
      controller.dispose();
    },
  );

  testWidgets('slow completion does not erase newly typed composer text', (
    tester,
  ) async {
    final api = _UiApi(streaming: true);
    final controller = AiChatController(
      historyStore: _MemoryHistory(),
      api: api,
    );
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
    await tester.pumpWidget(
      MaterialApp(home: AiChatPage(controller: controller)),
    );
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('ai-compose')), '第一条');
    await tester.pump();
    await tester.tap(find.byKey(const Key('ai-send')));
    for (var i = 0; i < 30 && !api.started.isCompleted; i++) {
      await tester.pump(const Duration(milliseconds: 10));
    }
    expect(api.started.isCompleted, isTrue);
    await tester.enterText(find.byKey(const Key('ai-compose')), '下一条草稿');
    api.release.complete();
    await tester.pumpAndSettle();
    expect(
      tester
          .widget<TextField>(find.byKey(const Key('ai-compose')))
          .controller!
          .text,
      '下一条草稿',
    );
    expect(controller.selectedConversation!.messages.first.content, '第一条');
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
  });

  testWidgets('Router query pre-fills chat without any implicit API call', (
    tester,
  ) async {
    final api = _UiApi();
    final controller = AiChatController(
      historyStore: _MemoryHistory(),
      api: api,
    );
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'test');
    await tester.pumpWidget(
      MaterialApp(
        theme: OmniFlowTheme.build(Brightness.light),
        home: AiChatPage(
          controller: controller,
          initialComposerText: '请解释圆锥曲线中的切线',
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('请解释圆锥曲线中的切线'), findsOneWidget);
    expect(controller.selectedConversation, isNull);
    expect(api.started.isCompleted, isFalse);
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
    expect(tester.takeException(), isNull);
  });

  testWidgets('chat screen shows streamed tokens then Stop interrupts', (
    tester,
  ) async {
    final api = _UiApi(streaming: true);
    final controller = AiChatController(
      historyStore: _MemoryHistory(),
      api: api,
    );
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'test');
    await tester.pumpWidget(
      MaterialApp(
        theme: OmniFlowTheme.build(Brightness.light),
        home: AiChatPage(controller: controller),
      ),
    );
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('ai-compose')), '你好');
    // Text changes schedule the rebuild which enables the send button.
    await tester.pump();
    expect(
      tester.widget<IconButton>(find.byKey(const Key('ai-send'))).onPressed,
      isNotNull,
    );
    await tester.tap(find.byKey(const Key('ai-send')));
    // Bounded fake-async pump: awaiting an uncompleted external Future without
    // pumping can deadlock the widget test until the global 10-minute timeout.
    // If the request never starts, fail at the exact assertion instead.
    for (var frame = 0; frame < 30 && !api.started.isCompleted; frame++) {
      await tester.pump(const Duration(milliseconds: 10));
    }
    expect(
      api.started.isCompleted,
      isTrue,
      reason: 'streaming API was not entered',
    );
    await tester.pump();
    expect(find.text('真实流片段'), findsOneWidget);
    expect(find.byKey(const Key('ai-stop')), findsOneWidget);
    await tester.tap(find.byKey(const Key('ai-stop')));
    api.release.complete();
    await tester.pumpAndSettle();
    expect(find.text('真实流片段 完成'), findsNothing);
    expect(find.text('已停止 · 可手动重试'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'settings dialog accepts API config and performs connection test',
    (tester) async {
      final api = _UiApi();
      final controller = AiChatController(
        historyStore: _MemoryHistory(),
        api: api,
      );
      await controller.load();
      await tester.pumpWidget(
        MaterialApp(
          theme: OmniFlowTheme.build(Brightness.light),
          home: AiChatPage(controller: controller),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('ai-open-settings')));
      await tester.pumpAndSettle();
      expect(find.text('AI 模型设置'), findsOneWidget);
      await tester.enterText(find.byKey(const Key('ai-model')), 'custom-model');
      await tester.enterText(find.byKey(const Key('ai-api-key')), 'test-key');
      await tester.tap(find.byKey(const Key('ai-test-connection')));
      await tester.pumpAndSettle();
      expect(api.tests, 1);
      expect(find.textContaining('连接成功'), findsOneWidget);
      await tester.tap(find.byKey(const Key('ai-save-settings')));
      await tester.pumpAndSettle();
      expect(controller.settings.model, 'custom-model');
      expect(controller.hasApiKey, isTrue);
      await tester.pumpWidget(const SizedBox());
      controller.dispose();
    },
  );

  testWidgets('session switching, delete confirmation and retry are visible', (
    tester,
  ) async {
    final controller = AiChatController(
      historyStore: _MemoryHistory(),
      api: _UiApi(),
    );
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'test');
    await controller.send('会话一');
    await tester.pumpWidget(
      MaterialApp(
        theme: OmniFlowTheme.build(Brightness.dark),
        home: AiChatPage(controller: controller),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('真实流片段 完成'), findsOneWidget);
    await tester.tap(find.byTooltip('新建会话'));
    await tester.pumpAndSettle();
    expect(controller.data.conversations.length, 2);
    expect(find.text('开始一段新对话'), findsOneWidget);
    await tester.tap(find.byIcon(Icons.menu));
    await tester.pumpAndSettle();
    expect(find.text('会话一'), findsWidgets);
    await tester.tap(find.byTooltip('删除会话 会话一'));
    await tester.pumpAndSettle();
    expect(find.text('删除会话？'), findsOneWidget);
    await tester.tap(find.text('删除'));
    await tester.pumpAndSettle();
    expect(controller.data.conversations.length, 1);
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
  });
}
