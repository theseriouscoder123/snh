import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/app_prefs.dart';
import '../ui/brand.dart';
import '../ui/components.dart';
import '../ui/illustrations.dart';
import '../ui/permissions.dart';

/// First launch only: what DeviceMesh is, the permissions and radios it needs, and this phone's name.
class OnboardingScreen extends StatefulWidget {
  const OnboardingScreen({super.key, required this.engine, required this.prefs});

  final MeshEngine engine;
  final AppPrefs prefs;

  @override
  State<OnboardingScreen> createState() => _OnboardingScreenState();
}

class _OnboardingScreenState extends State<OnboardingScreen> {
  final _pages = PageController();
  int _page = 0;
  DeviceStatus? _status;
  Timer? _poll;
  final _name = TextEditingController();

  /// The name field is pre-filled once (saved name, else the phone's model); after that it's the user's to edit.
  bool _namePrefilled = false;

  @override
  void initState() {
    super.initState();
    if (widget.prefs.deviceName != null) {
      _name.text = widget.prefs.deviceName!;
      _namePrefilled = true;
    }
    _refresh();
    // Permissions and radios can change from quick settings at any time.
    _poll = Timer.periodic(const Duration(seconds: 1), (_) => _refresh());
  }

  Future<void> _refresh() async {
    final s = await widget.engine.status();
    if (!mounted) return;
    setState(() {
      _status = s;
      if (!_namePrefilled) {
        _name.text = s.model.replaceAll(' ', '');
        _namePrefilled = true;
      }
    });
  }

  @override
  void dispose() {
    _poll?.cancel();
    _pages.dispose();
    _name.dispose();
    super.dispose();
  }

  void _go(int page) {
    _pages.animateToPage(page, duration: const Duration(milliseconds: 300), curve: Curves.easeOutCubic);
  }

  Future<void> _finish() async {
    final name = _name.text.trim();
    if (name.isEmpty) return;
    await widget.prefs.setDeviceName(name);
    await widget.prefs.completeOnboarding();
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final last = _page == 2;
    // Step 2 never blocks: the start screen re-checks readiness, and the simulator works without radios.
    final canNext = _page != 2 || _name.text.trim().isNotEmpty;
    final notReady = _page == 1 && !(_status?.ready ?? false);
    return Scaffold(
      body: SafeArea(
        child: Column(children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(kPagePadding, 12, 8, 0),
            child: Row(children: [
              const MeshLogo(size: 32, animate: true),
              const Spacer(),
              Semantics(
                label: 'Step ${_page + 1} of 3',
                child: Row(children: [
                  for (var i = 0; i < 3; i++)
                    AnimatedContainer(
                      duration: const Duration(milliseconds: 250),
                      margin: const EdgeInsets.symmetric(horizontal: 3),
                      width: i == _page ? 22 : 8,
                      height: 8,
                      decoration: BoxDecoration(
                        color: i == _page ? s.primary : s.outlineVariant,
                        borderRadius: BorderRadius.circular(8),
                      ),
                    ),
                ]),
              ),
              const SizedBox(width: 12),
            ]),
          ),
          Expanded(
            child: PageView(
              controller: _pages,
              onPageChanged: (p) => setState(() => _page = p),
              children: [
                const _Welcome(),
                _Ready(status: _status, engine: widget.engine),
                _NamePhone(controller: _name, onChanged: () => setState(() {})),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 16),
            child: Row(children: [
              if (_page > 0)
                TextButton(onPressed: () => _go(_page - 1), child: const Text('Back'))
              else
                const SizedBox(width: 48),
              const Spacer(),
              FilledButton(
                onPressed: canNext ? (last ? _finish : () => _go(_page + 1)) : null,
                child: Text(last ? 'Get started' : (notReady ? 'Skip for now' : 'Continue')),
              ),
            ]),
          ),
        ]),
      ),
    );
  }
}

class _Welcome extends StatelessWidget {
  const _Welcome();

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return ListView(padding: const EdgeInsets.all(kPagePadding), children: [
      const SizedBox(height: 8),
      const FadeSlideIn(delay: Duration(milliseconds: 150), child: ArtPanel(Art.mesh, height: 200)),
      const SizedBox(height: 28),
      Text('$kAppName · phones that rise together',
          style: text.labelLarge?.copyWith(color: Theme.of(context).colorScheme.primary, letterSpacing: 0.4)),
      const SizedBox(height: 8),
      Text('Many phones.\nOne computer.', style: text.displaySmall),
      const SizedBox(height: 12),
      Text(
        'Join nearby phones into one private, offline mesh and share the work between them.',
        style: text.bodyLarge?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant),
      ),
      const SizedBox(height: 28),
      FadeSlideIn(
          delay: const Duration(milliseconds: 300),
          child: const _Feature(icon: Icons.wifi_off_rounded, title: 'Works offline', body: 'Phones talk directly over Bluetooth and Wi-Fi.')),
      FadeSlideIn(
          delay: const Duration(milliseconds: 390),
          child: const _Feature(icon: Icons.lock_rounded, title: 'Private by design', body: 'Every message is encrypted, and you approve each phone.')),
      FadeSlideIn(
          delay: const Duration(milliseconds: 480),
          child: const _Feature(icon: Icons.tune_rounded, title: 'You stay in control', body: 'Pause anytime, limit battery and CPU, see everything that ran.')),
    ]);
  }
}

