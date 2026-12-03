import 'package:devicemesh/engine/join_qr.dart';
import 'package:devicemesh/engine/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('join QR round-trips, including names with spaces', () {
    final raw = const JoinQr('482913', 'Galaxy M04').encode();
    expect(raw, startsWith('devicemesh:join?'));
    final q = JoinQr.parse(raw)!;
    expect([q.code, q.mesh], ['482913', 'Galaxy M04']);
  });

  test('other QR codes and bad codes are ignored', () {
    expect(JoinQr.parse('https://example.com/join?code=482913'), isNull);
    expect(JoinQr.parse('devicemesh:join?code=12ab56'), isNull);
    expect(JoinQr.parse('devicemesh:join?code=123'), isNull);
    expect(JoinQr.parse('not a uri at all %%%'), isNull);
  });

  test('trust state parses (feature #9)', () {
    final s = MeshState.fromJson({
      'trust': {'pausedByUser': false, 'batteryFloorPct': 25, 'chargingOnly': true, 'cpuCapPct': 50},
      'pausedReason': 'only shares while charging',
      'inUse': ['microphone'],
      'ranHere': [
        {'t': 3.5, 'what': 'fractal', 'ms': 120, 'ok': true, 'error': null},
        {'t': 4.0, 'what': 'plugin spin', 'ms': 10000, 'ok': false, 'error': 'plugin ran longer than 10000 ms'},
      ],
      'workers': [
        {
          'id': 'a', 'name': 'A31', 'status': 'ALIVE', 'inFlight': 0, 'completed': 0, 'cores': 8, 'battery': 12,
          'charging': false, 'paused': 'battery 12% is below its 15% floor',
        },
      ],
      'banned': ['M04'],
    });
    expect(s.trust.cpuCapPct, 50);
    expect(s.trust.toMap()['chargingOnly'], isTrue);
    expect(s.pausedReason, 'only shares while charging');
    expect(s.inUse, ['microphone']);
    expect(s.ranHere.last.ok, isFalse);
    expect(s.workers.single.paused, contains('floor'));
    expect(s.banned, ['M04']);
  });
}
