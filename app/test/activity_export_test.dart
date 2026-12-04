import 'package:devicemesh/engine/activity_export.dart';
import 'package:devicemesh/engine/jobs.dart';
import 'package:devicemesh/engine/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  final state = MeshState.fromJson({
    'role': 'COORDINATOR',
    'name': 'Pixel',
    'timeline': [
      {'t': 1.0, 'type': 'join', 'text': 'M04 joined'},
      {'t': 12.5, 'type': 'warn', 'text': 'A31 is late, "maybe" lost, moving work'},
    ],
    'ranHere': [
      {'t': 9.0, 'what': 'fractal tile', 'ms': 40, 'ok': false, 'error': 'stopped'},
      {'t': 8.0, 'what': 'fractal tile', 'ms': 35, 'ok': true},
    ],
    'tasksRunHere': 2,
  });
  final job = JobRecord('fractal-1', 'mandelbrot', 64)
    ..ms = 2400
    ..byPhone = {'Pixel': 30, 'M04': 34};
  final ex = ActivityExport(state: state, jobs: [job], now: DateTime(2026, 12, 4, 15, 30));

  test('CSV: header, one row per event, cells with commas and quotes escaped', () {
    final lines = ex.csv().trim().split('\n');
    expect(lines[0], startsWith('# PhoneNix activity export, Pixel (coordinator)'));
    expect(lines[1], 'section,time_s,type,details,ms,phones');
    expect(lines[2], 'timeline,1.0,join,M04 joined,,');
    expect(lines[3], 'timeline,12.5,warn,"A31 is late, ""maybe"" lost, moving work",,');
    expect(lines[4], 'job,,mandelbrot,fractal-1: 64 tasks,2400,Pixel: 30; M04: 34');
    // This phone's tasks come oldest first.
    expect(lines[5], 'this_phone,8.0,task,fractal tile,35,');
    expect(lines[6], 'this_phone,9.0,task_failed,fractal tile (stopped),40,');
    expect(lines.length, 7);
  });

  test('text report lists every section and the file name carries the date', () {
    final t = ex.text();
    expect(t, contains('TIMELINE'));
    expect(t, contains('mandelbrot: 64 tasks, 2.4 s · Pixel: 30; M04: 34'));
    expect(t, contains('failed: stopped'));
    expect(ex.baseName, 'PhoneNix-activity-2026-12-04-1530');
  });
}
