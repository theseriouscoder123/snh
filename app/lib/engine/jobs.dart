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
        );
      case 'done':
        return JobDone(jobId, m['kind'] as String, m['ms'] as int, {
          for (final e in ((m['byPhone'] as Map?) ?? const {}).entries) e.key as String: e.value as int,
        });
      case 'error':
        return JobFailed(jobId, m['message'] as String? ?? 'unknown error');
      case 'utterance':
        return UtteranceStage.fromMap(jobId, m);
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

class TaskDone extends JobEvent {
  const TaskDone(super.jobId, this.taskId, this.phone,
      {this.x, this.y, this.w, this.h, this.pixels, this.result});
  final int taskId;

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
  });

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
    );
  }
}

class JobFailed extends JobEvent {
  const JobFailed(super.jobId, this.message);
  final String message;
}

/// A stable colour per phone, so "who did what" reads the same on every screen. Colours are handed out in the order
/// phones are first seen (a name hash gave two of the first phones the same colour), so up to 8 phones never clash.
Color phoneColor(String phone) => _phoneColors.putIfAbsent(phone, () => _palette8[_phoneColors.length % _palette8.length]);

const _palette8 = [
  Color(0xFF26A69A), Color(0xFFFF7043), Color(0xFF7E57C2), Color(0xFFFFCA28),
  Color(0xFF42A5F5), Color(0xFFEC407A), Color(0xFF9CCC65), Color(0xFF8D6E63),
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
        if (_records.length > 10) _records.removeAt(0);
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
        return; // too frequent to matter here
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
      'label' => 'Photo analysis',
      'interpreter' => 'Live interpreter',
      _ => 'Hash job',
    };
