import 'dart:async';
import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../ui/components.dart';
import '../widgets/common.dart';
import '../widgets/mesh_bar.dart';
import '../widgets/task_chart.dart';

/// Use case A: a Mandelbrot image rendered tile-by-tile across the mesh. Each tile is outlined in the colour of the
/// phone that rendered it, so partitioning and migration are visible at a glance.
class FractalScreen extends StatefulWidget {
  const FractalScreen({super.key, required this.engine, this.simulated = false, this.kind = 'mandelbrot', this.title});

  final MeshEngine engine;
  final bool simulated;

  /// 'mandelbrot' (built in) or a fractal plugin's kind (feature #5), e.g. 'plugin.julia'.
  final String kind;

  /// Plugin name, shown in the title; null = the built-in fractal.
  final String? title;

  @override
  State<FractalScreen> createState() => _FractalScreenState();
}

class _Tile {
  _Tile(this.rect, this.image, this.phone, this.span);
  final Rect rect;
  final ui.Image image;
  final String phone;

  /// Timing and why this phone (feature #8).
  final TaskSpan? span;
}

class _FractalScreenState extends State<FractalScreen> {
  static const _size = 600;
  StreamSubscription<JobEvent>? _sub;
  String? _jobId;
  int _total = 0;
  final List<_Tile> _tiles = [];
  int? _ms;
  String? _error;
  int _grid = 8;

  /// Work per pixel. Quick suits the emulator; on real phones Quick is too light to be worth sending over the radio
  /// (a tile computes in ~10 ms but a round trip takes 100+ ms), so Heavy and Benchmark give each tile real work.
  static const _details = {'Quick': 1500, 'Heavy': 20000, 'Benchmark': 60000};
  String _detail = 'Heavy';
  bool _showOwners = true;

  @override
  void initState() {
    super.initState();
    _sub = widget.engine.jobs.listen(_onEvent);
  }

  @override
  void dispose() {
    _sub?.cancel();
    for (final t in _tiles) {
      t.image.dispose();
    }
    super.dispose();
  }

  void _onEvent(JobEvent e) {
    switch (e) {
      case JobStarted() when e.kind == widget.kind:
        setState(() {
          _jobId = e.jobId;
          _total = e.total;
          for (final t in _tiles) {
            t.image.dispose();
          }
          _tiles.clear();
          _ms = null;
          _error = null;
        });
      case TaskDone(pixels: final px?) when e.jobId == _jobId:
        ui.decodeImageFromPixels(fractalRgba(px), e.w!, e.h!, ui.PixelFormat.rgba8888, (img) {
          if (!mounted) return img.dispose();
          setState(() => _tiles.add(_Tile(
                Rect.fromLTWH(e.x!.toDouble(), e.y!.toDouble(), e.w!.toDouble(), e.h!.toDouble()), img, e.phone, e.span)));
        });
      case JobDone() when e.jobId == _jobId:
        setState(() => _ms = e.ms);
      case JobFailed() when e.jobId == _jobId:
        setState(() => _error = e.message);
      default:
    }
  }

  bool _saving = false;

