import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../content/documents_workspace_client.dart';
import '../models/route_rule.dart';
import '../services/android_router.dart';
import '../services/route_repository.dart';
import 'action_core.dart';

enum ActionStatus {
  pendingConfirmation, executing, launchedExternal, confirmed,
  userMarkedCompleted, cancelled, failed, unknown,
}
class ActionOutcome {
  const ActionOutcome(this.status, this.message, {this.receiptKey});
  final ActionStatus status;
  final String message;
  final String? receiptKey;
}
class ActionAuditRecord {
  const ActionAuditRecord({
    required this.planId, required this.actionId, required this.status,
    required this.timestamp, this.receiptKey,
  });
  final String planId, actionId;
  final ActionStatus status;
  final DateTime timestamp;
  final String? receiptKey;
  ActionAuditRecord copyWith({ActionStatus? status}) => ActionAuditRecord(
    planId: planId, actionId: actionId, timestamp: timestamp,
    status: status ?? this.status, receiptKey: receiptKey);
  Map<String, Object?> toJson() => {
    'planId': planId, 'actionId': actionId, 'status': status.name,
    'timestamp': timestamp.toUtc().toIso8601String(),
    if (receiptKey != null) 'receiptKey': receiptKey,
  };
  factory ActionAuditRecord.fromJson(Object? input) {
    if (input is! Map || input['planId'] is! String ||
        input['actionId'] is! String || input['timestamp'] is! String ||
        input['status'] is! String) {
      throw const FormatException('Malformed Action Hub record');
    }
    final state = ActionStatus.values.where(
        (s) => s.name == input['status']).firstOrNull;
    final timestamp = DateTime.tryParse(input['timestamp'] as String);
    final id = input['planId'] as String, action = input['actionId'] as String;
    if (state == null || timestamp == null || id.length > 100 ||
        !ActionIds.all.contains(action) ||
        (input['receiptKey'] != null && input['receiptKey'] is! String)) {
      throw const FormatException('Invalid Action Hub record');
    }
    return ActionAuditRecord(planId: id, actionId: action,
      status: state == ActionStatus.executing ? ActionStatus.unknown : state,
      timestamp: timestamp, receiptKey: input['receiptKey'] as String?);
  }
}

/// Records ONLY action ID, opaque plan ID, status and optional file-note ID.
/// Never persists copied text, queries, URLs, private notes, secrets or plans.
abstract interface class ActionAuditStore {
  Future<List<ActionAuditRecord>> load();
  Future<void> save(List<ActionAuditRecord> entries);
  Future<void> clear();
}
class PreferencesActionAuditStore implements ActionAuditStore {
  PreferencesActionAuditStore({SharedPreferencesAsync? preferences})
      : _preferences = preferences ?? SharedPreferencesAsync();
  static const key = 'omniflow.actions.audit.v1';
  final SharedPreferencesAsync _preferences;
  @override Future<List<ActionAuditRecord>> load() async {
    final raw = await _preferences.getString(key);
    if (raw == null) return [];
    final parsed = jsonDecode(raw);
    if (parsed is! Map || parsed['schemaVersion'] != 1 ||
        parsed['items'] is! List || (parsed['items'] as List).length > 50) {
      throw const FormatException('Unsupported action audit format');
    }
    return (parsed['items'] as List).map(ActionAuditRecord.fromJson).toList();
  }
  @override Future<void> save(List<ActionAuditRecord> entries) =>
      _preferences.setString(key, jsonEncode({
        'schemaVersion': 1, 'items': entries.take(50)
            .map((record) => record.toJson()).toList(),
      }));
  @override Future<void> clear() => _preferences.remove(key);
}

abstract interface class ActionPlatform {
  Future<List<AndroidAppInfo>> listApps();
  Future<ActionOutcome> dispatch(ActionPlan plan);
}

abstract interface class ActionTargetPlatform {
  Future<List<AndroidAppInfo>> listTargets(String actionId);
}

class ChannelActionPlatform implements ActionPlatform, ActionTargetPlatform {
  ChannelActionPlatform({MethodChannel? channel})
      : _channel = channel ?? const MethodChannel('dev.omniflow/actions.v1');
  final MethodChannel _channel;
  @override Future<List<AndroidAppInfo>> listApps() async {
    final data = await _channel.invokeMethod<List<dynamic>>('listApps');
    if (data == null) throw StateError('Android 未返回应用列表');
    return data.map((value) => AndroidAppInfo.fromMap(value as Map)).toList();
  }
  @override Future<List<AndroidAppInfo>> listTargets(String actionId) async {
    final data = await _channel.invokeMethod<List<dynamic>>(
      'listTargets', {'actionId': actionId},
    );
    if (data == null) throw StateError('Android 未返回动作目标列表');
    return data.map((value) => AndroidAppInfo.fromMap(value as Map)).toList();
  }

