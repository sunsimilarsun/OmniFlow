import 'package:flutter/services.dart';

import 'workspace_launch.dart';

class ChannelWorkspaceLaunchTransport implements WorkspaceLaunchTransport {
  const ChannelWorkspaceLaunchTransport(this.channel);
  final MethodChannel channel;

  @override
  Future<WorkspaceLaunch?> readPending() async {
    final raw = await channel.invokeMethod<Object?>('getWorkspaceLaunch');
    return raw == null ? null : WorkspaceLaunch.parse(raw);
  }

  @override
  Future<bool> acknowledge(String requestId) async =>
      await channel.invokeMethod<bool>(
        'ackWorkspaceLaunch', {'requestId': requestId},
      ) ?? false;
}
