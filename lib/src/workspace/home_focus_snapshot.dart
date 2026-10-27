import 'package:flutter/services.dart';

/// Explicit-workspace-only writer to the existing small native HomeSnapshotStore.
/// This is a projection contract, never an alternate todo/memo database.
enum HomeFocusStatus {
  ready('ready'),
  missing('missing'),
  deleted('deleted'),
  permissionLost('permission_lost');

  const HomeFocusStatus(this.wireValue);
  final String wireValue;
}

String _singleLine(String source, int maxUnits) {
  final clean = source.replaceAll(RegExp(r'[\x00-\x1f\x7f]+'), ' ')
      .replaceAll(RegExp(r'\s+'), ' ').trim();
  return clean.length > maxUnits ? clean.substring(0, maxUnits) : clean;
}

class HomeTodoProjection {
  const HomeTodoProjection({
    required this.status, this.incompleteCount = 0,
    this.overdueCount = 0, this.upcoming = const [],
  });
  final HomeFocusStatus status;
  final int incompleteCount;
  final int overdueCount;
  final List<String> upcoming;

  Map<String, Object?> toWire() => {
    'status': status.wireValue,
    'incompleteCount': incompleteCount,
    'overdueCount': overdueCount,
    'upcoming': upcoming.take(3).map((text) => _singleLine(text, 100)).toList(),
  };
}

class HomeReminderProjection {
  const HomeReminderProjection({
    required this.status, this.itemId, this.title = '', this.dueAt,
  });
  final HomeFocusStatus status;
  final String? itemId;
  final String title;
  final DateTime? dueAt;

  Map<String, Object?> toWire() => {
    'status': status.wireValue,
    'itemId': itemId,
    'title': status == HomeFocusStatus.ready ? _singleLine(title, 100) : '',
    'dueAt': status == HomeFocusStatus.ready ? (dueAt?.millisecondsSinceEpoch ?? 0) : 0,
  };
}

class HomeMemoProjection {
  const HomeMemoProjection({
    required this.itemId, required this.status,
    this.title = '', this.excerpt = '',
  });
  /// Stable B05 content item UUID; never an index or display title.
  final String itemId;
  final HomeFocusStatus status;
  final String title;
  final String excerpt;

  Map<String, Object?> toWire() => {
    'itemId': itemId,
    'status': status.wireValue,
    // Revoked/deleted items must not retain any sensitive old preview.
    'title': status == HomeFocusStatus.ready ? _singleLine(title, 100) : '',
    'excerpt': status == HomeFocusStatus.ready ? _singleLine(excerpt, 140) : '',
  };
}

class HomeFocusProjection {
  const HomeFocusProjection({
    required this.updatedAt, required this.todo,
    required this.nextReminder, this.memos = const [],
  });
  final DateTime updatedAt;
  final HomeTodoProjection todo;
  final HomeReminderProjection nextReminder;
  final List<HomeMemoProjection> memos;

  Map<String, Object?> toWire() {
    if (memos.length > 12) {
      throw StateError('Home supports at most 12 memo previews per projection');
    }
    return {
      'schemaVersion': 1,
      'updatedAt': updatedAt.millisecondsSinceEpoch,
      'todo': todo.toWire(),
      'nextReminder': nextReminder.toWire(),
      'memos': memos.map((memo) => memo.toWire()).toList(),
    };
  }
}

class HomeFocusSnapshotPublisher {
  const HomeFocusSnapshotPublisher({
    MethodChannel channel = const MethodChannel('dev.omniflow/router'),
  }) : _channel = channel;
  final MethodChannel _channel;

  /// Caller must resolve source permissions/deletions before publishing.
  /// No scheduled refresh, database open or unprompted network operation.
  Future<void> publish(HomeFocusProjection projection) async {
    await _channel.invokeMethod<void>('updateHomeFocusCards', projection.toWire());
  }
}
