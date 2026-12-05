import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../engine/join_qr.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../engine/saved_group.dart';
import '../ui/app_prefs.dart';
import '../ui/brand.dart';
import '../ui/components.dart';
import 'onboarding_screen.dart';
import 'scan_join_screen.dart';
import '../ui/illustrations.dart';
import '../ui/theme_toggle.dart';

/// Not in a mesh yet: start one, join one (QR code or typed code), or try the simulator.
class SetupScreen extends StatefulWidget {
  const SetupScreen({super.key, required this.engine, required this.prefs});

  final MeshEngine engine;
  final AppPrefs prefs;

  @override
  State<SetupScreen> createState() => _SetupScreenState();
}

class _SetupScreenState extends State<SetupScreen> {
  DeviceStatus? _status;
  Timer? _poll;

  // A fresh random code each time: a fixed default would let anyone with the app join.
  String _code = _randomCode();
  bool _requireApproval = true;

  /// A/B test option (real-phone session): Nearby's NON_DISRUPTIVE connection type. Set the same on every phone.
  bool _nonDisruptive = false;

  /// Multi-hop: phones out of the coordinator's range reach the group through other phones.
  bool _extendedRange = false;
  int _rounds = 300000;
  bool _starting = false;

  /// Persistent groups: open straight into the saved group once per app launch (not again after the user stops).
  static bool _autoTried = false;
  Timer? _autoTimer;
  int _autoIn = 0;

  static String _randomCode() => (Random.secure().nextInt(900000) + 100000).toString();

  String get _name => widget.prefs.deviceName ?? _status?.model.replaceAll(' ', '') ?? 'Phone';

  @override
  void initState() {
    super.initState();
    _refresh();
    _poll = Timer.periodic(const Duration(seconds: 1), (_) => _refresh());
  }

  Future<void> _refresh() async {
    final s = await widget.engine.status();
    if (!mounted) return;
    setState(() => _status = s);
    final g = widget.prefs.savedGroup;
    if (!_autoTried && s.ready && g != null && g.autoRejoin) {
      _autoTried = true;
      _countDownTo(g);
    }
  }

  /// A short, cancelable countdown so a phone that opens into its group can still be used for something else.
  void _countDownTo(SavedGroup g) {
    setState(() => _autoIn = 3);
    _autoTimer = Timer.periodic(const Duration(seconds: 1), (t) {
      if (!mounted) return t.cancel();
      setState(() => _autoIn--);
      if (_autoIn <= 0) {
        t.cancel();
        _rejoin(g);
      }
    });
  }

  void _cancelAuto() {
    _autoTimer?.cancel();
    setState(() => _autoIn = 0);
  }

  void _rejoin(SavedGroup g) => _start(g.role,
      code: g.code, extendedRange: g.extendedRange, requireApproval: g.requireApproval, mesh: g.mesh);

  @override
  void dispose() {
    _poll?.cancel();
    _autoTimer?.cancel();
    super.dispose();
  }

  Future<void> _start(MeshRole role,
      {String? code, bool simulated = false, bool? extendedRange, bool? requireApproval, String mesh = ''}) async {
    if (_starting) return;
    _autoTimer?.cancel();
    setState(() {
      _starting = true;
      _autoIn = 0;
    });
    final g = SavedGroup(
      code: code ?? _code,
      role: role,
      mesh: role == MeshRole.coordinator ? _name : mesh,
      extendedRange: extendedRange ?? _extendedRange,
      requireApproval: requireApproval ?? _requireApproval,
      savedAt: DateTime.now().millisecondsSinceEpoch,
    );
    await widget.engine.start(
      role: role,
      name: _name,
      pairingCode: g.code,
      rounds: _rounds,
      requireApproval: simulated ? false : g.requireApproval,
      simulated: simulated,
      nonDisruptive: _nonDisruptive,
      extendedRange: g.extendedRange,
    );
    // Persistent groups: remember every real group (never the simulator) so it can be rejoined in one tap.
    if (!simulated) await widget.prefs.setSavedGroup(g.replacing(widget.prefs.savedGroup));
    // The session screen replaces this one as soon as the engine reports it is running.
    if (mounted) setState(() => _starting = false);
  }

