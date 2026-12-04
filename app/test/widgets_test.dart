import 'package:devicemesh/widgets/common.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('share bar paints one segment per phone, sized by its share', (tester) async {
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: ListView(children: const [PhoneShareBar(counts: {'A': 30, 'B': 10}, total: 40)]),
      ),
    ));
    final sizes = [for (final b in find.byType(ColoredBox).evaluate()) tester.getSize(find.byWidget(b.widget))];
    final segs = sizes.where((s) => s.height == 12).toList();
    expect(segs.length, 2);
    expect(segs[0].width, closeTo(3 * segs[1].width, 1));
  });
}
