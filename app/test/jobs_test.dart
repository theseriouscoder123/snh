import 'dart:async';
import 'dart:typed_data';

import 'package:devicemesh/engine/jobs.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('parses a fractal tile event with pixels', () {
    final e = JobEvent.fromMap({
      'type': 'task', 'jobId': 'f1', 'taskId': 3, 'phone': 'Pixel8',
      'x': 75, 'y': 0, 'w': 75, 'h': 75, 'pixels': Uint8List(75 * 75),
    });
    expect(e, isA<TaskDone>());
    final t = e! as TaskDone;
    expect((t.taskId, t.phone, t.x, t.w), (3, 'Pixel8', 75, 75));
    expect(t.pixels!.length, 75 * 75);
  });

  test('parses done event with per-phone counts', () {
    final e = JobEvent.fromMap({'type': 'done', 'jobId': 'f1', 'kind': 'mandelbrot', 'ms': 5017, 'byPhone': {'A': 10, 'B': 6}})!
        as JobDone;
    expect(e.byPhone, {'A': 10, 'B': 6});
    expect(e.ms, 5017);
  });

  test('unknown events are ignored', () {
    expect(JobEvent.fromMap({'type': 'mystery'}), isNull);
  });

  test('fractal palette: inside the set is black and opaque, bands are coloured', () {
    final rgba = fractalRgba(Uint8List.fromList([0, 1, 200]));
    expect(rgba.sublist(0, 4), [0, 0, 0, 255]);
    expect(rgba.sublist(4, 8), isNot([0, 0, 0, 255]));
    expect(rgba[11], 255);
  });

  test('phone colours are stable', () {
    expect(phoneColor('Pixel8'), phoneColor('Pixel8'));
  });

  test('gateway outcome parses Open-Meteo current weather', () {
    const json = '{"ok":true,"status":200,"ms":412,'
        '"body":"{\\"current\\":{\\"temperature_2m\\":29.4,\\"relative_humidity_2m\\":70,\\"wind_speed_10m\\":12.3}}"}';
    final o = GatewayOutcome.fromJson(json);
    expect(o.ok, isTrue);
    expect(o.temperatureC, 29.4);
    expect(o.humidity, 70);
    expect(o.ms, 412);
  });

  test('gateway outcome keeps errors', () {
    final o = GatewayOutcome.fromJson('{"ok":false,"error":"blocked: host not allow-listed"}');
    expect(o.ok, isFalse);
    expect(o.error, contains('blocked'));
  });

  test('photo outcome search matches labels and text', () {
    final o = PhotoOutcome.fromJson('{"labels":[{"text":"Dog","confidence":0.92}],"text":"EXIT gate 4","ms":230}');
    expect(o.matches('dog'), isTrue);
    expect(o.matches('GATE'), isTrue);
    expect(o.matches('cat'), isFalse);
    expect(o.matches(''), isTrue);
  });

  test('fractal palette is smooth: neighbouring bands get neighbouring colours', () {
    int ch(int c, int shift) => (c >> shift) & 0xff;
    for (var i = 1; i < 255; i++) {
      final a = fractalPalette[i], b = fractalPalette[i + 1];
      for (final s in [0, 8, 16]) {
        expect((ch(a, s) - ch(b, s)).abs(), lessThanOrEqualTo(8), reason: 'band $i -> ${i + 1}');
      }
    }
  });

  test('job history records start, finish and per-phone counts, newest first', () async {
    final events = StreamController<JobEvent>();
    final h = JobHistory(events.stream);
    events
      ..add(const JobStarted('a', 'mandelbrot', 64))
      ..add(const JobDone('a', 'mandelbrot', 1200, {'Pixel8': 40, 'A31': 24}))
      ..add(const JobStarted('b', 'label', 3))
      ..add(const JobFailed('b', 'no phone'));
    await Future<void>.delayed(Duration.zero);
    expect(h.records.map((r) => r.jobId), ['b', 'a']);
    expect(h.records.last.ms, 1200);
    expect(h.records.last.byPhone['A31'], 24);
    expect(h.records.first.error, 'no phone');
    await events.close();
  });

  test('parses interpreter stage events', () {
    final e = JobEvent.fromMap({
      'type': 'utterance', 'jobId': 'interpreter-1', 'sentence': 2, 'stage': 2, 'phone': 'SM-A315F',
      'heard': 'पानी कहाँ है', 'translated': 'where is the water', 'from': 'hi', 'to': 'en',
      'audioMs': 1800, 'sttMs': 420, 'translateMs': 95, 'speakMs': 0, 'synthetic': true, 'empty': false,
    }) as UtteranceStage;
    expect(e.sentence, 2);
    expect(e.stage, 2);
    expect(e.stageMs, 95, reason: 'stage 2 reports the translation time');
    expect(e.translated, 'where is the water');
    expect(e.synthetic, isTrue);
    final listen = JobEvent.fromMap({'type': 'utterance', 'jobId': 'j', 'stage': 0, 'audioMs': 1800}) as UtteranceStage;
    expect(listen.stageMs, 1800, reason: 'the listen stage reports the audio length');
  });

  test('parses sensing results: readings with missing sensors, and photos', () {
    final snap = JobEvent.fromMap({
      'type': 'sensing', 'jobId': 'snapshot-1', 'mode': 'snapshot', 'ms': 2400,
      'summary': ['No phone is moving'],
      'phones': [
        {'phone': 'A31', 'missing': false, 'noiseDbfs': -41.5, 'lux': 120, 'motion': 0.01, 'battery': 64, 'charging': false},
        {'phone': 'M04', 'missing': true},
      ],
    }) as SensingResult;
    expect(snap.mode, 'snapshot');
    expect(snap.readings.first.lux, 120.0, reason: 'ints from the platform channel become doubles');
    expect(snap.readings.first.noiseDbfs, -41.5);
    expect(snap.readings.last.missing, isTrue);
    expect(snap.readings.last.lux, isNull);
    final photos = JobEvent.fromMap({
      'type': 'sensing', 'jobId': 'capture-1', 'mode': 'synced', 'ms': 3900,
      'photos': [
        {'phone': 'Pixel', 'path': '/cache/a.jpg', 'width': 768, 'height': 1024, 'openMs': 640, 'lateMs': 0, 'rttMs': 120, 'delayMs': 2940},
        {'phone': 'M04', 'missing': false, 'error': 'camera busy'},
      ],
    }) as SensingResult;
    expect(photos.photos.first.delayMs, 2940);
    expect(photos.photos.last.error, 'camera busy');
    expect(photos.photos.last.path, isNull);
  });

  test('parses photo triage events (feature #4)', () {
    final prepared = JobEvent.fromMap({
      'type': 'prepared', 'jobId': 'photos', 'blurred': true,
      'photos': [{'path': '/cache/sent/a.jpg', 'faces': 2}, {'path': '/cache/sent/b.jpg', 'faces': 0}],
    }) as PhotosPrepared;
    expect(prepared.blurred, isTrue);
    expect(prepared.photos.first, ('/cache/sent/a.jpg', 2));

    final task = JobEvent.fromMap({
      'type': 'task', 'jobId': 'p1', 'taskId': 0, 'phone': 'A31', 'result': '{"labels":[],"text":"SOS","ms":90}',
      'priority': 'URGENT', 'reasons': ['"SOS" written'],
    }) as TaskDone;
    expect(task.triage!.priority, TriagePriority.urgent);
    expect(task.triage!.reasons, ['"SOS" written']);

    final plain = JobEvent.fromMap({'type': 'task', 'jobId': 'f', 'taskId': 0, 'phone': 'A'}) as TaskDone;
    expect(plain.triage, isNull);

    final report = JobEvent.fromMap({'type': 'triage', 'jobId': 'p1', 'report': 'Photo triage: 1 photo'}) as TriageReport;
    expect(report.report, 'Photo triage: 1 photo');
  });

  test('parses document scanner events: pages, split mode, where it ran', () {
    final prep = JobEvent.fromMap({
      'type': 'docscan_prepared', 'jobId': 'd1', 'mode': 'pages', 'thisPhoneOnly': true,
      'pages': [
        {'preview': '/c/p0.png', 'width': 1200, 'height': 1600},
        {'preview': '/c/p1.png', 'width': 900, 'height': 1200},
      ],
    }) as DocScanPrepared;
    expect(prep.splitIntoStrips, isFalse);
    expect(prep.thisPhoneOnly, isTrue);
    expect(prep.pages.map((p) => p.width), [1200, 900]);
    final done = JobEvent.fromMap({
      'type': 'docscan', 'jobId': 'd1', 'paths': ['/c/s1.png', '/c/s2.png'], 'kb': 51, 'ms': 1830,
      'thisPhoneOnly': false, 'phones': 3,
    }) as DocScanFinished;
    expect((done.paths.length, done.ms, done.phones, done.thisPhoneOnly), (2, 1830, 3, false));
    expect(grayRgba(Uint8List.fromList([0, 255])), [0, 0, 0, 255, 255, 255, 255, 255]);
  });
}
