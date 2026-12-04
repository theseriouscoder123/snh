import 'package:flutter/material.dart';

import '../../engine/activity_export.dart';
import '../../engine/jobs.dart';
import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/components.dart';
import '../../widgets/common.dart';

/// What happened: the mesh's timeline, the jobs run, and every task this phone ran.
class ActivityTab extends StatefulWidget {
  const ActivityTab({super.key, required this.engine, required this.state});

  final MeshEngine engine;
  final MeshState state;

  @override
  State<ActivityTab> createState() => _ActivityTabState();
}

class _ActivityTabState extends State<ActivityTab> {
  int _view = 0;

  /// Export the session's activity: save a CSV / TXT into Downloads, or share it as text (nothing leaves the phone
  /// without the user picking an app in the share sheet).
  Future<void> _export() async {
    final ex = ActivityExport(state: widget.state, jobs: widget.engine.history.records);
    final choice = await showModalBottomSheet<String>(
      context: context,
      showDragHandle: true,
      builder: (context) => SafeArea(
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          ListTile(
            title: Text('Export activity', style: Theme.of(context).textTheme.titleMedium),
            subtitle: const Text('Timeline, jobs and the tasks this phone ran. No task data is included.'),
          ),
          ListTile(
            leading: const Icon(Icons.table_chart_outlined),
            title: const Text('Save as CSV'),
            subtitle: const Text('Downloads/PhoneNix · opens in any spreadsheet'),
            onTap: () => Navigator.pop(context, 'csv'),
          ),
          ListTile(
            leading: const Icon(Icons.description_outlined),
            title: const Text('Save as text'),
            subtitle: const Text('Downloads/PhoneNix · a readable report'),
            onTap: () => Navigator.pop(context, 'txt'),
          ),
          ListTile(
            leading: const Icon(Icons.share_outlined),
            title: const Text('Share…'),
            subtitle: const Text('Send the report with any app'),
            onTap: () => Navigator.pop(context, 'share'),
          ),
          const SizedBox(height: 8),
        ]),
      ),
    );
    if (choice == null || !mounted) return;
    if (choice == 'share') return widget.engine.shareText(ex.text(), title: 'Share activity');
    final csv = choice == 'csv';
    final name = '${ex.baseName}.${csv ? 'csv' : 'txt'}';
    final error = await widget.engine.saveTextFile(name, csv ? 'text/csv' : 'text/plain', csv ? ex.csv() : ex.text());
    if (!mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(error == null ? 'Saved to Downloads/PhoneNix/$name' : 'Not saved: $error')));
  }

  @override
  Widget build(BuildContext context) {
    final st = widget.state;
    return ListView(
      padding: const EdgeInsets.fromLTRB(kPagePadding, 4, kPagePadding, 32),
      children: [
        Row(children: [
          Expanded(
            child: SegmentedButton<int>(
              segments: const [
                ButtonSegment(value: 0, label: Text('Timeline')),
                ButtonSegment(value: 1, label: Text('Jobs')),
                ButtonSegment(value: 2, label: Text('This phone')),
              ],
              selected: {_view},
              showSelectedIcon: false,
              onSelectionChanged: (v) => setState(() => _view = v.first),
            ),
          ),
          const SizedBox(width: 8),
          IconButton.filledTonal(tooltip: 'Export activity', onPressed: _export, icon: const Icon(Icons.ios_share_rounded)),
        ]),
        const SizedBox(height: 16),
        ...switch (_view) {
          0 => [
              if (st.timeline.isEmpty)
                const EmptyState(icon: Icons.timeline_rounded, title: 'No events yet', body: 'Joins, jobs and failures appear here as they happen.')
              else
                AppCard(padding: const EdgeInsets.symmetric(vertical: 6), child: TimelineList(entries: st.timeline)),
            ],
          1 => [
              ListenableBuilder(
                listenable: widget.engine.history,
                builder: (context, _) {
                  final records = widget.engine.history.records;
                  if (records.isEmpty) {
                    return const EmptyState(icon: Icons.work_history_outlined, title: 'No jobs yet', body: 'Run something from Home and it shows up here.');
                  }
                  return Column(children: [
                    for (final r in records) ...[_JobCard(r), const SizedBox(height: 10)],
                  ]);
                },
              ),
            ],
          _ => [
              Text(
                '${plural(st.tasksRunHere, 'task')} this session. Inputs and results are never stored.',
                style: Theme.of(context).textTheme.bodySmall,
              ),
              const SizedBox(height: 12),
              if (st.ranHere.isEmpty)
                const EmptyState(icon: Icons.smartphone_rounded, title: 'Nothing has run here yet')
              else
                AppCard(
                  padding: const EdgeInsets.symmetric(vertical: 6),
                  child: Column(children: [for (final r in st.ranHere) RanHereRow(r)]),
                ),
            ],
        },
      ],
    );
  }
}

class _JobCard extends StatelessWidget {
  const _JobCard(this.r);

  final JobRecord r;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final (label, tone, icon) = r.error != null
        ? ('Failed', Tone.error, Icons.error_rounded)
        : r.ms == null
            ? ('Running', Tone.primary, Icons.bolt_rounded)
            : ('Done', Tone.success, Icons.check_circle_rounded);
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Expanded(child: Text(kindLabel(r.kind), style: text.titleSmall)),
          StatusPill(label, tone: tone, icon: icon),
        ]),
        const SizedBox(height: 6),
        if (r.error != null)
          Text(r.error!, style: text.bodySmall)
        else if (r.ms != null)
          Text.rich(TextSpan(children: [
            TextSpan(text: '${plural(r.total, 'task')} in ', style: text.bodySmall),
            TextSpan(text: '${(r.ms! / 1000).toStringAsFixed(2)} s', style: AppThemeMono.of(context)),
          ])),
        if (r.byPhone.isNotEmpty) ...[
          const SizedBox(height: 10),
          PhoneShareBar(counts: r.byPhone, total: r.total),
        ],
      ]),
    );
  }
}

/// One line of "What ran on this phone".
class RanHereRow extends StatelessWidget {
  const RanHereRow(this.r, {super.key});

  final RanHere r;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return ListTile(
      leading: Icon(r.ok ? Icons.check_circle_rounded : Icons.cancel_rounded,
          color: toneAccent(context, r.ok ? Tone.success : Tone.error)),
      title: Text(r.what),
      subtitle: r.error == null ? null : Text(r.error!),
      trailing: Column(mainAxisAlignment: MainAxisAlignment.center, crossAxisAlignment: CrossAxisAlignment.end, children: [
        Text('${r.ms} ms', style: AppThemeMono.of(context)),
        Text('at ${r.seconds.toStringAsFixed(1)} s', style: text.bodySmall),
      ]),
    );
  }
}

/// Small mono style for inline numbers.
class AppThemeMono {
  static TextStyle of(BuildContext context) => TextStyle(
        fontFamily: 'RobotoMono',
        fontSize: 13,
        fontWeight: FontWeight.w500,
        color: Theme.of(context).colorScheme.onSurface,
      );
}
