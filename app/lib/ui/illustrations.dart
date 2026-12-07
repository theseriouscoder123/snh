import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import 'theme.dart';

/// Infographic-style illustrations, drawn in code: sharp at any size, no image files, and they follow the theme.
/// Each one shows what the feature does in one picture (phones, links, data), using the same phone colours as the
/// live screens. Decorative: hidden from screen readers (the text next to them says the same thing).
enum Art { mesh, fractal, interpreter, photos, sensing, internet, plugins, trust, relay, scanner, chat, speakers, shrink, transcribe, video }

/// A rounded panel with a soft gradient and the illustration on top.
class ArtPanel extends StatelessWidget {
  const ArtPanel(this.art, {super.key, this.height = 140, this.radius = 18});

  final Art art;
  final double height;
  final double radius;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final dark = s.brightness == Brightness.dark;
    return ExcludeSemantics(
      child: ClipRRect(
        borderRadius: BorderRadius.circular(radius),
        child: Container(
          height: height,
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: dark
                  ? [Color.alphaBlend(s.primary.withValues(alpha: 0.10), s.surfaceContainerHigh), s.surfaceContainer]
                  : [Color.alphaBlend(s.primary.withValues(alpha: 0.10), s.surfaceContainerLowest), s.surfaceContainer],
            ),
          ),
          child: CustomPaint(size: Size.infinite, painter: _ArtPainter(art, _Palette.of(context))),
        ),
      ),
    );
  }
}

class _Palette {
  _Palette(this.s, this.tokens);

  final ColorScheme s;
  final MeshTokens tokens;

  static _Palette of(BuildContext context) => _Palette(Theme.of(context).colorScheme, MeshTokens.of(context));

  Color get primary => s.primary;
  Color get ink => s.onSurface;
  Color get muted => s.onSurfaceVariant;
  Color get line => s.outline.withValues(alpha: 0.55);
  Color get card => s.brightness == Brightness.dark ? s.surfaceContainerHighest : s.surfaceContainerLowest;
  Color get cardEdge => s.outlineVariant;
  Color phone(int i) => phonePalette[i % phonePalette.length];
}

class _ArtPainter extends CustomPainter {
  _ArtPainter(this.art, this.c);

  final Art art;
  final _Palette c;

  // Everything is drawn in a 320 × 140 design box, scaled to fit and centred.
  late double _k;
  late Offset _o;

  Offset p(double x, double y) => _o + Offset(x * _k, y * _k);
  double d(double v) => v * _k;

  @override
  void paint(Canvas canvas, Size size) {
    _k = math.min(size.width / 320, size.height / 140);
    _o = Offset((size.width - 320 * _k) / 2, (size.height - 140 * _k) / 2);
    switch (art) {
      case Art.mesh:
        _mesh(canvas);
      case Art.fractal:
        _fractal(canvas);
      case Art.interpreter:
        _interpreter(canvas);
      case Art.photos:
        _photos(canvas);
      case Art.sensing:
        _sensing(canvas);
      case Art.internet:
        _internet(canvas);
      case Art.plugins:
        _plugins(canvas);
      case Art.trust:
        _trust(canvas);
      case Art.relay:
        _relay(canvas);
      case Art.scanner:
        _scanner(canvas);
      case Art.chat:
        _chat(canvas);
      case Art.speakers:
        _speakers(canvas);
      case Art.shrink:
        _shrink(canvas);
      case Art.transcribe:
        _transcribe(canvas);
      case Art.video:
        _video(canvas);
    }
  }

  // ---------------- Primitives ----------------

  Paint fill(Color col) => Paint()..color = col;
  Paint stroke(Color col, double w) => Paint()
    ..color = col
    ..style = PaintingStyle.stroke
    ..strokeWidth = d(w)
    ..strokeCap = StrokeCap.round;

  /// A phone: rounded body, screen and a small camera dot.
  void phone(Canvas cv, Offset center, double h, Color body, {Color? screen, bool glow = false}) {
    final w = h * 0.56;
    final r = Rect.fromCenter(center: center, width: d(w), height: d(h));
    if (glow) cv.drawRRect(RRect.fromRectAndRadius(r.inflate(d(5)), Radius.circular(d(h * 0.2))), fill(body.withValues(alpha: 0.22)));
    cv.drawRRect(RRect.fromRectAndRadius(r, Radius.circular(d(h * 0.14))), fill(body));
    final scr = r.deflate(d(h * 0.07));
    cv.drawRRect(RRect.fromRectAndRadius(Rect.fromLTRB(scr.left, scr.top + d(h * 0.06), scr.right, scr.bottom), Radius.circular(d(h * 0.07))),
        fill(screen ?? const Color(0xFF111316).withValues(alpha: 0.82)));
    cv.drawCircle(Offset(r.center.dx, r.top + d(h * 0.075)), d(h * 0.025), fill(const Color(0xFF111316).withValues(alpha: 0.6)));
  }

