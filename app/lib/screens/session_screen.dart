import 'package:flutter/material.dart';
import 'package:qr_flutter/qr_flutter.dart';

import '../engine/join_qr.dart';
import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../widgets/common.dart';
import '../widgets/mesh_view.dart';
import 'diagnostics_screen.dart';
import 'fractal_screen.dart';
import 'plugins_screen.dart';
import 'gateway_screen.dart';
import 'interpreter_screen.dart';
import 'sensing_screen.dart';
import 'photo_screen.dart';
import 'trust_screen.dart';

/// A running session: the coordinator sees the live mesh, picks a use case and watches the timeline;
/// a worker shows its join state, contribution and what data it holds.
class SessionScreen extends StatelessWidget {
  const SessionScreen({super.key, required this.engine, required this.state});

  final MeshEngine engine;
  final MeshState state;

  @override
  Widget build(BuildContext context) {
    final isCoordinator = state.role == MeshRole.coordinator;
    final titleStyle = Theme.of(context).textTheme.titleMedium;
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
      body: Column(children: [
        if (state.simulated) const SimulatedBanner(),
        Expanded(
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: isCoordinator ? _coordinator(context, titleStyle) : _worker(context),
          ),
        ),
      ]),
    );
  }

  List<Widget> _coordinator(BuildContext context, TextStyle? titleStyle) {
    final idle = state.busy == null;
    final alive = state.workers.where((w) => w.status == WorkerStatus.alive).toList();
    final gateways = [for (final w in alive) if (w.hasInternet) w.name];
    final mlPhones = alive.where((w) => w.kinds.contains('label')).length;
    bool any(bool Function(String) test) => alive.any((w) => w.kinds.any(test));
    final interpreterReady = any((k) => k == 'listen') && any((k) => k.startsWith('stt.')) &&
        any((k) => k.startsWith('translate.')) && any((k) => k.startsWith('speak.'));
    return [
      if (state.busy != null)
        Card(child: ListTile(leading: const CircularProgressIndicator(), title: Text(state.busy!))),
      if (state.pairingCode != null && !state.simulated)
        Card(
          child: Column(children: [
            ListTile(
              leading: const Icon(Icons.lock),
              title: Text('Pairing code ${state.pairingCode}'),
              subtitle: Text(state.requireApproval
                  ? 'Encrypted session · each phone needs your approval'
                  : 'Encrypted session · phones with the code join automatically'),
            ),
            // Feature #7: other phones scan this instead of typing the code (it holds the same code).
            Padding(
              padding: const EdgeInsets.only(bottom: 12),
              child: Column(children: [
                ColoredBox(
                  color: Colors.white,
                  child: QrImageView(data: JoinQr(state.pairingCode!, state.name).encode(), size: 180),
                ),
                const SizedBox(height: 4),
                const Text('On another phone: Join by QR code'),
              ]),
            ),
          ]),
        ),
      for (final p in state.pendingJoins) _JoinRequest(p, engine),
      for (final o in state.pluginOffers) PluginOfferCard(o, engine),
      Text('Live mesh (${state.workers.length} phones)', style: titleStyle),
      if (state.workers.length <= 1)
        const Padding(
          padding: EdgeInsets.symmetric(vertical: 8),
          child: Text('Waiting for phones to join… open DeviceMesh on them and tap "Join a mesh".'),
        ),
      MeshView(workers: state.workers),
      for (final w in state.workers) _WorkerTile(w, engine: engine, simulated: state.simulated),
      const SizedBox(height: 16),
      Text('Use cases', style: titleStyle),
      _UseCase(
        icon: Icons.auto_awesome,
        title: 'Mesh fractal',
        subtitle: 'See the work split across phones, tile by tile',
        hint: '${alive.length} phones can render',
        enabled: idle,
        open: () => FractalScreen(engine: engine, simulated: state.simulated),
      ),
      _UseCase(
        icon: Icons.wifi_tethering,
        title: 'Shared internet',
        subtitle: 'Phones without internet go online through one that has it',
        hint: gateways.isEmpty ? 'No phone has internet right now: jobs will wait' : 'Internet via ${gateways.join(', ')}',
        warn: gateways.isEmpty,
        enabled: idle,
        open: () => GatewayScreen(engine: engine, simulated: state.simulated),
      ),
      _UseCase(
        icon: Icons.travel_explore,
        title: 'Offline photo analysis',
        subtitle: 'On-device ML across every phone, no internet needed',
        hint: mlPhones == 0 ? 'No phone can run ML Kit right now' : '$mlPhones phones can run ML Kit',
        warn: mlPhones == 0,
        enabled: idle,
        open: () => PhotoScreen(engine: engine, simulated: state.simulated),
      ),
      _UseCase(
        icon: Icons.record_voice_over,
        title: 'Live interpreter',
        subtitle: 'Hindi ⇄ English, each step on a different phone, offline',
        hint: interpreterReady ? 'Every step has a phone ready' : 'Some steps have no phone yet: open to see which',
        warn: !interpreterReady,
        enabled: idle,
        open: () => InterpreterScreen(engine: engine, simulated: state.simulated),
      ),
      _UseCase(
        icon: Icons.sensors,
        title: 'Sensing mesh',
        subtitle: 'Noise, light and motion from every phone at once; remote and synced cameras',
        hint: '${[for (final w in alive) if (w.kinds.contains('camera')) w].length} cameras available',
        enabled: idle,
        open: () => SensingScreen(engine: engine, simulated: state.simulated),
      ),
      _UseCase(
        icon: Icons.extension,
        title: 'Plugins',
        subtitle: 'New abilities shared phone to phone: signed, sandboxed, installed only with consent',
        hint: state.plugins.isEmpty
            ? 'No plugins on this phone yet'
            : '${state.plugins.length} installed here · '
                '${[for (final w in alive) if (w.kinds.any((k) => k.startsWith('plugin.'))) w].length} phones have plugins',
        enabled: true,
        open: () => PluginsScreen(engine: engine, initial: state),
      ),
      _UseCase(
        icon: Icons.shield_outlined,
        title: 'Trust controls',
        subtitle: 'When this phone helps, CPU limit, and everything it ran',
        hint: state.pausedReason == null ? 'This phone is helping' : 'Paused: ${state.pausedReason}',
        warn: state.pausedReason != null,
        enabled: true,
        open: () => TrustScreen(engine: engine, initial: state),
      ),
      const SizedBox(height: 16),
      Row(children: [
        Expanded(child: Text('Timeline', style: titleStyle)),
        TextButton(
          onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(
            builder: (_) => TimelineScreen(states: engine.states),
          )),
          child: const Text('See all'),
        ),
      ]),
      Card(child: TimelineList(entries: state.timeline, max: 6)),
      const SizedBox(height: 16),
      Text('Recent jobs', style: titleStyle),
      ListenableBuilder(
        listenable: engine.history,
        builder: (context, _) {
          final records = engine.history.records;
          if (records.isEmpty) return const Padding(padding: EdgeInsets.all(8), child: Text('No jobs yet.'));
          return Column(children: [for (final r in records) _JobRecordTile(r)]);
        },
      ),
    ];
  }

  List<Widget> _worker(BuildContext context) => [
        _WorkerStatusCard(state),
        for (final o in state.pluginOffers) PluginOfferCard(o, engine),
        _AbilitiesCard(state, engine),
        // Feature #3: any phone can start a job, not only the coordinator. If the coordinator is lost on the way, the
        // job pauses and finishes with whichever phone takes over.
        _UseCase(
          icon: Icons.auto_awesome,
          title: 'Mesh fractal (start it from this phone)',
          subtitle: 'The coordinator splits it across the mesh. Keeps going if the coordinator is lost.',
          hint: state.workerState == WorkerJoinState.active ? 'Ready' : 'Join the mesh first',
          warn: state.workerState != WorkerJoinState.active,
          enabled: state.busy == null && state.workerState == WorkerJoinState.active,
          open: () => FractalScreen(engine: engine),
        ),
        _UseCase(
          icon: Icons.extension,
          title: 'Plugins',
          subtitle: 'Install, share or publish abilities for the mesh',
          hint: '${state.plugins.length} installed on this phone',
          enabled: true,
          open: () => PluginsScreen(engine: engine, initial: state),
        ),
        _UseCase(
          icon: Icons.shield_outlined,
          title: 'Trust controls',
          subtitle: 'When this phone helps, CPU limit, and everything it ran',
          hint: state.pausedReason == null ? 'This phone is helping' : 'Paused: ${state.pausedReason}',
          warn: state.pausedReason != null,
          enabled: true,
          open: () => TrustScreen(engine: engine, initial: state),
        ),
        ListTile(leading: const Icon(Icons.task_alt), title: Text('Tasks executed: ${state.tasksExecuted}')),
        ListTile(
          leading: const Icon(Icons.inventory_2_outlined),
          title: const Text('Mesh data held on this phone'),
          subtitle: Text(state.heldResults == 0 && state.runningTasks == 0
              ? 'Nothing. Results are deleted as soon as the job ends.'
              : '${state.heldResults} results (${(state.heldBytes / 1024).toStringAsFixed(1)} KB) · '
                  '${state.runningTasks} tasks queued. Deleted when the job ends, or 60 s after the coordinator is lost '
                  'if no other phone takes over.'),
        ),
        // What happened on this phone (e.g. "Rejoined the mesh after the coordinator was lost", privacy notices).
        Card(child: TimelineList(entries: state.timeline, max: 5)),
      ];
}

