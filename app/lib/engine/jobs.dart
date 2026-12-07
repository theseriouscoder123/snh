import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter/material.dart';

/// Per-job events streamed from the native engine (EventChannel "dev.snh26.devicemesh/jobs").
sealed class JobEvent {
  const JobEvent(this.jobId);

  final String jobId;

  static JobEvent? fromMap(Map<Object?, Object?> m) {
    final jobId = m['jobId'] as String? ?? '';
    switch (m['type']) {
      case 'start':
        return JobStarted(jobId, m['kind'] as String, m['total'] as int,
            width: m['width'] as int?, height: m['height'] as int?);
      case 'task':
        return TaskDone(
          jobId,
          m['taskId'] as int,
          m['phone'] as String,
          x: m['x'] as int?,
          y: m['y'] as int?,
          w: m['w'] as int?,
          h: m['h'] as int?,
          pixels: m['pixels'] as Uint8List?,
          result: m['result'] as String?,
          span: TaskSpan.fromMap(m, m['phone'] as String, m['taskId'] as int),
          triage: PhotoTriage.fromMap(m),
        );
      case 'done':
        return JobDone(jobId, m['kind'] as String, m['ms'] as int, {
          for (final e in ((m['byPhone'] as Map?) ?? const {}).entries) e.key as String: e.value as int,
        });
      case 'error':
        return JobFailed(jobId, m['message'] as String? ?? 'unknown error');
      case 'media':
        return MediaEvent(jobId, m['stage'] as String? ?? '', m['kind'] as String? ?? '', {
          for (final e in m.entries) e.key as String: e.value,
        });
      case 'utterance':
        return UtteranceStage.fromMap(jobId, m);
      case 'sensing':
        return SensingResult.fromMap(jobId, m);
      case 'prepared':
        return PhotosPrepared(jobId, m['blurred'] as bool? ?? false, [
          for (final p in ((m['photos'] as List?) ?? const []).cast<Map>()) (p['path'] as String, p['faces'] as int? ?? 0),
        ]);
      case 'triage':
        return TriageReport(jobId, m['report'] as String? ?? '');
      case 'docscan_prepared':
        return DocScanPrepared(
          jobId,
          splitIntoStrips: m['mode'] == 'strips',
          thisPhoneOnly: m['thisPhoneOnly'] as bool? ?? false,
          pages: [
            for (final p in ((m['pages'] as List?) ?? const []).cast<Map>())
              (preview: p['preview'] as String, width: p['width'] as int, height: p['height'] as int),
          ],
        );
      case 'docscan':
        return DocScanFinished(
          jobId,
          paths: [for (final p in (m['paths'] as List? ?? const [])) p as String],
          kb: (m['kb'] as num?)?.toInt() ?? 0,
          ms: (m['ms'] as num?)?.toInt() ?? 0,
          thisPhoneOnly: m['thisPhoneOnly'] as bool? ?? false,
          phones: (m['phones'] as num?)?.toInt() ?? 1,
          searchable: m['searchable'] as bool? ?? false,
        );
      case 'docpdf':
        return DocPdfReady(
          jobId,
          pdf: m['pdf'] as String,
          txt: m['txt'] as String,
          pages: (m['pages'] as num?)?.toInt() ?? 0,
          words: (m['words'] as num?)?.toInt() ?? 0,
          failed: (m['failed'] as num?)?.toInt() ?? 0,
          ocrMs: (m['ocrMs'] as num?)?.toInt() ?? 0,
          totalMs: (m['totalMs'] as num?)?.toInt() ?? 0,
          kb: (m['kb'] as num?)?.toInt() ?? 0,
          thisPhoneOnly: m['thisPhoneOnly'] as bool? ?? false,
          phones: (m['phones'] as num?)?.toInt() ?? 1,
          preview: m['preview'] as String? ?? '',
        );
    }
    return null;
  }
}

class JobStarted extends JobEvent {
  const JobStarted(super.jobId, this.kind, this.total, {this.width, this.height});
  final String kind;
  final int total;
  final int? width;
  final int? height;
}

/// Feature #8: why the scheduler gave a task to its phone. Built by the coordinator at the moment it decided.
class TaskWhy {
  const TaskWhy(this.reason, this.options);

