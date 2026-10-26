import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter_appauth/flutter_appauth.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:google_sign_in/google_sign_in.dart';

import 'mail_composition.dart';

const googleMailServerClientId = String.fromEnvironment(
  'OMNIFLOW_GOOGLE_WEB_CLIENT_ID',
);
const microsoftMailClientId = String.fromEnvironment('OMNIFLOW_MS_CLIENT_ID');
const microsoftMailRedirect = 'dev.omniflow.auth://oauth';
const microsoftDiscovery =
    'https://login.microsoftonline.com/common/v2.0/.well-known/openid-configuration';
const gmailReadScope = 'https://www.googleapis.com/auth/gmail.metadata';
const gmailSendScope = 'https://www.googleapis.com/auth/gmail.send';
const outlookScopes = ['openid', 'offline_access', 'Mail.ReadBasic'];
const outlookSendScopes = [
  'openid',
  'offline_access',
  'Mail.ReadBasic',
  'Mail.Send',
];
const outlookSendConsentKey = 'mail_ms_send_consent_v1';

class MailPreview {
  const MailPreview(this.sender, this.subject, this.timestamp, this.unread);
  final String sender;
  final String subject;
  final String timestamp;
  final bool unread;
}

class MailSummary {
  const MailSummary(this.provider, this.items, this.unread, this.checkedAt);
  final String provider;
  final List<MailPreview> items;
  final int unread;
  final DateTime checkedAt;
}

/// Legacy service name retained for compatibility. New mail sends require
/// explicit send-scope consent and confirmation in the compose page.
/// Never cache outgoing bodies, persist access tokens or send on HOME startup.
class ReadOnlyMailService {
  ReadOnlyMailService._()
    : _auth = FlutterAppAuth(),
      _secure = FlutterSecureStorage(),
      _outlookClientId = microsoftMailClientId;
  @visibleForTesting
  ReadOnlyMailService.forTesting({
    FlutterAppAuth? auth,
    FlutterSecureStorage? secureStorage,
    String outlookClientId = microsoftMailClientId,
  }) : _auth = auth ?? FlutterAppAuth(),
       _secure = secureStorage ?? FlutterSecureStorage(),
       _outlookClientId = outlookClientId;
  static final instance = ReadOnlyMailService._();
  final FlutterAppAuth _auth;
  final FlutterSecureStorage _secure;
  final String _outlookClientId;
  GoogleSignInAccount? _google;
  bool _googleReady = false;

  bool get gmailConfigured => googleMailServerClientId.isNotEmpty;
  bool get outlookConfigured => _outlookClientId.isNotEmpty;

  Future<void> _initGoogle() async {
    if (_googleReady) return;
    if (googleMailServerClientId.isEmpty) {
      throw StateError('Gmail 尚未配置：构建时须提供 Google Web OAuth Client ID');
    }
    // google_sign_in_android 7.x expects the Web OAuth client ID as
    // serverClientId when google-services.json is not used.
    await GoogleSignIn.instance.initialize(
      serverClientId: googleMailServerClientId,
    );
    _googleReady = true;
  }

  Future<void> connectGmail() async {
    await _initGoogle();
    if (!GoogleSignIn.instance.supportsAuthenticate()) {
      throw StateError('此设备不支持 Google 交互式授权');
    }
    final account = await GoogleSignIn.instance.authenticate();
    await account.authorizationClient.authorizeScopes([gmailReadScope]);
    _google = account;
  }

  Future<void> connectOutlook({bool enableSending = false}) async {
    if (!outlookConfigured) {
      throw StateError('缺少已注册的 Microsoft 客户端 ID');
    }
    final result = await _auth.authorizeAndExchangeCode(
      AuthorizationTokenRequest(
        _outlookClientId,
        microsoftMailRedirect,
        discoveryUrl: microsoftDiscovery,
        scopes: enableSending ? outlookSendScopes : outlookScopes,
      ),
    );
    if ((result.accessToken ?? '').isEmpty ||
        (result.refreshToken ?? '').isEmpty) {
      throw StateError('未收到可用的 Microsoft 授权令牌');
    }
    // Invalidate the previous account's consent before replacing credentials.
    // A failed token or consent write must leave sending disabled.
    await _secure.write(key: outlookSendConsentKey, value: '0');
    await _secure.write(key: 'mail_ms_refresh_v1', value: result.refreshToken);
    if (enableSending) {
      await _secure.write(key: outlookSendConsentKey, value: '1');
    }
  }

  Future<GoogleSignInAccount> _googleAccount() async {
    await _initGoogle();
    if (_google == null) {
      // No account selection while starting native Home or Router.
      final restore = GoogleSignIn.instance.attemptLightweightAuthentication();
      if (restore != null) _google = await restore;
    }
    if (_google == null) {
      throw StateError('Gmail 尚未授权，请先点击 Google 授权');
    }
    return _google!;
  }

