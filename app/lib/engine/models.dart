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

/// One line of the coordinator's event timeline (joins, suspects, deaths, migrations, backups, jobs).
class TimelineEntry {
  const TimelineEntry({required this.seconds, required this.type, required this.text});

  /// Seconds since the session started.
  final double seconds;

  /// join | info | warn | error | done | job
  final String type;
  final String text;

  factory TimelineEntry.fromJson(Map<String, dynamic> j) => TimelineEntry(
        seconds: (j['t'] as num?)?.toDouble() ?? 0,
        type: j['type'] as String? ?? 'info',
        text: j['text'] as String? ?? '',
      );
}

/// A phone that has the right pairing code and is waiting for the coordinator's user to approve it.
class PendingJoin {
  const PendingJoin({required this.id, required this.name, required this.verifyCode, required this.cores});

  final String id;
  final String name;

  /// 4 digits shown on both phones: compare them before tapping Approve.
  final String verifyCode;
  final int cores;

  factory PendingJoin.fromJson(Map<String, dynamic> j) => PendingJoin(
        id: j['id'] as String,
        name: j['name'] as String,
        verifyCode: j['verifyCode'] as String,
        cores: j['cores'] as int? ?? 0,
      );
}

/// Worker join progress (mirrors Worker.State in mesh-core).
enum WorkerJoinState { searching, connecting, handshake, awaitingApproval, active, denied }

WorkerJoinState? _joinState(String? s) => switch (s) {
      'SEARCHING' => WorkerJoinState.searching,
      'CONNECTING' => WorkerJoinState.connecting,
      'HANDSHAKE' => WorkerJoinState.handshake,
      'AWAITING_APPROVAL' => WorkerJoinState.awaitingApproval,
      'ACTIVE' => WorkerJoinState.active,
      'DENIED' => WorkerJoinState.denied,
      _ => null,
    };

class MeshState {
  const MeshState({
    this.role,
    this.name = '',
    this.busy,
    this.connected = false,
    this.tasksExecuted = 0,
    this.workers = const [],
    this.log = const [],
    this.pendingJoins = const [],
    this.pairingCode,
    this.simulated = false,
    this.env = 'real',
    this.timeline = const [],
    this.translationReady = false,
    this.translationDownloading = false,
    this.myKinds = const [],
    this.requireApproval = false,
    this.workerState,
    this.verifyCode,
    this.lastError,
    this.heldResults = 0,
    this.heldBytes = 0,
    this.runningTasks = 0,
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

  /// Coordinator only: phones waiting for Approve / Deny.
  final List<PendingJoin> pendingJoins;

  /// Coordinator only: the code other phones must type, and whether each join needs a tap.
  final String? pairingCode;

  /// Simulator mode: the other phones and the links are simulated on this device. Must be labelled in the UI.
  final bool simulated;

  /// real | emulator | sim. Same label as the BENCH lines.
  final String env;
  final List<TimelineEntry> timeline;

  /// This phone: offline translation models downloaded / downloading, and the abilities it offers the mesh.
  final bool translationReady;
  final bool translationDownloading;
  final List<String> myKinds;
  final bool requireApproval;

  /// Worker only: join progress, the code to compare with the coordinator, and why joining failed.
  final WorkerJoinState? workerState;
  final String? verifyCode;
  final String? lastError;

  /// Worker only (data minimisation, made visible): what this phone holds for the mesh right now.
  final int heldResults;
  final int heldBytes;
  final int runningTasks;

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
        pendingJoins: [
          for (final p in (j['pendingJoins'] as List? ?? const []))
            PendingJoin.fromJson(Map<String, dynamic>.from(p as Map)),
        ],
        pairingCode: j['pairingCode'] as String?,
        simulated: j['simulated'] as bool? ?? false,
        env: j['env'] as String? ?? 'real',
        translationReady: j['translationReady'] as bool? ?? false,
        translationDownloading: j['translationDownloading'] as bool? ?? false,
        myKinds: [for (final k in (j['myKinds'] as List? ?? const [])) k as String],
        timeline: [
          for (final t in (j['timeline'] as List? ?? const [])) TimelineEntry.fromJson(Map<String, dynamic>.from(t as Map)),
        ],
        requireApproval: j['requireApproval'] as bool? ?? false,
        workerState: _joinState(j['workerState'] as String?),
        verifyCode: j['verifyCode'] as String?,
        lastError: j['lastError'] as String?,
        heldResults: j['heldResults'] as int? ?? 0,
        heldBytes: j['heldBytes'] as int? ?? 0,
        runningTasks: j['runningTasks'] as int? ?? 0,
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
