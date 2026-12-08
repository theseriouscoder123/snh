import 'package:flutter/material.dart';

import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/components.dart';
import '../../widgets/common.dart';
import '../../widgets/mesh_view.dart';
import '../chat_screen.dart';
import '../docscan_screen.dart';
import '../fractal_screen.dart';
import '../gateway_screen.dart';
import '../media/shrink_screen.dart';
import '../media/transcribe_screen.dart';
import '../media/video_screen.dart';
import '../photo_screen.dart';
import '../plugins_screen.dart';
import '../relay_screen.dart';
import '../../ui/app_prefs.dart';
import '../sensing_screen.dart';
import '../speakers_screen.dart';
import '../trust_screen.dart';
import 'session_widgets.dart';
import '../../ui/illustrations.dart';

/// The dashboard: status at a glance, anything that needs you, then what you can run.
class HomeTab extends StatelessWidget {
  const HomeTab({super.key, required this.engine, required this.state, required this.goTo, this.prefs});

  final MeshEngine engine;
  final MeshState state;

  /// For Relay (the number to text). Null in tests that don't open it.
  final AppPrefs? prefs;

  /// Relay (feature #10) works from every phone and doesn't wait for the mesh to be free: it isn't a compute job.
  Widget _relayTile({required bool enabled}) {
    final senders = state.relay.senders;
    final waiting = state.relay.messages.where((m) => m.state != 'sent').length;
    return UseCaseTile(
      icon: Icons.sos_rounded,
      title: 'Relay',
      art: Art.relay,
      subtitle: 'Check-ins and SOS by SMS, via any phone with signal.',
      status: !enabled
          ? 'Join the mesh first'
          : waiting > 0
              ? '$waiting waiting for signal'
              : (senders.isEmpty ? 'No phone has signal' : 'Texts via ${senders.join(', ')}'),
      tone: !enabled ? Tone.neutral : (waiting > 0 || senders.isEmpty ? Tone.warning : Tone.success),
      enabled: enabled,
      open: () => RelayScreen(engine: engine, prefs: prefs ?? AppPrefs(), simulated: state.simulated),
    );
  }

  /// Switch tab (1 = Mesh, 2 = Activity).
  final ValueChanged<int> goTo;

  @override
  Widget build(BuildContext context) {
    final coordinator = state.role == MeshRole.coordinator;
    return ListView(
      padding: const EdgeInsets.fromLTRB(kPagePadding, 4, kPagePadding, 32),
      children: coordinator ? _coordinator(context) : _worker(context),
    );
  }

  List<Widget> _needsYou(BuildContext context) => [
        for (final p in state.pendingJoins) ...[JoinRequestCard(p, engine), const SizedBox(height: 12)],
        for (final o in state.pluginOffers) ...[PluginOfferCard(o, engine), const SizedBox(height: 12)],
        if (state.pausedReason != null) ...[
          Notice(
            tone: Tone.warning,
            icon: Icons.pause_circle_rounded,
            title: 'This phone is not taking work',
            body: 'Reason: ${state.pausedReason}.',
            action: TextButton(
              onPressed: () => Navigator.of(context)
                  .push(MaterialPageRoute<void>(builder: (_) => TrustScreen(engine: engine, initial: state))),
              child: const Text('Open trust controls'),
            ),
          ),
          const SizedBox(height: 12),
        ],
      ];

