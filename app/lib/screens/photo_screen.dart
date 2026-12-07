import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart' show mergeSort;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:image_picker/image_picker.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../ui/components.dart';
import '../ui/permissions.dart';
import '../ui/illustrations.dart';
import '../widgets/common.dart';
import '../widgets/mesh_bar.dart';
import '../widgets/task_chart.dart';

/// Use case E + feature #4: disaster photo triage. Faces are blurred on this phone before a photo goes on the radio;
/// the mesh labels each photo and reads its text with on-device ML Kit; the engine sorts the photos by priority and
/// builds a short text report to send out once any phone has signal. Nothing goes to the internet.
class PhotoScreen extends StatefulWidget {
  const PhotoScreen({super.key, required this.engine, this.simulated = false, this.initialPhotos = const []});

  final MeshEngine engine;
  final bool simulated;

  /// Photos already chosen (file paths). Used by the layout tests, which can't open the picker.
  final List<String> initialPhotos;

  @override
  State<PhotoScreen> createState() => _PhotoScreenState();
}

class _Photo {
  _Photo(this.path);

  /// The private copy image_picker made (shown until the photo is prepared).
  final String path;

  /// The copy that actually left this phone: downscaled, faces pixelated. Null until prepared.
  String? sentPath;
  int faces = 0;
  String? phone;
  PhotoOutcome? outcome;
  PhotoTriage? triage;

  void reset() {
    sentPath = null;
    faces = 0;
    phone = null;
    outcome = null;
    triage = null;
  }
}

class _PhotoScreenState extends State<PhotoScreen> {
  final _picker = ImagePicker();
  final _search = TextEditingController();
  StreamSubscription<JobEvent>? _sub;
  List<_Photo> _photos = [];
  bool _blurFaces = true;
  bool _sending = false;
  String? _jobId;
  int? _ms;
  String? _error;
  String? _report;

  @override
  void initState() {
    super.initState();
    _photos = [for (final p in widget.initialPhotos) _Photo(p)];
    _sub = widget.engine.jobs.listen(_onEvent);
    _search.addListener(() => setState(() {}));
  }

  @override
  void dispose() {
    _sub?.cancel();
    _deleteCopies(_photos);
    _search.dispose();
    super.dispose();
  }

  void _onEvent(JobEvent e) {
    switch (e) {
      case PhotosPrepared() when _sending:
        setState(() {
          for (var i = 0; i < e.photos.length && i < _photos.length; i++) {
            _photos[i]
              ..sentPath = e.photos[i].$1
              ..faces = e.photos[i].$2;
          }
        });
      case JobStarted(kind: 'label') when _sending:
        setState(() {
          _jobId = e.jobId;
          _sending = false;
        });
      case TaskDone(result: final r?) when e.jobId == _jobId && e.taskId < _photos.length:
        setState(() {
          _photos[e.taskId]
            ..phone = e.phone
            ..outcome = PhotoOutcome.fromJson(r)
            ..triage = e.triage;
        });
      case TriageReport() when e.jobId == _jobId:
        setState(() => _report = e.report);
      case JobDone() when e.jobId == _jobId:
        setState(() => _ms = e.ms);
      case JobFailed() when _sending || e.jobId == _jobId:
        setState(() {
          _error = e.message;
          _sending = false;
        });
      default:
    }
  }

  /// Data minimisation: image_picker's private copies and the blurred copies both live in this app's cache. Delete
  /// them once they're off the screen. The originals in the gallery are never touched.
  static void _deleteCopies(Iterable<_Photo> photos) {
    for (final p in photos) {
      for (final path in [p.path, p.sentPath]) {
        if (path == null || !path.contains('/dev.snh26.devicemesh/cache/')) continue;
        File(path).delete().ignore();
      }
    }
  }

  Map<String, int> _counts() {
    final c = <String, int>{};
    for (final p in _photos) {
      if (p.phone != null) c[p.phone!] = (c[p.phone!] ?? 0) + 1;
    }
    return c;
  }

  void _replacePhotos(List<_Photo> fresh) {
    _deleteCopies(_photos.where((p) => p.outcome != null));
    setState(() {
      _photos = [..._photos.where((p) => p.outcome == null), ...fresh];
      _report = null;
    });
  }

  Future<void> _pick() async {
    final picked = await _picker.pickMultiImage();
    if (picked.isEmpty) return;
    _replacePhotos([for (final x in picked) _Photo(x.path)]);
  }

  Future<void> _take() async {
    // Asked here, the first time it's needed (the app declares CAMERA, so Android requires it for the camera app too).
    if (!await ensurePermission(context, widget.engine, 'camera')) return;
    final shot = await _picker.pickImage(source: ImageSource.camera);
    if (shot == null) return;
    _replacePhotos([_Photo(shot.path)]);
  }

  void _analyse() {
    for (final p in _photos) {
      p.reset();
    }
    setState(() {
      _sending = true;
      _jobId = null;
      _ms = null;
      _error = null;
      _report = null;
    });
    widget.engine.photoJob([for (final p in _photos) p.path], blurFaces: _blurFaces);
  }

