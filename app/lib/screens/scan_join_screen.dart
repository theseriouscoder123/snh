import 'package:flutter/material.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../engine/join_qr.dart';
import '../ui/components.dart';

/// Feature #7: point the camera at the coordinator's QR code. Returns the [JoinQr] it found, [JoinQr.manual] if the
/// person chose to type the code instead, or null if they went back. Scanning is on the phone (ML Kit's barcode model
/// is bundled), so no internet is needed.
class ScanJoinScreen extends StatefulWidget {
  const ScanJoinScreen({super.key});

  @override
  State<ScanJoinScreen> createState() => _ScanJoinScreenState();
}

class _ScanJoinScreenState extends State<ScanJoinScreen> {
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

  @override
  void dispose() {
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
        if (_wrong == null) setState(() => _wrong = 'That QR code isn\'t a DeviceMesh invite.');
        continue;
      }
      _done = true;
      Navigator.of(context).pop(q);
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
          // Dim everything outside the frame, so it's obvious where the code goes.
          Positioned.fill(child: IgnorePointer(child: CustomPaint(painter: _FramePainter(window, s.primary)))),
          Positioned(
            left: kPagePadding,
            right: kPagePadding,
            top: window.bottom + 24,
            child: Semantics(
              liveRegion: true,
              child: Text(
                _wrong ?? 'Point at the QR code on the coordinator\'s Mesh tab. Hold steady about 20 cm away.',
                textAlign: TextAlign.center,
                style: text.bodyLarge?.copyWith(color: Colors.white),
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

class _FramePainter extends CustomPainter {
  _FramePainter(this.window, this.accent);

  final Rect window;
  final Color accent;

  @override
  void paint(Canvas canvas, Size size) {
    final r = RRect.fromRectAndRadius(window, const Radius.circular(24));
    final dim = Path()
      ..addRect(Offset.zero & size)
      ..addRRect(r)
      ..fillType = PathFillType.evenOdd;
    canvas.drawPath(dim, Paint()..color = Colors.black.withValues(alpha: 0.55));
    canvas.drawRRect(
        r,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 4
          ..color = accent);
  }

  @override
  bool shouldRepaint(_FramePainter old) => old.window != window || old.accent != accent;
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
