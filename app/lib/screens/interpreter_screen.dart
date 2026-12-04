import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import '../ui/permissions.dart';
import '../widgets/task_chart.dart';
import '../ui/illustrations.dart';

/// Feature #2: a live interpreter where each step runs on a different phone, offline:
/// listen (mic phone) → speech-to-text → translate → speak (speaker phone).
class InterpreterScreen extends StatefulWidget {
  const InterpreterScreen({super.key, required this.engine, this.simulated = false});

  final MeshEngine engine;
  final bool simulated;

  @override
  State<InterpreterScreen> createState() => _InterpreterScreenState();
}

/// What we know about one sentence so far.
class _Sentence {
  _Sentence(this.number);
  final int number;
  String heard = '';
  String translated = '';
  String? error;
  bool synthetic = false;
  bool empty = false;
  final Map<int, (String phone, int ms)> stages = {};
}

class _InterpreterScreenState extends State<InterpreterScreen> {
  StreamSubscription<JobEvent>? _sub;
  String _direction = 'HI_EN';
  /// Phone pinned to each stage (listen, speech-to-text, translate, speak); null = any phone that can do it.
  final List<String?> _pins = [null, null, null, null];
  String? _jobId;
  final Map<int, _Sentence> _sentences = {};
  String? _error;

  static const _stageNames = ['Listen', 'Speech to text', 'Translate', 'Speak'];
  static const _stageIcons = [Icons.mic, Icons.text_fields, Icons.translate, Icons.volume_up];

  String get _from => _direction == 'HI_EN' ? 'hi' : 'en';
  String get _to => _direction == 'HI_EN' ? 'en' : 'hi';
  List<String> get _stageKinds => ['listen', 'stt.$_from', 'translate.$_from-$_to', 'speak.$_to'];

