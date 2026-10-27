import 'package:flutter/material.dart';

import '../security/credential_store.dart';
import 'info_models.dart';
import 'source_refresh_controller.dart';

/// Edits and tests a single Source. The plaintext secret lives only in this
/// transient TextEditingController and is never returned to caller or prefs.
class InfoSourceEditorPage extends StatefulWidget {
  const InfoSourceEditorPage({
    super.key, this.existing,
    required this.credentials, required this.refresher,
  });
  final InfoSource? existing;
  final CredentialStore credentials;
  final SourceRefreshController refresher;

  @override
  State<InfoSourceEditorPage> createState() => _InfoSourceEditorPageState();
}

class _InfoSourceEditorPageState extends State<InfoSourceEditorPage> {
  late final TextEditingController _name;
  late final TextEditingController _url;
  late final TextEditingController _body;
  late final TextEditingController _headers;
  late final TextEditingController _secret;
  late final TextEditingController _headerName;
  late final TextEditingController _metrics;
  late String _method;
  late String _auth;
  late int _refresh;
  bool _busy = false;
  String? _error;
  Map<String, Object?>? _preview;

  @override
  void initState() {
    super.initState();
    final source = widget.existing;
    _name = TextEditingController(text: source?.name ?? '');
    _url = TextEditingController(text: source?.url ?? 'https://');
    _body = TextEditingController(text: source?.jsonBody ?? '');
    _headers = TextEditingController(text: source?.headers.entries
        .map((e) => '${e.key}: ${e.value}').join('\n') ?? '');
    _secret = TextEditingController();
    _headerName = TextEditingController(text: 'X-API-Key');
    _metrics = TextEditingController(text: source?.metrics
        .map((m) => [
          m.id, m.name, m.type.name, m.path, m.operator,
          m.otherPath, m.factor.toString(), m.itemTitlePath,
          m.itemUrlPath,
        ].join(' | ')).join('\n') ??
        'remaining | 剩余额度 | number | \$.data.remaining\n'
        'total | 总额度 | number | \$.data.total');
    _method = source?.method ?? 'GET';
    _auth = source?.authRef.isNotEmpty == true ? 'keep' : 'none';
    _refresh = source?.refreshMinutes ?? 30;
  }

  @override
  void dispose() {
    for (final c in [_name, _url, _body, _headers, _secret,
        _headerName, _metrics]) { c.dispose(); }
    super.dispose();
  }

  Map<String, String> _parseHeaders() {
    final result = <String, String>{};
    for (final raw in _headers.text.split('\n')) {
      if (raw.trim().isEmpty) continue;
      final index = raw.indexOf(':');
      if (index < 1) throw const FormatException('Header 须为 Name: Value');
      final name = raw.substring(0, index).trim();
      if (result.keys.any((k) => k.toLowerCase() == name.toLowerCase()) ||
          !validPublicHeader(name)) {
        throw const FormatException('Header 重复或不在允许列表');
      }
      result[name] = raw.substring(index + 1).trim();
    }
    return result;
  }

  List<InfoMetric> _parseMetrics() {
    final result = <InfoMetric>[];
    for (final raw in _metrics.text.split('\n')) {
      if (raw.trim().isEmpty) continue;
      final fields = raw.split('|').map((s) => s.trim()).toList();
      if (fields.length < 4 || fields.length > 9) {
        throw const FormatException('指标行需要 id | 名称 | 类型 | JSONPath');
      }
      final type = InfoMetricType.values.firstWhere(
        (t) => t.name == fields[2],
        orElse: () => throw const FormatException('指标类型必须为 number/percentage/text/datetime/list'),
      );
      result.add(InfoMetric(
        id: fields[0], name: fields[1], type: type, path: fields[3],
        operator: fields.length > 4 && fields[4].isNotEmpty ? fields[4] : 'value',
        otherPath: fields.length > 5 ? fields[5] : '',
        factor: fields.length > 6 && fields[6].isNotEmpty
            ? (double.tryParse(fields[6]) ??
                (throw const FormatException('换算系数不是数字'))) : 1,
        itemTitlePath: fields.length > 7 && fields[7].isNotEmpty
            ? fields[7] : 'title',
        itemUrlPath: fields.length > 8 && fields[8].isNotEmpty
            ? fields[8] : 'url',
      ));
    }
    if (result.isEmpty) throw const FormatException('至少配置一个指标');
    return result;
  }

