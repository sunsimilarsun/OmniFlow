import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/pages/mail_accounts_page.dart';
import 'package:omniflow/src/services/read_only_mail_service.dart';

class _MemoryMailService extends ReadOnlyMailService {
  _MemoryMailService() : super.forTesting();

  bool configured = true;
  String gmailAccount = 'A';
  String outlookAccount = 'A';
  String? nextGmailAccount;
  String? nextOutlookAccount;
  bool failGmailReads = false;
  bool failOutlookReads = false;
  bool cancelGmailConsent = false;
  bool cancelOutlookConsent = false;
  bool failOutlookAfterCredentialReplacement = false;
  int authCalls = 0;
  int readCalls = 0;

  @override
  bool get gmailConfigured => configured;
  @override
  bool get outlookConfigured => configured;

  void _selectGmail() {
    authCalls++;
    if (cancelGmailConsent) throw StateError('Gmail consent canceled');
    gmailAccount = nextGmailAccount ?? gmailAccount;
    nextGmailAccount = null;
  }

  @override
  Future<void> connectGmail() async => _selectGmail();
  @override
  Future<void> authorizeGmailSending() async => _selectGmail();

  @override
  Future<void> connectOutlook({bool enableSending = false}) async {
    authCalls++;
    if (cancelOutlookConsent) throw StateError('Outlook consent canceled');
    // Models successful credential replacement before metadata can be loaded.
    outlookAccount = nextOutlookAccount ?? outlookAccount;
    nextOutlookAccount = null;
    if (failOutlookAfterCredentialReplacement) {
      throw StateError(
        'Send consent storage failed after credential replacement',
      );
    }
  }

  MailSummary _summary(String provider, String account) => MailSummary(
    provider,
    [
      MailPreview(
        'sender@example.test',
        '$provider account $account',
        '',
        true,
      ),
    ],
    account == 'A' ? 3 : 7,
    DateTime(2026, 10, 26),
  );

  @override
  Future<MailSummary> loadGmail() async {
    readCalls++;
    if (failGmailReads) throw StateError('Gmail metadata unavailable');
    return _summary('Gmail', gmailAccount);
  }

  @override
  Future<MailSummary> loadOutlook() async {
    readCalls++;
    if (failOutlookReads) throw StateError('Outlook metadata unavailable');
    return _summary('Outlook', outlookAccount);
  }
}

Future<List<Map<String, Object?>>> _openAccounts(
  WidgetTester tester,
  _MemoryMailService service,
) async {
  tester.view.physicalSize = const Size(800, 1400);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.resetPhysicalSize);
  addTearDown(tester.view.resetDevicePixelRatio);
  final homeUpdates = <Map<String, Object?>>[];
  const channel = MethodChannel('dev.omniflow/router');
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'updateHomeMail') {
          homeUpdates.add(Map<String, Object?>.from(call.arguments as Map));
        }
        return null;
      });
  addTearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });
  await tester.pumpWidget(
    MaterialApp(home: MailAccountsPage(service: service)),
  );
  await tester.pumpAndSettle();
  return homeUpdates;
}

ButtonStyleButton _composeButton(WidgetTester tester, int providerIndex) {
  final finder = find.ancestor(
    of: find.text('新建邮件').at(providerIndex),
    matching: find.byWidgetPredicate((widget) => widget is ButtonStyleButton),
  );
  return tester.widget<ButtonStyleButton>(finder.first);
}

Future<void> _readyOutlook(WidgetTester tester) async {
  await tester.tap(find.text('Microsoft 授权'));
  await tester.pumpAndSettle();
  await tester.tap(find.text('开启发送权限').last);
  await tester.pumpAndSettle();
  expect(find.text('Outlook account A'), findsOneWidget);
  expect(_composeButton(tester, 1).onPressed, isNotNull);
}

Future<void> _readyGmail(WidgetTester tester) async {
  await tester.tap(find.text('Google 授权'));
  await tester.pumpAndSettle();
  await tester.tap(find.text('开启发送权限').first);
  await tester.pumpAndSettle();
  expect(find.text('Gmail account A'), findsOneWidget);
  expect(_composeButton(tester, 0).onPressed, isNotNull);
}

