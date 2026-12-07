import 'package:devicemesh/engine/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('parses the Relay board from the engine state (feature #10)', () {
    final s = MeshState.fromJson({
      'relay': {
        'messages': [
          {'id': 'a', 'from': 'W', 'kind': 'sos', 'text': 'help', 'state': 'sent', 'via': 'A31', 'attempts': 2, 'at': 1764844320000},
          {'id': 'b', 'from': 'Pixel', 'kind': 'checkin', 'text': '', 'state': 'waiting'},
        ],
        'positions': [
          {'phone': 'W', 'lat': 18.5, 'lon': 73.8, 'accuracyM': 12, 'at': 1764844320000},
        ],
        'senders': ['A31'],
        'sender': true,
        'smsPermitted': true,
        'inService': true,
        'canText': true,
        'simSignal': {'Sim-Fast': true},
      },
    });
    final r = s.relay;
    expect(r.messages.first.isSos, isTrue);
    expect(r.messages.first.via, 'A31');
    expect(r.messages.last.state, 'waiting');
    expect(r.positions.single.accuracyM, 12);
    expect(r.senders, ['A31']);
    expect(r.canText, isTrue);
    expect(r.locationPermitted, isFalse);
    expect(r.simSignal['Sim-Fast'], isTrue);
    expect(const MeshState().relay.messages, isEmpty, reason: 'an engine without Relay parses too');
  });

  test('each phone reports whether it can text, as a capability', () {
    WorkerInfo w(List<String> kinds) => WorkerInfo.fromJson({
          'id': 'p', 'name': 'Pixel', 'status': 'ALIVE', 'inFlight': 0, 'completed': 0, 'cores': 8, 'battery': 50,
          'charging': false, 'kinds': kinds,
        });
    expect(w(['mandelbrot', 'sms.state.no_permission']).smsState, 'no_permission');
    expect(w(['sms.state.ready']).smsState, 'ready');
    expect(w(['mandelbrot']).smsState, isNull); // an older app: unknown
  });
}
