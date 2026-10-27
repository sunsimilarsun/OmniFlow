import 'dart:async';
import 'dart:convert';
import 'dart:io';

import '../security/credential_store.dart';
import 'info_models.dart';

/// Error codes intentionally contain no URLs, response bodies or credentials.
enum SourceFailure {
  invalidAddress, blockedAddress, dns, authentication, forbidden,
  rateLimited, server, redirect, http, timeout, tooLarge, contentType,
  invalidJson, transport,
}

class SourceRequestException implements Exception {
  const SourceRequestException(this.reason, {this.retryAfterSeconds});
  final SourceFailure reason;
  /// Bounded Retry-After seconds (HTTP 429), if supplied by the server.
  final int? retryAfterSeconds;
  @override
  String toString() => 'SourceRequestException(${reason.name})';
}

class RestrictedReply {
  const RestrictedReply({
    required this.statusCode,
    required this.contentType,
    required this.body,
    this.retryAfterSeconds,
  });
  final int statusCode;
  final String contentType;
  final String body;
  final int? retryAfterSeconds;
}

/// Injection seam: tests can emulate HTTPS replies, but the production
/// exchange below always uses pinned sockets and stock TLS verification.
typedef RestrictedExchange = Future<RestrictedReply> Function(
  InfoSource source, Uri url, InternetAddress verifiedIp,
  Map<String, String> headers,
);
typedef AddressLookup = Future<List<InternetAddress>> Function(String host);

/// In addition to the legacy v1 blacklist, accept only globally routable
/// IPv4 or IPv6 unicast. Explicitly exclude IPv6 tunnels / translation ranges.
bool blockedInfoSourceAddress(InternetAddress address) {
  if (address.isLoopback || address.isLinkLocal || address.isMulticast) {
    return true;
  }
  final b = address.rawAddress;
  if (address.type == InternetAddressType.IPv4 && b.length == 4) {
    final a = b[0], c = b[1];
    return a == 0 || a == 10 || a == 127 || a >= 224 ||
        (a == 100 && c >= 64 && c <= 127) ||
        (a == 169 && c == 254) ||
        (a == 172 && c >= 16 && c <= 31) ||
        (a == 192 && (c == 168 || c == 0 || (c == 88 && b[2] == 99))) ||
        (a == 192 && c == 0 && b[2] == 2) ||
        (a == 198 && (c == 18 || c == 19 || (c == 51 && b[2] == 100))) ||
        (a == 203 && c == 0 && b[2] == 113);
  }
  if (address.type == InternetAddressType.IPv6 && b.length == 16) {
    final globalUnicast = (b[0] & 0xe0) == 0x20; // 2000::/3
    final tunnel = b[0] == 0x20 &&
        ((b[1] == 0x02) || // 6to4
         (b[1] == 0x01 && b[2] == 0x00 && b[3] == 0x00)); // Teredo
    final documentation = b[0] == 0x20 && b[1] == 0x01 &&
        b[2] == 0x0d && b[3] == 0xb8;
    return !globalUnicast || tunnel || documentation;
  }
  return true;
}

class RestrictedHttpClient {
  const RestrictedHttpClient({
    this.lookup = InternetAddress.lookup,
    this.exchange,
  });
  final AddressLookup lookup;
  final RestrictedExchange? exchange;

