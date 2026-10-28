import 'dart:async';
import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import '../ai/ai_trace_run.dart';
import '../content/content_client.dart';

/// A small pointer-only index. B05 owns source text, B07 owns the run/output,
/// and B09 owns all plan approvals. No credentials, prompts or approvals here.
enum OperationStage {
  prepared,
  running,
  interrupted,
  failed,
  complete,
  cancelled,
  externalResultUnknown,
}

class OperationCheckpoint {
  const OperationCheckpoint({
    required this.operationId,
    required this.sourceItemId,
    required this.sourceRevision,
    required this.sourceFingerprint,
    required this.traceRunId,
    required this.stage,
    required this.updatedAt,
    this.artifactRefs = const [],
    this.failureCode,
  });

  static const schemaVersion = 1;
  static const resumePolicy = 'explicit-user-confirmation';

  final String operationId;
  final String sourceItemId;
  final int sourceRevision;
  final String sourceFingerprint;
  final String traceRunId;
  final OperationStage stage;
  final DateTime updatedAt;
  final List<String> artifactRefs;
  /// A bounded diagnostic identifier, NEVER an HTTP exception or prompt.
  final String? failureCode;

  bool get canContinueManually =>
      stage == OperationStage.prepared ||
      stage == OperationStage.interrupted ||
      stage == OperationStage.failed;

  /// No saved checkpoint authorizes a network request or an Android Intent.
  bool get canReplayAutomatically => false;

  static String idForAiRun(String runId) => 'ai-' + runId;

  factory OperationCheckpoint.fromAiRun(AiTraceRun run, {DateTime? now}) {
    final phase = switch (run.status) {
      AiTraceRunStatus.prepared => OperationStage.prepared,
      AiTraceRunStatus.running => OperationStage.running,
      AiTraceRunStatus.interrupted => OperationStage.interrupted,
      AiTraceRunStatus.failed => OperationStage.failed,
      AiTraceRunStatus.complete => OperationStage.complete,
    };
    return OperationCheckpoint(
      operationId: idForAiRun(run.runId),
      sourceItemId: run.sourceItemId,
      sourceRevision: run.sourceRevision,
      sourceFingerprint: run.sourceBodyHash,
      traceRunId: run.runId,
      stage: phase,
      updatedAt: (now ?? DateTime.now()).toUtc(),
      artifactRefs: List<String>.unmodifiable([
        if (run.output.isNotEmpty) 'b07-run:' + run.runId,
        if (run.artifactItemId != null) 'b05-item:' + run.artifactItemId!,
      ]),
      failureCode: switch (run.status) {
        AiTraceRunStatus.interrupted => 'generation_interrupted',
        AiTraceRunStatus.failed => 'generation_failed',
        _ => null,
      },
    );
  }

  Map<String, Object?> toJson() => {
    'schemaVersion': schemaVersion,
    'operationId': operationId,
    'sourceItemId': sourceItemId,
    'sourceRevision': sourceRevision,
    'sourceFingerprint': sourceFingerprint,
    'traceRunId': traceRunId,
    'stage': stage.name,
    'updatedAt': updatedAt.toUtc().toIso8601String(),
    'artifactRefs': artifactRefs,
    'failureCode': failureCode,
    // A transient approval is deliberately NOT serializable.
    'resumePolicy': resumePolicy,
  };

  factory OperationCheckpoint.fromJson(Object? raw) {
    if (raw is! Map || raw['schemaVersion'] != schemaVersion ||
        raw['resumePolicy'] != resumePolicy) {
      throw const FormatException('Unsupported checkpoint schema or policy');
    }
    final operationId = raw['operationId'];
    final sourceItemId = raw['sourceItemId'];
    final sourceRevision = raw['sourceRevision'];
    final sourceFingerprint = raw['sourceFingerprint'];
    final traceRunId = raw['traceRunId'];
    final stageText = raw['stage'];
    final updatedText = raw['updatedAt'];
    final artifactRefs = raw['artifactRefs'];
    final failureCode = raw['failureCode'];
    final stage = stageText is String
        ? OperationStage.values.where((s) => s.name == stageText).firstOrNull
        : null;
    final updated = updatedText is String ? DateTime.tryParse(updatedText) : null;
    final idPattern = RegExp(r'^[A-Za-z0-9._:-]+$');
    if (operationId is! String || operationId.isEmpty ||
        operationId.length > 128 || !idPattern.hasMatch(operationId) ||
        sourceItemId is! String || sourceItemId.isEmpty ||
        sourceItemId.length > 128 ||
        sourceRevision is! int || sourceRevision < 1 ||
        sourceFingerprint is! String || sourceFingerprint.isEmpty ||
        sourceFingerprint.length > 128 ||
        traceRunId is! String || traceRunId.isEmpty ||
        traceRunId.length > 96 || !idPattern.hasMatch(traceRunId) ||
        stage == null || updated == null ||
        artifactRefs is! List || artifactRefs.length > 8 ||
        artifactRefs.any((ref) => ref is! String || ref.isEmpty ||
            ref.length > 180 || !idPattern.hasMatch(ref)) ||
        (failureCode != null && (failureCode is! String ||
            failureCode.length > 60 || !idPattern.hasMatch(failureCode)))) {
      throw const FormatException('Invalid checkpoint fields');
    }
    return OperationCheckpoint(
      operationId: operationId,
      sourceItemId: sourceItemId,
      sourceRevision: sourceRevision,
      sourceFingerprint: sourceFingerprint,
      traceRunId: traceRunId,
      // After process death there is no live owner for a running step.
      stage: stage == OperationStage.running
          ? OperationStage.interrupted : stage,
      updatedAt: updated.toUtc(),
      artifactRefs: List<String>.unmodifiable(artifactRefs.cast<String>()),
      failureCode: failureCode as String?,
    );
  }
}

