import 'package:devicemesh/engine/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('plugin state parses: installed, offers, catalog, publisher key', () {
    final s = MeshState.fromJson({
      'role': 'WORKER',
      'plugins': [
        {'id': 'julia', 'name': 'Julia set', 'version': 2, 'description': 'd', 'kind': 'plugin.julia',
          'publisher': '3F9A-12C4-77B0-E2D1', 'bytes': 487, 'mine': true},
      ],
      'pluginOffers': [
        {'offerId': 7, 'id': 'mandelbrot', 'name': 'Mandelbrot tiles', 'version': 1, 'description': 'd',
          'publisher': 'AAAA-BBBB-CCCC-DDDD', 'trusted': false, 'sharedBy': 'Pixel', 'bytes': 496, 'installedVersion': null},
      ],
      'pluginCatalog': [
        {'id': 'julia', 'name': 'Julia set', 'description': 'd'},
        {'id': 'spin', 'name': 'Never-ending renderer', 'description': 'd', 'unsafeDemo': true},
      ],
      'publisherFingerprint': '3F9A-12C4-77B0-E2D1',
    });
    expect(s.plugins.single.kind, 'plugin.julia');
    expect(s.plugins.single.mine, isTrue);
    final o = s.pluginOffers.single;
    expect([o.offerId, o.sharedBy, o.trusted, o.installedVersion], [7, 'Pixel', false, null]);
    expect([for (final c in s.pluginCatalog) c.unsafeDemo], [false, true]);
    expect(s.publisherFingerprint, '3F9A-12C4-77B0-E2D1');
  });

  test('older engines without plugin fields still parse', () {
    final s = MeshState.fromJson({'role': 'COORDINATOR'});
    expect(s.plugins, isEmpty);
    expect(s.pluginOffers, isEmpty);
  });
}