  /// The rule that decided it, e.g. "Earliest estimated finish: ~340 ms".
  final String reason;

  /// Every phone that was online, chosen one first.
  final List<WhyOption> options;

  static TaskWhy? fromMap(Object? o) {
    if (o is! Map) return null;
    return TaskWhy(o['reason'] as String? ?? '', [
      for (final x in (o['options'] as List? ?? const []))
        if (x is Map)
          WhyOption(x['phone'] as String? ?? '?', (x['estMs'] as num?)?.toInt(), x['note'] as String? ?? '',
              chosen: x['chosen'] as bool? ?? false),
    ]);
  }
}

class WhyOption {
  const WhyOption(this.phone, this.estMs, this.note, {this.chosen = false});
  final String phone;

  /// Estimated finish on that phone (null = it couldn't take the task; [note] says why).
  final int? estMs;
  final String note;
  final bool chosen;
}

/// Feature #8: one task on the live task chart.
class TaskSpan {
  const TaskSpan({
    required this.phone,
    required this.task,
    required this.stage,
    required this.kind,
    required this.endMs,
    required this.computeMs,
    this.startMs,
    this.why,
  });

  final String phone;
  final int task;
  final int stage;
  final String kind;

  /// Sent / result arrived, ms since the job started. startMs null: arrived without being sent (handed over).
  final int? startMs;
  final int endMs;

  /// Measured on the phone that ran it; the rest of the bar is waiting in its queue plus the radio.
  final int computeMs;
  final TaskWhy? why;

  static TaskSpan? fromMap(Map<Object?, Object?> m, String phone, int task) {
    final end = (m['endMs'] as num?)?.toInt();
    if (end == null) return null;
    return TaskSpan(
      phone: phone,
      task: task,
      stage: m['stage'] as int? ?? 0,
      kind: m['kind'] as String? ?? '',
      startMs: (m['startMs'] as num?)?.toInt(),
      endMs: end,
      computeMs: (m['computeMs'] as num?)?.toInt() ?? 0,
      why: TaskWhy.fromMap(m['why']),
    );
  }
}

class TaskDone extends JobEvent {
  const TaskDone(super.jobId, this.taskId, this.phone,
      {this.x, this.y, this.w, this.h, this.pixels, this.result, this.span, this.triage});
  final int taskId;

  /// Photo jobs only (feature #4): the triage priority the engine gave this photo.
  final PhotoTriage? triage;

  /// Timing and "why this phone" (feature #8); null from engines that don't send it.
  final TaskSpan? span;

  /// Name of the phone that produced this result.
  final String phone;

  // Fractal tiles only:
  final int? x, y, w, h;
  final Uint8List? pixels;

  /// JSON for gateway / photo results.
  final String? result;
}

class JobDone extends JobEvent {
  const JobDone(super.jobId, this.kind, this.ms, this.byPhone);
  final String kind;
  final int ms;
  final Map<String, int> byPhone;
}

/// One interpreter stage finished for one sentence (0 listen, 1 speech-to-text, 2 translate, 3 speak).
class UtteranceStage extends JobEvent {
  const UtteranceStage(
    super.jobId, {
    required this.sentence,
    required this.stage,
    required this.phone,
    required this.heard,
    required this.translated,
    required this.from,
    required this.to,
    required this.stageMs,
    this.error,
    this.synthetic = false,
    this.empty = false,
    this.span,
  });

  /// Timing and "why this phone" (feature #8).
  final TaskSpan? span;

  final int sentence;
  final int stage;
  final String phone;
  final String heard;
  final String translated;
  final String from;
  final String to;

  /// Time this stage took on its phone (audio length for the listen stage).
  final int stageMs;
  final String? error;

  /// The "audio" was a synthesized test phrase, not a person.
  final bool synthetic;

  /// Nothing was understood (silence/noise); nothing will be spoken.
  final bool empty;

