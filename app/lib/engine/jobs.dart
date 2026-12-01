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

class JobFailed extends JobEvent {
  const JobFailed(super.jobId, this.message);
  final String message;
}

/// A stable colour per phone, so "who did what" reads the same on every screen.
Color phoneColor(String phone) {
  const palette = [
    Color(0xFF26A69A), Color(0xFFFF7043), Color(0xFF7E57C2), Color(0xFFFFCA28),
    Color(0xFF42A5F5), Color(0xFFEC407A), Color(0xFF9CCC65), Color(0xFF8D6E63),
  ];
  var h = 0;
  for (final c in phone.codeUnits) {
    h = (h * 31 + c) & 0x7fffffff;
  }
  return palette[h % palette.length];
}

/// Fractal pixels: 0 = inside the set (black), otherwise a cyclic colour band. Returns RGBA bytes.
Uint8List fractalRgba(Uint8List pixels) {
  final out = Uint8List(pixels.length * 4);
  for (var i = 0; i < pixels.length; i++) {
    final c = _palette[pixels[i]];
    out[i * 4] = (c >> 16) & 0xff;
    out[i * 4 + 1] = (c >> 8) & 0xff;
    out[i * 4 + 2] = c & 0xff;
    out[i * 4 + 3] = 0xff;
  }
  return out;
}

final List<int> _palette = List<int>.generate(256, (i) {
  if (i == 0) return 0x000000;
  final c = HSVColor.fromAHSV(1, (i * 7.0) % 360, 0.75, 0.35 + 0.65 * ((i % 32) / 31)).toColor();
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
