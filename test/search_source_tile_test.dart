import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/widgets/search_source_tile.dart';

void main() {
  testWidgets('quick source tap calls supplied search action', (tester) async {
    var taps = 0;
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: Center(
      child: SearchSourceTile(
        rule: defaultRules.first,
        selected: true,
        onTap: () => taps++,
        onLongPress: () {},
      ),
    ))));
    expect(find.text('Google'), findsOneWidget);
    await tester.tap(find.text('Google'));
    expect(taps, 1);
  });

  testWidgets('disabled source cannot launch', (tester) async {
    var taps = 0;
    await tester.pumpWidget(MaterialApp(home: Scaffold(body: Center(
      child: SearchSourceTile(
        rule: defaultRules.first,
        selected: false,
        disabled: true,
        onTap: () => taps++,
        onLongPress: () {},
      ),
    ))));
    await tester.tap(find.text('Google'));
    expect(taps, 0);
  });
}
