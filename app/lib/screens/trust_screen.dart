import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import 'tabs/activity_tab.dart';
import '../ui/illustrations.dart';
import '../widgets/mesh_bar.dart';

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
        final text = Theme.of(context).textTheme;
        void set(TrustSettings n) => engine.setTrust(n);
        final paused = s.pausedReason;
        return PageScaffold(
          title: 'Trust controls',
          header: MeshBar(engine: engine),
          children: [
            const ArtPanel(Art.trust, height: 140),
            const SizedBox(height: 16),
            Notice(
              tone: paused == null ? Tone.success : Tone.warning,
              icon: paused == null ? Icons.volunteer_activism_rounded : Icons.pause_circle_rounded,
              title: paused == null ? 'This phone is helping the mesh' : 'Not taking work: $paused',
              body: 'Others only see that it\'s paused, and why.${_thermalText(s.thermal)}',
            ),
            const SectionHeader('When this phone helps', top: 24),
            Card(
              child: Column(children: [
                SwitchListTile(
                  secondary: const Icon(Icons.pause_circle_outline_rounded),
                  title: const Text('Pause sharing'),
                  subtitle: const Text('Running tasks finish first.'),
                  value: t.pausedByUser,
                  onChanged: (v) => set(t.copyWith(pausedByUser: v)),
                ),
                const Divider(indent: 56),
                SwitchListTile(
                  secondary: const Icon(Icons.power_rounded),
                  title: const Text('Only while charging'),
                  value: t.chargingOnly,
                  onChanged: (v) => set(t.copyWith(chargingOnly: v)),
                ),
              ]),
            ),
            const SizedBox(height: 12),
            AppCard(
              child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                Row(children: [
                  Expanded(child: Text('Battery floor', style: text.titleSmall)),
                  Text(t.batteryFloorPct == 0 ? 'Off' : '${t.batteryFloorPct}%', style: AppThemeMono.of(context)),
                ]),
                Slider(
                  value: t.batteryFloorPct.toDouble(),
                  max: 50,
                  divisions: 10,
                  label: '${t.batteryFloorPct}%',
                  semanticFormatterCallback: (v) => 'Stop below ${v.round()} percent battery',
                  onChanged: (v) => set(t.copyWith(batteryFloorPct: v.round())),
                ),
                Text('Stops taking work below this level, unless charging.', style: text.bodySmall),
              ]),
            ),
            const SizedBox(height: 12),
            AppCard(
              child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                Row(children: [
                  Expanded(child: Text('CPU for the mesh', style: text.titleSmall)),
                  Text(t.cpuCapPct == 100 ? 'No limit' : '${t.cpuCapPct}%', style: AppThemeMono.of(context)),
                ]),
                Slider(
                  value: t.cpuCapPct.toDouble(),
                  min: 25,
                  max: 100,
                  divisions: 3,
                  label: '${t.cpuCapPct}%',
                  semanticFormatterCallback: (v) => v >= 100 ? 'No CPU limit' : 'Use the CPU ${v.round()} percent of the time',
                  onChanged: (v) => set(t.copyWith(cpuCapPct: v.round())),
                ),
                Text('Lowers automatically when the phone gets warm.', style: text.bodySmall),
              ]),
            ),
            SectionHeader('What ran on this phone',
                subtitle: '${plural(s.tasksRunHere, 'task')} this session, newest first. Inputs and results are not kept.'),
            if (s.ranHere.isEmpty)
              const EmptyState(icon: Icons.smartphone_rounded, title: 'Nothing has run here yet')
            else
              AppCard(
                padding: const EdgeInsets.symmetric(vertical: 6),
                child: Column(children: [for (final r in s.ranHere) RanHereRow(r)]),
              ),
          ],
        );
      },
    );
  }

  static String _thermalText(int t) => switch (t) {
        0 || 1 => '',
        2 => '\nWarm: CPU limited to 50%.',
        _ => '\nHot: paused to cool down.',
      };
}

/// Feature #9: shown at the top of every screen while the mesh is using this phone's microphone or camera.
class InUseBanner extends StatelessWidget {
  const InUseBanner(this.inUse, {super.key});

  final List<String> inUse;

  @override
  Widget build(BuildContext context) {
    if (inUse.isEmpty) return const SizedBox.shrink();
    final s = Theme.of(context).colorScheme;
    // Material: it sits above every screen (outside any Scaffold), so it brings its own text style.
    return Semantics(
      liveRegion: true,
      child: Material(
        color: s.error,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: kPagePadding, vertical: 8),
          child: Row(children: [
            Icon(inUse.contains('camera') ? Icons.videocam_rounded : Icons.mic_rounded, color: s.onError, size: 18),
            const SizedBox(width: 10),
            Expanded(
              child: Text('The mesh is using this phone\'s ${inUse.join(' and ')}',
                  style: Theme.of(context).textTheme.labelLarge?.copyWith(color: s.onError)),
            ),
          ]),
        ),
      ),
    );
  }
}
