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
    this.paused,
  });

  /// Feature #9: why this phone takes no work right now (its owner's settings), or null.
  final String? paused;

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

  /// Relay: why this phone can or can't text (ready, off, no_permission, no_signal, no_sms); null if it didn't say.
  String? get smsState {
    for (final k in kinds) {
      if (k.startsWith('sms.state.')) return k.substring(10);
    }
    return null;
  }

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
        paused: j['paused'] as String?,
      );
}

enum MeshRole { coordinator, worker }

/// Feature #10 (Relay): one message in the group's outbox, as this phone sees it.
class RelayItem {
  const RelayItem({required this.id, required this.from, required this.kind, required this.text, required this.state,
      this.via, this.attempts = 0, this.at = 0, this.note});

  final String id, from, kind, text;

  /// 'unposted' (only on this phone: not connected yet), 'waiting', 'sending' or 'sent'.
  final String state;
  final String? via;
  final int attempts;

  /// Wall-clock ms when it was written.
  final int at;
  final String? note;

  bool get isSos => kind == 'sos';

  factory RelayItem.fromJson(Map<String, dynamic> j) => RelayItem(
        id: j['id'] as String,
        from: j['from'] as String? ?? '',
        kind: j['kind'] as String? ?? 'checkin',
        text: j['text'] as String? ?? '',
        state: j['state'] as String? ?? 'waiting',
        via: j['via'] as String?,
        attempts: j['attempts'] as int? ?? 0,
        at: (j['at'] as num?)?.toInt() ?? 0,
        note: j['note'] as String?,
      );
}

/// Feature #10: a phone's last shared position (from its last check-in or SOS).
class RelayPosition {
  const RelayPosition({required this.phone, required this.lat, required this.lon, this.accuracyM, this.at = 0});
  final String phone;
  final double lat, lon;
  final int? accuracyM;
  final int at;

  factory RelayPosition.fromJson(Map<String, dynamic> j) => RelayPosition(
        phone: j['phone'] as String,
        lat: (j['lat'] as num).toDouble(),
        lon: (j['lon'] as num).toDouble(),
        accuracyM: (j['accuracyM'] as num?)?.toInt(),
        at: (j['at'] as num?)?.toInt() ?? 0,
      );
}

/// Multi-hop: a phone heard through the group's links, [hops] links away, the last of them through [via].
class HopReach {
  const HopReach({required this.name, required this.hops, required this.via, this.role, this.ageS = 0});

  final String name;
  final int hops;
  final String via;

  /// 'coordinator', 'worker' or 'relay' (linked to the group only through other phones).
  final String? role;
  final double ageS;

  factory HopReach.fromJson(Map<String, dynamic> j) => HopReach(
        name: j['name'] as String? ?? '?',
        hops: (j['hops'] as num?)?.toInt() ?? 1,
        via: j['via'] as String? ?? '',
        role: j['role'] as String?,
        ageS: (j['ageS'] as num?)?.toDouble() ?? 0,
      );
}

/// Multi-hop: whether this session links through relays, this phone's hop links, and who it can reach.
class HopInfo {
  const HopInfo({this.extendedRange = false, this.neighbours = const [], this.reachable = const [], this.forwarded = 0});

  final bool extendedRange;

  /// Phones linked to this one over hop links (not the coordinator link).
  final List<String> neighbours;

  /// Nearest first.
  final List<HopReach> reachable;

  /// Packets this phone passed on for others.
  final int forwarded;

  factory HopInfo.fromJson(Map<String, dynamic> j) => HopInfo(
        extendedRange: j['extendedRange'] as bool? ?? false,
        neighbours: [for (final n in (j['neighbours'] as List? ?? const [])) n as String],
        reachable: [
          for (final r in (j['reachable'] as List? ?? const [])) HopReach.fromJson(Map<String, dynamic>.from(r as Map)),
        ],
        forwarded: (j['forwarded'] as num?)?.toInt() ?? 0,
      );
}

/// A group chat message or shared file (multi-hop), with how many hops it travelled.
class ChatItem {
  const ChatItem({
    required this.id,
    required this.from,
    required this.mine,
    required this.hops,
    this.text,
    this.path = const [],
    this.fileName,
    this.fileMime,
    this.fileSize = 0,
    this.filePath,
  });

