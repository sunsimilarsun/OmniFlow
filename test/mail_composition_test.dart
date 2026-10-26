import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/mail_composition.dart';

void main() {
  test('Gmail MIME preserves UTF-8 subject/body with folded headers', () {
    final draft = MailComposition(
      to: 'first@example.com, SECOND@example.org; first@example.com',
      subject: List.filled(8, '中文标题与 Emoji 🌍').join(),
      body: '第一行\n第二行 🌍',
    );
    expect(draft.recipients, hasLength(2));
    final raw = draft.toGmailPayload(sender: 'account@gmail.com')['raw']!;
    final mime = utf8.decode(base64Url.decode(base64Url.normalize(raw)));
    expect(mime, contains('From: account@gmail.com\r\n'));
    expect(mime, contains('To: first@example.com, SECOND@example.org\r\n'));
    expect(mime, contains('Content-Type: text/plain; charset=UTF-8\r\n'));
    final words = RegExp(r'=\?UTF-8\?B\?([^?]+)\?=')
        .allMatches(mime).map((m) => m.group(1)!).toList();
    expect(words.length, greaterThan(1));
    final subjectBytes = <int>[];
    for (final word in words) {
      subjectBytes.addAll(base64Decode(word));
    }
    expect(utf8.decode(subjectBytes), draft.subject);
    final encodedBody = mime.split('\r\n\r\n').last.replaceAll('\r\n', '');
    expect(utf8.decode(base64Decode(encodedBody)), draft.body);
    expect(mime, isNot(contains('Bcc:')));
  });

  test('Outlook Graph JSON uses plain text and Sent Items', () {
    final draft = MailComposition(
      to: 'one@example.com;two@example.net',
      subject: '情况汇报',
      body: '内容 1\n内容 2',
    );
    final payload = draft.toOutlookPayload();
    expect(payload['saveToSentItems'], true);
    final message = payload['message'] as Map<String, Object?>;
    final body = message['body'] as Map<String, Object?>;
    expect(body, {'contentType': 'Text', 'content': '内容 1\n内容 2'});
    expect((message['toRecipients'] as List), hasLength(2));
    expect(jsonDecode(jsonEncode(payload))['message']['subject'], '情况汇报');
  });

  test('reject malformed addresses, header injection and oversized drafts', () {
    expect(() => MailComposition(to: 'x@example.org\r\nBcc:abc@example.org',
        subject: 'good', body: 'hi'), throwsFormatException);
    expect(() => MailComposition(to: 'x@example.org', subject: 'hello\r\nCc:evil',
        body: 'hi'), throwsFormatException);
    expect(() => MailComposition(to: 'x@example.org', subject: 'Hi',
        body: ' '), throwsFormatException);
    expect(() => MailComposition(to: 'x@example.org', subject: 'Hi',
        body: List.filled(129 * 1024, 'x').join()), throwsFormatException);
    expect(() => MailComposition(to: 'x@example.org', subject: 'Hi',
        body: 'hello').toGmailPayload(sender: 'bad\r\nFrom:evil'),
        throwsFormatException);
  });
}
