/// S08M B1 wire consumer for the real Media3 DownloadManager/DownloadIndex
/// projection. This is a read-only DTO, not a second download task store.
/// No MethodChannel is invoked here; B10 owns opt-in task-center wiring.
enum PortableMediaTaskState {
  queued,
  active,
  paused,
  complete,
  failed,
  transitioning,
}

class PortableMediaTask {
  const PortableMediaTask({
    required this.stableId,
    required this.mediaRef,
    required this.state,
    required this.bytesDownloaded,
    required this.totalBytes,
    required this.progressPercent,
    required this.stopReasonCode,
    required this.failureCode,
    required this.allowedActions,
  });

  static const schema = 'omniflow.media.task.v1';
  static final _id = RegExp(r'^[a-f0-9]{64}$');
  static final _failure = RegExp(r'^media3_failure_[0-9]{1,10}$');

  final String stableId;
  final String mediaRef;
  final PortableMediaTaskState state;
  final int bytesDownloaded;
  final int? totalBytes;
  final double? progressPercent;
  final int? stopReasonCode;
  final String? failureCode;
  final List<String> allowedActions;

  /// Fail closed on schema drift or accidental exposure of signed URLs/headers.
  /// Invalid payloads must not create a phantom "complete" task in the UI.
  static PortableMediaTask? fromWire(Object? raw) {
    if (raw is! Map || !_onlyKeys(raw, const {
      'schema', 'type', 'stableId', 'state', 'source', 'progress',
      'stopReasonCode', 'failureCode', 'allowedActions',
    })) {
      return null;
    }
    if (raw['schema'] != schema || raw['type'] != 'media_download') {
      return null;
    }
    final id = raw['stableId'];
    final source = raw['source'];
    if (id is! String ||
        source is! Map ||
        !_onlyKeys(source, const {'module', 'nativeId'}) ||
        source['module'] != 'media') {
      return null;
    }
    final ref = source['nativeId'];
    if (ref is! String || !_id.hasMatch(ref) || id != 'media3:$ref') {
      return null;
    }
    final stateText = raw['state'];
    if (stateText is! String) return null;
    final states = <String, PortableMediaTaskState>{
      for (final state in PortableMediaTaskState.values) state.name: state,
    };
    final state = states[stateText];
    if (state == null) return null;

    final progress = raw['progress'];
    if (progress is! Map ||
        !_onlyKeys(progress, const {
          'bytesDownloaded', 'totalBytes', 'percent',
        })) {
      return null;
    }
    final bytes = progress['bytesDownloaded'];
    final total = progress['totalBytes'];
    final percent = progress['percent'];
    if (bytes is! int || bytes < 0 ||
        (total != null && (total is! int || total <= 0)) ||
        (percent != null &&
            (percent is! num || !percent.toDouble().isFinite ||
                percent < 0 || percent > 100))) {
      return null;
    }

    final stop = raw['stopReasonCode'];
    final failure = raw['failureCode'];
    if ((stop != null && (stop is! int || stop <= 0 ||
            state != PortableMediaTaskState.paused)) ||
        (failure != null && (failure is! String ||
            !_failure.hasMatch(failure) ||
            state != PortableMediaTaskState.failed))) {
      return null;
    }
    if (state == PortableMediaTaskState.failed && failure == null) {
      return null;
    }

    final expectedActions = switch (state) {
      PortableMediaTaskState.queued || PortableMediaTaskState.active =>
        const ['pause'],
      PortableMediaTaskState.paused => const ['resume'],
      PortableMediaTaskState.failed => const ['retry'],
      PortableMediaTaskState.complete ||
      PortableMediaTaskState.transitioning => const <String>[],
    };
    final actions = raw['allowedActions'];
    if (actions is! List || actions.length != expectedActions.length) {
      return null;
    }
    for (var i = 0; i < actions.length; i++) {
      if (actions[i] != expectedActions[i]) return null;
    }
    return PortableMediaTask(
      stableId: id,
      mediaRef: ref,
      state: state,
      bytesDownloaded: bytes,
      totalBytes: total as int?,
      progressPercent: (percent as num?)?.toDouble(),
      stopReasonCode: stop as int?,
      failureCode: failure as String?,
      allowedActions: List.unmodifiable(expectedActions),
    );
  }

  static bool _onlyKeys(Map<dynamic, dynamic> map, Set<String> expected) {
    if (map.length != expected.length) return false;
    return map.keys.every((key) => key is String && expected.contains(key));
  }
}