/// Thin storage boundary for deterministic concurrency/corruption tests.
abstract interface class CheckpointKeyValueStore {
  Future<Set<String>> getKeys();
  Future<String?> getString(String key);
  Future<void> setString(String key, String value);
  Future<void> remove(String key);
}

class _PreferencesCheckpointBackend implements CheckpointKeyValueStore {
  _PreferencesCheckpointBackend(SharedPreferencesAsync? preferences)
      : _preferences = preferences ?? SharedPreferencesAsync();
  final SharedPreferencesAsync _preferences;
  @override Future<Set<String>> getKeys() => _preferences.getKeys();
  @override Future<String?> getString(String key) => _preferences.getString(key);
  @override Future<void> setString(String key, String value) =>
      _preferences.setString(key, value);
  @override Future<void> remove(String key) => _preferences.remove(key);
}

/// Each entry has its own key: one corrupt record does not erase other runs.
/// Upserts are serialized across instances in the Flutter isolate. This is not
/// a cross-process database transaction; Room is intentionally unchanged.
class OperationCheckpointStore {
  OperationCheckpointStore({
    CheckpointKeyValueStore? backend,
    SharedPreferencesAsync? preferences,
    this.capacity = 64,
  }) : assert(capacity > 0 && capacity <= 256),
       _backend = backend ?? _PreferencesCheckpointBackend(preferences);

  static const prefix = 'omniflow.workflows.checkpoint.v1.';
  static Future<void>? _writeTail;

  final CheckpointKeyValueStore _backend;
  final int capacity;

  String _key(String id) {
    if (id.isEmpty || id.length > 128 ||
        !RegExp(r'^[A-Za-z0-9._:-]+$').hasMatch(id)) {
      throw const FormatException('Invalid checkpoint id');
    }
    return prefix + id;
  }

  Future<T> _locked<T>(Future<T> Function() task) {
    final done = Completer<T>();
    late final Future<void> queued;
    queued = (_writeTail ?? Future<void>.value())
        .catchError((Object _) {}).then((_) async {
      try {
        done.complete(await task());
      } catch (error, trace) {
        done.completeError(error, trace);
      } finally {
        // Retain an active successor, but release a completed caller's Zone
        // when the shared queue becomes idle. Each caller still receives its
        // own result/error and queued stores retain their original order.
        if (identical(_writeTail, queued)) _writeTail = null;
      }
    });
    _writeTail = queued;
    return done.future;
  }

  Future<OperationCheckpoint?> read(String id) async {
    final raw = await _backend.getString(_key(id));
    return raw == null ? null : OperationCheckpoint.fromJson(jsonDecode(raw));
  }

  /// Explicit, on-demand enumeration only (never Router/Home initialization).
  /// Corrupt entries are not deleted or counted as valid display items.
  Future<List<OperationCheckpoint>> list({String? sourceItemId}) async {
    final keys = await _backend.getKeys();
    final result = <OperationCheckpoint>[];
    for (final key in keys) {
      if (!key.startsWith(prefix)) continue;
      try {
        final raw = await _backend.getString(key);
        if (raw == null) continue;
        final checkpoint = OperationCheckpoint.fromJson(jsonDecode(raw));
        if (sourceItemId == null || checkpoint.sourceItemId == sourceItemId) {
          result.add(checkpoint);
        }
      } catch (_) {
        // Keep unreadable bytes for explicit repair; do not wipe valid peers.
      }
    }
    result.sort((a, b) => b.updatedAt.compareTo(a.updatedAt));
    return List<OperationCheckpoint>.unmodifiable(result);
  }