  Future<void> _scan() async {
    final q = await Navigator.of(context).push<JoinQr>(MaterialPageRoute(builder: (_) => const ScanJoinScreen()));
    if (q == null || !mounted) return;
    if (q.isManual) return _enterCode();
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(q.mesh.isEmpty ? 'Joining the mesh…' : "Joining ${q.mesh}'s mesh…")));
    _start(MeshRole.worker, code: q.code, extendedRange: q.extendedRange, mesh: q.mesh);
  }

  Future<void> _enterCode() async {
    final code = await showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      builder: (_) => const _CodeSheet(),
    );
    if (code != null) _start(MeshRole.worker, code: code);
  }

  Future<void> _rename() async {
    final c = TextEditingController(text: _name);
    final name = await showDialog<String>(
      context: context,
      // StatefulBuilder: Save is disabled while the field is empty (a phone must have a name).
      builder: (context) => StatefulBuilder(
        builder: (context, setDialog) {
          final ok = c.text.trim().isNotEmpty;
          return AlertDialog(
            title: const Text('Phone name'),
            content: TextField(
              controller: c,
              autofocus: true,
              maxLength: 20,
              textCapitalization: TextCapitalization.words,
              decoration: InputDecoration(
                helperText: 'Others see this name.',
                errorText: ok ? null : 'Enter a name',
              ),
              onChanged: (_) => setDialog(() {}),
              onSubmitted: (v) => ok ? Navigator.pop(context, v) : null,
            ),
            actions: [
              TextButton(onPressed: () => Navigator.pop(context), child: const Text('Cancel')),
              FilledButton(onPressed: ok ? () => Navigator.pop(context, c.text) : null, child: const Text('Save')),
            ],
          );
        },
      ),
    );
    if (name != null && name.trim().isNotEmpty) await widget.prefs.setDeviceName(name.trim());
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final st = _status;
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final ready = st?.ready ?? false;
    return Scaffold(
      body: SafeArea(
        child: st == null
            ? const Center(child: CircularProgressIndicator())
            : ListView(
                padding: const EdgeInsets.fromLTRB(kPagePadding, 16, kPagePadding, 32),
                children: [
                  Row(children: [
                    const Expanded(
                      child: FittedBox(
                        fit: BoxFit.scaleDown,
                        alignment: Alignment.centerLeft,
                        child: Wordmark(size: 34, animate: true),
                      ),
                    ),
                    ThemeToggleButton(prefs: widget.prefs),
                  ]),
                  const SizedBox(height: 20),
                  const FadeSlideIn(delay: Duration(milliseconds: 120), child: ArtPanel(Art.mesh, height: 150)),
                  const SizedBox(height: 22),
                  Text('Pool the phones around you', style: text.headlineMedium),
                  const SizedBox(height: 6),
                  Text('Start a mesh on one phone, then join it from the others.',
                      style: text.bodyLarge?.copyWith(color: s.onSurfaceVariant)),
                  const SizedBox(height: 14),
                  // This phone's name, with a rename action (other phones see it).
                  Semantics(
                    button: true,
                    label: 'This phone is named $_name. Rename',
                    excludeSemantics: true,
                    child: InkWell(
                      borderRadius: BorderRadius.circular(12),
                      onTap: _rename,
                      child: Padding(
                        padding: const EdgeInsets.symmetric(vertical: 8),
                        child: Row(children: [
                          Icon(Icons.smartphone_rounded, size: 18, color: s.onSurfaceVariant),
                          const SizedBox(width: 8),
                          Flexible(
                            child: Text.rich(
                              TextSpan(children: [
                                TextSpan(text: 'This phone: ', style: text.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
                                TextSpan(text: _name, style: text.bodyMedium?.copyWith(fontWeight: FontWeight.w700)),
                              ]),
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                          const SizedBox(width: 10),
                          Text('Rename', style: text.labelLarge?.copyWith(color: s.primary)),
                        ]),
                      ),
                    ),
                  ),
                  if (!ready) ...[
                    const SizedBox(height: 20),
                    const Notice(tone: Tone.warning, title: 'Finish setting up this phone', body: 'Fix the items below to start or join.'),
                    const SizedBox(height: 12),
                    ReadinessList(status: st, engine: widget.engine),
                  ],
                  if (widget.prefs.savedGroup case final g?) ...[
                    const SizedBox(height: 20),
                    SavedGroupCard(
                      group: g,
                      countdown: _autoIn,
                      enabled: ready && !_starting,
                      onRejoin: () => _rejoin(g),
                      onCancel: _cancelAuto,
                      onAutoRejoin: (v) async {
                        await widget.prefs.setSavedGroup(g.copyWith(autoRejoin: v));
                        if (mounted) setState(() {});
                      },
                      onForget: () async {
                        _cancelAuto();
                        await widget.prefs.setSavedGroup(null);
                        if (mounted) setState(() {});
                      },
                    ),
                  ],
                  const SizedBox(height: 24),
                  FadeSlideIn(
                    delay: const Duration(milliseconds: 220),
                    child:                   _ChoiceCard(
                    icon: Icons.hub_rounded,
                    title: 'Start a mesh',
                    body: 'This phone invites others and shares out the work.',
                    emphasis: true,
                    child: FilledButton.icon(
                      onPressed: ready && !_starting ? () => _start(MeshRole.coordinator) : null,
                      icon: const Icon(Icons.play_arrow_rounded),
                      label: const Text('Start a mesh'),
                    ),
                  ),
                  ),
                  const SizedBox(height: 14),
                  FadeSlideIn(
                    delay: const Duration(milliseconds: 300),
                    child:                   _ChoiceCard(
                    icon: Icons.group_add_rounded,
                    title: 'Join a mesh',
                    body: 'Scan the code on another phone, or type it in.',
                    child: Row(children: [
                      Expanded(
                        child: FilledButton.tonalIcon(
                          onPressed: ready && !_starting ? _scan : null,
                          icon: const Icon(Icons.qr_code_scanner_rounded),
                          label: const Text('Scan QR'),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: ready && !_starting ? _enterCode : null,
                          icon: const Icon(Icons.dialpad_rounded),
                          label: const Text('Enter code'),
                        ),
                      ),
                    ]),
                  ),
                  ),
                  const SizedBox(height: 14),
                  FadeSlideIn(
                    delay: const Duration(milliseconds: 380),
                    child:                   AppCard(
                    onTap: _starting ? null : () => _start(MeshRole.coordinator, simulated: true),
                    child: Row(children: [
                      Icon(Icons.science_outlined, color: s.tertiary),
                      const SizedBox(width: 14),
                      Expanded(
                        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                          Text('Try the simulator', style: text.titleSmall),
                          const SizedBox(height: 2),
                          Text('Explore with virtual phones, one of them out of range.', style: text.bodySmall),
                        ]),
                      ),
                      Icon(Icons.chevron_right_rounded, color: s.onSurfaceVariant),
                    ]),
                  ),
                  ),
                  const SizedBox(height: 20),
                  _Advanced(
                    code: _code,
                    requireApproval: _requireApproval,
                    nonDisruptive: _nonDisruptive,
                    extendedRange: _extendedRange,
                    rounds: _rounds,
                    onNewCode: () => setState(() => _code = _randomCode()),
                    onApproval: (v) => setState(() => _requireApproval = v),
                    onNonDisruptive: (v) => setState(() => _nonDisruptive = v),
                    onExtendedRange: (v) => setState(() => _extendedRange = v),
                    onRounds: (v) => setState(() => _rounds = v),
                  ),
                ],
              ),
      ),
    );
  }
}