class _Feature extends StatelessWidget {
  const _Feature({required this.icon, required this.title, required this.body});

  final IconData icon;
  final String title;
  final String body;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.only(bottom: 18),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Container(
          width: 44,
          height: 44,
          decoration: BoxDecoration(color: s.primaryContainer, borderRadius: BorderRadius.circular(12)),
          child: Icon(icon, color: s.onPrimaryContainer),
        ),
        const SizedBox(width: 14),
        Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(title, style: text.titleSmall),
            const SizedBox(height: 2),
            Text(body, style: text.bodySmall),
          ]),
        ),
      ]),
    );
  }
}

class _Ready extends StatelessWidget {
  const _Ready({required this.status, required this.engine});

  final DeviceStatus? status;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final st = status;
    return ListView(padding: const EdgeInsets.all(kPagePadding), children: [
      const SizedBox(height: 16),
      Text('Get this phone ready', style: text.headlineMedium),
      const SizedBox(height: 8),
      Text('Nearby phones find each other with Bluetooth and Wi-Fi. Only Nearby devices is essential: anything else is '
          'asked the first time a feature needs it.',
          style: text.bodyLarge?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant)),
      const SizedBox(height: 24),
      if (st == null)
        const Center(child: CircularProgressIndicator())
      else ...[
        ReadinessList(status: st, engine: engine),
        const SizedBox(height: 16),
        if (st.ready)
          const Notice(tone: Tone.success, title: 'All set', body: 'This phone can start or join a mesh.')
        else
          const Notice(
            tone: Tone.info,
            title: 'What about the camera and microphone?',
            body: 'They are asked only when you use a camera or voice feature, and you can change any of them later in '
                'Settings > Permissions.',
          ),
      ],
    ]);
  }
}

/// Permissions + radios with a fix button for each problem. Also used on the start screen.
class ReadinessList extends StatelessWidget {
  const ReadinessList({super.key, required this.status, required this.engine});

  final DeviceStatus status;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final st = status;
    return AppCard(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(children: [
        // One row per permission, each with its own button: tapping Allow asks for that permission only.
        PermissionRow(
          group: 'nearby',
          state: st.permissions['nearby'] ?? (st.missingPermissions.isEmpty ? PermState.granted : PermState.ask),
          engine: engine,
        ),
        if (st.permissions.containsKey('notifications'))
          PermissionRow(group: 'notifications', state: st.permissions['notifications']!, engine: engine),
        _CheckRow(
          ok: st.bluetooth,
          title: 'Bluetooth',
          detail: st.bluetooth ? 'On' : 'Turn on to find phones',
          fix: st.bluetooth ? null : ('Turn on', engine.openRadioSettings),
        ),
        _CheckRow(
          ok: st.wifi,
          title: 'Wi-Fi',
          detail: st.wifi ? 'On (no network needed)' : 'Turn on for fast transfers',
          fix: st.wifi ? null : ('Turn on', engine.openRadioSettings),
        ),
        if (st.locationNeeded)
          _CheckRow(
            ok: st.location,
            title: 'Location',
            detail: st.location ? 'On' : 'Android 12 needs it for Nearby',
            fix: st.location ? null : ('Turn on', engine.openRadioSettings),
          ),
      ]),
    );
  }
}

class _CheckRow extends StatelessWidget {
  const _CheckRow({required this.ok, required this.title, required this.detail, this.fix});

  final bool ok;
  final String title;
  final String detail;
  final (String, VoidCallback)? fix;

  @override
  Widget build(BuildContext context) {
    final color = toneAccent(context, ok ? Tone.success : Tone.warning);
    return ListTile(
      leading: Icon(ok ? Icons.check_circle_rounded : Icons.error_outline_rounded, color: color),
      title: Text(title),
      subtitle: Text(detail),
      trailing: fix == null ? null : FilledButton.tonal(onPressed: fix!.$2, child: Text(fix!.$1)),
    );
  }
}

class _NamePhone extends StatelessWidget {
  const _NamePhone({required this.controller, required this.onChanged});

  final TextEditingController controller;
  final VoidCallback onChanged;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return ListView(padding: const EdgeInsets.all(kPagePadding), children: [
      const SizedBox(height: 16),
      Text('Name this phone', style: text.headlineMedium),
      const SizedBox(height: 8),
      Text('Other phones in the mesh see this name next to the work it does.',
          style: text.bodyLarge?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant)),
      const SizedBox(height: 24),
      TextField(
        controller: controller,
        onChanged: (_) => onChanged(),
        textCapitalization: TextCapitalization.words,
        maxLength: 20,
        decoration: InputDecoration(
          labelText: 'Phone name',
          hintText: 'e.g. Pixel, Kitchen tablet',
          errorText: controller.text.trim().isEmpty ? 'Give this phone a name to continue' : null,
        ),
      ),
    ]);
  }
}
