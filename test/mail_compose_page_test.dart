import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/pages/mail_compose_page.dart';
import 'package:omniflow/src/services/mail_composition.dart';

void main() {
  testWidgets('sending requires valid fields and a second explicit confirmation',
      (tester) async {
    var sent = 0;
    MailComposition? outgoing;
    await tester.pumpWidget(MaterialApp(
      home: MailComposePage(
        provider: 'Gmail',
        onSend: (draft) async {
          sent++;
          outgoing = draft;
        },
      ),
    ));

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
  });

  testWidgets('transport failure preserves editable draft and does not retry',
      (tester) async {
    var calls = 0;
    await tester.pumpWidget(MaterialApp(
      home: MailComposePage(
        provider: 'Outlook',
        onSend: (_) async {
          calls++;
          throw const FormatException('simulated network failure');
        },
      ),
    ));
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
