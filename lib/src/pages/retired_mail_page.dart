import 'package:flutter/material.dart';

/// Tombstone for persisted /mail routes and old native workspace requests.
/// This page has no mailbox, authorization, network or external-app delegate.
class RetiredMailPage extends StatelessWidget {
  const RetiredMailPage({super.key});

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('功能已移除')),
    body: SafeArea(
      child: Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(Icons.info_outline, size: 36),
              const SizedBox(height: 16),
              const Text('OmniFlow 已取消独立邮箱功能。',
                  textAlign: TextAlign.center),
              const SizedBox(height: 8),
              const Text('此旧入口不再读取或发送邮件，也不会转交其他应用。',
                  textAlign: TextAlign.center),
              const SizedBox(height: 24),
              FilledButton(
                onPressed: () => Navigator.of(context)
                    .pushNamedAndRemoveUntil('/settings', (route) => false),
                child: const Text('返回设置'),
              ),
            ],
          ),
        ),
      ),
    ),
  );
}
