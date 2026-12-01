import 'dart:convert';

import 'package:flutter/services.dart';

import 'models.dart';

/// Dart side of the bridge to the native Kotlin mesh engine (see android/.../MainActivity.kt).
/// All mesh logic (scheduling, failure detection, migration) runs natively; Flutter only sends commands
/// and renders the state stream.
class MeshEngine {
  MeshEngine({MethodChannel? methods, EventChannel? events})
      : _methods = methods ?? const MethodChannel('dev.snh26.devicemesh/engine'),
        _events = events ?? const EventChannel('dev.snh26.devicemesh/state');

  final MethodChannel _methods;
  final EventChannel _events;

  /// Engine state, pushed by the native side twice a second.
  late final Stream<MeshState> states = _events
      .receiveBroadcastStream()
      .map((e) => MeshState.fromJson(jsonDecode(e as String) as Map<String, dynamic>));

  Future<DeviceStatus> status() async =>
      DeviceStatus.fromMap(await _methods.invokeMethod<Map<Object?, Object?>>('status') ?? const {});

  Future<void> requestPermissions() => _methods.invokeMethod('requestPermissions');
  Future<void> openRadioSettings() => _methods.invokeMethod('openRadioSettings');

  Future<void> start({
    required MeshRole role,
    required String name,
    required String pairingCode,
    required int rounds,
  }) =>
      _methods.invokeMethod('start', {
        'role': role.name.toUpperCase(),
        'name': name,
        'pairingCode': pairingCode,
        'rounds': rounds,
      });

  Future<void> stop() => _methods.invokeMethod('stop');
  Future<void> meshJob() => _methods.invokeMethod('meshJob');
  Future<void> localJob() => _methods.invokeMethod('localJob');
  Future<void> rttTest() => _methods.invokeMethod('rttTest');
  Future<void> throughputTest() => _methods.invokeMethod('throughputTest');
  Future<void> soakTest({int minutes = 10}) => _methods.invokeMethod('soakTest', {'minutes': minutes});
}
