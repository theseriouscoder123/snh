import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../engine/jobs.dart' show phoneColor;
import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/components.dart';
import '../../ui/permissions.dart';
import 'media_job.dart';
import '../../widgets/mesh_bar.dart';

/// Long-recording transcription: a lecture, meeting or interview becomes searchable text, fully offline. The recording
/// is cut into ~30 s pieces at quiet moments and each phone with the speech model turns some of them into text.
class TranscribeScreen extends StatefulWidget {
  const TranscribeScreen({super.key, required this.engine, this.simulated = false});

  static const prefix = 'transcribe.';

  final MeshEngine engine;
  final bool simulated;

  @override
  State<TranscribeScreen> createState() => _TranscribeScreenState();
}

class _TranscribeScreenState extends State<TranscribeScreen> {
  late final MediaJob _job = MediaJob(widget.engine, TranscribeScreen.prefix)..addListener(_changed);
  String _lang = 'en';
  bool _thisPhoneOnly = false;
  ({String path, String name, int? ms})? _file;
  bool _recording = false;
  final _watch = Stopwatch();
  Timer? _tick;
  final _search = TextEditingController();

  void _changed() => setState(() {});

  @override
  void dispose() {
    _tick?.cancel();
    if (_recording) widget.engine.recordStop();
    _job.dispose();
    _search.dispose();
    super.dispose();
  }

