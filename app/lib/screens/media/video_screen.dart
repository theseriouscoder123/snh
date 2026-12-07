import 'dart:io';

import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import '../../engine/mesh_engine.dart';
import '../../engine/models.dart';
import '../../ui/components.dart';
import '../../ui/permissions.dart';
import 'media_job.dart';
import '../../widgets/mesh_bar.dart';

/// Video shrink: a phone video re-encoded much smaller so it can be sent over a weak network. The video is cut at its
/// keyframes; each phone re-encodes some segments with its hardware encoder; this phone joins them with the sound.
class VideoScreen extends StatefulWidget {
  const VideoScreen({super.key, required this.engine, this.simulated = false});

  static const kind = 'vshrink';

  final MeshEngine engine;
  final bool simulated;

  @override
  State<VideoScreen> createState() => _VideoScreenState();
}

/// Quality presets in bits per pixel per frame (1080p at 30 fps: 0.05 ≈ 3 Mbit/s, 0.1 ≈ 6 Mbit/s).
enum _Quality {
  small('Smallest', 'For sending on a weak network', 0.04),
  balanced('Balanced', 'Looks good on a phone', 0.07),
  better('Better', 'Closer to the original', 0.12);

  const _Quality(this.label, this.hint, this.bpp);
  final String label;
  final String hint;
  final double bpp;
}

class _VideoScreenState extends State<VideoScreen> {
  final _picker = ImagePicker();
  late final MediaJob _job = MediaJob(widget.engine, VideoScreen.kind)..addListener(_changed);
  String? _path;
  _Quality _quality = _Quality.balanced;
  bool _thisPhoneOnly = false;
  bool _saved = false;

  void _changed() => setState(() {});

  @override
  void dispose() {
    _job.dispose();
    super.dispose();
  }

  Future<void> _pick(ImageSource source) async {
    if (source == ImageSource.camera && !await ensurePermission(context, widget.engine, 'camera')) return;
    final x = await _picker.pickVideo(source: source, maxDuration: const Duration(minutes: 5));
    if (x == null || !mounted) return;
    _job.reset();
    setState(() {
      _path = x.path;
      _saved = false;
    });
  }

