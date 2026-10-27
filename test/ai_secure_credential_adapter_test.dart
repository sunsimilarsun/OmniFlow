import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:omniflow/src/ai/ai_credentials.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/security/ai_credential_adapter.dart';
import 'package:omniflow/src/security/credential_store.dart';

class _MemoryVault implements CredentialStore {
  final values = <String, CredentialSecret>{};
  final origins = <String, String>{};
  int sequence = 0;

  @override
  Future<String> save({
    required Uri origin,
    required CredentialKind kind,
    required String secret,
    String headerName = 'X-API-Key',
  }) async {
    final ref = 'cred_' + (++sequence).toString().padLeft(32, '0');
    values[ref] = CredentialSecret(
      kind: kind, secret: secret, headerName: headerName,
    );
    origins[ref] = credentialOrigin(origin);
    return ref;
  }

  @override
  Future<CredentialSecret?> resolve({
    required String ref, required Uri origin,
  }) async => origins[ref] == credentialOrigin(origin) ? values[ref] : null;

  @override
  Future<void> delete(String ref) async {
    values.remove(ref);
    origins.remove(ref);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUp(() => SharedPreferences.setMockInitialValues({}));

  test('Only opaque vault reference is persisted', () async {
    final vault = _MemoryVault();
    final adapter = SecureAiCredentialAdapter(store: vault);
    final id = aiApiCredentialIdFor(const AiModelSettings());
    await adapter.write(id, 'sensitive-key');
    expect(await adapter.read(id), 'sensitive-key');
    final prefs = await SharedPreferences.getInstance();
    expect(prefs.getKeys().length, 1);
    final reference = prefs.getString(prefs.getKeys().single);
    expect(reference, isNot('sensitive-key'));
    expect(reference, startsWith('cred_'));
    expect(vault.values[reference]!.secret, 'sensitive-key');
  });

  test('Replacing and clearing one origin does not affect another', () async {
    final vault = _MemoryVault();
    final adapter = SecureAiCredentialAdapter(store: vault);
    const one = AiModelSettings(baseUrl: 'https://one.example/v1');
    const two = AiModelSettings(baseUrl: 'https://two.example/v1');
    final first = aiApiCredentialIdFor(one);
    final second = aiApiCredentialIdFor(two);
    await adapter.write(first, 'a');
    await adapter.write(second, 'b');
    await adapter.write(first, 'new-a');
    expect(await adapter.read(first), 'new-a');
    expect(await adapter.read(second), 'b');
    expect(vault.values.length, 2);
    await adapter.delete(first);
    expect(await adapter.read(first), isNull);
    expect(await adapter.read(second), 'b');
  });

  test('Unknown scope and nonstandard port are rejected', () async {
    final adapter = SecureAiCredentialAdapter(store: _MemoryVault());
    await expectLater(adapter.write('invalid-scope', 'a'), throwsFormatException);
    final altPort = aiApiCredentialIdFor(
      const AiModelSettings(baseUrl: 'https://example.com:8443/v1'));
    await expectLater(adapter.write(altPort, 'a'), throwsFormatException);
  });
}
