import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';

/// Benchmarks and radio tests. Results are logged as BENCH lines (pull with tools/collect_logs.ps1); this screen shows
/// the live log so you can watch them arrive.
class DiagnosticsScreen extends StatelessWidget {
  const DiagnosticsScreen({super.key, required this.engine});

  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: engine.states,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        final idle = state.busy == null;
        final isCoordinator = state.role == MeshRole.coordinator;
        final text = Theme.of(context).textTheme;
        final s = Theme.of(context).colorScheme;
        Widget test(String label, IconData icon, VoidCallback onTap) => FilledButton.tonalIcon(
              onPressed: idle ? onTap : null,
              icon: Icon(icon, size: 18),
              label: Text(label),
            );
        return Scaffold(
          appBar: AppBar(title: const Text('Diagnostics')),
          body: Column(children: [
            if (state.simulated) const SimulatedBanner(),
            Padding(
              padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 12),
              child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                if (isCoordinator) ...[
                  Text('Radio and mesh', style: text.titleSmall),
                  const SizedBox(height: 8),
                  Wrap(spacing: 8, runSpacing: 8, children: [
                    test('Round trip ×100', Icons.swap_horiz_rounded, engine.rttTest),
                    test('Throughput', Icons.speed_rounded, engine.throughputTest),
                    test('Soak 10 min', Icons.timer_outlined, () => engine.soakTest()),
                    test('Hash job (mesh)', Icons.grid_on_rounded, engine.meshJob),
                  ]),
                  const SizedBox(height: 14),
                ],
                Text('This phone', style: text.titleSmall),
                const SizedBox(height: 8),
                Wrap(spacing: 8, runSpacing: 8, children: [
                  test('Hash job (alone)', Icons.smartphone_rounded, engine.localJob),
                  test('Plugin speed', Icons.extension_outlined, engine.wasmBenchmark),
                ]),
              ]),
            ),
            if (state.busy != null) LinearProgressIndicator(semanticsLabel: 'Running: ${state.busy}'),
            const Divider(),
            Padding(
              padding: const EdgeInsets.fromLTRB(kPagePadding, 10, kPagePadding, 4),
              child: Row(children: [
                Expanded(child: Text('Live log', style: text.titleSmall)),

              ]),
            ),
            Expanded(
              child: Container(
                margin: const EdgeInsets.fromLTRB(kPagePadding, 4, kPagePadding, 16),
                decoration: BoxDecoration(color: s.surfaceContainerLowest, borderRadius: BorderRadius.circular(14)),
                child: ListView(
                  reverse: true, // newest at the bottom, auto-scrolled
                  padding: const EdgeInsets.all(12),
                  children: [
                    for (final line in state.log.reversed)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 3),
                        child: SelectableText(line,
                            style: TextStyle(
                              fontFamily: 'RobotoMono',
                              fontSize: 11.5,
                              height: 1.35,
                              color: line.startsWith('BENCH') ? s.primary : s.onSurfaceVariant,
                            )),
                      ),
                  ],
                ),
              ),
            ),
          ]),
        );
      },
    );
  }
}
