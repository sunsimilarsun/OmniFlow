import 'package:shared_preferences/shared_preferences.dart';

import '../ai/ai_credentials.dart';
import 'credential_store.dart';

/// Bridges B07's per-origin API key contract to B06's Android-encrypted vault.
///
/// Preferences contain only random, non-secret credential references. The
/// actual bearer key stays in [CredentialStore], scoped to HTTPS origin.
/// This adapter is instantiated only when the user opens the AI workspace.
class SecureAiCredentialAdapter implements AiCredentialStore {
  SecureAiCredentialAdapter({CredentialStore? store})
      : _store = store ?? const SecureCredentialStore();

  static const _idPrefix = 'omniflow.ai.api.origin.v1:';
  static const _referencePrefix = 'omniflow_ai_credential_ref_v1_';
  final CredentialStore _store;

  Uri _origin(String id) {
    if (!id.startsWith(_idPrefix)) {
      throw const FormatException('Invalid AI credential scope');
    }
    final raw = id.substring(_idPrefix.length);
    final uri = Uri.tryParse(raw);
    if (uri == null || uri.origin != raw ||
        uri.hasQuery || uri.hasFragment || uri.userInfo.isNotEmpty) {
      throw const FormatException('Invalid AI API origin');
    }
    // Shared vault intentionally limits secrets to standard HTTPS 443.
    credentialOrigin(uri);
    return uri;
  }

  String _key(String id) => _referencePrefix + Uri.encodeComponent(id);

  @override
  Future<String?> read(String id) async {
    final origin = _origin(id);
    final preferences = await SharedPreferences.getInstance();
    final ref = preferences.getString(_key(id));
    if (ref == null) return null;
    final secret = await _store.resolve(ref: ref, origin: origin);
    return secret?.kind == CredentialKind.bearer ? secret!.secret : null;
  }

  @override
  Future<void> write(String id, String secret) async {
    final origin = _origin(id);
    final preferences = await SharedPreferences.getInstance();
    final key = _key(id);
    final previousRef = preferences.getString(key);
    final newRef = await _store.save(
      origin: origin,
      kind: CredentialKind.bearer,
      secret: secret,
    );
    try {
      if (!await preferences.setString(key, newRef)) {
        throw StateError('无法保存安全凭据引用');
      }
    } catch (_) {
      // Failed reference commit must not leave a new reachable secret.
      try { await _store.delete(newRef); } catch (_) {}
      rethrow;
    }
    if (previousRef != null && previousRef != newRef) {
      try { await _store.delete(previousRef); } catch (_) {
        // An unreachable stale reference is safer than losing the new key.
      }
    }
  }

  @override
  Future<void> delete(String id) async {
    _origin(id);
    final preferences = await SharedPreferences.getInstance();
    final key = _key(id);
    final ref = preferences.getString(key);
    if (ref == null) return;
    await _store.delete(ref);
    if (!await preferences.remove(key)) {
      throw StateError('无法删除安全凭据引用');
    }
  }
}
