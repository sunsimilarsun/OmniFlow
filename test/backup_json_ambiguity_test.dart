import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_export_policy.dart';
import 'package:omniflow/src/storage/backup_json_ambiguity.dart';

void main() {
  test('formatted JSON is accepted without rewriting source bytes', () {
    for (final input in [
      '{\n "b" : [3, 2, 1], "a" : {"x" : 1}\n}',
      r'{"body":"\u4e2d\u6587"}',
      '{"emoji":"😀","body":"多行\\n文字"}',
      '[{"one":1},{"one":2}]',
    ]) {
      BackupJsonAmbiguityGuard.validate(input);
      BackupEntryPrivacy.validate(
        's01', 'payload/s01/portable.json', utf8.encode(input),
      );
      expect(utf8.decode(utf8.encode(input)), input);
    }
  });

  test('duplicate object keys are rejected at every depth', () {
    for (final text in [
      '{"key":1,"key":2}',
      r'{"\u006bey":1,"key":2}',
      '{"root":[{"x":1,"x":2}]}',
      '{"outer":{"key":1,"key":2}}',
      '{"x":1, "y":2, "x":3}',
    ]) {
      expect(
        () => BackupJsonAmbiguityGuard.validate(text),
        throwsA(isA<FormatException>()
            .having((error) => error.message, 'message', 'S03_DUPLICATE_JSON_KEY')),
        reason: text,
      );
    }
  });

  test('identically spelled keys in different objects are valid', () {
    BackupJsonAmbiguityGuard.validate('[{"id":1},{"id":2}]');
    BackupJsonAmbiguityGuard.validate('{"a":{"id":1},"b":{"id":2}}');
  });

  test('hostile nesting fails without re-encoding the source', () {
    final nested = List.filled(40, '[').join() + '0' + List.filled(40, ']').join();
    expect(() => BackupJsonAmbiguityGuard.validate(nested),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'message', 'S03_JSON_DEPTH_LIMIT')));
  });

  test('non-JSON and incomplete or trailing token data fail closed', () {
    for (final value in ['{', '{"a":1,}', '[1 2]', '{"a":1} junk']) {
      expect(() => BackupEntryPrivacy.validate(
          's01', 'payload/s01/item.json', utf8.encode(value)),
          throwsFormatException, reason:value);
    }
  });

  test('secret fields hidden by JSON escaping and spaces remain blocked', () {
    for (final value in [
      r'{"\u0061piKey":"secret"}',
      '{"api key":"secret"}',
      '{"api-key":"secret"}',
      r'{"list":[{"\u0063ookie":"secret"}]}',
    ]) {
      expect(() => BackupEntryPrivacy.validate(
          's01', 'payload/s01/item.json', utf8.encode(value)),
          throwsA(isA<FormatException>().having(
              (e) => e.message, 'message', 'S03_SENSITIVE_PAYLOAD')),
          reason: value);
    }
  });

  test('signed URL query hidden by Unicode escape is rejected', () {
    expect(() => BackupEntryPrivacy.validate(
        's01', 'payload/s01/item.json',
        utf8.encode(r'{"url":"https://example.com/?\u0074oken=x"}')),
      throwsFormatException);
  });

  test('oversized payload is denied before JSON parse', () {
    final tooLarge=List<int>.filled(8 * 1024 * 1024 + 1, 32);
    expect(() => BackupEntryPrivacy.validate(
        's01','payload/s01/big.json',tooLarge),
      throwsA(isA<FormatException>().having(
        (e) => e.message,'message','S03_ENTRY_TOO_LARGE')));
  });
}
