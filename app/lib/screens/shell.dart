import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/app_prefs.dart';
import '../ui/components.dart';
import '../ui/theme_toggle.dart';
import 'tabs/activity_tab.dart';
import 'tabs/home_tab.dart';
import 'tabs/mesh_tab.dart';
import 'tabs/settings_tab.dart';

/// A running session: four tabs, the same for coordinator and workers (their content adapts to the role).
class SessionShell extends StatefulWidget {
  const SessionShell({super.key, required this.engine, required this.prefs, required this.state});

  final MeshEngine engine;
  final AppPrefs prefs;
  final MeshState state;

  @override
  State<SessionShell> createState() => _SessionShellState();
}

class _SessionShellState extends State<SessionShell> with SingleTickerProviderStateMixin {
  int _tab = 0;

  /// Tab change: the new tab fades in and rises a few pixels (a "fade through"). Short, so it never slows anyone down.
  late final AnimationController _fade =
      AnimationController(vsync: this, duration: const Duration(milliseconds: 220), value: 1);

  @override
  void dispose() {
    _fade.dispose();
    super.dispose();
  }

  static const _titles = ['Home', 'Mesh', 'Activity', 'Settings'];

  void _goTo(int tab) {
    if (tab == _tab) return;
    setState(() => _tab = tab);
    if (!MediaQuery.of(context).disableAnimations) _fade.forward(from: 0);
  }

  @override
  Widget build(BuildContext context) {
    final st = widget.state;
    final isCoordinator = st.role == MeshRole.coordinator;
    final pending = st.pendingJoins.length;
    final offers = st.pluginOffers.length;
    // With very large text the role pill and the app bar buttons don't fit together: show the role as an icon then.
    final compact = MediaQuery.textScalerOf(context).scale(10) > 15;
    return Scaffold(
      appBar: AppBar(
        title: Text(_titles[_tab]),
        actions: [
          if (_tab == 0) ThemeToggleButton(prefs: widget.prefs),
          if (compact)
            Tooltip(
              message: isCoordinator ? 'Coordinator' : 'Worker',
              child: Icon(isCoordinator ? Icons.hub_rounded : Icons.memory_rounded, semanticLabel: isCoordinator ? 'Coordinator' : 'Worker'),
            )
          else
            Padding(
              padding: const EdgeInsets.only(right: 4),
              child: StatusPill(
                isCoordinator ? 'Coordinator' : 'Worker',
                tone: isCoordinator ? Tone.primary : Tone.neutral,
                icon: isCoordinator ? Icons.hub_rounded : Icons.memory_rounded,
              ),
            ),
          IconButton(
            tooltip: 'Leave the mesh',
            icon: const Icon(Icons.logout_rounded),
            onPressed: () => leaveMesh(context, widget.engine, st),
          ),
          const SizedBox(width: 4),
        ],
      ),
      body: Column(children: [
        if (st.simulated) const SimulatedBanner(),
        // The busy strip slides open and closed instead of making the page jump.
        AnimatedSize(
          duration: const Duration(milliseconds: 200),
          curve: Curves.easeOutCubic,
          child: st.busy != null ? _BusyStrip(st.busy!) : const SizedBox(width: double.infinity),
        ),
        Expanded(
          child: FadeTransition(
            opacity: CurvedAnimation(parent: _fade, curve: Curves.easeOut),
            child: SlideTransition(
              position: Tween(begin: const Offset(0, 0.015), end: Offset.zero)
                  .animate(CurvedAnimation(parent: _fade, curve: Curves.easeOutCubic)),
              child: IndexedStack(index: _tab, children: [
            HomeTab(engine: widget.engine, state: st, goTo: _goTo, prefs: widget.prefs),
            MeshTab(engine: widget.engine, state: st),
            ActivityTab(engine: widget.engine, state: st),
            SettingsTab(engine: widget.engine, prefs: widget.prefs, state: st),
              ]),
            ),
          ),
        ),
      ]),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tab,
        onDestinationSelected: _goTo,
        destinations: [
          NavigationDestination(
            icon: Badge(isLabelVisible: offers > 0, label: Text('$offers'), child: const Icon(Icons.space_dashboard_outlined)),
            selectedIcon: const Icon(Icons.space_dashboard_rounded),
            label: 'Home',
            tooltip: offers > 0 ? 'Home, ${plural(offers, 'plugin offer')}' : 'Home',
          ),
          NavigationDestination(
            icon: Badge(isLabelVisible: pending > 0, label: Text('$pending'), child: const Icon(Icons.hub_outlined)),
            selectedIcon: const Icon(Icons.hub_rounded),
            label: 'Mesh',
            tooltip: pending > 0 ? 'Mesh, ${plural(pending, 'phone')} waiting for approval' : 'Mesh',
          ),
          const NavigationDestination(
              icon: Icon(Icons.timeline_outlined), selectedIcon: Icon(Icons.timeline_rounded), label: 'Activity'),
          const NavigationDestination(
              icon: Icon(Icons.settings_outlined), selectedIcon: Icon(Icons.settings_rounded), label: 'Settings'),
        ],
      ),
    );
  }
}

