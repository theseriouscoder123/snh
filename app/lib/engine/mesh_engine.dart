import 'dart:convert';

import 'package:flutter/services.dart';

import 'jobs.dart';
import 'models.dart';

/// Dart side of the bridge to the native Kotlin mesh engine (see android/.../MainActivity.kt).
/// All mesh logic (scheduling, failure detection, migration) runs natively; Flutter only sends commands
/// and renders the state stream.
class MeshEngine {
  MeshEngine({MethodChannel? methods, EventChannel? events, EventChannel? jobEvents})
      : _methods = methods ?? const MethodChannel('dev.snh26.devicemesh/engine'),
        _events = events ?? const EventChannel('dev.snh26.devicemesh/state'),
        _jobEvents = jobEvents ?? const EventChannel('dev.snh26.devicemesh/jobs');

  final MethodChannel _methods;
  final EventChannel _events;
  final EventChannel _jobEvents;

  /// Live per-job events: start, every finished task (with who did it), done, error.
  late final Stream<JobEvent> jobs = _jobEvents
      .receiveBroadcastStream()
      .map((e) => JobEvent.fromMap(e as Map<Object?, Object?>))
      .where((e) => e != null)
      .cast<JobEvent>();

  /// Engine state, pushed by the native side twice a second.
  late final Stream<MeshState> states = _events
      .receiveBroadcastStream()
      .map((e) => last = MeshState.fromJson(jsonDecode(e as String) as Map<String, dynamic>));

  /// The latest state, so a screen opened between updates can draw at once instead of waiting half a second.
  MeshState? last;

  // ---- What the user has seen (the chat badge, and overlays that don't repeat what is on screen) ----

  /// Messages from other phones already seen in the chat screen.
  int chatSeen = 0;

  /// How many chat / speakers screens are open (normally 0 or 1).
  int chatOpen = 0;
  int speakersOpen = 0;

  /// Messages from other phones not seen yet. A new session's empty chat resets the count.
  int unreadChat(MeshState st) {
    final others = st.chat.where((c) => !c.mine).length;
    if (chatOpen > 0 || others < chatSeen) chatSeen = others;
    return others - chatSeen;
  }

  Future<DeviceStatus> status() async =>
      DeviceStatus.fromMap(await _methods.invokeMethod<Map<Object?, Object?>>('status') ?? const {});

  /// Asks for one permission group ('nearby' by default, or 'notifications', 'microphone', 'camera', 'sms',
  /// 'location'), so the prompt matches what the user tapped. The answer shows up in [status].
  Future<void> requestPermissions([String group = 'nearby']) => _methods.invokeMethod('requestPermissions', {'group': group});

  /// The app's page in Android settings (for a permission refused for good).
  Future<void> openAppSettings() => _methods.invokeMethod('openAppSettings');
  Future<void> openRadioSettings() => _methods.invokeMethod('openRadioSettings');

  // ---- Feature #10: Relay ----

  /// [what]: 'sms' or 'location'. The answer shows up in the state stream.
  Future<void> requestRelayPermission(String what) => _methods.invokeMethod('requestRelayPermissions', {'what': what});

  /// Allow (or stop) this phone sending texts for the group.
  Future<void> setRelaySender(bool on) => _methods.invokeMethod('setRelaySender', {'on': on});

  /// Posts a check-in ([kind] 'checkin') or an SOS ('sos'), texted to [to] by whichever phone has signal.
  Future<void> relayPost({required String kind, required String to, String text = '', bool withLocation = true}) =>
      _methods.invokeMethod('relayPost', {'kind': kind, 'to': to, 'text': text, 'withLocation': withLocation});

  // ---- Media jobs (photo shrink, transcription, video shrink) ----

