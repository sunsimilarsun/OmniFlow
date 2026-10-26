import 'package:flutter/material.dart';
import '../ai_api_client.dart';
import '../ai_chat_controller.dart';
import '../ai_models.dart';

/// Standalone settings surface; may be opened from any Flutter workspace.
/// API secrets never appear in the serialized settings object.
class AiModelSettingsSheet extends StatefulWidget {
  const AiModelSettingsSheet({super.key, required this.controller});
  final AiChatController controller;

  @override
  State<AiModelSettingsSheet> createState() => _AiModelSettingsSheetState();
}

class _AiModelSettingsSheetState extends State<AiModelSettingsSheet> {
  late final TextEditingController _url;
  late final TextEditingController _model;
  late final TextEditingController _secret;
  late final TextEditingController _tokens;
  late final TextEditingController _timeout;
  late double _temperature;
  String? _message;
  bool _working = false;

  @override
  void initState() {
    super.initState();
    final settings = widget.controller.settings;
    _url = TextEditingController(text: settings.baseUrl);
    _model = TextEditingController(text: settings.model);
    _secret = TextEditingController();
    _tokens = TextEditingController(text: settings.maxTokens.toString());
    _timeout = TextEditingController(text: settings.timeoutSeconds.toString());
    _temperature = settings.temperature;
  }

  @override
  void dispose() {
    widget.controller.cancelConnectionTest();
    _url.dispose();
    _model.dispose();
    _secret.dispose();
    _tokens.dispose();
    _timeout.dispose();
    super.dispose();
  }

  AiModelSettings _draft() {
    final tokens = int.tryParse(_tokens.text.trim());
    final timeout = int.tryParse(_timeout.text.trim());
    if (tokens == null || timeout == null) {
      throw const FormatException('输出长度和超时秒数必须为整数');
    }
    final result = AiModelSettings(
      baseUrl: _url.text.trim(), model: _model.text.trim(),
      maxTokens: tokens, timeoutSeconds: timeout,
      temperature: _temperature,
    );
    final error = result.validate();
    if (error != null) throw FormatException(error);
    return result;
  }

  String _safeError(Object error) {
    if (error is AiApiException) return error.message;
    if (error is FormatException) return error.message;
    // In particular, never render a credential-vault exception verbatim.
    return '操作失败，请检查连接或安全存储';
  }

  Future<void> _test() async {
    if (_working) return;
    setState(() { _working = true; _message = null; });
    try {
      final draft = _draft();
      await widget.controller.testConnection(
        draft, apiKey: _secret.text,
      );
      if (mounted) {
        setState(() => _message = '连接成功：服务端已返回真实 Chat Completion');
      }
    } catch (error) {
      if (mounted) setState(() => _message = _safeError(error));
    } finally {
      if (mounted) setState(() => _working = false);
    }
  }

  Future<void> _save() async {
    if (_working) return;
    setState(() { _working = true; _message = null; });
    try {
      final draft = _draft();
      await widget.controller.saveSettings(
        draft, newApiKey: _secret.text,
      );
      if (mounted) Navigator.of(context).pop();
    } catch (error) {
      if (mounted) setState(() => _message = _safeError(error));
    } finally {
      if (mounted) setState(() => _working = false);
    }
  }

  Future<void> _clearKey() async {
    if (_working) return;
    setState(() { _working = true; _message = null; });
    try {
      await widget.controller.clearApiKey();
      _secret.clear();
      if (mounted) setState(() => _message = '已清除当前 API Key');
    } catch (error) {
      if (mounted) setState(() => _message = _safeError(error));
    } finally {
      if (mounted) setState(() => _working = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final controller = widget.controller;
    final scheme = Theme.of(context).colorScheme;
    return AlertDialog(
      title: const Text('AI 模型设置'),
      content: SizedBox(
        width: 480,
        child: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(
                key: const Key('ai-base-url'),
                controller: _url,
                decoration: const InputDecoration(
                  labelText: 'API Base URL',
                  hintText: 'https://api.openai.com/v1',
                ),
                keyboardType: TextInputType.url,
                autocorrect: false,
              ),
              const SizedBox(height: 12),
              TextField(
                key: const Key('ai-model'),
                controller: _model,
                decoration: const InputDecoration(labelText: '模型名称'),
                autocorrect: false,
              ),
              const SizedBox(height: 12),
              TextField(
                key: const Key('ai-api-key'),
                controller: _secret,
                obscureText: true,
                enableSuggestions: false,
                autocorrect: false,
                decoration: InputDecoration(
                  labelText: 'API Key',
                  hintText: controller.hasApiKey ? '已配置 · 留空保持不变' : '请输入 API Key',
                  helperText: controller.usesSecureStore
                      ? '通过注入的安全 CredentialStore 保存'
                      : '安全存储待集成：仅在本次页面会话内使用，不写入磁盘',
                ),
              ),
              const SizedBox(height: 12),
              Text('Temperature：' + _temperature.toStringAsFixed(1)),
              Slider(
                key: const Key('ai-temperature'),
                value: _temperature, min: 0, max: 2, divisions: 20,
                label: _temperature.toStringAsFixed(1),
                onChanged: _working ? null : (v) => setState(() => _temperature = v),
              ),
              const SizedBox(height: 8),
              Row(children: [
                Expanded(child: TextField(
                  controller: _tokens,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(labelText: 'Max tokens'),
                )),
                const SizedBox(width: 12),
                Expanded(child: TextField(
                  controller: _timeout,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(labelText: '超时秒数'),
                )),
              ]),
              const SizedBox(height: 12),
              Text('连接测试将实际发送一条 Chat Completions 请求，可能产生费用。',
                  style: Theme.of(context).textTheme.bodySmall),
              if (_message != null) ...[
                const SizedBox(height: 12),
                Text(_message!, key: const Key('ai-settings-result'),
                    style: TextStyle(color: scheme.onSurface)),
              ],
              if (controller.hasApiKey) Align(
                alignment: Alignment.centerLeft,
                child: TextButton.icon(
                  onPressed: _working ? null : _clearKey,
                  icon: const Icon(Icons.key_off_outlined),
                  label: const Text('清除已配置的 API Key'),
                ),
              ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(
          onPressed: _working ? null : () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        OutlinedButton(
          key: const Key('ai-test-connection'),
          onPressed: _working ? null : _test,
          child: const Text('连接测试'),
        ),
        FilledButton(
          key: const Key('ai-save-settings'),
          onPressed: _working ? null : _save,
          child: const Text('保存'),
        ),
      ],
    );
  }
}