  Future<void> _start() async {
    final p = _path;
    if (p == null) return;
    _saved = false;
    _job.begin();
    await widget.engine.videoShrinkJob(p, quality: _quality.bpp, thisPhoneOnly: _thisPhoneOnly);
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final st = snap.data;
        final text = Theme.of(context).textTheme;
        final s = Theme.of(context).colorScheme;
        final job = _job;
        final idle = st?.busy == null && !job.running;
        final coordinator = st?.role == MeshRole.coordinator;
        final encoders = st?.workers.where((w) => w.status == WorkerStatus.alive && w.kinds.contains(VideoScreen.kind)).map((w) => w.name).toList() ?? [];
        final d = job.done;
        final out = d?.str('path');
        final inSize = _path == null ? 0 : File(_path!).lengthSync();

        return PageScaffold(
          title: 'Video shrink',
          header: MeshBar(engine: widget.engine, kinds: const {VideoScreen.kind}, unit: 'segment'),
          simulated: widget.simulated,
          bottomBar: Row(children: [
            Expanded(
              child: _path != null && (!job.hasRun || job.error != null)
                  ? FilledButton.icon(onPressed: idle && (_thisPhoneOnly || !coordinator || encoders.isNotEmpty) ? _start : null, icon: const Icon(Icons.movie_filter_rounded), label: const Text('Shrink video'))
                  : FilledButton.icon(
                      onPressed: idle ? () => _pick(ImageSource.gallery) : null,
                      icon: const Icon(Icons.video_library_outlined),
                      label: const Text('Choose a video'),
                    ),
            ),
            const SizedBox(width: 10),
            IconButton.outlined(
              tooltip: 'Record a video',
              onPressed: idle ? () => _pick(ImageSource.camera) : null,
              icon: const Icon(Icons.videocam_rounded),
            ),
          ]),
          children: [
            if (_path == null)
              const _Intro()
            else
              AppCard(
                child: Row(children: [
                  const Icon(Icons.movie_rounded),
                  const SizedBox(width: 12),
                  Expanded(child: Text(_path!.split('/').last, style: text.titleSmall, maxLines: 1, overflow: TextOverflow.ellipsis)),
                  Text(mb(inSize), style: text.bodySmall),
                ]),
              ),
            if (!job.hasRun || job.error != null) ...[
              if (job.error != null) ...[
                const SizedBox(height: 14),
                Notice(tone: Tone.error, title: 'The video stopped', body: job.error),
              ],
              const SizedBox(height: 14),
              AppCard(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('Quality', style: text.labelLarge),
                  const SizedBox(height: 8),
                  SegmentedButton<_Quality>(
                    segments: [for (final q in _Quality.values) ButtonSegment(value: q, label: Text(q.label))],
                    selected: {_quality},
                    showSelectedIcon: false,
                    onSelectionChanged: (v) => setState(() => _quality = v.first),
                  ),
                  const SizedBox(height: 6),
                  Text(_quality.hint, style: text.bodySmall),
                  const Divider(height: 28),
                  WhereToRun(
                    thisPhoneOnly: _thisPhoneOnly,
                    onChanged: (v) => setState(() => _thisPhoneOnly = v),
                    phonesLine: coordinator
                        ? (encoders.isEmpty ? 'No phone can re-encode Full HD video' : 'Segments go to ${encoders.join(', ')}')
                        : null,
                  ),
                  const SizedBox(height: 8),
                  Text('Videos up to 1080p and 100 MB. The sound is kept as it is.', style: text.bodySmall),
                ]),
              ),
            ] else ...[
              const SizedBox(height: 14),
              if (job.running) ...[
                Semantics(
                  liveRegion: true,
                  child: Text(job.preparing ? 'Cutting the video at its keyframes…' : 'Re-encoding… ${job.received} of ${plural(job.total, 'segment')}',
                      style: text.titleSmall),
                ),
                const SizedBox(height: 8),
                LinearProgressIndicator(value: job.total == 0 ? null : job.received / job.total),
              ],
              if (d != null && out != null)
                AppCard(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Row(children: [
                      Icon(Icons.check_circle_rounded, color: s.primary),
                      const SizedBox(width: 10),
                      Expanded(child: Text('Video ready', style: text.titleMedium)),
                    ]),
                    const SizedBox(height: 10),
                    Text('${mb(d.intOf('inBytes'))} → ${mb(d.intOf('outBytes'))}', style: text.headlineSmall),
                    Text(
                      '${_saving(d.intOf('inBytes'), d.intOf('outBytes'))} · '
                      '${d.intOf('width')}×${d.intOf('height')} · ${secs(d.intOf('durationMs'))} long · '
                      'done in ${secs(d.intOf('prepMs') + d.intOf('runMs') + d.intOf('joinMs'))} · '
                      '${d.thisPhoneOnly ? 'this phone only' : plural(d.intOf('phones'), 'phone')}',
                      style: text.bodySmall,
                    ),
                    const SizedBox(height: 12),
                    Wrap(spacing: 8, runSpacing: 8, children: [
                      FilledButton.icon(
                        onPressed: () => widget.engine.openFile(out, 'video/mp4'),
                        icon: const Icon(Icons.play_arrow_rounded),
                        label: const Text('Play'),
                      ),
                      FilledButton.tonalIcon(
                        onPressed: _saved
                            ? null
                            : () async {
                                final e = await widget.engine.saveMedia(out);
                                if (!context.mounted) return;
                                setState(() => _saved = e == null);
                                ScaffoldMessenger.of(context)
                                    .showSnackBar(SnackBar(content: Text(e == null ? 'Saved to Movies/PhoneNix' : 'Not saved: $e')));
                              },
                        icon: Icon(_saved ? Icons.check_rounded : Icons.download_rounded),
                        label: Text(_saved ? 'Saved' : 'Save'),
                      ),
                      OutlinedButton.icon(
                        onPressed: () => widget.engine.shareFile(out, 'video/mp4', title: 'Send the video'),
                        icon: const Icon(Icons.share_rounded),
                        label: const Text('Share'),
                      ),
                    ]),
                  ]),
                ),
              MeshStatsSection(
                job: job,
                kinds: const {VideoScreen.kind},
                unit: 'segment',
                simulated: widget.simulated,
                compareLabel: d == null ? null : (d.thisPhoneOnly ? 'Shrink it again on the mesh' : 'Shrink it again on this phone only'),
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
}

/// "62 % smaller", or "8 % larger" when the source was already small.
String _saving(int inBytes, int outBytes) {
  if (inBytes == 0) return 'size unknown';
  final p = (100 - outBytes * 100 / inBytes).round();
  return p >= 0 ? '$p % smaller' : '${-p} % larger';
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
        const Icon(Icons.movie_filter_rounded, size: 40, color: Color(0xFFA9AFB8)),
        const SizedBox(height: 8),
        Text('Make a phone video small enough to send', textAlign: TextAlign.center, style: text.bodyMedium?.copyWith(color: const Color(0xFFE6E8EB))),
        const SizedBox(height: 4),
        Text('Re-encoding is slow work for one phone. Here every phone encodes part of the video.',
            textAlign: TextAlign.center, style: text.bodySmall?.copyWith(color: const Color(0xFFA9AFB8))),
      ]),
    );
  }
}
