import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/app_prefs.dart';
import '../ui/components.dart';
import '../ui/illustrations.dart';
import '../ui/permissions.dart';
import '../engine/jobs.dart' show phoneColor;
import '../widgets/mesh_bar.dart';

/// Feature #10, Relay ("one bar of signal"): post a check-in or an SOS from any phone; whichever phone in the group has
/// mobile signal texts it out. If that phone loses signal, the message waits and the next phone with signal sends it.
class RelayScreen extends StatefulWidget {
  const RelayScreen({super.key, required this.engine, required this.prefs, this.simulated = false, this.initial});

  final MeshEngine engine;
  final AppPrefs prefs;
  final bool simulated;

  /// The state to draw before the first update arrives (tests).
  final MeshState? initial;

  @override
  State<RelayScreen> createState() => _RelayScreenState();
}

class _RelayScreenState extends State<RelayScreen> {
  late final _to = TextEditingController(text: widget.prefs.relayTo);
  final _text = TextEditingController();
  bool _askedLocation = false;

  @override
  void dispose() {
    _to.dispose();
    _text.dispose();
    super.dispose();
  }

  /// Same rule as the engine (Relay.validNumber): digits, optional +, 6–15 digits.
  static bool _validNumber(String n) => RegExp(r'^\+?\d{6,15}$').hasMatch(n.replaceAll(RegExp(r'[ -]'), ''));

  Future<void> _post(String kind, RelayInfo relay) async {
    final to = _to.text.trim();
    if (!_validNumber(to)) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Enter the number to text first')));
      return;
    }
    if (kind == 'sos') {
      final ok = await showDialog<bool>(
        context: context,
        builder: (c) => AlertDialog(
          icon: const Icon(Icons.sos_rounded),
          title: const Text('Send SOS?'),
          content: Text('A phone in the group with signal will text $to your message'
              '${relay.locationPermitted ? ' and your position' : ''}.'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('Cancel')),
            FilledButton(
              style: FilledButton.styleFrom(backgroundColor: Theme.of(c).colorScheme.error),
              onPressed: () => Navigator.pop(c, true),
              child: const Text('Send SOS'),
            ),
          ],
        ),
      );
      if (ok != true) return;
    }
    await widget.prefs.setRelayTo(to);
    await widget.engine.relayPost(kind: kind, to: to, text: _text.text, withLocation: relay.locationPermitted);
    _text.clear();
    if (mounted) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(kind == 'sos' ? 'SOS posted to the group' : 'Check-in posted')));
    }
  }

  /// A phone only offers to text once Android allows it to: ask first, and explain if it can't be allowed.
  Future<void> _setSender(bool on, RelayInfo relay) async {
    if (on && !relay.smsPermitted) {
      final ok = await ensurePermission(context, widget.engine, 'sms');
      if (!ok) {
        if (mounted) await _smsHelp();
        return;
      }
    }
    await widget.engine.setRelaySender(on);
  }

  Future<void> _smsHelp() => showDialog<void>(
        context: context,
        builder: (c) => AlertDialog(
          icon: const Icon(Icons.sms_failed_rounded),
          title: const Text('SMS permission is off'),
          content: const Text('This phone can\'t send texts for the group until Android allows it.\n\n'
              '1. Open the app\'s settings → Permissions → SMS → Allow.\n'
              '2. If SMS is greyed out ("restricted setting"): in the app\'s settings tap ⋮ (top right) → '
              'Allow restricted settings, then try step 1 again.'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(c), child: const Text('Not now')),
            FilledButton(
              onPressed: () {
                Navigator.pop(c);
                widget.engine.openAppSettings();
              },
              child: const Text('Open settings'),
            ),
          ],
        ),
      );

  /// Proves this phone's SIM, permission and the number work, before anyone relies on it.
  Future<void> _test() async {
    final to = _to.text.trim();
    if (!_validNumber(to)) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Enter the number to text first')));
      return;
    }
    final ok = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('Send a test text?'),
        content: Text('This phone texts $to once, from its own SIM. Normal SMS charges apply.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('Cancel')),
          FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('Send test')),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    final error = await widget.engine.relayTest(to);
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(error == null ? 'Test text sent. Check that it arrived.' : 'Not sent: $error')));
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      initialData: widget.initial,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        final relay = state.relay;
        // Ask for location once, when the screen is first used: check-ins carry the phone's position.
        if (snap.hasData && !relay.locationPermitted && !_askedLocation && widget.initial == null) {
          _askedLocation = true;
          widget.engine.requestRelayPermission('location');
        }
        final connected = state.role == MeshRole.coordinator || state.workerState == WorkerJoinState.active;
        final mine = relay.positions.where((p) => p.phone == state.name).firstOrNull;
        return PageScaffold(
          title: 'Relay',
          header: MeshBar(engine: widget.engine),
          simulated: widget.simulated,
          children: [
            const FeatureHeader(Art.relay, 'No signal here? Any phone in the group that has one texts your check-in or SOS.'),
            const SizedBox(height: 8),
            _GroupSignal(
              relay: relay,
              connected: connected,
              hopVia: connected ? null : state.hop.reachable.where((r) => r.role == 'coordinator').firstOrNull?.via,
            ),
            const SectionHeader('Send', top: 20),
            _Compose(
              to: _to,
              text: _text,
              onCheckIn: () => _post('checkin', relay),
              onSos: () => _post('sos', relay),
              onNumberDone: (v) => widget.prefs.setRelayTo(v.trim()),
              locationOff: !relay.locationPermitted,
            ),
            if (state.role == MeshRole.coordinator && !widget.simulated) ...[
              const SectionHeader('Phones that can text',
                  top: 20, subtitle: 'Each phone needs: texting on, SMS permission, and signal'),
              _PhonesCard(workers: state.workers),
            ],
            const SectionHeader('This phone', top: 20),
            _ThisPhone(relay: relay, onSender: (on) => _setSender(on, relay), onTest: _test, onHelp: _smsHelp),
            if (widget.simulated && relay.simSignal.isNotEmpty) ...[
              const SectionHeader('Simulated signal', top: 20, subtitle: 'Simulated phones never send a real text.'),
              _SimSignal(relay: relay, engine: widget.engine),
            ],
            SectionHeader('Messages', top: 20, subtitle: relay.messages.isEmpty ? null : 'Newest first'),
            if (relay.messages.isEmpty)
              const EmptyState(icon: Icons.outbox_rounded, title: 'No messages yet', body: 'Check-ins and SOS from every phone show here.')
            else
              for (final m in relay.messages) ...[_MessageTile(m), const SizedBox(height: 8)],
            if (relay.positions.isNotEmpty) ...[
              const SectionHeader('Where everyone is',
                  top: 20, subtitle: 'From each phone\'s last check-in. Shared only in this group, gone when the session ends.'),
              AppCard(
                padding: const EdgeInsets.symmetric(vertical: 4),
                child: Column(children: [for (final p in relay.positions) _PositionRow(p, me: mine, isMe: p.phone == state.name)]),
              ),
            ],
          ],
        );
      },
    );
  }
}

