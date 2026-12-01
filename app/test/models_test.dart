import 'dart:convert';

import 'package:devicemesh/engine/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('parses a coordinator snapshot from the native engine', () {
    final json = jsonDecode('''
      {"role":"COORDINATOR","name":"SM-M045F","busy":"Tile job (mesh)","connected":false,"tasksExecuted":0,
       "workers":[{"id":"MTKC","name":"Pixel8","status":"SUSPECT","inFlight":2,"completed":7,"cores":9,
                   "battery":60,"charging":true,"isLocal":false,"avgTaskMs":1980}],
       "log":["MESH job_start"]}''') as Map<String, dynamic>;
    final s = MeshState.fromJson(json);
    expect(s.role, MeshRole.coordinator);
    expect(s.running, isTrue);
    expect(s.busy, 'Tile job (mesh)');
    expect(s.workers.single.status, WorkerStatus.suspect);
    expect(s.workers.single.completed, 7);
    expect(s.workers.single.avgTaskMs, 1980);
    expect(s.workers.single.isLocal, isFalse);
    expect(s.log, ['MESH job_start']);
  });

  test('idle engine has no role', () {
    final s = MeshState.fromJson(jsonDecode('{"role":null,"busy":null,"workers":[],"log":[]}') as Map<String, dynamic>);
    expect(s.running, isFalse);
    expect(s.busy, isNull);
  });

  test('location only gates readiness on Android 12 and lower', () {
    DeviceStatus st(int sdk) => DeviceStatus.fromMap({
          'missingPermissions': <String>[], 'bluetooth': true, 'wifi': true, 'location': false, 'model': 'X', 'sdk': sdk,
        });
    expect(st(31).ready, isFalse);
    expect(st(34).ready, isTrue);
  });
}
