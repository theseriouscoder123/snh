import 'package:flutter/material.dart';

import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/components.dart';
import '../../ui/permissions.dart';
import '../../ui/illustrations.dart';

/// A phone with the right code asking to join. Approve only if its 4 digits match the ones on that phone.
class JoinRequestCard extends StatelessWidget {
  const JoinRequestCard(this.p, this.engine, {super.key});

  final PendingJoin p;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    return Card(
      color: s.primaryContainer.withValues(alpha: 0.55),
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(18),
        side: BorderSide(color: s.primary.withValues(alpha: 0.6)),
      ),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.person_add_alt_1_rounded, color: s.primary),
                const SizedBox(width: 10),
                Expanded(child: Text('${p.name} wants to join', style: text.titleMedium)),
              ],
            ),
            const SizedBox(height: 10),
            Text('Approve only if ${p.name} shows the same code:', style: text.bodyMedium),
            const SizedBox(height: 6),
            CodeText(p.verifyCode, size: 32),
            const SizedBox(height: 14),
            Row(
              children: [
                Expanded(
                  child: OutlinedButton(onPressed: () => engine.deny(p.id), child: const Text('Deny')),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: FilledButton(onPressed: () => engine.approve(p.id), child: const Text('Approve')),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

/// One thing the mesh can do, as a dashboard tile. Always says whether it's ready, and why not.
class UseCaseTile extends StatelessWidget {
  const UseCaseTile({
    super.key,
    required this.icon,
    required this.title,
    required this.subtitle,
    required this.status,
    required this.open,
    this.tone = Tone.success,
    this.enabled = true,
    this.art,
    this.badge = 0,
  });

  /// Illustration shown across the top of the tile (falls back to the icon).
  final Art? art;

  /// A count in the tile's corner, e.g. unread messages (hidden at 0).
  final int badge;
  final IconData icon;
  final String title;
  final String subtitle;

  /// Live readiness, e.g. "3 phones ready" or "No phone has internet".
  final String status;
  final Tone tone;
  final bool enabled;
  final Widget Function() open;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final accent = toneAccent(context, tone);
    return Semantics(
      button: true,
      enabled: enabled,
      label: '$title. ${badge > 0 ? '$badge new. ' : ''}$subtitle. $status',
      excludeSemantics: true,
      child: Card(
        child: InkWell(
          onTap: enabled ? () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => open())) : null,
          child: Opacity(
            opacity: enabled ? 1 : 0.55,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (art != null)
                  Stack(children: [
                    ArtPanel(art!, height: 96, radius: 0),
                    if (badge > 0)
                      Positioned(
                        top: 8,
                        right: 8,
                        child: Badge(
                          largeSize: 22,
                          padding: const EdgeInsets.symmetric(horizontal: 7),
                          label: Text(badge > 99 ? '99+' : '$badge'),
                        ),
                      ),
                  ]),
                Expanded(
                  child: Padding(
                    padding: const EdgeInsets.all(16),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        if (art == null) ...[
                          Container(
                            width: 42,
                            height: 42,
                            decoration: BoxDecoration(
                              color: s.primaryContainer,
                              borderRadius: BorderRadius.circular(12),
                            ),
                            child: Icon(icon, color: s.onPrimaryContainer, size: 22),
                          ),
                          const SizedBox(height: 14),
                        ],
                        Text(title, style: text.titleSmall),
                        const SizedBox(height: 4),
                        Text(subtitle, style: text.bodySmall, maxLines: 2, overflow: TextOverflow.ellipsis),
                        const Spacer(),
                        const SizedBox(height: 12),
                        Row(
                          children: [
                            Icon(
                              switch (tone) {
                                Tone.success => Icons.check_circle_rounded,
                                Tone.warning => Icons.error_outline_rounded,
                                Tone.error => Icons.cancel_rounded,
                                _ => Icons.circle,
                              },
                              size: 14,
                              color: accent,
                            ),
                            const SizedBox(width: 6),
                            Expanded(
                              child: Text(
                                status,
                                style: text.labelSmall?.copyWith(color: s.onSurfaceVariant, letterSpacing: 0.2),
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Lays tiles out two per row with equal heights per row (one per row on narrow screens or very large text).
class TileGrid extends StatelessWidget {
  const TileGrid({super.key, required this.children});

  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, box) {
        final big = MediaQuery.textScalerOf(context).scale(1) > 1.6;
        final cols = box.maxWidth < 340 || big ? 1 : 2;
        final rows = <Widget>[];
        for (var i = 0; i < children.length; i += cols) {
          final row = children.sublist(i, (i + cols).clamp(0, children.length));
          rows.add(
            Padding(
              padding: const EdgeInsets.only(bottom: 12),
              child: IntrinsicHeight(
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    for (var k = 0; k < cols; k++) ...[
                      if (k > 0) const SizedBox(width: 12),
                      Expanded(child: k < row.length ? row[k] : const SizedBox.shrink()),
                    ],
                  ],
                ),
              ),
            ),
          );
        }
        return Column(children: rows);
      },
    );
  }
}

/// Plain-language name of a task kind (what a phone can do).
String abilityLabel(String k) => switch (k) {
  'hash' => 'Benchmark',
  'mandelbrot' => 'Fractal',
  'fetch' => 'Internet',
  'label' => 'Photo ML',
  'listen' => 'Microphone',
  'sense' => 'Sensors',
  'camera' => 'Camera',
  'stt.hi' => 'Hindi speech-to-text',
  'stt.en' => 'English speech-to-text',
  'translate.hi-en' => 'Translate hi→en',
  'translate.en-hi' => 'Translate en→hi',
  'speak.hi' => 'Speaks Hindi',
  'speak.en' => 'Speaks English',
  _ when k.startsWith('plugin.') => 'Plugin: ${k.substring(7)}',
  _ => k,
};

/// What this phone offers the mesh, plus the one-time translation download.
class AbilitiesCard extends StatelessWidget {
  const AbilitiesCard(this.state, this.engine, {super.key});

  final MeshState state;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    return AppCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [for (final k in state.myKinds) Chip(label: Text(abilityLabel(k)))],
          ),
          // Microphone and camera are asked when needed, not at onboarding: offer them here so this phone can lend
          // its mic (interpreter, sensing) and camera (sensing) to the mesh.
          PermissionsCard(engine: engine, groups: const ['microphone', 'camera'], onlyMissing: true, framed: false),
          if (!state.translationReady) ...[
            const SizedBox(height: 12),
            OutlinedButton.icon(
              onPressed: state.translationDownloading ? null : engine.downloadTranslation,
              icon: state.translationDownloading
                  ? const SizedBox.square(dimension: 18, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.download_rounded),
              label: Text(
                state.translationDownloading ? 'Downloading translation…' : 'Add offline translation (~60 MB)',
              ),
            ),
          ],
        ],
      ),
    );
  }
}