/// What the mesh is doing right now, under the app bar on every tab.
class _BusyStrip extends StatelessWidget {
  const _BusyStrip(this.label);

  final String label;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Semantics(
      liveRegion: true,
      label: 'Running: $label',
      excludeSemantics: true,
      child: Container(
        color: s.surfaceContainer,
        child: Column(children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 6),
            child: Row(children: [
              Icon(Icons.bolt_rounded, size: 18, color: s.primary),
              const SizedBox(width: 8),
              Expanded(child: Text('Running: $label', style: Theme.of(context).textTheme.labelMedium)),
            ]),
          ),
          const LinearProgressIndicator(minHeight: 2),
        ]),
      ),
    );
  }
}

/// Leaving ends this phone's part. A coordinator chooses: hand over (the next phone in line takes over and the mesh
/// carries on) or close the mesh for everyone (every phone is told the session is over; nobody takes over).
Future<void> leaveMesh(BuildContext context, MeshEngine engine, MeshState st) async {
  if (st.role != MeshRole.coordinator) {
    final ok = await confirmAction(
      context,
      title: 'Leave the mesh?',
      body: 'This phone stops taking work. Results it holds for the mesh are deleted.',
      confirmLabel: 'Leave',
      destructive: true,
    );
    if (ok) engine.stop();
    return;
  }
  final choice = await showModalBottomSheet<String>(
    context: context,
    showDragHandle: true,
    builder: (context) {
      final s = Theme.of(context).colorScheme;
      final text = Theme.of(context).textTheme;
      return SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(kPagePadding, 0, kPagePadding, 16),
          child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.stretch, children: [
            Text('Leave this mesh?', style: text.titleLarge),
            const SizedBox(height: 6),
            Text('You are the coordinator. Choose what happens to the other phones.', style: text.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
            const SizedBox(height: 16),
            AppCard(
              onTap: () => Navigator.pop(context, 'leave'),
              child: Row(children: [
                Icon(Icons.swap_horiz_rounded, color: s.primary),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text('Leave, the mesh carries on', style: text.titleSmall),
                    const SizedBox(height: 2),
                    Text('The next phone in line takes over as coordinator. Work in progress continues.', style: text.bodySmall),
                  ]),
                ),
              ]),
            ),
            const SizedBox(height: 10),
            AppCard(
              onTap: () => Navigator.pop(context, 'close'),
              child: Row(children: [
                Icon(Icons.power_settings_new_rounded, color: s.error),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text('Close the mesh for everyone', style: text.titleSmall?.copyWith(color: s.error)),
                    const SizedBox(height: 2),
                    Text('Every phone is disconnected and deletes the results it holds. Nobody takes over.', style: text.bodySmall),
                  ]),
                ),
              ]),
            ),
            const SizedBox(height: 8),
            TextButton(onPressed: () => Navigator.pop(context), child: const Text('Cancel')),
          ]),
        ),
      );
    },
  );
  if (choice == 'leave') engine.stop();
  if (choice == 'close') await engine.closeMesh();
}
