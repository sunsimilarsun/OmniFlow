import 'dart:math';

import 'package:flutter/services.dart';

/// Native Tasks/tasks.json is authoritative. Flutter keeps no parallel task database.
class TodoClient {
  TodoClient({MethodChannel? channel})
      : _channel = channel ?? const MethodChannel('dev.omniflow/todos.v1');
  final MethodChannel _channel;
  bool _closed = false;

  static String newUuid() {
    final random = Random.secure();
    final bytes = List<int>.generate(16, (_) => random.nextInt(256));
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    final hex = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
    return hex.substring(0, 8) + '-' + hex.substring(8, 12) + '-' +
        hex.substring(12, 16) + '-' + hex.substring(16, 20) + '-' +
        hex.substring(20);
  }

  Future<T> _invoke<T>(String method, [Map<String, Object?> data = const {}]) async {
    if (_closed) throw StateError('待办页面已关闭');
    final value = await _channel.invokeMethod<T>(method, data);
    if (_closed) throw StateError('待办页面已关闭');
    if (value == null) throw const FormatException('原生待办接口返回空结果');
    return value;
  }

  static Map<String, Object?> _map(Object? raw) {
    if (raw is! Map) throw const FormatException('待办接口响应无效');
    return raw.map((key, value) => MapEntry(key.toString(), value));
  }

  Future<TodoStatus> status() async =>
      TodoStatus.fromWire(_map(await _invoke<Object>('status')));
  Future<TodoStatus> setReminders(bool enabled) async =>
      TodoStatus.fromWire(_map(await _invoke<Object>('setReminders', {'enabled': enabled})));
  Future<TodoStatus> requestNotifications() async =>
      TodoStatus.fromWire(_map(await _invoke<Object>('requestNotificationPermission')));
  Future<TodoStatus> requestExact() async =>
      TodoStatus.fromWire(_map(await _invoke<Object>('requestExactPermission')));

  /// Returns a portable, validated JSON snapshot with its source revision.
  Future<({String json, String revision})> exportJson() async {
    final response = _map(await _invoke<Object>('exportJson'));
    return (json: response['json'] as String, revision: response['revision'] as String);
  }

  /// Requires explicit user confirmation and a current revision fence.
  Future<void> restoreJson(String json, String expectedRevision,
      {required bool confirmed}) async {
    await _invoke<Object>('restoreJson', {
      'json': json, 'expectedRevision': expectedRevision, 'confirmed': confirmed,
    });
  }

  /// Recovery is separate from ordinary restore and preserves damaged bytes.
  Future<void> recoverCorruptJson(String json, {required bool confirmed}) async {
    await _invoke<Object>('recoverCorruptJson', {
      'json': json, 'confirmed': confirmed,
    });
  }

  Future<List<TodoListModel>> lists() async {
    final rows = await _invoke<List<Object?>>('lists');
    return rows.map((raw) => TodoListModel.fromWire(_map(raw))).toList();
  }

  Future<TodoPage> list({
    String filter = 'pending', String search = '', String? listId, int limit = 500,
  }) async {
    final payload = _map(await _invoke<Object>('list', {
      'filter': filter, 'search': search, 'limit': limit,
      if (listId != null) 'listId': listId,
    }));
    final rows = payload['items'];
    if (rows is! List) throw const FormatException('事项列表无效');
    return TodoPage(
      rows.map((raw) => TodoItem.fromWire(_map(raw))).toList(),
      payload['hasMore'] == true,
    );
  }

  Future<TodoItem> get(String id) async =>
      TodoItem.fromWire(_map(await _invoke<Object>('get', {'id': id})));

  Future<TodoItem> create(Map<String, Object?> draft) async =>
      TodoItem.fromWire(_map(_map(await _invoke<Object>('create', draft))['item']));

  Future<TodoItem> edit(TodoItem item, Map<String, Object?> draft) async =>
      TodoItem.fromWire(_map(_map(await _invoke<Object>('edit', {
        'id': item.id, 'expectedRevision': item.revision, ...draft,
      }))['item']));

  Future<String?> complete(TodoItem item, bool value) async {
    final result = _map(await _invoke<Object>('complete', {
      'id': item.id, 'expectedRevision': item.revision, 'completed': value,
    }));
    return result['nextId'] as String?;
  }

