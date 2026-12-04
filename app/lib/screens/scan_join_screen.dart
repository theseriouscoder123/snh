import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../engine/join_qr.dart';
import '../ui/components.dart';
import '../ui/theme.dart';

/// Feature #7: point the camera at the coordinator's QR code. Returns the [JoinQr] it found, [JoinQr.manual] if the
/// person chose to type the code instead, or null if they went back. Scanning is on the phone (ML Kit's barcode model
/// is bundled), so no internet is needed.
class ScanJoinScreen extends StatefulWidget {
  const ScanJoinScreen({super.key});

  @override
  State<ScanJoinScreen> createState() => _ScanJoinScreenState();
}

class _ScanJoinScreenState extends State<ScanJoinScreen> with TickerProviderStateMixin {
  // Found in the 3 Dec phone session: scanning a screen took too long on a budget phone. A 720p stream and auto-zoom
  // give ML Kit enough pixels per QR module; QR-only detection skips the other formats.
  final _controller = MobileScannerController(
    formats: const [BarcodeFormat.qrCode],
    cameraResolution: const Size(1280, 720),
    autoZoom: true,
    detectionTimeoutMs: 150,
  );
  bool _done = false;
  String? _wrong;

  /// The scan line sweeping down and up the frame (purely visual: detection runs on every camera frame regardless).
  late final AnimationController _sweep = AnimationController(vsync: this, duration: const Duration(milliseconds: 2200));

  /// 0 -> 1 when an invite is found: the frame turns green and a tick appears, then the screen closes.
  late final AnimationController _found = AnimationController(vsync: this, duration: const Duration(milliseconds: 320));

  /// Flashes the frame red for a moment when a QR code that isn't an invite is seen.
  late final AnimationController _flash = AnimationController(vsync: this, duration: const Duration(milliseconds: 420));

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    // Respect Android's "remove animations": no moving line, just the frame.
    if (MediaQuery.of(context).disableAnimations) {
      _sweep.stop();
    } else if (!_sweep.isAnimating && !_done) {
      _sweep.repeat(reverse: true);
    }
  }

  @override
  void dispose() {
    _sweep.dispose();
    _found.dispose();
    _flash.dispose();
    _controller.dispose();
    super.dispose();
  }

  void _onDetect(BarcodeCapture capture) {
    if (_done) return;
    for (final b in capture.barcodes) {
      final raw = b.rawValue;
      if (raw == null) continue;
      final q = JoinQr.parse(raw);
      if (q == null) {
        if (_wrong == null) {
          setState(() => _wrong = 'That QR code isn\'t a PhoneNix invite.');
          _flash.forward(from: 0);
        }
        continue;
      }
      setState(() => _done = true);
      _sweep.stop();
      HapticFeedback.mediumImpact();
      // A short beat on the green tick, so the person sees the scan worked before the screen closes.
      _found.forward().then((_) => Future<void>.delayed(const Duration(milliseconds: 260))).then((_) {
        if (mounted) Navigator.of(context).pop(q);
      });
      return;
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    return Scaffold(
      backgroundColor: Colors.black,
      appBar: AppBar(
        backgroundColor: Colors.black,
        foregroundColor: Colors.white,
        title: const Text('Scan to join', style: TextStyle(color: Colors.white)),
        actions: [
          ValueListenableBuilder(
            valueListenable: _controller,
            builder: (context, state, _) => IconButton(
              tooltip: state.torchState == TorchState.on ? 'Turn torch off' : 'Turn torch on',
              icon: Icon(state.torchState == TorchState.on ? Icons.flash_on_rounded : Icons.flash_off_rounded),
              onPressed: state.torchState == TorchState.unavailable ? null : _controller.toggleTorch,
            ),
          ),
        ],
      ),
      body: LayoutBuilder(builder: (context, box) {
        final side = (box.maxWidth * 0.72).clamp(200.0, 320.0);
        final window = Rect.fromCenter(center: Offset(box.maxWidth / 2, box.maxHeight * 0.42), width: side, height: side);
        return Stack(children: [
          Positioned.fill(
            child: MobileScanner(
              controller: _controller,
              onDetect: _onDetect,
              errorBuilder: (context, error) => _CameraError(error: error),
            ),
          ),
          // Dim everything outside the frame, so it's obvious where the code goes; corners, scan line, result.
          Positioned.fill(
            child: IgnorePointer(
              child: AnimatedBuilder(
                animation: Listenable.merge([_sweep, _found, _flash]),
                builder: (context, _) => CustomPaint(
                  painter: _FramePainter(
                    window: window,
                    accent: s.primary,
                    success: MeshTokens.of(context).success,
                    error: s.error,
                    sweep: _sweep.isAnimating ? Curves.easeInOutSine.transform(_sweep.value) : null,
                    found: Curves.easeOutCubic.transform(_found.value),
                    flash: _flash.isAnimating ? 1 - _flash.value : 0,
                  ),
                ),
              ),
            ),
          ),
          // The tick when an invite is found.
          Positioned.fromRect(
            rect: window,
            child: IgnorePointer(
              child: Center(
                child: ScaleTransition(
                  scale: CurvedAnimation(parent: _found, curve: Curves.easeOutBack),
                  child: FadeTransition(
                    opacity: _found,
                    child: Container(
                      width: 72,
                      height: 72,
                      decoration: BoxDecoration(color: MeshTokens.of(context).success, shape: BoxShape.circle),
                      child: const Icon(Icons.check_rounded, size: 44, color: Colors.black),
                    ),
                  ),
                ),
              ),
            ),
          ),
          Positioned(
            left: kPagePadding,
            right: kPagePadding,
            top: window.bottom + 24,
            child: Semantics(
              liveRegion: true,
              child: AnimatedSwitcher(
                duration: const Duration(milliseconds: 200),
                child: Text(
                  _done
                      ? 'Invite found. Joining...'
                      : _wrong ?? 'Point at the QR code on the coordinator\'s Mesh tab. Hold steady about 20 cm away.',
                  key: ValueKey(_done ? 'done' : _wrong ?? 'hint'),
                  textAlign: TextAlign.center,
                  style: text.bodyLarge?.copyWith(color: Colors.white),
                ),
              ),
            ),
          ),
          Positioned(
            left: kPagePadding,
            right: kPagePadding,
            bottom: 24,
            child: SafeArea(
              top: false,
              child: OutlinedButton.icon(
                style: OutlinedButton.styleFrom(foregroundColor: Colors.white, side: const BorderSide(color: Colors.white70)),
                onPressed: () => Navigator.of(context).pop(JoinQr.manual),
                icon: const Icon(Icons.dialpad_rounded),
                label: const Text('Enter the code instead'),
              ),
            ),
          ),
        ]);
      }),
    );
  }
}

