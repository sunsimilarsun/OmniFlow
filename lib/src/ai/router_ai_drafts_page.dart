import 'package:flutter/material.dart';

import '../pages/ai_chat_page.dart';
import '../security/ai_credential_adapter.dart';
import '../workspace/workspace_launch.dart';
import 'native_router_chat_draft_store.dart';
import 'portable_ai_draft.dart';
import 'router_ai_entry.dart';

/// Explicit recovery UI. Opening a saved draft never grants automatic sending.
class RouterAiDraftsPage extends StatefulWidget {
  const RouterAiDraftsPage({super.key, this.store, this.onReviewCommand});
  final Future<void> Function(BuildContext context, String input)?
  onReviewCommand;
  final NativeRouterChatDraftStore? store;
  @override
  State<RouterAiDraftsPage> createState() => _RouterAiDraftsPageState();
}

class _RouterAiDraftsPageState extends State<RouterAiDraftsPage> {
  late final _store = widget.store ?? NativeRouterChatDraftStore();
  List<RouterDraftSnapshot> _drafts = const [];
  bool _busy = true;
  String? _error;
  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final drafts = await _store.list();
      if (mounted) setState(() => _drafts = drafts);
    } catch (_) {
      if (mounted) setState(() => _error = '草稿暂时无法读取。请重试，勿据此判断请求尚未发送。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _state(PortableAiDraftState state) => switch (state) {
    PortableAiDraftState.pending => '待处理',
    PortableAiDraftState.dispatchReserved ||
    PortableAiDraftState.deliveryUnknown => '发送结果待核对',
    PortableAiDraftState.acknowledged => '已有消息回执',
    PortableAiDraftState.cancelled => '已清除本地草稿',
    PortableAiDraftState.blocked => '需处理后重新确认',
  };

  void _review(String input) {
    final review = widget.onReviewCommand;
    if (review == null) {
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(const SnackBar(content: Text('当前构建未安装动作模块，无法审核或执行指令')));
      return;
    }
    review(context, input);
  }

  Future<void> _open(RouterDraftSnapshot draft) async {
    final decision = RouterAiEntry.decide(
      WorkspaceLaunch(
        requestId: 'recovery:1',
        destination: WorkspaceDestination.aiHandoff,
        aiInput: draft.rawInput,
        aiRequestId: draft.requestId,
      ),
    );
    if (decision.mode == RouterAiEntryMode.chat) {
      await Navigator.of(context).push<void>(
        MaterialPageRoute<void>(
          builder: (_) => AiChatPage(
            initialComposerText: draft.rawInput,
            routerRequestId: draft.requestId,
            autoSendRouterDraft: false,
            credentialStore: SecureAiCredentialAdapter(),
            onReviewRouterCommand: _review,
          ),
        ),
      );
    } else {
      final review = widget.onReviewCommand;
      if (review == null) {
        _review(draft.rawInput ?? '');
      } else {
        await review(context, draft.rawInput ?? '');
      }
    }
    if (mounted) await _load();
  }

  Future<void> _discard(RouterDraftSnapshot draft) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('清除本地草稿？'),
        content: const Text(
          '将清除保留的输入，并留下请求标识以防重复发送。已发出的网络请求不会因此取消；发送结果不确定时请先核对回执。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('返回'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('清除草稿'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() => _busy = true);
    try {
      final current = await _store.read(draft.requestId);
      if (current != null)
        await _store.write(
          current.withState(
            PortableAiDraftState.cancelled,
            failureCode: 'cancelled',
          ),
        );
      if (mounted) await _load();
    } catch (_) {
      if (mounted)
        setState(() {
          _busy = false;
          _error = '草稿状态已变化或写入未确认，请刷新后核对。';
        });
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('Router 草稿与回执'),
      actions: [
        IconButton(
          onPressed: _busy ? null : _load,
          icon: const Icon(Icons.refresh),
          tooltip: '刷新',
        ),
      ],
    ),
    body: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const Text('恢复草稿不会自动发送。结果不确定的请求请先核对消息；再次发送需要明确创建新请求。'),
        if (_busy) const LinearProgressIndicator(),
        if (_error != null)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 12),
            child: Text(_error!),
          ),
        if (!_busy && _error == null && _drafts.isEmpty)
          const Padding(
            padding: EdgeInsets.all(24),
            child: Text('暂无待处理草稿或近期回执'),
          ),
        for (final draft in _drafts)
          Card(
            child: ListTile(
              title: Text(
                draft.rawInput ?? _state(draft.state),
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
              ),
              subtitle: Text(
                '${_state(draft.state)} · ${draft.createdAt.toLocal()}',
              ),
              onTap: _busy ? null : () => _open(draft),
              trailing: draft.rawInput == null
                  ? null
                  : IconButton(
                      tooltip: '清除本地草稿',
                      onPressed: _busy ? null : () => _discard(draft),
                      icon: const Icon(Icons.delete_outline),
                    ),
            ),
          ),
      ],
    ),
  );
}
