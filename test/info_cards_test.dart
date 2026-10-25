import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';

void main() {
  test('nested dotted paths resolve objects and array indices', () {
    final data = {
      'data': {
        'list': [
          {'title': '第一条', 'url': 'https://example.com/one'},
        ],
      },
    };
    expect(readInfoPath(data, 'data.list.0.title'), '第一条');
    expect(readInfoPath(data, 'data.list.1.title'), isNull);
    expect(readInfoPath(data, 'data.missing'), isNull);
  });

  test('hotlist parser extracts no more than ten display items', () {
    const card = InfoCardConfig(
      id: 'a',
      kind: InfoCardKind.hotlist,
      title: '热榜',
      listPath: 'results',
      itemTitlePath: 'title',
      itemUrlPath: 'link',
    );
    final snapshot = extractInfoSnapshot(card, {
      'results': [
        for (var i = 0; i < 15; i++)
          {'title': '热门 ' + i.toString(),
           'link': i == 0 ? 'javascript:alert(1)' : 'https://example.com'},
      ],
    });
    expect(snapshot.items.length, 10);
    expect(snapshot.items.first.url, isNull);
    expect(snapshot.items[1].url, 'https://example.com');
  });

  test('quota parser extracts numeric remaining and total', () {
    const card = InfoCardConfig(
      id: 'b',
      kind: InfoCardKind.quota,
      title: '套餐',
      remainingPath: 'balance.remaining',
      totalPath: 'balance.total',
    );
    final snapshot = extractInfoSnapshot(card, {
      'balance': {'remaining': 3.5, 'total': 10},
    });
    expect(snapshot.remaining, '3.5');
    expect(snapshot.total, '10');
  });

  test('wrong hotlist path produces a readable failure', () {
    const card = InfoCardConfig(
      id: 'c',
      kind: InfoCardKind.hotlist,
      title: '热榜',
    );
    expect(() => extractInfoSnapshot(card, {'data': 123}),
        throwsFormatException);
  });

  test('manual card configuration survives JSON model conversion', () {
    const original = InfoCardConfig(
      id: 'd',
      kind: InfoCardKind.quota,
      title: '手机流量',
      manualRemaining: '25',
      manualTotal: '40',
      unit: 'GB',
      refreshMinutes: 0,
    );
    final loaded = InfoCardConfig.fromJson(original.toJson());
    expect(loaded.id, original.id);
    expect(loaded.manualRemaining, '25');
    expect(loaded.manualTotal, '40');
    expect(loaded.refreshMinutes, 0);
  });

  test('cache snapshot round-trips parsed display fields', () {
    final snapshot = InfoCardSnapshot(
      fetchedAt: DateTime.fromMillisecondsSinceEpoch(123456789),
      items: const [HotItem('标题', 'https://example.com')],
    );
    final decoded = InfoCardSnapshot.fromJson(snapshot.toJson());
    expect(decoded.fetchedAt.millisecondsSinceEpoch, 123456789);
    expect(decoded.items.single.title, '标题');
  });
}