  Future<void> save(OperationCheckpoint value) async {
    // Validate before touching persistent state. A freshly live "running"
    // value validates but is only converted to interrupted on a later read.
    OperationCheckpoint.fromJson(value.toJson());
    await _locked<void>(() async {
      final key = _key(value.operationId);
      final existingText = await _backend.getString(key);
      if (existingText != null) {
        // Unknown schema/corruption is a hard block, never a silent reset.
        final old = OperationCheckpoint.fromJson(jsonDecode(existingText));
        if (old.sourceItemId != value.sourceItemId ||
            old.sourceFingerprint != value.sourceFingerprint ||
            old.traceRunId != value.traceRunId) {
          throw StateError('Checkpoint identity or input version changed');
        }
        if (old.stage == OperationStage.complete ||
            old.stage == OperationStage.cancelled ||
            old.stage == OperationStage.externalResultUnknown) {
          if (old.stage != value.stage) return;
        }
        if ((old.stage == OperationStage.interrupted ||
             old.stage == OperationStage.failed) &&
            (value.stage == OperationStage.prepared ||
             value.stage == OperationStage.running)) {
          // Any retry MUST have a new B07 run identity and fresh consent.
          return;
        }
        if (old.stage == value.stage &&
            old.failureCode == value.failureCode &&
            _sameRefs(old.artifactRefs, value.artifactRefs)) {
          return; // Retry of a persisted upsert does not rewrite timestamps.
        }
      } else {
        await _makeRoomForNew();
      }
      await _backend.setString(key, jsonEncode(value.toJson()));
    });
  }

  static bool _sameRefs(List<String> a, List<String> b) {
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (a[i] != b[i]) return false;
    }
    return true;
  }

  Future<void> _makeRoomForNew() async {
    final keys = (await _backend.getKeys())
        .where((key) => key.startsWith(prefix)).toList();
    if (keys.length < capacity) return;
    final completed = <OperationCheckpoint>[];
    for (final key in keys) {
      try {
        final raw = await _backend.getString(key);
        if (raw == null) continue;
        final item = OperationCheckpoint.fromJson(jsonDecode(raw));
        if (item.stage == OperationStage.complete ||
            item.stage == OperationStage.cancelled) {
          completed.add(item);
        }
      } catch (_) {
        // A malformed entry remains counted toward the capacity limit.
      }
    }
    completed.sort((a, b) => a.updatedAt.compareTo(b.updatedAt));
    for (final candidate in completed) {
      if (keys.length < capacity) break;
      await _backend.remove(_key(candidate.operationId));
      keys.remove(_key(candidate.operationId));
    }
    if (keys.length >= capacity) {
      throw StateError('Checkpoint capacity reached; pending records preserved');
    }
  }

  Future<void> delete(String id) =>
      _locked<void>(() => _backend.remove(_key(id)));
}

/// B07 remains the primary source of truth. Failure of this secondary index
/// must never invalidate a successfully written run or B05 artifact receipt.
class CheckpointingAiTraceRunStore implements AiTraceRunStore {
  CheckpointingAiTraceRunStore({
    required this.delegate,
    required this.checkpoints,
  });

  final AiTraceRunStore delegate;
  final OperationCheckpointStore checkpoints;
  bool checkpointWriteFailed = false;

  @override
  Future<void> save(AiTraceRun run) async {
    await delegate.save(run);
    try {
      await checkpoints.save(OperationCheckpoint.fromAiRun(run));
      checkpointWriteFailed = false;
    } catch (_) {
      // The run/output is already durable in the existing B07 store. Never
      // fabricate a failed network result because the secondary index failed.
      checkpointWriteFailed = true;
    }
  }

  @override Future<AiTraceRun?> read(String runId) => delegate.read(runId);
  @override Future<List<AiTraceRun>> listForSource(String id) =>
      delegate.listForSource(id);

  @override
  Future<void> delete(String runId) async {
    await delegate.delete(runId);
    await checkpoints.delete(OperationCheckpoint.idForAiRun(runId));
  }
}

enum AiResumeInputState { ready, needsReselection, unavailable }

class AiResumePolicy {
  const AiResumePolicy._();

  static AiResumeInputState inspect(AiTraceRun run, ContentEntry? current) {
    if (current == null || current.itemId != run.sourceItemId ||
        current.fields['bodyHash'] is! String ||
        (current.fields['bodyHash'] as String).isEmpty) {
      return AiResumeInputState.unavailable;
    }
    if (run.isStaleForBodyHash(current.fields['bodyHash'] as String) ||
        run.rangeStart < 0 || run.rangeEnd > current.body.length ||
        run.rangeEnd < run.rangeStart ||
        current.body.substring(run.rangeStart, run.rangeEnd) != run.snapshotText) {
      return AiResumeInputState.needsReselection;
    }
    return AiResumeInputState.ready;
  }
}