  factory UtteranceStage.fromMap(String jobId, Map<Object?, Object?> m) {
    final stage = m['stage'] as int? ?? 0;
    int ms(String k) => (m[k] as num?)?.toInt() ?? 0;
    return UtteranceStage(
      jobId,
      sentence: m['sentence'] as int? ?? 0,
      stage: stage,
      phone: m['phone'] as String? ?? '?',
      heard: m['heard'] as String? ?? '',
      translated: m['translated'] as String? ?? '',
      from: m['from'] as String? ?? '',
      to: m['to'] as String? ?? '',
      stageMs: switch (stage) { 0 => ms('audioMs'), 1 => ms('sttMs'), 2 => ms('translateMs'), _ => ms('speakMs') },
      error: m['error'] as String?,
      synthetic: m['synthetic'] as bool? ?? false,
      empty: m['empty'] as bool? ?? false,
      span: TaskSpan.fromMap(m, m['phone'] as String? ?? '?', m['sentence'] as int? ?? 0),
    );
  }
}

/// One phone's room-snapshot reading (feature #6). Null fields: no such sensor/permission on that phone.
class PhoneReading {
  const PhoneReading(this.phone,
      {this.missing = false, this.noiseDbfs, this.lux, this.motion, this.battery, this.charging, this.error});
  final String phone;
  final bool missing; // the phone left before answering
  final double? noiseDbfs, lux, motion;
  final int? battery;
  final bool? charging;
  final String? error;
}

/// One photo from a phone's camera (remote camera / synced capture).
class PhotoShot {
  const PhotoShot(this.phone,
      {this.missing = false, this.path, this.width, this.height, this.openMs, this.lateMs, this.rttMs, this.delayMs, this.error});
  final String phone;
  final bool missing;
  final String? path; // JPEG on this phone
  final int? width, height, openMs, lateMs, rttMs, delayMs;
  final String? error;
}

/// Feature #6 results. [mode]: 'snapshot' (readings), 'remote' (one photo) or 'synced' (every camera at once).
class SensingResult extends JobEvent {
  const SensingResult(super.jobId, this.mode, this.ms, {this.summary = const [], this.readings = const [], this.photos = const []});
  final String mode;
  final int ms;
  final List<String> summary;
  final List<PhoneReading> readings;
  final List<PhotoShot> photos;

  factory SensingResult.fromMap(String jobId, Map<Object?, Object?> m) {
    double? d(Map p, String k) => (p[k] as num?)?.toDouble();
    return SensingResult(
      jobId,
      m['mode'] as String? ?? 'snapshot',
      m['ms'] as int? ?? 0,
      summary: [for (final s in (m['summary'] as List?) ?? const []) s as String],
      readings: [
        for (final p in ((m['phones'] as List?) ?? const []).cast<Map>())
          PhoneReading(p['phone'] as String,
              missing: p['missing'] as bool? ?? false,
              noiseDbfs: d(p, 'noiseDbfs'),
              lux: d(p, 'lux'),
              motion: d(p, 'motion'),
              battery: p['battery'] as int?,
              charging: p['charging'] as bool?,
              error: p['error'] as String?),
      ],
      photos: [
        for (final p in ((m['photos'] as List?) ?? const []).cast<Map>())
          PhotoShot(p['phone'] as String,
              missing: p['missing'] as bool? ?? false,
              path: p['path'] as String?,
              width: p['width'] as int?,
              height: p['height'] as int?,
              openMs: p['openMs'] as int?,
              lateMs: p['lateMs'] as int?,
              rttMs: p['rttMs'] as int?,
              delayMs: p['delayMs'] as int?,
              error: p['error'] as String?),
      ],
    );
  }
}

/// Photo shrink, transcription and video shrink: "preparing" (decoding / cutting on this phone) and "done" with the
/// result (paths, sizes, times). [data] is the event as sent by the engine.
class MediaEvent extends JobEvent {
  MediaEvent(super.jobId, this.stage, this.kind, this.data);
  final String stage;
  final String kind;
  final Map<String, Object?> data;

  int intOf(String k) => (data[k] as num?)?.toInt() ?? 0;
  String? str(String k) => data[k] as String?;
  bool get thisPhoneOnly => data['thisPhoneOnly'] as bool? ?? false;
}

class JobFailed extends JobEvent {
  const JobFailed(super.jobId, this.message);
  final String message;
}

