import 'ai_models.dart';

/// Contract shared with B06's secure CredentialStore. B07 does not implement
/// a second key vault or persist secrets in preferences, backups or logs.
abstract interface class AiCredentialStore {
  Future<String?> read(String id);
  Future<void> write(String id, String secret);
  Future<void> delete(String id);
}

/// Exact HTTPS-origin scoping prevents silently forwarding an existing key
/// to another provider when users edit the API Base URL.
String aiApiCredentialIdFor(AiModelSettings settings) =>
    'omniflow.ai.api.origin.v1:' + settings.endpoint().origin;
