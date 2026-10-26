import 'package:flutter/material.dart';
import '../services/mail_composition.dart';

/// Compose-only UI: no background job, draft persistence or automatic send.
class MailComposePage extends StatefulWidget {
  const MailComposePage({
    super.key,
    required this.provider,
    required this.onSend,
  });

  final String provider;
  final Future<void> Function(MailComposition) onSend;

  @override
  State<MailComposePage> createState() => _MailComposePageState();
}

class _MailComposePageState extends State<MailComposePage> {
  final _to = TextEditingController();
  final _subject = TextEditingController();
  final _body = TextEditingController();
  bool _submitting = false;
  bool _sending = false;
  String? _error;

  @override
  void dispose() {
    _to.dispose();
    _subject.dispose();
    _body.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_submitting) return;
    MailComposition draft;
    try {
      draft = MailComposition(
        to: _to.text,
        subject: _subject.text,
        body: _body.text,
      );
    } on FormatException catch (error) {
      setState(() => _error = error.message);
      return;
    }
    final navigator = Navigator.of(context);
    final composeRoute = ModalRoute.of(context);
    setState(() {
      _error = null;
      // Acquire before awaiting confirmation, including already-queued taps.
      _submitting = true;
    });
    var accepted = false;
    var confirmationResolved = false;
    try {
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (dialogContext) => AlertDialog(
          title: const Text('确认发送这封邮件？'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('发送账户：${widget.provider}'),
                const SizedBox(height: 8),
                Text('收件人：${draft.recipients.join(", ")}'),
                const SizedBox(height: 8),
                Text('主题：${draft.subject}'),
                const SizedBox(height: 12),
                const Text('确认后会立即向邮箱服务提交发送请求。'),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () {
                if (confirmationResolved) return;
                confirmationResolved = true;
                Navigator.of(dialogContext).pop(false);
              },
              child: const Text('返回修改'),
            ),
            FilledButton(
              onPressed: () {
                if (confirmationResolved) return;
                confirmationResolved = true;
                Navigator.of(dialogContext).pop(true);
              },
              child: const Text('确认发送'),
            ),
          ],
        ),
      );
      confirmationResolved = true;
      if (!mounted || confirmed != true) return;
      setState(() => _sending = true);
      try {
        await widget.onSend(draft);
        accepted = true;
      } on StateError catch (error) {
        if (mounted) setState(() => _error = error.message.toString());
      } catch (_) {
        if (mounted) {
          setState(() => _error = '发送结果未知，请先检查邮箱“已发送”文件夹，避免重复发送。草稿仍保留在当前页面。');
        }
      }
      // A native workspace change may have replaced this route while sending.
      if (accepted &&
          mounted &&
          navigator.mounted &&
          composeRoute?.isCurrent == true) {
        navigator.pop(true);
      }
    } finally {
      confirmationResolved = true;
      if (mounted) {
        setState(() {
          _sending = false;
          // Accepted messages must not be resubmitted during route exit.
          if (!accepted) _submitting = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !_sending,
    child: Scaffold(
      appBar: AppBar(title: Text('${widget.provider} · 新建邮件')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          TextField(
            controller: _to,
            enabled: !_submitting,
            maxLength: 500,
            keyboardType: TextInputType.emailAddress,
            decoration: const InputDecoration(
              labelText: '收件人',
              hintText: 'user@example.com，多个地址用逗号分隔',
              border: OutlineInputBorder(),
            ),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _subject,
            enabled: !_submitting,
            maxLength: 200,
            decoration: const InputDecoration(
              labelText: '主题',
              border: OutlineInputBorder(),
            ),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _body,
            enabled: !_submitting,
            minLines: 7,
            maxLines: 14,
            keyboardType: TextInputType.multiline,
            decoration: const InputDecoration(
              labelText: '正文（纯文本）',
              border: OutlineInputBorder(),
            ),
          ),
          if (_error != null) ...[
            const SizedBox(height: 12),
            Text(
              _error!,
              style: TextStyle(color: Theme.of(context).colorScheme.error),
            ),
          ],
          if (_sending) ...[
            const SizedBox(height: 12),
            const LinearProgressIndicator(),
          ],
          const SizedBox(height: 20),
          FilledButton.icon(
            onPressed: _submitting ? null : _submit,
            icon: const Icon(Icons.send_outlined),
            label: const Text('发送邮件'),
          ),
          const SizedBox(height: 8),
          const Text('不自动发送或重试。发送服务接受请求不保证收件人已经收到。'),
        ],
      ),
    ),
  );
}
