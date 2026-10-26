/// Contract shared with B06's secure CredentialStore. B07 does not implement
/// a second key vault or persist secrets in preferences, backups or logs.
abstract interface class AiCredentialStore {
  Future<String?> read(String id);
  Future<void> write(String id, String secret);
  Future<void> delete(String id);
}

const aiApiCredentialId = 'omniflow.ai.api.default.v1';
