import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../content/documents_workspace_client.dart';
import 'todo_client.dart';

/// The v0.16 daily task workspace. Loads native state only after explicit navigation.
class TodosPage extends StatefulWidget {
  const TodosPage({super.key, this.client, this.initialItemId, this.onOpenNotes});
  final TodoClient? client;
  final String? initialItemId;
  final Future<void> Function(BuildContext context, String noteId)? onOpenNotes;
  @override
  State<TodosPage> createState() => _TodosPageState();
}

class _TodosPageState extends State<TodosPage> with WidgetsBindingObserver {
  late final TodoClient _client = widget.client ?? TodoClient();
  final _search = TextEditingController();
  List<TodoItem> _items = [], _all = [];
  List<TodoListModel> _lists = const [TodoListModel('inbox', '收件箱')];
  final _selected = <String>{};
  TodoStatus? _status;
  bool _loading = true, _busy = false, _partial = false;
  String? _error, _listId;
  String _filter = 'pending', _query = '', _sort = 'priority';
  int _generation = 0;

  static const _filters = <String, String>{
    'pending': '未完成', 'today': '今天', 'upcoming': '即将到期', 'overdue': '逾期',
    'completed': '已完成', 'all': '全部', 'important': '重要',
  };

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_reload());
    if (widget.initialItemId != null) {
      unawaited(_consumeNotificationTarget(widget.initialItemId!));
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) unawaited(_reload());
  }

  @override
  void dispose() {
    ++_generation;
    WidgetsBinding.instance.removeObserver(this);
    _search.dispose();
    if (widget.client == null) _client.dispose();
    super.dispose();
  }

  Future<void> _consumeNotificationTarget(String id) async {
    try {
      // Exact Todo identity is delivered only by the workspace mailbox.
      // Opening the general task list never consumes a second legacy channel.
      final item = await _client.get(id);
      if (!mounted) return;
      await WidgetsBinding.instance.endOfFrame;
      if (mounted) await _notificationDetails(item);
    } catch (e) {
      if (mounted) _message('无法打开提醒事项：' + _safeError(e));
    }
  }

  Future<void> _notificationDetails(TodoItem item) async {
    final action = await showDialog<String>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(item.title),
        content: const Text('请选择操作。完成事项与稍后提醒都需要用户明确确认。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context), child: const Text('关闭')),
          TextButton(onPressed: () => Navigator.pop(context, 'edit'), child: const Text('查看/编辑')),
          if (!item.completed && item.remind)
            TextButton(onPressed: () => Navigator.pop(context, 'snooze'), child: const Text('10分钟后提醒')),
          if (!item.completed)
            FilledButton(onPressed: () => Navigator.pop(context, 'complete'),
              child: const Text('标记完成')),
        ],
      ),
    );
    if (!mounted) return;
    if (action == 'edit') await _edit(item);
    if (action == 'snooze') await _snooze(item);
    if (action == 'complete') {
      final yes = await _confirm('确认完成', '完成后会停止当前提醒；重复事项会生成下一次任务。');
      if (yes) await _complete(item, true);
    }
  }

  String _safeError(Object e) {
    if (e is PlatformException) return e.code + ' · ' + (e.message ?? '请刷新后重试');
    return e.toString();
  }
  void _message(String text) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));
  }

  List<TodoItem> _sorted(List<TodoItem> input) {
    final rows = List<TodoItem>.of(input);
    if (_sort == 'priority') return rows; // Authoritative native due/priority ordering.
    int compare(TodoItem a, TodoItem b) {
      final completed = (a.completed ? 1 : 0).compareTo(b.completed ? 1 : 0);
      if (completed != 0) return completed;
      if (_sort == 'title') return a.title.compareTo(b.title);
      final due = (a.dueDate ?? '9999-12-31').compareTo(b.dueDate ?? '9999-12-31');
      return due != 0 ? due : (a.dueTime ?? '00:00').compareTo(b.dueTime ?? '00:00');
    }
    rows.sort(compare);
    return rows;
  }

  Future<void> _reload() async {
    final generation = ++_generation;
    if (mounted) setState(() { _loading = true; _error = null; });
    try {
      final status = await _client.status();
      final lists = await _client.lists();
      final visible = await _client.list(filter: _filter, listId: _listId, search: _query, limit: 500);
      final all = await _client.list(filter: 'all', limit: 1000);
      if (!mounted || generation != _generation) return;
      setState(() {
        _status = status;
        _lists = lists;
        _items = _sorted(visible.items);
        _all = all.items;
        _partial = visible.hasMore || all.hasMore;
        _selected.removeWhere((id) => !_items.any((item) => item.id == id));
        _loading = false;
      });
    } catch (e) {
      if (!mounted || generation != _generation) return;
      setState(() { _loading = false; _error = _safeError(e); });
    }
  }

  Future<void> _apply(Future<void> Function() operation, {String? success}) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await operation();
      if (mounted) {
        if (success != null) _message(success);
        await _reload();
      }
    } catch (e) {
      _message('操作未确认完成：' + _safeError(e) + '。请刷新核对，避免重复新增。');
      if (mounted) await _reload();
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<bool> _confirm(String title, String detail) async =>
      await showDialog<bool>(context: context, builder: (context) => AlertDialog(
        title: Text(title), content: Text(detail),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('确认')),
        ],
      )) ?? false;

  Future<void> _complete(TodoItem item, bool completed) async {
    await _apply(() async {
      final next = await _client.complete(item, completed);
      if (next != null) _message('已保存完成记录，并创建下一次重复事项');
    });
  }
  Future<void> _snooze(TodoItem item) async =>
      _apply(() => _client.snooze(item), success: '已提交 10 分钟后提醒调度，请查看调度状态');
  Future<void> _postpone(TodoItem item) async =>
      _apply(() => _client.postpone(item), success: '到期日期已推迟一天');
  Future<void> _delete(TodoItem item) async {
    if (!await _confirm('删除事项', '将永久删除这条待办；子任务会保留为独立事项。')) return;
    await _apply(() => _client.delete(item));
  }

  Future<void> _batch(String action) async {
    final targets = _items.where((i) => _selected.contains(i.id) &&
        (action == 'delete' || !i.completed)).toList();
    if (targets.isEmpty) return;
    if (!await _confirm(action == 'delete' ? '批量删除' : '批量完成',
        '将对 ' + targets.length.toString() + ' 条事项执行操作；整个数据库批次原子提交。')) return;
    await _apply(() => _client.batch(action, targets));
    if (mounted) setState(_selected.clear);
  }

  Future<void> _addList() async {
    final controller = TextEditingController();
    final title = await showDialog<String>(context: context, builder: (context) => AlertDialog(
      title: const Text('新增清单'),
      content: TextField(controller: controller, maxLength: 60,
        autofocus: true, decoration: const InputDecoration(hintText: '清单名称')),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(onPressed: () => Navigator.pop(context, controller.text.trim()),
          child: const Text('保存')),
      ],
    ));
    controller.dispose();
    if (title != null && title.isNotEmpty) await _apply(() => _client.createList(title));
  }
  Future<void> _deleteList() async {
    final id = _listId;
    if (id == null || id == 'inbox') return;
    if (!await _confirm('删除当前清单', '只删除清单，不删除其中事项；事项移入收件箱。')) return;
    await _apply(() async { await _client.deleteList(id); _listId = null; });
  }

  Future<void> _edit([TodoItem? item]) async {
    final draft = await showModalBottomSheet<Map<String, Object?>>(
      context: context, isScrollControlled: true, showDragHandle: true,
      builder: (context) => TodoEditorSheet(
        initial: item, lists: _lists, parentChoices: _all,
        status: _status, defaultListId: _listId,
      ),
    );
    if (draft == null || !mounted) return;
    if (item == null) {
      // Stable caller-generated id makes re-opening after a lost response safe.
      final id = TodoClient.newUuid();
      await _apply(() async { await _client.create({'id': id, ...draft}); });
    } else {
      await _apply(() async { await _client.edit(item, draft); });
    }
  }

  Future<void> _openLinked(TodoItem item) async {
    final id = item.linkedContentItemId;
    if (id == null) return;
    try {
      final note = await const DocumentsWorkspaceClient().readPrimaryNote(id);
      if (note['state'] != 'file_primary' || note['authority'] != 'file' ||
          note['itemId'] != id || note['title'] is! String ||
          note['body'] is! String) {
        throw const FormatException('Invalid file-note identity');
      }
      if (!mounted) return;
      final body = note['body'] as String;
      final open = await showDialog<bool>(context: context, builder: (context) => AlertDialog(
        title: Text(note['title'] as String),
        content: Text(body.length > 350 ? '${body.substring(0, 350)}…' : body),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('关闭')),
          FilledButton(onPressed: () => Navigator.pop(context, true),
              child: const Text('打开文件备忘录')),
        ],
      )) ?? false;
      if (open && mounted) {
        final openNotes = widget.onOpenNotes;
        if (openNotes == null) {
          _message('笔记模块未安装或当前版本不可用，待办记录未改动。');
        } else {
          await openNotes(context, id);
        }
      }
    } catch (_) {
      _message('旧备忘录关联不再读取；请选择新文件笔记重新关联，待办记录未改动。');
    }
  }

  Future<void> _changeReminders(bool value) async {
    await _apply(() async {
      final current = await _client.setReminders(value);
      _status = current;
      if (value && !current.notificationsGranted) {
        await _client.requestNotifications();
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final now = DateTime.now();
    final today = now.year.toString().padLeft(4, '0') + '-' +
        now.month.toString().padLeft(2, '0') + '-' + now.day.toString().padLeft(2, '0');
    final pendingCount = _all.where((i) => !i.completed).length;
    final todayCount = _all.where((i) => !i.completed && i.dueDate == today).length;
    final overdueCount = _all.where((i) => i.overdue).length;
    final doneCount = _all.where((i) => i.completed).length;

    return Scaffold(
      appBar: AppBar(
        title: const Text('待办与提醒'),
        actions: [
          IconButton(icon: const Icon(Icons.refresh), tooltip: '重新读取',
            onPressed: _busy ? null : _reload),
          IconButton(icon: const Icon(Icons.create_new_folder_outlined),
            tooltip: '新增清单', onPressed: _busy ? null : _addList),
        ],
      ),
      floatingActionButton: FloatingActionButton.extended(
        onPressed: _busy ? null : () => _edit(),
        icon: const Icon(Icons.add), label: const Text('新建待办'),
      ),
      body: SafeArea(child: Column(children: [
        if (_status != null)
          Card(margin: const EdgeInsets.fromLTRB(12, 8, 12, 2), child: Column(children: [
            SwitchListTile.adaptive(
              value: _status!.optedIn,
              onChanged: _busy ? null : _changeReminders,
              title: const Text('启用待办通知'),
              subtitle: Text(!_status!.optedIn ? '默认关闭；仅到达指定时间的提醒会申请系统调度'
                  : !_status!.notificationsGranted ? '通知权限被拒绝，事项仍已保存但提醒未安排'
                  : _status!.exactAllowed ? '已授权通知；系统允许精确闹钟'
                  : '已授权通知；当前使用非精确调度，可能延后'),
            ),
            if (_status!.optedIn && !_status!.notificationsGranted)
              TextButton(onPressed: _busy ? null : () => _apply(() async {
                await _client.requestNotifications();
              }), child: const Text('请求通知权限')),
            if (_status!.optedIn && _status!.notificationsGranted &&
                !_status!.exactAllowed && _status!.canRequestExact)
              TextButton(onPressed: () async {
                try {
                  await _client.requestExact();
                  _message('已打开系统精确闹钟设置；授权后返回并刷新状态');
                } catch (e) { _message(_safeError(e)); }
              }, child: const Text('查看精确闹钟权限（可选）')),
          ])),
        Padding(padding: const EdgeInsets.fromLTRB(12, 4, 12, 0),
          child: Wrap(spacing: 8, runSpacing: 4, children: [
            _stat('未完成', pendingCount, 'pending'),
            _stat('今天', todayCount, 'today'),
            _stat('逾期', overdueCount, 'overdue'),
            _stat('已完成', doneCount, 'completed'),
          ])),
        Padding(padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
          child: Row(children: [
            Expanded(child: DropdownButton<String?>(
              value: _listId,
              isExpanded: true,
              items: [
                const DropdownMenuItem<String?>(value: null, child: Text('所有清单')),
                ..._lists.map((l) => DropdownMenuItem<String?>(value: l.id, child: Text(l.title))),
              ],
              onChanged: (id) { setState(() => _listId = id); unawaited(_reload()); },
            )),
            DropdownButton<String>(
              value: _sort,
              items: const [
                DropdownMenuItem(value: 'priority', child: Text('优先级排序')),
                DropdownMenuItem(value: 'due', child: Text('日期排序')),
                DropdownMenuItem(value: 'title', child: Text('标题排序')),
              ],
              onChanged: (value) => setState(() {
                _sort = value ?? 'priority';
                _items = _sorted(_items);
              }),
            ),
            if (_listId != null && _listId != 'inbox')
              IconButton(icon: const Icon(Icons.delete_outline), tooltip: '删除清单',
                onPressed: _deleteList),
          ])),
        SingleChildScrollView(scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: 12),
          child: Row(children: [
            for (final entry in _filters.entries)
              Padding(padding: const EdgeInsets.only(right: 6),
                child: ChoiceChip(label: Text(entry.value), selected: _filter == entry.key,
                  onSelected: (_) { setState(() => _filter = entry.key); unawaited(_reload()); })),
          ])),
        Padding(padding: const EdgeInsets.fromLTRB(12, 8, 12, 4), child: TextField(
          controller: _search,
          maxLength: 120,
          textInputAction: TextInputAction.search,
          decoration: InputDecoration(
            hintText: '搜索标题、详情或标签', counterText: '',
            prefixIcon: const Icon(Icons.search),
            suffixIcon: IconButton(icon: const Icon(Icons.arrow_forward),
              onPressed: () { _query = _search.text.trim(); unawaited(_reload()); }),
            border: const OutlineInputBorder(),
            isDense: true,
          ),
          onSubmitted: (value) { _query = value.trim(); unawaited(_reload()); },
        )),
        if (_selected.isNotEmpty)
          Wrap(spacing: 8, children: [
            Text('已选 ' + _selected.length.toString() + ' 条'),
            TextButton(onPressed: () => _batch('complete'), child: const Text('批量完成')),
            TextButton(onPressed: () => _batch('delete'), child: const Text('批量删除')),
            TextButton(onPressed: () => setState(_selected.clear), child: const Text('取消选择')),
          ]),
        if (_partial) const Padding(padding: EdgeInsets.all(4),
            child: Text('事项较多，当前最多显示 500 条；统计最多基于前 1000 条',
              style: TextStyle(fontSize: 12))),
        if (_error != null)
          Padding(padding: const EdgeInsets.all(16), child: Column(children: [
            Text(_error!), TextButton(onPressed: _reload, child: const Text('重试')),
          ])),
        Expanded(child: _loading
          ? const Center(child: CircularProgressIndicator())
          : _items.isEmpty
            ? const Center(child: Text('此筛选中暂无事项'))
            : RefreshIndicator(onRefresh: _reload, child: ListView.builder(
                itemCount: _items.length, padding: const EdgeInsets.only(bottom: 90),
                itemBuilder: (context, i) => _tile(_items[i]),
              )),
        ),
      ])),
    );
  }

  Widget _stat(String label, int count, String target) =>
      ActionChip(label: Text(label + ' ' + count.toString()), onPressed: () {
        setState(() => _filter = target); unawaited(_reload());
      });

  Widget _tile(TodoItem item) {
    final scheduleLabels = <String, String>{
      'scheduled_exact': '系统已安排精确提醒',
      'scheduled_inexact': '已安排非精确提醒',
      'permission_required': '权限不足，未安排',
      'disabled': '通知已关闭',
      'expired': '提醒时刻已过',
      'fired': '提醒已触发',
      'error': '调度失败',
    };
    final due = item.dueDate == null ? '' : item.dueDate! +
        (item.dueTime == null ? ' · 全天' : ' ' + item.dueTime!);
    return Card(
      margin: const EdgeInsets.fromLTRB(12, 4, 12, 4),
      child: Padding(padding: EdgeInsets.only(left: item.parentId == null ? 0 : 16),
        child: ListTile(
          selected: _selected.contains(item.id),
          leading: Checkbox(value: item.completed,
            onChanged: _busy ? null : (v) {
              if (_selected.isNotEmpty) {
                setState(() {
                  if (!_selected.add(item.id)) _selected.remove(item.id);
                });
              } else {
                unawaited(_complete(item, v ?? false));
              }
            }),
          title: Text(item.title, style: item.completed
              ? const TextStyle(decoration: TextDecoration.lineThrough) : null),
          subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            if (item.detail.isNotEmpty)
              Text(item.detail, maxLines: 2, overflow: TextOverflow.ellipsis),
            Wrap(spacing: 8, children: [
              if (due.isNotEmpty) Text(due, style: TextStyle(
                color: item.overdue ? Theme.of(context).colorScheme.error : null)),
              if (item.priority == 3) const Text('重要'),
              if (item.repeatRule.isNotEmpty) const Text('重复'),
              if (item.parentId != null) const Text('子任务'),
              if (item.tags.isNotEmpty) Text(item.tags.join(' · ')),
              if (item.remind) Text(scheduleLabels[item.scheduleState] ?? '提醒未安排'),
            ]),
          ]),
          onLongPress: () => setState(() {
            if (!_selected.add(item.id)) _selected.remove(item.id);
          }),
          onTap: () => _selected.isNotEmpty
              ? setState(() { if (!_selected.add(item.id)) _selected.remove(item.id); })
              : _edit(item),
          trailing: PopupMenuButton<String>(
            onSelected: (choice) {
              if (choice == 'postpone') unawaited(_postpone(item));
              if (choice == 'delete') unawaited(_delete(item));
              if (choice == 'edit') unawaited(_edit(item));
              if (choice == 'snooze') unawaited(_snooze(item));
              if (choice == 'note') unawaited(_openLinked(item));
              if (choice == 'subtask') unawaited(_newSubtask(item));
            },
            itemBuilder: (_) => [
              const PopupMenuItem(value: 'edit', child: Text('编辑')),
              const PopupMenuItem(value: 'postpone', child: Text('推迟一天')),
              if (!item.completed) const PopupMenuItem(value: 'subtask', child: Text('新增子任务')),
              if (item.remind && !item.completed)
                const PopupMenuItem(value: 'snooze', child: Text('10分钟后提醒')),
              if (item.linkedContentItemId != null)
                const PopupMenuItem(value: 'note', child: Text('查看关联备忘录')),
              const PopupMenuItem(value: 'delete', child: Text('删除')),
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _newSubtask(TodoItem parent) async {
    final draft = await showModalBottomSheet<Map<String, Object?>>(
      context: context, isScrollControlled: true, showDragHandle: true,
      builder: (_) => TodoEditorSheet(initial: null, lists: _lists,
        parentChoices: _all, status: _status, defaultListId: parent.listId,
        defaultParentId: parent.id),
    );
    if (draft == null) return;
    final id = TodoClient.newUuid();
    await _apply(() async { await _client.create({'id': id, ...draft}); });
  }
}

class TodoEditorSheet extends StatefulWidget {
  const TodoEditorSheet({
    super.key, this.initial, required this.lists, required this.parentChoices,
    required this.status, this.defaultListId, this.defaultParentId,
  });
  final TodoItem? initial;
  final List<TodoListModel> lists;
  final List<TodoItem> parentChoices;
  final TodoStatus? status;
  final String? defaultListId, defaultParentId;

  @override
  State<TodoEditorSheet> createState() => _TodoEditorSheetState();
}

class _TodoEditorSheetState extends State<TodoEditorSheet> {
  late final _title = TextEditingController(text: widget.initial?.title ?? '');
  late final _detail = TextEditingController(text: widget.initial?.detail ?? '');
  late final _tags = TextEditingController(text: widget.initial?.tags.join('，') ?? '');
  late String _listId = widget.initial?.listId ?? widget.defaultListId ?? 'inbox';
  late int _priority = widget.initial?.priority ?? 1;
  late DateTime? _date = widget.initial?.dueDate == null
      ? null : DateTime.tryParse(widget.initial!.dueDate!);
  late TimeOfDay? _time = widget.initial?.dueTime == null ? null : _decodeTime(widget.initial!.dueTime!);
  late String _repeat = widget.initial?.repeatRule ?? '';
  late String? _parentId = widget.initial?.parentId ?? widget.defaultParentId;
  late String? _linkedId = widget.initial?.linkedContentItemId;
  late bool _remind = widget.initial?.remind ?? false;
  String? _linkedTitle;
  bool _loadingNote = false;

  static TimeOfDay? _decodeTime(String value) {
    final parts = value.split(':');
    if (parts.length != 2) return null;
    final h = int.tryParse(parts[0]), m = int.tryParse(parts[1]);
    return h == null || m == null ? null : TimeOfDay(hour: h, minute: m);
  }

  @override
  void dispose() {
    _title.dispose(); _detail.dispose(); _tags.dispose();
    super.dispose();
  }

  Future<void> _chooseDate() async {
    final now = DateTime.now();
    final picked = await showDatePicker(context: context,
      initialDate: _date ?? now, firstDate: DateTime(2000), lastDate: DateTime(2100));
    if (picked != null && mounted) setState(() => _date = picked);
  }
  Future<void> _chooseTime() async {
    final picked = await showTimePicker(context: context,
      initialTime: _time ?? TimeOfDay.now());
    if (picked != null && mounted) setState(() => _time = picked);
  }

  Future<void> _chooseNote() async {
    if (_loadingNote) return;
    setState(() => _loadingNote = true);
    const documents = DocumentsWorkspaceClient();
    final search = TextEditingController();
    try {
      Map<String, Object?> page = await documents.listPrimaryNotes(limit: 10);
      if (page['authority'] != 'file' || page['items'] is! List) {
        throw const FormatException('Invalid file note catalog');
      }
      if (!mounted) return;
      final chosen = await showDialog<Map<String, String>?>(
        context: context,
        builder: (dialogContext) => StatefulBuilder(builder: (dialogContext, redraw) =>
          AlertDialog(
            title: const Text('关联新文件备忘录'),
            content: SizedBox(width: 360, height: 360, child: Column(children: [
              TextField(controller: search,
                decoration: InputDecoration(
                  hintText: '按标题或正文中的原文字词查找',
                  suffixIcon: IconButton(
                    onPressed: () async {
                      try {
                        final query = search.text.trim();
                        final result = query.isEmpty
                            ? await documents.listPrimaryNotes(limit: 10)
                            : await documents.searchPrimaryNotes(query: query, limit: 10);
                        if (result['authority'] != 'file' || result['items'] is! List) {
                          throw const FormatException('Invalid note search');
                        }
                        if (dialogContext.mounted) redraw(() => page = result);
                      } catch (_) { /* Retain earlier verified results. */ }
                    },
                    icon: const Icon(Icons.search),
                  ),
                ),
              ),
              if (page['hasMore'] == true)
                const Text('仅显示已核验的前10项；可输入字词缩小范围'),
              Expanded(child: ListView(children: [
                ListTile(title: const Text('解除关联'),
                  onTap: () => Navigator.pop(dialogContext, {'id': '', 'title': ''})),
                for (final raw in page['items'] as List)
                  if (raw is Map &&
                      raw['authority'] == 'file' &&
                      raw['itemId'] is String &&
                      raw['title'] is String)
                    ListTile(title: Text(raw['title'] as String),
                      onTap: () => Navigator.pop(dialogContext, {
                        'id': raw['itemId'] as String,
                        'title': raw['title'] as String,
                      })),
              ])),
            ])),
            actions: [
              TextButton(onPressed: () => Navigator.pop(dialogContext),
                child: const Text('取消')),
            ],
          ),
        ),
      );
      if (chosen != null && mounted) setState(() {
        _linkedId = chosen['id']!.isEmpty ? null : chosen['id'];
        _linkedTitle = chosen['title'];
      });
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('无法读取新文件备忘录：' + error.toString())));
    } finally {
      search.dispose();
      if (mounted) setState(() => _loadingNote = false);
    }
  }

  void _save() {
    if (_title.text.trim().isEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('请输入待办标题')));
      return;
    }
    if (_remind && (_date == null || _time == null)) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('启用提醒需要明确的日期与时间')));
      return;
    }
    final day = _date == null ? null :
        _date!.year.toString().padLeft(4, '0') + '-' +
        _date!.month.toString().padLeft(2, '0') + '-' +
        _date!.day.toString().padLeft(2, '0');
    final time = _time == null ? null :
        _time!.hour.toString().padLeft(2, '0') + ':' +
        _time!.minute.toString().padLeft(2, '0');
    Navigator.of(context).pop(<String, Object?>{
      'title': _title.text.trim(), 'detail': _detail.text.trim(),
      'listId': _listId, 'priority': _priority,
      'tags': _tags.text.split(RegExp(r'[,，\n]')).map((s) => s.trim())
          .where((s) => s.isNotEmpty).toSet().toList(),
      'dueDate': day, 'dueTime': day == null ? null : time,
      'zone': widget.initial?.zone ?? widget.status?.zone ?? 'Etc/UTC',
      'repeatRule': day == null ? '' : _repeat,
      'parentId': _parentId, 'linkedContentItemId': _linkedId,
      'remind': _remind,
    });
  }

  @override
  Widget build(BuildContext context) {
    final day = _date == null ? '选择日期（可留空）' :
        _date!.year.toString() + '-' + _date!.month.toString().padLeft(2, '0') + '-' +
        _date!.day.toString().padLeft(2, '0');
    final clock = _time == null ? '全天/未设时刻' : _time!.format(context);
    final parents = widget.parentChoices.where((candidate) =>
      candidate.id != widget.initial?.id && !candidate.completed &&
      candidate.parentId != widget.initial?.id).toList();
    return SafeArea(child: Padding(
      padding: EdgeInsets.only(bottom: MediaQuery.viewInsetsOf(context).bottom),
      child: FractionallySizedBox(heightFactor: .90, child: Column(children: [
        Padding(padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Row(children: [
            Expanded(child: Text(widget.initial == null ? '新增待办' : '编辑待办',
              style: Theme.of(context).textTheme.titleLarge)),
            FilledButton(onPressed: _save, child: const Text('保存')),
          ])),
        Expanded(child: ListView(padding: const EdgeInsets.all(16), children: [
          TextField(controller: _title, maxLength: 160,
            decoration: const InputDecoration(labelText: '事项标题 *')),
          TextField(controller: _detail, maxLines: 3, maxLength: 12000,
            decoration: const InputDecoration(labelText: '详细说明')),
          DropdownButtonFormField<String>(
            value: _listId,
            decoration: const InputDecoration(labelText: '所属清单'),
            items: widget.lists.map((l) =>
                DropdownMenuItem(value: l.id, child: Text(l.title))).toList(),
            onChanged: (value) => setState(() => _listId = value ?? 'inbox'),
          ),
          DropdownButtonFormField<int>(
            value: _priority, decoration: const InputDecoration(labelText: '优先级'),
            items: const [
              DropdownMenuItem(value: 0, child: Text('无')),
              DropdownMenuItem(value: 1, child: Text('普通')),
              DropdownMenuItem(value: 2, child: Text('较高')),
              DropdownMenuItem(value: 3, child: Text('重要')),
            ],
            onChanged: (v) => setState(() => _priority = v ?? 1),
          ),
          TextField(controller: _tags,
            decoration: const InputDecoration(labelText: '标签（用逗号分隔）')),
          const SizedBox(height: 8),
          Row(children: [
            Expanded(child: OutlinedButton.icon(onPressed: _chooseDate,
              icon: const Icon(Icons.event), label: Text(day))),
            IconButton(tooltip: '清除日期', icon: const Icon(Icons.clear),
              onPressed: () => setState(() {
                _date = null; _time = null; _remind = false; _repeat = '';
              })),
          ]),
          OutlinedButton.icon(onPressed: _date == null ? null : _chooseTime,
            icon: const Icon(Icons.schedule), label: Text(clock)),
          if (_time != null)
            TextButton(onPressed: () => setState(() { _time = null; _remind = false; }),
              child: const Text('改为全天事项（没有具体提醒时间）')),
          SwitchListTile.adaptive(
            title: const Text('在指定时刻提醒'),
            subtitle: const Text('事项保存与提醒调度是两种不同状态'),
            value: _remind, onChanged: _date != null && _time != null
              ? (value) => setState(() => _remind = value) : null,
          ),
          DropdownButtonFormField<String>(
            value: _repeat,
            decoration: const InputDecoration(labelText: '重复规则（完成后创建下一次）'),
            items: const [
              DropdownMenuItem(value: '', child: Text('不重复')),
              DropdownMenuItem(value: 'daily', child: Text('每天')),
              DropdownMenuItem(value: 'weekly', child: Text('每周')),
              DropdownMenuItem(value: 'monthly', child: Text('每月')),
            ],
            onChanged: _date == null ? null : (v) => setState(() => _repeat = v ?? ''),
          ),
          DropdownButtonFormField<String?>(
            value: _parentId,
            decoration: const InputDecoration(labelText: '子任务归属'),
            isExpanded: true,
            items: [
              const DropdownMenuItem<String?>(value: null, child: Text('独立事项')),
              ...parents.map((p) => DropdownMenuItem<String?>(
                value: p.id, child: Text(p.title, overflow: TextOverflow.ellipsis))),
            ],
            onChanged: (v) => setState(() => _parentId = v),
          ),
          ListTile(
            leading: const Icon(Icons.note_alt_outlined),
            title: Text(_linkedTitle ??
                (_linkedId == null ? '关联备忘录（可选）' : '已关联来源：' + _linkedId!)),
            subtitle: const Text('复用 B05 内容库；来源删除不会删除本事项'),
            trailing: const Icon(Icons.chevron_right),
            onTap: _loadingNote ? null : _chooseNote,
          ),
          if (_remind) Text('提醒时区：' +
              (widget.initial?.zone ?? widget.status?.zone ?? 'Etc/UTC')),
          const SizedBox(height: 16),
        ])),
      ])),
    ));
  }
}