  Future<void> _record() async {
    if (_recording) {
      _tick?.cancel();
      _watch.stop();
      final r = await widget.engine.recordStop();
      setState(() {
        _recording = false;
        if (r != null) _file = (path: r.path, name: 'Recording', ms: r.ms);
      });
      return;
    }
    if (!await ensurePermission(context, widget.engine, 'microphone')) return;
    final error = await widget.engine.recordStart('recording-${DateTime.now().millisecondsSinceEpoch}');
    if (!mounted) return;
    if (error != null) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Can\'t record: $error')));
      return;
    }
    _job.reset();
    _watch
      ..reset()
      ..start();
    _tick = Timer.periodic(const Duration(milliseconds: 500), (_) => setState(() {}));
    setState(() {
      _recording = true;
      _file = null;
    });
  }

  Future<void> _choose() async {
    final picked = await widget.engine.pickAudio();
    if (picked == null) return;
    _job.reset();
    setState(() => _file = (path: picked.path, name: picked.name, ms: null));
  }

  Future<void> _start() async {
    final f = _file;
    if (f == null) return;
    _search.clear();
    _job.begin();
    await widget.engine.transcribeJob(f.path, lang: _lang, thisPhoneOnly: _thisPhoneOnly);
  }

  String get _text {
    final p = _job.done?.str('txt');
    return p == null ? '' : File(p).readAsStringSync();
  }

  List<({int startMs, String text})> get _pieces => [
        for (final p in (_job.done?.data['pieces'] as List? ?? const []).cast<Map>())
          if ((p['text'] as String? ?? '').trim().isNotEmpty) (startMs: (p['startMs'] as num).toInt(), text: p['text'] as String),
      ];

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final st = snap.data;
        final text = Theme.of(context).textTheme;
        final job = _job;
        final idle = st?.busy == null && !job.running && !_recording;
        final coordinator = st?.role == MeshRole.coordinator;
        final kind = '${TranscribeScreen.prefix}$_lang';
        final withModel = st?.workers.where((w) => w.status == WorkerStatus.alive && w.kinds.contains(kind)).map((w) => w.name).toList() ?? [];
        final d = job.done;
        final q = _search.text.trim().toLowerCase();

        return PageScaffold(
          title: 'Transcribe',
          header: MeshBar(engine: widget.engine, kinds: {kind}, unit: 'piece'),
          simulated: widget.simulated,
          bottomBar: Row(children: [
            Expanded(
              child: _recording
                  ? FilledButton.icon(
                      style: FilledButton.styleFrom(backgroundColor: Theme.of(context).colorScheme.error),
                      onPressed: _record,
                      icon: const Icon(Icons.stop_rounded),
                      label: Text('Stop ${_clock(_watch.elapsedMilliseconds)}'),
                    )
                  : _file != null && (!job.hasRun || job.error != null)
                      ? FilledButton.icon(
                          onPressed: idle && (_thisPhoneOnly || !coordinator || withModel.isNotEmpty) ? _start : null,
                          icon: const Icon(Icons.subtitles_rounded),
                          label: const Text('Transcribe'),
                        )
                      : FilledButton.icon(
                          onPressed: idle ? _record : null,
                          icon: const Icon(Icons.mic_rounded),
                          label: const Text('Record'),
                        ),
            ),
            const SizedBox(width: 10),
            Expanded(
              child: OutlinedButton.icon(
                onPressed: idle ? _choose : null,
                icon: const Icon(Icons.audio_file_outlined),
                label: const Text('Choose a file'),
              ),
            ),
          ]),
          children: [
            if (_recording)
              _RecordingCard(ms: _watch.elapsedMilliseconds)
            else if (_file != null)
              AppCard(
                child: Row(children: [
                  const Icon(Icons.graphic_eq_rounded),
                  const SizedBox(width: 12),
                  Expanded(child: Text(_file!.name, style: text.titleSmall, maxLines: 2, overflow: TextOverflow.ellipsis)),
                  if (_file!.ms != null) Text(_clock(_file!.ms!), style: text.bodySmall),
                ]),
              )
            else
              const _Intro(),
            if (!job.hasRun || job.error != null) ...[
              if (job.error != null) ...[
                const SizedBox(height: 14),
                Notice(tone: Tone.error, title: 'Transcription stopped', body: job.error),
              ],
              const SizedBox(height: 14),
              AppCard(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('Language spoken', style: text.labelLarge),
                  const SizedBox(height: 8),
                  SegmentedButton<String>(
                    segments: const [ButtonSegment(value: 'en', label: Text('English')), ButtonSegment(value: 'hi', label: Text('Hindi'))],
                    selected: {_lang},
                    showSelectedIcon: false,
                    onSelectionChanged: (v) => setState(() => _lang = v.first),
                  ),
                  const Divider(height: 28),
                  WhereToRun(
                    thisPhoneOnly: _thisPhoneOnly,
                    onChanged: (v) => setState(() => _thisPhoneOnly = v),
                    phonesLine: coordinator
                        ? (withModel.isEmpty ? 'No phone has the ${_lang == 'en' ? 'English' : 'Hindi'} speech model yet' : 'Pieces go to ${withModel.join(', ')}')
                        : null,
                  ),
                  const SizedBox(height: 8),
                  Text('Offline: the audio never leaves the group. Up to 30 minutes.', style: text.bodySmall),
                ]),
              ),
            ],
            if (job.hasRun && job.error == null) ...[
              const SizedBox(height: 14),
              if (job.running) ...[
                Semantics(
                  liveRegion: true,
                  child: Text(job.preparing ? 'Reading the recording and cutting it at pauses…' : 'Listening… ${job.received} of ${plural(job.total, 'piece')}',
                      style: text.titleSmall),
                ),
                const SizedBox(height: 8),
                LinearProgressIndicator(value: job.total == 0 ? null : job.received / job.total),
                const SizedBox(height: 12),
                // Pieces as they come back, in the colour of the phone that heard them.
                for (final e in (job.results.entries.toList()..sort((a, b) => a.key.compareTo(b.key))))
                  Padding(
                    padding: const EdgeInsets.only(bottom: 8),
                    child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Container(width: 4, height: 36, color: phoneColor(e.value.phone)),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text('Piece ${e.key + 1} · ${e.value.phone}\n${e.value.result.isEmpty ? '(silence)' : e.value.result}',
                            style: text.bodySmall, maxLines: 3, overflow: TextOverflow.ellipsis),
                      ),
                    ]),
                  ),
              ],
              if (d != null) ...[
                AppCard(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text('${plural(d.intOf('words'), 'word')} from ${_clock(d.intOf('audioMs'))} of audio', style: text.titleMedium),
                    Text('${secs(d.intOf('prepMs') + d.intOf('runMs'))} · ${d.thisPhoneOnly ? 'this phone only' : plural(d.intOf('phones'), 'phone')}'
                        '${d.intOf('failed') > 0 ? ' · ${d.intOf('failed')} pieces failed' : ''}', style: text.bodySmall),
                    const SizedBox(height: 12),
                    Wrap(spacing: 8, runSpacing: 8, children: [
                      FilledButton.tonalIcon(
                        onPressed: () {
                          Clipboard.setData(ClipboardData(text: _text));
                          ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Transcript copied')));
                        },
                        icon: const Icon(Icons.copy_rounded),
                        label: const Text('Copy'),
                      ),
                      OutlinedButton.icon(
                        onPressed: () => widget.engine.shareFile(d.str('txt')!, 'text/plain', title: 'Send the transcript'),
                        icon: const Icon(Icons.share_rounded),
                        label: const Text('Share'),
                      ),
                      OutlinedButton.icon(
                        onPressed: () async {
                          final p = d.str('txt')!;
                          final e = await widget.engine.sendFile(p, name: p.split('/').last, mime: 'text/plain');
                          if (context.mounted) {
                            ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e == null ? 'Sent to the group chat' : 'Not sent: $e')));
                          }
                        },
                        icon: const Icon(Icons.forum_outlined),
                        label: const Text('Send to group'),
                      ),
                    ]),
                  ]),
                ),
                const SizedBox(height: 12),
                TextField(
                  controller: _search,
                  decoration: const InputDecoration(prefixIcon: Icon(Icons.search_rounded), hintText: 'Search the transcript'),
                  onChanged: (_) => setState(() {}),
                ),
                const SizedBox(height: 10),
                for (final p in _pieces)
                  if (q.isEmpty || p.text.toLowerCase().contains(q))
                    Padding(
                      padding: const EdgeInsets.only(bottom: 10),
                      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                        SizedBox(width: 54, child: Text(_clock(p.startMs), style: text.labelMedium?.copyWith(color: Theme.of(context).colorScheme.primary))),
                        Expanded(child: _Highlight(text: p.text, query: q)),
                      ]),
                    ),
                if (_pieces.isEmpty) const EmptyState(icon: Icons.hearing_disabled_rounded, title: 'No words heard', body: 'Try the other language, or a clearer recording.'),
              ],
              MeshStatsSection(
                job: job,
                kinds: {kind},
                unit: 'piece',
                simulated: widget.simulated,
                compareLabel: d == null ? null : (d.thisPhoneOnly ? 'Transcribe it again on the mesh' : 'Transcribe it again on this phone only'),
                onCompare: d == null || !idle
                    ? null
                    : () {
                        setState(() => _thisPhoneOnly = !d.thisPhoneOnly);
                        _start();
                      },
              ),
            ],
          ],
        );
      },
    );
  }

  static String _clock(int ms) {
    final s = ms ~/ 1000;
    return s >= 3600
        ? '${s ~/ 3600}:${(s ~/ 60 % 60).toString().padLeft(2, '0')}:${(s % 60).toString().padLeft(2, '0')}'
        : '${(s ~/ 60).toString().padLeft(2, '0')}:${(s % 60).toString().padLeft(2, '0')}';
  }
}