  /// Only call from the explicit send-permission button in MailAccountsPage.
  Future<void> authorizeGmailSending() async {
    final account = await _googleAccount();
    await account.authorizationClient.authorizeScopes([gmailSendScope]);
  }

  Future<String> _gmailAccessToken({String scope = gmailReadScope}) async {
    final account = await _googleAccount();
    final auth = await account.authorizationClient.authorizationForScopes([
      scope,
    ]);
    if (auth == null) {
      throw StateError(
        scope == gmailSendScope
            ? 'Gmail 尚未开通发送权限，请先点击“开启发送权限”'
            : 'Gmail 读取权限已失效，请重新点击 Google 授权',
      );
    }
    return auth.accessToken;
  }

  Future<String> _outlookAccessToken({bool forSending = false}) async {
    if (forSending && await _secure.read(key: outlookSendConsentKey) != '1') {
      throw StateError('Outlook 尚未开通发送权限，请先点击“开启发送权限”');
    }
    final refresh = await _secure.read(key: 'mail_ms_refresh_v1');
    if (refresh == null || refresh.isEmpty || !outlookConfigured) {
      throw StateError('Outlook 尚未授权');
    }
    final result = await _auth.token(
      TokenRequest(
        _outlookClientId,
        microsoftMailRedirect,
        discoveryUrl: microsoftDiscovery,
        refreshToken: refresh,
        scopes: forSending ? outlookSendScopes : outlookScopes,
      ),
    );
    if ((result.accessToken ?? '').isEmpty) throw StateError('授权已失效');
    if (result.refreshToken?.isNotEmpty == true) {
      await _secure.write(
        key: 'mail_ms_refresh_v1',
        value: result.refreshToken,
      );
    }
    return result.accessToken!;
  }