/// Who can send texts for the group right now.
class _GroupSignal extends StatelessWidget {
  const _GroupSignal({required this.relay, required this.connected, this.hopVia});
  final RelayInfo relay;
  final bool connected;

  /// Multi-hop: out of the coordinator's range, but linked to the group through this phone.
  final String? hopVia;

  @override
  Widget build(BuildContext context) {
    final waiting = relay.messages.where((m) => m.state != 'sent').length;
    if (!connected && hopVia != null) {
      return Notice(
          tone: Tone.info,
          icon: Icons.share_location_rounded,
          title: 'Out of the coordinator\'s range',
          body: 'Your check-in or SOS hops to the group through $hopVia, then a phone with signal texts it.');
    }
    if (!connected) {
      return const Notice(
          tone: Tone.warning,
          icon: Icons.link_off_rounded,
          title: 'Not connected to the group',
          body: 'Messages you post wait on this phone and go out when it rejoins.');
    }
    if (relay.senders.isEmpty) {
      return Notice(
          tone: Tone.warning,
          icon: Icons.signal_cellular_connected_no_internet_0_bar_rounded,
          title: 'No phone has signal right now',
          body: waiting == 0
              ? 'Messages wait and go out as soon as any phone in the group has signal.'
              : waiting == 1
                  ? '1 message is waiting. It goes out as soon as a phone has signal.'
                  : '$waiting messages are waiting. They go out as soon as a phone has signal.');
    }
    return Notice(
        tone: Tone.success,
        icon: Icons.signal_cellular_alt_rounded,
        title: 'Texts go out via ${relay.senders.join(', ')}',
        body: relay.senders.length == 1 ? 'If it loses signal, another phone takes over.' : 'If one loses signal, another takes over.');
  }
}

class _Compose extends StatelessWidget {
  const _Compose({
    required this.to,
    required this.text,
    required this.onCheckIn,
    required this.onSos,
    required this.onNumberDone,
    required this.locationOff,
  });

