import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import 'common.dart';
import 'task_chart.dart';

/// The mesh, always in sight: a strip pinned under every feature's title. It shows the phones in the group and, for
/// the feature's latest job, how many tasks each phone has finished and how long it took. Tap it for the full split
/// and the live task chart. Every feature screen uses this, so the mesh side looks the same everywhere.
class MeshBar extends StatelessWidget {
  const MeshBar({super.key, required this.engine, this.kinds = const {}, this.unit = 'task', this.label});

  final MeshEngine engine;

  /// The job kinds this feature runs; empty for features without split work (chat, speakers, relay).
  final Set<String> kinds;

  /// What one task is, e.g. 'tile', 'photo'.
  final String unit;
  final String Function(TaskSpan)? label;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: engine.states,
      initialData: engine.last,
      builder: (context, snap) {
        final st = snap.data ?? const MeshState();
        return ListenableBuilder(
          listenable: engine.tasks,
          builder: (context, _) => _bar(context, st, kinds.isEmpty ? null : engine.tasks.latest(kinds)),
        );
      },
    );
  }

  Widget _bar(BuildContext context, MeshState st, TaskLogJob? job) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final alive = st.workers.where((w) => w.status == WorkerStatus.alive).toList();
    final coordinator = st.role == MeshRole.coordinator;
    final phonesLine = coordinator
        ? '${plural(alive.length, 'phone')} in the mesh'
        : st.connected
            ? 'In the mesh · ${plural(st.tasksRunHere, 'task')} ran on this phone'
            : 'Not connected to a mesh';
    final byPhone = job?.byPhone ?? const <String, int>{};
    final done = byPhone.values.fold(0, (a, b) => a + b);
    final jobLine = job == null
        ? null
        : job.running
            ? '$done of ${plural(job.total, unit)} · ${byPhone.length == 1 ? '1 phone' : '${byPhone.length} phones'} working'
            : job.ms == null
                ? 'Last run stopped · $done of ${plural(job.total, unit)}'
                : 'Last run: ${plural(job.total, unit)} on ${plural(byPhone.length, 'phone')} in ${(job.ms! / 1000).toStringAsFixed(1)} s';
    return Semantics(
      button: job != null,
      label: '$phonesLine. ${jobLine ?? ''}',
      excludeSemantics: true,
      child: Material(
        color: s.surfaceContainerHigh,
        child: InkWell(
          onTap: job == null ? null : () => _details(context),
          child: Padding(
            padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 8),
            child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, mainAxisSize: MainAxisSize.min, children: [
              Row(children: [
                Icon(Icons.hub_rounded, size: 16, color: s.primary),
                const SizedBox(width: 8),
                Expanded(child: Text(jobLine ?? phonesLine, style: text.labelLarge, maxLines: 1, overflow: TextOverflow.ellipsis)),
                if (job == null && coordinator)
                  for (final w in alive.take(6))
                    Padding(
                      padding: const EdgeInsets.only(left: 4),
                      child: Tooltip(
                        message: w.name,
                        child: Container(
                          width: 10,
                          height: 10,
                          decoration: BoxDecoration(
                            color: w.paused == null ? phoneColor(w.name) : s.outline,
                            borderRadius: BorderRadius.circular(3),
                          ),
                        ),
                      ),
                    ),
                if (job != null) ...[
                  if (job.running)
                    const SizedBox.square(dimension: 12, child: CircularProgressIndicator(strokeWidth: 2))
                  else
                    Icon(Icons.chevron_right_rounded, size: 18, color: s.onSurfaceVariant),
                ],
              ]),
              if (job != null && job.total > 0) ...[
                const SizedBox(height: 6),
                _MiniShare(byPhone: byPhone, total: job.total),
              ],
            ]),
          ),
        ),
      ),
    );
  }

  void _details(BuildContext context) {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (context) => DraggableScrollableSheet(
        expand: false,
        initialChildSize: 0.6,
        maxChildSize: 0.95,
        builder: (context, scroll) => ListenableBuilder(
          listenable: engine.tasks,
          builder: (context, _) {
            final job = engine.tasks.latest(kinds);
            final text = Theme.of(context).textTheme;
            return ListView(controller: scroll, padding: const EdgeInsets.fromLTRB(kPagePadding, 0, kPagePadding, 24), children: [
              Text('How the mesh shared it', style: text.titleLarge),
              const SizedBox(height: 12),
              if (job != null) PhoneShareBar(counts: job.byPhone, total: job.total),
              const SizedBox(height: 16),
              JobTaskChart(
                log: engine.tasks,
                kinds: kinds,
                label: label ?? (sp) => '${unit[0].toUpperCase()}${unit.substring(1)} ${sp.task + 1}',
              ),
              const SizedBox(height: 8),
              Text('Each bar is one $unit: sent, worked on, result back. Tap a bar to see why that phone got it.', style: text.bodySmall),
            ]);
          },
        ),
      ),
    );
  }
}

/// A thin stacked bar in phone colours (the strip's version of [PhoneShareBar]).
class _MiniShare extends StatelessWidget {
  const _MiniShare({required this.byPhone, required this.total});
  final Map<String, int> byPhone;
  final int total;

  @override
  Widget build(BuildContext context) {
    final done = byPhone.values.fold(0, (a, b) => a + b);
    final entries = byPhone.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
    return ClipRRect(
      borderRadius: BorderRadius.circular(3),
      child: SizedBox(
        height: 6,
        child: Row(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          for (final e in entries) Expanded(flex: e.value, child: ColoredBox(color: phoneColor(e.key))),
          if (total > done) Expanded(flex: total - done, child: ColoredBox(color: Theme.of(context).colorScheme.surfaceContainerHighest)),
        ]),
      ),
    );
  }
}
