import 'dart:async';

import 'package:flutter/services.dart';

import 'workspace_channel.dart';
import 'workspace_launch.dart';

/// Lives only inside the user-opened Flutter workspace. The Router never
/// constructs this object. Legacy callbacks wake a pull/ACK protocol rather
/// than issuing navigation against a possibly unmounted Navigator.
class WorkspaceBridge {
  WorkspaceBridge(this.channel)
      : _transport = ChannelWorkspaceLaunchTransport(channel);
  final MethodChannel channel;
  final WorkspaceLaunchTransport _transport;
  WorkspaceLaunch? _initial;
  WorkspaceLaunch? get initialLaunch => _initial;
  WorkspaceLaunchPump? _pump;
  bool _mailboxSupported = true;
  bool _bootstrapFailed = false;
  bool _disposed = false;
  WorkspaceDestination? _legacyPending;
  bool _legacyDraining = false;
  Future<bool> Function(WorkspaceDestination)? _navigate;
  void Function()? _onFailure;

  static WorkspaceDestination? destinationForCallback(String method) =>
      switch (method) {
        'openSettingsFromNative' => WorkspaceDestination.settings,
        'openSearchConfigFromNative' => WorkspaceDestination.searchConfig,
        'openInfoHubFromNative' => WorkspaceDestination.infoHub,
        'openTodosFromNative' => WorkspaceDestination.todos,
        'openActionHubFromNative' => WorkspaceDestination.actionHub,
        'openAiHandoffFromNative' => WorkspaceDestination.aiHandoff,
        'openContentDetailFromNative' => WorkspaceDestination.contentDetail,
        'openMailFromNative' => WorkspaceDestination.retiredMail,
        _ => null,
      };

  Future<WorkspaceDestination> bootstrap() async {
    channel.setMethodCallHandler((call) async {
      final target = destinationForCallback(call.method);
      if (target == null || _disposed) return;
      _legacyPending = target;
      if (_navigate != null) unawaited(retry());
    });
    try {
      _initial = await _transport.readPending();
      if (_initial != null) return _initial!.destination;
    } on MissingPluginException {
      _mailboxSupported = false; // Compatibility with the previous native host.
    } catch (_) {
      _bootstrapFailed = true;
      return WorkspaceDestination.unsupported;
    }
    try {
      final legacy = await channel.invokeMethod<String>('getWorkspaceDestination');
      final destination = _legacyPending ?? WorkspaceDestination.fromWire(legacy);
      _legacyPending = null;
      return destination;
    } catch (_) {
      _bootstrapFailed = true;
      return WorkspaceDestination.unsupported;
    }
  }

  /// Must be invoked after the ONLY initial root has rendered its first frame.
  Future<void> attach({
    required Future<bool> Function(WorkspaceDestination) navigate,
    Future<bool> Function(WorkspaceLaunch)? navigateLaunch,
    required void Function() onFailure,
  }) async {
    if (_disposed || _navigate != null) return;
    _navigate = navigate;
    _onFailure = onFailure;
    if (_bootstrapFailed) onFailure();
    if (_mailboxSupported) {
      _legacyPending = null; // The native mailbox, not callbacks, is the truth.
      _pump = WorkspaceLaunchPump(
        transport: _transport, navigate: navigate,
        navigateLaunch: navigateLaunch, onFailure: onFailure,
      );
      await _pump!.start(_initial);
    } else {
      await _drainLegacy();
    }
  }

  Future<void> retry() async {
    if (_disposed || _navigate == null) return;
    if (_mailboxSupported) {
      _legacyPending = null;
      await _pump?.requestDrain();
    } else {
      await _drainLegacy();
    }
  }

  Future<void> _drainLegacy() async {
    if (_legacyDraining || _navigate == null) return;
    _legacyDraining = true;
    try {
      while (!_disposed && _legacyPending != null) {
        final next = _legacyPending!;
        _legacyPending = null;
        try {
          final applied = await _navigate!(next);
          if (_disposed) return;
          if (!applied) {
            _legacyPending ??= next;
            _onFailure?.call();
            break;
          }
        } catch (_) {
          // Keep a failed legacy destination for an explicit/resume retry.
          // A newer callback still wins; never erase it with this older request.
          if (!_disposed) {
            _legacyPending ??= next;
            _onFailure?.call();
          }
          break;
        }
      }
    } catch (_) {
      if (!_disposed) _onFailure?.call();
    } finally {
      _legacyDraining = false;
    }
  }

  void dispose() {
    _disposed = true;
    _pump?.dispose();
    _legacyPending = null;
    channel.setMethodCallHandler(null);
  }
}
