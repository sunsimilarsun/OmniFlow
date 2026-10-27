import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/media/media_session_bridge.dart';
import 'package:omniflow/src/widgets/media_mini_player.dart';

class _FakeMediaSessionGateway implements MediaSessionGateway {
  MediaSessionSnapshot? snapshot;
  bool failReads = false;
  final commands = <String>[];
  bool opened = false;

  @override
  Future<MediaSessionSnapshot?> read() async {
    if (failReads) throw StateError('Native session unavailable');
    return snapshot;
  }

  @override
  Future<void> command(
    String action, {
    int? deltaMs,
    int? positionMs,
  }) async {
    commands.add(action);
  }

  @override
  Future<void> seekToSnapshot(MediaSessionSnapshot expected, int positionMs) async {
    commands.add('seek_to_checked');
  }

  @override
  Future<void> openFullPlayer() async {
    opened = true;
  }
}

MediaSessionSnapshot _snapshot({
  int generation = 1,
  bool playing = false,
  bool? wantsPlay,
  bool buffering = false,
  String message = '',
}) =>
    MediaSessionSnapshot(
      sessionId: 'session-1',
      generation: generation,
      mediaRef: 'ref-1',
      isAudio: true,
      title: '测试音频',
      positionMs: 15_000,
      durationMs: 60_000,
      seekable: true,
      playing: playing,
      wantsPlay: wantsPlay ?? playing,
      buffering: buffering,
      speed: 1.25,
      message: message,
      error: '',
      queuePosition: 0,
      queueCount: 2,
      canPrevious: false,
      canNext: true,
      repeatMode: 'ORDER',
    );

void main() {
  test('bounded wire snapshot rejects malformed identity', () {
    expect(MediaSessionSnapshot.fromWire(null), isNull);
    expect(
      MediaSessionSnapshot.fromWire(<String, Object?>{
        'schemaVersion': 1,
        'sessionId': '',
        'generation': 1,
        'mediaRef': 'ref',
      }),
      isNull,
    );
    final parsed = MediaSessionSnapshot.fromWire(<String, Object?>{
      'schemaVersion': 1,
      'sessionId': 's1',
      'generation': 2,
      'mediaRef': 'r1',
      'title': 'Track',
      'positionMs': 100,
      'durationMs': 1000,
      'seekable': true,
      'playing': true,
      'wantsPlay': true,
      'buffering': false,
      'speed': 1.0,
      'queueCount': 1,
    });
    expect(parsed?.mediaRef, 'r1');
    expect(parsed?.positionMs, 100);
  });

  test('matched seek forwards bounded identity, never the source URL', () async {
    TestWidgetsFlutterBinding.ensureInitialized();
    const channel = MethodChannel('omniflow-test-media-seek');
    final calls = <MethodCall>[];
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    final gateway = AndroidMediaSessionGateway(channel: channel);
    await gateway.seekToSnapshot(_snapshot(generation: 7), 31_000);
    expect(calls.single.method, 'mediaSessionCommand');
    expect(calls.single.arguments, <String, Object?>{
      'action': 'seek_to_checked',
      'sessionId': 'session-1',
      'mediaRef': 'ref-1',
      'generation': 7,
      'positionMs': 31_000,
    });
    await expectLater(gateway.seekToSnapshot(_snapshot(), -1), throwsArgumentError);
    expect(calls, hasLength(1));
  });

  testWidgets('no active session occupies no mini-player slot', (tester) async {
    final gateway = _FakeMediaSessionGateway();
    await tester.pumpWidget(
      MaterialApp(
        home: MediaMiniPlayer(
          gateway: gateway,
          pollInterval: const Duration(hours: 1),
        ),
      ),
    );
    await tester.pump();
    expect(find.text('测试音频'), findsNothing);
    expect(find.byIcon(Icons.play_arrow), findsNothing);
  });

  testWidgets('video-only sessions do not show an audio mini player', (tester) async {
    final gateway = _FakeMediaSessionGateway()
      ..snapshot = MediaSessionSnapshot(
        sessionId: 'video-session',
        generation: 1,
        mediaRef: 'video-ref',
        isAudio: false,
        title: '测试视频',
        positionMs: 3000,
        durationMs: 10000,
        seekable: true,
        playing: true,
        wantsPlay: true,
        buffering: false,
        speed: 1,
        message: '',
        error: '',
        queuePosition: -1,
        queueCount: 0,
        canPrevious: false,
        canNext: false,
        repeatMode: 'ORDER',
      );
    await tester.pumpWidget(MaterialApp(home: MediaMiniPlayer(
      gateway: gateway,
      pollInterval: const Duration(hours: 1),
    )));
    await tester.pump();
    expect(find.text('测试视频'), findsNothing);
    expect(find.byIcon(Icons.pause), findsNothing);
  });

  testWidgets('buffering with play intent shows pause and service status', (tester) async {
    final gateway = _FakeMediaSessionGateway()
      ..snapshot = _snapshot(
        playing: false,
        wantsPlay: true,
        buffering: true,
        message: '正在缓冲…',
      );
    await tester.pumpWidget(MaterialApp(
      home: MediaMiniPlayer(
        gateway: gateway,
        pollInterval: const Duration(hours: 1),
      ),
    ));
    await tester.pump();
    expect(find.textContaining('正在缓冲'), findsOneWidget);
    expect(find.byIcon(Icons.pause), findsOneWidget);
    expect(find.byIcon(Icons.play_arrow), findsNothing);
    await tester.tap(find.byIcon(Icons.pause));
    await tester.pump();
    expect(gateway.commands, contains('play_pause'));
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('mini recovers from transient errors without ghost playback', (tester) async {
    final gateway = _FakeMediaSessionGateway()
      ..snapshot = _snapshot(playing: true);
    await tester.pumpWidget(MaterialApp(
      home: MediaMiniPlayer(
        gateway: gateway,
        pollInterval: const Duration(milliseconds: 40),
        idlePollInterval: const Duration(milliseconds: 40),
      ),
    ));
    await tester.pump();
    expect(find.text('测试音频'), findsOneWidget);

    gateway.failReads = true;
    for (var i = 0; i < 2; i++) {
      await tester.pump(const Duration(milliseconds: 50));
      await tester.pump();
    }
    // Two failures still preserve the last actual snapshot.
    expect(find.text('测试音频'), findsOneWidget);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.pump();
    expect(find.text('测试音频'), findsNothing);

    gateway.failReads = false;
    gateway.snapshot = _snapshot(generation: 2, playing: false);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.pump();
    expect(find.text('测试音频'), findsOneWidget);

    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('mini player uses real snapshot and routes controls', (tester) async {
    final gateway = _FakeMediaSessionGateway()..snapshot = _snapshot();
    await tester.pumpWidget(
      MaterialApp(
        home: MediaMiniPlayer(
          gateway: gateway,
          pollInterval: const Duration(hours: 1),
        ),
      ),
    );
    await tester.pump();

    expect(find.text('测试音频'), findsOneWidget);
    expect(find.textContaining('1.25×'), findsOneWidget);
    expect(find.byIcon(Icons.play_arrow), findsOneWidget);
    expect(find.byIcon(Icons.skip_next), findsOneWidget);

    await tester.tap(find.byIcon(Icons.play_arrow));
    await tester.pump();
    expect(gateway.commands, contains('play_pause'));

    await tester.tap(find.text('测试音频'));
    await tester.pump();
    expect(gateway.opened, isTrue);
  });
}