  InfoSource _draft(String authRef) {
    final source = InfoSource(
      id: widget.existing?.id ??
          'api-${DateTime.now().microsecondsSinceEpoch}',
      name: _name.text.trim(), type: InfoSourceType.httpJson,
      url: _url.text.trim(), method: _method,
      headers: _parseHeaders(), jsonBody: _body.text.trim(),
      authRef: authRef, metrics: _parseMetrics(),
      refreshMinutes: _refresh,
      version: (widget.existing?.version ?? 0) + 1,
    );
    source.validate();
    return source;
  }

  /// Only keep old ref when the TLS host is unchanged. A new host always
  /// requires an explicitly re-entered secret, even if the user presses Save.
  String _keptRef() {
    if (_auth != 'keep') return '';
    final old = widget.existing;
    if (old == null) return '';
    final previous = validatePublicApiUrl(old.url);
    final next = validatePublicApiUrl(_url.text.trim());
    if (credentialOrigin(previous) != credentialOrigin(next)) {
      throw const FormatException('来源域名已变更，请重新选择认证方式并录入密钥');
    }
    return old.authRef;
  }

  Future<InfoSource> _withCredential(
    Future<void> Function(InfoSource source) callback, {
    bool retainCreatedCredential = false,
  }) async {
    final kept = _keptRef();
    String newRef = '';
    if (_auth == 'bearer' || _auth == 'headerKey') {
      final draft = _draft('');
      newRef = await widget.credentials.save(
        origin: validatePublicApiUrl(draft.url),
        kind: _auth == 'bearer'
            ? CredentialKind.bearer : CredentialKind.headerKey,
        secret: _secret.text.trim(),
        headerName: _headerName.text.trim(),
      );
    }
    try {
      final draft = _draft(newRef.isNotEmpty ? newRef : kept);
      await callback(draft);
      if (!retainCreatedCredential && newRef.isNotEmpty) {
        await widget.credentials.delete(newRef);
      }
      return draft;
    } catch (_) {
      if (newRef.isNotEmpty) await widget.credentials.delete(newRef);
      rethrow;
    }
  }