  @override
  void initState() {
    super.initState();
    _sub = widget.engine.jobs.listen(_onEvent);
    // The interpreter is where the microphone is first needed: ask now (once), so this phone can listen.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) ensurePermission(context, widget.engine, 'microphone');
    });
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  void _onEvent(JobEvent e) {
    switch (e) {
      case JobStarted(kind: 'interpreter'):
        setState(() {
          _jobId = e.jobId;
          _sentences.clear();
          _error = null;
        });
      case UtteranceStage() when e.jobId == _jobId:
        setState(() {
          final s = _sentences.putIfAbsent(e.sentence, () => _Sentence(e.sentence));
          s.stages[e.stage] = (e.phone, e.stageMs);
          if (e.heard.isNotEmpty) s.heard = e.heard;
          if (e.translated.isNotEmpty) s.translated = e.translated;
          s.error = e.error ?? s.error;
          s.synthetic = e.synthetic;
          s.empty = e.stage >= 1 && e.empty;
        });
      case JobFailed() when e.jobId == _jobId:
        setState(() => _error = e.message);
      default:
    }
  }

  List<String> _phonesFor(MeshState s, String kind) =>
      [for (final w in s.workers) if (w.status == WorkerStatus.alive && w.kinds.contains(kind)) w.name];

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        final running = state.busy == 'Interpreter';
        final idle = state.busy == null;
        final capable = [for (final k in _stageKinds) _phonesFor(state, k)];
        final missing = [for (var i = 0; i < 4; i++) if (capable[i].isEmpty) _stageNames[i]];
        // A pinned phone that left the mesh (or lost the ability) falls back to "any phone".
        final pins = [for (var i = 0; i < 4; i++) capable[i].contains(_pins[i]) ? _pins[i] : null];
        final local = [for (final w in state.workers) if (w.isLocal) w.name].firstOrNull;
        final sentences = _sentences.values.toList()..sort((a, b) => b.number.compareTo(a.number));
        return PageScaffold(
          title: 'Live interpreter',
          simulated: widget.simulated,
          bottomBar: Row(children: [
            Expanded(
              flex: 3,
              child: FilledButton.icon(
                style: running
                    ? FilledButton.styleFrom(
                        backgroundColor: Theme.of(context).colorScheme.error,
                        foregroundColor: Theme.of(context).colorScheme.onError)
                    : null,
                onPressed: running
                    ? widget.engine.stopInterpreter
                    : (idle && missing.isEmpty ? () => widget.engine.startInterpreter(direction: _direction, pins: pins) : null),
                icon: Icon(running ? Icons.stop_rounded : Icons.mic_rounded),
                label: Text(running ? 'Stop' : 'Start interpreting'),
              ),
            ),
            const SizedBox(width: 10),
            Expanded(
              flex: 2,
              child: OutlinedButton(
                onPressed: idle && missing.isEmpty ? () => widget.engine.interpreterSelfTest(direction: _direction, pins: pins) : null,
                child: const Text('Self-test'),
              ),
            ),
          ]),
          children: [
            const FeatureHeader(Art.interpreter, 'Speak in one language, hear the other. Each step runs on a different phone.'),
            const SizedBox(height: 8),
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'HI_EN', label: Text('Hindi → English')),
                ButtonSegment(value: 'EN_HI', label: Text('English → Hindi')),
              ],
              selected: {_direction},
              showSelectedIcon: false,
              onSelectionChanged: running ? null : (v) => setState(() => _direction = v.first),
            ),
            SectionHeader(
              'Pipeline',
              top: 20,
              action: missing.isEmpty
                  ? TextButton.icon(
                      onPressed: running ? null : () => setState(() => _pins.setAll(0, spread(capable, local))),
                      icon: const Icon(Icons.call_split_rounded, size: 18),
                      label: const Text('Spread out'),
                    )
                  : null,
            ),
            for (var i = 0; i < 4; i++)
              _StageCard(
                step: i + 1,
                last: i == 3,
                icon: _stageIcons[i],
                title: _stageNames[i],
                phones: capable[i],
                pinned: pins[i],
                enabled: !running,
                onPin: (p) => setState(() => _pins[i] = p),
              ),
            if (missing.isNotEmpty) ...[
              const SizedBox(height: 8),
              Notice(
                tone: Tone.warning,
                title: 'No phone can do: ${missing.join(', ')}',
                body: missing.contains('Translate')
                    ? 'Add offline translation on at least one phone (needs internet once).'
                    : 'Check microphone permission and that the speech models have loaded.',
              ),
            ],
            if (!state.translationReady) ...[
              const SizedBox(height: 10),
              OutlinedButton.icon(
                onPressed: state.translationDownloading ? null : widget.engine.downloadTranslation,
                icon: state.translationDownloading
                    ? const SizedBox.square(dimension: 18, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.download_rounded),
                label: Text(state.translationDownloading ? 'Downloading translation…' : 'Add offline translation here (~60 MB)'),
              ),
            ],

            if (_error != null) ...[
              const SizedBox(height: 12),
              Notice(tone: Tone.error, title: 'The interpreter stopped', body: _error),
            ],
            if (running && sentences.isEmpty) ...[
              const SizedBox(height: 16),
              const Notice(tone: Tone.primary, icon: Icons.graphic_eq_rounded, title: 'Listening…', body: 'Speak a sentence, then pause.'),
            ],
            if (sentences.isNotEmpty) const SectionHeader('Sentences'),
            for (final s in sentences) ...[_SentenceCard(s, _stageIcons), const SizedBox(height: 10)],
            const SizedBox(height: 6),
            JobTaskChart(
              log: widget.engine.tasks,
              kinds: const {'interpreter'},
              label: (s) => 'Sentence ${s.task + 1}, ${const ['listen', 'speech-to-text', 'translate', 'speak'][s.stage.clamp(0, 3)]}',
            ),
          ],
        );
      },
    );
  }
}

/// Gives each stage a different phone where possible, so the split is visible (left alone, the scheduler puts the
/// middle stages on the fastest free phone). This phone listens if it can, since it's the one the speaker holds.
/// Stages are filled hardest-to-place first (fewest capable phones); a stage with no free phone stays "any phone".
List<String?> spread(List<List<String>> capable, String? thisPhone) {
  final pins = List<String?>.filled(capable.length, null);
  final used = <String>{};
  if (thisPhone != null && capable[0].contains(thisPhone)) {
    pins[0] = thisPhone;
    used.add(thisPhone);
  }
  final order = [for (var i = 0; i < capable.length; i++) if (pins[i] == null) i]
    ..sort((a, b) => capable[a].length.compareTo(capable[b].length));
  for (final i in order) {
    final free = capable[i].where((p) => !used.contains(p)).firstOrNull;
    if (free != null) {
      pins[i] = free;
      used.add(free);
    }
  }
  return pins;
}

