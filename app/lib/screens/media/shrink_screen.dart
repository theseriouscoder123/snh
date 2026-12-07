import 'dart:io';

import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/components.dart';
import '../../ui/permissions.dart';
import 'media_job.dart';
import '../../widgets/mesh_bar.dart';

/// Batch photo shrink: many photos made small enough to send over a weak network: smaller size, no location or other
/// metadata, faces blurred if you want. Each phone in the mesh does some of the photos.
class ShrinkScreen extends StatefulWidget {
  const ShrinkScreen({super.key, required this.engine, this.simulated = false});

  static const kind = 'shrink';
  static const maxPhotos = 60;

  final MeshEngine engine;
  final bool simulated;

  @override
  State<ShrinkScreen> createState() => _ShrinkScreenState();
}

/// Size presets: long side in pixels and JPEG quality.
enum _Size {
  small('Small', 'For chat', 1280, 75),
  medium('Medium', 'Good on any screen', 1600, 80),
  large('Large', 'Prints and zoom', 2560, 85);

  const _Size(this.label, this.hint, this.maxSide, this.quality);
  final String label;
  final String hint;
  final int maxSide;
  final int quality;
}

class _ShrinkScreenState extends State<ShrinkScreen> {
  final _picker = ImagePicker();
  late final MediaJob _job = MediaJob(widget.engine, ShrinkScreen.kind)..addListener(_changed);
  final List<String> _tray = [];
  List<String> _ran = [];
  _Size _size = _Size.medium;
  bool _blur = false;
  bool _thisPhoneOnly = false;
  bool _saved = false;

  void _changed() => setState(() {});

  @override
  void dispose() {
    _job.dispose();
    super.dispose();
  }

  Future<void> _gallery() async {
    final xs = await _picker.pickMultiImage();
    if (xs.isEmpty || !mounted) return;
    _add([for (final x in xs) x.path]);
  }

  Future<void> _camera() async {
    if (!await ensurePermission(context, widget.engine, 'camera')) return;
    final x = await _picker.pickImage(source: ImageSource.camera);
    if (x != null && mounted) _add([x.path]);
  }