  List<Widget> _coordinator(BuildContext context) {
    final idle = state.busy == null;
    final alive = state.workers.where((w) => w.status == WorkerStatus.alive && w.paused == null).toList();
    final others = state.workers.where((w) => !w.isLocal).length;
    final gateways = [for (final w in alive) if (w.hasInternet) w.name];
    final mlPhones = alive.where((w) => w.kinds.contains('label')).length;
    final cameras = alive.where((w) => w.kinds.contains('camera')).length;
    final busyText = 'Busy: ${state.busy}';
    final text = Theme.of(context).textTheme;

    return [
      _MeshHero(state: state, others: others, onInvite: () => goTo(1)),
      const SizedBox(height: 16),
      ..._needsYou(context),
      if (others == 0)
        Notice(
          tone: Tone.info,
          icon: Icons.qr_code_2_rounded,
          title: 'Add phones to get started',
          body: 'On another phone, open PhoneNix and tap Scan QR.',
          action: TextButton(onPressed: () => goTo(1), child: const Text('Show QR code')),
        ),
      const SectionHeader('Run on the mesh', top: 20),
      TileGrid(children: [
        UseCaseTile(
          icon: Icons.auto_awesome_rounded,
          title: 'Mesh fractal',
          art: Art.fractal,
          subtitle: 'One image, rendered by every phone.',
          status: idle ? '${plural(alive.length, 'phone')} ready' : busyText,
          tone: idle ? Tone.success : Tone.neutral,
          enabled: idle,
          open: () => FractalScreen(engine: engine, simulated: state.simulated),
        ),
        ..._mediaTiles(enabled: idle, busyText: busyText),
        UseCaseTile(
          icon: Icons.image_search_rounded,
          title: 'Photo triage',
          art: Art.photos,
          subtitle: 'Urgent photos first. Faces blurred.',
          status: !idle ? busyText : (mlPhones == 0 ? 'No phone can run ML right now' : '${plural(mlPhones, 'phone')} with ML'),
          tone: !idle ? Tone.neutral : (mlPhones == 0 ? Tone.warning : Tone.success),
          enabled: idle,
          open: () => PhotoScreen(engine: engine, simulated: state.simulated),
        ),
        UseCaseTile(
          icon: Icons.sensors_rounded,
          title: 'Sensing',
          art: Art.sensing,
          subtitle: 'Every phone becomes a sensor.',
          status: !idle ? busyText : '${plural(cameras, 'camera')} available',
          tone: !idle ? Tone.neutral : (cameras == 0 ? Tone.warning : Tone.success),
          enabled: idle,
          open: () => SensingScreen(engine: engine, simulated: state.simulated),
        ),
        UseCaseTile(
          icon: Icons.wifi_tethering_rounded,
          title: 'Shared internet',
          art: Art.internet,
          subtitle: 'One connection for the whole mesh.',
          status: !idle ? busyText : (gateways.isEmpty ? 'No phone has internet' : 'Via ${gateways.join(', ')}'),
          tone: !idle ? Tone.neutral : (gateways.isEmpty ? Tone.warning : Tone.success),
          enabled: idle,
          open: () => GatewayScreen(engine: engine, simulated: state.simulated),
        ),
        _relayTile(enabled: true),
        _chatTile(),
        _speakersTile(),
        if (_hasScanner) _docScanTile(idle: idle, busyText: busyText),
        _pluginsTile(),
      ]),
      SectionHeader(
        'Recent activity',
        top: 16,
        action: TextButton(onPressed: () => goTo(2), child: const Text('See all')),
      ),
      if (state.timeline.isEmpty)
        Text('Nothing yet.', style: text.bodySmall)
      else
        AppCard(padding: const EdgeInsets.symmetric(vertical: 6), child: TimelineList(entries: state.timeline, max: 4)),
    ];
  }

