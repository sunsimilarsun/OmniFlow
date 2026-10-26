import 'dart:convert';
import 'dart:math';

import 'package:flutter_secure_storage/flutter_secure_storage.dart';

/// Shared secure-storage contract for Info Sources and future AI providers.
///
/// Callers persist ONLY the opaque credential reference, never the token.
/// References are random, origin-bound, and deliberately have no enumeration
/// API. Do not log a [CredentialSecret] or serialize it to preferences.
enum CredentialKind { bearer, headerKey }

class CredentialSecret {
  const CredentialSecret({
    required this.kind,
    required this.secret,
    this.headerName = 'X-API-Key',
  });

  final CredentialKind kind;
  final String secret;
  final String headerName;

  @override
  String toString() => 'CredentialSecret(<redacted>)';
}

abstract class CredentialStore {
  Future<String> save({
    required Uri origin,
    required CredentialKind kind,
    required String secret,
    String headerName = 'X-API-Key',
  });

  /// Returns null if the ref is missing or does not match the exact TLS host.
  Future<CredentialSecret?> resolve({
    required String ref,
    required Uri origin,
  });

  /// Delete only a specific reference; never enumerate or clear all keys.
  Future<void> delete(String ref);
}

String credentialOrigin(Uri uri) {
  if (uri.scheme.toLowerCase() != 'https' ||
      uri.host.isEmpty || uri.userInfo.isNotEmpty ||
      (uri.hasPort && uri.port != 443)) {
    throw const FormatException('凭据只能绑定 HTTPS 443 来源');
  }
  return 'https://${uri.host.toLowerCase()}:443';
}

bool validApiKeyHeader(String name) {
  final normalized = name.toLowerCase();
  return const <String>{
    'x-api-key', 'api-key', 'apikey', 'ocp-apim-subscription-key',
    'x-auth-token', 'x-access-token',
  }.contains(normalized);
}

class SecureCredentialStore implements CredentialStore {
  const SecureCredentialStore();

  static const _prefix = 'omniflow_credential_v2_';
  static final _storage = FlutterSecureStorage(
    aOptions: const AndroidOptions(
      resetOnError: false,
      migrateOnAlgorithmChange: false,
    ),
  );

  static bool _validRef(String ref) =>
      RegExp(r'^cred_[A-Za-z0-9_-]{32}$').hasMatch(ref);

  @override
  Future<String> save({
    required Uri origin,
    required CredentialKind kind,
    required String secret,
    String headerName = 'X-API-Key',
  }) async {
    final host = credentialOrigin(origin);
    if (secret.isEmpty || secret.length > 4096 ||
        secret.codeUnits.any((unit) => unit < 32 || unit == 127)) {
      throw const FormatException('凭据不能为空或包含控制字符');
    }
    if (kind == CredentialKind.headerKey &&
        !validApiKeyHeader(headerName)) {
      throw const FormatException('不允许该 API Key 请求头');
    }
    final rng = Random.secure();
    final bytes = List<int>.generate(24, (_) => rng.nextInt(256));
    final ref = 'cred_${base64Url.encode(bytes).replaceAll('=', '')}';
    final payload = jsonEncode(<String, String>{
      'origin': host,
      'kind': kind.name,
      'headerName': kind == CredentialKind.headerKey
          ? headerName : '',
      'value': secret,
    });
    try {
      await _storage.write(key: '$_prefix$ref', value: payload);
    } catch (_) {
      throw StateError('安全存储不可用，请检查设备加密状态');
    }
    return ref;
  }

  @override
  Future<CredentialSecret?> resolve({
    required String ref,
    required Uri origin,
  }) async {
    if (!_validRef(ref)) return null;
    final host = credentialOrigin(origin);
    try {
      final raw = await _storage.read(key: '$_prefix$ref');
      if (raw == null) return null;
      final decoded = jsonDecode(raw);
      if (decoded is! Map || decoded['origin'] != host) return null;
      final kind = CredentialKind.values.firstWhere(
        (value) => value.name == decoded['kind'],
      );
      final value = decoded['value'];
      if (value is! String || value.isEmpty) return null;
      final headerName = decoded['headerName']?.toString() ?? '';
      if (kind == CredentialKind.headerKey &&
          !validApiKeyHeader(headerName)) return null;
      return CredentialSecret(
        kind: kind, secret: value, headerName: headerName,
      );
    } catch (_) {
      throw StateError('无法解密凭据，请重新配置认证');
    }
  }

  @override
  Future<void> delete(String ref) async {
    if (!_validRef(ref)) return;
    try {
      await _storage.delete(key: '$_prefix$ref');
    } catch (_) {
      throw StateError('安全凭据删除失败，请检查设备加密状态');
    }
  }
}
