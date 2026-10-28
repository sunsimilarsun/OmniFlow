/// UI destination contract, mirrored by native WorkspaceContract.kt.
/// This does not execute actions or claim dynamically installed features.
enum WorkspaceDestination {
  settings('settings', '/settings'),
  searchConfig('search_config', '/search-config'),
  infoHub('info_hub', '/info'),
  todos('todos', '/todos'),
  actionHub('action_hub', '/actions'),
  aiHandoff('ai_handoff', '/ai-handoff'),
  contentDetail('content_detail', '/content-detail'),
  retiredMail('mail', '/mail'),
  unsupported('unsupported', '/unsupported');

  const WorkspaceDestination(this.wireValue, this.route);
  final String wireValue;
  final String route;

  static WorkspaceDestination fromWire(String? value) => switch (value) {
    null || '' || 'settings' => settings,
    'search_config' => searchConfig,
    'info_hub' => infoHub,
    'todos' => todos,
    'action_hub' => actionHub,
    'ai_handoff' => aiHandoff,
    // Legacy B05 content UUIDs are never routed into the fresh workspace.
    'content_detail' => unsupported,
    'mail' => retiredMail,
    _ => unsupported,
  };
}

class WorkspaceLaunch {
  const WorkspaceLaunch({
    required this.requestId,
    required this.destination,
    this.contentItemId,
    this.aiInput,
    this.todoItemId,
    this.aiRequestId,
    this.aiAutoSendAllowed = false,
  });
  final String requestId;
  final WorkspaceDestination destination;
  final String? contentItemId;
  final String? todoItemId;

  /// Explicit, bounded Router text. Never a send/execute instruction.
  final String? aiInput;

  /// Business identity is durable; the navigation mailbox identity is not.
  final String? aiRequestId;

  /// Granted once by a fresh native Router tap, never by restored navigation.
  final bool aiAutoSendAllowed;

  static WorkspaceLaunch parse(Object? raw) {
    if (raw is! Map || raw['schemaVersion'] != 1) {
      throw const FormatException('Unsupported workspace envelope');
    }
    final id = raw['requestId'];
    final destination = raw['destination'];
    if (id is! String ||
        id.isEmpty ||
        id.length > 96 ||
        !RegExp(r'^[A-Za-z0-9_-]+:[1-9][0-9]*$').hasMatch(id) ||
        destination is! String) {
      throw const FormatException('Invalid workspace envelope');
    }
    final target = WorkspaceDestination.fromWire(destination);
    final contentId = raw['contentItemId'];
    final validContentId =
        contentId is String &&
        RegExp(
          r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
        ).hasMatch(contentId);
    if (target == WorkspaceDestination.contentDetail && !validContentId ||
        target != WorkspaceDestination.contentDetail && contentId != null) {
      throw const FormatException('Invalid content workspace reference');
    }
    final todoId = raw['todoItemId'];
    if (todoId != null &&
        (target != WorkspaceDestination.todos ||
            todoId is! String ||
            !RegExp(
              r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
            ).hasMatch(todoId))) {
      throw const FormatException('Invalid todo workspace reference');
    }
    final input = raw['aiInput'];
    if (target == WorkspaceDestination.aiHandoff) {
      if (input != null &&
          (input is! String ||
              input.trim().isEmpty ||
              input.length > 16000 ||
              input.contains('\u0000'))) {
        throw const FormatException('Invalid Router AI input');
      }
    } else if (input != null) {
      throw const FormatException('AI text belongs only to AI handoff');
    }
    final aiId = raw['aiRequestId'];
    final automatic = raw['aiAutoSendAllowed'];
    if (aiId != null &&
            (target != WorkspaceDestination.aiHandoff ||
                aiId is! String ||
                !RegExp(
                  r'^router-ai-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
                ).hasMatch(aiId)) ||
        automatic != null && (automatic is! bool || aiId == null) ||
        automatic == true && input == null) {
      throw const FormatException('Invalid Router draft permission');
    }
    return WorkspaceLaunch(
      requestId: id,
      destination: target,
      contentItemId: target == WorkspaceDestination.contentDetail
          ? contentId as String
          : null,
      todoItemId: todoId as String?,
      aiInput: target == WorkspaceDestination.aiHandoff
          ? input as String?
          : null,
      aiRequestId: aiId as String?,
      aiAutoSendAllowed: automatic == true,
    );
  }
}

/// Transport is injected for tests. No UI/network/plugin construction here.
abstract class WorkspaceLaunchTransport {
  Future<WorkspaceLaunch?> readPending();
  Future<bool> acknowledge(String requestId);
}

/// Serialize native launch notifications and await a real navigation application
/// before ACK. Initial page acknowledgement is called AFTER the first frame.
/// No polling timer, side effects, disk access, or unbounded navigation stack.
class WorkspaceLaunchPump {
  WorkspaceLaunchPump({
    required WorkspaceLaunchTransport transport,
    required Future<bool> Function(WorkspaceDestination) navigate,
    Future<bool> Function(WorkspaceLaunch)? navigateLaunch,
    required void Function() onFailure,
  }) : _transport = transport,
       _navigate = navigate,
       _navigateLaunch = navigateLaunch,
       _onFailure = onFailure;

  final WorkspaceLaunchTransport _transport;
  final Future<bool> Function(WorkspaceDestination) _navigate;
  final Future<bool> Function(WorkspaceLaunch)? _navigateLaunch;
  final void Function() _onFailure;
  Future<void>? _inFlight;
  String? _appliedId;
  bool _requested = false;
  bool _started = false;
  bool _disposed = false;

  Future<void> start(WorkspaceLaunch? initial) async {
    if (_disposed || _started) return;
    _started = true;
    // The caller rendered this request as the only initial root.
    if (initial != null) _appliedId = initial.requestId;
    await requestDrain();
  }

  Future<void> requestDrain() {
    if (_disposed) return Future<void>.value();
    _requested = true;
    if (!_started) return Future<void>.value();
    return _inFlight ??= Future<void>(_drain).whenComplete(() {
      _inFlight = null;
      if (_requested && !_disposed) requestDrain();
    });
  }

  Future<void> _drain() async {
    try {
      // The mailbox keeps only one pending intent. Bound each drain so an
      // invalid host cannot trap the UI in an endless ACK/read loop.
      var attempts = 0;
      while (!_disposed && (_requested || attempts > 0)) {
        _requested = false;
        final launch = await _transport.readPending();
        if (_disposed || launch == null) return;
        if (++attempts > 16) throw StateError('Workspace drain exceeded limit');
        if (_appliedId != launch.requestId) {
          final applied = _navigateLaunch != null
              ? await _navigateLaunch(launch)
              : launch.destination != WorkspaceDestination.contentDetail &&
                    launch.todoItemId == null &&
                    await _navigate(launch.destination);
          if (_disposed) return;
          if (!applied) throw StateError('Workspace navigator not ready');
          _appliedId = launch.requestId;
        }
        await _transport.acknowledge(launch.requestId);
        // Re-read even on ACK=false: a newer native intent may have replaced it.
        // On a lost ACK the same id is acknowledged again, not navigated again.
      }
    } catch (_) {
      _requested =
          false; // Do not spin on a broken channel. Resume/tap can retry.
      if (!_disposed) _onFailure();
    }
  }

  void dispose() {
    _disposed = true;
    _requested = false;
  }
}