  List<Widget> _worker(BuildContext context) {
    final active = state.workerState == WorkerJoinState.active;
    // Multi-hop: not linked to the coordinator, but the group is reachable through other phones.
    final throughOthers = !active ? state.hop.reachable.where((r) => r.role == 'coordinator').firstOrNull : null;
    return [
      _JoinProgress(state: state, onLeave: engine.stop),
      if (throughOthers != null) ...[
        const SizedBox(height: 12),
        Notice(
          tone: Tone.info,
          icon: Icons.share_location_rounded,
          title: 'Linked to the group through ${throughOthers.via}',
          body: 'The coordinator is ${throughOthers.hops} hops away. Group chat, files and SOS work from here; '
              'work for the mesh starts once this phone is in the coordinator\'s range.',
        ),
      ],
      const SizedBox(height: 16),
      ..._needsYou(context),
      MetricRow([
        MetricTile(label: 'Tasks run', value: '${state.tasksExecuted}', icon: Icons.task_alt_rounded),
        MetricTile(label: 'Held for the mesh', value: (state.heldBytes / 1024).toStringAsFixed(1), unit: 'KB', icon: Icons.inventory_2_outlined),
        MetricTile(label: 'Queued', value: '${state.runningTasks}', icon: Icons.schedule_rounded),
      ]),
      const SectionHeader('Start from this phone'),
      TileGrid(children: [
        UseCaseTile(
          icon: Icons.auto_awesome_rounded,
          title: 'Mesh fractal',
          art: Art.fractal,
          subtitle: 'One image, rendered by every phone.',
          status: !active ? 'Join the mesh first' : (state.busy == null ? 'Ready' : 'Busy: ${state.busy}'),
          tone: active && state.busy == null ? Tone.success : Tone.neutral,
          enabled: active && state.busy == null,
          open: () => FractalScreen(engine: engine),
        ),
        ..._mediaTiles(enabled: active && state.busy == null, busyText: !active ? 'Join the mesh first' : 'Busy: ${state.busy}'),
        _relayTile(enabled: active || throughOthers != null),
        // Workers can use shared internet too: the request goes to the coordinator, which hands it to a phone online.
        UseCaseTile(
          icon: Icons.public_rounded,
          title: 'Shared internet',
          art: Art.internet,
          subtitle: 'Go online through a phone that has it.',
          status: !active ? 'Join the mesh first' : (state.busy == null ? 'Ready' : 'Busy: ${state.busy}'),
          tone: active && state.busy == null ? Tone.success : Tone.neutral,
          enabled: active && state.busy == null,
          open: () => GatewayScreen(engine: engine, simulated: state.simulated),
        ),
        _chatTile(),
        _speakersTile(),
        if (_hasScanner)
          _docScanTile(idle: active && state.busy == null, busyText: !active ? 'Join the mesh first' : 'Busy: ${state.busy}'),
        _pluginsTile(),
      ]),
      const SectionHeader('This phone offers', top: 16),
      AbilitiesCard(state, engine),
    ];
  }
}

extension on HomeTab {
  /// The three heavy media jobs: transcription, video shrink, photo shrink. Each tile says how many phones can help.
  List<Widget> _mediaTiles({required bool enabled, required String busyText}) {
    final alive = state.workers.where((w) => w.status == WorkerStatus.alive && w.paused == null).toList();
    int count(bool Function(String) test) => alive.where((w) => w.kinds.any(test)).length;
    final coordinator = state.role == MeshRole.coordinator;
    String ready(int n, String what) => !enabled ? busyText : (!coordinator ? 'Ready' : (n == 0 ? 'No phone $what yet' : '${plural(n, 'phone')} $what'));
    Tone tone(int n) => !enabled ? Tone.neutral : (coordinator && n == 0 ? Tone.warning : Tone.success);
    final listeners = count((k) => k.startsWith(TranscribeScreen.prefix));
    final encoders = count((k) => k == VideoScreen.kind);
    final shrinkers = count((k) => k == ShrinkScreen.kind);
    return [
      UseCaseTile(
        icon: Icons.subtitles_rounded,
        title: 'Transcribe',
        art: Art.transcribe,
        subtitle: 'Long recordings to searchable text, offline.',
        status: enabled && coordinator && listeners == 0 ? 'Speech models loading (about 10 s)…' : ready(listeners, 'can listen'),
        tone: tone(listeners),
        enabled: enabled,
        open: () => TranscribeScreen(engine: engine, simulated: state.simulated),
      ),
      UseCaseTile(
        icon: Icons.movie_filter_rounded,
        title: 'Video shrink',
        art: Art.video,
        subtitle: 'Re-encode a video smaller, together.',
        status: ready(encoders, 'can encode'),
        tone: tone(encoders),
        enabled: enabled,
        open: () => VideoScreen(engine: engine, simulated: state.simulated),
      ),
      UseCaseTile(
        icon: Icons.photo_size_select_large_rounded,
        title: 'Photo shrink',
        art: Art.shrink,
        subtitle: 'A batch of photos, small and private.',
        status: ready(shrinkers, 'ready'),
        tone: tone(shrinkers),
        enabled: enabled,
        open: () => ShrinkScreen(engine: engine, simulated: state.simulated),
      ),
    ];
  }

