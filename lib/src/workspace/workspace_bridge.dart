import 'dart:async';

import 'package:flutter/services.dart';

import 'workspace_channel.dart';
import 'workspace_launch.dart';

/// The one Flutter navigation transport. Native sends a wake-only notification;
/// destinations, identities and AI text come exclusively from the bounded
/// getWorkspaceLaunch/ackWorkspaceLaunch mailbox.
///
/// No previous-host callback routing, no persisted mail/content routes, no
/// fallback `getWorkspaceDestination` RPC and no background initialization.
class WorkspaceBridge {
  WorkspaceBridge(this.channel)
    : _transport = ChannelWorkspaceLaunchTransport(channel);

  static const wakeMethod = 'workspaceLaunchUpdated';

  final MethodChannel channel;
  final WorkspaceLaunchTransport _transport;
  WorkspaceLaunch? _initial;
  WorkspaceLaunch? get initialLaunch => _initial;
  WorkspaceLaunchPump? _pump;
  bool _disposed = false;
  bool _attached = false;
  bool _bootstrapFailed = false;

  Future<WorkspaceDestination> bootstrap() async {
    channel.setMethodCallHandler((call) async {
      if (_disposed || call.method != wakeMethod) return;
      if (_attached) unawaited(retry());
    });
    try {
      _initial = await _transport.readPending();
      return _initial?.destination ?? WorkspaceDestination.settings;
    } catch (_) {
      // Missing/broken native mailbox is not an invitation to call an old
      // host or silently turn unknown intents into settings navigation.
      _bootstrapFailed = true;
      return WorkspaceDestination.unsupported;
    }
  }

  /// Attach only after the first frame. The initial request remains pending
  /// until its exact id is acknowledged by the shared mailbox pump.
  Future<void> attach({
    required Future<bool> Function(WorkspaceDestination) navigate,
    Future<bool> Function(WorkspaceLaunch)? navigateLaunch,
    required void Function() onFailure,
    bool initialAlreadyRendered = true,
  }) async {
    if (_disposed || _attached) return;
    _attached = true;
    if (_bootstrapFailed) onFailure();
    _pump = WorkspaceLaunchPump(
      transport: _transport,
      navigate: navigate,
      navigateLaunch: navigateLaunch,
      onFailure: onFailure,
    );
    await _pump!.start(initialAlreadyRendered ? _initial : null);
  }

  Future<void> retry() async {
    if (_disposed || !_attached) return;
    await _pump?.requestDrain();
  }

  void dispose() {
    _disposed = true;
    _pump?.dispose();
    channel.setMethodCallHandler(null);
  }
}
