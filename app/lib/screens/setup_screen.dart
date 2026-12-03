import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';

import '../engine/join_qr.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import 'scan_join_screen.dart';

/// Permissions + radio checks, device name, pairing code, and the role choice.
class SetupScreen extends StatefulWidget {
  const SetupScreen({super.key, required this.engine});

  final MeshEngine engine;

  @override
  State<SetupScreen> createState() => _SetupScreenState();
}

class _SetupScreenState extends State<SetupScreen> {
  DeviceStatus? _status;
  Timer? _poll;
  final _name = TextEditingController();
  // A fresh random code each time: a fixed default would let anyone with the app join (Phase 3).
  final _code = TextEditingController(text: _randomCode());
  bool _requireApproval = true;

  static String _randomCode() => (Random.secure().nextInt(900000) + 100000).toString();
  final _rounds = TextEditingController(text: '300000');

  @override
  void initState() {
    super.initState();
    _refresh();
    // Radios can be toggled from quick settings at any time, so keep re-checking.
    _poll = Timer.periodic(const Duration(seconds: 1), (_) => _refresh());
  }

  Future<void> _refresh() async {
    final s = await widget.engine.status();
    if (!mounted) return;
    setState(() {
      if (_name.text.isEmpty) _name.text = s.model.replaceAll(' ', '');
      _status = s;
    });
  }

  @override
  void dispose() {
    _poll?.cancel();
    _name.dispose();
    _code.dispose();
    _rounds.dispose();
    super.dispose();
  }

  bool get _codeOk => RegExp(r'^\d{6,}$').hasMatch(_code.text.trim());

  void _start(MeshRole role) {
    widget.engine.start(
      role: role,
      name: _name.text.trim(),
      pairingCode: _code.text.trim(),
      rounds: int.tryParse(_rounds.text) ?? 300000,
      requireApproval: _requireApproval,
    );
  }

  /// Feature #7: scan the coordinator's QR code, then join with the code it holds.
  Future<void> _scanAndJoin() async {
    final q = await Navigator.of(context).push<JoinQr>(MaterialPageRoute(builder: (_) => const ScanJoinScreen()));
    if (q == null || !mounted) return;
    setState(() => _code.text = q.code);
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Joining ${q.mesh.isEmpty ? 'the' : "${q.mesh}'s"} mesh')));
    _start(MeshRole.worker);
  }

  @override
  Widget build(BuildContext context) {
    final s = _status;
    return Scaffold(
      appBar: AppBar(title: const Text('DeviceMesh')),
      body: s == null
          ? const Center(child: CircularProgressIndicator())
          : ListView(
              padding: const EdgeInsets.all(16),
              children: [
                Text('This phone', style: Theme.of(context).textTheme.titleMedium),
                _Check('Permissions', s.missingPermissions.isEmpty,
                    s.missingPermissions.isEmpty ? 'granted' : '${s.missingPermissions.length} missing'),
                _Check('Bluetooth', s.bluetooth, s.bluetooth ? 'on' : 'off'),
                _Check('Wi-Fi', s.wifi, s.wifi ? 'on' : 'off'),
                if (s.locationNeeded) _Check('Location', s.location, s.location ? 'on' : 'off (needed on Android 12)'),
                const SizedBox(height: 8),
                Wrap(spacing: 8, children: [
                  if (s.missingPermissions.isNotEmpty)
                    FilledButton.tonal(onPressed: widget.engine.requestPermissions, child: const Text('Grant permissions')),
                  if (!s.bluetooth || !s.wifi)
                    FilledButton.tonal(onPressed: widget.engine.openRadioSettings, child: const Text('Open radio settings')),
                ]),
                const SizedBox(height: 16),
                TextField(controller: _name, decoration: const InputDecoration(labelText: 'Device name')),
                TextField(
                  controller: _code,
                  keyboardType: TextInputType.number,
                  onChanged: (_) => setState(() {}),
                  decoration: InputDecoration(
                    labelText: "Pairing code (workers type the coordinator's code)",
                    errorText: _codeOk ? null : 'At least 6 digits',
                    suffixIcon: IconButton(
                      tooltip: 'New random code',
                      icon: const Icon(Icons.refresh),
                      onPressed: () => setState(() => _code.text = _randomCode()),
                    ),
                  ),
                ),
                SwitchListTile(
                  contentPadding: EdgeInsets.zero,
                  title: const Text('Approve each phone that joins'),
                  subtitle: const Text('Coordinator only. Compare the 4-digit code on both screens.'),
                  value: _requireApproval,
                  onChanged: (v) => setState(() => _requireApproval = v),
                ),
                TextField(
                  controller: _rounds,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(labelText: 'Work per tile (hash rounds, same on every phone)'),
                ),
                const SizedBox(height: 24),
                FilledButton.icon(
                  onPressed: s.ready && _codeOk ? () => _start(MeshRole.coordinator) : null,
                  icon: const Icon(Icons.hub),
                  label: const Text('Start a mesh (coordinator)'),
                ),
                const SizedBox(height: 8),
                OutlinedButton.icon(
                  onPressed: s.ready && _codeOk ? () => _start(MeshRole.worker) : null,
                  icon: const Icon(Icons.memory),
                  label: const Text('Join a mesh (worker)'),
                ),
                const SizedBox(height: 8),
                FilledButton.tonalIcon(
                  onPressed: s.ready ? _scanAndJoin : null,
                  icon: const Icon(Icons.qr_code_scanner),
                  label: const Text('Join by QR code'),
                ),
                const SizedBox(height: 8),
                TextButton.icon(
                  onPressed: () => widget.engine.start(
                    role: MeshRole.coordinator,
                    name: _name.text.trim(),
                    pairingCode: _code.text.trim(),
                    rounds: int.tryParse(_rounds.text) ?? 300000,
                    requireApproval: false,
                    simulated: true,
                  ),
                  icon: const Icon(Icons.science_outlined),
                  label: const Text('Try the simulator (no other phones needed)'),
                ),
              ],
            ),
    );
  }
}

class _Check extends StatelessWidget {
  const _Check(this.label, this.ok, this.text);

  final String label;
  final bool ok;
  final String text;

  @override
  Widget build(BuildContext context) {
    return ListTile(
      dense: true,
      contentPadding: EdgeInsets.zero,
      leading: Icon(ok ? Icons.check_circle : Icons.error, color: ok ? Colors.green : Theme.of(context).colorScheme.error),
      title: Text(label),
      trailing: Text(text),
    );
  }
}