  void _add(List<String> paths) {
    if (_job.hasRun && !_job.running) {
      _job.reset();
      _tray.clear();
    }
    final room = ShrinkScreen.maxPhotos - _tray.length;
    if (paths.length > room) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Up to ${ShrinkScreen.maxPhotos} photos at a time')));
    }
    setState(() => _tray.addAll(paths.take(room)));
  }

  Future<void> _start(List<String> paths) async {
    _ran = List.of(paths);
    _saved = false;
    _job.begin();
    await widget.engine.shrinkJob(paths, maxSide: _size.maxSide, quality: _size.quality, blurFaces: _blur, thisPhoneOnly: _thisPhoneOnly);
  }

  List<String> get _outputs => [for (final p in (_job.done?.data['paths'] as List? ?? const [])) p as String];

  Future<void> _saveAll() async {
    String? error;
    for (final p in _outputs) {
      error ??= await widget.engine.saveMedia(p);
    }
    if (!mounted) return;
    setState(() => _saved = error == null);
    ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(error == null ? 'Saved ${plural(_outputs.length, 'photo')} to Pictures/PhoneNix' : 'Not saved: $error')));
  }

  Future<void> _sendToGroup() async {
    final files = _outputs.take(10).toList();
    String? error;
    for (final p in files) {
      error ??= await widget.engine.sendFile(p, name: p.split('/').last.replaceFirst(RegExp(r'^[^-]+-\d+-'), ''), mime: 'image/jpeg');
    }
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(error == null
            ? 'Sent ${plural(files.length, 'photo')} to the group chat${_outputs.length > 10 ? ' (the first 10)' : ''}'
            : 'Not sent: $error')));
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final st = snap.data;
        final text = Theme.of(context).textTheme;
        final job = _job;
        final idle = st?.busy == null && !job.running;
        final finished = job.hasRun && !job.running;
        final coordinator = st?.role == MeshRole.coordinator;
        final phones = st?.workers.where((w) => w.status == WorkerStatus.alive && w.kinds.contains(ShrinkScreen.kind)).length ?? 0;
        final d = job.done;

        final Widget bottom;
        if (finished) {
          bottom = FilledButton.icon(
            onPressed: idle ? () => setState(() { job.reset(); _tray.clear(); }) : null,
            icon: const Icon(Icons.add_rounded),
            label: const Text('New batch'),
          );
        } else if (_tray.isEmpty || job.running) {
          bottom = Row(children: [
            Expanded(child: FilledButton.icon(onPressed: idle ? _gallery : null, icon: const Icon(Icons.photo_library_outlined), label: const Text('Choose photos'))),
            const SizedBox(width: 10),
            Expanded(child: OutlinedButton.icon(onPressed: idle ? _camera : null, icon: const Icon(Icons.photo_camera_rounded), label: const Text('Camera'))),
          ]);
        } else {
          bottom = Row(children: [
            IconButton.outlined(tooltip: 'Add photos', onPressed: _gallery, icon: const Icon(Icons.add_photo_alternate_outlined)),
            const SizedBox(width: 10),
            Expanded(
              child: FilledButton.icon(
                onPressed: idle ? () => _start(_tray) : null,
                icon: const Icon(Icons.compress_rounded),
                label: Text('Shrink ${plural(_tray.length, 'photo')}'),
              ),
            ),
          ]);
        }

        return PageScaffold(
          title: 'Photo shrink',
          header: MeshBar(engine: widget.engine, kinds: const {ShrinkScreen.kind}, unit: 'photo'),
          simulated: widget.simulated,
          bottomBar: bottom,
          children: [
            if (!job.hasRun) ...[
              if (_tray.isEmpty)
                const _Intro()
              else ...[
                Text('${plural(_tray.length, 'photo')} ready', style: text.titleSmall),
                const SizedBox(height: 10),
                _Thumbs(paths: _tray, onRemove: (i) => setState(() => _tray.removeAt(i))),
              ],
              const SizedBox(height: 14),
              AppCard(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('Size', style: text.labelLarge),
                  const SizedBox(height: 8),
                  SegmentedButton<_Size>(
                    segments: [for (final s in _Size.values) ButtonSegment(value: s, label: Text(s.label))],
                    selected: {_size},
                    showSelectedIcon: false,
                    onSelectionChanged: (v) => setState(() => _size = v.first),
                  ),
                  const SizedBox(height: 6),
                  Text('${_size.hint}: long side ${_size.maxSide} px, JPEG quality ${_size.quality}', style: text.bodySmall),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    secondary: const Icon(Icons.face_retouching_off_rounded),
                    title: const Text('Blur faces'),
                    subtitle: const Text('Before the photos leave anyone\'s hands'),
                    value: _blur,
                    onChanged: (v) => setState(() => _blur = v),
                  ),
                  const Divider(),
                  WhereToRun(
                    thisPhoneOnly: _thisPhoneOnly,
                    onChanged: (v) => setState(() => _thisPhoneOnly = v),
                    phonesLine: coordinator ? '${plural(phones, 'phone')} share the photos' : null,
                  ),
                  const SizedBox(height: 8),
                  Text('Location and other hidden details are always removed.', style: text.bodySmall),
                ]),
              ),
            ] else ...[
              if (job.running) ...[
                Semantics(
                  liveRegion: true,
                  child: Text(job.preparing ? 'Reading the photos…' : 'Shrinking… ${job.received} of ${job.total}', style: text.titleSmall),
                ),
                const SizedBox(height: 8),
                LinearProgressIndicator(value: job.total == 0 ? null : job.received / job.total),
              ],
              if (job.error != null) Notice(tone: Tone.error, title: 'The batch stopped', body: job.error),
              if (d != null) ...[
                _ResultCard(
                  photos: _outputs.length,
                  inBytes: d.intOf('inBytes'),
                  outBytes: d.intOf('outBytes'),
                  ms: d.intOf('prepMs') + d.intOf('runMs'),
                  phones: d.intOf('phones'),
                  faces: d.intOf('faces'),
                  failed: d.intOf('failed'),
                  thisPhone: d.thisPhoneOnly,
                  saved: _saved,
                  onSave: _saveAll,
                  onSend: _sendToGroup,
                ),
                const SizedBox(height: 12),
                _Thumbs(paths: _outputs),
              ],
            ],
            if (job.hasRun)
              MeshStatsSection(
                job: job,
                kinds: const {ShrinkScreen.kind},
                unit: 'photo',
                simulated: widget.simulated,
                compareLabel: d == null ? null : (d.thisPhoneOnly ? 'Shrink the same photos on the mesh' : 'Shrink the same photos on this phone only'),
                onCompare: d == null || !idle
                    ? null
                    : () {
                        setState(() => _thisPhoneOnly = !d.thisPhoneOnly);
                        _start(_ran);
                      },
              ),
          ],
        );
      },
    );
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
        const Icon(Icons.photo_size_select_large_rounded, size: 40, color: Color(0xFFA9AFB8)),
        const SizedBox(height: 8),
        Text('Make a batch of photos small enough to send', textAlign: TextAlign.center, style: text.bodyMedium?.copyWith(color: const Color(0xFFE6E8EB))),
        const SizedBox(height: 4),
        Text('A 4 MB photo becomes a few hundred KB. Every phone shrinks some of them.',
            textAlign: TextAlign.center, style: text.bodySmall?.copyWith(color: const Color(0xFFA9AFB8))),
      ]),
    );
  }
}