  @override Future<ActionOutcome> dispatch(ActionPlan plan) async {
    final reply = await _channel.invokeMethod<Map<dynamic, dynamic>>(
      'dispatch', {
        'planId': plan.planId, 'revision': plan.revision,
        'signature': plan.signature,
        'actionId': plan.actionId, 'arguments': plan.arguments,
      },
    );
    if (reply == null) throw StateError('原生执行器未返回结果');
    return switch (reply['status']) {
      'launched_external' => const ActionOutcome(ActionStatus.launchedExternal,
          '已发起外部应用，请在目标应用中确认实际完成情况'),
      'completed' => const ActionOutcome(ActionStatus.confirmed, '系统本地操作已完成'),
      'unknown' => const ActionOutcome(ActionStatus.unknown,
          '该请求此前已消费，执行结果未知；不会自动重试'),
      _ => const ActionOutcome(ActionStatus.unknown,
          '原生执行器返回无法确认的状态'),
    };
  }
}
class ActionExecutor {
  ActionExecutor({ActionPlatform? platform, DocumentsWorkspaceClient? documents})
      : platform = platform ?? ChannelActionPlatform(),
        documents = documents ?? const DocumentsWorkspaceClient();

  final ActionPlatform platform;
  final DocumentsWorkspaceClient documents;

  /// The plan contains 144 secure-random bits. Derive one stable v4 UUID for
  /// this approved save, so a lost reply can only be queried, never reissued
  /// with a different identity. Audit stores no note content or URL.
  static String? receiptKeyForPlan(String planId) {
    if (!planId.startsWith('a-')) return null;
    try {
      final random = base64Url.decode(base64Url.normalize(planId.substring(2)));
      if (random.length != 18) return null;
      final bytes = random.take(16).toList();
      bytes[6] = (bytes[6] & 0x0f) | 0x40;
      bytes[8] = (bytes[8] & 0x3f) | 0x80;
      final hex = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
      final id = '${hex.substring(0, 8)}-${hex.substring(8, 12)}-'
          '${hex.substring(12, 16)}-${hex.substring(16, 20)}-'
          '${hex.substring(20)}';
      return 'file-note:$id';
    } on FormatException {
      return null;
    }
  }

  Future<ActionOutcome> execute(ActionPlan plan, {int? createdAt}) async {
    if (!ActionIds.all.contains(plan.actionId)) {
      return const ActionOutcome(ActionStatus.failed, '动作不在白名单中');
    }
    if (plan.actionId == ActionIds.save) {
      return _saveFileNote(
        plan, createdAt: createdAt ?? DateTime.now().toUtc().millisecondsSinceEpoch);
    }
    try {
      return await platform.dispatch(plan);
    } on PlatformException catch (error) {
      if (error.code == 'ALREADY_CONSUMED') {
        return const ActionOutcome(ActionStatus.unknown, '动作已提交过，不能再次执行');
      }
      if (error.code == 'LAUNCH_UNCERTAIN') {
        return const ActionOutcome(ActionStatus.unknown,
            '外部交接结果未知；不会自动重试，请到指定应用检查');
      }
      return ActionOutcome(ActionStatus.failed, switch (error.code) {
        'NO_HANDLER' || 'NO_TARGET' => '目标应用不可用，未自动更换目标',
        'STALE_PLAN' => '来源或目标配置已变化，请重新预览并确认',
        'RESERVATION_FAILED' => '无法持久化一次性执行预留；动作未执行',
        'SECURITY' => 'Android 拒绝该操作或权限不足',
        'INVALID_INPUT' => '动作参数不符合系统限制',
        _ => '设备动作未能正常发起（' + error.code + '）',
      });
    } on MissingPluginException {
      return const ActionOutcome(ActionStatus.failed, '当前 Android Host 没有安装动作桥接');
    } catch (_) {
      return const ActionOutcome(ActionStatus.unknown,
          '外部操作结果未知；不会自动重复执行');
    }
  }