class _Intro extends StatelessWidget {
  const _Intro();

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Container(
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(color: const Color(0xFF0B0D0F), borderRadius: BorderRadius.circular(18)),
      child: Column(children: [
        const Icon(Icons.subtitles_rounded, size: 40, color: Color(0xFFA9AFB8)),
        const SizedBox(height: 8),
        Text('A lecture, meeting or interview, turned into text', textAlign: TextAlign.center, style: text.bodyMedium?.copyWith(color: const Color(0xFFE6E8EB))),
        const SizedBox(height: 4),
        Text('Record here or choose a file. Each phone listens to part of it, so a long recording is done sooner.',
            textAlign: TextAlign.center, style: text.bodySmall?.copyWith(color: const Color(0xFFA9AFB8))),
      ]),
    );
  }
}

class _RecordingCard extends StatelessWidget {
  const _RecordingCard({required this.ms});
  final int ms;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final sec = ms ~/ 1000;
    return AppCard(
      child: Row(children: [
        Icon(Icons.fiber_manual_record_rounded, color: s.error),
        const SizedBox(width: 12),
        Expanded(child: Text('Recording', style: text.titleMedium)),
        Text('${(sec ~/ 60).toString().padLeft(2, '0')}:${(sec % 60).toString().padLeft(2, '0')}', style: text.headlineSmall),
      ]),
    );
  }
}

/// The transcript text with the search word marked.
class _Highlight extends StatelessWidget {
  const _Highlight({required this.text, required this.query});
  final String text;
  final String query;

  @override
  Widget build(BuildContext context) {
    final style = Theme.of(context).textTheme.bodyMedium;
    if (query.isEmpty) return Text(text, style: style);
    final spans = <TextSpan>[];
    final lower = text.toLowerCase();
    var at = 0;
    while (true) {
      final i = lower.indexOf(query, at);
      if (i < 0) break;
      spans.add(TextSpan(text: text.substring(at, i)));
      spans.add(TextSpan(
          text: text.substring(i, i + query.length),
          style: TextStyle(backgroundColor: Theme.of(context).colorScheme.primary.withValues(alpha: 0.35))));
      at = i + query.length;
    }
    spans.add(TextSpan(text: text.substring(at)));
    return Text.rich(TextSpan(style: style, children: spans));
  }
}
