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

  test('parses join requests, pairing code and worker security state', () {
    final c = MeshState.fromJson(jsonDecode('''
      {"role":"COORDINATOR","workers":[],"log":[],"pairingCode":"731904","requireApproval":true,
       "pendingJoins":[{"id":"AB12","name":"GalaxyA31","verifyCode":"0472","cores":8}]}''') as Map<String, dynamic>);
    expect(c.pairingCode, '731904');
    expect(c.requireApproval, isTrue);
    expect(c.pendingJoins.single.name, 'GalaxyA31');
    expect(c.pendingJoins.single.verifyCode, '0472');

    final w = MeshState.fromJson(jsonDecode('''
      {"role":"WORKER","workers":[],"log":[],"workerState":"AWAITING_APPROVAL","verifyCode":"0472",
       "heldResults":2,"heldBytes":4096,"runningTasks":1}''') as Map<String, dynamic>);
    expect(w.workerState, WorkerJoinState.awaitingApproval);
    expect(w.verifyCode, '0472');
    expect(w.heldResults, 2);
    expect(w.heldBytes, 4096);
    expect(w.runningTasks, 1);

    final denied = MeshState.fromJson(jsonDecode(
        '{"role":"WORKER","workerState":"DENIED","lastError":"wrong pairing code"}') as Map<String, dynamic>);
    expect(denied.workerState, WorkerJoinState.denied);
    expect(denied.lastError, 'wrong pairing code');
    expect(denied.pendingJoins, isEmpty);
  });
}