void main() {
  testWidgets(
    'opening unconfigured accounts performs no OAuth or network read',
    (tester) async {
      final service = _MemoryMailService()..configured = false;
      final homeUpdates = await _openAccounts(tester, service);
      for (final label in ['Google 授权', 'Microsoft 授权']) {
        final button = find.ancestor(
          of: find.text(label),
          matching: find.byWidgetPredicate(
            (widget) => widget is ButtonStyleButton,
          ),
        );
        expect(
          tester.widget<ButtonStyleButton>(button.first).onPressed,
          isNull,
        );
      }
      expect(service.authCalls, 0);
      expect(service.readCalls, 0);
      expect(homeUpdates, isEmpty);
    },
  );

  testWidgets(
    'Outlook send reauthorization never reuses old preview on read failure',
    (tester) async {
      final service = _MemoryMailService();
      final homeUpdates = await _openAccounts(tester, service);
      await _readyOutlook(tester);
      service.nextOutlookAccount = 'B';
      service.failOutlookReads = true;
      await tester.tap(find.text('发送权限已授权'));
      await tester.pumpAndSettle();
      expect(service.outlookAccount, 'B');
      expect(find.text('Outlook account A'), findsNothing);
      expect(_composeButton(tester, 1).onPressed, isNull);
      expect(find.text('发送权限已授权'), findsNothing);
      expect(homeUpdates.last['unread'], -1);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'Outlook read-only account switch clears prior metadata on read failure',
    (tester) async {
      final service = _MemoryMailService();
      final homeUpdates = await _openAccounts(tester, service);
      await _readyOutlook(tester);
      service.nextOutlookAccount = 'B';
      service.failOutlookReads = true;
      await tester.tap(find.text('Microsoft 授权'));
      await tester.pumpAndSettle();
      expect(service.outlookAccount, 'B');
      expect(find.text('Outlook account A'), findsNothing);
      expect(_composeButton(tester, 1).onPressed, isNull);
      expect(homeUpdates.last['unread'], -1);
    },
  );

  testWidgets('Gmail account switch clears prior metadata on read failure', (
    tester,
  ) async {
    final service = _MemoryMailService();
    final homeUpdates = await _openAccounts(tester, service);
    await _readyGmail(tester);
    service.nextGmailAccount = 'B';
    service.failGmailReads = true;
    await tester.tap(find.text('Google 授权'));
    await tester.pumpAndSettle();
    expect(service.gmailAccount, 'B');
    expect(find.text('Gmail account A'), findsNothing);
    expect(_composeButton(tester, 0).onPressed, isNull);
    expect(homeUpdates.last['unread'], -1);
  });

  testWidgets(
    'Gmail send consent requires refreshed metadata before composing',
    (tester) async {
      final service = _MemoryMailService();
      final homeUpdates = await _openAccounts(tester, service);
      await _readyGmail(tester);
      service.nextGmailAccount = 'B';
      service.failGmailReads = true;
      await tester.tap(find.text('发送权限已授权'));
      await tester.pumpAndSettle();
      expect(service.gmailAccount, 'B');
      expect(find.text('Gmail account A'), findsNothing);
      expect(_composeButton(tester, 0).onPressed, isNull);
      expect(find.text('发送权限已授权'), findsNothing);
      expect(homeUpdates.last['unread'], -1);
    },
  );

  testWidgets(
    'partial Outlook credential storage failure clears old preview and cache',
    (tester) async {
      final service = _MemoryMailService();
      final homeUpdates = await _openAccounts(tester, service);
      await _readyOutlook(tester);
      final previousReads = service.readCalls;
      service.nextOutlookAccount = 'B';
      service.failOutlookAfterCredentialReplacement = true;

      await tester.tap(find.text('发送权限已授权'));
      await tester.pumpAndSettle();

      expect(service.outlookAccount, 'B');
      expect(service.readCalls, previousReads);
      expect(find.text('Outlook account A'), findsNothing);
      expect(find.text('Outlook account B'), findsNothing);
      expect(_composeButton(tester, 1).onPressed, isNull);
      expect(find.text('发送权限已授权'), findsNothing);
      expect(homeUpdates.last['provider'], 'Outlook');
      expect(homeUpdates.last['unread'], -1);
      expect(
        find.text('Send consent storage failed after credential replacement'),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'canceled Outlook consent clears old preview and disables sending',
    (tester) async {
      final service = _MemoryMailService();
      final homeUpdates = await _openAccounts(tester, service);
      await _readyOutlook(tester);
      service.cancelOutlookConsent = true;
      await tester.tap(find.text('发送权限已授权'));
      await tester.pumpAndSettle();
      expect(service.outlookAccount, 'A');
      expect(find.text('Outlook account A'), findsNothing);
      expect(_composeButton(tester, 1).onPressed, isNull);
      expect(find.text('发送权限已授权'), findsNothing);
      expect(homeUpdates.last['unread'], -1);
    },
  );

  testWidgets(
    'canceled Gmail consent clears old preview and disables sending',
    (tester) async {
      final service = _MemoryMailService();
      final homeUpdates = await _openAccounts(tester, service);
      await _readyGmail(tester);
      service.cancelGmailConsent = true;
      await tester.tap(find.text('发送权限已授权'));
      await tester.pumpAndSettle();
      expect(service.gmailAccount, 'A');
      expect(find.text('Gmail account A'), findsNothing);
      expect(_composeButton(tester, 0).onPressed, isNull);
      expect(find.text('发送权限已授权'), findsNothing);
      expect(homeUpdates.last['unread'], -1);
    },
  );
}
