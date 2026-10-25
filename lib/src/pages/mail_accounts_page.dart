import 'package:flutter/material.dart';
import '../services/android_router.dart';
import '../services/read_only_mail_service.dart';

class MailAccountsPage extends StatefulWidget {
  const MailAccountsPage({super.key});
  @override
  State<MailAccountsPage> createState() => _MailAccountsPageState();
}

class _MailAccountsPageState extends State<MailAccountsPage> {
  final _mail = ReadOnlyMailService.instance;
  MailSummary? _gmail;
  MailSummary? _outlook;
  bool _busy = false;
  String? _error;

  Future<void> _act(Future<void> Function() action) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      await action();
    } catch (_) {
      if (mounted) setState(() {
        _error = '授权或读取失败，请检查应用登记、邮箱访问权限与网络连接';
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Widget _preview(MailSummary? value) {
    if (value == null) return const Text('尚无已获取的邮件');
    return Column(children: [
      ListTile(title: Text(value.provider + ' · 未读 ' + value.unread.toString()),
        subtitle: Text('同步于 ' + value.checkedAt.toLocal().toString())),
      for (final mail in value.items)
        ListTile(
          leading: Icon(mail.unread ? Icons.mark_email_unread : Icons.mail_outline),
          title: Text(mail.subject, maxLines: 1, overflow: TextOverflow.ellipsis),
          subtitle: Text(mail.sender, maxLines: 1, overflow: TextOverflow.ellipsis),
        ),
    ]);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('只读邮箱')),
    body: ListView(padding: const EdgeInsets.all(16), children: [
      const Text('只在用户主动授权或点击刷新时读取发件人、主题与未读数量。'
          '不读取邮件正文、不自动发送、不在桌面启动时联网。'),
      if (_busy) const LinearProgressIndicator(),
      if (_error != null) Text(_error!),
      const Divider(),
      Text('Gmail', style: Theme.of(context).textTheme.titleLarge),
      Wrap(spacing: 8, children: [
        ElevatedButton(onPressed: _busy ? null : () => _act(() async {
          await _mail.connectGmail();
          final value = await _mail.loadGmail();
          if (mounted) setState(() => _gmail = value);
          try {
            await AndroidRouter().updateHomeMail('Gmail',
                value.unread, value.checkedAt);
          } catch (_) { /* optional Home snapshot */ }
        }), child: const Text('Google 授权')),
        OutlinedButton(onPressed: _busy ? null : () => _act(() async {
          final value = await _mail.loadGmail();
          if (mounted) setState(() => _gmail = value);
          try {
            await AndroidRouter().updateHomeMail('Gmail',
                value.unread, value.checkedAt);
          } catch (_) { /* optional Home snapshot */ }
        }), child: const Text('刷新')),
        TextButton(onPressed: _busy ? null : () => _act(() async {
          await _mail.disconnectGmail();
          if (mounted) setState(() => _gmail = null);
          try {
            await AndroidRouter().updateHomeMail('Gmail', -1,
                DateTime.fromMillisecondsSinceEpoch(0));
          } catch (_) {}
        }), child: const Text('断开')),
      ]),
      _preview(_gmail),
      const Divider(),
      Text('Outlook', style: Theme.of(context).textTheme.titleLarge),
      if (microsoftMailClientId.isEmpty)
        const Text('尚未登记 Microsoft Entra 客户端 ID；'
            '需要完成官方应用注册后才可进行 OAuth 授权。'),
      Wrap(spacing: 8, children: [
        ElevatedButton(
          onPressed: _busy || microsoftMailClientId.isEmpty ? null :
              () => _act(() async {
            await _mail.connectOutlook();
            final value = await _mail.loadOutlook();
            if (mounted) setState(() => _outlook = value);
          try {
            await AndroidRouter().updateHomeMail('Outlook',
                value.unread, value.checkedAt);
          } catch (_) { /* optional Home snapshot */ }
          }), child: const Text('Microsoft 授权')),
        OutlinedButton(
          onPressed: _busy || microsoftMailClientId.isEmpty ? null :
              () => _act(() async {
            final value = await _mail.loadOutlook();
            if (mounted) setState(() => _outlook = value);
          try {
            await AndroidRouter().updateHomeMail('Outlook',
                value.unread, value.checkedAt);
          } catch (_) { /* optional Home snapshot */ }
          }), child: const Text('刷新')),
        TextButton(onPressed: _busy ? null : () => _act(() async {
          await _mail.disconnectOutlook();
          if (mounted) setState(() => _outlook = null);
          try {
            await AndroidRouter().updateHomeMail('Outlook', -1,
                DateTime.fromMillisecondsSinceEpoch(0));
          } catch (_) {}
        }), child: const Text('断开')),
      ]),
      _preview(_outlook),
      const Divider(),
      TextButton.icon(
        onPressed: _busy ? null : () async {
          try { await AndroidRouter().composeEmail(); }
          catch (_) { if (mounted) setState(() => _error = '没有可用邮件客户端'); }
        },
        icon: const Icon(Icons.edit_outlined),
        label: const Text('借用系统邮件客户端撰写（不会自动发送）'),
      ),
    ]),
  );
}
