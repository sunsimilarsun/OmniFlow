import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/pages/mail_compose_page.dart';
import 'package:omniflow/src/services/mail_composition.dart';

Future<void> _openValidDraft(
  WidgetTester tester,
  Future<void> Function(MailComposition) onSend,
) async {
  await tester.pumpWidget(
    MaterialApp(
      home: Builder(
        builder: (context) => Scaffold(
          body: FilledButton(
            onPressed: () => Navigator.of(context).push<void>(
              MaterialPageRoute(
                builder: (_) =>
                    MailComposePage(provider: 'Gmail', onSend: onSend),
              ),
            ),
            child: const Text('Inbox test root'),
          ),
        ),
      ),
    ),
  );
  await tester.tap(find.text('Inbox test root'));
  await tester.pumpAndSettle();
  await tester.enterText(find.byType(TextField).at(0), 'valid@example.com');
  await tester.enterText(find.byType(TextField).at(1), 'Subject');
  await tester.enterText(find.byType(TextField).at(2), 'Body');
  await tester.ensureVisible(find.text('发送邮件'));
}

VoidCallback _buttonAction(WidgetTester tester, String label) {
  final button = find.ancestor(
    of: find.text(label),
    matching: find.byWidgetPredicate((widget) => widget is ButtonStyleButton),
  );
  return tester.widget<ButtonStyleButton>(button.first).onPressed!;
}

void main() {
  testWidgets('same-frame repeated submit confirms and sends only once', (
    tester,
  ) async {
    var calls = 0;
    final completion = Completer<void>();
    await _openValidDraft(tester, (_) async {
      calls++;
      await completion.future;
    });
    // Model already-queued callbacks before the disabled button is rebuilt.
    final submit = _buttonAction(tester, '发送邮件');
    submit();
    submit();
    await tester.pumpAndSettle();
    expect(find.byType(AlertDialog, skipOffstage: false), findsOneWidget);
    expect(calls, 0);

    await tester.tap(find.text('确认发送'));
    await tester.pump();
    expect(calls, 1);
    submit();
    await tester.pump(const Duration(milliseconds: 100));
    expect(calls, 1);

    completion.complete();
    await tester.pumpAndSettle();
    expect(calls, 1);
    expect(find.byType(MailComposePage), findsNothing);
    expect(find.text('Inbox test root'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('repeated confirmation cannot pop the sending composer', (
    tester,
  ) async {
    var calls = 0;
    final completion = Completer<void>();
    await _openValidDraft(tester, (_) async {
      calls++;
      await completion.future;
    });
    await tester.tap(find.text('发送邮件'));
    await tester.pumpAndSettle();
    final confirm = _buttonAction(tester, '确认发送');
    confirm();
    confirm();
    await tester.pump(const Duration(milliseconds: 400));
    expect(calls, 1);
    expect(find.byType(MailComposePage), findsOneWidget);
    expect(tester.takeException(), isNull);

    completion.complete();
    await tester.pumpAndSettle();
    expect(calls, 1);
    expect(find.byType(MailComposePage), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'one confirmed intent cannot accept a second queued confirmation',
    (tester) async {
      var calls = 0;
      final completion = Completer<void>();
      await _openValidDraft(tester, (_) async {
        calls++;
        await completion.future;
      });
      final submit = _buttonAction(tester, '发送邮件');
      submit();
      submit();
      await tester.pumpAndSettle();
      await tester.tap(find.text('确认发送').last);
      await tester.pump();
      expect(calls, 1);
      completion.complete();
      await tester.pumpAndSettle();
      expect(calls, 1);
      expect(find.byType(MailComposePage), findsNothing);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('disposing during confirmation never starts a send', (
    tester,
  ) async {
    var calls = 0;
    await _openValidDraft(tester, (_) async {
      calls++;
    });
    await tester.tap(find.text('发送邮件'));
    await tester.pumpAndSettle();
    expect(find.byType(AlertDialog), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    expect(calls, 0);
    expect(tester.takeException(), isNull);
  });

  testWidgets('disposing during pending send ignores its late completion', (
    tester,
  ) async {
    var calls = 0;
    final completion = Completer<void>();
    await _openValidDraft(tester, (_) async {
      calls++;
      await completion.future;
    });
    await tester.tap(find.text('发送邮件'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认发送'));
    await tester.pump();
    expect(calls, 1);
    await tester.pumpWidget(const SizedBox());
    completion.complete();
    await tester.pumpAndSettle();
    expect(calls, 1);
    expect(tester.takeException(), isNull);
  });

  testWidgets('late send completion never pops a replacement workspace', (
    tester,
  ) async {
    var calls = 0;
    final completion = Completer<void>();
    await _openValidDraft(tester, (_) async {
      calls++;
      await completion.future;
    });
    final navigator = tester.state<NavigatorState>(find.byType(Navigator));
    await tester.tap(find.text('发送邮件'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认发送'));
    await tester.pump();
    expect(calls, 1);
    navigator.pushReplacement<void, void>(
      MaterialPageRoute(
        builder: (_) => const Scaffold(body: Text('Replacement workspace')),
      ),
    );
    await tester.pump(const Duration(milliseconds: 50));
    completion.complete();
    await tester.pumpAndSettle();
    expect(calls, 1);
    expect(find.text('Replacement workspace'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'sending requires valid fields and a second explicit confirmation',
    (tester) async {
      var sent = 0;
      MailComposition? outgoing;
      await tester.pumpWidget(
        MaterialApp(
          home: MailComposePage(
            provider: 'Gmail',
            onSend: (draft) async {
              sent++;
              outgoing = draft;
            },
          ),
        ),
      );

      await tester.tap(find.text('发送邮件'));
      await tester.pump();
      expect(find.textContaining('请输入 1–20 个有效邮箱地址'), findsOneWidget);
      expect(sent, 0);

      await tester.enterText(find.byType(TextField).at(0), 'user@example.com');
      await tester.enterText(find.byType(TextField).at(1), 'Hi');
      await tester.enterText(find.byType(TextField).at(2), 'Plain text body');
      await tester.ensureVisible(find.text('发送邮件'));
      await tester.tap(find.text('发送邮件'));
      await tester.pumpAndSettle();

      expect(find.text('确认发送这封邮件？'), findsOneWidget);
      expect(sent, 0);

      await tester.tap(find.text('返回修改'));
      await tester.pumpAndSettle();
      expect(sent, 0);

      await tester.tap(find.text('发送邮件'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('确认发送'));
      await tester.pumpAndSettle();
      expect(sent, 1);
      expect(outgoing!.recipients, ['user@example.com']);
    },
  );

  testWidgets('transport failure preserves editable draft and does not retry', (
    tester,
  ) async {
    var calls = 0;
    await tester.pumpWidget(
      MaterialApp(
        home: MailComposePage(
          provider: 'Outlook',
          onSend: (_) async {
            calls++;
            throw const FormatException('simulated network failure');
          },
        ),
      ),
    );
    await tester.enterText(find.byType(TextField).at(0), 'valid@example.com');
    await tester.enterText(find.byType(TextField).at(1), 'Subject');
    await tester.enterText(find.byType(TextField).at(2), 'Body');
    await tester.ensureVisible(find.text('发送邮件'));
    await tester.tap(find.text('发送邮件'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认发送'));
    await tester.pumpAndSettle();

    expect(calls, 1);
    expect(find.textContaining('发送结果未知'), findsOneWidget);
    expect(find.text('发送邮件'), findsOneWidget);
    expect(find.text('Body'), findsOneWidget);
  });
}