/// The viewfinder: dimmed surround, four corner brackets, a sweeping scan line with a soft glow, a red flash for a
/// wrong code and a green frame when an invite is found.
class _FramePainter extends CustomPainter {
  _FramePainter({
    required this.window,
    required this.accent,
    required this.success,
    required this.error,
    required this.sweep,
    required this.found,
    required this.flash,
  });

  final Rect window;
  final Color accent;
  final Color success;
  final Color error;

  /// 0..1 position of the scan line from the top of the frame, or null when it's hidden.
  final double? sweep;

  /// 0..1: how far the "found" animation is.
  final double found;

  /// 1 -> 0: the red flash fading out.
  final double flash;

  static const _radius = 24.0;

  @override
  void paint(Canvas canvas, Size size) {
    final r = RRect.fromRectAndRadius(window, const Radius.circular(_radius));
    final dim = Path()
      ..addRect(Offset.zero & size)
      ..addRRect(r)
      ..fillType = PathFillType.evenOdd;
    canvas.drawPath(dim, Paint()..color = Colors.black.withValues(alpha: 0.6));

    final color = Color.lerp(Color.lerp(accent, error, flash), success, found)!;

    // A faint full outline, then bold corner brackets on top.
    canvas.drawRRect(
        r,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.5
          ..color = Colors.white.withValues(alpha: 0.18 + 0.5 * found));
    final arm = window.width * 0.16;
    final corner = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 5
      ..strokeCap = StrokeCap.round
      ..color = color;
    // Each bracket is one path: an arm along the side, the rounded corner, an arm along the top/bottom.
    for (final (cx, cy) in const [(0, 0), (1, 0), (1, 1), (0, 1)]) {
      final x = cx == 0 ? window.left : window.right;
      final y = cy == 0 ? window.top : window.bottom;
      final dx = cx == 0 ? 1.0 : -1.0;
      final dy = cy == 0 ? 1.0 : -1.0;
      final p = Path()
        ..moveTo(x, y + dy * (_radius + arm))
        ..lineTo(x, y + dy * _radius)
        ..arcToPoint(Offset(x + dx * _radius, y), radius: const Radius.circular(_radius), clockwise: dx * dy > 0)
        ..lineTo(x + dx * (_radius + arm), y);
      canvas.drawPath(p, corner);
    }

    final t = sweep;
    if (t != null && found == 0) {
      const inset = 14.0;
      final y = window.top + inset + (window.height - 2 * inset) * t;
      final left = window.left + inset, right = window.right - inset;
      canvas.save();
      canvas.clipRRect(r);
      // Glow: a soft band fading out above and below the line.
      final glow = Rect.fromLTRB(left, y - 28, right, y + 28);
      canvas.drawRect(
          glow,
          Paint()
            ..shader = LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [accent.withValues(alpha: 0), accent.withValues(alpha: 0.22), accent.withValues(alpha: 0)],
            ).createShader(glow));
      // The line itself, brightest in the middle.
      final line = Rect.fromLTRB(left, y - 1.5, right, y + 1.5);
      canvas.drawRRect(
          RRect.fromRectAndRadius(line, const Radius.circular(2)),
          Paint()
            ..shader = LinearGradient(colors: [accent.withValues(alpha: 0), accent, accent.withValues(alpha: 0)])
                .createShader(line));
      canvas.restore();
    }
  }

  @override
  bool shouldRepaint(_FramePainter old) =>
      old.window != window || old.sweep != sweep || old.found != found || old.flash != flash || old.accent != accent;
}

class _CameraError extends StatelessWidget {
  const _CameraError({required this.error});

  final MobileScannerException error;

  @override
  Widget build(BuildContext context) {
    final denied = error.errorCode == MobileScannerErrorCode.permissionDenied;
    return ColoredBox(
      color: Colors.black,
      child: Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            const Icon(Icons.no_photography_rounded, color: Colors.white70, size: 48),
            const SizedBox(height: 12),
            Text(denied ? 'Camera access is off' : 'The camera couldn\'t start',
                style: Theme.of(context).textTheme.titleMedium?.copyWith(color: Colors.white)),
            const SizedBox(height: 6),
            Text(
              denied ? 'Allow the camera in Android settings, or type the code instead.' : 'Type the code instead.',
              textAlign: TextAlign.center,
              style: Theme.of(context).textTheme.bodyMedium?.copyWith(color: Colors.white70),
            ),
          ]),
        ),
      ),
    );
  }
}
