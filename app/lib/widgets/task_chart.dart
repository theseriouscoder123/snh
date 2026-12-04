import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../ui/components.dart';

/// Feature #8: live task chart. One lane per phone; each task is a bar from the moment the coordinator sent it to the
/// moment its result arrived. The solid end is the compute time the phone measured; the light part is waiting in that
/// phone's queue plus the radio. Tap a bar to see why that phone got the task.
class TaskChart extends StatelessWidget {
  const TaskChart({super.key, required this.spans, required this.label, this.running = false});

  final List<TaskSpan> spans;

  /// Short name of a task for the sheet, e.g. "Tile 12".
  final String Function(TaskSpan) label;

  /// While running, the axis keeps a little room on the right.
  final bool running;

  static const _lane = 26.0;
  static const _nameWidth = 84.0;

  @override
  Widget build(BuildContext context) {
    final phones = <String>[];
    for (final s in spans) {
      if (!phones.contains(s.phone)) phones.add(s.phone);
    }
    final maxMs = math.max(1, spans.fold<int>(0, (m, s) => math.max(m, s.endMs)));
    final axisMs = running ? (maxMs * 1.1).ceil() : maxMs;
    final small = Theme.of(context).textTheme.bodySmall;
    if (spans.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(vertical: 8),
        child: Text(running ? 'Waiting for the first result…' : 'Run a job to see each task on a timeline.', style: small),
      );
    }
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      LayoutBuilder(builder: (context, box) {
        final width = box.maxWidth - _nameWidth;
        double x(int ms) => _nameWidth + width * ms / axisMs;
        return GestureDetector(
          onTapUp: (d) {
            final lane = (d.localPosition.dy / _lane).floor();
            if (lane < 0 || lane >= phones.length) return;
            final ms = (d.localPosition.dx - _nameWidth) / width * axisMs;
            // The bar under the finger, or the nearest one in that lane (thin bars are hard to hit).
            TaskSpan? best;
            var bestDist = double.infinity;
            for (final s in spans.where((s) => s.phone == phones[lane])) {
              final start = (s.startMs ?? s.endMs - s.computeMs).toDouble();
              final dist = ms < start ? start - ms : (ms > s.endMs ? ms - s.endMs : 0.0);
              if (dist < bestDist) {
                bestDist = dist;
                best = s;
              }
            }
            if (best != null) showWhySheet(context, best, label(best));
          },
          child: CustomPaint(
            size: Size(box.maxWidth, phones.length * _lane),
            painter: _ChartPainter(spans, phones, x, Theme.of(context).textTheme.bodySmall!, Theme.of(context).colorScheme.outlineVariant),
          ),
        );
      }),
      const SizedBox(height: 4),
      Row(children: [
        const SizedBox(width: _nameWidth),
        Text('0 s', style: small),
        const Spacer(),
        Text('${(axisMs / 1000).toStringAsFixed(1)} s', style: small),
      ]),
      Text('Solid = computing · light = waiting · tap a bar for details', style: small),
    ]);
  }
}

class _ChartPainter extends CustomPainter {
  _ChartPainter(this.spans, this.phones, this.x, this.text, this.grid);

  final List<TaskSpan> spans;
  final List<String> phones;
  final double Function(int ms) x;
  final TextStyle text;
  final Color grid;

  @override
  void paint(Canvas canvas, Size size) {
    for (var i = 0; i < phones.length; i++) {
      final top = i * TaskChart._lane;
      final tp = TextPainter(
        text: TextSpan(text: phones[i], style: text),
        textDirection: TextDirection.ltr,
        maxLines: 1,
        ellipsis: '…',
      )..layout(maxWidth: TaskChart._nameWidth - 6);
      tp.paint(canvas, Offset(0, top + (TaskChart._lane - tp.height) / 2));
      canvas.drawLine(Offset(TaskChart._nameWidth, top + TaskChart._lane - 1), Offset(size.width, top + TaskChart._lane - 1),
          Paint()..color = grid);
    }
    const h = TaskChart._lane - 8;
    double topOf(TaskSpan s) => phones.indexOf(s.phone) * TaskChart._lane + 4;
    int computeStartOf(TaskSpan s) => math.max(s.startMs ?? 0, s.endMs - s.computeMs);
    // A phone holds up to 2 tasks at once (the next one waits in its queue), so bars in a lane overlap: draw every
    // waiting part first, then every computing part on top.
    for (final s in spans) {
      if (s.startMs == null) continue;
      final top = topOf(s);
      canvas.drawRect(Rect.fromLTRB(x(s.startMs!), top, x(computeStartOf(s)), top + h),
          Paint()..color = phoneColor(s.phone).withValues(alpha: 0.25));
    }
    for (final s in spans) {
      final top = topOf(s);
      final color = phoneColor(s.phone);
      final computeStart = computeStartOf(s);
      // At least 2 px wide, so very short tasks still show.
      final r = Rect.fromLTRB(x(computeStart), top, math.max(x(s.endMs), x(computeStart) + 2), top + h);
      canvas.drawRect(r, Paint()..color = color);
      canvas.drawRect(r, Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0.5
        ..color = Colors.black26);
    }
  }

