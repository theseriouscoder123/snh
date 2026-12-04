import 'jobs.dart';
import 'models.dart';

/// Exports what happened in the session (timeline, jobs, tasks run on this phone) as CSV or plain text, for a report
/// or an audit. Built from what the app already shows: no task inputs or results are included.
class ActivityExport {
  ActivityExport({required this.state, required this.jobs, DateTime? now}) : now = now ?? DateTime.now();

  final MeshState state;
  final List<JobRecord> jobs;
  final DateTime now;

  String get _role => state.role == MeshRole.coordinator ? 'coordinator' : 'worker';
  String get _stamp => now.toIso8601String().substring(0, 19);

  /// File name without extension, e.g. PhoneNix-activity-2026-12-04-1530.
  String get baseName {
    String two(int v) => v.toString().padLeft(2, '0');
    return 'PhoneNix-activity-${now.year}-${two(now.month)}-${two(now.day)}-${two(now.hour)}${two(now.minute)}';
  }

  /// One table: section, time (s since the session started), type, details, ms, phones. Spreadsheet friendly.
  String csv() {
    final rows = <List<Object?>>[
      ['section', 'time_s', 'type', 'details', 'ms', 'phones'],
      for (final e in state.timeline) ['timeline', e.seconds.toStringAsFixed(1), e.type, e.text, null, null],
      for (final j in jobs.reversed)
        ['job', null, j.kind, '${j.jobId}: ${j.total} tasks${j.error != null ? ', failed: ${j.error}' : ''}', j.ms, _byPhone(j)],
      for (final r in state.ranHere.reversed)
        ['this_phone', r.seconds.toStringAsFixed(1), r.ok ? 'task' : 'task_failed', '${r.what}${r.error != null ? ' (${r.error})' : ''}', r.ms, null],
    ];
    final header = '# PhoneNix activity export, ${state.name} ($_role), $_stamp${state.simulated ? ', simulator' : ''}\n';
    final table = rows.map((r) => r.map(_cell).join(',')).join('\n');
    return '$header$table\n';
  }

  /// Readable report for a message or a notes app.
  String text() {
    final b = StringBuffer()
      ..writeln('PhoneNix activity export')
      ..writeln('Phone: ${state.name} ($_role)${state.simulated ? ' · simulator' : ''}')
      ..writeln('Exported: $_stamp')
      ..writeln('Phones in the mesh: ${state.workers.length}')
      ..writeln()
      ..writeln('TIMELINE (seconds since the session started)');
    if (state.timeline.isEmpty) b.writeln('  (nothing yet)');
    for (final e in state.timeline) {
      b.writeln('  ${e.seconds.toStringAsFixed(1).padLeft(7)}s  ${e.type.padRight(6)} ${e.text}');
    }
    b
      ..writeln()
      ..writeln('JOBS');
    if (jobs.isEmpty) b.writeln('  (none)');
    for (final j in jobs.reversed) {
      final result = j.error != null ? 'failed: ${j.error}' : (j.ms == null ? 'running' : '${(j.ms! / 1000).toStringAsFixed(1)} s');
      b.writeln('  ${j.kind}: ${j.total} tasks, $result${j.byPhone.isEmpty ? '' : ' · ${_byPhone(j)}'}');
    }
    b
      ..writeln()
      ..writeln('TASKS RUN ON THIS PHONE (${state.tasksRunHere} this session, latest shown)');
    if (state.ranHere.isEmpty) b.writeln('  (none)');
    for (final r in state.ranHere.reversed) {
      b.writeln('  ${r.seconds.toStringAsFixed(1).padLeft(7)}s  ${r.what}, ${r.ms} ms${r.ok ? '' : ', failed: ${r.error ?? 'error'}'}');
    }
    return b.toString();
  }

  static String _byPhone(JobRecord j) => j.byPhone.entries.map((e) => '${e.key}: ${e.value}').join('; ');

  /// RFC 4180: quote a cell if it has a comma, quote or line break; double any quotes inside.
  static String _cell(Object? v) {
    final s = v?.toString() ?? '';
    return RegExp(r'[",\n\r]').hasMatch(s) ? '"${s.replaceAll('"', '""')}"' : s;
  }
}
