import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import '../widgets/mesh_bar.dart';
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

  @override
  void initState() {
    super.initState();
    widget.engine.speakersOpen++; // the player is on screen: no now-playing bar
  }

  @override
  void dispose() {
    widget.engine.speakersOpen--;
    super.dispose();
  }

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
          body: Column(children: [
            MeshBar(engine: widget.engine),
            Expanded(
              child: ListView(padding: const EdgeInsets.all(kPagePadding), children: [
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
              'beat and corrects itself twice a second while it plays. No internet needed.',
              style: text.bodyMedium,
            ),
            const SizedBox(height: 16),
            _Player(
              sp: sp,
              coordinator: coordinator,
              working: _working,
              onMetronome: () => _run(() => widget.engine.speakerLoad()),
              onChoose: _pick,
              onPlayPause: () => _run(() {
                if (sp.playing) return widget.engine.speakerPause();
                if (sp.paused) return widget.engine.speakerResume(sp.positionMs);
                return widget.engine.speakerPlay();
              }),
              onRestart: () => _run(widget.engine.speakerPlay),
              onStop: widget.engine.speakerStop,
              onSeek: (ms) => _run(() => widget.engine.speakerSeek(ms)),
              onRepeat: (on) => _run(() => widget.engine.speakerRepeat(on)),
              onMute: (on) => widget.engine.speakerMute(on),
              stateLine: _stateLine(sp, coordinator),
            ),
            const SectionHeader('In step', top: 20, subtitle: 'Player position against the shared plan, checked twice a second'),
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
            ),
          ]),
        );
      },
    );
  }

  static String _stateLine(SpeakerInfo sp, bool coordinator) {
    if (!coordinator && !sp.synced) return 'Syncing with the coordinator\'s clock…';
    if (sp.paused) return 'Paused on every phone';
    final clock = coordinator ? 'This phone keeps the group clock.' : 'Synced to the group clock (±${sp.syncBoundMs ?? 0} ms).';
    if (sp.trackFrom != null && !coordinator) return '$clock Shared by ${sp.trackFrom}.';
    return clock;
  }

}

String _clock(int ms) {
  final s = ms ~/ 1000;
  return '${s ~/ 60}:${(s % 60).toString().padLeft(2, '0')}';
}

/// A small music player. The coordinator controls every phone from here; other phones follow and can only mute
/// themselves.
class _Player extends StatefulWidget {
  const _Player({
    required this.sp,
    required this.coordinator,
    required this.working,
    required this.onMetronome,
    required this.onChoose,
    required this.onPlayPause,
    required this.onRestart,
    required this.onStop,
    required this.onSeek,
    required this.onRepeat,
    required this.onMute,
    required this.stateLine,
  });

  final SpeakerInfo sp;
  final bool coordinator;
  final bool working;
  final VoidCallback onMetronome;
  final VoidCallback onChoose;
  final VoidCallback onPlayPause;
  final VoidCallback onRestart;
  final VoidCallback onStop;
  final ValueChanged<int> onSeek;
  final ValueChanged<bool> onRepeat;
  final ValueChanged<bool> onMute;
  final String stateLine;

  @override
  State<_Player> createState() => _PlayerState();
}

class _PlayerState extends State<_Player> {
  /// While the thumb is held, the slider shows this instead of the group's position.
  double? _drag;

  @override
  Widget build(BuildContext context) {
    final sp = widget.sp;
    final c = widget.coordinator;
    final text = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final total = sp.trackMs <= 0 ? 1 : sp.trackMs;
    final pos = (_drag ?? sp.positionMs.toDouble()).clamp(0, total.toDouble()).toDouble();
    final metronome = sp.trackName?.startsWith('Metronome') ?? false;
    final canPlay = c && sp.hasTrack && !widget.working;
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Container(
            width: 52,
            height: 52,
            decoration: BoxDecoration(color: s.primaryContainer, borderRadius: BorderRadius.circular(14)),
            child: Icon(
              metronome ? Icons.av_timer_rounded : Icons.music_note_rounded,
              color: s.onPrimaryContainer,
              size: 28,
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(
                sp.trackName ?? (c ? 'No track yet' : 'Waiting for the coordinator\'s track'),
                style: text.titleMedium,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
              ),
              const SizedBox(height: 2),
              Text(widget.stateLine, style: text.bodySmall),
            ]),
          ),
        ]),
        if (sp.hasTrack) ...[
          const SizedBox(height: 8),
          if (c)
            Slider(
              value: pos,
              max: total.toDouble(),
              semanticFormatterCallback: (v) => _clock(v.round()),
              onChanged: widget.working ? null : (v) => setState(() => _drag = v),
              onChangeEnd: (v) {
                setState(() => _drag = null);
                widget.onSeek(v.round());
              },
            )
          else
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 10),
              child: LinearProgressIndicator(value: pos / total, borderRadius: BorderRadius.circular(4)),
            ),
          Padding(
            padding: EdgeInsets.symmetric(horizontal: c ? 24 : 0),
            child: Row(children: [
              Text(_clock(pos.round()), style: text.bodySmall),
              const Spacer(),
              Text(_clock(sp.trackMs), style: text.bodySmall),
            ]),
          ),
        ],
        const SizedBox(height: 8),
        Row(mainAxisAlignment: MainAxisAlignment.center, children: [
          if (c) ...[
            IconButton(
              tooltip: sp.repeat ? 'Repeat is on' : 'Repeat is off',
              isSelected: sp.repeat,
              onPressed: canPlay ? () => widget.onRepeat(!sp.repeat) : null,
              icon: const Icon(Icons.repeat_rounded),
              selectedIcon: Icon(Icons.repeat_on_rounded, color: s.primary),
            ),
            IconButton(
              tooltip: 'Restart together',
              onPressed: canPlay ? widget.onRestart : null,
              icon: const Icon(Icons.replay_rounded),
            ),
            const SizedBox(width: 8),
            IconButton.filled(
              iconSize: 36,
              tooltip: sp.playing ? 'Pause every phone' : 'Play on every phone',
              onPressed: canPlay ? widget.onPlayPause : null,
              icon: Icon(sp.playing ? Icons.pause_rounded : Icons.play_arrow_rounded),
            ),
            const SizedBox(width: 8),
            IconButton(
              tooltip: 'Stop on every phone',
              onPressed: c && (sp.playing || sp.paused) ? widget.onStop : null,
              icon: const Icon(Icons.stop_rounded),
            ),
          ],
          IconButton(
            tooltip: sp.muted ? 'Unmute this phone' : 'Mute this phone',
            isSelected: sp.muted,
            onPressed: () => widget.onMute(!sp.muted),
            icon: const Icon(Icons.volume_up_rounded),
            selectedIcon: Icon(Icons.volume_off_rounded, color: s.error),
          ),
        ]),
        if (c) ...[
          const Divider(height: 24),
          Text('Track', style: text.labelLarge),
          const SizedBox(height: 8),
          Wrap(spacing: 8, runSpacing: 8, children: [
            FilledButton.tonalIcon(
              onPressed: widget.working ? null : widget.onMetronome,
              icon: const Icon(Icons.av_timer_rounded),
              label: const Text('Metronome'),
            ),
            FilledButton.tonalIcon(
              onPressed: widget.working ? null : widget.onChoose,
              icon: const Icon(Icons.library_music_outlined),
              label: const Text('Choose audio'),
            ),
          ]),
        ] else
          Padding(
            padding: const EdgeInsets.only(top: 4),
            child: Text('The coordinator controls playback for the group.', style: text.bodySmall, textAlign: TextAlign.center),
          ),
      ]),
    );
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