  /// Draws the finished tiles into one PNG (without the phone outlines) and saves it to the gallery.
  Future<void> _save() async {
    setState(() => _saving = true);
    String? error;
    try {
      final rec = ui.PictureRecorder();
      final canvas = Canvas(rec)..drawColor(const Color(0xFF0B0D0F), BlendMode.src);
      for (final t in _tiles) {
        canvas.drawImage(t.image, t.rect.topLeft, Paint());
      }
      final img = await rec.endRecording().toImage(_size, _size);
      final png = await img.toByteData(format: ui.ImageByteFormat.png);
      img.dispose();
      final f = File('${Directory.systemTemp.path}/PhoneNix-fractal-${DateTime.now().millisecondsSinceEpoch}.png');
      await f.writeAsBytes(png!.buffer.asUint8List());
      error = await widget.engine.saveMedia(f.path);
      f.delete().ignore();
    } catch (e) {
      error = '$e';
    }
    if (!mounted) return;
    setState(() => _saving = false);
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(error == null ? 'Saved to Pictures/PhoneNix' : 'Not saved: $error')));
  }

  void _run() => widget.engine.fractalJob(
      width: _size, height: _size, tilesX: _grid, tilesY: _grid, maxIter: _details[_detail]!, kind: widget.kind);

  @override
  Widget build(BuildContext context) {
    final counts = <String, int>{};
    for (final t in _tiles) {
      counts[t.phone] = (counts[t.phone] ?? 0) + 1;
    }
    final running = _jobId != null && _ms == null && _error == null;
    final text = Theme.of(context).textTheme;
    final status = _error != null
        ? 'Failed'
        : _ms != null
            ? 'Done: ${plural(_tiles.length, 'tile')} in ${(_ms! / 1000).toStringAsFixed(1)} s'
            : running
                ? 'Rendering… ${_tiles.length} of $_total tiles'
                : 'Ready to render';
    return PageScaffold(
      title: widget.title == null ? 'Mesh fractal' : widget.title!,
      simulated: widget.simulated,
      header: MeshBar(engine: widget.engine, kinds: {widget.kind}, unit: 'tile', label: (s) => 'Tile ${s.task}'),
      bottomBar: FilledButton.icon(
        onPressed: running ? null : _run,
        icon: running
            ? const SizedBox.square(dimension: 18, child: CircularProgressIndicator(strokeWidth: 2))
            : const Icon(Icons.auto_awesome_rounded),
        label: Text(running ? 'Rendering…' : 'Render across the mesh'),
      ),
      children: [
        Text(
          widget.title == null
              ? 'Tap any tile to see which phone drew it, and why.'
              : 'Drawn by the "${widget.title}" plugin on the phones that installed it. Tap a tile for details.',
          style: text.bodyMedium?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant),
        ),
        const SizedBox(height: 14),
        Semantics(
          label: 'Fractal image, ${_tiles.length} of ${_total == 0 ? _grid * _grid : _total} tiles drawn. '
              'Tap a tile to hear which phone drew it and why.',
          child: AspectRatio(
            aspectRatio: 1,
            child: ClipRRect(
              borderRadius: BorderRadius.circular(18),
              child: ColoredBox(
                // The image canvas stays dark in both themes: the fractal is drawn on black.
                color: const Color(0xFF0B0D0F),
                // Feature #8: tap a tile to see why its phone drew it.
                child: LayoutBuilder(builder: (context, box) => GestureDetector(
                      onTapUp: (d) {
                        final p = d.localPosition * (_size / box.maxWidth);
                        for (final t in _tiles.reversed) {
                          if (t.rect.contains(p) && t.span != null) {
                            showWhySheet(context, t.span!, 'Tile ${t.span!.task}');
                            return;
                          }
                        }
                      },
                      child: Stack(children: [
                        CustomPaint(
                          size: Size.square(box.maxWidth),
                          painter: _FractalPainter(_tiles, _size.toDouble(), _showOwners),
                        ),
                        if (_tiles.isEmpty)
                          Center(
                            child: Column(mainAxisSize: MainAxisSize.min, children: [
                              const Icon(Icons.grid_view_rounded, size: 40, color: Color(0xFFA9AFB8)),
                              const SizedBox(height: 8),
                              Text('Tap Render to start', style: text.bodySmall?.copyWith(color: const Color(0xFFA9AFB8))),
                            ]),
                          ),
                      ]),
                    )),
              ),
            ),
          ),
        ),
        const SizedBox(height: 14),
        Row(children: [
          Expanded(child: Semantics(liveRegion: true, child: Text(status, style: text.titleSmall))),
          if (_ms != null)
            TextButton.icon(
              onPressed: _saving ? null : _save,
              icon: const Icon(Icons.download_rounded),
              label: const Text('Save image'),
            ),
        ]),
        if (_error != null) ...[
          const SizedBox(height: 10),
          Notice(tone: Tone.error, title: 'The render stopped', body: _error),
        ],
        if (_total > 0) ...[
          const SectionHeader('How the mesh shared it', top: 20),
          PhoneShareBar(counts: counts, total: _total),
          const SizedBox(height: 12),
          JobTaskChart(log: widget.engine.tasks, kinds: {widget.kind}, label: (s) => 'Tile ${s.task}'),
        ],
        const SectionHeader('Settings', top: 20),
        AppCard(
          child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
            Row(children: [
              Expanded(child: Text('Grid', style: text.titleSmall)),
              Flexible(child: Text('$_grid × $_grid tiles', style: text.bodySmall, textAlign: TextAlign.end)),
            ]),
            Slider(
              value: _grid.toDouble(),
              min: 4,
              max: 12,
              divisions: 4,
              label: '$_grid × $_grid',
              semanticFormatterCallback: (v) => '${v.round()} by ${v.round()} tiles',
              onChanged: running ? null : (v) => setState(() => _grid = v.round()),
            ),
            const SizedBox(height: 4),
            Text('Detail', style: text.titleSmall),
            const SizedBox(height: 8),
            SegmentedButton<String>(
              segments: [for (final d in _details.keys) ButtonSegment(value: d, label: Text(d))],
              selected: {_detail},
              showSelectedIcon: false,
              onSelectionChanged: running ? null : (v) => setState(() => _detail = v.first),
            ),
            const SizedBox(height: 6),
            SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text("Outline each tile in its phone's colour"),
              value: _showOwners,
              onChanged: (v) => setState(() => _showOwners = v),
            ),
          ]),
        ),
      ],
    );
  }
}

class _FractalPainter extends CustomPainter {
  _FractalPainter(this.tiles, this.imageSize, this.showOwners);

  final List<_Tile> tiles;
  final double imageSize;
  final bool showOwners;

  @override
  void paint(Canvas canvas, Size size) {
    final s = size.width / imageSize;
    canvas.scale(s);
    final border = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 2 / s;
    for (final t in tiles) {
      canvas.drawImage(t.image, t.rect.topLeft, Paint());
      if (showOwners) canvas.drawRect(t.rect.deflate(1 / s), border..color = phoneColor(t.phone));
    }
  }

  @override
  bool shouldRepaint(_FractalPainter old) => true;
}
