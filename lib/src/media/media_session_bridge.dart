import 'package:flutter/services.dart';

class MediaSessionSnapshot {
  const MediaSessionSnapshot({
    required this.sessionId,
    required this.generation,
    required this.mediaRef,
    required this.isAudio,
    required this.title,
    required this.positionMs,
    required this.durationMs,
    required this.seekable,
    required this.playing,
    required this.wantsPlay,
    required this.buffering,
    required this.speed,
    required this.message,
    required this.error,
    required this.queuePosition,
    required this.queueCount,
    required this.canPrevious,
    required this.canNext,
    required this.repeatMode,
  });

  final String sessionId;
  final int generation;
  final String mediaRef;
  final bool isAudio;
  final String title;
  final int positionMs;
  final int durationMs;
  final bool seekable;
  final bool playing;
  final bool wantsPlay;
  final bool buffering;
  final double speed;
  final String message;
  final String error;
  final int queuePosition;
  final int queueCount;
  final bool canPrevious;
  final bool canNext;
  final String repeatMode;

  static MediaSessionSnapshot? fromWire(Object? raw) {
    if (raw is! Map) return null;
    final map = raw.cast<Object?, Object?>();
    if (map['schemaVersion'] != 1) return null;
    final sessionId = map['sessionId'];
    final mediaRef = map['mediaRef'];
    final generation = map['generation'];
    if (sessionId is! String ||
        sessionId.isEmpty ||
        sessionId.length > 96 ||
        mediaRef is! String ||
        mediaRef.isEmpty ||
        mediaRef.length > 128 ||
        generation is! num ||
        generation.toInt() < 0) {
      return null;
    }
    int integer(String key, [int fallback = 0]) =>
        (map[key] as num?)?.toInt() ?? fallback;
    bool boolean(String key) => map[key] == true;
    String text(String key, [String fallback = '']) {
      final value = map[key];
      return value is String ? value : fallback;
    }

    return MediaSessionSnapshot(
      sessionId: sessionId,
      generation: generation.toInt(),
      mediaRef: mediaRef,
      isAudio: boolean('isAudio'),
      title: text('title', '音频'),
      positionMs: integer('positionMs').clamp(0, 1 << 62).toInt(),
      durationMs: integer('durationMs', -1),
      seekable: boolean('seekable'),
      playing: boolean('playing'),
      wantsPlay: boolean('wantsPlay'),
      buffering: boolean('buffering'),
      speed: ((map['speed'] as num?)?.toDouble() ?? 1.0).clamp(0.25, 3.0).toDouble(),
      message: text('message'),
      error: text('error'),
      queuePosition: integer('queuePosition', -1),
      queueCount: integer('queueCount').clamp(0, 40).toInt(),
      canPrevious: boolean('canPrevious'),
      canNext: boolean('canNext'),
      repeatMode: text('repeatMode', 'ORDER'),
    );
  }
}

abstract interface class MediaSessionGateway {
  Future<MediaSessionSnapshot?> read();
  Future<void> command(String action, {int? deltaMs, int? positionMs});
  /// Explicit B10 timepoint jump; native service atomically checks the source.
  Future<void> seekToSnapshot(MediaSessionSnapshot expected, int positionMs);
  Future<void> openFullPlayer();
}

class AndroidMediaSessionGateway implements MediaSessionGateway {
  AndroidMediaSessionGateway({
    MethodChannel channel = const MethodChannel('dev.omniflow/router'),
  }) : _channel = channel;

  final MethodChannel _channel;

  static const _commands = <String>{
    'play_pause',
    'pause',
    'seek_by',
    'seek_to',
    'previous',
    'next',
  };

  @override
  Future<MediaSessionSnapshot?> read() async {
    final raw = await _channel.invokeMethod<Object?>('getMediaSessionSnapshot');
    return MediaSessionSnapshot.fromWire(raw);
  }

  @override
  Future<void> command(
    String action, {
    int? deltaMs,
    int? positionMs,
  }) async {
    if (!_commands.contains(action)) {
      throw ArgumentError.value(action, 'action', 'unsupported media command');
    }
    final args = <String, Object?>{'action': action};
    if (deltaMs != null) args['deltaMs'] = deltaMs;
    if (positionMs != null) args['positionMs'] = positionMs;
    await _channel.invokeMethod<Object?>('mediaSessionCommand', args);
  }

  @override
  Future<void> seekToSnapshot(MediaSessionSnapshot expected, int positionMs) async {
    if (!expected.seekable ||
        expected.durationMs <= 0 ||
        expected.generation <= 0 ||
        positionMs < 0) {
      throw ArgumentError('timepoint is not seekable or has an invalid position');
    }
    await _channel.invokeMethod<Object?>('mediaSessionCommand', <String, Object?>{
      'action': 'seek_to_checked',
      'sessionId': expected.sessionId,
      'mediaRef': expected.mediaRef,
      'generation': expected.generation,
      'positionMs': positionMs,
    });
  }

  @override
  Future<void> openFullPlayer() =>
      _channel.invokeMethod<void>('openMediaSession');
}
