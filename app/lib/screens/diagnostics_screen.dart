import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';

/// Benchmarks carried over from the spike. Results are logged as BENCH lines (pull with tools/collect_logs.ps1);
/// this screen shows the live log so you can see them arrive.
class DiagnosticsScreen extends StatelessWidget {
  const DiagnosticsScreen({super.key, required this.engine});

  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Diagnostics')),
      body: StreamBuilder<MeshState>(
        stream: engine.states,
        builder: (context, snap) {
          final state = snap.data ?? const MeshState();
          final idle = state.busy == null;
          final isCoordinator = state.role == MeshRole.coordinator;
          return Column(
            children: [
              Padding(
                padding: const EdgeInsets.all(12),
                child: Wrap(spacing: 8, runSpacing: 8, children: [
                  if (isCoordinator) ...[
                    FilledButton.tonal(onPressed: idle ? engine.rttTest : null, child: const Text('RTT ×100')),
                    FilledButton.tonal(onPressed: idle ? engine.throughputTest : null, child: const Text('Throughput')),
                    FilledButton.tonal(onPressed: idle ? () => engine.soakTest() : null, child: const Text('Soak 10 min')),
                    FilledButton.tonal(onPressed: idle ? engine.meshJob : null, child: const Text('Hash job across mesh')),
                  ],
                  FilledButton.tonal(onPressed: idle ? engine.localJob : null, child: const Text('Job on this phone only')),
                  FilledButton.tonal(onPressed: idle ? engine.wasmBenchmark : null, child: const Text('WASM plugin speed')),
                ]),
              ),
              if (state.busy != null) LinearProgressIndicator(semanticsLabel: state.busy),
              const Divider(height: 1),
              Expanded(
                child: ListView(
                  reverse: true, // newest at the bottom, auto-scrolled
                  padding: const EdgeInsets.all(8),
                  children: [
                    for (final line in state.log.reversed)
                      Text(line, style: const TextStyle(fontFamily: 'monospace', fontSize: 11)),
                  ],
                ),
              ),
            ],
          );
        },
      ),
    );
  }
}
