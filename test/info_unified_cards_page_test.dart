import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:omniflow/src/info_sources/info_hub_repository.dart';
import 'package:omniflow/src/info_sources/info_models.dart';
import 'package:omniflow/src/info_sources/info_unified_cards_page.dart';
import 'package:omniflow/src/services/info_cards_repository.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() => SharedPreferences.setMockInitialValues({}));

  testWidgets('unified list shows V1 and API cards and persists cross-type move',
      (tester) async {
    await InfoCardRepository().save([
      const InfoCardConfig(id: 'note-1', kind: InfoCardKind.note,
          title: '便笺卡', note: '离线内容'),
    ]);
    const source = InfoSource(
      id: 'api-1', name: '示例 API', type: InfoSourceType.httpJson,
      url: 'https://example.org/status',
      metrics: [
        InfoMetric(id: 'balance', name: '剩余', type: InfoMetricType.number,
            path: r'$.balance'),
      ],
    );
    await InfoHubRepository().saveCustom(
      sources: [source],
      cards: [
        const InfoCardLink(
          id: 'api-card-1', title: 'API余额',
          kind: InfoCardView.number, sourceId: 'api-1',
          metricIds: ['balance'],
        ),
      ],
    );

    await tester.pumpWidget(
      const MaterialApp(home: InfoUnifiedCardsPage()),
    );
    await tester.pumpAndSettle();
    expect(find.text('便笺卡'), findsOneWidget);
    expect(find.text('API余额'), findsOneWidget);
    expect(find.textContaining('离线内容'), findsOneWidget);

    await tester.tap(find.byTooltip('API余额 上移'));
    await tester.pumpAndSettle();
    final persisted = await InfoHubRepository().load();
    expect(persisted.cards.map((c) => c.id).toList(), [
      'api-card-1',
      InfoHubRepository.legacyCardId('note-1', 0),
    ]);
    expect(tester.getTopLeft(find.text('API余额')).dy,
        lessThan(tester.getTopLeft(find.text('便笺卡')).dy));
    expect((await InfoCardRepository().load()).single.note, '离线内容');
  });
}
