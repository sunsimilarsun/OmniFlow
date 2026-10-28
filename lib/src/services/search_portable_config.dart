import 'dart:convert';

import '../models/route_rule.dart';
import 'route_repository.dart';
import 'search_ui_preferences.dart';

/// SAF and authority switching are owned by S00/B10; this codec performs no IO.
enum RouterPortableErrorCode {
  invalidFormat,
  unsupportedVersion,
  invalidRule,
  sensitiveUrl,
  missingCurrentPreferences,
  tooLarge,
}

class RouterPortableException implements Exception {
  const RouterPortableException(this.code);
  final RouterPortableErrorCode code;

  @override
  String toString() => 'RouterPortableException(' + code.name + ')';
}

class RouterPortableSnapshot {
  RouterPortableSnapshot({
    required List<RouteRule> rules,
    required this.preferences,
  }) : rules = List<RouteRule>.unmodifiable(rules);

  final List<RouteRule> rules;
  final SearchUiPreferences preferences;
}

/// A portable snapshot candidate for Config/search-rules.json.
/// RuleRepository and native search preferences remain legacy authority until B2.
abstract final class SearchPortableConfigCodec {
  static const format = 'omniflow.router.search-rules';
  static const schemaVersion = 1;
  static const maxBytes = 524288;

  static const _rootFields = {'format', 'schemaVersion', 'rules', 'searchUi'};
  static const _legacyFields = {'schemaVersion', 'rules'};
  static const _ruleFields = {
    'id', 'name', 'alias', 'urlTemplate', 'mode', 'actionType',
    'packageName', 'targetClass', 'iconKey', 'enabled',
  };
  static const _searchFields = {
    'schemaVersion', 'theme', 'defaultRuleId', 'scopes',
    'sourceIcons', 'showSourceLabels',
  };
  static const _secretKeys = {
    'token', 'access_token', 'refresh_token', 'id_token',
    'api_key', 'apikey', 'key', 'secret', 'client_secret',
    'signature', 'sig', 'auth', 'authorization', 'cookie',
    'password', 'passwd', 'credential', 'session_id',
  };

  static void _limit(String raw) {
    if (utf8.encode(raw).length > maxBytes) {
      throw const RouterPortableException(RouterPortableErrorCode.tooLarge);
    }
  }

