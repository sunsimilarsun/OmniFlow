import 'package:flutter/material.dart';

import '../services/legacy_mail_retirement.dart';

/// Visible only when the optional post-frame cleanup cannot finish. No spinner
/// or modal blocks RSS/Settings startup, and no error text can expose secrets.
class MailRetirementStatus extends StatelessWidget {
  const MailRetirementStatus({super.key});

  @override
  Widget build(BuildContext context) =>
      ValueListenableBuilder<MailRetirementPhase>(
        valueListenable: LegacyMailRetirement.instance.phase,
        builder: (context, phase, _) {
          if (phase != MailRetirementPhase.retryRequired) {
            return const SizedBox.shrink();
          }
          return ListTile(
            leading: const Icon(Icons.info_outline),
            title: const Text('旧邮箱本地数据清理未完成'),
            subtitle: const Text('邮箱已停用，其他数据保持不变。此操作不撤销服务端授权。'),
            trailing: TextButton(
              onPressed: () async {
                await LegacyMailRetirement.instance.run();
              },
              child: const Text('重试'),
            ),
          );
        },
      );
}
