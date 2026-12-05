import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import '../engine/jobs.dart';

/// Synced speakers: every phone in the group plays the same track at the same moment, on one shared clock (each phone
/// learns the coordinator's clock over the mesh), and keeps correcting itself while it plays. The coordinator picks
/// the track and presses play; every phone shows how far its player is from where it should be.
class SpeakersScreen extends StatefulWidget {
  const SpeakersScreen({super.key, required this.engine, this.initial = const MeshState()});

  final MeshEngine engine;
  final MeshState initial;

  @override
  State<SpeakersScreen> createState() => _SpeakersScreenState();
}

class _SpeakersScreenState extends State<SpeakersScreen> {
  bool _working = false;

  Future<void> _run(Future<String?> Function() action) async {
    setState(() => _working = true);
    final error = await action();
    if (!mounted) return;
    setState(() => _working = false);
    if (error != null) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(error)));
  }

  Future<void> _pick() async {
    final picked = await widget.engine.pickAudio();
    if (picked == null) return;
    await _run(() => widget.engine.speakerLoad(path: picked.path, name: picked.name));
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      initialData: widget.initial,
      builder: (context, snap) {
        final st = snap.data ?? const MeshState();
        final sp = st.speakers;
        final text = Theme.of(context).textTheme;
        final coordinator = st.role == MeshRole.coordinator;
        return Scaffold(
          appBar: AppBar(title: const Text('Synced speakers')),
          body: ListView(padding: const EdgeInsets.all(kPagePadding), children: [
            if (st.simulated) ...[
              const Notice(
                tone: Tone.info,
                title: 'Simulated phones have no speakers',
                body: 'They keep the group clock, but only real phones play sound and report how in step they are.',
              ),
              const SizedBox(height: 12),
            ],
            Text('One track, every phone, the same moment', style: text.titleLarge),
            const SizedBox(height: 6),
            Text(
              'Each phone learns the coordinator\'s clock over the mesh (also through other phones), starts on the same '
              'beat and corrects itself every second while it plays. No internet needed.',
              style: text.bodyMedium,
            ),
            const SizedBox(height: 16),
            AppCard(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Row(children: [
                  const Icon(Icons.music_note_rounded),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(sp.trackName ?? (coordinator ? 'No track yet' : 'Waiting for the coordinator\'s track'),
                        style: text.titleSmall),
                  ),
                  if (sp.hasTrack) Text(_clock(sp.trackMs), style: text.bodySmall),
                ]),
                const SizedBox(height: 6),
                Text(_stateLine(sp, coordinator), style: text.bodySmall),
                if (coordinator) ...[
                  const SizedBox(height: 12),
                  Wrap(spacing: 8, runSpacing: 8, children: [
                    OutlinedButton.icon(
                      onPressed: _working ? null : () => _run(() => widget.engine.speakerLoad()),
                      icon: const Icon(Icons.av_timer_rounded),
                      label: const Text('Metronome'),
                    ),
                    OutlinedButton.icon(
                      onPressed: _working ? null : _pick,
                      icon: const Icon(Icons.library_music_outlined),
                      label: const Text('Choose audio'),
                    ),
                  ]),
                  const SizedBox(height: 8),
                  Row(children: [
                    Expanded(
                      child: FilledButton.icon(
                        onPressed: _working || !sp.hasTrack ? null : () => _run(widget.engine.speakerPlay),
                        icon: const Icon(Icons.play_arrow_rounded),
                        label: Text(sp.playing ? 'Restart together' : 'Play on every phone'),
                      ),
                    ),
                    const SizedBox(width: 8),
                    IconButton.outlined(
                      tooltip: 'Stop on every phone',
                      onPressed: sp.playing ? widget.engine.speakerStop : null,
                      icon: const Icon(Icons.stop_rounded),
                    ),
                  ]),
                ],
              ]),
            ),
            const SectionHeader('In step', top: 20, subtitle: 'Player position against the shared plan, checked every second'),
            AppCard(
              child: Column(children: [
                _PhoneRow(
                  name: '${st.name} (this phone)',
                  state: sp.state,
                  errorMs: sp.errorMs,
                  syncBoundMs: coordinator ? 0 : sp.syncBoundMs,
                ),
                for (final p in sp.phones) _PhoneRow(name: p.name, state: p.state, errorMs: p.errorMs, syncBoundMs: p.syncBoundMs),
                if (coordinator && sp.phones.isEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 8),
                    child: Text('Other phones report here once they play.', style: text.bodySmall),
                  ),
              ]),
            ),
          ]),
        );
      },
    );
  }

  static String _stateLine(SpeakerInfo sp, bool coordinator) {
    if (!coordinator && !sp.synced) return 'Syncing with the coordinator\'s clock…';
    final clock = coordinator ? 'This phone keeps the group clock.' : 'Synced to the group clock (±${sp.syncBoundMs ?? 0} ms).';
    if (sp.trackFrom != null && !coordinator) return '$clock Shared by ${sp.trackFrom}.';
    return clock;
  }

  static String _clock(int ms) {
    final s = ms ~/ 1000;
    return '${s ~/ 60}:${(s % 60).toString().padLeft(2, '0')}';
  }
}

class _PhoneRow extends StatelessWidget {
  const _PhoneRow({required this.name, required this.state, this.errorMs, this.syncBoundMs});

  final String name;
  final String state;
  final int? errorMs;
  final int? syncBoundMs;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final e = errorMs;
    final tone = e == null ? Tone.neutral : (e.abs() <= 40 ? Tone.success : Tone.warning);
    final (_, fg) = toneColors(context, tone);
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: Row(children: [
        Container(width: 10, height: 10, decoration: BoxDecoration(color: phoneColor(name), shape: BoxShape.circle)),
        const SizedBox(width: 10),
        Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(name, style: text.bodyMedium, overflow: TextOverflow.ellipsis),
            Text(syncBoundMs != null && syncBoundMs! > 0 ? '$state · clock ±$syncBoundMs ms' : state, style: text.bodySmall),
          ]),
        ),
        const SizedBox(width: 8),
        Text(e == null ? '–' : '${e > 0 ? '+' : ''}$e ms', style: text.titleSmall?.copyWith(color: fg)),
      ]),
    );
  }
}