  void icon(Canvas cv, IconData i, Offset center, double size, Color col) {
    final tp = TextPainter(
      text: TextSpan(
        text: String.fromCharCode(i.codePoint),
        style: TextStyle(fontFamily: i.fontFamily, package: i.fontPackage, fontSize: d(size), color: col, height: 1),
      ),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(cv, center - Offset(tp.width / 2, tp.height / 2));
  }

  void label(Canvas cv, String text, Offset center, double size, Color col, {FontWeight weight = FontWeight.w700, String? family}) {
    final tp = TextPainter(
      text: TextSpan(
        text: text,
        style: TextStyle(fontFamily: family ?? AppTheme.fontFamily, fontSize: d(size), color: col, fontWeight: weight, height: 1.1),
      ),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(cv, center - Offset(tp.width / 2, tp.height / 2));
  }

  /// A circle badge with an icon in it.
  void badge(Canvas cv, Offset center, double r, Color bg, IconData i, Color fg) {
    cv.drawCircle(center, d(r), fill(bg));
    icon(cv, i, center, r * 1.15, fg);
  }

  void dashed(Canvas cv, Offset a, Offset b, Paint paint, {double dash = 5, double gap = 4}) {
    final len = (b - a).distance;
    final dir = (b - a) / len;
    for (var t = 0.0; t < len; t += d(dash + gap)) {
      cv.drawLine(a + dir * t, a + dir * math.min(t + d(dash), len), paint);
    }
  }

  /// Small dots travelling along a link (static snapshot of "data on the move").
  void flow(Canvas cv, Offset a, Offset b, Color col, {int n = 3}) {
    for (var i = 1; i <= n; i++) {
      cv.drawCircle(Offset.lerp(a, b, i / (n + 1))!, d(2.6), fill(col));
    }
  }

  RRect card(Rect r, double radius) => RRect.fromRectAndRadius(r, Radius.circular(d(radius)));

  // ---------------- Illustrations ----------------

  /// Hub phone in the middle, five phones around it, rings and data flowing out.
  void _mesh(Canvas cv) {
    final hub = p(160, 66);
    for (final rr in [40.0, 64.0]) {
      cv.drawCircle(hub, d(rr), stroke(c.line.withValues(alpha: 0.35), 1.2));
    }
    final spots = [p(76, 34), p(244, 34), p(52, 96), p(268, 96), p(160, 118)];
    for (var i = 0; i < spots.length; i++) {
      cv.drawLine(hub, spots[i], stroke(c.line, 1.6));
      flow(cv, hub, spots[i], c.primary, n: 2);
    }
    for (var i = 0; i < spots.length; i++) {
      phone(cv, spots[i], 30, c.phone(i));
    }
    phone(cv, hub, 46, c.primary, glow: true);
  }

  /// One image cut into tiles, each outlined in the colour of the phone that drew it.
  void _fractal(Canvas cv) {
    const cols = 6, rows = 4;
    const tile = 22.0, gap = 3.0;
    final origin = p(34, 22);
    final owners = [0, 1, 1, 2, 0, 3, 2, 0, 1, 1, 0, 2, 3, 0, 2, 0, 1, 3, 0, 1, 2, 0, 3, 1];
    for (var y = 0; y < rows; y++) {
      for (var x = 0; x < cols; x++) {
        final i = y * cols + x;
        final r = Rect.fromLTWH(origin.dx + d(x * (tile + gap)), origin.dy + d(y * (tile + gap)), d(tile), d(tile));
        // Fractal-ish fill: the colour band depends on the distance to a point on the set's edge.
        final dx = (x - 3.6) / 3, dy = (y - 1.4) / 2;
        final band = (255 * (1 - math.min(1.0, math.sqrt(dx * dx + dy * dy)))).round().clamp(20, 250);
        final col = Color(0xFF000000 | fractalPalette[band]);
        cv.drawRRect(card(r, 4), fill(col));
        if (i % 3 != 2) cv.drawRRect(card(r.deflate(d(1)), 4), stroke(c.phone(owners[i]), 2));
      }
    }
    // The phones drawing it.
    for (var i = 0; i < 3; i++) {
      final ph = p(232 + i * 30.0, 88 - (i == 1 ? 18 : 0));
      phone(cv, ph, 40, c.phone(i));
      flow(cv, ph - Offset(d(18), 0), p(190, 50 + i * 16.0), c.phone(i), n: 2);
    }
  }

  /// Hindi in, English out, through four steps on four phones.
  void _interpreter(Canvas cv) {
    void bubble(Rect r, String text, Color bg, Color fg, {required bool tailLeft}) {
      cv.drawRRect(card(r, 12), fill(bg));
      final tail = Path();
      if (tailLeft) {
        tail
          ..moveTo(r.left + d(14), r.bottom - d(1))
          ..lineTo(r.left + d(8), r.bottom + d(9))
          ..lineTo(r.left + d(26), r.bottom - d(1));
      } else {
        tail
          ..moveTo(r.right - d(14), r.bottom - d(1))
          ..lineTo(r.right - d(8), r.bottom + d(9))
          ..lineTo(r.right - d(26), r.bottom - d(1));
      }
      cv.drawPath(tail, fill(bg));
      label(cv, text, r.center, 15, fg);
    }

    bubble(Rect.fromLTWH(p(18, 16).dx, p(18, 16).dy, d(92), d(34)), 'नमस्ते', c.card, c.ink, tailLeft: true);
    bubble(Rect.fromLTWH(p(210, 16).dx, p(210, 16).dy, d(92), d(34)), 'Hello', c.primary, c.s.onPrimary, tailLeft: false);
    final steps = [Icons.mic_rounded, Icons.text_fields_rounded, Icons.translate_rounded, Icons.volume_up_rounded];
    final y = 98.0;
    final xs = [52.0, 124.0, 196.0, 268.0];
    for (var i = 0; i < 3; i++) {
      cv.drawLine(p(xs[i] + 18, y), p(xs[i + 1] - 18, y), stroke(c.line, 2));
      flow(cv, p(xs[i] + 18, y), p(xs[i + 1] - 18, y), c.primary, n: 2);
    }
    for (var i = 0; i < 4; i++) {
      final ctr = p(xs[i], y);
      cv.drawCircle(ctr, d(19), fill(c.phone(i)));
      icon(cv, steps[i], ctr, 20, const Color(0xFF111316));
      label(cv, '${i + 1}', p(xs[i] + 15, y - 15), 9, c.ink, family: AppTheme.monoFamily);
    }
  }

  /// A photo being triaged: face pixelated, labels found on it, text pulled out.
  void _photos(Canvas cv) {
    void photo(Rect r, double angle, Color sky) {
      cv.save();
      cv.translate(r.center.dx, r.center.dy);
      cv.rotate(angle);
      final local = Rect.fromCenter(center: Offset.zero, width: r.width, height: r.height);
      cv.drawRRect(card(local.inflate(d(5)), 10), fill(c.card));
      cv.drawRRect(card(local, 6), fill(sky));
      cv.drawCircle(local.topRight + Offset(-d(16), d(14)), d(7), fill(const Color(0xFFFFD27A)));
      final hills = Path()
        ..moveTo(local.left, local.bottom)
        ..lineTo(local.left + local.width * 0.35, local.top + local.height * 0.45)
        ..lineTo(local.left + local.width * 0.55, local.top + local.height * 0.7)
        ..lineTo(local.left + local.width * 0.75, local.top + local.height * 0.4)
        ..lineTo(local.right, local.bottom)
        ..close();
      cv.drawPath(hills, fill(const Color(0xFF1C5A4A)));
      cv.restore();
    }

    photo(Rect.fromLTWH(p(30, 30).dx, p(30, 30).dy, d(84), d(66)), -0.10, const Color(0xFF3B6FA8));
    photo(Rect.fromLTWH(p(70, 40).dx, p(70, 40).dy, d(96), d(74)), 0.06, const Color(0xFF5A86C2));
    // A person on the front photo, face pixelated (feature #4: blurred before it leaves the phone).
    final tones = [const Color(0xFFC98E6B), const Color(0xFFB07A5A), const Color(0xFFD9A383), const Color(0xFF9C6A4E)];
    for (var i = 0; i < 3; i++) {
      for (var j = 0; j < 3; j++) {
        cv.drawRect(Rect.fromLTWH(p(132 + i * 7.0, 50 + j * 7.0).dx, p(132 + i * 7.0, 50 + j * 7.0).dy, d(7), d(7)),
            fill(tones[(i * 2 + j) % tones.length]));
      }
    }
    cv.drawRRect(card(Rect.fromLTWH(p(130, 72).dx, p(130, 72).dy, d(25), d(26)), 6), fill(c.phone(4)));
    // Scan line across the front photo.
    cv.drawLine(p(64, 74), p(172, 80), stroke(c.primary, 2.4));
    // Results: label chips + extracted text.
    void chip(Offset at, String text, Color dot) {
      final r = Rect.fromLTWH(at.dx, at.dy, d(98), d(22));
      cv.drawRRect(card(r, 11), fill(c.card));
      cv.drawRRect(card(r, 11), stroke(c.cardEdge, 1));
      cv.drawCircle(Offset(r.left + d(12), r.center.dy), d(4), fill(dot));
      label(cv, text, Offset(r.center.dx + d(6), r.center.dy), 11.5, c.ink);
    }

    chip(p(196, 22), 'Flood  88%', c.phone(0));
    chip(p(196, 50), 'Road  92%', c.phone(1));
    chip(p(196, 78), 'Face blurred', c.phone(2));
    final t = Rect.fromLTWH(p(196, 106).dx, p(196, 106).dy, d(98), d(22));
    cv.drawRRect(card(t, 6), fill(c.primary.withValues(alpha: 0.16)));
    label(cv, '“ROAD CLOSED”', t.center, 10.5, c.ink, family: AppTheme.monoFamily);
  }

  /// Every phone as a sensor: sound, light and motion readings flowing to one view.
  void _sensing(Canvas cv) {
    final ctr = p(160, 72);
    for (final r in [26.0, 42.0, 58.0]) {
      cv.drawCircle(ctr, d(r), stroke(c.primary.withValues(alpha: 0.45 - r / 200), 2));
    }
    phone(cv, ctr, 44, c.primary, glow: true);
    final sats = [
      (p(58, 42), Icons.graphic_eq_rounded, c.phone(0), 0.7),
      (p(262, 42), Icons.light_mode_rounded, c.phone(3), 0.45),
      (p(70, 112), Icons.vibration_rounded, c.phone(2), 0.85),
      (p(250, 112), Icons.photo_camera_rounded, c.phone(5), 0.6),
    ];
    for (final (at, ic, col, level) in sats) {
      dashed(cv, at, ctr, stroke(c.line, 1.4));
      badge(cv, at, 16, col, ic, const Color(0xFF111316));
      // A little meter under each reading.
      final m = Rect.fromLTWH(at.dx - d(16), at.dy + d(20), d(32), d(4));
      cv.drawRRect(card(m, 2), fill(c.line.withValues(alpha: 0.4)));
      cv.drawRRect(card(Rect.fromLTWH(m.left, m.top, m.width * level, m.height), 2), fill(col));
    }
  }

  /// One phone online; the others reach the internet through it.
  void _internet(Canvas cv) {
    final gateway = p(160, 82);
    final globe = p(160, 24);
    dashed(cv, gateway - Offset(0, d(22)), globe + Offset(0, d(16)), stroke(c.primary, 2));
    badge(cv, globe, 16, c.primary, Icons.public_rounded, c.s.onPrimary);
    final others = [p(66, 66), p(254, 66), p(92, 124), p(228, 124)];
    for (var i = 0; i < others.length; i++) {
      cv.drawLine(others[i], gateway, stroke(c.line, 1.6));
      flow(cv, others[i], gateway, c.phone(i + 1), n: 2);
    }
    for (var i = 0; i < others.length; i++) {
      phone(cv, others[i], 30, c.phone(i + 1));
      cv.drawCircle(others[i] + Offset(d(12), -d(14)), d(7), fill(c.card));
      icon(cv, Icons.wifi_off_rounded, others[i] + Offset(d(12), -d(14)), 9, c.muted);
    }
    phone(cv, gateway, 44, c.phone(0), glow: true);
    cv.drawCircle(gateway + Offset(d(16), -d(20)), d(8), fill(c.tokens.success));
    icon(cv, Icons.wifi_rounded, gateway + Offset(d(16), -d(20)), 11, const Color(0xFF111316));
  }

  /// Feature #10: an SOS hops from a phone with no signal to the one that has signal, and out as a text.
  void _relay(Canvas cv) {
    final sos = p(52, 96), mid = p(132, 70), out = p(212, 92), home = p(282, 36);
    cv.drawLine(sos, mid, stroke(c.line, 1.6));
    cv.drawLine(mid, out, stroke(c.line, 1.6));
    flow(cv, sos, mid, c.phone(2), n: 2);
    flow(cv, mid, out, c.phone(2), n: 2);
    dashed(cv, out + Offset(d(14), -d(20)), home - Offset(d(12), -d(10)), stroke(c.tokens.success, 2));
    phone(cv, sos, 34, c.phone(2));
    badge(cv, sos + Offset(d(14), -d(20)), 9, c.s.error, Icons.sos_rounded, c.s.onError);
    phone(cv, mid, 30, c.phone(1));
    cv.drawCircle(mid + Offset(d(12), -d(16)), d(7), fill(c.card));
    icon(cv, Icons.signal_cellular_off_rounded, mid + Offset(d(12), -d(16)), 9, c.muted);
    phone(cv, out, 44, c.phone(0), glow: true);
    cv.drawCircle(out + Offset(d(16), -d(20)), d(8), fill(c.tokens.success));
    icon(cv, Icons.signal_cellular_alt_rounded, out + Offset(d(16), -d(20)), 11, const Color(0xFF111316));
    // The text arriving at home.
    final env = Rect.fromCenter(center: p(250, 64), width: d(26), height: d(18));
    cv.drawRRect(card(env, 4), fill(c.card));
    cv.drawRRect(card(env, 4), stroke(c.cardEdge, 1.2));
    icon(cv, Icons.sms_rounded, env.center, 12, c.tokens.success);
    badge(cv, home, 15, c.primary, Icons.home_rounded, c.s.onPrimary);
  }

  /// A shadowy photo of a page goes in, strips cleaned by different phones, and a clean searchable PDF comes out.
  void _scanner(Canvas cv) {
    // The photo: a tilted page in uneven light.
    cv.save();
    final photoCtr = p(70, 72);
    cv.translate(photoCtr.dx, photoCtr.dy);
    cv.rotate(-0.12);
    final ph = Rect.fromCenter(center: Offset.zero, width: d(70), height: d(92));
    cv.drawRRect(card(ph, 5), Paint()
      ..shader = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [const Color(0xFFD8CFBF), const Color(0xFF8E8676)],
      ).createShader(ph));
    for (var i = 0; i < 6; i++) {
      final y = ph.top + d(16 + i * 12.0);
      cv.drawLine(Offset(ph.left + d(10), y), Offset(ph.right - d(i.isEven ? 12 : 22), y), stroke(const Color(0xFF4A4438).withValues(alpha: 0.7), 2.4));
    }
    cv.restore();
    icon(cv, Icons.photo_camera_rounded, p(34, 22), 16, c.muted);
    // Strips on their way, each in the colour of the phone that cleans it.
    for (var i = 0; i < 3; i++) {
      final y = 46.0 + i * 20;
      final r = Rect.fromLTWH(p(126, y).dx, p(126, y).dy, d(52), d(12));
      cv.drawRRect(card(r, 3), fill(c.card));
      cv.drawRRect(card(r, 3), stroke(c.phone(i), 2));
      flow(cv, p(112, y + 6), p(124, y + 6), c.phone(i), n: 1);
      flow(cv, p(180, y + 6), p(204, y + 6), c.phone(i), n: 2);
    }
    // The clean page out: crisp lines, a PDF tag and search.
    final out = Rect.fromCenter(center: p(250, 72), width: d(70), height: d(92));
    cv.drawRRect(card(out.inflate(d(4)), 8), fill(c.primary.withValues(alpha: 0.18)));
    cv.drawRRect(card(out, 5), fill(const Color(0xFFFAFAF7)));
    for (var i = 0; i < 6; i++) {
      final y = out.top + d(16 + i * 12.0);
      cv.drawLine(Offset(out.left + d(10), y), Offset(out.right - d(i.isEven ? 12 : 22), y), stroke(const Color(0xFF15171A), 2.4));
    }
    // One word found by search.
    cv.drawRRect(card(Rect.fromLTWH(out.left + d(8), out.top + d(33), d(30), d(10)), 2), fill(c.primary.withValues(alpha: 0.45)));
    final tag = Rect.fromLTWH(out.left - d(8), out.bottom - d(22), d(30), d(15));
    cv.drawRRect(card(tag, 4), fill(c.s.error));
    label(cv, 'PDF', tag.center, 9, c.s.onError, family: AppTheme.monoFamily);
    badge(cv, out.topRight + Offset(d(2), d(2)), 12, c.primary, Icons.search_rounded, c.s.onPrimary);
  }

  /// A message hops phone to phone, reaching a phone out of the first one's range.
  void _chat(Canvas cv) {
    final a = p(48, 94), b = p(160, 82), e = p(272, 94);
    cv.drawLine(a, b, stroke(c.line, 1.6));
    cv.drawLine(b, e, stroke(c.line, 1.6));
    flow(cv, a, b, c.phone(0), n: 3);
    flow(cv, b, e, c.phone(0), n: 3);
    // Range of the first phone: the last one is outside it.
    cv.drawCircle(a, d(88), stroke(c.line.withValues(alpha: 0.35), 1.2));
    phone(cv, a, 38, c.phone(0));
    phone(cv, b, 38, c.phone(1));
    phone(cv, e, 38, c.phone(2), glow: true);
    // Bubbles: a message going out, a photo arriving.
    void bubble(Rect r, Color bg, {required bool tailLeft}) {
      cv.drawRRect(card(r, 10), fill(bg));
      final x = tailLeft ? r.left + d(12) : r.right - d(12);
      cv.drawPath(
          Path()
            ..moveTo(x - d(5), r.bottom - d(1))
            ..lineTo(x + (tailLeft ? -d(4) : d(4)), r.bottom + d(8))
            ..lineTo(x + d(5), r.bottom - d(1)),
          fill(bg));
    }

    final out = Rect.fromLTWH(p(20, 18).dx, p(20, 18).dy, d(82), d(30));
    bubble(out, c.primary, tailLeft: true);
    for (var i = 0; i < 2; i++) {
      cv.drawLine(Offset(out.left + d(10), out.top + d(11 + i * 9.0)), Offset(out.right - d(i == 0 ? 12 : 30), out.top + d(11 + i * 9.0)),
          stroke(c.s.onPrimary.withValues(alpha: 0.85), 2.4));
    }
    final got = Rect.fromLTWH(p(214, 14).dx, p(214, 14).dy, d(86), d(38));
    bubble(got, c.card, tailLeft: false);
    cv.drawRRect(card(got, 10), stroke(c.cardEdge, 1));
    icon(cv, Icons.image_rounded, Offset(got.left + d(18), got.center.dy), 20, c.phone(3));
    label(cv, '2 hops', Offset(got.left + d(56), got.center.dy), 11, c.ink, family: AppTheme.monoFamily);
    badge(cv, b + Offset(0, -d(32)), 10, c.card, Icons.call_split_rounded, c.muted);
  }

  /// Three phones playing one track at the same moment, kept in step by one shared clock.
  void _speakers(Canvas cv) {
    final clock = p(160, 26);
    final xs = [70.0, 160.0, 250.0];
    for (var i = 0; i < 3; i++) {
      final ph = p(xs[i], 96);
      dashed(cv, clock + Offset(0, d(14)), ph - Offset(0, d(24)), stroke(c.line, 1.4));
      // Sound waves on both sides, the same on every phone (they play in step).
      for (final r in [22.0, 30.0]) {
        final rect = Rect.fromCircle(center: ph, radius: d(r));
        cv.drawArc(rect, -0.6, 1.2, false, stroke(c.phone(i).withValues(alpha: 0.9 - r / 60), 2.2));
        cv.drawArc(rect, math.pi - 0.6, 1.2, false, stroke(c.phone(i).withValues(alpha: 0.9 - r / 60), 2.2));
      }
      phone(cv, ph, 40, c.phone(i), glow: i == 1);
      icon(cv, Icons.music_note_rounded, ph + Offset(0, d(3)), 14, Colors.white.withValues(alpha: 0.9));
    }
    badge(cv, clock, 14, c.primary, Icons.schedule_rounded, c.s.onPrimary);
    // The beat they share.
    final bar = Rect.fromLTWH(p(198, 18).dx, p(198, 18).dy, d(94), d(18));
    cv.drawRRect(card(bar, 9), fill(c.card));
    cv.drawRRect(card(bar, 9), stroke(c.cardEdge, 1));
    label(cv, 'in step', bar.center, 10.5, c.ink, family: AppTheme.monoFamily);
  }

  /// A stack of big photos goes in, each phone shrinks some, a stack of small ones comes out.
  void _shrink(Canvas cv) {
    void photo(Rect r, Color sky) {
      cv.drawRRect(card(r.inflate(d(3)), 6), fill(c.card));
      cv.drawRRect(card(r, 4), fill(sky));
      cv.drawPath(
          Path()
            ..moveTo(r.left, r.bottom)
            ..lineTo(r.left + r.width * 0.4, r.top + r.height * 0.45)
            ..lineTo(r.left + r.width * 0.65, r.top + r.height * 0.7)
            ..lineTo(r.right, r.top + r.height * 0.35)
            ..lineTo(r.right, r.bottom)
            ..close(),
          fill(const Color(0xFF1C5A4A)));
    }

    for (var i = 2; i >= 0; i--) {
      photo(Rect.fromLTWH(p(22 + i * 8.0, 26 + i * 8.0).dx, p(22 + i * 8.0, 26 + i * 8.0).dy, d(76), d(58)), [const Color(0xFF3B6FA8), const Color(0xFF5A86C2), const Color(0xFF7C9FD0)][i]);
    }
    label(cv, '4 MB', p(68, 116), 11, c.muted, family: AppTheme.monoFamily);
    for (var i = 0; i < 3; i++) {
      final ph = p(160, 34 + i * 34.0);
      flow(cv, p(120, 70), ph - Offset(d(14), 0), c.phone(i), n: 2);
      phone(cv, ph, 28, c.phone(i));
      flow(cv, ph + Offset(d(14), 0), p(214, 70), c.phone(i), n: 2);
    }
    for (var i = 0; i < 3; i++) {
      photo(Rect.fromLTWH(p(226 + i * 22.0, 56 + (i == 1 ? -8 : 0)).dx, p(226 + i * 22.0, 56 + (i == 1 ? -8 : 0)).dy, d(26), d(20)), const Color(0xFF5A86C2));
    }
    label(cv, '300 KB', p(262, 104), 11, c.ink, family: AppTheme.monoFamily);
  }

  /// A long sound wave cut at its quiet moments; each piece goes to a phone and comes back as lines of text.
  void _transcribe(Canvas cv) {
    final y = 36.0;
    final rnd = math.Random(7);
    final cuts = [0.0, 96.0, 188.0, 280.0];
    for (var x = 20.0; x < 300; x += 4) {
      final quiet = cuts.any((cx) => (x - 20 - cx).abs() < 6);
      final h = quiet ? 1.5 : 4 + rnd.nextDouble() * 14;
      final seg = cuts.lastIndexWhere((cx) => x - 20 >= cx).clamp(0, 2);
      cv.drawLine(p(x, y - h), p(x, y + h), stroke(c.phone(seg), 2.2));
    }
    for (final cx in cuts.skip(1).take(2)) {
      dashed(cv, p(20 + cx, 10), p(20 + cx, 62), stroke(c.muted, 1.2), dash: 3, gap: 3);
    }
    for (var i = 0; i < 3; i++) {
      final at = p(66 + i * 92.0, 98);
      flow(cv, p(66 + i * 92.0, 58), at - Offset(0, d(18)), c.phone(i), n: 1);
      cv.drawRRect(card(Rect.fromCenter(center: at, width: d(78), height: d(30)), 6), fill(c.card));
      cv.drawRRect(card(Rect.fromCenter(center: at, width: d(78), height: d(30)), 6), stroke(c.phone(i), 1.6));
      for (var l = 0; l < 2; l++) {
        cv.drawLine(at + Offset(-d(30), d(-6 + l * 10.0)), at + Offset(d(l == 0 ? 30 : 14), d(-6 + l * 10.0)), stroke(c.ink.withValues(alpha: 0.75), 2.2));
      }
    }
    label(cv, '[00:30]', p(158, 128), 10.5, c.primary, family: AppTheme.monoFamily);
  }

  /// A film strip cut into segments, each re-encoded by a phone, joined back smaller.
  void _video(Canvas cv) {
    final strip = Rect.fromLTWH(p(18, 22).dx, p(18, 22).dy, d(284), d(36));
    cv.drawRRect(card(strip, 6), fill(const Color(0xFF1B1F24)));
    for (var i = 0; i < 6; i++) {
      final f = Rect.fromLTWH(strip.left + d(8 + i * 46.0), strip.top + d(7), d(40), d(22));
      cv.drawRRect(card(f, 3), fill(c.phone(i ~/ 2).withValues(alpha: 0.85)));
    }
    for (var x = 0; x < 28; x++) {
      cv.drawRect(Rect.fromLTWH(strip.left + d(4 + x * 10.0), strip.top + d(2), d(5), d(3)), fill(const Color(0xFF6B7280)));
      cv.drawRect(Rect.fromLTWH(strip.left + d(4 + x * 10.0), strip.bottom - d(5), d(5), d(3)), fill(const Color(0xFF6B7280)));
    }
    for (var i = 0; i < 3; i++) {
      final ph = p(64 + i * 96.0, 100);
      flow(cv, p(64 + i * 96.0, 62), ph - Offset(0, d(20)), c.phone(i), n: 2);
      phone(cv, ph, 34, c.phone(i));
    }
    badge(cv, p(292, 104), 13, c.primary, Icons.compress_rounded, c.s.onPrimary);
  }

  /// A signed plugin snapping into a phone, checked by a shield.
  void _plugins(Canvas cv) {
    final ph = p(210, 72);
    phone(cv, ph, 96, c.phone(0));
    // Slot on the phone's screen where the plugin lands.
    final slot = Rect.fromCenter(center: ph + Offset(0, d(8)), width: d(34), height: d(34));
    cv.drawRRect(card(slot, 8), stroke(c.primary.withValues(alpha: 0.8), 2));
    // The plugin, travelling in.
    dashed(cv, p(88, 72), ph - Offset(d(22), 0), stroke(c.line, 1.6));
    final piece = p(84, 72);
    cv.drawRRect(card(Rect.fromCenter(center: piece, width: d(56), height: d(56)), 14), fill(c.primary));
    icon(cv, Icons.extension_rounded, piece, 34, c.s.onPrimary);
    // Checks: signature + sandbox.
    badge(cv, p(52, 30), 13, c.tokens.success, Icons.verified_rounded, const Color(0xFF111316));
    badge(cv, p(52, 114), 13, c.s.tertiary, Icons.lock_rounded, const Color(0xFF111316));
    badge(cv, p(262, 28), 13, c.tokens.success, Icons.check_rounded, const Color(0xFF111316));
  }

  /// You decide when this phone helps: battery, CPU and pause.
  void _trust(Canvas cv) {
    final ctr = p(160, 72);
    // Shield.
    final sh = Path()
      ..moveTo(ctr.dx, ctr.dy - d(52))
      ..lineTo(ctr.dx + d(40), ctr.dy - d(36))
      ..quadraticBezierTo(ctr.dx + d(40), ctr.dy + d(28), ctr.dx, ctr.dy + d(54))
      ..quadraticBezierTo(ctr.dx - d(40), ctr.dy + d(28), ctr.dx - d(40), ctr.dy - d(36))
      ..close();
    cv.drawPath(sh, fill(c.primary.withValues(alpha: 0.18)));
    cv.drawPath(sh, stroke(c.primary, 2.4));
    phone(cv, ctr + Offset(0, d(2)), 50, c.primary);
    void gauge(Offset at, IconData ic, double level, Color col) {
      badge(cv, at, 16, col, ic, const Color(0xFF111316));
      final m = Rect.fromLTWH(at.dx - d(22), at.dy + d(22), d(44), d(5));
      cv.drawRRect(card(m, 3), fill(c.line.withValues(alpha: 0.4)));
      cv.drawRRect(card(Rect.fromLTWH(m.left, m.top, m.width * level, m.height), 3), fill(col));
    }

    gauge(p(58, 46), Icons.battery_5_bar_rounded, 0.7, c.tokens.success);
    gauge(p(262, 46), Icons.memory_rounded, 0.5, c.phone(0));
    gauge(p(70, 108), Icons.thermostat_rounded, 0.3, c.tokens.warning);
    gauge(p(250, 108), Icons.pause_rounded, 1, c.phone(5));
  }

  @override
  bool shouldRepaint(_ArtPainter old) => old.art != art || old.c.s != c.s;
}

/// Top of a feature screen: the illustration and a one-line tagline.
class FeatureHeader extends StatelessWidget {
  const FeatureHeader(this.art, this.tagline, {super.key});

  final Art art;
  final String tagline;

  @override
  Widget build(BuildContext context) {
    return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
      ArtPanel(art, height: 150),
      const SizedBox(height: 14),
      Text(tagline, style: Theme.of(context).textTheme.bodyLarge?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant)),
      const SizedBox(height: 8),
    ]);
  }
}