class _ChoiceCard extends StatelessWidget {
  const _ChoiceCard({required this.icon, required this.title, required this.body, required this.child, this.emphasis = false});

  final IconData icon;
  final String title;
  final String body;
  final Widget child;
  final bool emphasis;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    return Card(
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: BorderSide(color: emphasis ? s.primary.withValues(alpha: 0.6) : s.outlineVariant),
      ),
      child: Padding(
        padding: const EdgeInsets.all(18),
        child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          Row(children: [
            Container(
              width: 44,
              height: 44,
              decoration: BoxDecoration(color: s.primaryContainer, borderRadius: BorderRadius.circular(12)),
              child: Icon(icon, color: s.onPrimaryContainer),
            ),
            const SizedBox(width: 14),
            Expanded(child: Text(title, style: text.titleMedium)),
          ]),
          const SizedBox(height: 10),
          Text(body, style: text.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
          const SizedBox(height: 16),
          child,
        ]),
      ),
    );
  }
}

/// Options most people never need, folded away.
class _Advanced extends StatelessWidget {
  const _Advanced({
    required this.code,
    required this.requireApproval,
    required this.nonDisruptive,
    required this.extendedRange,
    required this.rounds,
    required this.onNewCode,
    required this.onApproval,
    required this.onNonDisruptive,
    required this.onExtendedRange,
    required this.onRounds,
  });

