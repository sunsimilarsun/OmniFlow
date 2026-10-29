import 'package:flutter/material.dart';
import 'package:omniflow/src/pages/ai_chat_page.dart';
import 'package:omniflow/src/security/ai_credential_adapter.dart';
import 'package:omniflow/src/ai/action_planning_adapter.dart';
void main() {
  WidgetsFlutterBinding.ensureInitialized();
  registerAiActionPlanning();
  runApp(MaterialApp(debugShowCheckedModeBanner: false, home: AiChatPage(credentialStore: SecureAiCredentialAdapter())));
}
