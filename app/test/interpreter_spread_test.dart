import 'package:devicemesh/screens/interpreter_screen.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('four all-rounder phones: every stage gets its own phone, this phone listens', () {
    const all = ['A', 'B', 'C', 'D'];
    expect(spread([all, all, all, all], 'C'), ['C', 'A', 'B', 'D']);
  });

  test('hardest stage is placed first, so a phone it needs is not taken by an easier stage', () {
    // Only B can translate; A and B can both do speech-to-text.
    final pins = spread([['A'], ['A', 'B'], ['B'], ['A', 'B', 'C']], 'A');
    expect(pins, ['A', null, 'B', 'C']); // speech-to-text has no free phone left: stays "any phone"
  });

  test('two phones: stages that cannot get their own phone stay unpinned', () {
    final pins = spread([['A', 'B'], ['A', 'B'], ['A', 'B'], ['A', 'B']], 'A');
    expect(pins.whereType<String>().toSet(), {'A', 'B'});
    expect(pins.where((p) => p == null).length, 2);
  });
}
