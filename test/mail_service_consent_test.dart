import 'package:flutter_appauth/flutter_appauth.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/mail_composition.dart';
import 'package:omniflow/src/services/read_only_mail_service.dart';

const _refreshKey = 'mail_ms_refresh_v1';

class _ControlledAuth extends FlutterAppAuth {
  final requests = <AuthorizationTokenRequest>[];
  int refreshCalls = 0;
  bool canceled = false;
  String? newRefresh = 'fake-account-B-refresh';

  @override
  Future<AuthorizationTokenResponse> authorizeAndExchangeCode(
    AuthorizationTokenRequest request,
  ) async {
    requests.add(request);
    if (canceled) throw StateError('Authorization canceled');
    return AuthorizationTokenResponse(
      'fake-account-B-access',
      newRefresh,
      DateTime(2026, 10, 27),
      null,
      'Bearer',
      request.scopes,
      null,
      null,
    );
  }

  @override
  Future<TokenResponse> token(TokenRequest request) async {
    refreshCalls++;
    throw StateError('Unexpected token refresh in consent-only test');
  }
}

class _ControlledSecureStorage extends FlutterSecureStorage {
  final values = <String, String>{
    _refreshKey: 'fake-account-A-refresh',
    outlookSendConsentKey: '1',
  };
  final writes = <(String, String?)>[];
  (String, String?)? failWrite;

  @override
  Future<void> write({
    required String key,
    required String? value,
    AppleOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    AppleOptions? mOptions,
    WindowsOptions? wOptions,
  }) async {
    writes.add((key, value));
    if (failWrite == (key, value)) {
      throw StateError('Controlled secure storage write failure');
    }
    if (value == null) {
      values.remove(key);
    } else {
      values[key] = value;
    }
  }

  @override
  Future<String?> read({
    required String key,
    AppleOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    AppleOptions? mOptions,
    WindowsOptions? wOptions,
  }) async => values[key];
}

void main() {
  late _ControlledAuth auth;
  late _ControlledSecureStorage storage;
  late ReadOnlyMailService service;

  setUp(() {
    auth = _ControlledAuth();
    storage = _ControlledSecureStorage();
    service = ReadOnlyMailService.forTesting(
      auth: auth,
      secureStorage: storage,
      outlookClientId: 'fake-public-client-id',
    );
  });

  Future<void> expectSendingDisabled() async {
    await expectLater(
      service.sendOutlook(
        MailComposition(
          to: 'recipient@example.test',
          subject: '测试主题',
          body: '测试正文',
        ),
      ),
      throwsA(
        isA<StateError>().having(
          (error) => error.message,
          'message',
          contains('尚未开通发送权限'),
        ),
      ),
    );
    expect(auth.refreshCalls, 0);
  }

  test('failed final send consent cannot reuse old account consent', () async {
    storage.failWrite = (outlookSendConsentKey, '1');

    await expectLater(
      service.connectOutlook(enableSending: true),
      throwsStateError,
    );

    expect(storage.values[_refreshKey], 'fake-account-B-refresh');
    expect(storage.values[outlookSendConsentKey], '0');
    expect(storage.writes, [
      (outlookSendConsentKey, '0'),
      (_refreshKey, 'fake-account-B-refresh'),
      (outlookSendConsentKey, '1'),
    ]);
    await expectSendingDisabled();
  });

  test('failed consent reset aborts before replacing credentials', () async {
    storage.failWrite = (outlookSendConsentKey, '0');

    await expectLater(service.connectOutlook(), throwsStateError);

    expect(storage.values[_refreshKey], 'fake-account-A-refresh');
    expect(storage.values[outlookSendConsentKey], '1');
    expect(storage.writes, [(outlookSendConsentKey, '0')]);
  });

  test('failed refresh replacement leaves send permission disabled', () async {
    storage.failWrite = (_refreshKey, 'fake-account-B-refresh');

    await expectLater(
      service.connectOutlook(enableSending: true),
      throwsStateError,
    );

    expect(storage.values[_refreshKey], 'fake-account-A-refresh');
    expect(storage.values[outlookSendConsentKey], '0');
    expect(storage.writes, [
      (outlookSendConsentKey, '0'),
      (_refreshKey, 'fake-account-B-refresh'),
    ]);
    await expectSendingDisabled();
  });

  test('read-only consent replaces token without enabling sending', () async {
    await service.connectOutlook();

    expect(storage.values[_refreshKey], 'fake-account-B-refresh');
    expect(storage.values[outlookSendConsentKey], '0');
    expect(storage.writes, [
      (outlookSendConsentKey, '0'),
      (_refreshKey, 'fake-account-B-refresh'),
    ]);
    expect(auth.requests.single.scopes, outlookScopes);
    expect(auth.requests.single.scopes, isNot(contains('Mail.Send')));
    await expectSendingDisabled();
  });

  test('send consent is enabled only after new token is saved', () async {
    await service.connectOutlook(enableSending: true);

    expect(storage.values[_refreshKey], 'fake-account-B-refresh');
    expect(storage.values[outlookSendConsentKey], '1');
    expect(storage.writes, [
      (outlookSendConsentKey, '0'),
      (_refreshKey, 'fake-account-B-refresh'),
      (outlookSendConsentKey, '1'),
    ]);
    expect(auth.requests.single.scopes, outlookSendScopes);
    expect(auth.refreshCalls, 0);
  });

  test('canceled OAuth preserves existing credential pair', () async {
    auth.canceled = true;

    await expectLater(
      service.connectOutlook(enableSending: true),
      throwsStateError,
    );

    expect(storage.writes, isEmpty);
    expect(storage.values[_refreshKey], 'fake-account-A-refresh');
    expect(storage.values[outlookSendConsentKey], '1');
  });

  test(
    'missing new refresh token never changes existing credentials',
    () async {
      auth.newRefresh = null;

      await expectLater(
        service.connectOutlook(enableSending: true),
        throwsStateError,
      );

      expect(storage.writes, isEmpty);
      expect(storage.values[_refreshKey], 'fake-account-A-refresh');
      expect(storage.values[outlookSendConsentKey], '1');
    },
  );

  test('unconfigured Outlook never starts OAuth or changes storage', () async {
    service = ReadOnlyMailService.forTesting(
      auth: auth,
      secureStorage: storage,
      outlookClientId: '',
    );

    expect(service.outlookConfigured, isFalse);
    await expectLater(service.connectOutlook(), throwsStateError);
    expect(auth.requests, isEmpty);
    expect(storage.writes, isEmpty);
  });
}
