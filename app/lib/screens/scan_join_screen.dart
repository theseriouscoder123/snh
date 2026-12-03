import 'package:flutter/material.dart';
import 'package:mobile_scanner/mobile_scanner.dart';

import '../engine/join_qr.dart';

/// Feature #7: point the camera at the coordinator's QR code. Returns the [JoinQr] it found (or null if cancelled).
/// Scanning happens on the phone (ML Kit barcode model bundled in the app): no internet needed.
class ScanJoinScreen extends StatefulWidget {
  const ScanJoinScreen({super.key});

  @override
  State<ScanJoinScreen> createState() => _ScanJoinScreenState();
}

class _ScanJoinScreenState extends State<ScanJoinScreen> {
  final _controller = MobileScannerController(formats: const [BarcodeFormat.qrCode]);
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
        setState(() => _wrong = 'That QR code is not a DeviceMesh join code.');
        continue;
      }
      _done = true;
      Navigator.of(context).pop(q);
      return;
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Scan to join')),
      body: Column(children: [
        Expanded(child: MobileScanner(controller: _controller, onDetect: _onDetect)),
        Padding(
          padding: const EdgeInsets.all(16),
          child: Text(_wrong ?? 'Point the camera at the QR code on the coordinator\'s screen.'),
        ),
      ]),
    );
  }
}
