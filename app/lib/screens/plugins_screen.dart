import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import 'docscan_screen.dart';
import 'fractal_screen.dart';
import 'tabs/activity_tab.dart';
import '../ui/illustrations.dart';
import '../widgets/mesh_bar.dart';

/// Feature #5: plugins. New abilities (WebAssembly code) travel phone to phone over the mesh, signed by their publisher.
/// Every phone checks a plugin itself and asks its user before installing; then the scheduler sends that plugin's
/// tasks only to phones that installed it.
class PluginsScreen extends StatelessWidget {
  const PluginsScreen({super.key, required this.engine, required this.initial});

  final MeshEngine engine;
  final MeshState initial;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: engine.states,
      initialData: initial,
      builder: (context, snap) {
        final s = snap.data ?? initial;
        final text = Theme.of(context).textTheme;
        final connected = s.role == MeshRole.coordinator || s.workerState == WorkerJoinState.active;
        return PageScaffold(
          title: 'Plugins',
          header: MeshBar(engine: engine),
          simulated: s.simulated,
          children: [
            const FeatureHeader(Art.plugins, 'Signed add-ons that give phones new abilities, sealed off from the rest of the phone.'),
            if (!connected) ...[
              const SizedBox(height: 16),
              const Notice(tone: Tone.warning, title: 'Not connected', body: 'Join or start a mesh to share plugins.'),
            ],
            for (final o in s.pluginOffers) ...[const SizedBox(height: 16), PluginOfferCard(o, engine)],
            const SectionHeader('Installed on this phone'),
            if (s.plugins.isEmpty)
              const EmptyState(
                icon: Icons.extension_outlined,
                title: 'No plugins yet',
                body: 'Publish one below, or accept one another phone shares.',
              ),
            for (final p in s.plugins) ...[
              _InstalledTile(p, engine, connected: connected, idle: s.busy == null, simulated: s.simulated),
              const SizedBox(height: 10),
            ],
            if (s.role == MeshRole.coordinator && s.plugins.isNotEmpty) ...[
              const SectionHeader(
                'Who can run them',
                subtitle: "The scheduler only sends a plugin's tasks to phones that installed it.",
              ),
              AppCard(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [for (final p in s.plugins) _WhoHasIt(p, s.workers)],
                ),
              ),
            ],
            const SectionHeader('Publish from this phone'),
            AppCard(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Your publisher key',
                    style: text.labelMedium?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant),
                  ),
                  const SizedBox(height: 2),
                  SelectableText(s.publisherFingerprint, style: AppThemeMono.of(context).copyWith(fontSize: 16)),
                  const SizedBox(height: 6),
                  Text('Shown to other phones before they install.', style: text.bodySmall),
                  const SizedBox(height: 8),
                  for (final c in s.pluginCatalog.where((c) => !c.unsafeDemo)) ...[
                    const Divider(),
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.extension_rounded),
                      title: Text(c.name),
                      subtitle: Text(c.description),
                    ),
                    Align(
                      alignment: Alignment.centerRight,
                      child: FilledButton.tonalIcon(
                        onPressed: connected ? () => engine.publishPlugin(c.id) : null,
                        icon: const Icon(Icons.ios_share_rounded, size: 18),
                        label: const Text('Sign & share'),
                      ),
                    ),
                  ],
                ],
              ),
            ),
            const SectionHeader(
              'Security demos',
              subtitle: 'Each phone checks every plugin itself. These show what it catches.',
            ),
            Card(
              child: Column(
                children: [
                  if (s.pluginCatalog.any((c) => c.id == 'julia'))
                    _DemoTile(
                      icon: Icons.edit_note_rounded,
                      title: 'Tampered plugin',
                      subtitle: 'A copy of "Julia set" with one byte changed after signing. Every phone rejects it.',
                      onPressed: connected ? () => engine.publishPlugin('julia', tamper: true) : null,
                    ),
                  for (final c in s.pluginCatalog.where((c) => c.unsafeDemo))
                    _DemoTile(
                      icon: c.id == 'spin' ? Icons.all_inclusive_rounded : Icons.public_off_rounded,
                      title: c.name,
                      subtitle: c.description,
                      onPressed: connected ? () => engine.publishPlugin(c.id) : null,
                    ),
                ],
              ),
            ),
          ],
        );
      },
    );
  }
}

/// A plugin another phone shared. It already passed every check on this phone; installing is the user's call.
class PluginOfferCard extends StatelessWidget {
  const PluginOfferCard(this.offer, this.engine, {super.key});

