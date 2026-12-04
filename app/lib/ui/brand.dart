import 'package:flutter/material.dart';

import 'logo_geometry.dart';

/// App name, shown in the UI. (The package id stays dev.snh26.devicemesh; the problem statement is SNH-AD-04 DeviceMesh.)
const kAppName = 'PhoneNix';

/// The PhoneNix mark, the same drawing as the launcher icon: a phoenix rising, drawn as a mesh (nodes = phones, lines =
/// links). The shape comes from logo_geometry.dart, which tools/make_icon.py generates from the same numbers it renders
/// the launcher icon with. Drawn in code, so it is crisp at any size.
///
/// [animate]: the links draw in and the nodes pop in once (about 0.9 s), for the welcome screens. Skipped when the
/// phone's "remove animations" setting is on.
class MeshLogo extends StatefulWidget {
  const MeshLogo({super.key, this.size = 40, this.animate = false});

  final double size;
  final bool animate;

  @override
  State<MeshLogo> createState() => _MeshLogoState();
}

class _MeshLogoState extends State<MeshLogo> with SingleTickerProviderStateMixin {
  late final AnimationController _c =
      AnimationController(vsync: this, duration: const Duration(milliseconds: 900), value: widget.animate ? 0 : 1);

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_c.value < 1) {
      if (MediaQuery.of(context).disableAnimations) {
        _c.value = 1;
      } else if (!_c.isAnimating) {
        _c.forward();
      }
    }
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: kAppName,
      image: true,
      child: SizedBox.square(
        dimension: widget.size,
        child: AnimatedBuilder(
          animation: _c,
          builder: (context, _) => CustomPaint(painter: _LogoPainter(Curves.easeOutCubic.transform(_c.value))),
        ),
      ),
    );
  }
}

// Fixed brand colours (not the theme's), so the logo looks like the launcher icon in light and dark mode.
const _graphite = Color(0xFF1B1F24);
const _orange = Color(0xFFFF7A1A);
const _ember = Color(0xFFFFC199);

class _LogoPainter extends CustomPainter {
  _LogoPainter(this.t);

  /// 0..1: how far the draw-in animation is (1 = complete).
  final double t;

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    canvas.drawRRect(RRect.fromRectAndRadius(Offset.zero & size, Radius.circular(w * 0.22)), Paint()..color = _graphite);
    final g = w * 0.74; // same glyph share as the legacy launcher icon (tools/make_icon.py GLYPH_LEGACY)
    final o = Offset((w - g) / 2, (w - g) / 2);
    Offset at(Offset u) => o + u * g;
    final fill = Paint()..color = _orange;

    // Links draw themselves from their first end over the first 60% of the animation. A partial quadratic curve is
    // itself a quadratic curve: control = lerp(start, control, k), end = the curve's point at k (de Casteljau).
    final k = (t / 0.6).clamp(0.0, 1.0);
    final link = Paint()
      ..color = _orange
      ..style = PaintingStyle.stroke
      ..strokeWidth = g * logoLineWidth
      ..strokeCap = StrokeCap.round;
    if (k > 0) {
      for (final (p0, c, p1) in logoLines) {
        final c1 = Offset.lerp(p0, c, k)!;
        final end = Offset.lerp(c1, Offset.lerp(c, p1, k)!, k)!;
        final a = at(p0), cc = at(c1), e = at(end);
        canvas.drawPath(Path()..moveTo(a.dx, a.dy)..quadraticBezierTo(cc.dx, cc.dy, e.dx, e.dy), link);
      }
    }
    // Crest, beak and tail flames fade in over 40-80%.
    final ft = ((t - 0.4) / 0.4).clamp(0.0, 1.0);
    if (ft > 0) {
      final fp = Paint()..color = _orange.withValues(alpha: ft);
      for (final (p0, c1, p1, c2) in logoFeathers) {
        final a = at(p0), b = at(c1), tip = at(p1), d = at(c2);
        canvas.drawPath(
            Path()
              ..moveTo(a.dx, a.dy)
              ..quadraticBezierTo(b.dx, b.dy, tip.dx, tip.dy)
              ..quadraticBezierTo(d.dx, d.dy, a.dx, a.dy)
              ..close(),
            fp);
      }
    }
    // Nodes pop in over the last part: nearest the centre first, then outwards; the eye last.
    for (final (c, r) in logoNodes) {
      final delay = (c - const Offset(0.5, 0.45)).distance * 0.3; // 0 .. ~0.2
      final nt = ((t - 0.45 - delay) / 0.35).clamp(0.0, 1.0);
      if (nt > 0) canvas.drawCircle(at(c), r * g * Curves.easeOutBack.transform(nt), fill);
    }
    final et = ((t - 0.8) / 0.2).clamp(0.0, 1.0);
    if (et > 0) canvas.drawCircle(at(logoEye.$1), logoEye.$2 * g * Curves.easeOutBack.transform(et), Paint()..color = _ember);
  }

  @override
  bool shouldRepaint(_LogoPainter old) => old.t != t;
}

/// Logo + wordmark, for the welcome and start screens.
class Wordmark extends StatelessWidget {
  const Wordmark({super.key, this.size = 36, this.animate = false});

  final double size;
  final bool animate;

  @override
  Widget build(BuildContext context) {
    return Row(mainAxisSize: MainAxisSize.min, children: [
      MeshLogo(size: size, animate: animate),
      const SizedBox(width: 12),
      Flexible(
        child: ExcludeSemantics(
          child: Text(kAppName,
              overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.titleLarge?.copyWith(fontSize: size * 0.6, fontWeight: FontWeight.w800)),
        ),
      ),
    ]);
  }
}
