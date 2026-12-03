import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../widgets/common.dart';
import '../widgets/task_chart.dart';

/// Use case E (hero): offline photo analysis. Photos are labelled and their text is read by on-device ML Kit on
/// whichever phones the scheduler picks. Nothing goes to the internet. The album is searchable and every photo shows
/// which phone analysed it.
class PhotoScreen extends StatefulWidget {
  const PhotoScreen({super.key, required this.engine, this.simulated = false});

  final MeshEngine engine;
  final bool simulated;

  @override
  State<PhotoScreen> createState() => _PhotoScreenState();
}

class _Photo {
  _Photo(this.path);
  final String path;
  String? phone;
  PhotoOutcome? outcome;
}

class _PhotoScreenState extends State<PhotoScreen> {
  final _picker = ImagePicker();
  final _search = TextEditingController();
  StreamSubscription<JobEvent>? _sub;
  List<_Photo> _photos = [];
  String? _jobId;
  int? _ms;
  String? _error;

  @override
  void initState() {
    super.initState();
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
      case JobStarted(kind: 'label'):
        setState(() {
          _jobId = e.jobId;
          _ms = null;
          _error = null;
        });
      case TaskDone(result: final r?) when e.jobId == _jobId && e.taskId < _photos.length:
        setState(() {
          _photos[e.taskId]
            ..phone = e.phone
            ..outcome = PhotoOutcome.fromJson(r);
        });
      case JobDone() when e.jobId == _jobId:
        setState(() => _ms = e.ms);
      case JobFailed():
        setState(() => _error = e.message);
      default:
    }
  }

  /// Data minimisation: image_picker hands us private copies in this app's cache. Delete them once they're off the
  /// screen, so analysed photos don't pile up on the coordinator. The originals in the gallery are never touched.
  static void _deleteCopies(Iterable<_Photo> photos) {
    for (final p in photos) {
      if (!p.path.contains('/dev.snh26.devicemesh/cache/')) continue;
      File(p.path).delete().ignore();
    }
  }

  /// Photos analysed per phone, for the share bar.
  Map<String, int> _counts() {
    final c = <String, int>{};
    for (final p in _photos) {
      if (p.phone != null) c[p.phone!] = (c[p.phone!] ?? 0) + 1;
    }
    return c;
  }

  void _replacePhotos(List<_Photo> fresh) {
    _deleteCopies(_photos.where((p) => p.outcome != null));
    setState(() => _photos = [..._photos.where((p) => p.outcome == null), ...fresh]);
  }

  Future<void> _pick() async {
    final picked = await _picker.pickMultiImage();
    if (picked.isEmpty) return;
    _replacePhotos([for (final x in picked) _Photo(x.path)]);
  }

  Future<void> _take() async {
    final shot = await _picker.pickImage(source: ImageSource.camera);
    if (shot == null) return;
    _replacePhotos([_Photo(shot.path)]);
  }

  void _analyse() {
    for (final p in _photos) {
      p
        ..phone = null
        ..outcome = null;
    }
    setState(() {});
    widget.engine.photoJob([for (final p in _photos) p.path]);
  }

  @override
  Widget build(BuildContext context) {
    final done = _photos.where((p) => p.outcome != null).length;
    final running = _jobId != null && _ms == null && _error == null && done < _photos.length;
    final visible = _photos.where((p) => p.outcome == null || p.outcome!.matches(_search.text)).toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('Offline photo analysis'),
        bottom: widget.simulated ? const PreferredSize(preferredSize: Size.fromHeight(30), child: SimulatedBanner()) : null,
      ),
      body: CustomScrollView(
        slivers: [
          SliverPadding(
            padding: const EdgeInsets.all(16),
            sliver: SliverList.list(children: [
              const Text('Photos are labelled and their text is read by on-device ML on the phones nearby. '
                  'No internet needed, and the photos never leave this group of phones.'),
              const SizedBox(height: 12),
              Wrap(spacing: 8, runSpacing: 8, children: [
                OutlinedButton.icon(onPressed: running ? null : _pick, icon: const Icon(Icons.photo_library), label: const Text('Pick photos')),
                OutlinedButton.icon(onPressed: running ? null : _take, icon: const Icon(Icons.photo_camera), label: const Text('Take photo')),
                FilledButton.icon(
                  onPressed: running || _photos.isEmpty ? null : _analyse,
                  icon: const Icon(Icons.travel_explore),
                  label: Text('Analyse ${_photos.length} photo${_photos.length == 1 ? '' : 's'}'),
                ),
              ]),
              const SizedBox(height: 8),
              if (_jobId != null && _photos.isNotEmpty)
                PhoneShareBar(counts: _counts(), total: _photos.length),
              JobTaskChart(log: widget.engine.tasks, kinds: const {'label'}, label: (s) => 'Photo ${s.task + 1}'),
              if (_ms != null) Text('Analysed $done photos in ${(_ms! / 1000).toStringAsFixed(1)} s'),
              if (_error != null) Text('Failed: $_error', style: TextStyle(color: Theme.of(context).colorScheme.error)),
              const SizedBox(height: 8),
              TextField(
                controller: _search,
                decoration: const InputDecoration(prefixIcon: Icon(Icons.search), labelText: 'Search labels and text'),
              ),
            ]),
          ),
          SliverPadding(
            padding: const EdgeInsets.symmetric(horizontal: 16),
            sliver: SliverList.builder(
              itemCount: visible.length,
              itemBuilder: (context, i) => _PhotoCard(visible[i]),
            ),
          ),
        ],
      ),
    );
  }
}

class _PhotoCard extends StatelessWidget {
  const _PhotoCard(this.p);
  final _Photo p;

  @override
  Widget build(BuildContext context) {
    final o = p.outcome;
    return Card(
      clipBehavior: Clip.antiAlias,
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Image.file(File(p.path), width: 110, height: 110, fit: BoxFit.cover, cacheWidth: 220),
        Expanded(
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: o == null
                ? const Text('waiting…')
                : Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    if (o.error != null) Text('failed: ${o.error}'),
                    Wrap(spacing: 4, runSpacing: 4, children: [
                      for (final l in o.labels.take(5))
                        Chip(
                          visualDensity: VisualDensity.compact,
                          label: Text('${l.$1} ${(l.$2 * 100).round()}%'),
                        ),
                    ]),
                    if (o.text.isNotEmpty)
                      Text('“${o.text.replaceAll('\n', ' ')}”', maxLines: 2, overflow: TextOverflow.ellipsis),
                    const SizedBox(height: 4),
                    Row(children: [
                      CircleAvatar(radius: 6, backgroundColor: phoneColor(p.phone!)),
                      const SizedBox(width: 6),
                      Text('${p.phone} · ${o.ms} ms', style: Theme.of(context).textTheme.bodySmall),
                    ]),
                  ]),
          ),
        ),
      ]),
    );
  }
}
