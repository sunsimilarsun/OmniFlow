"""SDK-independent guards for Gmail/Outlook read and explicit send OAuth. Not a device login test."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]

def source(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")

class MailOAuthContractTest(unittest.TestCase):
    def test_google_android_client_configuration_and_session_restore(self):
        service = source("lib/src/services/read_only_mail_service.dart")
        self.assertIn("OMNIFLOW_GOOGLE_WEB_CLIENT_ID", service)
        self.assertIn("serverClientId: googleMailServerClientId", service)
        self.assertIn("GoogleSignIn.instance.attemptLightweightAuthentication()", service)
        self.assertRegex(service, r"authorizationForScopes\(\[\s*scope,?\s*\]\)")
        self.assertIn("GoogleSignIn.instance.authenticate()", service)
        self.assertIn("gmail.metadata", service)
        self.assertIn("gmail.send", service)
        self.assertIn("authorizeScopes([gmailSendScope])", service)

    def test_no_removed_external_email_bridge(self):
        page = source("lib/src/pages/mail_accounts_page.dart")
        service = source("lib/src/services/read_only_mail_service.dart")
        router = source("lib/src/services/android_router.dart")
        self.assertNotIn("composeEmail(", page)
        self.assertNotIn("composeEmail(", router)
        self.assertIn("bool get gmailConfigured => googleMailServerClientId.isNotEmpty", service)
        self.assertIn("_outlookClientId = microsoftMailClientId", service)
        self.assertIn("String outlookClientId = microsoftMailClientId", service)
        self.assertIn("bool get outlookConfigured => _outlookClientId.isNotEmpty", service)
        self.assertIn("if (!_mail.gmailConfigured)", page)
        self.assertIn("if (!_mail.outlookConfigured)", page)
        self.assertIn("_busy || !_mail.gmailConfigured", page)
        self.assertIn("_busy || !_mail.outlookConfigured", page)

    def test_outlook_uses_pkce_appauth_and_secure_refresh(self):
        service = source("lib/src/services/read_only_mail_service.dart")
        self.assertIn("authorizeAndExchangeCode", service)
        self.assertIn("flutter_secure_storage", service)
        self.assertIn("Mail.ReadBasic", service)
        self.assertIn("Mail.Send", service)
        self.assertIn("enableSending ? outlookSendScopes : outlookScopes", service)
        self.assertNotIn("Mail.ReadWrite", service)
        for path in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            self.assertIn('appAuthRedirectScheme', source(path))
            self.assertIn('dev.omniflow.auth', source(path))

    def test_privacy_and_auth_failure_states(self):
        service = source("lib/src/services/read_only_mail_service.dart")
        self.assertIn("request.followRedirects = false", service)
        for status in (401, 403, 429):
            self.assertIn(f"response.statusCode == {status}", service)
        self.assertNotIn("format=full", service)
        self.assertIn("successStatus: 200", service)
        self.assertIn("successStatus: 202", service)
        self.assertIn("final bytes = utf8.encode(jsonEncode(payload));", service)
        self.assertIn("request.followRedirects = false", service)
        self.assertNotIn("print(token)", service)
        self.assertNotIn("debugPrint(token)", service)

if __name__ == "__main__":
    unittest.main()