  final String code;
  final bool requireApproval;
  final bool nonDisruptive;
  final bool extendedRange;
  final int rounds;
  final VoidCallback onNewCode;
  final ValueChanged<bool> onApproval;
  final ValueChanged<bool> onNonDisruptive;
  final ValueChanged<bool> onExtendedRange;
  final ValueChanged<int> onRounds;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Card(
      child: Theme(
        data: Theme.of(context).copyWith(dividerColor: Colors.transparent),
        child: ExpansionTile(
          leading: const Icon(Icons.tune_rounded),
          title: const Text('Advanced options'),
          subtitle: Text('Pairing code, approvals, range, radio', style: text.bodySmall),
          childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
          children: [
            ListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Pairing code for a new mesh'),
              subtitle: null,
              trailing: Row(mainAxisSize: MainAxisSize.min, children: [
                CodeText(code, size: 18),
                IconButton(tooltip: 'New random code', icon: const Icon(Icons.refresh_rounded), onPressed: onNewCode),
              ]),
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Approve each phone that joins'),
              subtitle: const Text('Recommended'),
              value: requireApproval,
              onChanged: onApproval,
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Extended range (multi-hop)'),
              subtitle: const Text('Phones out of range reach the group through the phones in between. '
                  'The QR code carries this; set it here too when joining by typing the code.'),
              value: extendedRange,
              onChanged: onExtendedRange,
            ),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Low-disruption radio'),
              subtitle: const Text('Leaves Wi-Fi alone. Use the same setting on every phone.'),
              value: nonDisruptive,
              onChanged: onNonDisruptive,
            ),
            ListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Benchmark work per tile'),
              subtitle: const Text('Used by the diagnostics benchmark.'),
              trailing: DropdownButton<int>(
                value: rounds,
                underline: const SizedBox.shrink(),
                onChanged: (v) => onRounds(v ?? rounds),
                items: const [
                  DropdownMenuItem(value: 100000, child: Text('100k')),
                  DropdownMenuItem(value: 300000, child: Text('300k')),
                  DropdownMenuItem(value: 1000000, child: Text('1M')),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Type the coordinator's 6-digit code.
class _CodeSheet extends StatefulWidget {
  const _CodeSheet();

  @override
  State<_CodeSheet> createState() => _CodeSheetState();
}

class _CodeSheetState extends State<_CodeSheet> {
  final _c = TextEditingController();

  bool get _ok => RegExp(r'^\d{6,12}$').hasMatch(_c.text);

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: EdgeInsets.fromLTRB(kPagePadding, 0, kPagePadding, MediaQuery.viewInsetsOf(context).bottom + 24),
      child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Text('Enter the pairing code', style: text.titleLarge),
        const SizedBox(height: 6),
        Text('It\'s on the coordinator\'s Mesh tab, under the QR code.', style: text.bodySmall),
        const SizedBox(height: 18),
        TextField(
          controller: _c,
          autofocus: true,
          keyboardType: TextInputType.number,
          inputFormatters: [FilteringTextInputFormatter.digitsOnly, LengthLimitingTextInputFormatter(12)],
          textAlign: TextAlign.center,
          style: Theme.of(context).textTheme.headlineMedium?.copyWith(letterSpacing: 6),
          decoration: const InputDecoration(hintText: '000000'),
          onChanged: (_) => setState(() {}),
          onSubmitted: (_) => _ok ? Navigator.pop(context, _c.text) : null,
        ),
        const SizedBox(height: 16),
        FilledButton(onPressed: _ok ? () => Navigator.pop(context, _c.text) : null, child: const Text('Join')),
      ]),
    );
  }
}

/// Persistent groups: the saved group, one tap to rejoin it, and the "open straight into it" switch that turns spare
/// phones on chargers into a standing cluster.
class SavedGroupCard extends StatelessWidget {
  const SavedGroupCard({
    super.key,
    required this.group,
    required this.countdown,
    required this.enabled,
    required this.onRejoin,
    required this.onCancel,
    required this.onAutoRejoin,
    required this.onForget,
  });

  final SavedGroup group;

  /// Seconds until the automatic rejoin; 0 when none is pending.
  final int countdown;
  final bool enabled;
  final VoidCallback onRejoin;
  final VoidCallback onCancel;
  final ValueChanged<bool> onAutoRejoin;
  final VoidCallback onForget;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final details = [
      group.isCoordinator ? 'this phone coordinates' : 'this phone joins',
      'code ${group.maskedCode}',
      if (group.extendedRange) 'extended range',
    ].join(' · ');
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(Icons.bookmark_rounded, color: s.primary),
          const SizedBox(width: 12),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(group.title, style: text.titleSmall),
              const SizedBox(height: 2),
              Text(details, style: text.bodySmall),
            ]),
          ),
        ]),
        const SizedBox(height: 12),
        if (countdown > 0)
          Row(children: [
            Expanded(child: Text('Opening the group in $countdown s…', style: text.bodyMedium)),
            TextButton(onPressed: onCancel, child: const Text('Cancel')),
          ])
        else
          Wrap(spacing: 8, runSpacing: 4, children: [
            FilledButton.icon(
              onPressed: enabled ? onRejoin : null,
              icon: const Icon(Icons.replay_rounded),
              label: Text(group.isCoordinator ? 'Restart the group' : 'Rejoin'),
            ),
            TextButton(onPressed: onForget, child: const Text('Forget')),
          ]),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          value: group.autoRejoin,
          onChanged: onAutoRejoin,
          title: const Text('Open straight into this group'),
          subtitle: const Text('For spare phones kept on a charger: the app rejoins by itself when it opens.'),
        ),
      ]),
    );
  }
}