  Future<void> _copyReport() async {
    await Clipboard.setData(ClipboardData(text: _report!));
    if (mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Report copied')));
  }

  static int _rank(_Photo p) => p.triage?.priority.index ?? TriagePriority.values.length;

  @override
  Widget build(BuildContext context) {
    final done = _photos.where((p) => p.outcome != null).length;
    final running = _sending || (_jobId != null && _ms == null && _error == null && done < _photos.length);
    // Worst first once results are in; the original order breaks ties (stable sort).
    final visible = _photos.where((p) => p.outcome == null || p.outcome!.matches(_search.text)).toList();
    if (done > 0) mergeSort(visible, compare: (a, b) => _rank(a).compareTo(_rank(b)));
    final faces = _photos.fold<int>(0, (n, p) => n + p.faces);
    return Scaffold(
      appBar: AppBar(title: const Text('Photo triage')),
      body: Column(children: [
        if (widget.simulated) const SimulatedBanner(),
        MeshBar(engine: widget.engine, kinds: const {'label'}, unit: 'photo'),
        Expanded(
          child: CustomScrollView(
            slivers: [
              SliverPadding(
                padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 0),
                sliver: SliverList.list(children: [
                  const FeatureHeader(Art.photos, 'Find the urgent photos first. Faces are blurred before photos leave this phone.'),
                  const SizedBox(height: 8),
                  Row(children: [
                    Expanded(
                      child: OutlinedButton.icon(
                          onPressed: running ? null : _pick, icon: const Icon(Icons.photo_library_outlined), label: const Text('Pick')),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: OutlinedButton.icon(
                          onPressed: running ? null : _take, icon: const Icon(Icons.photo_camera_outlined), label: const Text('Camera')),
                    ),
                  ]),
                  const SizedBox(height: 8),
                  Card(
                    child: SwitchListTile(
                      value: _blurFaces,
                      onChanged: running ? null : (v) => setState(() => _blurFaces = v),
                      secondary: const Icon(Icons.face_retouching_off_outlined),
                      title: const Text('Blur faces'),
                      subtitle: const Text('On this phone, before sending'),
                    ),
                  ),
                  if (_photos.isEmpty) ...[
                    const SizedBox(height: 8),
                    const EmptyState(
                        icon: Icons.photo_library_outlined,
                        title: 'No photos yet',
                        body: 'Pick photos or take one, then triage them across the mesh.'),
                  ],
                  if (_error != null) ...[
                    const SizedBox(height: 16),
                    Notice(tone: Tone.error, title: 'Nothing was triaged', body: _error),
                  ],
                  if (_report != null) ...[
                    const SizedBox(height: 16),
                    _ReportCard(
                      photos: _photos,
                      ms: _ms,
                      faces: faces,
                      onSend: () => widget.engine.shareText(_report!, title: 'Send triage report'),
                      onCopy: _copyReport,
                    ),
                  ],
                  if (_jobId != null && _photos.isNotEmpty) ...[
                    const SectionHeader('How the mesh shared it', top: 16),
                    PhoneShareBar(counts: _counts(), total: _photos.length),
                    const SizedBox(height: 12),
                    JobTaskChart(log: widget.engine.tasks, kinds: const {'label'}, label: (s) => 'Photo ${s.task + 1}'),
                  ],
                  if (_photos.isNotEmpty) ...[
                    SectionHeader('Photos', top: 16, subtitle: done > 0 ? 'Most urgent first' : null),
                    TextField(
                      controller: _search,
                      decoration: const InputDecoration(prefixIcon: Icon(Icons.search_rounded), labelText: 'Search labels and text'),
                    ),
                    const SizedBox(height: 12),
                  ],
                ]),
              ),
              SliverPadding(
                padding: const EdgeInsets.fromLTRB(kPagePadding, 0, kPagePadding, 24),
                sliver: SliverList.separated(
                  itemCount: visible.length,
                  separatorBuilder: (_, _) => const SizedBox(height: 10),
                  itemBuilder: (context, i) => _PhotoCard(visible[i], number: _photos.indexOf(visible[i]) + 1),
                ),
              ),
            ],
          ),
        ),
      ]),
      bottomNavigationBar: SafeArea(
        top: false,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 12),
          child: FilledButton.icon(
            onPressed: running || _photos.isEmpty ? null : _analyse,
            icon: running
                ? const SizedBox.square(dimension: 18, child: CircularProgressIndicator(strokeWidth: 2))
                : const Icon(Icons.travel_explore_rounded),
            label: Text(_sending
                ? (_blurFaces ? 'Blurring faces…' : 'Preparing…')
                : running
                    ? 'Triaging $done of ${_photos.length}…'
                    : _photos.isEmpty
                        ? 'Triage photos'
                        : 'Triage ${plural(_photos.length, 'photo')}'),
          ),
        ),
      ),
    );
  }
}

/// The batch summary: how many urgent / high, and the report to send out.
class _ReportCard extends StatelessWidget {
  const _ReportCard({required this.photos, required this.ms, required this.faces, required this.onSend, required this.onCopy});

