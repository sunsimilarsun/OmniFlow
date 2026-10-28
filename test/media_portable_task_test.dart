import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/media/portable_media_task.dart';

void main() {
  final id = List.filled(64, 'a').join();

  Map<String, Object?> wire({
    String state = 'active',
    Object? percent = 50.0,
    Object? total = 100,
    Object? failure,
    Object? stop,
    List<String>? actions,
  }) =>
      <String, Object?>{
        'schema': 'omniflow.media.task.v1',
        'type': 'media_download',
        'stableId': 'media3:$id',
        'state': state,
        'source': <String, Object?>{
          'module': 'media',
          'nativeId': id,
        },
        'progress': <String, Object?>{
          'bytesDownloaded': 50,
          'totalBytes': total,
          'percent': percent,
        },
        'stopReasonCode': stop,
        'failureCode': failure,
        'allowedActions': actions ??
            switch (state) {
              'active' || 'queued' => <String>['pause'],
              'paused' => <String>['resume'],
              'failed' => <String>['retry'],
              _ => <String>[],
            },
      };

  test('reads real bounded Media3 progress without claiming completion', () {
    final task = PortableMediaTask.fromWire(wire());
    expect(task?.state, PortableMediaTaskState.active);
    expect(task?.stableId, 'media3:$id');
    expect(task?.bytesDownloaded, 50);
    expect(task?.totalBytes, 100);
    expect(task?.progressPercent, 50.0);
    expect(task?.allowedActions, <String>['pause']);
    final unknownLength = PortableMediaTask.fromWire(
      wire(state: 'queued', total: null, percent: null),
    );
    expect(unknownLength?.state, PortableMediaTaskState.queued);
    expect(unknownLength?.progressPercent, isNull);
    expect(unknownLength?.totalBytes, isNull);
  });

  test('pause download, failed retry and complete remain distinct', () {
    final paused = PortableMediaTask.fromWire(
      wire(state: 'paused', stop: 2),
    );
    expect(paused?.allowedActions, <String>['resume']);
    expect(paused?.stopReasonCode, 2);
    expect(paused?.allowedActions, isNot(contains('stop_playback')));
    final failed = PortableMediaTask.fromWire(
      wire(state: 'failed', failure: 'media3_failure_1'),
    );
    expect(failed?.state, PortableMediaTaskState.failed);
    expect(failed?.allowedActions, <String>['retry']);
    final complete = PortableMediaTask.fromWire(
      wire(state: 'complete', percent: null),
    );
    expect(complete?.state, PortableMediaTaskState.complete);
    expect(complete?.progressPercent, isNull);
    expect(complete?.allowedActions, isEmpty);
  });

  test('rejects signed URL, Cookie and forged system actions on wire', () {
    expect(PortableMediaTask.fromWire(null), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'rawUrl': 'https://cdn.example.org/a.m3u8?token=secret',
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'headers': {'Cookie': 'topsecret'},
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'stableId': 'media3:https://cdn.example.org/a.mp4?sig=private',
    }), isNull);
    expect(PortableMediaTask.fromWire(
      wire(state: 'complete', actions: ['retry']),
    ), isNull);
    expect(PortableMediaTask.fromWire(
      wire(state: 'active', actions: ['delete']),
    ), isNull);
  });

  test('rejects untrusted progress and cross-source reference', () {
    expect(PortableMediaTask.fromWire(wire(percent: -1)), isNull);
    expect(PortableMediaTask.fromWire(wire(percent: 101)), isNull);
    expect(PortableMediaTask.fromWire(wire(total: -1)), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'source': {'module': 'other', 'nativeId': id},
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'source': {'module': 'media', 'nativeId': id, 'url': 'secret'},
    }), isNull);
    expect(PortableMediaTask.fromWire(
      wire(state: 'failed', failure: 'token=private'),
    ), isNull);
  });
  test('strict versioning and inconsistent media task snapshots fail closed', () {
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'schema': 'omniflow.media.task.v2',
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'type': 'todo',
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'state': 'started',
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'allowedActions': <String>['pause', 'pause'],
    }), isNull);
    expect(PortableMediaTask.fromWire({
      ...wire(),
      'progress': {
        'bytesDownloaded': -1,
        'totalBytes': 100,
        'percent': 50.0,
      },
    }), isNull);
    expect(PortableMediaTask.fromWire(wire(total: 0)), isNull);
    expect(PortableMediaTask.fromWire(wire(percent: double.nan)), isNull);
    expect(PortableMediaTask.fromWire(wire(percent: double.infinity)), isNull);
    expect(PortableMediaTask.fromWire(
      wire(state: 'queued', stop: 2),
    ), isNull);
    expect(PortableMediaTask.fromWire(
      wire(state: 'active', failure: 'media3_failure_2'),
    ), isNull);
  });

}
