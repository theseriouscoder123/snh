/// Plain data classes for what the native engine reports. Parsed from the JSON / maps sent over platform channels.
library;

enum WorkerStatus { alive, suspect, dead }

class WorkerInfo {
  const WorkerInfo({
    required this.id,
    required this.name,
    required this.status,
    required this.inFlight,
    required this.completed,
    required this.cores,
    required this.battery,
    required this.charging,
    this.isLocal = false,
    this.avgTaskMs,
    this.kinds = const [],
  });

  final String id;
  final String name;
  final WorkerStatus status;
  final int inFlight;
  final int completed;
  final int cores;
  final int battery;
  final bool charging;

  /// The coordinator's own phone (it computes too).
  final bool isLocal;

  /// Learned average compute time per task; null until the phone has finished one.
  final int? avgTaskMs;

  /// Task kinds this phone can run right now ('fetch' = it has working internet).
  final List<String> kinds;

  bool get hasInternet => kinds.contains('fetch');

  factory WorkerInfo.fromJson(Map<String, dynamic> j) => WorkerInfo(
        id: j['id'] as String,
        name: j['name'] as String,
        status: WorkerStatus.values.byName((j['status'] as String).toLowerCase()),
        inFlight: j['inFlight'] as int,
        completed: j['completed'] as int,
        cores: j['cores'] as int,
        battery: j['battery'] as int,
        charging: j['charging'] as bool,
        isLocal: j['isLocal'] as bool? ?? false,
        avgTaskMs: j['avgTaskMs'] as int?,
        kinds: [for (final k in (j['kinds'] as List? ?? const [])) k as String],
      );
}

enum MeshRole { coordinator, worker }

class MeshState {
  const MeshState({
    this.role,
    this.name = '',
    this.busy,
    this.connected = false,
    this.tasksExecuted = 0,
    this.workers = const [],
    this.log = const [],
  });

  final MeshRole? role;
  final String name;

  /// Label of the action currently running (e.g. "Tile job (mesh)"), or null when idle.
  final String? busy;

  /// Worker only: connected to a coordinator right now.
  final bool connected;
  final int tasksExecuted;
  final List<WorkerInfo> workers;
  final List<String> log;

  bool get running => role != null;

  factory MeshState.fromJson(Map<String, dynamic> j) => MeshState(
        role: j['role'] == null ? null : MeshRole.values.byName((j['role'] as String).toLowerCase()),
        name: j['name'] as String? ?? '',
        busy: j['busy'] as String?,
        connected: j['connected'] as bool? ?? false,
        tasksExecuted: j['tasksExecuted'] as int? ?? 0,
        workers: [
          for (final w in (j['workers'] as List? ?? const [])) WorkerInfo.fromJson(Map<String, dynamic>.from(w as Map)),
        ],
        log: [for (final l in (j['log'] as List? ?? const [])) l as String],
      );
}

/// Can this phone join a mesh right now? (permissions + radios)
class DeviceStatus {
  const DeviceStatus({
    required this.missingPermissions,
    required this.bluetooth,
    required this.wifi,
    required this.location,
    required this.model,
    required this.sdk,
  });

  final List<String> missingPermissions;
  final bool bluetooth;
  final bool wifi;
  final bool location;
  final String model;
  final int sdk;

  /// Location services only matter for Nearby on Android 12 and lower.
  bool get locationNeeded => sdk <= 32;
  bool get ready => missingPermissions.isEmpty && bluetooth && wifi && (!locationNeeded || location);

  factory DeviceStatus.fromMap(Map<Object?, Object?> m) => DeviceStatus(
        missingPermissions: [for (final p in (m['missingPermissions'] as List? ?? const [])) p as String],
        bluetooth: m['bluetooth'] as bool? ?? false,
        wifi: m['wifi'] as bool? ?? false,
        location: m['location'] as bool? ?? false,
        model: m['model'] as String? ?? 'phone',
        sdk: m['sdk'] as int? ?? 0,
      );
}