  final List<_Photo> photos;
  final int? ms;
  final int faces;
  final VoidCallback onSend;
  final VoidCallback onCopy;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    int count(TriagePriority p) => photos.where((x) => x.triage?.priority == p).length;
    final urgent = count(TriagePriority.urgent);
    final high = count(TriagePriority.high);
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Semantics(
          liveRegion: true,
          child: Text(
            urgent + high == 0 ? 'Nothing urgent found' : '${plural(urgent + high, 'photo')} need attention',
            style: text.titleMedium,
          ),
        ),
        const SizedBox(height: 10),
        Wrap(spacing: 8, runSpacing: 8, children: [
          StatusPill('$urgent urgent', tone: urgent > 0 ? Tone.error : Tone.neutral, icon: Icons.priority_high_rounded),
          StatusPill('$high high', tone: high > 0 ? Tone.warning : Tone.neutral, icon: Icons.warning_amber_rounded),
          if (faces > 0) StatusPill('${plural(faces, 'face')} blurred', tone: Tone.success, icon: Icons.face_retouching_off_outlined),
          if (ms != null) StatusPill('${(ms! / 1000).toStringAsFixed(1)} s'),
        ]),
        const SizedBox(height: 14),
        Row(children: [
          Expanded(
            child: OutlinedButton.icon(onPressed: onCopy, icon: const Icon(Icons.copy_rounded), label: const Text('Copy')),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: FilledButton.icon(onPressed: onSend, icon: const Icon(Icons.send_rounded), label: const Text('Send report')),
          ),
        ]),
      ]),
    );
  }
}

class _PhotoCard extends StatelessWidget {
  const _PhotoCard(this.p, {required this.number});
  final _Photo p;
  final int number;

  @override
  Widget build(BuildContext context) {
    final o = p.outcome;
    final t = p.triage;
    final text = Theme.of(context).textTheme;
    final shown = p.sentPath ?? p.path;
    return Card(
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Semantics(
          image: true,
          label: 'Photo $number${p.faces > 0 ? ', ${plural(p.faces, 'face')} blurred' : ''}'
              '${o == null ? ', not analysed yet' : ': ${o.labels.take(3).map((l) => l.$1).join(', ')}'}',
          child: Stack(children: [
            Image.file(
              File(shown),
              key: ValueKey(shown),
              width: 112,
              height: 112,
              fit: BoxFit.cover,
              cacheWidth: 224,
              // The cached copy may already be cleaned up: show a placeholder rather than an error box.
              errorBuilder: (context, _, _) => Container(
                width: 112,
                height: 112,
                color: Theme.of(context).colorScheme.surfaceContainerHighest,
                child: const Icon(Icons.image_not_supported_outlined),
              ),
            ),
            if (p.faces > 0)
              Positioned(
                left: 6,
                bottom: 6,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 3),
                  decoration: BoxDecoration(color: Colors.black.withValues(alpha: 0.7), borderRadius: BorderRadius.circular(6)),
                  child: Row(mainAxisSize: MainAxisSize.min, children: [
                    const Icon(Icons.face_retouching_off_outlined, size: 13, color: Colors.white),
                    const SizedBox(width: 4),
                    Text('${p.faces}', style: text.labelSmall?.copyWith(color: Colors.white)),
                  ]),
                ),
              ),
          ]),
        ),
        Expanded(
          child: Padding(
            padding: const EdgeInsets.all(12),
            child: o == null
                ? Text('Photo $number · waiting…', style: text.bodySmall)
                : Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    if (o.error != null)
                      Text('Failed: ${o.error}', style: text.bodySmall?.copyWith(color: Theme.of(context).colorScheme.error)),
                    if (t != null && t.priority != TriagePriority.normal) ...[
                      StatusPill(
                        t.priority == TriagePriority.urgent ? 'Urgent' : 'High',
                        tone: t.priority == TriagePriority.urgent ? Tone.error : Tone.warning,
                        icon: t.priority == TriagePriority.urgent ? Icons.priority_high_rounded : Icons.warning_amber_rounded,
                      ),
                      const SizedBox(height: 6),
                      Text(t.reasons.join(' · '), style: text.titleSmall),
                      const SizedBox(height: 8),
                    ],
                    Wrap(spacing: 6, runSpacing: 6, children: [
                      for (final l in o.labels.take(4)) StatusPill('${l.$1} ${(l.$2 * 100).round()}%'),
                    ]),
                    if (o.text.isNotEmpty) ...[
                      const SizedBox(height: 6),
                      Text('“${o.text.replaceAll('\n', ' ')}”', maxLines: 2, overflow: TextOverflow.ellipsis, style: text.bodyMedium),
                    ],
                    const SizedBox(height: 8),
                    Row(children: [
                      Container(
                          width: 10,
                          height: 10,
                          decoration: BoxDecoration(color: phoneColor(p.phone!), borderRadius: BorderRadius.circular(3))),
                      const SizedBox(width: 6),
                      Expanded(child: Text('Photo $number · ${p.phone} · ${o.ms} ms', style: text.bodySmall)),
                    ]),
                  ]),
          ),
        ),
      ]),
    );
  }
}
