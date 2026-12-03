import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../widgets/common.dart';
import '../widgets/task_chart.dart';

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
        return Scaffold(
          appBar: AppBar(
            title: const Text('Live interpreter'),
            bottom: widget.simulated
                ? const PreferredSize(preferredSize: Size.fromHeight(30), child: SimulatedBanner())
                : null,
          ),
          body: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              const Text('Each step runs on a different phone, with no internet: one phone listens, another turns speech '
                  'into text, a third translates and a fourth speaks. While one sentence is translated, the next is '
                  'already being recorded.'),
              const SizedBox(height: 12),
              SegmentedButton<String>(
                segments: const [
                  ButtonSegment(value: 'HI_EN', label: Text('Hindi → English')),
                  ButtonSegment(value: 'EN_HI', label: Text('English → Hindi')),
                ],
                selected: {_direction},
                onSelectionChanged: running ? null : (v) => setState(() => _direction = v.first),
              ),
              const SizedBox(height: 12),
              for (var i = 0; i < 4; i++)
                _StageCard(
                  icon: _stageIcons[i],
                  title: _stageNames[i],
                  phones: capable[i],
                  pinned: pins[i],
                  enabled: !running,
                  onPin: (p) => setState(() => _pins[i] = p),
                ),
              if (missing.isEmpty)
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton.icon(
                    onPressed: running ? null : () => setState(() => _pins.setAll(0, spread(capable, local))),
                    icon: const Icon(Icons.call_split),
                    label: const Text('Spread across phones (one step per phone)'),
                  ),
                ),
              if (missing.isNotEmpty)
                Card(
                  color: Theme.of(context).colorScheme.errorContainer,
                  child: ListTile(
                    leading: const Icon(Icons.warning_amber),
                    title: Text('No phone can do: ${missing.join(', ')}'),
                    subtitle: Text(missing.contains('Translate')
                        ? 'Download offline translation on at least one phone (needs internet once).'
                        : 'Check microphone permission and that the speech models finished loading.'),
                  ),
                ),
              if (!state.translationReady)
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton.icon(
                    onPressed: state.translationDownloading ? null : widget.engine.downloadTranslation,
                    icon: state.translationDownloading
                        ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.download),
                    label: Text(state.translationDownloading
                        ? 'Downloading translation models…'
                        : 'Download offline translation on this phone (~60 MB)'),
                  ),
                ),
              const SizedBox(height: 8),
              Row(children: [
                Expanded(
                  child: FilledButton.icon(
                    onPressed: running
                        ? widget.engine.stopInterpreter
                        : (idle && missing.isEmpty
                            ? () => widget.engine.startInterpreter(direction: _direction, pins: pins)
                            : null),
                    icon: Icon(running ? Icons.stop : Icons.play_arrow),
                    label: Text(running ? 'Stop' : 'Start interpreting'),
                  ),
                ),
                const SizedBox(width: 8),
                OutlinedButton(
                  onPressed: idle && missing.isEmpty
                      ? () => widget.engine.interpreterSelfTest(direction: _direction, pins: pins)
                      : null,
                  child: const Text('Self-test'),
                ),
              ]),
              const Padding(
                padding: EdgeInsets.only(top: 4),
                child: Text('Self-test uses a synthesized voice instead of a person, to check every phone\'s part.',
                    style: TextStyle(fontSize: 12)),
              ),
              if (_error != null)
                Padding(
                  padding: const EdgeInsets.only(top: 8),
                  child: Text('Failed: $_error', style: TextStyle(color: Theme.of(context).colorScheme.error)),
                ),
              if (running && sentences.isEmpty)
                const Padding(padding: EdgeInsets.only(top: 16), child: Text('Listening… speak a sentence, then pause.')),
              const SizedBox(height: 8),
              for (final s in sentences) _SentenceCard(s, _stageIcons),
              JobTaskChart(
                log: widget.engine.tasks,
                kinds: const {'interpreter'},
                label: (s) => 'Sentence ${s.task + 1}, ${const ['listen', 'speech-to-text', 'translate', 'speak'][s.stage.clamp(0, 3)]}',
              ),
            ],
          ),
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
    required this.icon,
    required this.title,
    required this.phones,
    required this.pinned,
    required this.enabled,
    required this.onPin,
  });

  final IconData icon;
  final String title;
  final List<String> phones;
  final String? pinned;
  final bool enabled;
  final ValueChanged<String?> onPin;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Card(
      child: ListTile(
        leading: Icon(icon, color: phones.isEmpty ? scheme.error : scheme.primary),
        title: Text(title),
        subtitle: phones.isEmpty
            ? Text('no phone can do this yet', style: TextStyle(color: scheme.error))
            : Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Wrap(spacing: 8, runSpacing: 2, children: [
                  for (final p in phones)
                    Row(mainAxisSize: MainAxisSize.min, children: [
                      CircleAvatar(radius: 5, backgroundColor: phoneColor(p)),
                      const SizedBox(width: 3),
                      Text(p, style: const TextStyle(fontSize: 12)),
                    ]),
                ]),
                Row(children: [
                  const Text('Runs on: ', style: TextStyle(fontSize: 13)),
                  DropdownButton<String?>(
                    value: pinned,
                    isDense: true,
                    onChanged: enabled ? onPin : null,
                    items: [
                      const DropdownMenuItem(value: null, child: Text('Any phone (fastest free)')),
                      for (final p in phones) DropdownMenuItem(value: p, child: Text(p)),
                    ],
                  ),
                ]),
              ]),
      ),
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
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Text('Sentence ${s.number + 1}', style: theme.textTheme.labelLarge),
            if (s.synthetic) ...[
              const SizedBox(width: 8),
              const Chip(label: Text('synthetic test voice'), visualDensity: VisualDensity.compact),
            ],
            const Spacer(),
            Text(status, style: theme.textTheme.bodySmall),
          ]),
          if (s.heard.isNotEmpty) Text(s.heard, style: theme.textTheme.titleMedium),
          if (s.translated.isNotEmpty)
            Text(s.translated, style: theme.textTheme.titleMedium?.copyWith(color: theme.colorScheme.primary)),
          const SizedBox(height: 6),
          Wrap(spacing: 6, runSpacing: 4, children: [
            for (var i = 0; i < 4; i++)
              if (s.stages[i] case (final phone, final ms))
                Chip(
                  visualDensity: VisualDensity.compact,
                  avatar: Icon(icons[i], size: 16, color: phoneColor(phone)),
                  label: Text('$phone · ${i == 0 ? '${(ms / 1000).toStringAsFixed(1)} s audio' : '$ms ms'}',
                      style: const TextStyle(fontSize: 11)),
                ),
          ]),
        ]),
      ),
    );
  }
}
