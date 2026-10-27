import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/workspace/home_focus_snapshot.dart';

void main() {
  test('Home focus projection carries exact identifiers and genuine counts', () {
    final projection = HomeFocusProjection(
      updatedAt: DateTime.fromMillisecondsSinceEpoch(123456),
      todo: const HomeTodoProjection(
        status: HomeFocusStatus.ready, incompleteCount: 3,
        overdueCount: 1, upcoming: ['交作业']),
      nextReminder: HomeReminderProjection(
        status: HomeFocusStatus.ready,
        itemId: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
        title: '上课', dueAt: DateTime.fromMillisecondsSinceEpoch(234567)),
      memos: const [
        HomeMemoProjection(itemId: '11111111-2222-3333-4444-555555555555',
          status: HomeFocusStatus.ready, title: '备忘', excerpt: '正文摘要'),
      ],
    );
    final wire = projection.toWire();
    expect(wire['schemaVersion'], 1);
    expect((wire['todo'] as Map)['overdueCount'], 1);
    expect((wire['nextReminder'] as Map)['dueAt'], 234567);
    expect(((wire['memos'] as List).single as Map)['itemId'],
        '11111111-2222-3333-4444-555555555555');
  });

  test('card text is bounded and control characters are removed', () {
    const projection = HomeTodoProjection(
      status: HomeFocusStatus.ready,
      incompleteCount: 1, upcoming: ['首行\n第二行\t']);
    expect((projection.toWire()['upcoming'] as List).single, '首行 第二行');
  });

  test('revoked memo projection does not disclose stale content', () {
    const memo = HomeMemoProjection(
      itemId: '11111111-2222-3333-4444-555555555555',
      status: HomeFocusStatus.permissionLost,
      title: '原来的标题', excerpt: '私密正文');
    expect(memo.toWire()['title'], '');
    expect(memo.toWire()['excerpt'], '');
  });
}
