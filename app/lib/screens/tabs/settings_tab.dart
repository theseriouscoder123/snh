import 'package:flutter/material.dart';

import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/app_prefs.dart';
import '../../ui/brand.dart';
import '../../ui/components.dart';
import '../../ui/permissions.dart';
import '../diagnostics_screen.dart';
import '../plugins_screen.dart';
import '../shell.dart';
import '../trust_screen.dart';

/// This phone's controls, appearance, tools and about.
class SettingsTab extends StatelessWidget {
  const SettingsTab({super.key, required this.engine, required this.prefs, required this.state});

  final MeshEngine engine;
  final AppPrefs prefs;
  final MeshState state;

  void _push(BuildContext context, Widget Function() page) =>
      Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => page()));

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return ListView(
      padding: const EdgeInsets.fromLTRB(kPagePadding, 4, kPagePadding, 32),
      children: [
        AppCard(
          child: Row(children: [
            const MeshLogo(size: 44),
            const SizedBox(width: 14),
            Expanded(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text(state.name, style: text.titleMedium),
                Text(state.role == MeshRole.coordinator ? 'Coordinating this mesh' : 'Worker in this mesh',
                    style: text.bodySmall),
              ]),
            ),
          ]),
        ),
        const SectionHeader('Your controls', top: 24),
        _Group(children: [
          _Item(
            icon: Icons.shield_outlined,
            title: 'Trust controls',
            subtitle: state.pausedReason == null ? 'Helping the mesh · battery, CPU and pause' : 'Paused: ${state.pausedReason}',
            warn: state.pausedReason != null,
            onTap: () => _push(context, () => TrustScreen(engine: engine, initial: state)),
          ),
          _Item(
            icon: Icons.extension_outlined,
            title: 'Plugins',
            subtitle: state.plugins.isEmpty ? 'None installed' : '${plural(state.plugins.length, 'plugin')} installed',
            onTap: () => _push(context, () => PluginsScreen(engine: engine, initial: state)),
          ),
        ]),
        const SectionHeader('Permissions'),
        PermissionsCard(engine: engine),
        const SectionHeader('Appearance'),
        AppCard(
          child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
            Text('Theme', style: text.titleSmall),
            const SizedBox(height: 10),
            ListenableBuilder(
              listenable: prefs,
              builder: (context, _) => SegmentedButton<ThemeMode>(
                segments: const [
                  ButtonSegment(value: ThemeMode.dark, label: Text('Dark'), icon: Icon(Icons.dark_mode_outlined)),
                  ButtonSegment(value: ThemeMode.light, label: Text('Light'), icon: Icon(Icons.light_mode_outlined)),
                  ButtonSegment(value: ThemeMode.system, label: Text('System'), icon: Icon(Icons.brightness_auto_outlined)),
                ],
                selected: {prefs.themeMode},
                showSelectedIcon: false,
                onSelectionChanged: (v) => prefs.setThemeMode(v.first),
              ),
            ),
          ]),
        ),
        const SectionHeader('Tools'),
        _Group(children: [
          _Item(
            icon: Icons.speed_rounded,
            title: 'Diagnostics',
            subtitle: 'Radio tests, benchmarks and the live log',
            onTap: () => _push(context, () => DiagnosticsScreen(engine: engine)),
          ),
        ]),
        const SectionHeader('About'),
        _Group(children: [
          _Item(
            icon: Icons.info_outline_rounded,
            title: 'Version',
            subtitle: '1.0.0',
            onTap: null,
          ),
          _Item(
            icon: Icons.privacy_tip_outlined,
            title: 'Privacy',
            subtitle: 'No accounts, no cloud. Your data stays on the phones in the mesh.',
            onTap: null,
          ),
          _Item(
            icon: Icons.description_outlined,
            title: 'Open-source licences',
            subtitle: 'Libraries, models and fonts used in this app',
            onTap: () => showLicensePage(
              context: context,
              applicationName: kAppName,
              applicationVersion: '1.0',
              applicationIcon: const Padding(padding: EdgeInsets.all(12), child: MeshLogo(size: 48)),
            ),
          ),
        ]),
        const SizedBox(height: 28),
        OutlinedButton.icon(
          style: OutlinedButton.styleFrom(
            foregroundColor: Theme.of(context).colorScheme.error,
            side: BorderSide(color: Theme.of(context).colorScheme.error),
          ),
          onPressed: () => leaveMesh(context, engine, state),
          icon: const Icon(Icons.logout_rounded),
          label: Text(state.role == MeshRole.coordinator ? 'End this mesh' : 'Leave the mesh'),
        ),
      ],
    );
  }
}

class _Group extends StatelessWidget {
  const _Group({required this.children});

  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Column(children: [
        for (var i = 0; i < children.length; i++) ...[
          if (i > 0) const Divider(indent: 56),
          children[i],
        ],
      ]),
    );
  }
}

class _Item extends StatelessWidget {
  const _Item({required this.icon, required this.title, required this.subtitle, required this.onTap, this.warn = false});

  final IconData icon;
  final String title;
  final String subtitle;
  final VoidCallback? onTap;
  final bool warn;

  @override
  Widget build(BuildContext context) {
    return ListTile(
      leading: Icon(icon, color: warn ? toneAccent(context, Tone.warning) : null),
      title: Text(title),
      subtitle: Text(subtitle),
      trailing: onTap == null ? null : const Icon(Icons.chevron_right_rounded),
      onTap: onTap,
    );
  }
}