/// A stable colour per phone, so "who did what" reads the same on every screen. Colours are handed out in the order
/// phones are first seen (a name hash gave two of the first phones the same colour), so up to 8 phones never clash.
Color phoneColor(String phone) => _phoneColors.putIfAbsent(phone, () => _palette8[_phoneColors.length % _palette8.length]);

/// The phone colours, in hand-out order (illustrations use them so they match the live screens).
const List<Color> phonePalette = _palette8;

/// Distinct hues, none close to the orange action colour (so "a phone" never looks like "a button"). Phone colours
/// always come with the phone's name, so nobody has to tell colours apart.
/// Mid-tone on purpose: each is at least 3:1 against both the light surfaces and the graphite cards (WCAG non-text
/// contrast), and dark text on any of them is at least 4.5:1.
const _palette8 = [
  Color(0xFF3A8FE8), Color(0xFF1A9758), Color(0xFFD9559F), Color(0xFFA87A00),
  Color(0xFF8F6FF2), Color(0xFF139C96), Color(0xFF6E8F1F), Color(0xFF6F7FA8),
];
final Map<String, Color> _phoneColors = {};

/// Fractal pixels: 0 = inside the set (black), 1..255 = log-scaled escape band (see Mandelbrot.bandTable).
/// Returns RGBA bytes.
Uint8List fractalRgba(Uint8List pixels) {
  final out = Uint8List(pixels.length * 4);
  for (var i = 0; i < pixels.length; i++) {
    final c = fractalPalette[pixels[i]];
    out[i * 4] = (c >> 16) & 0xff;
    out[i * 4 + 1] = (c >> 8) & 0xff;
    out[i * 4 + 2] = c & 0xff;
    out[i * 4 + 3] = 0xff;
  }
  return out;
}

/// One smooth gradient (night blue -> teal -> gold -> near white) across the bands, so neighbouring bands get
/// neighbouring colours. Band 0 (inside the set) is black.
final List<int> fractalPalette = List<int>.generate(256, (i) {
  if (i == 0) return 0x000000;
  const stops = [Color(0xFF050A30), Color(0xFF0B3C5D), Color(0xFF1FA59A), Color(0xFFF2C14E), Color(0xFFFFF4E0)];
  final t = (i - 1) / 254 * (stops.length - 1);
  final k = t.floor().clamp(0, stops.length - 2);
  final c = Color.lerp(stops[k], stops[k + 1], t - k)!;
  return c.toARGB32() & 0xffffff;
});

/// Parsed Open-Meteo "current" block (or a connectivity check), for display.
class GatewayOutcome {
  const GatewayOutcome({required this.ok, this.status = 0, this.ms = 0, this.error, this.temperatureC, this.windKmh, this.humidity});

  final bool ok;
  final int status;
  final int ms;
  final String? error;
  final double? temperatureC;
  final double? windKmh;
  final int? humidity;

  factory GatewayOutcome.fromJson(String json) {
    final r = jsonDecode(json) as Map<String, dynamic>;
    double? temp, wind;
    int? hum;
    final body = r['body'] as String? ?? '';
    if (body.startsWith('{')) {
      final current = (jsonDecode(body) as Map<String, dynamic>)['current'] as Map<String, dynamic>?;
      temp = (current?['temperature_2m'] as num?)?.toDouble();
      wind = (current?['wind_speed_10m'] as num?)?.toDouble();
      hum = (current?['relative_humidity_2m'] as num?)?.toInt();
    }
    return GatewayOutcome(
      ok: r['ok'] as bool? ?? false,
      status: r['status'] as int? ?? 0,
      ms: r['ms'] as int? ?? 0,
      error: r['error'] as String?,
      temperatureC: temp,
      windKmh: wind,
      humidity: hum,
    );
  }
}

/// Feature #4: photos as they left this phone (downscaled, faces pixelated when [blurred]), with faces found in each.
class PhotosPrepared extends JobEvent {
  const PhotosPrepared(super.jobId, this.blurred, this.photos);
  final bool blurred;
  final List<(String path, int faces)> photos;
}