  /// The Document scanner tile appears once a phone in the mesh has the plugin (this one, or a worker the coordinator
  /// sees); until then the Plugins tile points to it.
  bool get _hasScanner =>
      state.plugins.any((p) => p.kind == DocScanScreen.kind) ||
      state.workers.any((w) => w.status == WorkerStatus.alive && w.kinds.contains(DocScanScreen.kind));

  Widget _pluginsTile() => UseCaseTile(
        icon: Icons.extension_rounded,
        title: 'Plugins',
        art: Art.plugins,
        subtitle: 'Add new abilities, safely.',
        status: !_hasScanner
            ? 'Document scanner available'
            : (state.plugins.isEmpty ? 'None installed yet' : '${plural(state.plugins.length, 'plugin')} installed'),
        tone: !_hasScanner ? Tone.primary : (state.plugins.isEmpty ? Tone.neutral : Tone.success),
        open: () => PluginsScreen(engine: engine, initial: state),
      );

  /// Multi-hop group chat and files: reaches phones out of the coordinator's range too.
  Widget _chatTile() {
    final reach = state.hop.reachable;
    final far = reach.where((r) => r.hops > 1).length;
    final unread = engine.unreadChat(state);
    return UseCaseTile(
      icon: Icons.forum_rounded,
      title: 'Group chat',
      art: Art.chat,
      badge: unread,
      subtitle: 'Messages and files that hop phone to phone.',
      status: reach.isEmpty
          ? 'Listening for the group…'
          : unread > 0
              ? '$unread new ${unread == 1 ? 'message' : 'messages'}'
              : '${plural(reach.length, 'phone')} reachable${far > 0 ? ', $far through others' : ''}',
      tone: reach.isEmpty ? Tone.neutral : Tone.success,
      open: () => ChatScreen(engine: engine),
    );
  }

  Widget _speakersTile() {
    final sp = state.speakers;
    return UseCaseTile(
      icon: Icons.speaker_group_rounded,
      title: 'Synced speakers',
      art: Art.speakers,
      subtitle: 'Every phone plays the same track, in step.',
      status: sp.playing
          ? 'Playing ${sp.trackName ?? ''}'
          : sp.paused
              ? 'Paused: ${sp.trackName}'
              : (sp.hasTrack ? 'Ready: ${sp.trackName}' : 'No track yet'),
      tone: sp.playing ? Tone.success : Tone.neutral,
      open: () => SpeakersScreen(engine: engine, initial: state),
    );
  }

  Widget _docScanTile({required bool idle, required String busyText}) {
    final installed = state.plugins.any((p) => p.kind == DocScanScreen.kind);
    final phones = state.workers.where((w) => w.status == WorkerStatus.alive && w.kinds.contains(DocScanScreen.kind)).length;
    return UseCaseTile(
      icon: Icons.document_scanner_rounded,
      title: 'Document scanner',
      art: Art.scanner,
      subtitle: 'Pages to a clean, searchable PDF.',
      status: !installed ? 'Install the plugin first' : (!idle ? busyText : (phones > 0 ? '${plural(phones, 'phone')} with the plugin' : 'Ready')),
      tone: !installed ? Tone.neutral : (idle ? Tone.success : Tone.neutral),
      enabled: !installed || idle,
      open: () => installed ? DocScanScreen(engine: engine, simulated: state.simulated) : PluginsScreen(engine: engine, initial: state),
    );
  }
}

/// Coordinator summary: how many phones, how the session is protected, and a live picture of the mesh.
class _MeshHero extends StatelessWidget {
  const _MeshHero({required this.state, required this.others, required this.onInvite});