  final PluginOffer offer;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final o = offer;
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    Widget ok(String t) => Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(Icons.check_circle_rounded, size: 18, color: toneAccent(context, Tone.success)),
          const SizedBox(width: 8),
          Expanded(child: Text(t, style: text.bodyMedium)),
        ],
      ),
    );
    return Card(
      color: s.primaryContainer.withValues(alpha: 0.45),
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: BorderSide(color: s.primary.withValues(alpha: 0.5)),
      ),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Icon(Icons.extension_rounded, color: s.primary),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    o.installedVersion == null
                        ? '${o.sharedBy} offers "${o.name}"'
                        : '${o.sharedBy} offers an update: "${o.name}" v${o.installedVersion} → v${o.version}',
                    style: text.titleMedium,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Text(o.description, style: text.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
            const SizedBox(height: 12),
            ok('Signature valid: the code is exactly what the publisher signed'),
            ok('No access to network, files, sensors or other apps'),
            ok('Memory at most 16 MiB; stopped if a task runs over 10 s'),
            const SizedBox(height: 6),
            Text(
              o.trusted
                  ? 'Publisher (already trusted here)'
                  : 'New publisher: check it matches the publisher\'s screen',
              style: text.labelMedium?.copyWith(color: o.trusted ? s.onSurfaceVariant : s.onSurface),
            ),
            const SizedBox(height: 2),
            SelectableText(o.publisher, style: AppThemeMono.of(context).copyWith(fontSize: 15)),
            const SizedBox(height: 14),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton(onPressed: () => engine.declinePlugin(o.offerId), child: const Text('Decline')),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: FilledButton(
                    onPressed: () => engine.acceptPlugin(o.offerId),
                    child: Text(o.trusted ? 'Install' : 'Trust & install', textAlign: TextAlign.center),
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

class _InstalledTile extends StatelessWidget {
  const _InstalledTile(this.p, this.engine, {required this.connected, required this.idle, required this.simulated});

  final InstalledPlugin p;
  final MeshEngine engine;
  final bool connected;
  final bool idle;
  final bool simulated;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return AppCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(child: Text(p.name, style: text.titleSmall)),
              StatusPill('v${p.version}'),
            ],
          ),
          const SizedBox(height: 4),
          Text(p.description, style: text.bodySmall),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              StatusPill(p.kind, icon: Icons.bolt_rounded),
              StatusPill('${p.bytes} bytes', icon: Icons.memory_rounded),
              if (p.mine) const StatusPill('Published here', tone: Tone.primary, icon: Icons.verified_rounded),
            ],
          ),
          const SizedBox(height: 8),
          Text('Publisher ${p.publisher}', style: text.bodySmall?.copyWith(fontFamily: 'RobotoMono')),
          const SizedBox(height: 12),
          SizedBox(
            width: double.infinity,
            child: FilledButton.icon(
              onPressed: connected && idle
                  ? () => Navigator.of(context).push(
                      MaterialPageRoute<void>(
                        // The document scanner has its own screen; the other catalog plugins draw fractal tiles.
                        builder: (_) => p.kind == DocScanScreen.kind
                            ? DocScanScreen(engine: engine, simulated: simulated)
                            : FractalScreen(engine: engine, simulated: simulated, kind: p.kind, title: p.name),
                      ),
                    )
                  : null,
              icon: const Icon(Icons.play_arrow_rounded),
              label: const Text('Run across the mesh'),
            ),
          ),
          const SizedBox(height: 8),
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: connected ? () => engine.sharePlugin(p.id) : null,
                  icon: const Icon(Icons.ios_share_rounded, size: 18),
                  label: const Text('Share'),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: () async {
                    final ok = await confirmAction(
                      context,
                      title: 'Remove "${p.name}"?',
                      body:
                          'This phone stops offering it to the mesh. You can install it again when someone shares it.',
                      confirmLabel: 'Remove',
                      destructive: true,
                    );
                    if (ok) engine.removePlugin(p.id);
                  },
                  icon: const Icon(Icons.delete_outline_rounded, size: 18),
                  label: const Text('Remove'),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _WhoHasIt extends StatelessWidget {
  const _WhoHasIt(this.p, this.workers);

  final InstalledPlugin p;
  final List<WorkerInfo> workers;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(p.name),
          Wrap(
            spacing: 6,
            runSpacing: 4,
            children: [
              for (final w in workers)
                Chip(
                  avatar: Icon(
                    w.kinds.contains(p.kind) ? Icons.check_circle : Icons.remove_circle_outline,
                    size: 18,
                    color: w.kinds.contains(p.kind)
                        ? toneAccent(context, Tone.success)
                        : Theme.of(context).colorScheme.outline,
                  ),
                  label: Text(w.name),
                  visualDensity: VisualDensity.compact,
                ),
            ],
          ),
        ],
      ),
    );
  }
}

class _DemoTile extends StatelessWidget {
  const _DemoTile({required this.icon, required this.title, required this.subtitle, required this.onPressed});

  final IconData icon;
  final String title;
  final String subtitle;
  final VoidCallback? onPressed;

  @override
  Widget build(BuildContext context) => ListTile(
    contentPadding: EdgeInsets.zero,
    leading: Icon(icon, color: Theme.of(context).colorScheme.error),
    title: Text(title),
    subtitle: Text(subtitle),
    trailing: OutlinedButton(onPressed: onPressed, child: const Text('Share')),
  );
}
