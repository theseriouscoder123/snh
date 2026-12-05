import 'package:flutter/material.dart';
import 'package:qr_flutter/qr_flutter.dart';

import '../../engine/jobs.dart';
import '../../engine/join_qr.dart';
import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/brand.dart';
import '../../ui/components.dart';
import '../../widgets/mesh_view.dart';
import '../chat_screen.dart';
import '../shell.dart';
import 'session_widgets.dart';

/// Who is in the mesh: invite (QR + code), approve, and every phone's health and work.
class MeshTab extends StatelessWidget {
  const MeshTab({super.key, required this.engine, required this.state});

  final MeshEngine engine;
  final MeshState state;

  @override
  Widget build(BuildContext context) {
    final coordinator = state.role == MeshRole.coordinator;
    final phones = [...state.workers]..sort((a, b) => a.isLocal ? -1 : (b.isLocal ? 1 : a.name.compareTo(b.name)));
    return ListView(
      padding: const EdgeInsets.fromLTRB(kPagePadding, 4, kPagePadding, 32),
      children: coordinator
          ? [
              if (state.pairingCode != null && !state.simulated) _InviteCard(state: state, engine: engine),
              if (state.simulated)
                const Notice(
                  tone: Tone.info,
                  icon: Icons.science_outlined,
                  title: 'Simulated phones',
                  body: "Use a phone's ⋮ menu to switch it off and on, and watch the mesh recover.",
                ),
              for (final p in state.pendingJoins) ...[const SizedBox(height: 12), JoinRequestCard(p, engine)],
              const SectionHeader('Live mesh'),
              AppCard(
                padding: const EdgeInsets.symmetric(horizontal: 8),
                child: Semantics(
                  label: 'Mesh diagram: ${plural(state.workers.length, 'phone')}. '
                      '${state.workers.where((w) => w.status != WorkerStatus.alive).length} not healthy.',
                  child: ExcludeSemantics(child: MeshView(workers: state.workers, height: 240)),
                ),
              ),
              if (state.hop.extendedRange || state.hop.reachable.any((r) => r.hops > 1)) ...[
                const SectionHeader('Beyond direct range'),
                HopReachCard(state: state, engine: engine),
              ],
              SectionHeader('Phones (${state.workers.length})'),
              for (final w in phones) ...[
                _PhoneCard(w, engine: engine, simulated: state.simulated),
                const SizedBox(height: 10),
              ],
              if (state.banned.isNotEmpty) ...[
                const SizedBox(height: 6),
                Text('Removed this session: ${state.banned.join(', ')}', style: Theme.of(context).textTheme.bodySmall),
              ],
              const SizedBox(height: 18),
              OutlinedButton.icon(
                onPressed: () => leaveMesh(context, engine, state),
                style: OutlinedButton.styleFrom(foregroundColor: Theme.of(context).colorScheme.error),
                icon: const Icon(Icons.power_settings_new_rounded),
                label: const Text('Leave or close the mesh'),
              ),
            ]
          : [
              _WorkerLink(state: state),
              if (state.hop.extendedRange || state.hop.reachable.isNotEmpty) ...[
                const SectionHeader('Group reach'),
                HopReachCard(state: state, engine: engine),
              ],
              const SectionHeader('Held for the mesh'),
              AppCard(
                child: Text(
                  state.heldResults == 0 && state.runningTasks == 0
                      ? 'Nothing. Results are deleted as soon as a job ends.'
                      : '${plural(state.heldResults, 'result')} (${(state.heldBytes / 1024).toStringAsFixed(1)} KB), '
                          '${plural(state.runningTasks, 'task')} queued. Deleted when the job ends.',
                ),
              ),
            ],
    );
  }
}

class _InviteCard extends StatelessWidget {
  const _InviteCard({required this.state, required this.engine});

  final MeshState state;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final data = JoinQr(state.pairingCode!, state.name, extendedRange: state.hop.extendedRange).encode();
    return AppCard(
      padding: const EdgeInsets.all(18),
      child: Column(children: [
        Row(children: [
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text('Invite phones', style: text.titleMedium),
              const SizedBox(height: 2),
              Text('On another phone: PhoneNix → Scan QR', style: text.bodySmall),
            ]),
          ),
          IconButton(
            tooltip: 'Show QR code full screen',
            icon: const Icon(Icons.fullscreen_rounded),
            onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(
              fullscreenDialog: true,
              builder: (_) => _BigQr(data: data, code: state.pairingCode!, name: state.name),
            )),
          ),
        ]),
        const SizedBox(height: 14),
        Semantics(
          label: 'QR code to join this mesh. The pairing code is ${state.pairingCode!.split('').join(' ')}.',
          child: ExcludeSemantics(
            child: Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(16)),
              child: JoinQrCode(data: data, size: 220),
            ),
          ),
        ),
        const SizedBox(height: 14),
        Text('or type the code', style: text.bodySmall),
        const SizedBox(height: 2),
        CodeText(state.pairingCode!, size: 30),
        const SizedBox(height: 6),
        _ApprovalSwitch(state: state, engine: engine),
      ]),
    );
  }
}

