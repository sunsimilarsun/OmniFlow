import 'dart:convert';

/// Immutable, validated plain-text outgoing email. No disk persistence.
class MailComposition {
  MailComposition({
    required String to,
    required String subject,
    required String body,
  })  : recipients = _parseRecipients(to),
        subject = _validateSubject(subject),
        body = _validateBody(body);

  final List<String> recipients;
  final String subject;
  final String body;

  static final RegExp _address = RegExp(
    r"^[a-zA-Z0-9.!#%&'*+/=?^_\x60{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?)+$",
  );

  static bool validAddress(String value) =>
      value.length <= 254 && _address.hasMatch(value);

  static List<String> _parseRecipients(String input) {
    final parts = input.split(RegExp(r'[,;]')).map((s) => s.trim()).toList();
    if (parts.isEmpty || parts.length > 20 ||
        parts.any((s) => !validAddress(s))) {
      throw const FormatException('请输入 1–20 个有效邮箱地址，以逗号分隔');
    }
    final deduplicated = <String, String>{};
    for (final address in parts) {
      deduplicated.putIfAbsent(address.toLowerCase(), () => address);
    }
    return List.unmodifiable(deduplicated.values);
  }

  static String _validateSubject(String input) {
    final subject = input.trim();
    if (subject.isEmpty || subject.length > 200 ||
        RegExp(r'[\x00-\x1f\x7f]').hasMatch(subject)) {
      throw const FormatException('主题不能为空、超过 200 字或包含控制字符');
    }
    return subject;
  }

  static String _validateBody(String input) {
    if (input.trim().isEmpty || utf8.encode(input).length > 128 * 1024 ||
        input.contains('\u0000')) {
      throw const FormatException('正文不能为空，不能超过 128 KiB');
    }
    return input;
  }

  /// A folded RFC 2047 Subject, preserving UTF-8 code-point boundaries.
  static String _mimeSubject(String subject) {
    final lines = <String>[];
    var chunk = <int>[];
    for (final rune in subject.runes) {
      final bytes = utf8.encode(String.fromCharCode(rune));
      if (chunk.isNotEmpty && chunk.length + bytes.length > 42) {
        lines.add('=?UTF-8?B?${base64Encode(chunk)}?=');
        chunk = <int>[];
      }
      chunk.addAll(bytes);
    }
    if (chunk.isNotEmpty) lines.add('=?UTF-8?B?${base64Encode(chunk)}?=');
    return lines.join('\r\n ');
  }

  static String _wrapBase64(List<int> bytes) {
    final encoded = base64Encode(bytes);
    final lines = <String>[];
    for (var offset = 0; offset < encoded.length; offset += 76) {
      final end = offset + 76 < encoded.length
          ? offset + 76
          : encoded.length;
      lines.add(encoded.substring(offset, end));
    }
    return lines.join('\r\n');
  }

  /// Gmail API expects a base64url encoded MIME message in the raw field.
  Map<String, String> toGmailPayload({required String sender}) {
    if (!validAddress(sender)) {
      throw const FormatException('Google 账户的发件人地址无效');
    }
    final message = [
      'From: $sender',
      'To: ${recipients.join(", ")}',
      'Subject: ${_mimeSubject(subject)}',
      'MIME-Version: 1.0',
      'Content-Type: text/plain; charset=UTF-8',
      'Content-Transfer-Encoding: base64',
      '',
      _wrapBase64(utf8.encode(body)),
      '',
    ].join('\r\n');
    return {'raw': base64UrlEncode(utf8.encode(message))};
  }

  Map<String, Object?> toOutlookPayload() => {
        'message': {
          'subject': subject,
          'body': {
            'contentType': 'Text',
            'content': body,
          },
          'toRecipients': [
            for (final address in recipients)
              {
                'emailAddress': {'address': address}
              },
          ],
        },
        'saveToSentItems': true,
      };
}
