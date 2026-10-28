import 'dart:convert';

/// Safety-only scanner for domain JSON payloads.
///
/// The domain owner remains responsible for the JSON schema. Unlike re-encoding
/// a payload with jsonEncode, this scanner preserves its *original bytes*
/// (whitespace, key order, formatting, escapes) while catching duplicate keys
/// that different readers can interpret with incompatible semantics.
///
/// Scan before jsonDecode: nesting and key counts are bounded even for hostile
/// input. jsonDecode later supplies full JSON grammar validation.
class BackupJsonAmbiguityGuard {
  static void validate(String source) {
    final scanner = _BackupJsonScanner(source);
    scanner.readValue(0);
    scanner.skipWhitespace();
    if (scanner.position != source.length) {
      throw const FormatException('S03_INVALID_JSON_PAYLOAD');
    }
  }
}

class _BackupJsonScanner {
  _BackupJsonScanner(this.source);
  final String source;
  int position = 0;
  int keyCount = 0;
  static const maxDepth = 32;
  static const maxKeys = 100000;

  bool get finished => position >= source.length;

  void skipWhitespace() {
    while (!finished) {
      final code = source.codeUnitAt(position);
      if (code == 32 || code == 9 || code == 10 || code == 13) {
        position++;
      } else {
        break;
      }
    }
  }

  bool consume(int code) {
    skipWhitespace();
    if (!finished && source.codeUnitAt(position) == code) {
      position++;
      return true;
    }
    return false;
  }

  Never invalid() => throw const FormatException('S03_INVALID_JSON_PAYLOAD');

  void expect(int code) {
    if (!consume(code)) invalid();
  }

  /// Lexes one string; only object keys need to be decoded.
  String? readString({required bool decode}) {
    skipWhitespace();
    if (finished || source.codeUnitAt(position) != 34) invalid();
    final start = position++;
    var escaped = false;
    while (!finished) {
      final c = source.codeUnitAt(position++);
      if (escaped) {
        escaped = false;
      } else if (c == 92) {
        escaped = true;
      } else if (c == 34) {
        if (!decode) return null;
        if (position - start > 32768) {
          throw const FormatException('S03_JSON_KEY_TOO_LONG');
        }
        final value = jsonDecode(source.substring(start, position));
        if (value is! String) invalid();
        return value;
      }
    }
    invalid();
  }

  void readValue(int depth) {
    if (depth > maxDepth) {
      throw const FormatException('S03_JSON_DEPTH_LIMIT');
    }
    skipWhitespace();
    if (finished) invalid();
    final start = source.codeUnitAt(position);
    if (start == 123) {
      readObject(depth + 1);
    } else if (start == 91) {
      readArray(depth + 1);
    } else if (start == 34) {
      readString(decode: false);
    } else {
      // The full JSON grammar is checked by jsonDecode in the caller.
      // Here we only locate the end of a primitive value.
      final from = position;
      while (!finished) {
        final code = source.codeUnitAt(position);
        if (code == 44 || code == 93 || code == 125 ||
            code == 9 || code == 10 || code == 13 || code == 32) {
          break;
        }
        position++;
      }
      if (from == position) invalid();
    }
  }

  void readObject(int depth) {
    expect(123); // {
    if (consume(125)) return; // }
    final seen = <String>{};
    while (true) {
      keyCount++;
      if (keyCount > maxKeys) {
        throw const FormatException('S03_JSON_KEY_LIMIT');
      }
      final key = readString(decode: true)!;
      if (!seen.add(key)) {
        throw const FormatException('S03_DUPLICATE_JSON_KEY');
      }
      expect(58); // :
      readValue(depth);
      if (consume(125)) return;
      expect(44); // ,
    }
  }

  void readArray(int depth) {
    expect(91); // [
    if (consume(93)) return; // ]
    while (true) {
      readValue(depth);
      if (consume(93)) return;
      expect(44);
    }
  }
}