  Future<ActionOutcome> _saveFileNote(ActionPlan plan, {
    required int createdAt,
  }) async {
    final args = plan.arguments;
    final kind = args['kind'];
    final title = args['title'], body = args['text'];
    final key = receiptKeyForPlan(plan.planId);
    if (key == null || createdAt < 0 ||
        (kind != 'note' && kind != 'web') ||
        title is! String || title.trim().isEmpty ||
        body is! String || body.trim().isEmpty) {
      return const ActionOutcome(ActionStatus.failed, '文件笔记参数无效');
    }
    final id = key.substring('file-note:'.length);
    try {
      final receipt = await documents.createPrimaryNote(
        itemId: id,
        createdAt: createdAt,
        title: title,
        // Preserve the URL as literal text; never claim it is extracted HTML.
        body: body,
        tags: kind == 'web' ? const ['saved-link'] : const [],
      );
      if (receipt['state'] != 'file_primary' ||
          receipt['authority'] != 'file' ||
          receipt['itemId'] != id || receipt['revision'] != 1 ||
          (receipt['commitSha256'] is! String ||
              (receipt['commitSha256'] as String).isEmpty)) {
        return ActionOutcome(ActionStatus.unknown,
            '文件写入返回不可验证的回执；不会自动重复写入',
            receiptKey: key);
      }
      return ActionOutcome(ActionStatus.confirmed,
          '已保存为 Markdown 笔记（ID：$id）', receiptKey: key);
    } on PlatformException catch (error) {
      if (error.code == 'UNCONFIGURED') {
        return const ActionOutcome(ActionStatus.failed,
            '请先在备忘录中授权用户文件夹，再重新创建保存计划');
      }
      if (const {'INVALID_INPUT', 'INVALID_TITLE', 'INVALID_BODY', 'INVALID_TAGS'}
          .contains(error.code)) {
        return ActionOutcome(ActionStatus.failed,
            '文件笔记数据无效（${error.code}）', receiptKey: key);
      }
      // An interrupted Provider response may follow a durable commit.
      return recoverFileNoteReceipt(key);
    } on MissingPluginException {
      return const ActionOutcome(ActionStatus.failed,
          '当前 Android Host 未接入文件笔记工作区');
    } catch (_) {
      return recoverFileNoteReceipt(key);
    }
  }

  Future<ActionOutcome> recoverFileNoteReceipt(String key) async {
    final match = RegExp(
      r'^file-note:([0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12})$',
    ).firstMatch(key);
    if (match == null) {
      return const ActionOutcome(ActionStatus.unknown,
          '旧内容库回执不再使用；没有执行新的文件写入');
    }
    final id = match.group(1)!;
    try {
      // Native verifies the SAF head, marker and Markdown bytes.
      final note = await documents.readPrimaryNote(id);
      if (note['state'] == 'file_primary' &&
          note['authority'] == 'file' &&
          note['itemId'] == id &&
          note['revision'] is int &&
          (note['revision'] as int) >= 1 &&
          note['commitSha256'] is String &&
          (note['commitSha256'] as String).isNotEmpty) {
        return ActionOutcome(ActionStatus.confirmed,
            '已核验原 Markdown 笔记：$id', receiptKey: key);
      }
    } catch (_) {
      // Revoked permission and interrupted writes are unknown, never success.
    }
    return ActionOutcome(ActionStatus.unknown,
        '文件写入结果尚不确定；请检查工作区，不会自动重试',
        receiptKey: key);
  }

  // Android workspace owns the channel; there is no per-executor resource.
  void dispose() {}
}

/// A single plan can be consumed once. Approval binds ID + revision + values.
class ActionCoordinator extends ChangeNotifier {
  ActionCoordinator({
    ActionExecutor? executor, ActionAuditStore? store,
    RuleStore? rules, ActionClock? clock,
  }) : executor = executor ?? ActionExecutor(),
       store = store ?? PreferencesActionAuditStore(),
       rules = rules ?? RouteRepository(),
       clock = clock ?? DateTime.now;
  final ActionExecutor executor;
  final ActionAuditStore store;
  final RuleStore rules;
  final ActionClock clock;
  final ActionRegistry registry = ActionRegistry();
  final DeterministicActionParser parser = const DeterministicActionParser();
  bool _disposed = false, _loaded = false, _busy = false;
  String? error;
  ActionPlan? plan;
  ActionOutcome? outcome;
  List<ActionAuditRecord> history = [];
  final Set<String> _consumed = {};
  int _revision = 0;
  bool get ready => _loaded;
  bool get busy => _busy;

  void _notify() { if (!_disposed) notifyListeners(); }
  Future<void> load() async {
    if (_disposed || _loaded) return;
    try {
      history = await store.load();
      _loaded = true;
      error = null;
    } catch (_) {
      error = '无法读取执行记录，暂时禁止执行以避免丢失审计信息';
    }
    _notify();
  }
  Future<List<AndroidAppInfo>> listApps() => executor.platform.listApps();
  Future<List<RouteRule>> listRules() => rules.load();
  Future<List<AndroidAppInfo>> listTargets(String actionId) {
    final platform = executor.platform;
    if (platform is! ActionTargetPlatform) {
      return Future<List<AndroidAppInfo>>.value(const []);
    }
    return (platform as ActionTargetPlatform).listTargets(actionId);
  }

  /// Invalidates any previously shown preview or approval, including
  /// model/network results still awaiting resolution.
  void invalidatePlan() {
    if (_busy || _disposed) return;
    ++_revision;
    plan = null;
    outcome = null;
    _notify();
  }