  @override
  bool shouldRepaint(_ChartPainter old) => true;
}

/// "Why this phone?" for one task: its timing, the rule that decided, and every phone's estimate.
void showWhySheet(BuildContext context, TaskSpan s, String title) {
  String secs(int ms) => '${(ms / 1000).toStringAsFixed(2)} s';
  String est(int ms) => ms >= 1000 ? '~${(ms / 1000).toStringAsFixed(1)} s' : '~$ms ms';
  showModalBottomSheet<void>(
    context: context,
    showDragHandle: true,
    isScrollControlled: true,
    builder: (context) {
      final why = s.why;
      final theme = Theme.of(context).textTheme;
      return SafeArea(
        child: ListView(
          shrinkWrap: true,
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
          children: [
            Row(children: [
              CircleAvatar(radius: 7, backgroundColor: phoneColor(s.phone)),
              const SizedBox(width: 8),
              Expanded(child: Text('$title → ${s.phone}', style: theme.titleMedium)),
            ]),
            const SizedBox(height: 6),
            Text(s.startMs == null
                ? 'Result arrived at ${secs(s.endMs)}. It was not sent by this coordinator: the phone already held it '
                    '(e.g. computed during a coordinator failover) and handed it over.'
                : 'Sent at ${secs(s.startMs!)}, result at ${secs(s.endMs)}: ${s.computeMs} ms computing on ${s.phone}, '
                    '${math.max(0, s.endMs - s.startMs! - s.computeMs)} ms waiting in its queue and on the radio.'),
            const SizedBox(height: 12),
            Text('Why ${s.phone}?', style: theme.titleSmall),
            const SizedBox(height: 4),
            Text(why?.reason ?? 'No decision recorded for this task.', style: const TextStyle(fontWeight: FontWeight.bold)),
            if (why != null) ...[
              const SizedBox(height: 8),
              Text('What the scheduler saw at that moment (estimated finish = tasks queued + this one, × average time):',
                  style: theme.bodySmall),
              for (final o in why.options)
                ListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  leading: Icon(o.chosen ? Icons.check_circle : (o.estMs == null ? Icons.block : Icons.radio_button_unchecked),
                      color: o.chosen ? toneAccent(context, Tone.success) : (o.estMs == null ? Theme.of(context).colorScheme.outline : phoneColor(o.phone))),
                  title: Text(o.phone, style: TextStyle(fontWeight: o.chosen ? FontWeight.bold : FontWeight.normal)),
                  subtitle: Text(o.note),
                  trailing: Text(o.estMs == null ? '—' : est(o.estMs!)),
                ),
            ],
          ],
        ),
      );
    },
  );
}

/// [TaskChart] for the latest job of one of [kinds], from the engine's [TaskLog] (which records even while this widget
/// isn't built, so it never misses the start of a job).
class JobTaskChart extends StatelessWidget {
  const JobTaskChart({super.key, required this.log, required this.kinds, required this.label});

  final TaskLog log;

  /// Job kinds to follow, e.g. {'mandelbrot'} or {'interpreter'}.
  final Set<String> kinds;
  final String Function(TaskSpan) label;

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: log,
      builder: (context, _) {
        final job = log.latest(kinds);
        if (job == null) return const SizedBox.shrink();
        return Card(
          child: Padding(
            padding: const EdgeInsets.all(12),
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text('Live task chart', style: Theme.of(context).textTheme.titleSmall),
              const SizedBox(height: 8),
              TaskChart(spans: job.spans, label: label, running: job.running),
            ]),
          ),
        );
      },
    );
  }
}
