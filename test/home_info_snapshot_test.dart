import 'package:flutter_test/flutter_test.dart';

import 'package:omniflow/src/info_sources/home_info_snapshot.dart';
import 'package:omniflow/src/info_sources/info_models.dart';

InfoSource source(String id) => InfoSource(
      id: id,
      name: 'Source $id',
      type: InfoSourceType.httpJson,
      url: 'https://example.org/$id',
      metrics: const [
        InfoMetric(
          id: 'remaining',
          name: '剩余',
          type: InfoMetricType.number,
          path: r'$.remaining',
        ),
        InfoMetric(
          id: 'total',
          name: '总量',
          type: InfoMetricType.number,
          path: r'$.total',
        ),
        InfoMetric(
          id: 'items',
          name: '列表',
          type: InfoMetricType.list,
          path: r'$.items',
        ),
      ],
    );

void main() {
  test('home projection distinguishes zero, missing and stale values', () {
    final s = source('s1');
    final cards = [
      const InfoCardLink(
        id: 'zero',
        title: '零值',
        kind: InfoCardView.number,
        sourceId: 's1',
        metricIds: ['remaining'],
        unit: '次',
      ),
      const InfoCardLink(
        id: 'missing',
        title: '缺失值',
        kind: InfoCardView.number,
        sourceId: 's1',
        metricIds: ['total'],
      ),
    ];
    final when = DateTime.utc(2026, 10, 27, 1, 2);
    final result = buildHomeInfoCardSnapshots(
      sources: [s],
      cards: cards,
      snapshots: {
        's1': InfoSourceSnapshot(
          sourceId: 's1',
          fetchedAt: when,
          values: const {'remaining': 0},
        ).stale('server'),
      },
    );
    expect(result[0].primary, '0 次');
    expect(result[0].status, 'stale');
    expect(result[0].updatedAt, when);
    expect(result[1].primary, '数据缺失');
    expect(result[1].primary, isNot('0'));
  });

  test('missing source snapshot is explicit and never fabricated as zero', () {
    final s = source('s1');
    final result = buildHomeInfoCardSnapshots(
      sources: [s],
      cards: const [
        InfoCardLink(
          id: 'card',
          title: '余量',
          kind: InfoCardView.progress,
          sourceId: 's1',
          metricIds: ['remaining', 'total'],
        ),
      ],
      snapshots: const {},
    );
    expect(result.single.status, 'missing');
    expect(result.single.primary, '未同步');
    expect(result.single.updatedAt.millisecondsSinceEpoch, 0);
  });

  test('list projection keeps display title but never exports item URL', () {
    final s = source('s1');
    final result = buildHomeInfoCardSnapshots(
      sources: [s],
      cards: const [
        InfoCardLink(
          id: 'list',
          title: '热榜',
          kind: InfoCardView.list,
          sourceId: 's1',
          metricIds: ['items'],
        ),
      ],
      snapshots: {
        's1': InfoSourceSnapshot(
          sourceId: 's1',
          fetchedAt: DateTime.utc(2026, 10, 27),
          values: const {
            'items': [
              {'title': '第一条', 'url': 'https://secret.example/path'},
            ],
          },
        ),
      },
    );
    final wire = result.single.toWire().toString();
    expect(result.single.primary, '第一条');
    expect(wire, isNot(contains('https://')));
    expect(wire, isNot(contains('secret.example')));
  });

  test('config version mismatch never projects old account values', () {
    final revisedSource = source('s1').copyWith(version: 2);
    final result = buildHomeInfoCardSnapshots(
      sources: [revisedSource],
      cards: const [
        InfoCardLink(
          id: 'balance',
          title: '余量',
          kind: InfoCardView.number,
          sourceId: 's1',
          metricIds: ['remaining'],
        ),
      ],
      snapshots: {
        's1': InfoSourceSnapshot(
          sourceId: 's1',
          sourceVersion: 1,
          fetchedAt: DateTime.utc(2026, 10, 26),
          values: const {'remaining': 999},
        ),
      },
    );
    expect(result.single.status, 'missing');
    expect(result.single.primary, '未同步');
    expect(result.single.updatedAt.millisecondsSinceEpoch, 0);
    expect(result.single.toWire().values.join(','), isNot(contains('999')));
    expect(result.single.refreshMinutes, revisedSource.refreshMinutes);
    expect(result.single.toWire()['refreshMinutes'], revisedSource.refreshMinutes);
  });

  test('home projection is bounded and skips legacy cards', () {
    final sources = [for (var i = 0; i < 6; i++) source('s$i')];
    final cards = <InfoCardLink>[
      const InfoCardLink(
        id: 'legacy',
        title: '旧卡片',
        kind: InfoCardView.legacy,
        sourceId: 's0',
      ),
      for (var i = 0; i < 6; i++)
        InfoCardLink(
          id: 'c$i',
          title: 'Card $i',
          kind: InfoCardView.number,
          sourceId: 's$i',
          metricIds: const ['remaining'],
        ),
    ];
    final snapshots = <String, InfoSourceSnapshot>{
      for (var i = 0; i < 6; i++)
        's$i': InfoSourceSnapshot(
          sourceId: 's$i',
          fetchedAt: DateTime.utc(2026, 10, 27),
          values: {'remaining': i},
        ),
    };
    final result = buildHomeInfoCardSnapshots(
      sources: sources,
      cards: cards,
      snapshots: snapshots,
    );
    expect(result, hasLength(maxHomeInfoCards));
    expect(result.map((e) => e.cardId), ['c0', 'c1', 'c2', 'c3']);
  });
}