/// Join approval, changeable at any time during the session. Turning it off is confirmed (anyone with the code can then
/// join, and phones waiting now are let in); the setting is carried in the roster, so it survives a failover.
class _ApprovalSwitch extends StatefulWidget {
  const _ApprovalSwitch({required this.state, required this.engine});

  final MeshState state;
  final MeshEngine engine;

  @override
  State<_ApprovalSwitch> createState() => _ApprovalSwitchState();
}

class _ApprovalSwitchState extends State<_ApprovalSwitch> {
  /// What the user just picked, shown until the engine's state (2 updates a second) agrees.
  bool? _picked;

  @override
  void didUpdateWidget(_ApprovalSwitch old) {
    super.didUpdateWidget(old);
    if (_picked == widget.state.requireApproval) _picked = null;
  }

  Future<void> _set(bool on) async {
    if (!on) {
      final waiting = widget.state.pendingJoins.length;
      final ok = await confirmAction(
        context,
        title: 'Turn off approval?',
        body: 'Any phone with the pairing code joins right away, without the 4-digit check.'
            '${waiting > 0 ? ' The ${plural(waiting, 'phone')} waiting now will be let in.' : ''}',
        confirmLabel: 'Turn off',
      );
      if (!ok) return;
    }
    setState(() => _picked = on);
    await widget.engine.setRequireApproval(on);
  }

  @override
  Widget build(BuildContext context) {
    final on = _picked ?? widget.state.requireApproval;
    return SwitchListTile(
      contentPadding: EdgeInsets.zero,
      title: const Text('Approve each phone'),
      subtitle: Text(on ? 'You compare a 4-digit code before a phone joins.' : 'Phones with the code join right away.'),
      value: on,
      onChanged: _set,
    );
  }
}

/// Full-screen QR on white: the easiest target for a budget phone's camera.
class _BigQr extends StatelessWidget {
  const _BigQr({required this.data, required this.code, required this.name});

  final String data;
  final String code;
  final String name;

  @override
  Widget build(BuildContext context) {
    const ink = Color(0xFF111316);
    return Theme(
      data: Theme.of(context).copyWith(scaffoldBackgroundColor: Colors.white),
      child: Scaffold(
        appBar: AppBar(
          backgroundColor: Colors.white,
          foregroundColor: ink,
          title: Text("Join $name's mesh", style: const TextStyle(color: ink)),
        ),
        body: SafeArea(
          child: LayoutBuilder(builder: (context, box) {
            final size = (box.maxWidth < box.maxHeight ? box.maxWidth : box.maxHeight) - 64;
            return Center(
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                Padding(padding: const EdgeInsets.all(16), child: JoinQrCode(data: data, size: size.clamp(160, 420))),
                const SizedBox(height: 16),
                CodeText(code, size: 34, color: ink),
              ]),
            );
          }),
        ),
      ),
    );
  }
}

class _PhoneCard extends StatelessWidget {
  const _PhoneCard(this.w, {required this.engine, required this.simulated});

  final WorkerInfo w;
  final MeshEngine engine;
  final bool simulated;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final dead = w.status == WorkerStatus.dead;
    final (label, tone, icon) = dead
        ? ('Offline', Tone.error, Icons.cloud_off_rounded)
        : w.status == WorkerStatus.suspect
            ? ('Not responding', Tone.warning, Icons.wifi_tethering_error_rounded)
            : w.paused != null
                ? ('Paused', Tone.warning, Icons.pause_circle_rounded)
                : ('Healthy', Tone.success, Icons.check_circle_rounded);
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Container(
            width: 40,
            height: 40,
            decoration: BoxDecoration(color: phoneColor(w.name), borderRadius: BorderRadius.circular(12)),
            child: Icon(Icons.smartphone_rounded, color: s.brightness == Brightness.dark ? const Color(0xFF111316) : Colors.white),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(w.name, style: text.titleSmall, overflow: TextOverflow.ellipsis),
              Text(w.isLocal ? 'This phone · coordinator' : '${w.cores} cores', style: text.bodySmall),
              const SizedBox(height: 6),
              StatusPill(label, tone: tone, icon: icon),
            ]),
          ),
          if (!w.isLocal) _PhoneMenu(w: w, engine: engine, simulated: simulated),
        ]),
        const SizedBox(height: 12),
        Wrap(spacing: 18, runSpacing: 8, children: [
          _Fact(Icons.battery_std_rounded, '${w.battery}%${w.charging ? ' · charging' : ''}'),
          _Fact(Icons.task_alt_rounded, '${w.completed} done'),
          _Fact(Icons.pending_actions_rounded, '${w.inFlight} in flight'),
          if (w.avgTaskMs != null) _Fact(Icons.speed_rounded, '${w.avgTaskMs} ms/task'),
          if (w.hasInternet) const _Fact(Icons.public_rounded, 'internet'),
        ]),
        if (w.paused != null && !dead) ...[
          const SizedBox(height: 10),
          Text('Paused: ${w.paused}', style: text.bodySmall?.copyWith(color: toneColors(context, Tone.warning).$2)),
        ],
      ]),
    );
  }
}

