import 'dart:async';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../widgets/common.dart';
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

  void _run() => widget.engine.fractalJob(
      width: _size, height: _size, tilesX: _grid, tilesY: _grid, maxIter: _details[_detail]!, kind: widget.kind);

  @override
  Widget build(BuildContext context) {
    final counts = <String, int>{};
    for (final t in _tiles) {
      counts[t.phone] = (counts[t.phone] ?? 0) + 1;
    }
    final running = _jobId != null && _ms == null && _error == null;
    return Scaffold(
      appBar: AppBar(
        title: Text(widget.title == null ? 'Mesh fractal' : 'Plugin: ${widget.title}'),
        bottom: widget.simulated ? const PreferredSize(preferredSize: Size.fromHeight(30), child: SimulatedBanner()) : null,
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Text(widget.title == null
              ? 'A Mandelbrot image is cut into tiles. Each phone renders the tiles the scheduler gives it; '
                  'the outline colour shows who drew each tile.'
              : 'Rendered by the "${widget.title}" plugin, in a sandbox on each phone. Only phones that installed it get '
                  'tiles; the outline colour shows who drew each one.'),
          const SizedBox(height: 12),
          AspectRatio(
            aspectRatio: 1,
            child: ClipRRect(
              borderRadius: BorderRadius.circular(8),
              child: ColoredBox(
                color: Colors.black,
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
                      child: CustomPaint(
                        size: Size.square(box.maxWidth),
                        painter: _FractalPainter(_tiles, _size.toDouble(), _showOwners),
                      ),
                    )),
              ),
            ),
          ),
          const SizedBox(height: 8),
          const SizedBox(height: 8),
          Text(_error != null
              ? 'Failed: $_error'
              : _ms != null
                  ? 'Done: ${_tiles.length} tiles in ${(_ms! / 1000).toStringAsFixed(1)} s'
                  : running
                      ? 'Rendering… ${_tiles.length}/$_total tiles'
                      : 'Ready'),
          if (_total > 0) ...[
            const SizedBox(height: 6),
            PhoneShareBar(counts: counts, total: _total),
          ],
          const SizedBox(height: 8),
          JobTaskChart(log: widget.engine.tasks, kinds: {widget.kind}, label: (s) => 'Tile ${s.task}'),
          const SizedBox(height: 8),
          Row(children: [
            const Text('Grid'),
            Expanded(
              child: Slider(
                value: _grid.toDouble(),
                min: 4,
                max: 12,
                divisions: 4,
                label: '$_grid×$_grid',
                onChanged: running ? null : (v) => setState(() => _grid = v.round()),
              ),
            ),
            Text('$_grid×$_grid'),
          ]),
          Row(children: [
            const Text('Detail'),
            const SizedBox(width: 12),
            Expanded(
              child: SegmentedButton<String>(
                segments: [for (final d in _details.keys) ButtonSegment(value: d, label: Text(d))],
                selected: {_detail},
                onSelectionChanged: running ? null : (s) => setState(() => _detail = s.first),
              ),
            ),
          ]),
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('Show which phone drew each tile'),
            value: _showOwners,
            onChanged: (v) => setState(() => _showOwners = v),
          ),
          FilledButton.icon(
            onPressed: running ? null : _run,
            icon: const Icon(Icons.auto_awesome),
            label: const Text('Render across the mesh'),
          ),
        ],
      ),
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
