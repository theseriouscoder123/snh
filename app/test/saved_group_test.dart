import 'package:devicemesh/engine/models.dart';
import 'package:devicemesh/engine/saved_group.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  const g = SavedGroup(code: '482913', role: MeshRole.coordinator, mesh: 'Pixel', extendedRange: true, requireApproval: false);

  test('a saved group round-trips', () {
    final back = SavedGroup.decode(g.copyWith(autoRejoin: true).encode())!;
    expect([back.code, back.role, back.mesh], ['482913', MeshRole.coordinator, 'Pixel']);
    expect([back.extendedRange, back.requireApproval, back.autoRejoin], [true, false, true]);
  });

  test('missing or malformed data is not offered', () {
    expect(SavedGroup.decode(null), isNull);
    expect(SavedGroup.decode(''), isNull);
    expect(SavedGroup.decode('not json'), isNull);
    expect(SavedGroup.decode('{"code":"12ab56","role":"worker"}'), isNull);
    expect(SavedGroup.decode('{"code":"482913","role":"boss"}'), isNull);
  });

  test('the screen shows only the last two digits of the code', () {
    expect(g.maskedCode, '••••13');
    expect(g.maskedCode, isNot(contains('4829')));
  });

  test('rejoining the same group keeps the auto-rejoin choice; a different group resets it', () {
    final old = g.copyWith(autoRejoin: true);
    expect(const SavedGroup(code: '482913', role: MeshRole.coordinator).replacing(old).autoRejoin, isTrue);
    expect(const SavedGroup(code: '111111', role: MeshRole.coordinator).replacing(old).autoRejoin, isFalse);
    expect(const SavedGroup(code: '482913', role: MeshRole.worker).replacing(old).autoRejoin, isFalse);
  });

  test('a worker joined by typed code keeps the group name it learnt before', () {
    const old = SavedGroup(code: '482913', role: MeshRole.worker, mesh: 'Pixel');
    expect(const SavedGroup(code: '482913', role: MeshRole.worker).replacing(old).mesh, 'Pixel');
    expect(old.title, "Pixel's group");
  });
}