  Future<void> shrinkJob(List<String> paths, {required int maxSide, required int quality, required bool blurFaces, required bool thisPhoneOnly}) =>
      _methods.invokeMethod('shrinkJob',
          {'paths': paths, 'maxSide': maxSide, 'quality': quality, 'blurFaces': blurFaces, 'thisPhoneOnly': thisPhoneOnly});
  Future<void> transcribeJob(String path, {required String lang, required bool thisPhoneOnly}) =>
      _methods.invokeMethod('transcribeJob', {'path': path, 'lang': lang, 'thisPhoneOnly': thisPhoneOnly});
  Future<void> videoShrinkJob(String path, {required double quality, required bool thisPhoneOnly}) =>
      _methods.invokeMethod('videoShrinkJob', {'path': path, 'quality': quality, 'thisPhoneOnly': thisPhoneOnly});

  /// A finished photo or video into the phone's gallery. Null when saved, else the reason.
  Future<String?> saveMedia(String path) => _methods.invokeMethod<String>('saveMedia', {'path': path});

  /// Plays a voice message on this phone; returns its length in ms (null if it can't be played).
  Future<int?> playAudio(String path) => _methods.invokeMethod<int>('playAudio', {'path': path});
  Future<void> stopAudio() => _methods.invokeMethod('stopAudio');

  /// Microphone recording (voice messages, recordings to transcribe). Start returns null or the reason it couldn't.
  Future<String?> recordStart(String name) => _methods.invokeMethod<String>('recordStart', {'name': name});

  /// The recorded file and its length, or null if it was too short.
  Future<({String path, int ms})?> recordStop() async {
    final m = await _methods.invokeMapMethod<String, Object?>('recordStop');
    if (m == null) return null;
    return (path: m['path'] as String, ms: (m['ms'] as num).toInt());
  }

  /// Sends one test SMS from THIS phone's SIM to [to] (no mesh). Null when the radio says sent, else the reason.
  Future<String?> relayTest(String to) => _methods.invokeMethod<String>('relayTest', {'to': to});

  /// Simulator: give a simulated phone signal or take it away.
  Future<void> simSignal(String name, bool on) => _methods.invokeMethod('simSignal', {'name': name, 'on': on});

  Future<void> start({
    required MeshRole role,
    required String name,
    required String pairingCode,
    required int rounds,
    bool requireApproval = true,
    bool simulated = false,
    bool nonDisruptive = false,
    bool extendedRange = false,
  }) =>
      _methods.invokeMethod('start', {
        'role': role.name.toUpperCase(),
        'name': name,
        'pairingCode': pairingCode,
        'rounds': rounds,
        'requireApproval': requireApproval,
        'simulated': simulated,
        'nonDisruptive': nonDisruptive,
        'extendedRange': extendedRange,
      });

  /// Multi-hop group chat: a message to everyone in the group, including phones reachable only through others.
  Future<void> sendChat(String text) => _methods.invokeMethod('sendChat', {'text': text});

  /// Shares a file (up to 8 MB) with the whole group. Returns null when sent, otherwise why not.
  Future<String?> sendFile(String path, {required String name, required String mime}) =>
      _methods.invokeMethod<String>('sendFile', {'path': path, 'name': name, 'mime': mime});

  /// Synced speakers (coordinator): share a track with every phone; null [path] = the built-in metronome.
  /// Returns null when shared, otherwise why not.
  Future<String?> speakerLoad({String? path, String? name}) =>
      _methods.invokeMethod<String>('speakerLoad', {'path': path, 'name': name});

  /// Starts every phone together (a moment shortly ahead on the group clock). Null when started, otherwise why not.
  Future<String?> speakerPlay() => _methods.invokeMethod<String>('speakerPlay');

  Future<void> speakerStop() => _methods.invokeMethod('speakerStop');

  /// Coordinator player controls. Resume plays on from [fromMs]; seek while paused only moves where resume starts.
  Future<String?> speakerResume(int fromMs) => _methods.invokeMethod<String>('speakerResume', {'fromMs': fromMs});
  Future<String?> speakerPause() => _methods.invokeMethod<String>('speakerPause');
  Future<String?> speakerSeek(int toMs) => _methods.invokeMethod<String>('speakerSeek', {'toMs': toMs});
  Future<String?> speakerRepeat(bool on) => _methods.invokeMethod<String>('speakerRepeat', {'on': on});