  final String id;
  final String from;
  final bool mine;
  final int hops;
  final String? text;

  /// Phones it went through, starting with the sender.
  final List<String> path;
  final String? fileName;
  final String? fileMime;
  final int fileSize;
  final String? filePath;

  bool get isFile => filePath != null;

  factory ChatItem.fromJson(Map<String, dynamic> j) {
    final f = j['file'] as Map?;
    return ChatItem(
      id: j['id'] as String? ?? '',
      from: j['from'] as String? ?? '?',
      mine: j['mine'] as bool? ?? false,
      hops: (j['hops'] as num?)?.toInt() ?? 0,
      text: j['text'] as String?,
      path: [for (final p in (j['path'] as List? ?? const [])) p as String],
      fileName: f?['name'] as String?,
      fileMime: f?['mime'] as String?,
      fileSize: (f?['size'] as num?)?.toInt() ?? 0,
      filePath: f?['path'] as String?,
    );
  }
}

/// Synced speakers: one phone's player report. [errorMs] = player position minus where the plan says it should be
/// (positive = ahead); [syncBoundMs] = the most the group-clock estimate can be off by.
class SpeakerPhone {
  const SpeakerPhone({required this.name, required this.state, this.errorMs, this.syncBoundMs, this.ageS = 0});

  final String name;
  final String state;
  final int? errorMs;
  final int? syncBoundMs;
  final double ageS;

  factory SpeakerPhone.fromJson(Map<String, dynamic> j) => SpeakerPhone(
        name: j['name'] as String? ?? '?',
        state: j['state'] as String? ?? '?',
        errorMs: (j['errorMs'] as num?)?.toInt(),
        syncBoundMs: (j['syncBoundMs'] as num?)?.toInt(),
        ageS: (j['ageS'] as num?)?.toDouble() ?? 0,
      );
}

class SpeakerInfo {
  const SpeakerInfo({
    this.state = 'idle',
    this.synced = false,
    this.playing = false,
    this.trackName,
    this.trackMs = 0,
    this.trackFrom,
    this.errorMs,
    this.syncBoundMs,
    this.seeks = 0,
    this.phones = const [],
    this.paused = false,
    this.positionMs = 0,
    this.repeat = false,
    this.muted = false,
  });

  /// idle, ready, waiting for the track, not synced yet, starting, playing, ended.
  final String state;
  final bool synced;
  final bool playing;
  final String? trackName;
  final int trackMs;
  final String? trackFrom;
  final int? errorMs;
  final int? syncBoundMs;
  final int seeks;
  final List<SpeakerPhone> phones;

  /// Stopped by the coordinator's pause; play resumes at [positionMs].
  final bool paused;

  /// Where the group's plan is in the track (2 Hz).
  final int positionMs;
  final bool repeat;

  /// This phone plays silently.
  final bool muted;

  bool get hasTrack => trackName != null;

  factory SpeakerInfo.fromJson(Map<String, dynamic> j) {
    final t = j['track'] as Map?;
    return SpeakerInfo(
      state: j['state'] as String? ?? 'idle',
      synced: j['synced'] as bool? ?? false,
      playing: j['playing'] as bool? ?? false,
      trackName: t?['name'] as String?,
      trackMs: (t?['durationMs'] as num?)?.toInt() ?? 0,
      trackFrom: t?['from'] as String?,
      errorMs: (j['errorMs'] as num?)?.toInt(),
      syncBoundMs: (j['syncBoundMs'] as num?)?.toInt(),
      seeks: (j['seeks'] as num?)?.toInt() ?? 0,
      paused: j['paused'] as bool? ?? false,
      positionMs: (j['positionMs'] as num?)?.toInt() ?? 0,
      repeat: j['repeat'] as bool? ?? false,
      muted: j['muted'] as bool? ?? false,
      phones: [for (final p in (j['phones'] as List? ?? const [])) SpeakerPhone.fromJson(Map<String, dynamic>.from(p as Map))],
    );
  }
}

