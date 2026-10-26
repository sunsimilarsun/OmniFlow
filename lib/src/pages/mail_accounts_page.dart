import 'package:flutter/material.dart';
import '../services/android_router.dart';
import '../services/read_only_mail_service.dart';
import 'mail_compose_page.dart';

class MailAccountsPage extends StatefulWidget {
  const MailAccountsPage({super.key, this.service});

  /// Tests can replace transport/OAuth while production retains the singleton.
  final ReadOnlyMailService? service;
  @override
  State<MailAccountsPage> createState() => _MailAccountsPageState();
}

class _MailAccountsPageState extends State<MailAccountsPage> {
  late final ReadOnlyMailService _mail;
  MailSummary? _gmail;
  MailSummary? _outlook;
  bool _busy = false;
  bool _gmailSendReady = false;
  bool _outlookSendReady = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _mail = widget.service ?? ReadOnlyMailService.instance;
  }

  Future<void> _act(Future<void> Function() action) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await action();
    } on StateError catch (error) {
      if (mounted) setState(() => _error = error.message.toString());
    } catch (_) {
      if (mounted)
        setState(() {
          _error = '授权或读取失败，请检查网络、OAuth 应用登记及授权回跳';
        });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _compose(String provider) async {
    if (_busy) return;
    final accepted = await Navigator.of(context).push<bool>(
      MaterialPageRoute<bool>(
        builder: (_) => MailComposePage(
          provider: provider,
          onSend: provider == 'Gmail' ? _mail.sendGmail : _mail.sendOutlook,
        ),
      ),
    );
    if (accepted == true && mounted) {
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text('$provider 已接受发送请求，请在已发送邮件中确认。')));
    }
  }

  Future<void> _clearHomePreview(String provider) async {
    try {
      await AndroidRouter().updateHomeMail(
        provider,
        -1,
        DateTime.fromMillisecondsSinceEpoch(0),
      );
    } catch (_) {
      /* optional Home snapshot */
    }
  }

  Widget _preview(MailSummary? value) {
    if (value == null) return const Text('尚无已获取的邮件');
    return Column(
      children: [
        ListTile(
          title: Text(value.provider + ' · 未读 ' + value.unread.toString()),
          subtitle: Text('同步于 ' + value.checkedAt.toLocal().toString()),
        ),
        for (final mail in value.items)
          ListTile(
            leading: Icon(
              mail.unread ? Icons.mark_email_unread : Icons.mail_outline,
            ),
            title: Text(
              mail.subject,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
            subtitle: Text(
              mail.sender,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('OmniFlow 邮箱')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const Text(
          '主动授权后可读取收件箱和新建发送纯文本邮件。'
          '发送权限单独申请，每封邮件必须确认；不后台自动发送，也不在桌面启动时联网。',
        ),
        if (_busy) const LinearProgressIndicator(),
        if (_error != null) Text(_error!),
        const Divider(),
        Text('Gmail', style: Theme.of(context).textTheme.titleLarge),
        if (!_mail.gmailConfigured)
          const Text(
            '尚未配置 Google Web OAuth Client ID，须在构建时提供；'
            '同时在 Google Cloud 登记 Android 包名和签名 SHA-1。',
          ),
        Wrap(
          spacing: 8,
          children: [
            ElevatedButton(
              onPressed: _busy || !_mail.gmailConfigured
                  ? null
                  : () => _act(() async {
                      setState(() {
                        _gmailSendReady = false;
                        _gmail = null;
                      });
                      await _clearHomePreview('Gmail');
                      if (!mounted) return;
                      await _mail.connectGmail();
                      if (!mounted) return;
                      final value = await _mail.loadGmail();
                      if (mounted) setState(() => _gmail = value);
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Gmail',
                          value.unread,
                          value.checkedAt,
                        );
                      } catch (_) {
                        /* optional Home snapshot */
                      }
                    }),
              child: const Text('Google 授权'),
            ),
            OutlinedButton(
              onPressed: _busy
                  ? null
                  : () => _act(() async {
                      final value = await _mail.loadGmail();
                      if (mounted) setState(() => _gmail = value);
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Gmail',
                          value.unread,
                          value.checkedAt,
                        );
                      } catch (_) {
                        /* optional Home snapshot */
                      }
                    }),
              child: const Text('刷新'),
            ),
            TextButton(
              onPressed: _busy
                  ? null
                  : () => _act(() async {
                      await _mail.disconnectGmail();
                      if (mounted)
                        setState(() {
                          _gmail = null;
                          _gmailSendReady = false;
                        });
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Gmail',
                          -1,
                          DateTime.fromMillisecondsSinceEpoch(0),
                        );
                      } catch (_) {}
                    }),
              child: const Text('断开'),
            ),
          ],
        ),
        Wrap(
          spacing: 8,
          children: [
            OutlinedButton(
              onPressed: _busy || _gmail == null
                  ? null
                  : () => _act(() async {
                      setState(() {
                        _gmailSendReady = false;
                        _gmail = null;
                      });
                      await _clearHomePreview('Gmail');
                      if (!mounted) return;
                      await _mail.authorizeGmailSending();
                      if (!mounted) return;
                      final value = await _mail.loadGmail();
                      if (mounted)
                        setState(() {
                          _gmail = value;
                          _gmailSendReady = true;
                        });
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Gmail',
                          value.unread,
                          value.checkedAt,
                        );
                      } catch (_) {
                        /* optional Home snapshot */
                      }
                    }),
              child: Text(_gmailSendReady ? '发送权限已授权' : '开启发送权限'),
            ),
            FilledButton.icon(
              onPressed: _busy || !_gmailSendReady
                  ? null
                  : () => _compose('Gmail'),
              icon: const Icon(Icons.edit_outlined),
              label: const Text('新建邮件'),
            ),
          ],
        ),
        _preview(_gmail),
        const Divider(),
        Text('Outlook', style: Theme.of(context).textTheme.titleLarge),
        if (!_mail.outlookConfigured)
          const Text(
            '尚未登记 Microsoft Entra 客户端 ID；'
            '需要完成官方应用注册后才可进行 OAuth 授权。',
          ),
        Wrap(
          spacing: 8,
          children: [
            ElevatedButton(
              onPressed: _busy || !_mail.outlookConfigured
                  ? null
                  : () => _act(() async {
                      setState(() {
                        _outlookSendReady = false;
                        _outlook = null;
                      });
                      await _clearHomePreview('Outlook');
                      if (!mounted) return;
                      await _mail.connectOutlook();
                      if (!mounted) return;
                      final value = await _mail.loadOutlook();
                      if (mounted) setState(() => _outlook = value);
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Outlook',
                          value.unread,
                          value.checkedAt,
                        );
                      } catch (_) {
                        /* optional Home snapshot */
                      }
                    }),
              child: const Text('Microsoft 授权'),
            ),
            OutlinedButton(
              onPressed: _busy || !_mail.outlookConfigured
                  ? null
                  : () => _act(() async {
                      final value = await _mail.loadOutlook();
                      if (mounted) setState(() => _outlook = value);
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Outlook',
                          value.unread,
                          value.checkedAt,
                        );
                      } catch (_) {
                        /* optional Home snapshot */
                      }
                    }),
              child: const Text('刷新'),
            ),
            TextButton(
              onPressed: _busy
                  ? null
                  : () => _act(() async {
                      await _mail.disconnectOutlook();
                      if (mounted)
                        setState(() {
                          _outlook = null;
                          _outlookSendReady = false;
                        });
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Outlook',
                          -1,
                          DateTime.fromMillisecondsSinceEpoch(0),
                        );
                      } catch (_) {}
                    }),
              child: const Text('断开'),
            ),
          ],
        ),
        Wrap(
          spacing: 8,
          children: [
            OutlinedButton(
              onPressed: _busy || _outlook == null
                  ? null
                  : () => _act(() async {
                      setState(() {
                        _outlookSendReady = false;
                        _outlook = null;
                      });
                      await _clearHomePreview('Outlook');
                      if (!mounted) return;
                      // Existing read-only tokens continue to work until the user
                      // explicitly completes another Microsoft consent flow.
                      await _mail.connectOutlook(enableSending: true);
                      if (!mounted) return;
                      // Authorization may pick another Microsoft account; refresh the
                      // preview before enabling composing from that account.
                      final value = await _mail.loadOutlook();
                      if (mounted)
                        setState(() {
                          _outlook = value;
                          _outlookSendReady = true;
                        });
                      try {
                        await AndroidRouter().updateHomeMail(
                          'Outlook',
                          value.unread,
                          value.checkedAt,
                        );
                      } catch (_) {
                        /* optional Home snapshot */
                      }
                    }),
              child: Text(_outlookSendReady ? '发送权限已授权' : '开启发送权限'),
            ),
            FilledButton.icon(
              onPressed: _busy || !_outlookSendReady
                  ? null
                  : () => _compose('Outlook'),
              icon: const Icon(Icons.edit_outlined),
              label: const Text('新建邮件'),
            ),
          ],
        ),
        _preview(_outlook),
      ],
    ),
  );
}
