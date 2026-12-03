import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/models.dart';

/// Shown on every screen of a simulator session, so a recording can never pass simulated phones off as real ones.
class SimulatedBanner extends StatelessWidget {
  const SimulatedBanner({super.key});

  @override
  Widget build(BuildContext context) {
    return Container(
      width: double.infinity,
      color: Colors.amber.shade700,
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
      child: const Text(
        'SIMULATED: other phones and links are simulated on this device. Times are not real measurements.',
        style: TextStyle(color: Colors.black, fontWeight: FontWeight.w600, fontSize: 12),
      ),
    );
  }
}

/// Who did how much of a job: one stacked bar in phone colours, plus a legend with counts.
class PhoneShareBar extends StatelessWidget {
  const PhoneShareBar({super.key, required this.counts, required this.total});

  final Map<String, int> counts;
  final int total;

  @override
  Widget build(BuildContext context) {
    final done = counts.values.fold(0, (a, b) => a + b);
    final entries = counts.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        ClipRRect(
          borderRadius: BorderRadius.circular(6),
          child: SizedBox(
            height: 14,
            // stretch: a ColoredBox without a child is otherwise 0 px tall inside a Row.
            child: Row(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
              for (final e in entries) Expanded(flex: e.value, child: ColoredBox(color: phoneColor(e.key))),
              if (total > done)
                Expanded(flex: total - done, child: ColoredBox(color: Theme.of(context).colorScheme.surfaceContainerHighest)),
            ]),
          ),
        ),
        const SizedBox(height: 6),
        Wrap(spacing: 12, runSpacing: 4, children: [
          for (final e in entries)
            Row(mainAxisSize: MainAxisSize.min, children: [
              CircleAvatar(radius: 5, backgroundColor: phoneColor(e.key)),
              const SizedBox(width: 4),
              Text('${e.key}: ${e.value}'),
            ]),
          Text('$done / $total done', style: Theme.of(context).textTheme.bodySmall),
        ]),
      ],
    );
  }
}

/// The coordinator's event timeline, newest first.
class TimelineList extends StatelessWidget {
  const TimelineList({super.key, required this.entries, this.max});

  final List<TimelineEntry> entries;
  final int? max;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final shown = entries.reversed.take(max ?? entries.length).toList();
    if (shown.isEmpty) return const Padding(padding: EdgeInsets.all(12), child: Text('Nothing yet.'));
    return Column(children: [
      for (final e in shown)
        ListTile(
          dense: true,
          visualDensity: VisualDensity.compact,
          leading: Icon(_icon(e.type), color: _color(e.type, scheme), size: 20),
          title: Text(e.text),
          trailing: Text('${e.seconds.toStringAsFixed(1)} s', style: Theme.of(context).textTheme.bodySmall),
        ),
    ]);
  }

  static IconData _icon(String type) => switch (type) {
        'join' => Icons.person_add_alt_1,
        'warn' => Icons.warning_amber,
        'error' => Icons.error_outline,
        'done' => Icons.check_circle_outline,
        'job' => Icons.play_circle_outline,
        'privacy' => Icons.privacy_tip_outlined,
        'plugin' => Icons.extension,
        _ => Icons.info_outline,
      };

  static Color _color(String type, ColorScheme scheme) => switch (type) {
        'join' => Colors.green,
        'warn' => Colors.orange,
        'error' => scheme.error,
        'done' => Colors.teal,
        'job' => scheme.primary,
        'privacy' => Colors.deepPurple,
        'plugin' => Colors.teal,
        _ => scheme.outline,
      };
}

/// Full-screen timeline (from the session screen's "See all"). Re-reads the live state stream.
class TimelineScreen extends StatelessWidget {
  const TimelineScreen({super.key, required this.states});

  final Stream<MeshState> states;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: states,
      builder: (context, snap) {
        final s = snap.data ?? const MeshState();
        return Scaffold(
          appBar: AppBar(title: const Text('Event timeline')),
          body: Column(children: [
            if (s.simulated) const SimulatedBanner(),
            Expanded(child: SingleChildScrollView(child: TimelineList(entries: s.timeline))),
          ]),
        );
      },
    );
  }
}