/// Feature #10: the group's outbox and positions, plus whether THIS phone can send texts.
class RelayInfo {
  const RelayInfo({
    this.messages = const [],
    this.positions = const [],
    this.sender = false,
    this.smsPermitted = false,
    this.locationPermitted = false,
    this.inService = false,
    this.hasTelephony = true,
    this.canText = false,
    this.simSignal = const {},
    this.senders = const [],
  });

  /// Phones in the group that can send texts right now.
  final List<String> senders;

  /// Newest first.
  final List<RelayItem> messages;
  final List<RelayPosition> positions;

  /// The owner allows this phone to send texts for the group.
  final bool sender;
  final bool smsPermitted, locationPermitted, inService, hasTelephony;

  /// All of the above: this phone is offering to send right now.
  final bool canText;

  /// Simulator only: which simulated phones have signal.
  final Map<String, bool> simSignal;

  factory RelayInfo.fromJson(Map<String, dynamic> j) => RelayInfo(
        messages: [for (final m in (j['messages'] as List? ?? const [])) RelayItem.fromJson(Map<String, dynamic>.from(m as Map))],
        positions: [for (final p in (j['positions'] as List? ?? const [])) RelayPosition.fromJson(Map<String, dynamic>.from(p as Map))],
        sender: j['sender'] as bool? ?? false,
        smsPermitted: j['smsPermitted'] as bool? ?? false,
        locationPermitted: j['locationPermitted'] as bool? ?? false,
        inService: j['inService'] as bool? ?? false,
        hasTelephony: j['hasTelephony'] as bool? ?? true,
        canText: j['canText'] as bool? ?? false,
        senders: [for (final s in (j['senders'] as List? ?? const [])) s as String],
        simSignal: {for (final e in (j['simSignal'] as Map? ?? const {}).entries) e.key as String: e.value as bool},
      );
}

/// Feature #9: what this phone's owner allows the mesh to do with it.
class TrustSettings {
  const TrustSettings({this.pausedByUser = false, this.batteryFloorPct = 15, this.chargingOnly = false, this.cpuCapPct = 100});

  final bool pausedByUser;
  final int batteryFloorPct;
  final bool chargingOnly;

  /// Share of the time it may compute for the mesh (100 = no limit).
  final int cpuCapPct;

  Map<String, Object> toMap() =>
      {'pausedByUser': pausedByUser, 'batteryFloorPct': batteryFloorPct, 'chargingOnly': chargingOnly, 'cpuCapPct': cpuCapPct};

  TrustSettings copyWith({bool? pausedByUser, int? batteryFloorPct, bool? chargingOnly, int? cpuCapPct}) => TrustSettings(
        pausedByUser: pausedByUser ?? this.pausedByUser,
        batteryFloorPct: batteryFloorPct ?? this.batteryFloorPct,
        chargingOnly: chargingOnly ?? this.chargingOnly,
        cpuCapPct: cpuCapPct ?? this.cpuCapPct,
      );

  factory TrustSettings.fromJson(Map<String, dynamic> j) => TrustSettings(
        pausedByUser: j['pausedByUser'] as bool? ?? false,
        batteryFloorPct: j['batteryFloorPct'] as int? ?? 15,
        chargingOnly: j['chargingOnly'] as bool? ?? false,
        cpuCapPct: j['cpuCapPct'] as int? ?? 100,
      );
}

/// Feature #9: one task this phone ran for the mesh ("What ran on my phone").
class RanHere {
  const RanHere({required this.seconds, required this.what, required this.ms, required this.ok, this.error});

  /// Seconds since the session started.
  final double seconds;
  final String what;
  final int ms;
  final bool ok;
  final String? error;

  factory RanHere.fromJson(Map<String, dynamic> j) => RanHere(
        seconds: (j['t'] as num?)?.toDouble() ?? 0,
        what: j['what'] as String? ?? '',
        ms: (j['ms'] as num?)?.toInt() ?? 0,
        ok: j['ok'] as bool? ?? true,
        error: j['error'] as String?,
      );
}

