import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/workspace/portable_home_projection.dart';

void main() {
  final memo = HomePortableSourceRef(
    module: 'b05',
    nativeId: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
    kind: 'note',
  );
  final anotherMemo = HomePortableSourceRef(
    module: 'b05',
    nativeId: '11111111-2222-3333-4444-555555555555',
    kind: 'note',
  );
  final todo = HomePortableSourceRef(
    module: 'todo', nativeId: 'today', kind: 'summary',
  );

  HomePortableSummary ready(
    HomePortableSourceRef ref, int generation, String title,
  ) => HomePortableSummary(
        source: ref,
        sourceGeneration: generation,
        updatedAtMs: 100,
        status: HomePortableStatus.ready,
        title: title,
        excerpt: '限长摘要',
        count: 2,
      );

  test('exact source deep-link preserves module/nativeId/kind', () {
    expect(memo.toRouteArgs(), {
      'module': 'b05',
      'nativeId': 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
      'kind': 'note',
    });
    expect(ready(memo, 1, '备忘').toWire()['sourceGeneration'], 1);
  });

  test('unknown and path-style deep links are rejected', () {
    expect(
      () => HomePortableSourceRef(
        module: 'b05', nativeId: '../../secret', kind: 'note'),
      throwsFormatException,
    );
    expect(
      () => HomePortableSourceRef(
        module: 'b05', nativeId: '5', kind: 'localRow'),
      throwsFormatException,
    );
    expect(
      () => HomePortableSourceRef(
        module: 'media', nativeId: 'thing', kind: 'cache'),
      throwsFormatException,
    );
  });

  test('ready summaries reject unsafe control text and invalid counts', () {
    expect(
      () => HomePortableSummary(
        source: memo, sourceGeneration: 1, updatedAtMs: 100,
        status: HomePortableStatus.ready, title: '私人\n标题'),
      throwsFormatException,
    );
    expect(
      () => HomePortableSummary(
        source: todo, sourceGeneration: 1, updatedAtMs: 100,
        status: HomePortableStatus.ready, count: -1),
      throwsFormatException,
    );
  });

  test('deleted and revoked events strip title, excerpt and counts', () {
    final dead = HomePortableSummary.invalidated(
      source: memo, sourceGeneration: 2, updatedAtMs: 101,
      reason: HomePortableInvalidation.recordDeleted,
    );
    expect(dead.status, HomePortableStatus.deleted);
    expect(dead.title, isEmpty);
    expect(dead.excerpt, isEmpty);
    expect(dead.count, isNull);
    final revoked = HomePortableSummary.invalidated(
      source: memo, sourceGeneration: 3, updatedAtMs: 102,
      reason: HomePortableInvalidation.permissionRevoked,
    );
    expect(revoked.toWire()['status'], 'permission_lost');
    expect(revoked.toWire()['excerpt'], isEmpty);
  });

  test('non-ready with stale private preview cannot enter cache', () {
    expect(
      () => HomePortableSummary(
        source: memo, sourceGeneration: 2, updatedAtMs: 110,
        status: HomePortableStatus.permissionLost,
        reason: HomePortableInvalidation.permissionRevoked,
        excerpt: 'must not survive'),
      throwsFormatException,
    );
  });

  test('complete source snapshot removes omitted previews', () {
    final index = HomePortableProjectionIndex();
    expect(index.replaceSource(
      module: 'b05', sourceGeneration: 1, updatedAtMs: 100,
      complete: true, items: [ready(memo, 1, 'first'),
        ready(anotherMemo, 1, 'second')]), isTrue);
    expect(index.replaceSource(
      module: 'b05', sourceGeneration: 2, updatedAtMs: 120,
      complete: true, items: [ready(memo, 2, 'new')]), isTrue);
    expect(index.find(memo)?.title, 'new');
    expect(index.find(anotherMemo)?.status, HomePortableStatus.missing);
    expect(index.find(anotherMemo)?.excerpt, isEmpty);
  });

  test('same-generation permission revoke clears on receipt, not TTL', () {
    final index = HomePortableProjectionIndex();
    index.replaceSource(
      module: 'b05', sourceGeneration: 4, updatedAtMs: 100,
      complete: true, items: [ready(memo, 4, 'private')]);
    expect(index.invalidateSource(
      module: 'b05', sourceGeneration: 4, updatedAtMs: 101,
      reason: HomePortableInvalidation.permissionRevoked), isTrue);
    expect(index.find(memo)?.status, HomePortableStatus.permissionLost);
    expect(index.find(memo)?.title, isEmpty);
    expect(index.find(memo)?.excerpt, isEmpty);
    expect(index.find(memo)?.count, isNull);
    expect(index.replaceSource(
      module: 'b05', sourceGeneration: 4, updatedAtMs: 100,
      complete: true, items: [ready(memo, 4, 'private')]), isFalse);
    expect(index.find(memo)?.title, isEmpty);
  });

  test('older producer cannot resurrect tombstone after deletion', () {
    final index = HomePortableProjectionIndex();
    index.replaceSource(
      module: 'b05', sourceGeneration: 5, updatedAtMs: 100,
      complete: true, items: [ready(memo, 5, 'private')]);
    expect(index.invalidateItem(
      source: memo, sourceGeneration: 6, updatedAtMs: 105,
      reason: HomePortableInvalidation.recordDeleted), isTrue);
    expect(index.replaceSource(
      module: 'b05', sourceGeneration: 5, updatedAtMs: 120,
      complete: true, items: [ready(memo, 5, 'old')]), isFalse);
    expect(index.find(memo)?.status, HomePortableStatus.deleted);
    expect(index.find(memo)?.title, isEmpty);
    expect(index.replaceSource(
      module: 'b05', sourceGeneration: 7, updatedAtMs: 140,
      complete: true, items: [ready(memo, 7, 'restored')]), isTrue);
    expect(index.find(memo)?.title, 'restored');
  });

  test('partial snapshot throws without replacing previous data', () {
    final index = HomePortableProjectionIndex();
    index.replaceSource(
      module: 'b05', sourceGeneration: 1, updatedAtMs: 100,
      complete: true, items: [ready(memo, 1, 'kept')]);
    expect(
      () => index.replaceSource(
        module: 'b05', sourceGeneration: 2, updatedAtMs: 200,
        complete: false, items: []),
      throwsStateError,
    );
    expect(index.find(memo)?.title, 'kept');
    expect(index.generationOf('b05'), 1);
  });

  test('duplicate and inconsistent batches fail without mutation', () {
    final index = HomePortableProjectionIndex();
    expect(
      () => index.replaceSource(
        module: 'b05', sourceGeneration: 1, updatedAtMs: 100,
        complete: true, items: [ready(memo, 1, 'a'), ready(memo, 1, 'b')]),
      throwsFormatException,
    );
    expect(index.all(), isEmpty);
    expect(
      () => index.replaceSource(
        module: 'b05', sourceGeneration: 1, updatedAtMs: 100,
        complete: true, items: [ready(todo, 1, 'wrong module')]),
      throwsFormatException,
    );
    expect(index.all(), isEmpty);
  });

  test('invalidate memo does not clear other module', () {
    final index = HomePortableProjectionIndex();
    index.replaceSource(
      module: 'b05', sourceGeneration: 1, updatedAtMs: 100,
      complete: true, items: [ready(memo, 1, 'private')]);
    index.replaceSource(
      module: 'todo', sourceGeneration: 1, updatedAtMs: 100,
      complete: true, items: [ready(todo, 1, 'tasks')]);
    index.invalidateSource(
      module: 'b05', sourceGeneration: 2, updatedAtMs: 130,
      reason: HomePortableInvalidation.indexRebuilding);
    expect(index.find(memo)?.status, HomePortableStatus.missing);
    expect(index.find(todo)?.title, 'tasks');
  });

  test('clock passing alone does not hide explicit revocation semantics', () {
    final index = HomePortableProjectionIndex();
    index.replaceSource(
      module: 'b05', sourceGeneration: 1, updatedAtMs: 1,
      complete: true, items: [ready(memo, 1, 'private')]);
    // No TTL timer or 24-hour deletion heuristic in this reducer.
    expect(index.find(memo)?.status, HomePortableStatus.ready);
    index.invalidateItem(
      source: memo, sourceGeneration: 1, updatedAtMs: 2,
      reason: HomePortableInvalidation.permissionRevoked);
    expect(index.find(memo)?.status, HomePortableStatus.permissionLost);
  });
}
