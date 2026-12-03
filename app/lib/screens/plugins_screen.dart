import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../widgets/common.dart';
import 'fractal_screen.dart';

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
        final title = Theme.of(context).textTheme.titleMedium;
        final connected = s.role == MeshRole.coordinator || s.workerState == WorkerJoinState.active;
        return Scaffold(
          appBar: AppBar(
            title: const Text('Plugins'),
            bottom: s.simulated ? const PreferredSize(preferredSize: Size.fromHeight(30), child: SimulatedBanner()) : null,
          ),
          body: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              const Text('A plugin is a small WebAssembly program that gives phones a new ability. It runs sealed off: '
                  'no network, files, sensors or other apps, only the data of each task.'),
              const SizedBox(height: 12),
              for (final o in s.pluginOffers) PluginOfferCard(o, engine),
              Text('Installed on this phone', style: title),
              if (s.plugins.isEmpty)
                const Padding(padding: EdgeInsets.all(8), child: Text('None yet. Publish one below, or accept one another phone shares.')),
              for (final p in s.plugins) _InstalledTile(p, engine, connected: connected, idle: s.busy == null, simulated: s.simulated),
              if (s.role == MeshRole.coordinator && s.plugins.isNotEmpty) ...[
                const SizedBox(height: 16),
                Text('Who can run them', style: title),
                const Text('The scheduler only sends a plugin\'s tasks to phones that installed it.'),
                const SizedBox(height: 8),
                for (final p in s.plugins) _WhoHasIt(p, s.workers),
              ],
              const SizedBox(height: 16),
              Text('Publish from this phone', style: title),
              Text('Signed with this phone\'s publisher key ${s.publisherFingerprint}. Other phones show this fingerprint '
                  'when they are asked: compare it with this screen.'),
              for (final c in s.pluginCatalog.where((c) => !c.unsafeDemo))
                ListTile(
                  contentPadding: EdgeInsets.zero,
                  leading: const Icon(Icons.extension),
                  title: Text(c.name),
                  subtitle: Text(c.description),
                  trailing: FilledButton.tonal(
                    onPressed: connected ? () => engine.publishPlugin(c.id) : null,
                    child: const Text('Sign & share'),
                  ),
                ),
              const SizedBox(height: 16),
              Text('Security demos', style: title),
              const Text('Each phone checks every plugin itself. These show what it catches.'),
              if (s.pluginCatalog.any((c) => c.id == 'julia'))
                _DemoTile(
                  icon: Icons.edit_note,
                  title: 'Tampered plugin',
                  subtitle: 'Shares a copy of "Julia set" with one byte of code changed after signing. '
                      'Every phone rejects it: the code no longer matches the signature.',
                  onPressed: connected ? () => engine.publishPlugin('julia', tamper: true) : null,
                ),
              for (final c in s.pluginCatalog.where((c) => c.unsafeDemo))
                _DemoTile(
                  icon: c.id == 'spin' ? Icons.all_inclusive : Icons.public_off,
                  title: c.name,
                  subtitle: c.description,
                  onPressed: connected ? () => engine.publishPlugin(c.id) : null,
                ),
              if (!connected)
                const Padding(
                  padding: EdgeInsets.only(top: 8),
                  child: Text('Start or join a mesh to share plugins.', style: TextStyle(color: Colors.orange)),
                ),
              const SizedBox(height: 16),
              Text('Timeline', style: title),
              Card(child: TimelineList(entries: s.timeline, max: 8)),
            ],
          ),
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
    Widget ok(String text) => Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          const Icon(Icons.check, size: 18, color: Colors.green),
          const SizedBox(width: 6),
          Expanded(child: Text(text)),
        ]);
    return Card(
      color: Theme.of(context).colorScheme.secondaryContainer,
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            const Icon(Icons.extension),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                o.installedVersion == null
                    ? '${o.sharedBy} offers the plugin "${o.name}"'
                    : '${o.sharedBy} offers an update: "${o.name}" v${o.installedVersion} → v${o.version}',
                style: Theme.of(context).textTheme.titleSmall,
              ),
            ),
          ]),
          const SizedBox(height: 6),
          Text(o.description),
          const SizedBox(height: 8),
          ok('Signature valid: the code is exactly what the publisher signed'),
          ok('No access to network, files, sensors or other apps'),
          ok('Memory at most 16 MiB; stopped if a task runs over 10 s'),
          const SizedBox(height: 8),
          Text(
            o.trusted
                ? 'Publisher ${o.publisher} (already trusted on this phone)'
                : 'New publisher ${o.publisher}. Installing means you trust it: check this matches the publisher\'s screen.',
            style: TextStyle(fontWeight: o.trusted ? FontWeight.normal : FontWeight.bold),
          ),
          const SizedBox(height: 8),
          Row(mainAxisAlignment: MainAxisAlignment.end, children: [
            TextButton(onPressed: () => engine.declinePlugin(o.offerId), child: const Text('Decline')),
            const SizedBox(width: 8),
            FilledButton(
              onPressed: () => engine.acceptPlugin(o.offerId),
              child: Text(o.trusted ? 'Install' : 'Trust & install'),
            ),
          ]),
        ]),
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
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 8, 4, 4),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('${p.name}  v${p.version}', style: Theme.of(context).textTheme.titleSmall),
          Text(p.description),
          const SizedBox(height: 4),
          Text('Ability ${p.kind} · ${p.bytes} bytes · publisher ${p.publisher}${p.mine ? ' (this phone)' : ''}',
              style: Theme.of(context).textTheme.bodySmall),
          Row(mainAxisAlignment: MainAxisAlignment.end, children: [
            TextButton(onPressed: () => engine.removePlugin(p.id), child: const Text('Remove')),
            TextButton(onPressed: connected ? () => engine.sharePlugin(p.id) : null, child: const Text('Share')),
            FilledButton.tonal(
              onPressed: connected && idle
                  ? () => Navigator.of(context).push(MaterialPageRoute<void>(
                        builder: (_) => FractalScreen(engine: engine, simulated: simulated, kind: p.kind, title: p.name),
                      ))
                  : null,
              child: const Text('Run across the mesh'),
            ),
          ]),
        ]),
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
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(p.name),
        Wrap(spacing: 6, runSpacing: 4, children: [
          for (final w in workers)
            Chip(
              avatar: Icon(w.kinds.contains(p.kind) ? Icons.check_circle : Icons.remove_circle_outline,
                  size: 18, color: w.kinds.contains(p.kind) ? Colors.green : Colors.grey),
              label: Text(w.name),
              visualDensity: VisualDensity.compact,
            ),
        ]),
      ]),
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
        leading: Icon(icon, color: Colors.redAccent),
        title: Text(title),
        subtitle: Text(subtitle),
        trailing: OutlinedButton(onPressed: onPressed, child: const Text('Share')),
      );
}