class _Thumbs extends StatelessWidget {
  const _Thumbs({required this.paths, this.onRemove});

  final List<String> paths;
  final ValueChanged<int>? onRemove;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (context, box) {
      const gap = 8.0;
      final columns = box.maxWidth > 600 ? 6 : 4;
      final w = (box.maxWidth - gap * (columns - 1)) / columns;
      return Wrap(spacing: gap, runSpacing: gap, children: [
        for (final (i, p) in paths.indexed)
          SizedBox(
            width: w,
            height: w,
            child: Stack(fit: StackFit.expand, children: [
              GestureDetector(
                onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(
                    builder: (_) => Scaffold(
                          appBar: AppBar(title: Text('Photo ${i + 1}')),
                          backgroundColor: Colors.black,
                          body: InteractiveViewer(maxScale: 6, child: Center(child: Image.file(File(p)))),
                        ))),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(8),
                  child: Image.file(File(p), fit: BoxFit.cover, cacheWidth: 240, gaplessPlayback: true),
                ),
              ),
              if (onRemove != null)
                Positioned(
                  right: 0,
                  top: 0,
                  child: IconButton.filledTonal(
                    visualDensity: VisualDensity.compact,
                    tooltip: 'Remove photo ${i + 1}',
                    onPressed: () => onRemove!(i),
                    icon: const Icon(Icons.close_rounded, size: 16),
                  ),
                ),
            ]),
          ),
      ]);
    });
  }
}

class _ResultCard extends StatelessWidget {
  const _ResultCard({
    required this.photos,
    required this.inBytes,
    required this.outBytes,
    required this.ms,
    required this.phones,
    required this.faces,
    required this.failed,
    required this.thisPhone,
    required this.saved,
    required this.onSave,
    required this.onSend,
  });

  final int photos, inBytes, outBytes, ms, phones, faces, failed;
  final bool thisPhone, saved;
  final VoidCallback onSave, onSend;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final saving = inBytes == 0 ? 0 : (100 - outBytes * 100 / inBytes).round();
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(Icons.check_circle_rounded, color: s.primary),
          const SizedBox(width: 10),
          Expanded(child: Text('${plural(photos, 'photo')} ready', style: text.titleMedium)),
        ]),
        const SizedBox(height: 10),
        Text('${mb(inBytes)} → ${mb(outBytes)}', style: text.headlineSmall),
        Text('$saving % smaller · ${secs(ms)} · ${thisPhone ? 'this phone only' : plural(phones, 'phone')}'
            '${faces > 0 ? ' · ${plural(faces, 'face')} blurred' : ''}${failed > 0 ? ' · $failed failed' : ''}',
            style: text.bodySmall),
        const SizedBox(height: 12),
        Wrap(spacing: 8, runSpacing: 8, children: [
          FilledButton.tonalIcon(
            onPressed: saved ? null : onSave,
            icon: Icon(saved ? Icons.check_rounded : Icons.download_rounded),
            label: Text(saved ? 'Saved' : 'Save to gallery'),
          ),
          OutlinedButton.icon(onPressed: onSend, icon: const Icon(Icons.forum_outlined), label: const Text('Send to group')),
        ]),
      ]),
    );
  }
}