/// Feature #5: a plugin installed on this phone.
class InstalledPlugin {
  const InstalledPlugin({
    required this.id,
    required this.name,
    required this.version,
    required this.description,
    required this.kind,
    required this.publisher,
    required this.bytes,
    this.mine = false,
  });

  final String id;
  final String name;
  final int version;
  final String description;

  /// The ability it adds, e.g. 'plugin.julia'.
  final String kind;

  /// Publisher key fingerprint, e.g. '3F9A-12C4-77B0-E2D1'.
  final String publisher;

  /// Size of its WebAssembly code.
  final int bytes;

  /// Published (signed) by this phone.
  final bool mine;

  factory InstalledPlugin.fromJson(Map<String, dynamic> j) => InstalledPlugin(
        id: j['id'] as String,
        name: j['name'] as String,
        version: j['version'] as int? ?? 1,
        description: j['description'] as String? ?? '',
        kind: j['kind'] as String,
        publisher: j['publisher'] as String? ?? '',
        bytes: j['bytes'] as int? ?? 0,
        mine: j['mine'] as bool? ?? false,
      );
}

/// Feature #5: a plugin another phone shared. It already passed this phone's checks; the user decides.
class PluginOffer {
  const PluginOffer({
    required this.offerId,
    required this.id,
    required this.name,
    required this.version,
    required this.description,
    required this.publisher,
    required this.trusted,
    required this.sharedBy,
    required this.bytes,
    this.installedVersion,
  });

  final int offerId;
  final String id;
  final String name;
  final int version;
  final String description;
  final String publisher;

  /// This phone already trusts the publisher (installed something from it before).
  final bool trusted;
  final String sharedBy;
  final int bytes;

  /// Set when this is an update of an installed plugin.
  final int? installedVersion;

  factory PluginOffer.fromJson(Map<String, dynamic> j) => PluginOffer(
        offerId: j['offerId'] as int,
        id: j['id'] as String,
        name: j['name'] as String,
        version: j['version'] as int? ?? 1,
        description: j['description'] as String? ?? '',
        publisher: j['publisher'] as String? ?? '',
        trusted: j['trusted'] as bool? ?? false,
        sharedBy: j['sharedBy'] as String? ?? '',
        bytes: j['bytes'] as int? ?? 0,
        installedVersion: j['installedVersion'] as int?,
      );
}

/// Feature #5: a plugin built into the app that this phone can sign and publish.
class CatalogPlugin {
  const CatalogPlugin({required this.id, required this.name, required this.description, this.unsafeDemo = false});

  final String id;
  final String name;
  final String description;

  /// A security demo (meant to be rejected or stopped), not a useful plugin.
  final bool unsafeDemo;

  factory CatalogPlugin.fromJson(Map<String, dynamic> j) => CatalogPlugin(
        id: j['id'] as String,
        name: j['name'] as String,
        description: j['description'] as String? ?? '',
        unsafeDemo: j['unsafeDemo'] as bool? ?? false,
      );
}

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
enum WorkerJoinState { searching, connecting, handshake, awaitingApproval, active, denied, closed }