  static void _keys(Map<dynamic, dynamic> value, Set<String> permitted) {
    if (value.keys.any((key) => key is! String || !permitted.contains(key))) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidFormat);
    }
  }

  static bool _sensitiveKey(String key) {
    // Match camelCase, dotted, dashed, and percent-decoded credential keys.
    final normalized = key.replaceAllMapped(
      RegExp(r'([a-z0-9])([A-Z])'),
      (match) => match.group(1)! + '_' + match.group(2)!,
    ).toLowerCase().replaceAll(RegExp(r'[-.]'), '_');
    return _secretKeys.contains(normalized) ||
        normalized.startsWith('x_amz_') ||
        normalized.startsWith('x_goog_') ||
        normalized.endsWith('_token') ||
        normalized.endsWith('_secret') ||
        normalized.endsWith('_signature');
  }

  static final _credentialValue = RegExp(
    r'(sk-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AIza[A-Za-z0-9_-]{30,}|Bearer\s+[A-Za-z0-9._~-]{16,})',
    caseSensitive: false,
  );

  static void _validateExportRules(List<RouteRule> rules) {
    try {
      RouteRepository.validateAll(rules);
    } on FormatException {
      throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
    }
    for (final rule in rules) {
      if (rule.id.length > 200 || rule.iconKey.isEmpty ||
          rule.iconKey.length > 32) {
        throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
      }
      if (rule.actionType == RouteActionType.activity) continue;
      final uri = Uri.tryParse(rule.urlTemplate.replaceAll('{query}', 'probe'));
      if (uri == null || uri.userInfo.isNotEmpty) {
        throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
      }
      String decodedUrl;
      Iterable<String> queryKeys;
      Iterable<String> fragmentKeys;
      try {
        // Query decoding also normalizes + to space as in native URLDecoder.
        decodedUrl = Uri.decodeQueryComponent(rule.urlTemplate);
        queryKeys = uri.queryParametersAll.keys;
        fragmentKeys = Uri.splitQueryString(uri.fragment).keys;
      } on FormatException {
        throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
      }
      // Catch credential-like values even in a path or a nonstandard key.
      if (_credentialValue.hasMatch(decodedUrl) ||
          queryKeys.any(_sensitiveKey) ||
          fragmentKeys.any(_sensitiveKey)) {
        // No values are logged or silently redacted: export is rejected.
        throw const RouterPortableException(RouterPortableErrorCode.sensitiveUrl);
      }
    }
  }

  static List<RouteRule> _decodeRules(Object? raw) {
    if (raw is! List || raw.isEmpty || raw.length > 200) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
    }
    for (final entry in raw) {
      if (entry is! Map) {
        throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
      }
      _keys(entry, _ruleFields);
    }
    try {
      final rules = RouteRepository.decode(
        jsonEncode({'schemaVersion': 2, 'rules': raw}),
      );
      _validateExportRules(rules);
      return rules;
    } on RouterPortableException {
      rethrow;
    } catch (_) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidRule);
    }
  }

  /// Whitelists fields. No API credentials, approval tokens or fallback chains.
  static String encode(RouterPortableSnapshot snapshot) {
    _validateExportRules(snapshot.rules);
    final doc = <String, Object?>{
      'format': format,
      'schemaVersion': schemaVersion,
      'rules': snapshot.rules.map((rule) => rule.toJson()).toList(),
      'searchUi': snapshot.preferences.toWire(),
    };
    final output = const JsonEncoder.withIndent('  ').convert(doc);
    _limit(output);
    return output;
  }

  /// Legacy v1/v2 JSON contains rules only. Caller must provide existing
  /// native preferences, so importing old rules cannot reset display/scopes.
  /// Parsing never activates a file-primary reader or writes any database.
  static RouterPortableSnapshot decode(
    String raw, {
    SearchUiPreferences? legacyPreferences,
  }) {
    _limit(raw);
    Object? data;
    try {
      data = jsonDecode(raw);
    } catch (_) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidFormat);
    }
    if (data is! Map) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidFormat);
    }
    final legacy = !data.containsKey('format');
    _keys(data, legacy ? _legacyFields : _rootFields);
    final version = data['schemaVersion'];
    if (version is! int) {
      throw const RouterPortableException(RouterPortableErrorCode.unsupportedVersion);
    }
    if (legacy) {
      if (version != 1 && version != 2) {
        throw const RouterPortableException(RouterPortableErrorCode.unsupportedVersion);
      }
      if (legacyPreferences == null) {
        throw const RouterPortableException(
          RouterPortableErrorCode.missingCurrentPreferences);
      }
      return RouterPortableSnapshot(
        rules: _decodeRules(data['rules']),
        preferences: legacyPreferences,
      );
    }
    if (data['format'] != format || version != schemaVersion) {
      throw const RouterPortableException(RouterPortableErrorCode.unsupportedVersion);
    }
    final prefsRaw = data['searchUi'];
    if (prefsRaw is! Map) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidFormat);
    }
    _keys(prefsRaw, _searchFields);
    final scopesRaw = prefsRaw['scopes'];
    if (scopesRaw is! Map) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidFormat);
    }
    _keys(scopesRaw, {
      'apps', 'contacts', 'calendar', 'content', 'memos', 'todos',
    });
    try {
      final pref = SearchUiPreferences.fromWire(prefsRaw);
      return RouterPortableSnapshot(
        rules: _decodeRules(data['rules']),
        preferences: pref,
      );
    } on RouterPortableException {
      rethrow;
    } catch (_) {
      throw const RouterPortableException(RouterPortableErrorCode.invalidFormat);
    }
  }
}