  Future<Object?> getJson(
    InfoSource source, CredentialStore credentials,
  ) async {
    source.validate();
    if (source.type != InfoSourceType.httpJson) {
      throw const SourceRequestException(SourceFailure.invalidAddress);
    }
    final Uri uri;
    try {
      uri = validatePublicApiUrl(source.url);
    } on FormatException {
      throw const SourceRequestException(SourceFailure.invalidAddress);
    }
    final InternetAddress? literal = InternetAddress.tryParse(uri.host);
    final List<InternetAddress> ips;
    try {
      ips = literal == null
          ? await lookup(uri.host).timeout(const Duration(seconds: 5))
          : [literal];
    } on TimeoutException {
      throw const SourceRequestException(SourceFailure.timeout);
    } catch (_) {
      throw const SourceRequestException(SourceFailure.dns);
    }
    if (ips.isEmpty || ips.any(blockedInfoSourceAddress)) {
      throw const SourceRequestException(SourceFailure.blockedAddress);
    }
    // Resolving once and pinning the actual TCP endpoint prevents DNS rebinding.
    final pinned = ips.firstWhere(
      (ip) => ip.type == InternetAddressType.IPv4,
      orElse: () => ips.first,
    );

    final headers = <String, String>{
      'Accept': 'application/json',
      if (source.method == 'POST') 'Content-Type': 'application/json',
      ...source.headers,
    };
    if (source.authRef.isNotEmpty) {
      final credential = await credentials.resolve(
        ref: source.authRef, origin: uri,
      );
      if (credential == null) {
        throw const SourceRequestException(SourceFailure.authentication);
      }
      if (credential.kind == CredentialKind.bearer) {
        headers['Authorization'] = 'Bearer ${credential.secret}';
      } else {
        if (!validApiKeyHeader(credential.headerName)) {
          throw const SourceRequestException(SourceFailure.authentication);
        }
        headers[credential.headerName] = credential.secret;
      }
    }

    final RestrictedReply reply;
    try {
      reply = await (exchange ?? _realExchange)(
        source, uri, pinned, headers,
      ).timeout(const Duration(seconds: 25));
    } on TimeoutException {
      throw const SourceRequestException(SourceFailure.timeout);
    } on SourceRequestException {
      rethrow;
    } catch (_) {
      throw const SourceRequestException(SourceFailure.transport);
    }

    if (reply.statusCode == 401) {
      throw const SourceRequestException(SourceFailure.authentication);
    }
    if (reply.statusCode == 403) {
      throw const SourceRequestException(SourceFailure.forbidden);
    }
    if (reply.statusCode == 429) {
      throw SourceRequestException(SourceFailure.rateLimited,
          retryAfterSeconds: reply.retryAfterSeconds);
    }
    if (reply.statusCode >= 300 && reply.statusCode < 400) {
      throw const SourceRequestException(SourceFailure.redirect);
    }
    if (reply.statusCode >= 500) {
      throw const SourceRequestException(SourceFailure.server);
    }
    if (reply.statusCode < 200 || reply.statusCode >= 300) {
      throw const SourceRequestException(SourceFailure.http);
    }
    if (utf8.encode(reply.body).length > 128 * 1024) {
      throw const SourceRequestException(SourceFailure.tooLarge);
    }
    final mime = reply.contentType.split(';').first.toLowerCase().trim();
    if (mime != 'application/json' && !mime.endsWith('+json')) {
      throw const SourceRequestException(SourceFailure.contentType);
    }
    try {
      final data = jsonDecode(reply.body);
      if (data is! Map && data is! List) {
        throw const FormatException('JSON 顶层须为对象或数组');
      }
      return data;
    } catch (_) {
      throw const SourceRequestException(SourceFailure.invalidJson);
    }
  }

  static int? _boundedRetryAfter(String? value) {
    final seconds = int.tryParse(value?.trim() ?? '');
    return seconds == null ? null : seconds.clamp(0, 3600).toInt();
  }

  static Future<RestrictedReply> _realExchange(
    InfoSource source, Uri uri, InternetAddress pinned,
    Map<String, String> headers,
  ) async {
    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 5)
      ..autoUncompress = true
      ..findProxy = ((_) => 'DIRECT')
      ..connectionFactory = (connectUri, proxyHost, proxyPort) {
        if (proxyHost != null || proxyPort != null ||
            connectUri.scheme != 'https' ||
            connectUri.host != uri.host || connectUri.port != 443) {
          throw const SourceRequestException(SourceFailure.blockedAddress);
        }
        return Socket.startConnect(pinned, 443).then((tcp) {
          final secure = tcp.socket.then<Socket>((socket) =>
              SecureSocket.secure(socket, host: uri.host,
                  supportedProtocols: const ['http/1.1']));
          return ConnectionTask.fromSocket<Socket>(secure, tcp.cancel);
        });
      };
    try {
      final request = await client.openUrl(source.method, uri)
          .timeout(const Duration(seconds: 8));
      request.followRedirects = false;
      request.maxRedirects = 0;
      request.headers.removeAll(HttpHeaders.cookieHeader);
      for (final entry in headers.entries) {
        request.headers.set(entry.key, entry.value);
      }
      if (source.method == 'POST' && source.jsonBody.isNotEmpty) {
        request.add(utf8.encode(source.jsonBody));
      }
      final response = await request.close()
          .timeout(const Duration(seconds: 8));
      const maxBytes = 128 * 1024;
      final bytes = await response.fold<List<int>>(<int>[], (data, part) {
        if (part.length > maxBytes - data.length) {
          throw const SourceRequestException(SourceFailure.tooLarge);
        }
        data.addAll(part);
        return data;
      }).timeout(const Duration(seconds: 20));
      return RestrictedReply(
        statusCode: response.statusCode,
        contentType: response.headers.contentType?.mimeType ?? '',
        body: utf8.decode(bytes, allowMalformed: false),
        retryAfterSeconds: _boundedRetryAfter(
            response.headers.value('retry-after')),
      );
    } on SourceRequestException {
      rethrow;
    } on TimeoutException {
      throw const SourceRequestException(SourceFailure.timeout);
    } on FormatException {
      throw const SourceRequestException(SourceFailure.invalidJson);
    } catch (_) {
      throw const SourceRequestException(SourceFailure.transport);
    } finally {
      client.close(force: true);
    }
  }
}
