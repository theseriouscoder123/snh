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
            if (state.pairingCode != null)
              Card(
                child: ListTile(
                  leading: const Icon(Icons.lock),
                  title: Text('Pairing code ${state.pairingCode}'),
                  subtitle: Text(state.requireApproval
                      ? 'Encrypted session · each phone needs your approval'
                      : 'Encrypted session · phones with the code join automatically'),
                ),
              ),
            for (final p in state.pendingJoins) _JoinRequest(p, engine),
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
            _WorkerStatusCard(state),
            ListTile(leading: const Icon(Icons.task_alt), title: Text('Tasks executed: ${state.tasksExecuted}')),
            ListTile(
              leading: const Icon(Icons.inventory_2_outlined),
              title: const Text('Mesh data held on this phone'),
              subtitle: Text(state.heldResults == 0 && state.runningTasks == 0
                  ? 'Nothing. Results are deleted as soon as the job ends.'
                  : '${state.heldResults} results (${(state.heldBytes / 1024).toStringAsFixed(1)} KB) · '
                      '${state.runningTasks} tasks queued. Deleted when the job ends or the coordinator leaves.'),
            ),
          ],
        ],
      ),
    );
  }
}

/// A phone with the right code asking to join. Approve only if its 4 digits match the ones on that phone.
class _JoinRequest extends StatelessWidget {
  const _JoinRequest(this.p, this.engine);

  final PendingJoin p;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      color: scheme.tertiaryContainer,
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('${p.name} wants to join', style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 4),
            Row(children: [
              const Text('Check that it shows  '),
              Text(p.verifyCode,
                  style: Theme.of(context).textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.bold, letterSpacing: 4)),
            ]),
            const SizedBox(height: 8),
            Row(mainAxisAlignment: MainAxisAlignment.end, children: [
              TextButton(onPressed: () => engine.deny(p.id), child: const Text('Deny')),
              const SizedBox(width: 8),
              FilledButton(onPressed: () => engine.approve(p.id), child: const Text('Approve')),
            ]),
          ],
        ),
      ),
    );
  }
}

class _WorkerStatusCard extends StatelessWidget {
  const _WorkerStatusCard(this.state);

  final MeshState state;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final (icon, title, color) = switch (state.workerState) {
      WorkerJoinState.active => (Icons.link, 'In the mesh', Colors.green),
      WorkerJoinState.awaitingApproval => (Icons.hourglass_top, 'Waiting for the coordinator to approve', Colors.orange),
      WorkerJoinState.denied => (Icons.block, 'Could not join: ${state.lastError ?? 'declined'}', scheme.error),
      WorkerJoinState.handshake || WorkerJoinState.connecting => (Icons.sync, 'Connecting securely…', scheme.primary),
      _ => (Icons.link_off, 'Looking for a coordinator…', scheme.outline),
    };
    final showCode = state.verifyCode != null &&
        (state.workerState == WorkerJoinState.awaitingApproval || state.workerState == WorkerJoinState.active);
    return Card(
      child: ListTile(
        leading: Icon(icon, color: color),
        title: Text(title),
        subtitle: showCode ? const Text('Verification code (shown on the coordinator too)') : null,
        trailing: showCode
            ? Text(state.verifyCode!,
                style: Theme.of(context).textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.bold, letterSpacing: 4))
            : null,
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
