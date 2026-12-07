import 'dart:async';

import 'package:flutter/material.dart';

import '../../engine/jobs.dart';
import '../../engine/mesh_engine.dart';
import '../../ui/components.dart';
import '../../widgets/common.dart';
import '../../widgets/task_chart.dart';
import '../tabs/activity_tab.dart' show AppThemeMono;

/// One finished run, for the mesh vs this-phone comparison.
class MediaRun {
  MediaRun({required this.items, required this.thisPhone, required this.prepMs, required this.runMs, required this.phones});
  final int items;
  final bool thisPhone;
  final int prepMs;
  final int runMs;
  final int phones;
  int get totalMs => prepMs + runMs;
}

/// Follows one media job (photo shrink, transcription, video shrink) from the engine's job events: preparing on this
/// phone, tasks finishing on each phone, the result. Shared by the three screens.
class MediaJob extends ChangeNotifier {
  MediaJob(this.engine, this.kindPrefix) {
    _sub = engine.jobs.listen(_on);
  }

  final MeshEngine engine;

  /// 'shrink', 'transcribe.' or 'vshrink'.
  final String kindPrefix;
  StreamSubscription<JobEvent>? _sub;

  String? jobId;
  bool preparing = false;
  int total = 0;
  final Map<String, int> counts = {};

  /// Each finished task's short summary, by task number.
  final Map<int, ({String phone, String result})> results = {};
  MediaEvent? done;
  String? error;
  final List<MediaRun> runs = [];

  bool get running => preparing || (jobId != null && done == null && error == null);
  bool get hasRun => preparing || jobId != null || done != null || error != null;
  int get received => results.length;

  /// Call right before asking the engine to start, so the screen shows "preparing" at once.
  void begin() {
    jobId = null;
    total = 0;
    counts.clear();
    results.clear();
    done = null;
    error = null;
    preparing = true;
    notifyListeners();
  }

  void reset() {
    jobId = null;
    preparing = false;
    total = 0;
    counts.clear();
    results.clear();
    done = null;
    error = null;
    notifyListeners();
  }

  bool _mine(String kind) => kind.startsWith(kindPrefix);

  void _on(JobEvent e) {
    switch (e) {
      case MediaEvent(stage: 'preparing') when _mine(e.kind) && preparing:
        jobId = e.jobId;
      case JobStarted() when e.jobId == jobId:
        total = e.total;
        preparing = false;
      case TaskDone() when e.jobId == jobId:
        counts[e.phone] = (counts[e.phone] ?? 0) + 1;
        results[e.taskId] = (phone: e.phone, result: e.result ?? '');
      case MediaEvent(stage: 'done') when e.jobId == jobId:
        done = e;
        runs.insert(
            0,
            MediaRun(
              items: total,
              thisPhone: e.thisPhoneOnly,
              prepMs: e.intOf('prepMs'),
              runMs: e.intOf('runMs'),
              phones: e.intOf('phones'),
            ));
      case JobFailed() when e.jobId == jobId || (preparing && _mine(e.jobId)):
        error = e.message;
        preparing = false;
      default:
        return;
    }
    notifyListeners();
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }
}

/// The mesh side of every feature, under its result: progress, which phone did what, the task timeline, and the
/// mesh vs this-phone comparison.
class MeshStatsSection extends StatelessWidget {
  const MeshStatsSection({
    super.key,
    required this.job,
    required this.kinds,
    required this.unit,
    required this.simulated,
    this.compareLabel,
    this.onCompare,
  });

  final MediaJob job;
  final Set<String> kinds;

  /// What one task is, e.g. 'photo', 'piece', 'segment'.
  final String unit;
  final bool simulated;
  final String? compareLabel;
  final VoidCallback? onCompare;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      const SectionHeader('How the mesh shared it'),
      if (job.total > 0) ...[
        Text('${job.received} of ${plural(job.total, unit)} done', style: text.bodySmall),
        const SizedBox(height: 6),
        PhoneShareBar(counts: job.counts, total: job.total),
        const SizedBox(height: 12),
      ],
      JobTaskChart(
        log: job.engine.tasks,
        kinds: kinds,
        label: (sp) => '${unit[0].toUpperCase()}${unit.substring(1)} ${sp.task + 1}',
      ),
      if (onCompare != null && compareLabel != null) ...[
        const SizedBox(height: 8),
        OutlinedButton.icon(onPressed: onCompare, icon: const Icon(Icons.compare_arrows_rounded), label: Text(compareLabel!)),
      ],
      if (job.runs.isNotEmpty) ...[
        const SizedBox(height: 12),
        AppCard(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text('This session', style: text.titleSmall),
            const SizedBox(height: 8),
            for (final r in job.runs.take(8))
              Padding(
                padding: const EdgeInsets.only(bottom: 6),
                child: Row(children: [
                  Icon(r.thisPhone ? Icons.smartphone_rounded : Icons.hub_outlined, size: 18),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text('${plural(r.items, unit)} · ${r.thisPhone ? 'this phone only' : 'mesh, ${plural(r.phones, 'phone')}'}',
                        style: text.bodyMedium),
                  ),
                  Text('${(r.totalMs / 1000).toStringAsFixed(1)} s', style: AppThemeMono.of(context)),
                ]),
              ),
            Text(
              simulated
                  ? 'Simulator: the virtual phones share this one\'s CPU, so these times are not real measurements.'
                  : 'Measured on these phones: preparing on this phone plus the shared work. Sending big files over the '
                      'radio costs time too, so the mesh wins on heavy work and can lose on light work.',
              style: text.bodySmall,
            ),
          ]),
        ),
      ],
    ]);
  }
}

/// "Where to run": the mesh or this phone alone (the honest baseline).
class WhereToRun extends StatelessWidget {
  const WhereToRun({super.key, required this.thisPhoneOnly, required this.onChanged, this.phonesLine});

  final bool thisPhoneOnly;
  final ValueChanged<bool>? onChanged;
  final String? phonesLine;

  @override
  Widget build(BuildContext context) {
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      SegmentedButton<bool>(
        segments: const [
          ButtonSegment(value: false, label: Text('On the mesh'), icon: Icon(Icons.hub_outlined)),
          ButtonSegment(value: true, label: Text('This phone only'), icon: Icon(Icons.smartphone_rounded)),
        ],
        selected: {thisPhoneOnly},
        showSelectedIcon: false,
        onSelectionChanged: onChanged == null ? null : (v) => onChanged!(v.first),
      ),
      if (phonesLine != null && !thisPhoneOnly) ...[
        const SizedBox(height: 6),
        Text(phonesLine!, style: Theme.of(context).textTheme.bodySmall),
      ],
    ]);
  }
}

/// A big number line for results, e.g. "42.1 MB → 3.2 MB".
String mb(num bytes) => bytes >= 1024 * 1024 ? '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB' : '${(bytes / 1024).round()} KB';

String secs(num ms) => '${(ms / 1000).toStringAsFixed(1)} s';