/// What this phone offers the mesh right now, in plain words, plus the one-time translation download.
class _AbilitiesCard extends StatelessWidget {
  const _AbilitiesCard(this.state, this.engine);

  final MeshState state;
  final MeshEngine engine;

  static String label(String k) => switch (k) {
        'hash' => 'benchmark',
        'mandelbrot' => 'fractal',
        'fetch' => 'internet',
        'label' => 'photo ML',
        'listen' => 'microphone',
        'stt.hi' => 'Hindi speech-to-text',
        'stt.en' => 'English speech-to-text',
        'translate.hi-en' => 'translate hi→en',
        'translate.en-hi' => 'translate en→hi',
        'speak.hi' => 'speaks Hindi',
        'speak.en' => 'speaks English',
        _ when k.startsWith('plugin.') => 'plugin ${k.substring(7)}',
        _ => k,
      };

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('This phone offers', style: Theme.of(context).textTheme.titleSmall),
          const SizedBox(height: 6),
          Wrap(spacing: 6, runSpacing: 4, children: [
            for (final k in state.myKinds) Chip(label: Text(label(k)), visualDensity: VisualDensity.compact),
          ]),
          if (!state.translationReady)
            TextButton.icon(
              onPressed: state.translationDownloading ? null : engine.downloadTranslation,
              icon: const Icon(Icons.download),
              label: Text(state.translationDownloading
                  ? 'Downloading translation models…'
                  : 'Download offline translation (~60 MB, internet once)'),
            ),
        ]),
      ),
    );
  }
}

