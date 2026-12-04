import 'dart:math';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/models.dart';
import '../ui/components.dart';

/// Live picture of the mesh: the coordinator in the middle, every other phone around it. Dots travel along a link
/// while that phone has tasks in flight; colour shows health (green alive, amber suspect, red dead).
class MeshView extends StatefulWidget {
  const MeshView({super.key, required this.workers, this.height = 260});

  final List<WorkerInfo> workers;
  final double height;

  @override
  State<MeshView> createState() => _MeshViewState();
}

class _MeshViewState extends State<MeshView> with SingleTickerProviderStateMixin {
  late final AnimationController _anim = AnimationController(vsync: this, duration: const Duration(milliseconds: 1400))
    ..repeat();

  @override
  void dispose() {
    _anim.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return SizedBox(
      height: widget.height,
      child: AnimatedBuilder(
        animation: _anim,
        builder: (_, _) => CustomPaint(
          size: Size.infinite,
          painter: _MeshPainter(widget.workers, _anim.value, theme.colorScheme, theme.textTheme.labelMedium!,
              ok: toneAccent(context, Tone.success), warn: toneAccent(context, Tone.warning)),
        ),
      ),
    );
  }
}

class _MeshPainter extends CustomPainter {
  _MeshPainter(this.workers, this.t, this.scheme, this.label, {required this.ok, required this.warn});

  final List<WorkerInfo> workers;
  final double t;
  final ColorScheme scheme;
  final TextStyle label;
  final Color ok;
  final Color warn;

  /// Ring colour = health: alive, paused or not responding (warning), offline (error).
  Color _ring(WorkerInfo w) => switch (w.status) {
        WorkerStatus.dead => scheme.error,
        WorkerStatus.suspect => warn,
        WorkerStatus.alive => w.paused != null ? warn : ok,
      };

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final hub = workers.where((w) => w.isLocal).firstOrNull;
    final others = workers.where((w) => !w.isLocal).toList();
    // Ellipse: phones are usually wider than this view is tall, so use the width too and keep labels apart.
    final rx = size.width / 2 - 70;
    final ry = size.height / 2 - 40;

    final positions = <Offset>[
      for (var i = 0; i < others.length; i++)
        () {
          final a = -pi / 2 + 2 * pi * i / max(1, others.length);
          return center + Offset(rx * cos(a), ry * sin(a));
        }(),
    ];

    for (var i = 0; i < others.length; i++) {
      final w = others[i];
      final p = positions[i];
      final link = Paint()
        ..strokeWidth = 2
        ..color = w.status == WorkerStatus.dead ? scheme.error.withValues(alpha: 0.35) : scheme.outlineVariant;
      if (w.status == WorkerStatus.dead) {
        _dashed(canvas, center, p, link);
      } else {
        canvas.drawLine(center, p, link);
      }
      // Work in flight: dots flowing out to the phone (one per task it holds, staggered).
      if (w.status != WorkerStatus.dead) {
        for (var k = 0; k < w.inFlight; k++) {
          final f = (t + k / max(1, w.inFlight)) % 1.0;
          canvas.drawCircle(Offset.lerp(center, p, f)!, 4, Paint()..color = phoneColor(w.name));
        }
      }
    }

    for (var i = 0; i < others.length; i++) {
      // Phones in the top half get their label above, so it never lands on the hub.
      _node(canvas, positions[i], others[i], 18, labelAbove: positions[i].dy < center.dy - 1);
    }
    if (hub != null) {
      _node(canvas, center, hub, 24);
    } else {
      canvas.drawCircle(center, 24, Paint()..color = scheme.primary);
    }
  }

  void _node(Canvas canvas, Offset c, WorkerInfo w, double r, {bool labelAbove = false}) {
    canvas.drawCircle(c, r, Paint()..color = phoneColor(w.name));
    canvas.drawCircle(
        c,
        r,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 4
          ..color = _ring(w));
    if (w.status == WorkerStatus.dead) {
      final x = Paint()
        ..strokeWidth = 3
        ..color = const Color(0xFF111316);
      canvas.drawLine(c + Offset(-r / 2, -r / 2), c + Offset(r / 2, r / 2), x);
      canvas.drawLine(c + Offset(r / 2, -r / 2), c + Offset(-r / 2, r / 2), x);
    }
    // Dark ink on the phone colour: every palette colour gives it at least 4.5:1 (white didn't on the lighter ones).
    _text(canvas, '${w.completed}', c, const TextStyle(color: Color(0xFF111316), fontWeight: FontWeight.w800, fontSize: 12, fontFamily: 'RobotoMono'));
    _text(canvas, w.isLocal ? 'this phone' : w.name, c + Offset(0, labelAbove ? -(r + 12) : r + 12), label);
  }

  void _text(Canvas canvas, String s, Offset at, TextStyle style) {
    final tp = TextPainter(text: TextSpan(text: s, style: style), textDirection: TextDirection.ltr)..layout(maxWidth: 140);
    tp.paint(canvas, at - Offset(tp.width / 2, tp.height / 2));
  }

  void _dashed(Canvas canvas, Offset a, Offset b, Paint p) {
    final d = (b - a).distance;
    final dir = (b - a) / d;
    for (var s = 0.0; s < d; s += 10) {
      canvas.drawLine(a + dir * s, a + dir * min(s + 5, d), p);
    }
  }

  @override
  bool shouldRepaint(_MeshPainter old) => true;
}