  /// This phone only: silent but still in step.
  Future<void> speakerMute(bool on) => _methods.invokeMethod('speakerMute', {'on': on});

  /// The system audio picker; the chosen file is copied into the app. Null when nothing was picked.
  Future<({String path, String name})?> pickAudio() async {
    final m = await _methods.invokeMapMethod<String, Object?>('pickAudio');
    if (m == null) return null;
    return (path: m['path'] as String, name: m['name'] as String? ?? 'track');
  }

  Future<void> stop() => _methods.invokeMethod('stop');

  /// Coordinator: end the session for every phone (nobody takes over), then stop here.
  Future<void> closeMesh() => _methods.invokeMethod('closeMesh');

  /// Coordinator: turn join approval on or off mid-session (off also admits the phones waiting now).
  Future<void> setRequireApproval(bool on) => _methods.invokeMethod('setRequireApproval', {'on': on});

  /// Feature #5's "Document scanner" plugin: scan the photos at [paths] across the phones that have the plugin (one
  /// page: split into strips; several: one page per task). [thisPhoneOnly]: the same scan on this phone alone, the
  /// baseline to compare with.
  /// [searchable]: then text recognition on every page (shared out page by page) and one searchable PDF.
  Future<void> docScanJob(List<String> paths, {bool thisPhoneOnly = false, bool searchable = false}) =>
      _methods.invokeMethod('docScanJob', {'paths': paths, 'thisPhoneOnly': thisPhoneOnly, 'searchable': searchable});

  /// Opens a file (the searchable PDF) in another app, or shares it; copied to Downloads/PhoneNix first.
  /// Returns null when done, otherwise the reason.
  Future<String?> openFile(String path, String mime) => _methods.invokeMethod<String>('openFile', {'path': path, 'mime': mime});
  Future<String?> shareFile(String path, String mime, {String title = 'Send'}) =>
      _methods.invokeMethod<String>('shareFile', {'path': path, 'mime': mime, 'title': title});

  /// Copies a finished scan to Pictures/PhoneNix. Returns null when saved, otherwise the reason.
  Future<String?> saveScan(String path) => _methods.invokeMethod<String>('saveScan', {'path': path});

  /// Coordinator: let a waiting phone in, or turn it away.
  Future<void> approve(String id) => _methods.invokeMethod('approve', {'id': id});
  Future<void> deny(String id) => _methods.invokeMethod('deny', {'id': id});

  /// Feature #9: remove a phone from the mesh for this session (it can't rejoin, even after a failover).
  Future<void> ban(String id) => _methods.invokeMethod('ban', {'id': id});

  /// Feature #9: this phone's trust settings (applied at the next heartbeat, kept across sessions).
  Future<void> setTrust(TrustSettings t) => _methods.invokeMethod('setTrust', t.toMap());

  /// Simulator mode: switch a simulated phone off (like airplane mode) or back on.
  Future<void> simKill(String name) => _methods.invokeMethod('simKill', {'name': name});
  Future<void> simRevive(String name) => _methods.invokeMethod('simRevive', {'name': name});

  /// Finished jobs this session (for the "Recent jobs" list). Starts listening as soon as the engine exists.
  late final JobHistory history = JobHistory(jobs);

  /// Feature #8: every task of the latest job of each kind (timing + why this phone), for the live task chart.
  late final TaskLog tasks = TaskLog(jobs);
  Future<void> meshJob() => _methods.invokeMethod('meshJob');
  Future<void> localJob() => _methods.invokeMethod('localJob');
  Future<void> rttTest() => _methods.invokeMethod('rttTest');

  /// Feature #5 spike: one fractal tile via Kotlin, the Chicory WebAssembly interpreter and the WebView (this phone).
  Future<void> wasmBenchmark() => _methods.invokeMethod('wasmBenchmark');
  Future<void> throughputTest() => _methods.invokeMethod('throughputTest');
  Future<void> soakTest({int minutes = 10}) => _methods.invokeMethod('soakTest', {'minutes': minutes});