class _StageCard extends StatelessWidget {
  const _StageCard({
    required this.step,
    required this.last,
    required this.icon,
    required this.title,
    required this.phones,
    required this.pinned,
    required this.enabled,
    required this.onPin,
  });

  final int step;
  final bool last;
  final IconData icon;
  final String title;
  final List<String> phones;
  final String? pinned;
  final bool enabled;
  final ValueChanged<String?> onPin;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final none = phones.isEmpty;
    return IntrinsicHeight(
      child: Row(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        // Step number with a connector line to the next step.
        SizedBox(
          width: 36,
          child: Column(children: [
            Container(
              width: 30,
              height: 30,
              alignment: Alignment.center,
              decoration: BoxDecoration(color: none ? scheme.errorContainer : scheme.primaryContainer, shape: BoxShape.circle),
              child: Text('$step', style: text.labelLarge?.copyWith(color: none ? scheme.onErrorContainer : scheme.onPrimaryContainer)),
            ),
            if (!last) Expanded(child: Container(width: 2, color: scheme.outlineVariant)),
          ]),
        ),
        const SizedBox(width: 10),
        Expanded(
          child: Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: AppCard(
              padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Row(children: [
                  Icon(icon, size: 20, color: none ? scheme.error : scheme.primary),
                  const SizedBox(width: 8),
                  Expanded(child: Text(title, style: text.titleSmall)),
                  if (none) const StatusPill('No phone', tone: Tone.error, icon: Icons.block_rounded),
                ]),
                if (!none) ...[
                  const SizedBox(height: 10),
                  DropdownButtonFormField<String?>(
                    initialValue: pinned,
                    isDense: true,
                    style: text.bodyMedium,
                    decoration: const InputDecoration(labelText: 'Runs on', contentPadding: EdgeInsets.symmetric(horizontal: 12, vertical: 10)),
                    onChanged: enabled ? onPin : null,
                    items: [
                      const DropdownMenuItem(value: null, child: Text('Any phone (fastest free)')),
                      for (final p in phones) DropdownMenuItem(value: p, child: Text(p)),
                    ],
                  ),
                ],
              ]),
            ),
          ),
        ),
      ]),
    );
  }
}

class _SentenceCard extends StatelessWidget {
  const _SentenceCard(this.s, this.icons);

  final _Sentence s;
  final List<IconData> icons;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final status = s.error != null
        ? 'Failed: ${s.error}'
        : s.empty
            ? 'Nothing understood (silence or noise)'
            : s.stages.containsKey(3)
                ? 'Spoken'
                : s.stages.containsKey(2)
                    ? 'Speaking…'
                    : s.stages.containsKey(1)
                        ? 'Translating…'
                        : 'Recognising…';
    return Semantics(
      liveRegion: true,
      child: AppCard(
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Text('Sentence ${s.number + 1}', style: theme.textTheme.labelLarge),
            if (s.synthetic) ...[
              const SizedBox(width: 8),
              const StatusPill('Test voice', tone: Tone.info),
            ],
            const Spacer(),
            Flexible(child: Text(status, style: theme.textTheme.bodySmall, textAlign: TextAlign.end)),
          ]),
          if (s.heard.isNotEmpty) Text(s.heard, style: theme.textTheme.titleMedium),
          if (s.translated.isNotEmpty)
            Text(s.translated, style: theme.textTheme.titleMedium?.copyWith(color: theme.colorScheme.primary)),
          const SizedBox(height: 10),
          Wrap(spacing: 6, runSpacing: 6, children: [
            for (var i = 0; i < 4; i++)
              if (s.stages[i] case (final phone, final ms))
                StatusPill('$phone · ${i == 0 ? '${(ms / 1000).toStringAsFixed(1)} s audio' : '$ms ms'}', icon: icons[i]),
          ]),
        ]),
      ),
    );
  }
}