  Future<void> _test() async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; _preview = null; });
    try {
      await _withCredential((source) async {
        final values = await widget.refresher.preview(source);
        if (mounted) setState(() => _preview = values);
      });
    } catch (_) {
      if (mounted) setState(() =>
          _error = '测试失败：检查 HTTPS、认证、请求体、JSONPath 和字段类型');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _save() async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      final draft = await _withCredential(
        (_) async {}, retainCreatedCredential: true,
      );
      if (mounted) Navigator.pop(context, draft);
    } catch (_) {
      if (mounted) setState(() =>
          _error = '无法保存：检查地址、凭据、Header、指标格式或来源域名');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Widget _field(String title, TextEditingController controller, {
    int lines = 1, bool secret = false,
  }) => Padding(
    padding: const EdgeInsets.only(bottom: 12),
    child: TextField(
      controller: controller, maxLines: lines,
      obscureText: secret,
      decoration: InputDecoration(
        labelText: title, border: const OutlineInputBorder(),
        alignLabelWithHint: lines > 1,
      ),
    ),
  );

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(widget.existing == null ? '添加 HTTPS 数据源' : '编辑数据源')),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const Text('来源与请求', style: TextStyle(fontWeight: FontWeight.bold)),
        const SizedBox(height: 12),
        _field('来源名称', _name),
        _field('HTTPS 地址（只允许公共 443 端口）', _url),
        DropdownButtonFormField<String>(
          initialValue: _method,
          decoration: const InputDecoration(labelText: '请求方法'),
          items: const [
            DropdownMenuItem(value: 'GET', child: Text('GET')),
            DropdownMenuItem(value: 'POST', child: Text('POST')),
          ],
          onChanged: (v) => setState(() => _method = v ?? 'GET'),
        ),
        const SizedBox(height: 12),
        if (_method == 'POST') _field('JSON 请求体（不允许包含密钥）', _body, lines: 4),
        _field('普通 Header，每行 Name: Value（白名单）', _headers, lines: 2),
        DropdownButtonFormField<String>(
          initialValue: _auth,
          decoration: const InputDecoration(labelText: '认证方式'),
          items: [
            if (widget.existing?.authRef.isNotEmpty == true)
              const DropdownMenuItem(value: 'keep', child: Text('保留此域名已有的安全凭据')),
            const DropdownMenuItem(value: 'none', child: Text('无需认证')),
            const DropdownMenuItem(value: 'bearer', child: Text('Bearer Token')),
            const DropdownMenuItem(value: 'headerKey', child: Text('Header API Key')),
          ],
          onChanged: (v) => setState(() => _auth = v ?? 'none'),
        ),
        if (_auth == 'headerKey') _field('密钥 Header 名称（如 X-API-Key）', _headerName),
        if (_auth == 'bearer' || _auth == 'headerKey')
          _field('密钥（仅保存在系统安全存储中）', _secret, secret: true),
        const SizedBox(height: 16),
        const Text('数据指标映射', style: TextStyle(fontWeight: FontWeight.bold)),
        const SizedBox(height: 8),
        const Text('每行：ID | 名称 | 类型 | JSONPath | 运算 | 除数路径 | 换算系数 | 列表标题字段 | 列表链接字段。'
            '类型：number / percentage / text / datetime / list。'
            '运算：value / invert（100-x）/ ratio（x/total×100）/ seconds / milliseconds。'
            '可省略行末可选项。'),
        const SizedBox(height: 8),
        _field('指标（每行一个）', _metrics, lines: 6),
        DropdownButtonFormField<int>(
          initialValue: _refresh,
          decoration: const InputDecoration(labelText: '自动刷新（仅打开信息中心后）'),
          items: const [
            DropdownMenuItem(value: 0, child: Text('只手动刷新')),
            DropdownMenuItem(value: 15, child: Text('15 分钟')),
            DropdownMenuItem(value: 30, child: Text('30 分钟')),
            DropdownMenuItem(value: 60, child: Text('60 分钟')),
          ],
          onChanged: (v) => setState(() => _refresh = v ?? 30),
        ),
        if (_error != null)
          Padding(padding: const EdgeInsets.only(top: 12),
            child: Text(_error!, style: TextStyle(
                color: Theme.of(context).colorScheme.error))),
        if (_preview != null) ...[
          const SizedBox(height: 12),
          const Text('测试成功 · 已提取指标（未保存原始响应）'),
          for (final entry in _preview!.entries)
            ListTile(dense: true,
              title: Text(entry.key),
              subtitle: Text(entry.value.toString(), maxLines: 3,
                  overflow: TextOverflow.ellipsis)),
        ],
        const SizedBox(height: 16),
        Row(children: [
          OutlinedButton.icon(onPressed: _busy ? null : _test,
              icon: const Icon(Icons.wifi_tethering),
              label: const Text('测试连接并预览')),
          const SizedBox(width: 12),
          FilledButton(onPressed: _busy ? null : _save,
              child: const Text('保存来源')),
          if (_busy) const Padding(
            padding: EdgeInsets.only(left: 12),
            child: SizedBox(width: 20, height: 20,
                child: CircularProgressIndicator(strokeWidth: 2))),
        ]),
        const SizedBox(height: 24),
      ],
    ),
  );
}
