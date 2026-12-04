import 'dart:math';

import 'package:flutter/material.dart';

/// The DeviceMesh mark: one hub phone linked to the phones around it. Drawn in code, so it is crisp at any size and
/// follows the theme's primary colour.
class MeshLogo extends StatelessWidget {
  const MeshLogo({super.key, this.size = 40});

  final double size;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Semantics(
      label: 'DeviceMesh',
      image: true,
      child: SizedBox.square(dimension: size, child: CustomPaint(painter: _LogoPainter(s.primary, s.onPrimary))),
    );
  }
}

class _LogoPainter extends CustomPainter {
  _LogoPainter(this.color, this.on);

  final Color color;
  final Color on;

  @override
  void paint(Canvas canvas, Size size) {
    final r = size.width / 2;
    final c = Offset(r, r);
    canvas.drawRRect(RRect.fromRectAndRadius(Offset.zero & size, Radius.circular(size.width * 0.28)), Paint()..color = color);
    final ring = r * 0.52;
    final link = Paint()
      ..color = on.withValues(alpha: 0.85)
      ..strokeWidth = size.width * 0.055
      ..strokeCap = StrokeCap.round;
    final nodes = [for (var i = 0; i < 5; i++) c + Offset.fromDirection(-pi / 2 + i * 2 * pi / 5, ring)];
    for (final n in nodes) {
      canvas.drawLine(c, n, link);
    }
    for (var i = 0; i < nodes.length; i++) {
      canvas.drawLine(nodes[i], nodes[(i + 1) % nodes.length], link..color = on.withValues(alpha: 0.35));
    }
    final dot = Paint()..color = on;
    for (final n in nodes) {
      canvas.drawCircle(n, size.width * 0.075, dot);
    }
    canvas.drawCircle(c, size.width * 0.12, dot);
  }

  @override
  bool shouldRepaint(_LogoPainter old) => old.color != color || old.on != on;
}

/// Logo + wordmark, for the welcome and start screens.
class Wordmark extends StatelessWidget {
  const Wordmark({super.key, this.size = 36});

  final double size;

  @override
  Widget build(BuildContext context) {
    return Row(mainAxisSize: MainAxisSize.min, children: [
      MeshLogo(size: size),
      const SizedBox(width: 12),
      Flexible(
        child: ExcludeSemantics(
          child: Text('DeviceMesh',
              overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.titleLarge?.copyWith(fontSize: size * 0.6, fontWeight: FontWeight.w800)),
        ),
      ),
    ]);
  }
}