class _JobRecordTile extends StatelessWidget {
  const _JobRecordTile(this.r);

  final JobRecord r;

  @override
  Widget build(BuildContext context) {
    final status = r.error != null
        ? 'Failed: ${r.error}'
        : r.ms == null
            ? 'Running…'
            : '${r.total} tasks in ${(r.ms! / 1000).toStringAsFixed(1)} s';
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(kindLabel(r.kind), style: Theme.of(context).textTheme.titleSmall),
          Text(status),
          if (r.byPhone.isNotEmpty) ...[
            const SizedBox(height: 6),
            PhoneShareBar(counts: r.byPhone, total: r.total),
          ],
        ]),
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
  const _WorkerTile(this.w, {required this.engine, required this.simulated});

  final WorkerInfo w;
  final MeshEngine engine;
  final bool simulated;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final color = statusColor(w.status, scheme);
    final canToggle = simulated && !w.isLocal;
    final dead = w.status == WorkerStatus.dead;
    return Card(
      child: ListTile(
        leading: CircleAvatar(backgroundColor: phoneColor(w.name), child: const Icon(Icons.smartphone, color: Colors.white)),
        title: Text(w.isLocal ? '${w.name} (this phone)' : w.name),
        subtitle: Text('${w.cores} cores · battery ${w.battery}%${w.charging ? ' ⚡' : ''} · '
            'in flight ${w.inFlight} · done ${w.completed}'
            '${w.avgTaskMs != null ? ' · ${w.avgTaskMs} ms/task' : ''}'
            '${w.hasInternet ? ' · internet' : ''}'
            '${w.paused != null ? '\nPaused: ${w.paused}' : ''}'),
        trailing: Row(mainAxisSize: MainAxisSize.min, children: [
          Text(w.paused != null && !dead ? 'paused' : w.status.name,
              style: TextStyle(color: w.paused != null && !dead ? Colors.orange : color, fontWeight: FontWeight.bold)),
          // Feature #9: remove a phone for this session.
          if (!w.isLocal && !dead)
            IconButton(
              tooltip: 'Remove from the mesh',
              icon: const Icon(Icons.person_remove_outlined),
              onPressed: () async {
                final ok = await showDialog<bool>(
                  context: context,
                  builder: (context) => AlertDialog(
                    title: Text('Remove ${w.name}?'),
                    content: const Text('Its tasks move to other phones and it can\'t rejoin this session, '
                        'not even if another phone takes over as coordinator.'),
                    actions: [
                      TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
                      FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Remove')),
                    ],
                  ),
                );
                if (ok == true) engine.ban(w.id);
              },
            ),
          if (canToggle)
            IconButton(
              tooltip: dead ? 'Switch back on' : 'Switch off (simulated airplane mode)',
              icon: Icon(dead ? Icons.power_settings_new : Icons.airplanemode_active),
              onPressed: () => dead ? engine.simRevive(w.name) : engine.simKill(w.name),
            ),
        ]),
      ),
    );
  }
}

class _UseCase extends StatelessWidget {
  const _UseCase({
    required this.icon,
    required this.title,
    required this.subtitle,
    required this.hint,
    required this.enabled,
    required this.open,
    this.warn = false,
  });

  final IconData icon;
  final String title;
  final String subtitle;

  /// Live capability hint, e.g. "Internet via Pixel8".
  final String hint;
  final bool warn;
  final bool enabled;
  final Widget Function() open;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      child: ListTile(
        leading: CircleAvatar(backgroundColor: scheme.primaryContainer, child: Icon(icon, color: scheme.onPrimaryContainer)),
        title: Text(title),
        subtitle: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(subtitle),
          const SizedBox(height: 2),
          Text(hint, style: TextStyle(color: warn ? Colors.orange.shade800 : scheme.primary, fontSize: 12)),
        ]),
        isThreeLine: true,
        trailing: const Icon(Icons.chevron_right),
        enabled: enabled,
        onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => open())),
      ),
    );
  }
}