  Future<void> delete(TodoItem item) async {
    await _invoke<Object>('delete', {'id': item.id, 'expectedRevision': item.revision});
  }
  Future<void> postpone(TodoItem item) async {
    await _invoke<Object>('postpone', {'id': item.id, 'expectedRevision': item.revision});
  }
  Future<void> snooze(TodoItem item, {int minutes = 10}) async {
    await _invoke<Object>('snooze', {'id': item.id, 'minutes': minutes});
  }
  Future<void> batch(String action, List<TodoItem> items) async {
    await _invoke<Object>('batch', {
      'action': action,
      'items': items.map((i) => {'id': i.id, 'expectedRevision': i.revision}).toList(),
    });
  }
  Future<void> createList(String title) async {
    await _invoke<Object>('createList', {'id': newUuid(), 'title': title});
  }
  Future<void> deleteList(String id) async {
    await _invoke<Object>('deleteList', {'id': id});
  }
  void dispose() => _closed = true;
}

class TodoPage {
  const TodoPage(this.items, this.hasMore);
  final List<TodoItem> items;
  final bool hasMore;
}

class TodoListModel {
  const TodoListModel(this.id, this.title);
  final String id;
  final String title;
  factory TodoListModel.fromWire(Map<String, Object?> wire) =>
      TodoListModel(wire['id'] as String, wire['title'] as String);
}

class TodoStatus {
  const TodoStatus({
    required this.optedIn, required this.notificationsGranted,
    required this.exactAllowed, required this.zone,
    required this.canRequestNotifications, required this.canRequestExact,
  });
  final bool optedIn;
  final bool notificationsGranted;
  final bool exactAllowed;
  final String zone;
  final bool canRequestNotifications, canRequestExact;
  factory TodoStatus.fromWire(Map<String, Object?> data) => TodoStatus(
    optedIn: data['optedIn'] == true,
    notificationsGranted: data['notificationsGranted'] == true,
    exactAllowed: data['exactAllowed'] == true,
    zone: data['zone'] as String? ?? 'Etc/UTC',
    canRequestNotifications: data['canRequestNotifications'] == true,
    canRequestExact: data['canRequestExact'] == true,
  );
}

class TodoItem {
  const TodoItem({
    required this.id, required this.title, required this.detail,
    required this.listId, required this.priority, required this.tags,
    required this.completedAt, required this.dueDate, required this.dueTime,
    required this.zone, required this.repeatRule, required this.parentId,
    required this.linkedContentItemId, required this.remind,
    required this.revision, required this.scheduleState,
    required this.scheduledFor, required this.snoozeUntil,
  });
  final String id, title, detail, listId, repeatRule, scheduleState;
  final int priority, revision;
  final List<String> tags;
  final int? completedAt, scheduledFor, snoozeUntil;
  final String? dueDate, dueTime, zone, parentId, linkedContentItemId;
  final bool remind;
  bool get completed => completedAt != null;
  bool get overdue {
    if (completed || dueDate == null) return false;
    final now = DateTime.now();
    final day = now.year.toString().padLeft(4, '0') + '-' +
        now.month.toString().padLeft(2, '0') + '-' +
        now.day.toString().padLeft(2, '0');
    if (dueDate!.compareTo(day) < 0) return true;
    if (dueDate != day || dueTime == null) return false;
    final clock = now.hour.toString().padLeft(2, '0') + ':' +
        now.minute.toString().padLeft(2, '0');
    return dueTime!.compareTo(clock) < 0;
  }

  Map<String, Object?> toDraft() => {
    'title': title, 'detail': detail, 'listId': listId,
    'priority': priority, 'tags': tags, 'dueDate': dueDate, 'dueTime': dueTime,
    'zone': zone, 'repeatRule': repeatRule, 'parentId': parentId,
    'linkedContentItemId': linkedContentItemId, 'remind': remind,
  };

  factory TodoItem.fromWire(Map<String, Object?> wire) {
    int? maybeInt(Object? v) => v is num ? v.toInt() : null;
    return TodoItem(
      id: wire['id'] as String, title: wire['title'] as String? ?? '',
      detail: wire['detail'] as String? ?? '',
      listId: wire['listId'] as String? ?? 'inbox',
      priority: (wire['priority'] as num?)?.toInt() ?? 1,
      tags: (wire['tags'] as List?)?.map((v) => v.toString()).toList() ?? [],
      completedAt: maybeInt(wire['completedAt']),
      dueDate: wire['dueDate'] as String?, dueTime: wire['dueTime'] as String?,
      zone: wire['zone'] as String?, repeatRule: wire['repeatRule'] as String? ?? '',
      parentId: wire['parentId'] as String?,
      linkedContentItemId: wire['linkedContentItemId'] as String?,
      remind: wire['remind'] == true,
      revision: (wire['revision'] as num?)?.toInt() ?? 0,
      scheduleState: wire['scheduleState'] as String? ?? 'off',
      scheduledFor: maybeInt(wire['scheduledFor']),
      snoozeUntil: maybeInt(wire['snoozeUntil']),
    );
  }
}