  final MeshState state;
  final int others;
  final VoidCallback onInvite;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final total = state.workers.length;
    return AppCard(
      padding: const EdgeInsets.fromLTRB(18, 18, 18, 8),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(plural(total, 'phone'), style: text.headlineMedium),
              Text(others == 0 ? 'Only this phone so far' : 'working together', style: text.bodySmall),
            ]),
          ),
          FilledButton.tonalIcon(onPressed: onInvite, icon: const Icon(Icons.qr_code_2_rounded), label: const Text('Invite')),
        ]),
        const SizedBox(height: 12),
        Wrap(spacing: 8, runSpacing: 8, children: [
          const StatusPill('Encrypted', tone: Tone.success, icon: Icons.lock_rounded),
          if (!state.simulated)
            StatusPill(state.requireApproval ? 'Approval on' : 'Open to the code',
                tone: state.requireApproval ? Tone.success : Tone.warning,
                icon: state.requireApproval ? Icons.verified_user_rounded : Icons.lock_open_rounded),
          const StatusPill('Offline', tone: Tone.neutral, icon: Icons.wifi_off_rounded),
        ]),
        ExcludeSemantics(child: MeshView(workers: state.workers, height: 240)),
      ]),
    );
  }
}

/// Worker: where joining is at, with the verification code when it matters.
class _JoinProgress extends StatelessWidget {
  const _JoinProgress({required this.state, required this.onLeave});

  final MeshState state;
  final VoidCallback onLeave;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final ws = state.workerState;
    if (ws == WorkerJoinState.closed) {
      return AppCard(
        padding: const EdgeInsets.all(18),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Icon(Icons.power_settings_new_rounded, color: s.error),
            const SizedBox(width: 12),
            Expanded(child: Text('The mesh was closed', style: text.titleLarge)),
          ]),
          const SizedBox(height: 6),
          Text('The coordinator ended the session for everyone. Nothing from it is kept on this phone.',
              style: text.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
          const SizedBox(height: 14),
          FilledButton.icon(onPressed: onLeave, icon: const Icon(Icons.home_rounded), label: const Text('Back to start')),
        ]),
      );
    }
    if (ws == WorkerJoinState.denied) {
      return Notice(
        tone: Tone.error,
        icon: Icons.block_rounded,
        title: 'Could not join',
        body: '${_cap(state.lastError ?? 'The coordinator declined')}. Leave and try again with the right code.',
      );
    }
    final step = switch (ws) {
      WorkerJoinState.active => 3,
      WorkerJoinState.awaitingApproval => 2,
      WorkerJoinState.handshake || WorkerJoinState.connecting => 1,
      _ => 0,
    };
    final (title, body) = switch (step) {
      3 => ('In the mesh', 'This phone takes work from the coordinator.'),
      2 => ('Waiting for approval', 'On the coordinator, check this code matches, then tap Approve.'),
      1 => ('Connecting securely…', 'Setting up an encrypted link with the coordinator.'),
      _ => ('Looking for the mesh…', 'Keep this phone near the coordinator, with Bluetooth and Wi-Fi on.'),
    };
    final showCode = state.verifyCode != null && step >= 2;
    return Semantics(
      liveRegion: true,
      child: AppCard(
        padding: const EdgeInsets.all(18),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            if (step < 3)
              const SizedBox.square(dimension: 22, child: CircularProgressIndicator(strokeWidth: 2.5))
            else
              Icon(Icons.check_circle_rounded, color: toneAccent(context, Tone.success)),
            const SizedBox(width: 12),
            Expanded(child: Text(title, style: text.titleLarge)),
          ]),
          const SizedBox(height: 6),
          Text(body, style: text.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
          const SizedBox(height: 14),
          Row(children: [
            for (final (i, label) in const ['Found', 'Secure link', 'Approved'].indexed) ...[
              if (i > 0) const SizedBox(width: 6),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Container(
                    height: 4,
                    decoration: BoxDecoration(
                      color: step > i ? s.primary : s.surfaceContainerHighest,
                      borderRadius: BorderRadius.circular(4),
                    ),
                  ),
                  const SizedBox(height: 6),
                  Text(label, style: text.labelSmall?.copyWith(color: step > i ? s.onSurface : s.onSurfaceVariant)),
                ]),
              ),
            ],
          ]),
          if (showCode) ...[
            const SizedBox(height: 16),
            Text('Verification code', style: text.labelMedium?.copyWith(color: s.onSurfaceVariant)),
            CodeText(state.verifyCode!, size: 34),
          ],
        ]),
      ),
    );
  }

  static String _cap(String s) => s.isEmpty ? s : s[0].toUpperCase() + s.substring(1);
}