  /// Use case A.
  /// [kind]: 'mandelbrot' (built in) or a fractal plugin's kind, e.g. 'plugin.julia' (feature #5).
  Future<void> fractalJob(
          {int width = 600, int height = 600, int tilesX = 8, int tilesY = 8, int maxIter = 1500, String kind = 'mandelbrot'}) =>
      _methods.invokeMethod('fractalJob',
          {'width': width, 'height': height, 'tilesX': tilesX, 'tilesY': tilesY, 'maxIter': maxIter, 'kind': kind});

  /// Feature #5: answer a plugin offer (accepting also trusts its publisher), remove or share an installed plugin.
  Future<void> acceptPlugin(int offerId) => _methods.invokeMethod('acceptPlugin', {'offerId': offerId});
  Future<void> declinePlugin(int offerId) => _methods.invokeMethod('declinePlugin', {'offerId': offerId});
  Future<void> removePlugin(String id) => _methods.invokeMethod('removePlugin', {'id': id});
  Future<void> sharePlugin(String id) => _methods.invokeMethod('sharePlugin', {'id': id});

  /// Sign a catalog plugin with this phone's key, install it here and share it. [tamper]: security demo, a copy
  /// changed after signing is shared instead.
  Future<void> publishPlugin(String id, {bool tamper = false}) =>
      _methods.invokeMethod('publishPlugin', {'id': id, 'tamper': tamper});

  /// Use case B. Each request: {'type': 'weather', 'latitude', 'longitude', 'place'} or {'type': 'internet_check'}.
  Future<void> gatewayJob(List<Map<String, Object>> requests) =>
      _methods.invokeMethod('gatewayJob', {'requests': requests});

  /// Use case E. Absolute file paths of the photos to analyse.
  /// Opens Android's share sheet with [text] (the user picks the app; nothing is sent without their tap).
  /// Saves a text file into Downloads/PhoneNix. Returns null when saved, otherwise the reason.
  Future<String?> saveTextFile(String name, String mime, String text) =>
      _methods.invokeMethod<String>('saveTextFile', {'name': name, 'mime': mime, 'text': text});

  Future<void> shareText(String text, {String title = 'Send'}) =>
      _methods.invokeMethod('shareText', {'text': text, 'title': title});

  Future<void> photoJob(List<String> paths, {bool blurFaces = true}) =>
      _methods.invokeMethod('photoJob', {'paths': paths, 'blurFaces': blurFaces});

  /// Live interpreter. [direction] is 'HI_EN' or 'EN_HI'. Each stage can be pinned to a phone.
  /// [pins]: the phone for each of the 4 stages (listen, speech-to-text, translate, speak); null = any capable phone.
  Future<void> startInterpreter({required String direction, required List<String?> pins}) =>
      _methods.invokeMethod('startInterpreter', {'direction': direction, 'pins': pins});
  Future<void> stopInterpreter() => _methods.invokeMethod('stopInterpreter');

  /// Runs one SYNTHETIC sentence (text-to-speech on the mic phone) through the whole pipeline.
  Future<void> interpreterSelfTest({required String direction, required List<String?> pins}) =>
      _methods.invokeMethod('interpreterSelfTest', {'direction': direction, 'pins': pins});

  /// Sensing mesh: every phone reads its noise level, light, motion and battery for [durationMs].
  Future<void> roomSnapshot({int durationMs = 2000}) => _methods.invokeMethod('roomSnapshot', {'durationMs': durationMs});

  /// A photo from [phone]'s camera, or (phone == null) from every camera phone at the same moment, [leadMs] from now.
  Future<void> capturePhotos({String? phone, required int leadMs}) =>
      _methods.invokeMethod('capturePhotos', {'phone': phone, 'leadMs': leadMs});

  /// Downloads this phone's offline translation models (Hindi + English, ~30 MB each).
  Future<void> downloadTranslation() => _methods.invokeMethod('downloadTranslation');
}