WorkerJoinState? _joinState(String? s) => switch (s) {
      'SEARCHING' => WorkerJoinState.searching,
      'CONNECTING' => WorkerJoinState.connecting,
      'HANDSHAKE' => WorkerJoinState.handshake,
      'AWAITING_APPROVAL' => WorkerJoinState.awaitingApproval,
      'ACTIVE' => WorkerJoinState.active,
      'DENIED' => WorkerJoinState.denied,
      'CLOSED' => WorkerJoinState.closed,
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
    this.ended,
    this.plugins = const [],
    this.pluginOffers = const [],
    this.pluginCatalog = const [],
    this.publisherFingerprint = '',
    this.trust = const TrustSettings(),
    this.pausedReason,
    this.relay = const RelayInfo(),
    this.thermal = 0,
    this.inUse = const [],
    this.ranHere = const [],
    this.tasksRunHere = 0,
    this.banned = const [],
    this.hop = const HopInfo(),
    this.chat = const [],
    this.speakers = const SpeakerInfo(),
  });

  /// Synced speakers: the shared track, this phone's player, and (coordinator) every phone's report.
  final SpeakerInfo speakers;

  /// Multi-hop links and reachability, and the group chat (oldest first).
  final HopInfo hop;
  final List<ChatItem> chat;

  /// Feature #9: this phone's trust settings, why it's paused (null = sharing), Android thermal status (0-6), what the
  /// mesh is using right now ('microphone', 'camera'), what ran here, and (coordinator) the phones removed.
  final TrustSettings trust;
  final String? pausedReason;

  /// Feature #10: the group's outbox and this phone's texting status.
  final RelayInfo relay;
  final int thermal;
  final List<String> inUse;
  final List<RanHere> ranHere;
  final int tasksRunHere;
  final List<String> banned;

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

  /// Why the last session ended when it wasn't ended on this phone: "closed" = the coordinator closed the mesh.
  final String? ended;

  /// Feature #5: installed plugins, offers waiting for an answer, what this phone can publish, and its publisher key.
  final List<InstalledPlugin> plugins;
  final List<PluginOffer> pluginOffers;
  final List<CatalogPlugin> pluginCatalog;
  final String publisherFingerprint;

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
        ended: j['ended'] as String?,
        plugins: [
          for (final p in (j['plugins'] as List? ?? const [])) InstalledPlugin.fromJson(Map<String, dynamic>.from(p as Map)),
        ],
        pluginOffers: [
          for (final p in (j['pluginOffers'] as List? ?? const [])) PluginOffer.fromJson(Map<String, dynamic>.from(p as Map)),
        ],
        pluginCatalog: [
          for (final p in (j['pluginCatalog'] as List? ?? const [])) CatalogPlugin.fromJson(Map<String, dynamic>.from(p as Map)),
        ],
        publisherFingerprint: j['publisherFingerprint'] as String? ?? '',
        trust: j['trust'] == null ? const TrustSettings() : TrustSettings.fromJson(Map<String, dynamic>.from(j['trust'] as Map)),
        pausedReason: j['pausedReason'] as String?,
        relay: j['relay'] == null ? const RelayInfo() : RelayInfo.fromJson(Map<String, dynamic>.from(j['relay'] as Map)),
        thermal: j['thermal'] as int? ?? 0,
        inUse: [for (final k in (j['inUse'] as List? ?? const [])) k as String],
        ranHere: [for (final r in (j['ranHere'] as List? ?? const [])) RanHere.fromJson(Map<String, dynamic>.from(r as Map))],
        tasksRunHere: j['tasksRunHere'] as int? ?? 0,
        banned: [for (final b in (j['banned'] as List? ?? const [])) b as String],
        hop: j['hop'] == null ? const HopInfo() : HopInfo.fromJson(Map<String, dynamic>.from(j['hop'] as Map)),
        chat: [for (final c in (j['chat'] as List? ?? const [])) ChatItem.fromJson(Map<String, dynamic>.from(c as Map))],
        speakers: j['speakers'] == null ? const SpeakerInfo() : SpeakerInfo.fromJson(Map<String, dynamic>.from(j['speakers'] as Map)),
      );
}

/// Can this phone join a mesh right now? (permissions + radios)
class DeviceStatus {
  const DeviceStatus({
    required this.missingPermissions,
    this.permissions = const {},
    required this.bluetooth,
    required this.wifi,
    required this.location,
    required this.model,
    required this.sdk,
  });

  final List<String> missingPermissions;

  /// Per permission group ('nearby', 'notifications', 'microphone', 'camera', 'sms', 'location'): see [PermState].
  final Map<String, PermState> permissions;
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
        permissions: {
          for (final e in ((m['permissions'] as Map?) ?? const {}).entries)
            e.key as String: switch (e.value) { 'granted' => PermState.granted, 'blocked' => PermState.blocked, _ => PermState.ask },
        },
        bluetooth: m['bluetooth'] as bool? ?? false,
        wifi: m['wifi'] as bool? ?? false,
        location: m['location'] as bool? ?? false,
        model: m['model'] as String? ?? 'phone',
        sdk: m['sdk'] as int? ?? 0,
      );
}

/// A permission group's state. [blocked]: refused for good, so Android won't prompt again; only Settings can fix it.
enum PermState { granted, ask, blocked }