/// Document scanner (feature #5's flagship plugin): the photos as the phones will see them (upright, grey, scaled),
/// sent before the job starts so the screen can show the pages while the results come back.
class DocScanPrepared extends JobEvent {
  const DocScanPrepared(super.jobId, {required this.pages, required this.splitIntoStrips, required this.thisPhoneOnly});
  final List<({String preview, int width, int height})> pages;

  /// One page cut into strips (task n = strip n); otherwise one whole page per task (task n = page n).
  final bool splitIntoStrips;

  /// The baseline run: every task on this phone, one after another, no radio.
  final bool thisPhoneOnly;
}

/// Document scanner: the finished black-and-white pages as PNGs in the app's cache.
class DocScanFinished extends JobEvent {
  const DocScanFinished(super.jobId,
      {required this.paths,
      required this.kb,
      required this.ms,
      required this.thisPhoneOnly,
      required this.phones,
      this.searchable = false});
  final List<String> paths;
  final int kb;
  final int ms;
  final bool thisPhoneOnly;

  /// Phones that had the plugin when the job started (1 for a this-phone-only run).
  final int phones;

  /// Text recognition follows (step two), ending in a [DocPdfReady].
  final bool searchable;
}

/// Document scanner step two: text read on every page (shared out page by page), one searchable PDF and a .txt.
class DocPdfReady extends JobEvent {
  const DocPdfReady(super.jobId,
      {required this.pdf,
      required this.txt,
      required this.pages,
      required this.words,
      required this.failed,
      required this.ocrMs,
      required this.totalMs,
      required this.kb,
      required this.thisPhoneOnly,
      required this.phones,
      required this.preview});
  final String pdf;
  final String txt;
  final int pages;
  final int words;

  /// Pages where recognition failed (they are in the PDF as images only).
  final int failed;

  /// Text recognition only; [totalMs] = scan + recognition + writing the PDF (the whole wait).
  final int ocrMs;
  final int totalMs;
  final int kb;
  final bool thisPhoneOnly;
  final int phones;

  /// The start of the recognised text.
  final String preview;
}

/// Grey pixels (one byte each) as RGBA, for decodeImageFromPixels.
Uint8List grayRgba(Uint8List gray) {
  final out = Uint8List(gray.length * 4);
  for (var i = 0; i < gray.length; i++) {
    final v = gray[i];
    out[i * 4] = v;
    out[i * 4 + 1] = v;
    out[i * 4 + 2] = v;
    out[i * 4 + 3] = 255;
  }
  return out;
}

/// Feature #4: the plain-text triage report for the whole batch, ready to send.
class TriageReport extends JobEvent {
  const TriageReport(super.jobId, this.report);
  final String report;
}

enum TriagePriority { urgent, high, normal }

/// One photo's triage result. The rules live in the engine (mesh-core Triage); this only carries the answer.
class PhotoTriage {
  const PhotoTriage(this.priority, this.reasons);
  final TriagePriority priority;
  final List<String> reasons;

  static PhotoTriage? fromMap(Map<Object?, Object?> m) {
    final p = m['priority'] as String?;
    if (p == null) return null;
    return PhotoTriage(
      switch (p) { 'URGENT' => TriagePriority.urgent, 'HIGH' => TriagePriority.high, _ => TriagePriority.normal },
      [for (final r in (m['reasons'] as List? ?? const [])) r as String],
    );
  }
}

/// One analysed photo.
class PhotoOutcome {
  const PhotoOutcome({required this.labels, required this.text, required this.ms, this.error});

  final List<(String, double)> labels;
  final String text;
  final int ms;
  final String? error;

  factory PhotoOutcome.fromJson(String json) {
    final r = jsonDecode(json) as Map<String, dynamic>;
    return PhotoOutcome(
      labels: [
        for (final l in (r['labels'] as List? ?? const []))
          ((l as Map)['text'] as String, (l['confidence'] as num).toDouble()),
      ],
      text: r['text'] as String? ?? '',
      ms: r['ms'] as int? ?? 0,
      error: r['error'] as String?,
    );
  }

  bool matches(String query) {
    final q = query.trim().toLowerCase();
    if (q.isEmpty) return true;
    return labels.any((l) => l.$1.toLowerCase().contains(q)) || text.toLowerCase().contains(q);
  }
}