  final TextEditingController to, text;
  final VoidCallback onCheckIn, onSos;
  final ValueChanged<String> onNumberDone;
  final bool locationOff;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        TextField(
          controller: to,
          keyboardType: TextInputType.phone,
          autofillHints: const [AutofillHints.telephoneNumber],
          decoration: const InputDecoration(
            labelText: 'Text my updates to',
            hintText: '+91 98765 43210',
            helperText: 'Country code + number. Spaces and dashes are fine.',
            prefixIcon: Icon(Icons.call_rounded),
          ),
          onSubmitted: onNumberDone,
          onTapOutside: (_) => onNumberDone(to.text),
        ),
        const SizedBox(height: 12),
        TextField(
          controller: text,
          maxLength: 120,
          decoration: const InputDecoration(labelText: 'Message (optional)', hintText: 'e.g. Reached the ridge, all fine'),
        ),
        if (locationOff) ...[
          Text('Location is off, so messages won\'t include your position.', style: Theme.of(context).textTheme.bodySmall),
          const SizedBox(height: 10),
        ],
        Row(children: [
          Expanded(
            child: FilledButton.tonalIcon(onPressed: onCheckIn, icon: const Icon(Icons.where_to_vote_rounded), label: const Text('Check in')),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: FilledButton.icon(
              style: FilledButton.styleFrom(backgroundColor: s.error, foregroundColor: s.onError),
              onPressed: onSos,
              icon: const Icon(Icons.sos_rounded),
              label: const Text('SOS'),
            ),
          ),
        ]),
      ]),
    );
  }
}

/// Whether THIS phone offers to send texts for the group, and why it can't if it can't.
class _ThisPhone extends StatelessWidget {
  const _ThisPhone({required this.relay, required this.onSender, required this.onTest, required this.onHelp});
  final RelayInfo relay;
  final ValueChanged<bool> onSender;
  final VoidCallback onTest;
  final VoidCallback onHelp;

  @override
  Widget build(BuildContext context) {
    final (String label, Tone tone) = switch (relay) {
      RelayInfo(hasTelephony: false) => ('This phone can\'t send SMS', Tone.neutral),
      RelayInfo(sender: false) => ('Off', Tone.neutral),
      RelayInfo(smsPermitted: false) => ('SMS permission needed', Tone.warning),
      RelayInfo(inService: false) => ('No signal', Tone.warning),
      _ => ('Has signal: sending for the group', Tone.success),
    };
    return AppCard(
      padding: const EdgeInsets.fromLTRB(4, 4, 4, 12),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        SwitchListTile(
          value: relay.sender,
          onChanged: relay.hasTelephony ? onSender : null,
          secondary: const Icon(Icons.sms_rounded),
          title: const Text('Send texts for the group'),
          subtitle: const Text('From this phone\'s SIM, when it has signal. Normal SMS charges apply.'),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Wrap(spacing: 8, runSpacing: 8, crossAxisAlignment: WrapCrossAlignment.center, children: [
            StatusPill(label, tone: tone, icon: Icons.signal_cellular_alt_rounded),
            if (relay.hasTelephony && !relay.smsPermitted)
              TextButton(onPressed: onHelp, child: const Text('How to allow SMS'))
            else if (relay.hasTelephony)
              TextButton.icon(onPressed: onTest, icon: const Icon(Icons.send_to_mobile_rounded), label: const Text('Send a test text')),
          ]),
        ),
      ]),
    );
  }
}

/// Coordinator: every phone's texting state, and what its owner has to do if it can't text.
class _PhonesCard extends StatelessWidget {
  const _PhonesCard({required this.workers});
  final List<WorkerInfo> workers;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final alive = workers.where((w) => w.status == WorkerStatus.alive).toList();
    return AppCard(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(children: [
        for (final w in alive)
          ListTile(
            leading: CircleAvatar(radius: 6, backgroundColor: phoneColor(w.name)),
            minLeadingWidth: 12,
            title: Text(w.isLocal ? '${w.name} (this phone)' : w.name),
            subtitle: Text(switch (w.smsState) {
              'ready' => 'Has signal: texts go out from here',
              'off' => 'Texting is off: turn on "Send texts for the group" on that phone',
              'no_permission' => 'SMS permission not allowed on that phone',
              'no_signal' => 'Texting on, but no mobile signal',
              'no_sms' => 'This phone can\'t send SMS',
              _ => 'Unknown (older app version?)',
            }, style: text.bodySmall),
            trailing: Icon(
              w.smsState == 'ready' ? Icons.check_circle_rounded : Icons.error_outline_rounded,
              color: w.smsState == 'ready' ? toneAccent(context, Tone.success) : toneAccent(context, Tone.warning),
            ),
          ),
      ]),
    );
  }
}

