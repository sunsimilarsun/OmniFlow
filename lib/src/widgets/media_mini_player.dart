import 'dart:async';

import 'package:flutter/material.dart';

import '../media/media_session_bridge.dart';

/// Root-level, in-app mini player. It reserves layout space and never uses a
/// system overlay. Native reads are no-op when no media session exists.
class MediaMiniPlayer extends StatefulWidget {
  const MediaMiniPlayer({
    super.key,
    this.gateway,
    this.pollInterval = const Duration(seconds: 1),
  });

  final MediaSessionGateway? gateway;
  final Duration pollInterval;

  @override
  State<MediaMiniPlayer> createState() => _MediaMiniPlayerState();
}

class _MediaMiniPlayerState extends State<MediaMiniPlayer>
    with WidgetsBindingObserver {
  late final MediaSessionGateway _gateway;
  Timer? _timer;
  MediaSessionSnapshot? _snapshot;
  bool _foreground = true;
  bool _reading = false;
  String? _commandError;

  @override
  void initState() {
    super.initState();
    _gateway = widget.gateway ?? AndroidMediaSessionGateway();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
    _timer = Timer.periodic(widget.pollInterval, (_) {
      if (_foreground) _refresh();
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _foreground = state == AppLifecycleState.resumed;
    if (_foreground) _refresh();
  }

  Future<void> _refresh() async {
    if (_reading || !mounted) return;
    _reading = true;
    try {
      final next = await _gateway.read();
      if (!mounted) return;
      final current = _snapshot;
      if (next == null ||
          current == null ||
          next.sessionId != current.sessionId ||
          next.generation >= current.generation) {
        setState(() {
          _snapshot = next;
          if (next != null) _commandError = null;
        });
      }
    } catch (_) {
      // A transient bridge failure must not fabricate or overwrite playback
      // state. Keep the last real snapshot and retry on the next poll.
    } finally {
      _reading = false;
    }
  }

  Future<void> _command(
    String action, {
    int? deltaMs,
    int? positionMs,
  }) async {
    try {
      await _gateway.command(
        action,
        deltaMs: deltaMs,
        positionMs: positionMs,
      );
      if (mounted) {
        setState(() => _commandError = null);
        await _refresh();
      }
    } catch (_) {
      if (mounted) setState(() => _commandError = '媒体控制未完成');
    }
  }

  Future<void> _open() async {
    try {
      await _gateway.openFullPlayer();
      if (mounted) setState(() => _commandError = null);
    } catch (_) {
      if (mounted) setState(() => _commandError = '原播放会话已不可恢复');
    }
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final state = _snapshot;
    if (state == null || !state.isAudio) return const SizedBox.shrink();

    final duration = state.durationMs;
    final hasDuration = duration > 0;
    final fraction = hasDuration
        ? (state.positionMs / duration).clamp(0.0, 1.0).toDouble()
        : null;
    final position = _clock(state.positionMs);
    final total = hasDuration ? _clock(duration) : '--:--';
    final speedText = state.speed.toStringAsFixed(
      state.speed == state.speed.roundToDouble() ? 0 : 2,
    );
    final subtitle = _commandError ??
        (state.error.isNotEmpty
            ? state.error
            : speedText + '× · ' + position + ' / ' + total);

    return Material(
      elevation: 8,
      color: Theme.of(context).colorScheme.surfaceContainer,
      child: SafeArea(
        top: false,
        child: SizedBox(
          height: 72,
          child: Column(
            children: [
              if (fraction != null)
                LinearProgressIndicator(value: fraction, minHeight: 2)
              else if (state.buffering)
                const LinearProgressIndicator(minHeight: 2)
              else
                const SizedBox(height: 2),
              Expanded(
                child: Row(
                  children: [
                    const SizedBox(width: 8),
                    Expanded(
                      child: InkWell(
                        onTap: _open,
                        borderRadius: BorderRadius.circular(8),
                        child: Padding(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 8,
                            vertical: 6,
                          ),
                          child: Column(
                            mainAxisAlignment: MainAxisAlignment.center,
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                state.title.isEmpty ? '音频' : state.title,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: Theme.of(context).textTheme.titleSmall,
                              ),
                              const SizedBox(height: 2),
                              Text(
                                subtitle,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: Theme.of(context).textTheme.bodySmall,
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                    IconButton(
                      tooltip: '上一首',
                      onPressed: state.canPrevious
                          ? () => _command('previous')
                          : null,
                      icon: const Icon(Icons.skip_previous),
                    ),
                    IconButton(
                      tooltip: state.playing ? '暂停' : '播放',
                      onPressed: () => _command('play_pause'),
                      icon: Icon(
                        state.playing ? Icons.pause : Icons.play_arrow,
                      ),
                    ),
                    IconButton(
                      tooltip: '下一首',
                      onPressed:
                          state.canNext ? () => _command('next') : null,
                      icon: const Icon(Icons.skip_next),
                    ),
                    const SizedBox(width: 4),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  static String _clock(int ms) {
    if (ms < 0) return '--:--';
    final seconds = ms ~/ 1000;
    if (seconds >= 3600) {
      return (seconds ~/ 3600).toString() +
          ':' +
          ((seconds ~/ 60) % 60).toString().padLeft(2, '0') +
          ':' +
          (seconds % 60).toString().padLeft(2, '0');
    }
    return (seconds ~/ 60).toString() +
        ':' +
        (seconds % 60).toString().padLeft(2, '0');
  }
}