/// A finished (or failed) job, for the session's "Recent jobs" list.
class JobRecord {
  JobRecord(this.jobId, this.kind, this.total);

  final String jobId;
  final String kind;
  final int total;
  int? ms;
  Map<String, int> byPhone = const {};
  String? error;
}

/// Remembers the last jobs from the event stream. Kept in Dart (UI concern), not in the engine.
class JobHistory extends ChangeNotifier {
  JobHistory(Stream<JobEvent> events) {
    events.listen(_on);
  }

  final List<JobRecord> _records = [];
  List<JobRecord> get records => List.unmodifiable(_records.reversed);

  void _on(JobEvent e) {
    switch (e) {
      case JobStarted():
        _records.add(JobRecord(e.jobId, e.kind, e.total));
        if (_records.length > 30) _records.removeAt(0); // enough for the activity export
      case JobDone():
        final r = _find(e.jobId);
        if (r == null) return;
        r
          ..ms = e.ms
          ..byPhone = e.byPhone;
      case JobFailed():
        _find(e.jobId)?.error = e.message;
      case TaskDone():
      case UtteranceStage():
      case SensingResult():
      case PhotosPrepared():
      case TriageReport():
      case DocScanPrepared():
      case DocScanFinished():
      case DocPdfReady():
      case MediaEvent():
        return; // too frequent / shown on their own screens
    }
    notifyListeners();
  }

  JobRecord? _find(String id) {
    for (final r in _records) {
      if (r.jobId == id) return r;
    }
    return null;
  }
}

/// Human name of a task kind.
String kindLabel(String kind) => switch (kind) {
      'mandelbrot' => 'Mesh fractal',
      'fetch' => 'Shared internet',
      'label' => 'Photo triage',
      'ocr' => 'Text recognition',
      'interpreter' => 'Live interpreter',
      'hash' => 'Benchmark',
      _ when kind.startsWith('plugin.') => 'Plugin: ${kind.substring(7)}',
      _ => kind,
    };

/// Feature #8: the tasks of the latest job of each kind, with timing and "why this phone", for the live task chart.
/// Lives on the engine and listens from the start, so a chart built mid-job (or rebuilt) still has every task.
class TaskLog extends ChangeNotifier {
  TaskLog(Stream<JobEvent> jobs) {
    jobs.listen(_onEvent);
  }

  final Map<String, TaskLogJob> _byKind = {};
  final Map<String, TaskLogJob> _byId = {};

  /// The most recently started job of any of [kinds].
  TaskLogJob? latest(Set<String> kinds) {
    TaskLogJob? best;
    for (final k in kinds) {
      final j = _byKind[k];
      if (j != null && (best == null || j.seq > best.seq)) best = j;
    }
    return best;
  }

  int _seq = 0;

  void _onEvent(JobEvent e) {
    switch (e) {
      case JobStarted():
        final j = TaskLogJob(e.jobId, e.kind, ++_seq)..total = e.total;
        _byId.remove(_byKind[e.kind]?.jobId);
        _byKind[e.kind] = j;
        _byId[e.jobId] = j;
      case TaskDone(span: final s?):
        _byId[e.jobId]?.spans.add(s);
      case UtteranceStage(span: final s?):
        _byId[e.jobId]?.spans.add(s);
      case JobDone():
        _byId[e.jobId]
          ?..running = false
          ..ms = e.ms;
      case JobFailed():
        _byId[e.jobId]?.running = false;
      default:
        return;
    }
    notifyListeners();
  }
}

class TaskLogJob {
  TaskLogJob(this.jobId, this.kind, this.seq);
  final String jobId;
  final String kind;
  final int seq;
  final List<TaskSpan> spans = [];
  bool running = true;

  /// Tasks in the job, and how long it took once done (null while running or if it failed).
  int total = 0;
  int? ms;

  /// Finished tasks per phone (a re-run task counts once, for the phone whose result arrived first).
  Map<String, int> get byPhone {
    final seen = <int>{};
    final m = <String, int>{};
    for (final s in spans) {
      if (!seen.add(s.task)) continue;
      m[s.phone] = (m[s.phone] ?? 0) + 1;
    }
    return m;
  }
}
