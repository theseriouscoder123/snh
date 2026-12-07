import 'package:devicemesh/engine/jobs.dart';
import 'package:devicemesh/widgets/task_chart.dart';
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  final event = <Object?, Object?>{
    'type': 'task', 'jobId': 'j', 'taskId': 3, 'phone': 'Pixel', 'stage': 0, 'kind': 'mandelbrot',
    'computeMs': 400, 'startMs': 100, 'endMs': 650,
    'why': {
      'reason': 'Earliest estimated finish: ~400 ms',
      'options': [
        {'phone': 'Pixel', 'estMs': 400, 'note': 'idle, ~400 ms per task', 'chosen': true},
        {'phone': 'A31', 'estMs': 1800, 'note': '1 queued, ~900 ms per task', 'chosen': false},
        {'phone': 'Tab', 'estMs': null, 'note': "can't run mandelbrot", 'chosen': false},
      ],
    },
  };

  test('task events carry timing and why this phone', () {
    final e = JobEvent.fromMap(event) as TaskDone;
    final s = e.span!;
    expect([s.phone, s.task, s.startMs, s.endMs, s.computeMs], ['Pixel', 3, 100, 650, 400]);
    expect(s.why!.options.where((o) => o.chosen).single.phone, 'Pixel');
    expect(s.why!.options.last.estMs, isNull);
    // Older engines: no timing, no span.
    expect((JobEvent.fromMap({...event}..remove('endMs')) as TaskDone).span, isNull);
  });

  testWidgets('tapping a bar opens why this phone', (tester) async {
    final s = (JobEvent.fromMap(event) as TaskDone).span!;
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(body: SizedBox(width: 400, child: TaskChart(spans: [s], label: (s) => 'Tile ${s.task}'))),
    ));
    // Lane names and bars are painted; the bar spans x ≈ 130–400 in lane 0.
    await tester.tapAt(tester.getTopLeft(find.byType(TaskChart)) + const Offset(300, 10));
    await tester.pumpAndSettle();
    expect(find.text('Tile 3 → Pixel'), findsOneWidget);
    expect(find.text('Earliest estimated finish: ~400 ms'), findsOneWidget);
    expect(find.text("can't run mandelbrot"), findsOneWidget);
  });

  test('the task log keeps every task of the latest job per kind', () async {
    final c = StreamController<JobEvent>();
    final log = TaskLog(c.stream);
    c.add(const JobStarted('j', 'mandelbrot', 2));
    c.add(JobEvent.fromMap(event)!);
    c.add(const JobStarted('k', 'label', 1)); // another kind doesn't replace it
    await Future<void>.delayed(Duration.zero);
    expect(log.latest({'mandelbrot'})!.spans.single.task, 3);
    expect(log.latest({'mandelbrot', 'label'})!.jobId, 'k');
    c.add(JobDone('j', 'mandelbrot', 700, const {}));
    await Future<void>.delayed(Duration.zero);
    expect(log.latest({'mandelbrot'})!.running, isFalse);
  });

  test('the task log counts each finished task once per phone, with the total and time', () async {
    final c = StreamController<JobEvent>();
    final log = TaskLog(c.stream);
    Map<Object?, Object?> task(int id, String phone) => {...event, 'taskId': id, 'phone': phone};
    c.add(const JobStarted('j', 'mandelbrot', 4));
    for (final e in [task(0, 'Pixel'), task(1, 'A31'), task(2, 'Pixel'), task(2, 'A31')]) {
      c.add(JobEvent.fromMap(e)!); // task 2 ran twice (tail re-execution): only the first result counts
    }
    await Future<void>.delayed(Duration.zero);
    final j = log.latest({'mandelbrot'})!;
    expect(j.byPhone, {'Pixel': 2, 'A31': 1});
    expect([j.total, j.ms], [4, null]);
    c.add(JobDone('j', 'mandelbrot', 1234, const {}));
    await Future<void>.delayed(Duration.zero);
    expect(j.ms, 1234);
  });
}
