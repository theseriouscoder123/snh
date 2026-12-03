import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';

/// Feature #9: the owner decides when this phone helps the mesh, and sees everything it ran.
class TrustScreen extends StatelessWidget {
  const TrustScreen({super.key, required this.engine, required this.initial});

  final MeshEngine engine;
  final MeshState initial;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: engine.states,
      initialData: initial,
      builder: (context, snap) {
        final s = snap.data ?? initial;
        final t = s.trust;
        final title = Theme.of(context).textTheme.titleMedium;
        void set(TrustSettings n) => engine.setTrust(n);
        return Scaffold(
          appBar: AppBar(title: const Text('Trust controls')),
          body: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              Card(
                color: s.pausedReason == null
                    ? Colors.green.withValues(alpha: 0.12)
                    : Colors.orange.withValues(alpha: 0.18),
                child: ListTile(
                  leading: Icon(
                    s.pausedReason == null
                        ? Icons.volunteer_activism
                        : Icons.pause_circle,
                  ),
                  title: Text(
                    s.pausedReason == null
                        ? 'This phone is helping the mesh'
                        : 'Not taking work: ${s.pausedReason}',
                  ),
                  subtitle: Text(
                    'Checked on this phone at every heartbeat (once a second). '
                    'The coordinator only sees "paused" and the reason.${_thermalText(s.thermal)}',
                  ),
                ),
              ),
              SwitchListTile(
                title: const Text('Pause sharing'),
                subtitle: const Text(
                  'Tasks already running finish; no new ones arrive.',
                ),
                value: t.pausedByUser,
                onChanged: (v) => set(t.copyWith(pausedByUser: v)),
              ),
              SwitchListTile(
                title: const Text('Only while charging'),
                value: t.chargingOnly,
                onChanged: (v) => set(t.copyWith(chargingOnly: v)),
              ),
              ListTile(
                title: Text('Battery floor: ${t.batteryFloorPct}%'),
                subtitle: Slider(
                  value: t.batteryFloorPct.toDouble(),
                  max: 50,
                  divisions: 10,
                  label: '${t.batteryFloorPct}%',
                  onChanged: (v) => set(t.copyWith(batteryFloorPct: v.round())),
                ),
              ),
              ListTile(
                title: Text(
                  t.cpuCapPct == 100
                      ? 'CPU for the mesh: no limit'
                      : 'CPU for the mesh: ${t.cpuCapPct}% of the time',
                ),
                subtitle: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Slider(
                      value: t.cpuCapPct.toDouble(),
                      min: 25,
                      max: 100,
                      divisions: 3,
                      label: '${t.cpuCapPct}%',
                      onChanged: (v) => set(t.copyWith(cpuCapPct: v.round())),
                    ),
                    const Text(
                      'After each task the phone rests in proportion, so the scheduler sees it as slower and '
                      'sends it less. When the phone gets warm, the cap drops to 50%; when it gets hot, it stops.',
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 16),
              Text(
                'What ran on this phone (${s.tasksRunHere} task${s.tasksRunHere == 1 ? '' : 's'} this session)',
                style: title,
              ),
              const Text(
                'Every task this phone ran for the mesh, newest first. Inputs and results are not kept.',
              ),
              if (s.ranHere.isEmpty)
                const Padding(
                  padding: EdgeInsets.all(8),
                  child: Text('Nothing yet.'),
                ),
              for (final r in s.ranHere)
                ListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  leading: Icon(
                    r.ok ? Icons.check : Icons.close,
                    color: r.ok ? Colors.green : Colors.red,
                  ),
                  title: Text(r.what),
                  subtitle: r.error == null ? null : Text(r.error!),
                  trailing: Text(
                    '${r.seconds.toStringAsFixed(1)} s · ${r.ms} ms',
                  ),
                ),
            ],
          ),
        );
      },
    );
  }

  static String _thermalText(int t) => switch (t) {
    0 || 1 => '',
    2 => '\nWarm: CPU capped at 50%.',
    _ => '\nHot: paused to cool down.',
  };
}

/// Feature #9: shown at the top while the mesh is using this phone's microphone or camera. Never silent.
class InUseBanner extends StatelessWidget {
  const InUseBanner(this.inUse, {super.key});

  final List<String> inUse;

  @override
  Widget build(BuildContext context) {
    if (inUse.isEmpty) return const SizedBox.shrink();
    // Material: it sits above every screen (outside any Scaffold), so it brings its own text style.
    return Material(
      color: Colors.red.shade700,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
        child: Row(
          children: [
            Icon(
              inUse.contains('camera') ? Icons.videocam : Icons.mic,
              color: Colors.white,
              size: 18,
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                'The mesh is using this phone\'s ${inUse.join(' and ')} right now',
                style: const TextStyle(
                  color: Colors.white,
                  fontWeight: FontWeight.bold,
                  fontSize: 14,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
