import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/models.dart';
import '../ui/components.dart';

export '../ui/components.dart' show SimulatedBanner;

/// Who did how much of a job: one stacked bar in phone colours, plus a legend with names and counts.
class PhoneShareBar extends StatelessWidget {
  const PhoneShareBar({super.key, required this.counts, required this.total});

  final Map<String, int> counts;
  final int total;

  @override
  Widget build(BuildContext context) {
    final done = counts.values.fold(0, (a, b) => a + b);
    final entries = counts.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
    final text = Theme.of(context).textTheme;
    return Semantics(
      label: 'Work split: ${entries.map((e) => '${e.key} ${e.value}').join(', ')}. $done of $total done.',
      excludeSemantics: true,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ClipRRect(
            borderRadius: BorderRadius.circular(6),
            child: SizedBox(
              height: 12,
              // stretch: a ColoredBox without a child is otherwise 0 px tall inside a Row.
              child: Row(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                for (final (i, e) in entries.indexed) ...[
                  if (i > 0) const SizedBox(width: 2),
                  Expanded(flex: e.value, child: ColoredBox(color: phoneColor(e.key))),
                ],
                if (total > done)
                  Expanded(flex: total - done, child: ColoredBox(color: Theme.of(context).colorScheme.surfaceContainerHighest)),
              ]),
            ),
          ),
          const SizedBox(height: 8),
          Wrap(spacing: 14, runSpacing: 6, children: [
            for (final e in entries)
              Row(mainAxisSize: MainAxisSize.min, children: [
                Container(width: 10, height: 10, decoration: BoxDecoration(color: phoneColor(e.key), borderRadius: BorderRadius.circular(3))),
                const SizedBox(width: 6),
                Flexible(
                  child: Text('${e.key} ',
                      overflow: TextOverflow.ellipsis,
                      style: text.bodySmall?.copyWith(color: Theme.of(context).colorScheme.onSurface)),
                ),
                Text('${e.value}', style: text.bodySmall?.copyWith(fontFamily: 'RobotoMono')),
              ]),
            Text('$done of $total done', style: text.bodySmall),
          ]),
        ],
      ),
    );
  }
}

/// The event timeline, newest first. Each event has an icon and words, not just a colour.
class TimelineList extends StatelessWidget {
  const TimelineList({super.key, required this.entries, this.max});

  final List<TimelineEntry> entries;
  final int? max;

  @override
  Widget build(BuildContext context) {
    final shown = entries.reversed.take(max ?? entries.length).toList();
    final text = Theme.of(context).textTheme;
    if (shown.isEmpty) return Padding(padding: const EdgeInsets.all(16), child: Text('Nothing yet.', style: text.bodySmall));
    return Column(children: [
      for (final e in shown)
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 9),
          child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Icon(_icon(e.type), color: toneAccent(context, _tone(e.type)), size: 20),
            const SizedBox(width: 12),
            Expanded(child: Text(e.text, style: text.bodyMedium)),
            const SizedBox(width: 10),
            Text('${e.seconds.toStringAsFixed(1)} s', style: text.bodySmall?.copyWith(fontFamily: 'RobotoMono')),
          ]),
        ),
    ]);
  }

  static IconData _icon(String type) => switch (type) {
        'join' => Icons.person_add_alt_1_rounded,
        'warn' => Icons.warning_amber_rounded,
        'error' => Icons.error_outline_rounded,
        'done' => Icons.check_circle_outline_rounded,
        'job' => Icons.play_circle_outline_rounded,
        'privacy' => Icons.privacy_tip_outlined,
        'plugin' => Icons.extension_outlined,
        _ => Icons.info_outline_rounded,
      };

  static Tone _tone(String type) => switch (type) {
        'join' || 'done' => Tone.success,
        'warn' => Tone.warning,
        'error' => Tone.error,
        'job' => Tone.primary,
        'privacy' || 'plugin' => Tone.info,
        _ => Tone.neutral,
      };
}