class _Fact extends StatelessWidget {
  const _Fact(this.icon, this.text);

  final IconData icon;
  final String text;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Row(mainAxisSize: MainAxisSize.min, children: [
      Icon(icon, size: 16, color: s.onSurfaceVariant),
      const SizedBox(width: 5),
      Text(text, style: Theme.of(context).textTheme.bodySmall?.copyWith(color: s.onSurface)),
    ]);
  }
}

class _PhoneMenu extends StatelessWidget {
  const _PhoneMenu({required this.w, required this.engine, required this.simulated});

  final WorkerInfo w;
  final MeshEngine engine;
  final bool simulated;

  @override
  Widget build(BuildContext context) {
    final dead = w.status == WorkerStatus.dead;
    return PopupMenuButton<String>(
      tooltip: 'Actions for ${w.name}',
      icon: const Icon(Icons.more_vert_rounded),
      onSelected: (v) async {
        switch (v) {
          case 'remove':
            final ok = await confirmAction(
              context,
              title: 'Remove ${w.name}?',
              body: 'Its tasks move to other phones, and it can\'t rejoin this session, not even if another phone '
                  'takes over as coordinator.',
              confirmLabel: 'Remove',
              destructive: true,
            );
            if (ok) engine.ban(w.id);
          case 'off':
            engine.simKill(w.name);
          case 'on':
            engine.simRevive(w.name);
        }
      },
      itemBuilder: (_) => [
        if (simulated && !dead)
          const PopupMenuItem(value: 'off', child: ListTile(leading: Icon(Icons.airplanemode_active_rounded), title: Text('Switch off (airplane mode)'))),
        if (simulated && dead)
          const PopupMenuItem(value: 'on', child: ListTile(leading: Icon(Icons.power_settings_new_rounded), title: Text('Switch back on'))),
        if (!dead)
          const PopupMenuItem(value: 'remove', child: ListTile(leading: Icon(Icons.person_remove_rounded), title: Text('Remove from mesh'))),
      ],
    );
  }
}

class _WorkerLink extends StatelessWidget {
  const _WorkerLink({required this.state});

  final MeshState state;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final active = state.workerState == WorkerJoinState.active;
    return AppCard(
      padding: const EdgeInsets.all(18),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Wrap(spacing: 8, runSpacing: 8, children: [
          StatusPill(active ? 'Connected' : 'Not connected', tone: active ? Tone.success : Tone.warning,
              icon: active ? Icons.link_rounded : Icons.link_off_rounded),
          const StatusPill('Encrypted', tone: Tone.success, icon: Icons.lock_rounded),
        ]),
        const SizedBox(height: 14),
        Text(active ? 'Linked to the coordinator' : 'Waiting for the coordinator', style: text.titleMedium),
        const SizedBox(height: 4),

        if (state.verifyCode != null) ...[
          const SizedBox(height: 14),
          Text('Verification code', style: text.labelMedium),
          CodeText(state.verifyCode!, size: 28),
        ],
      ]),
    );
  }
}

/// The join QR code with the PhoneNix mark in the middle. The logo hides part of the code, so the code uses the highest
/// error correction (H: up to ~30% of it can be unreadable and it still scans). The logo covers about 5% (22% of the
/// width squared), well inside that. Square modules, not dots: scanning speed on budget phones matters more here.
class JoinQrCode extends StatelessWidget {
  const JoinQrCode({super.key, required this.data, required this.size});

  final String data;
  final double size;

  @override
  Widget build(BuildContext context) {
    const ink = Color(0xFF1B1F24); // the logo's graphite, so code and logo look like one piece
    final logo = size * 0.22;
    return SizedBox.square(
      dimension: size,
      child: Stack(alignment: Alignment.center, children: [
        QrImageView(
          data: data,
          size: size,
          padding: EdgeInsets.zero,
          errorCorrectionLevel: QrErrorCorrectLevel.H,
          eyeStyle: const QrEyeStyle(eyeShape: QrEyeShape.square, color: ink),
          dataModuleStyle: const QrDataModuleStyle(dataModuleShape: QrDataModuleShape.square, color: ink),
        ),
        // A white ring around the logo keeps the modules next to it from touching it (clean edge, easier to scan).
        Container(
          padding: EdgeInsets.all(logo * 0.09),
          decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(logo * 0.3)),
          child: MeshLogo(size: logo),
        ),
      ]),
    );
  }
}