  Future<void> proposeText(String text) =>
      propose(parser.parse(text, clock: clock));

  Future<void> propose(ActionDraft draft) async {
    if (_busy || _disposed) return;
    // The old plan is immediately invalid, including while async resolution runs.
    final version = ++_revision;
    plan = null;
    outcome = null;
    error = null;
    _notify();
    try {
      final apps = await listApps();
      final sources = await listRules();
      final targets = draft.actionId == ActionIds.calendar
          ? await listTargets(ActionIds.calendar)
          : const <AndroidAppInfo>[];
      if (version != _revision || _disposed) return;
      final prepared = registry.prepare(draft,
        apps: apps, rules: sources, calendarApps: targets,
        clock: clock, revision: version);
      plan = prepared;
    } on ActionInputException catch (e) {
      error = e.message;
    } catch (_) {
      error = '读取设备应用或搜索配置失败；未创建待确认计划';
    }
    _notify();
  }

  /// Returning false never dispatches an operation.
  Future<bool> executeApproved(ActionApproval approval) async {
    final captured = plan;
    if (!_loaded || _busy || _disposed || captured == null ||
        !approval.matches(captured) ||
        !_consumed.add(approval.signature)) {
      return false;
    }
    _busy = true;
    plan = null; // No stale approval survives rebuild or navigation.
    error = null;
    _notify();
    final key = captured.actionId == ActionIds.save
        ? ActionExecutor.receiptKeyForPlan(captured.planId) : null;
    final record = ActionAuditRecord(planId: captured.planId,
      actionId: captured.actionId, status: ActionStatus.executing,
      timestamp: clock().toUtc(), receiptKey: key);
    try {
      await _saveRecord(record);
    } catch (_) {
      outcome = const ActionOutcome(ActionStatus.failed,
          '无法持久化动作审计；为安全起见未执行');
      _busy = false;
      _notify();
      return false;
    }
    ActionOutcome result;
    try { result = await executor.execute(captured,
        createdAt: record.timestamp.millisecondsSinceEpoch); }
    catch (_) {
      result = const ActionOutcome(ActionStatus.unknown,
          '执行结果未知，不会自动重试');
    }
    outcome = result;
    try {
      await _saveRecord(record.copyWith(status: result.status));
    } catch (_) {
      error = '动作已发起，但执行记录更新失败；不要重复执行';
    }
    _busy = false;
    _notify();
    return true;
  }

  Future<void> cancelPlan() async {
    if (_busy || _disposed || plan == null) return;
    final cancelled = plan!;
    plan = null;
    ++_revision;
    outcome = const ActionOutcome(ActionStatus.cancelled, '用户取消了待执行计划');
    _notify();
    if (_loaded) {
      try {
        await _saveRecord(ActionAuditRecord(planId: cancelled.planId,
          actionId: cancelled.actionId, status: ActionStatus.cancelled,
          timestamp: clock().toUtc()));
      } catch (_) { error = '取消已生效，但记录保存失败'; _notify(); }
    }
  }

  Future<void> recoverReceipt(ActionAuditRecord record) async {
    if (!_loaded || _busy || record.actionId != ActionIds.save ||
        record.receiptKey == null || record.status != ActionStatus.unknown) return;
    _busy = true; _notify();
    final recovered = await executor.recoverFileNoteReceipt(record.receiptKey!);
    outcome = recovered;
    try {
      await _saveRecord(record.copyWith(status: recovered.status));
    } catch (_) { error = '回执查询结果无法保存'; }
    _busy = false; _notify();
  }

  Future<void> markLatestExternalCompleted() async {
    if (_busy || !_loaded) return;
    final index = history.indexWhere(
      (record) => record.status == ActionStatus.launchedExternal,
    );
    if (index < 0) return;
    final record = history[index];
    final changed = record.copyWith(status: ActionStatus.userMarkedCompleted);
    try {
      await _saveRecord(changed);
      outcome = const ActionOutcome(
        ActionStatus.userMarkedCompleted,
        '已由用户标记完成；这不是目标应用返回的系统完成回执',
      );
    } catch (_) {
      error = '用户标记未能写入执行记录；原状态保持不变';
    }
    _notify();
  }

  Future<void> clearHistory() async {
    if (_busy || !_loaded) return;
    await store.clear();
    history = [];
    _notify();
  }
  Future<void> _saveRecord(ActionAuditRecord record) async {
    final next = [record, ...history.where((r) => r.planId != record.planId)]
        .take(50).toList();
    await store.save(next);
    history = next;
    _notify();
  }
  @override void dispose() {
    _disposed = true;
    executor.dispose();
    super.dispose();
  }
}