  Future<Map<String, dynamic>> _fetch(Uri url, String token) async {
    if (url.scheme != 'https' ||
        !const {
          'gmail.googleapis.com',
          'graph.microsoft.com',
        }.contains(url.host) ||
        url.userInfo.isNotEmpty ||
        url.hasFragment ||
        (url.hasPort && url.port != 443)) {
      throw const FormatException('邮件数据源地址不安全');
    }
    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 5)
      ..findProxy = (_) => 'DIRECT';
    try {
      final request = await client
          .getUrl(url)
          .timeout(const Duration(seconds: 8));
      request.followRedirects = false;
      request.headers.set(HttpHeaders.authorizationHeader, 'Bearer ' + token);
      request.headers.set(HttpHeaders.acceptHeader, 'application/json');
      final response = await request.close().timeout(
        const Duration(seconds: 12),
      );
      if (response.statusCode == 401) {
        throw StateError('邮箱登录已失效，请重新授权');
      }
      if (response.statusCode == 403) {
        throw StateError('邮箱访问遭拒绝，请检查 API、OAuth 测试用户或邮箱权限');
      }
      if (response.statusCode == 429) {
        throw StateError('邮箱 API 请求过于频繁，请稍后手动刷新');
      }
      if (response.statusCode != 200) {
        throw StateError('邮件 API 请求失败（HTTP ${response.statusCode}）');
      }
      final bytes = await response
          .fold<List<int>>(<int>[], (buffer, part) {
            if (part.length > 96 * 1024 - buffer.length) {
              throw const FormatException('邮件元数据超出限制');
            }
            buffer.addAll(part);
            return buffer;
          })
          .timeout(const Duration(seconds: 15));
      final decoded = jsonDecode(utf8.decode(bytes));
      if (decoded is! Map<String, dynamic>) {
        throw const FormatException('邮件 API 数据异常');
      }
      return decoded;
    } finally {
      client.close(force: true);
    }
  }

  /// No automatic retry: after a timeout the server may have accepted a
  /// send, and repeating it could deliver duplicates.
  Future<void> _postMail(
    Uri url,
    String token,
    Map<String, Object?> payload, {
    required int successStatus,
  }) async {
    if (url.scheme != 'https' ||
        !const {
          'gmail.googleapis.com',
          'graph.microsoft.com',
        }.contains(url.host) ||
        url.userInfo.isNotEmpty ||
        url.hasFragment ||
        (url.hasPort && url.port != 443)) {
      throw const FormatException('邮件发送地址不安全');
    }
    final bytes = utf8.encode(jsonEncode(payload));
    if (bytes.length > 256 * 1024) {
      throw const FormatException('邮件内容超过发送限制');
    }
    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 5)
      ..findProxy = (_) => 'DIRECT';
    try {
      final request = await client
          .postUrl(url)
          .timeout(const Duration(seconds: 8));
      request.followRedirects = false;
      request.headers.set(HttpHeaders.authorizationHeader, 'Bearer ' + token);
      request.headers.set(HttpHeaders.contentTypeHeader, 'application/json');
      request.headers.set(HttpHeaders.acceptHeader, 'application/json');
      request.add(bytes);
      final response = await request.close().timeout(
        const Duration(seconds: 20),
      );
      if (response.statusCode == 401) {
        throw StateError('发送授权已失效，请重新登录或开启发送权限');
      }
      if (response.statusCode == 403) {
        throw StateError('发送遭拒绝，请检查邮箱账户、Gmail API 或 Mail.Send 授权');
      }
      if (response.statusCode == 429) {
        throw StateError('邮箱服务请求频率受限，请检查已发送邮件后再操作');
      }
      if (response.statusCode != successStatus) {
        throw StateError(
          '邮件未获得发送确认（HTTP ${response.statusCode}），请先检查已发送邮件，避免重复发送',
        );
      }
      // Gmail returns 200, Graph returns 202 Accepted. Do not imply delivery.
    } finally {
      client.close(force: true);
    }
  }

  Future<void> sendGmail(MailComposition draft) async {
    final token = await _gmailAccessToken(scope: gmailSendScope);
    final account = await _googleAccount();
    await _postMail(
      Uri.parse('https://gmail.googleapis.com/gmail/v1/users/me/messages/send'),
      token,
      draft.toGmailPayload(sender: account.email),
      successStatus: 200,
    );
  }

  Future<void> sendOutlook(MailComposition draft) async {
    final token = await _outlookAccessToken(forSending: true);
    await _postMail(
      Uri.parse('https://graph.microsoft.com/v1.0/me/sendMail'),
      token,
      draft.toOutlookPayload(),
      successStatus: 202,
    );
  }

  String _clip(Object? text, int limit) {
    final s = text?.toString() ?? '';
    return s.length > limit ? s.substring(0, limit) : s;
  }

  Future<MailSummary> loadGmail() async {
    final token = await _gmailAccessToken();
    final inbox = await _fetch(
      Uri.parse('https://gmail.googleapis.com/gmail/v1/users/me/labels/INBOX'),
      token,
    );
    final listing = await _fetch(
      Uri.parse(
        'https://gmail.googleapis.com/gmail/v1/users/me/messages'
        '?labelIds=INBOX&maxResults=6',
      ),
      token,
    );
    final messages = <MailPreview>[];
    for (final reference in (listing['messages'] as List? ?? const []).take(
      6,
    )) {
      if (reference is! Map) continue;
      final id = reference['id']?.toString() ?? '';
      if (!RegExp(r'^[a-zA-Z0-9_-]+$').hasMatch(id)) continue;
      final metadata = await _fetch(
        Uri.parse(
          'https://gmail.googleapis.com/gmail/v1/users/me/messages/' +
              id +
              '?format=metadata&metadataHeaders=From&metadataHeaders=Subject'
                  '&metadataHeaders=Date',
        ),
        token,
      );
      final headers = <String, String>{};
      final payload = metadata['payload'];
      if (payload is Map) {
        for (final value in (payload['headers'] as List? ?? const [])) {
          if (value is Map) {
            final key = value['name']?.toString().toLowerCase() ?? '';
            if (key == 'from' || key == 'subject' || key == 'date') {
              headers[key] = value['value']?.toString() ?? '';
            }
          }
        }
      }
      final unread = (metadata['labelIds'] as List? ?? const []).contains(
        'UNREAD',
      );
      messages.add(
        MailPreview(
          _clip(headers['from'], 100),
          _clip(headers['subject'] ?? '(无主题)', 150),
          _clip(headers['date'], 80),
          unread,
        ),
      );
    }
    return MailSummary(
      'Gmail',
      messages,
      (inbox['messagesUnread'] as num?)?.toInt() ?? 0,
      DateTime.now(),
    );
  }

  Future<MailSummary> loadOutlook() async {
    final token = await _outlookAccessToken();
    final inbox = await _fetch(
      Uri.parse(
        'https://graph.microsoft.com/v1.0/me/mailFolders/inbox'
        '?%24select=unreadItemCount',
      ),
      token,
    );
    final listing = await _fetch(
      Uri.parse(
        'https://graph.microsoft.com/v1.0/me/mailFolders/inbox/messages'
        '?%24top=10&%24select=subject,from,receivedDateTime,isRead',
      ),
      token,
    );
    final messages = <MailPreview>[];
    for (final value in (listing['value'] as List? ?? const []).take(10)) {
      if (value is! Map) continue;
      final from = value['from'] as Map?;
      final address = from?['emailAddress'] as Map?;
      messages.add(
        MailPreview(
          _clip(address?['name'] ?? address?['address'], 100),
          _clip(value['subject'] ?? '(无主题)', 150),
          _clip(value['receivedDateTime'], 80),
          value['isRead'] == false,
        ),
      );
    }
    return MailSummary(
      'Outlook',
      messages,
      (inbox['unreadItemCount'] as num?)?.toInt() ?? 0,
      DateTime.now(),
    );
  }

  Future<void> disconnectGmail() async {
    await _initGoogle();
    _google = null;
    await GoogleSignIn.instance.signOut();
  }

  Future<void> disconnectOutlook() async {
    await _secure.delete(key: 'mail_ms_refresh_v1');
    await _secure.delete(key: outlookSendConsentKey);
  }
}