class _SimSignal extends StatelessWidget {
  const _SimSignal({required this.relay, required this.engine});
  final RelayInfo relay;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    return AppCard(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(children: [
        for (final e in relay.simSignal.entries)
          SwitchListTile(
            value: e.value,
            onChanged: (on) => engine.simSignal(e.key, on),
            title: Text(e.key),
            subtitle: Text(e.value ? 'Has signal' : 'No signal'),
          ),
      ]),
    );
  }
}

class _MessageTile extends StatelessWidget {
  const _MessageTile(this.m);
  final RelayItem m;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final (String status, Tone tone, IconData icon) = switch (m.state) {
      'unposted' => ('Not connected yet', Tone.neutral, Icons.link_off_rounded),
      'waiting' => ('Waiting for signal', Tone.warning, Icons.hourglass_top_rounded),
      'sending' => ('Sending via ${m.via}…', Tone.info, Icons.send_rounded),
      _ => ('Sent via ${m.via}', Tone.success, Icons.check_circle_rounded),
    };
    final (bg, fg) = toneColors(context, m.isSos ? Tone.error : Tone.primary);
    return AppCard(
      padding: const EdgeInsets.all(14),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Container(
          width: 40,
          height: 40,
          decoration: BoxDecoration(color: bg, borderRadius: BorderRadius.circular(12)),
          child: Icon(m.isSos ? Icons.sos_rounded : Icons.where_to_vote_rounded, color: fg),
        ),
        const SizedBox(width: 12),
        Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(children: [
              Expanded(child: Text('${m.isSos ? 'SOS' : 'Check-in'} from ${m.from}', style: text.titleSmall)),
              if (m.at > 0) Text(_hhmm(m.at), style: text.bodySmall),
            ]),
            if (m.text.isNotEmpty) ...[const SizedBox(height: 2), Text(m.text, style: text.bodyMedium)],
            const SizedBox(height: 8),
            Semantics(liveRegion: true, child: StatusPill(status, tone: tone, icon: icon)),
            if (m.attempts > 1 || m.note != null) ...[
              const SizedBox(height: 6),
              Text([if (m.attempts > 1) '${m.attempts} tries', ?m.note].join(' · '), style: text.bodySmall),
            ],
          ]),
        ),
      ]),
    );
  }
}

class _PositionRow extends StatelessWidget {
  const _PositionRow(this.p, {required this.me, required this.isMe});
  final RelayPosition p;
  final RelayPosition? me;
  final bool isMe;

  @override
  Widget build(BuildContext context) {
    final parts = <String>[
      _ago(p.at),
      if (p.accuracyM != null) '±${p.accuracyM} m',
      if (!isMe && me != null) '${_distance(me!, p)} from you',
    ];
    return ListTile(
      leading: Icon(isMe ? Icons.my_location_rounded : Icons.person_pin_circle_rounded),
      title: Text(isMe ? '${p.phone} (you)' : p.phone),
      // Coordinates under the name, not in a trailing column: at large text sizes there is no room beside it.
      subtitle: Text('${parts.join(' · ')}\n${p.lat.toStringAsFixed(5)}, ${p.lon.toStringAsFixed(5)}'),
      isThreeLine: true,
    );
  }
}

String _hhmm(int ms) {
  final t = DateTime.fromMillisecondsSinceEpoch(ms);
  return '${t.hour.toString().padLeft(2, '0')}:${t.minute.toString().padLeft(2, '0')}';
}

String _ago(int ms) {
  final s = DateTime.now().difference(DateTime.fromMillisecondsSinceEpoch(ms)).inSeconds;
  if (s < 60) return 'just now';
  if (s < 3600) return '${s ~/ 60} min ago';
  return 'at ${_hhmm(ms)}';
}

/// Great-circle distance (haversine), rounded for people.
String _distance(RelayPosition a, RelayPosition b) {
  const r = 6371000.0;
  double rad(double d) => d * math.pi / 180;
  final dLat = rad(b.lat - a.lat), dLon = rad(b.lon - a.lon);
  final h = math.pow(math.sin(dLat / 2), 2) + math.cos(rad(a.lat)) * math.cos(rad(b.lat)) * math.pow(math.sin(dLon / 2), 2);
  final m = 2 * r * math.asin(math.sqrt(h));
  return m < 1000 ? '${m.round()} m' : '${(m / 1000).toStringAsFixed(1)} km';
}
