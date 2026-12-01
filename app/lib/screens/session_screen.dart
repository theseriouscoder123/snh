import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import 'diagnostics_screen.dart';
import 'fractal_screen.dart';
import 'gateway_screen.dart';
import 'photo_screen.dart';

/// A running session: the coordinator sees its workers and runs jobs; a worker shows its contribution.
class SessionScreen extends StatelessWidget {
  const SessionScreen({super.key, required this.engine, required this.state});

  final MeshEngine engine;
  final MeshState state;

  @override
  Widget build(BuildContext context) {
    final isCoordinator = state.role == MeshRole.coordinator;
    final idle = state.busy == null;
    return Scaffold(
      appBar: AppBar(
        title: Text(isCoordinator ? 'Coordinator · ${state.name}' : 'Worker · ${state.name}'),
        actions: [
          IconButton(
            tooltip: 'Diagnostics',
            icon: const Icon(Icons.speed),
            onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(
              builder: (_) => DiagnosticsScreen(engine: engine),
            )),
          ),
          IconButton(tooltip: 'Leave mesh', icon: const Icon(Icons.logout), onPressed: engine.stop),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (state.busy != null)
            Card(child: ListTile(leading: const CircularProgressIndicator(), title: Text(state.busy!))),
          if (isCoordinator) ...[
            Text('Phones in the mesh (${state.workers.length})', style: Theme.of(context).textTheme.titleMedium),
            if (state.workers.isEmpty)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 24),
                child: Text('Waiting for phones to join… open DeviceMesh on them and tap "Join a mesh".'),
              ),
            for (final w in state.workers) _WorkerTile(w),
            const SizedBox(height: 16),
            Text('Use cases', style: Theme.of(context).textTheme.titleMedium),
            _UseCase(
              icon: Icons.auto_awesome,
              title: 'Mesh fractal',
              subtitle: 'See the work split across phones, tile by tile',
              enabled: idle,
              open: () => FractalScreen(engine: engine),
            ),
            _UseCase(
              icon: Icons.wifi_tethering,
              title: 'Shared internet',
              subtitle: 'Phones without internet go online through one that has it',
              enabled: idle,
              open: () => GatewayScreen(engine: engine),
            ),
            _UseCase(
              icon: Icons.travel_explore,
              title: 'Offline photo analysis',
              subtitle: 'On-device ML across every phone, no internet needed',
              enabled: idle,
              open: () => PhotoScreen(engine: engine),
            ),
          ] else ...[
            ListTile(
              leading: Icon(state.connected ? Icons.link : Icons.link_off),
              title: Text(state.connected ? 'Connected to coordinator' : 'Looking for a coordinator…'),
            ),
            ListTile(leading: const Icon(Icons.task_alt), title: Text('Tasks executed: ${state.tasksExecuted}')),
          ],
        ],
      ),
    );
  }
}

class _WorkerTile extends StatelessWidget {
  const _WorkerTile(this.w);

  final WorkerInfo w;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final (color, label) = switch (w.status) {
      WorkerStatus.alive => (Colors.green, 'alive'),
      WorkerStatus.suspect => (Colors.orange, 'suspect'),
      WorkerStatus.dead => (scheme.error, 'dead'),
    };
    return Card(
      child: ListTile(
        leading: Icon(Icons.smartphone, color: color),
        title: Text(w.isLocal ? '${w.name} (this phone)' : w.name),
        subtitle: Text('${w.cores} cores · battery ${w.battery}%${w.charging ? ' ⚡' : ''} · '
            'in flight ${w.inFlight} · done ${w.completed}'
            '${w.avgTaskMs != null ? ' · ${w.avgTaskMs} ms/task' : ''}'),
        trailing: Text(label, style: TextStyle(color: color, fontWeight: FontWeight.bold)),
      ),
    );
  }
}

class _UseCase extends StatelessWidget {
  const _UseCase({required this.icon, required this.title, required this.subtitle, required this.enabled, required this.open});

  final IconData icon;
  final String title;
  final String subtitle;
  final bool enabled;
  final Widget Function() open;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: ListTile(
        leading: Icon(icon),
        title: Text(title),
        subtitle: Text(subtitle),
        trailing: const Icon(Icons.chevron_right),
        enabled: enabled,
        onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => open())),
      ),
    );
  }
}
