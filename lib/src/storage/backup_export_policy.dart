import 'dart:convert';

import 'backup_manifest.dart';
import 'backup_json_ambiguity.dart';

enum BackupCandidateAction { eligible, omitted, refused, notReady }

class BackupCandidateReview {
  const BackupCandidateReview(this.action, this.reason);
  final BackupCandidateAction action;
  final String reason;

  /// "eligible" only permits later snapshot packaging, not a backup receipt.
  bool get mayPackage => action == BackupCandidateAction.eligible;
}

/// S03 B1 explicit selection policy. The caller must obtain source snapshots
/// from the domain owner, not from UI lists, caches or staged candidates.
class BackupExportSelection {
  const BackupExportSelection({
    required this.moduleIds,
    required this.userApprovedPlaintext,
  });
  final Set<String> moduleIds;
  final bool userApprovedPlaintext;

  BackupCandidateReview inspect({
    required String moduleId,
    required String path,
    required List<int> bytes,
    required bool verifiedSourceSnapshot,
  }) {
    if (!BackupFormat.modules.contains(moduleId)) {
      return const BackupCandidateReview(
          BackupCandidateAction.refused, 'S03_UNKNOWN_MODULE');
    }
    if (!moduleIds.contains(moduleId)) {
      return const BackupCandidateReview(
          BackupCandidateAction.omitted, 'S03_NOT_SELECTED');
    }
    if (!userApprovedPlaintext) {
      return const BackupCandidateReview(
          BackupCandidateAction.refused, 'S03_EXPLICIT_CONSENT_REQUIRED');
    }
    try {
      BackupEntryPrivacy.validate(moduleId, path, bytes);
    } on FormatException catch (e) {
      return BackupCandidateReview(
        BackupCandidateAction.refused,
        RegExp(r'^S03_[A-Z0-9_]+$').hasMatch(e.message)
            ? e.message : 'S03_EXPORT_REJECTED',
      );
    }
    if (!verifiedSourceSnapshot) {
      return const BackupCandidateReview(
          BackupCandidateAction.notReady, 'S03_SOURCE_SNAPSHOT_NOT_VERIFIED');
    }
    return const BackupCandidateReview(
        BackupCandidateAction.eligible, 'S03_CANDIDATE_ONLY');
  }
}

/// Shared fail-closed whitelist for outgoing candidates AND ZIP preflight.
/// Only portable, UTF-8 text is supported in B1. An owning module must perform
/// additional typed/redaction checks before real export is wired in B2.
class BackupEntryPrivacy {
  static void validate(String moduleId, String path, List<int> bytes) {
    if (!BackupFormat.modules.contains(moduleId)) {
      throw const FormatException('S03_UNKNOWN_MODULE');
    }
    if (bytes.length > 8 * 1024 * 1024) {
      throw const FormatException('S03_ENTRY_TOO_LARGE');
    }
    final canonical = backupPath(path);
    if (!canonical.startsWith('payload/$moduleId/')) {
      throw const FormatException('S03_INVALID_PAYLOAD_PATH');
    }
    if (RegExp(
      r'(?:^|[/_.-])(?:secret|credential|cookie|keystore|'
      r'sharedpreferences|downloadindex|cache|appwidget|'
      r'media3|token|private|approval|authorization|'
      r'keychain|oauth|pendingaction)(?:[/_.-]|$)',
      caseSensitive: false,
    ).hasMatch(canonical)) {
      throw const FormatException('S03_PRIVATE_PATH');
    }
    if (!RegExp(
      r'\.(json|md|markdown|txt|opml|html|ics|xml|m3u|user\.js)$',
      caseSensitive: false,
    ).hasMatch(canonical)) {
      throw const FormatException('S03_UNSUPPORTED_PAYLOAD');
    }
    late final String value;
    try {
      value = utf8.decode(bytes, allowMalformed: false);
    } on FormatException {
      throw const FormatException('S03_NON_TEXT_PAYLOAD_UNSUPPORTED');
    }
    // Freeform notes can trigger conservative false positives; do not silently
    // drop only the offending record and then report "complete".
    if (canonical.toLowerCase().endsWith('.json')) {
      BackupJsonAmbiguityGuard.validate(value);
      Object? document;
      try {
        document = jsonDecode(value);
      } on FormatException {
        throw const FormatException('S03_INVALID_JSON_PAYLOAD');
      }
      // Preserve the owner's exact byte sequence. Only manifest/ledger/receipt
      // metadata (NOT domain files) require canonical JSON formatting.
      _checkJsonFields(document, 0);
    }
    checkSensitiveText(value);
  }

  static void _checkJsonFields(Object? value, int depth) {
    if (depth > 32) throw const FormatException('S03_JSON_DEPTH_LIMIT');
    if (value is Map) {
      const blocked = <String>{
        'apikey', 'apitoken', 'token', 'accesstoken', 'refreshtoken',
        'password', 'cookie', 'authorization', 'headers', 'secret',
        'secretkey', 'clientsecret', 'credential', 'credentialref',
        'credentialid', 'appwidgetid', 'downloadindex', 'requestcontext',
        'signedurl', 'approval', 'approved', 'approvedaction',
        'pendingaction', 'grant', 'oauth', 'sessionid',
      };
      for (final e in value.entries) {
        if (e.key is! String ||
            blocked.contains((e.key as String)
                .replaceAll(RegExp(r'[_\s-]'), '').toLowerCase())) {
          throw const FormatException('S03_SENSITIVE_PAYLOAD');
        }
        _checkJsonFields(e.value, depth + 1);
      }
    } else if (value is List) {
      for (final item in value) {
        _checkJsonFields(item, depth + 1);
      }
    } else if (value is String) {
      // Inspect decoded strings too: URL query and tokens may be JSON-escaped.
      backupRequireValidUnicode(value);
      checkSensitiveText(value);
    }
  }

  /// Also checks untrusted manifest values (watermarks, IDs, and revisions).
  static void checkSensitiveText(String value) {
    if (RegExp(
      r'(?:api[_-]?key|access[_-]?token|refresh[_-]?token|'
      r'client[_-]?secret|credential[_-]?(?:ref|id)?|'
      r'authorization|cookie|password|appwidget[_-]?id|'
      r'downloadindex|secretkey|session[_-]?id|'
      r'action[_-]?approval|approved[_-]?action|'
      r'''access[_-]?key)\s*["'=:]''',
      caseSensitive: false,
    ).hasMatch(value) ||
        RegExp(
          r'(?:x-amz-signature|x-amz-credential|x-amz-security-token|'
          r'x-goog-signature|x-ms-signature|awsaccesskeyid|googleaccessid|'
          r'[?&](?:token|sig|signature|expires|auth|key|access_key)=|'
          r'\bbearer\s+[A-Za-z0-9._~+/=-]{8,})',
          caseSensitive: false,
        ).hasMatch(value)) {
      throw const FormatException('S03_SENSITIVE_PAYLOAD');
    }
  }
}
