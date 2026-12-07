import 'dart:async';
import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:image_picker/image_picker.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import '../ui/permissions.dart';
import '../widgets/common.dart';
import '../widgets/task_chart.dart';
import 'tabs/activity_tab.dart' show AppThemeMono;
import '../widgets/mesh_bar.dart';

/// Feature #5's flagship plugin, "Document scanner": photos of pages (a register, notices, forms) become crisp
/// black-and-white scans. Only phones that installed the plugin get the work.
/// - One page: cut into strips; each strip appears over the photo as its phone returns it.
/// - Several pages: each phone cleans whole pages; each page lights up with its phone's colour.
/// - "This phone only" runs the same scan here alone, so the two times can be compared honestly.
/// - "Searchable PDF": then the text on every page is read (text recognition, one page per phone at a time) and the
///   pages become one PDF whose text can be searched, selected and copied.
class DocScanScreen extends StatefulWidget {
  const DocScanScreen({super.key, required this.engine, this.simulated = false});

  static const kind = 'plugin.docscan';
  static const maxPages = 20;

  final MeshEngine engine;
  final bool simulated;

  @override
  State<DocScanScreen> createState() => _DocScanScreenState();
}

/// A finished piece: a strip of the one page, or a whole page.
class _Piece {
  _Piece(this.rect, this.image, this.phone, this.span);
  final Rect rect;
  final ui.Image image;
  final String phone;
  final TaskSpan? span;
}

class _Page {
  _Page(this.preview, this.width, this.height);
  final String preview;
  final int width;
  final int height;
  _Piece? scan; // pages mode: the whole scanned page
  String? path; // the PNG once the job is done
  String? reader; // the phone that read its text (searchable PDF)
}

/// One finished run this session, for the mesh vs this-phone comparison.
class _Run {
  _Run(this.pages, this.thisPhone, this.ms, this.phones);
  final int pages;
  final bool thisPhone;
  final int ms;
  final int phones;

  /// Searchable PDF runs: the whole wait (scan + text + PDF), once it's known.
  int? totalMs;
}

class _DocScanScreenState extends State<DocScanScreen> {
  final _picker = ImagePicker();
  StreamSubscription<JobEvent>? _sub;
  String? _jobId;
  List<_Page> _pages = [];
  bool _strips = false;
  final List<_Piece> _stripPieces = [];
  int _total = 0;
  int _received = 0;
  final Map<String, int> _counts = {};
  DocScanFinished? _done;
  String? _error;
  bool _preparing = false;
  bool _showScan = true;
  bool _showOwners = true;
  bool _saved = false;

  /// Step two: read the text and make one searchable PDF.
  bool _searchable = true;
  String? _ocrJobId;
  int _ocrTotal = 0;
  int _ocrRead = 0;
  DocPdfReady? _pdf;

  /// Where the next scan runs. The last picked photos are kept, so the same pages can be run both ways.
  bool _thisPhoneOnly = false;
  List<String> _picked = [];
  final List<_Run> _runs = [];

  /// Pages collected for the next scan: camera shots add up one by one, gallery picks add several.
  final List<String> _tray = [];

  @override
  void initState() {
    super.initState();
    _sub = widget.engine.jobs.listen(_onEvent);
  }

  @override
  void dispose() {
    _sub?.cancel();
    _clear();
    super.dispose();
  }

  void _clear() {
    for (final s in _stripPieces) {
      s.image.dispose();
    }
    _stripPieces.clear();
    for (final p in _pages) {
      p.scan?.image.dispose();
    }
    _pages = [];
    _counts.clear();
    _received = 0;
    _ocrJobId = null;
    _ocrTotal = 0;
    _ocrRead = 0;
    _pdf = null;
  }

  void _onEvent(JobEvent e) {
    switch (e) {
      case DocScanPrepared():
        setState(() {
          _jobId = e.jobId;
          _strips = e.splitIntoStrips;
          _pages = [for (final p in e.pages) _Page(p.preview, p.width, p.height)];
          _total = e.splitIntoStrips ? 0 : e.pages.length;
          _preparing = false;
        });
      case JobStarted(kind: DocScanScreen.kind) when e.jobId == _jobId:
        setState(() => _total = e.total);
      case JobStarted(kind: 'ocr') when _done?.searchable == true && _ocrJobId == null:
        setState(() {
          _ocrJobId = e.jobId;
          _ocrTotal = e.total;
        });
      case TaskDone() when e.jobId == _ocrJobId && _ocrJobId != null:
        setState(() {
          _ocrRead++;
          if (e.taskId < _pages.length) _pages[e.taskId].reader = e.phone;
        });
      case DocPdfReady() when e.jobId == _jobId:
        setState(() {
          _pdf = e;
          if (_runs.isNotEmpty) _runs.first.totalMs = e.totalMs;
        });
      case JobFailed() when e.jobId == _ocrJobId && _ocrJobId != null:
        setState(() => _error = 'Reading the text failed: ${e.message}');
      case TaskDone(pixels: final px?) when e.jobId == _jobId:
        ui.decodeImageFromPixels(grayRgba(px), e.w!, e.h!, ui.PixelFormat.rgba8888, (img) {
          if (!mounted || e.jobId != _jobId) return img.dispose();
          final piece = _Piece(
              Rect.fromLTWH(e.x!.toDouble(), e.y!.toDouble(), e.w!.toDouble(), e.h!.toDouble()), img, e.phone, e.span);
          setState(() {
            _received++;
            _counts[e.phone] = (_counts[e.phone] ?? 0) + 1;
            if (_strips) {
              _stripPieces.add(piece);
            } else if (e.taskId < _pages.length) {
              _pages[e.taskId].scan?.image.dispose();
              _pages[e.taskId].scan = piece;
            }
          });
        });
      case DocScanFinished() when e.jobId == _jobId:
        setState(() {
          _done = e;
          for (var i = 0; i < e.paths.length && i < _pages.length; i++) {
            _pages[i].path = e.paths[i];
          }
          _runs.insert(0, _Run(_pages.length, e.thisPhoneOnly, e.ms, e.phones));
        });
      case JobFailed() when e.jobId == _jobId || e.jobId == 'docscan':
        setState(() {
          _error = e.message;
          _preparing = false;
        });
      default:
    }
  }

  Future<void> _take() async {
    if (!await ensurePermission(context, widget.engine, 'camera')) return;
    final x = await _picker.pickImage(source: ImageSource.camera);
    if (x != null && mounted) _addToTray([x.path]);
  }

  Future<void> _choose() async {
    final xs = await _picker.pickMultiImage();
    if (xs.isEmpty || !mounted) return;
    _addToTray([for (final x in xs) x.path]);
  }

  /// Adds pages to the tray, up to [DocScanScreen.maxPages]. After a finished scan the tray starts again: a new document.
  void _addToTray(List<String> paths) {
    final room = DocScanScreen.maxPages - (_hasRun ? 0 : _tray.length);
    if (paths.length > room) {
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text('Up to ${DocScanScreen.maxPages} pages: added ${plural(room, 'page')}')));
    }
    setState(() {
      if (_hasRun) _newScan();
      _tray.addAll(paths.take(room));
    });
  }

  /// A scan has started (or finished) since the tray was last filled.
  bool get _hasRun => _preparing || _jobId != null || _done != null || _error != null;

  /// Back to collecting pages.
  void _newScan() {
    _clear();
    _tray.clear();
    _jobId = null;
    _total = 0;
    _done = null;
    _error = null;
    _saved = false;
  }

  Future<void> _start(List<String> paths) async {
    setState(() {
      _clear();
      _picked = paths;
      _jobId = null;
      _total = 0;
      _done = null;
      _error = null;
      _saved = false;
      _showScan = true;
      _preparing = true;
    });
    await widget.engine.docScanJob(paths, thisPhoneOnly: _thisPhoneOnly, searchable: _searchable);
  }

  /// The PDF to every phone in the group (group chat, multi-hop): nobody needs internet or a cable.
  Future<void> _sendToGroup() async {
    final pdf = _pdf;
    if (pdf == null) return;
    final error = await widget.engine.sendFile(pdf.pdf, name: pdf.pdf.split('/').last, mime: 'application/pdf');
    if (!mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(error == null ? 'Sent to the group chat' : 'Not sent: $error')));
  }

  Future<void> _file(bool share) async {
    final pdf = _pdf;
    if (pdf == null) return;
    final error = share
        ? await widget.engine.shareFile(pdf.pdf, 'application/pdf', title: 'Send the scan')
        : await widget.engine.openFile(pdf.pdf, 'application/pdf');
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(error == null ? 'Saved in Download/PhoneNix' : 'Couldn\'t ${share ? 'share' : 'open'} it: $error')));
  }

  Future<void> _saveAll() async {
    String? error;
    for (final p in _pages) {
      if (p.path != null) error ??= await widget.engine.saveScan(p.path!);
    }
    if (!mounted) return;
    setState(() => _saved = error == null);
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text(error == null ? 'Saved ${plural(_pages.length, 'scan')} to Pictures/PhoneNix' : 'Not saved: $error')));
  }

  void _openPage(int i) {
    final p = _pages[i];
    if (p.scan == null) return;
    Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => _PageViewer(page: p, number: i + 1)));
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final state = snap.data;
        final text = Theme.of(context).textTheme;
        final withPlugin = [
          for (final w in state?.workers ?? const <WorkerInfo>[])
            if (w.status == WorkerStatus.alive && w.kinds.contains(DocScanScreen.kind)) w.name,
        ];
        // A worker phone doesn't see the roster's abilities; the coordinator checks when the job arrives.
        final isCoordinator = state?.role == MeshRole.coordinator;
        final reading = _done != null && _done!.searchable && _pdf == null && _error == null;
        final running = _preparing || (_jobId != null && _done == null && _error == null) || reading;
        final idle = state?.busy == null && !running;
        final finished = _hasRun && !running;
        final unit = _strips ? 'strip' : 'page';
        final status = _error != null
            ? 'Failed'
            : reading
                ? 'Reading the text… $_ocrRead of ${_ocrTotal == 0 ? _pages.length : _ocrTotal} pages'
            : _pdf != null
                ? 'Searchable PDF ready: ${plural(_pdf!.pages, 'page')} in ${(_pdf!.totalMs / 1000).toStringAsFixed(1)} s · '
                    '${_pdf!.thisPhoneOnly ? 'this phone only' : '${plural(_pdf!.phones, 'phone')} read text'}'
            : _done != null
                ? 'Done: ${plural(_pages.length, 'page')} in ${(_done!.ms / 1000).toStringAsFixed(1)} s · '
                    '${_done!.thisPhoneOnly ? 'this phone only' : '${plural(_counts.length, 'phone')} worked'}'
                : _preparing
                    ? 'Preparing ${plural(_picked.length, 'photo')}…'
                    : 'Scanning… $_received of ${_total == 0 ? '?' : _total} ${unit}s';

        // Bottom bar: collect pages, then scan them; after a scan, start a new one.
        final Widget bottomBar;
        if (finished) {
          bottomBar = Row(children: [
            Expanded(
              child: FilledButton.icon(
                onPressed: idle ? () => setState(_newScan) : null,
                icon: const Icon(Icons.add_rounded),
                label: const Text('New scan'),
              ),
            ),
          ]);
        } else if (_tray.isEmpty || running) {
          bottomBar = Row(children: [
            Expanded(
              child: FilledButton.icon(
                onPressed: idle ? _take : null,
                icon: const Icon(Icons.photo_camera_rounded),
                label: const Text('Camera'),
              ),
            ),
            const SizedBox(width: 10),
            Expanded(
              child: OutlinedButton.icon(
                onPressed: idle ? _choose : null,
                icon: const Icon(Icons.photo_library_outlined),
                label: const Text('Gallery'),
              ),
            ),
          ]);
        } else {
          bottomBar = Row(children: [
            IconButton.outlined(
              tooltip: 'Add a page with the camera',
              onPressed: _tray.length < DocScanScreen.maxPages ? _take : null,
              icon: const Icon(Icons.photo_camera_rounded),
            ),
            const SizedBox(width: 8),
            IconButton.outlined(
              tooltip: 'Add pages from the gallery',
              onPressed: _tray.length < DocScanScreen.maxPages ? _choose : null,
              icon: const Icon(Icons.photo_library_outlined),
            ),
            const SizedBox(width: 10),
            Expanded(
              child: FilledButton.icon(
                onPressed: idle ? () => _start(List.of(_tray)) : null,
                icon: const Icon(Icons.document_scanner_rounded),
                label: Text('Scan ${plural(_tray.length, 'page')}'),
              ),
            ),
          ]);
        }

        return PageScaffold(
          title: 'Document scanner',
          header: MeshBar(engine: widget.engine, kinds: const {DocScanScreen.kind, 'ocr'}, unit: 'page'),
          simulated: widget.simulated,
          bottomBar: bottomBar,
          children: [
            if (isCoordinator && withPlugin.isEmpty) ...[
              const Notice(
                tone: Tone.warning,
                title: 'No phone has the plugin yet',
                body: 'Install "Document scanner" from Plugins (Sign & share), and accept it on the other phones.',
              ),
              const SizedBox(height: 12),
            ],
            if (!_hasRun) ...[
              // Step 1: collect pages.
              if (_tray.isEmpty)
                const _EmptyPage()
              else
                _Tray(paths: _tray, onRemove: (i) => setState(() => _tray.removeAt(i))),
              const SizedBox(height: 12),
              _OptionsCard(
                thisPhoneOnly: _thisPhoneOnly,
                searchable: _searchable,
                phones: isCoordinator ? withPlugin.length : null,
                onWhere: idle ? (v) => setState(() => _thisPhoneOnly = v) : null,
                onSearchable: idle ? (v) => setState(() => _searchable = v) : null,
              ),
            ] else ...[
              // Steps 2 and 3: scanning, then the result.
              Semantics(liveRegion: true, child: Text(status, style: text.titleSmall)),
              if (running) ...[
                const SizedBox(height: 8),
                const LinearProgressIndicator(),
              ],
              if (_error != null) ...[
                const SizedBox(height: 10),
                Notice(tone: Tone.error, title: 'The scan stopped', body: _error),
              ],
              if (_pdf != null) ...[
                const SizedBox(height: 12),
                _PdfCard(pdf: _pdf!, onOpen: () => _file(false), onShare: () => _file(true), onSendToGroup: _sendToGroup),
              ],
              const SizedBox(height: 14),
              if (_strips && _pages.isNotEmpty)
                _StripView(page: _pages.first, strips: _stripPieces, showScan: _showScan, showOwners: _showOwners)
              else if (_pages.isNotEmpty)
                _PagesGrid(pages: _pages, showOwners: _showOwners, onOpen: _openPage),
              if (_done != null) ...[
                const SizedBox(height: 12),
                if (_strips) ...[
                  SegmentedButton<bool>(
                    segments: const [
                      ButtonSegment(value: false, label: Text('Original'), icon: Icon(Icons.image_outlined)),
                      ButtonSegment(value: true, label: Text('Scan'), icon: Icon(Icons.document_scanner_outlined)),
                    ],
                    selected: {_showScan},
                    showSelectedIcon: false,
                    onSelectionChanged: (v) => setState(() => _showScan = v.first),
                  ),
                  const SizedBox(height: 10),
                ] else
                  Padding(
                    padding: const EdgeInsets.only(bottom: 8),
                    child: Text('Tap a page to see it full size, before and after.', style: text.bodySmall),
                  ),
                Row(children: [
                  Expanded(child: Text('${plural(_pages.length, 'PNG')} · ${_done!.kb} KB', style: text.bodySmall)),
                  FilledButton.tonalIcon(
                    onPressed: _saved ? null : _saveAll,
                    icon: Icon(_saved ? Icons.check_rounded : Icons.download_rounded),
                    label: Text(_saved ? 'Saved' : 'Save to gallery'),
                  ),
                ]),
              ],
              // How the work was shared: phones, timeline, and the mesh vs this-phone comparison.
              const SectionHeader('How it was shared'),
              if (_total > 0) ...[
                PhoneShareBar(counts: _counts, total: _total),
                const SizedBox(height: 12),
              ],
              JobTaskChart(
                log: widget.engine.tasks,
                kinds: const {DocScanScreen.kind, 'ocr'},
                label: (sp) => sp.kind == 'ocr' ? 'Text p.${sp.task + 1}' : '${_strips ? 'Strip' : 'Page'} ${sp.task + 1}',
              ),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text("Mark each piece with its phone's colour"),
                value: _showOwners,
                onChanged: (v) => setState(() => _showOwners = v),
              ),
              if (_done != null)
                // Same pages, the other way: the comparison the judges will ask for.
                OutlinedButton.icon(
                  onPressed: idle && _picked.isNotEmpty
                      ? () {
                          setState(() => _thisPhoneOnly = !_done!.thisPhoneOnly);
                          _start(_picked);
                        }
                      : null,
                  icon: Icon(_done!.thisPhoneOnly ? Icons.hub_outlined : Icons.smartphone_rounded),
                  label: Text(_done!.thisPhoneOnly ? 'Scan the same pages on the mesh' : 'Scan the same pages on this phone only'),
                ),
              if (_runs.isNotEmpty) ...[
                const SizedBox(height: 12),
                _RunsCard(runs: _runs, simulated: widget.simulated),
              ],
            ],
          ],
        );
      },
    );
  }
}

/// Step 1: the pages collected so far, in order, each one removable.
class _Tray extends StatelessWidget {
  const _Tray({required this.paths, required this.onRemove});

  final List<String> paths;
  final ValueChanged<int> onRemove;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      Text('${plural(paths.length, 'page')} ready · add more, or scan', style: text.titleSmall),
      const SizedBox(height: 10),
      LayoutBuilder(builder: (context, box) {
        const gap = 10.0;
        final columns = box.maxWidth > 600 ? 5 : 3;
        final w = (box.maxWidth - gap * (columns - 1)) / columns;
        return Wrap(spacing: gap, runSpacing: gap, children: [
          for (final (i, p) in paths.indexed)
            SizedBox(
              width: w,
              child: AspectRatio(
                aspectRatio: 3 / 4,
                child: Stack(fit: StackFit.expand, children: [
                  ClipRRect(
                    borderRadius: BorderRadius.circular(10),
                    child: Image.file(File(p), fit: BoxFit.cover, cacheWidth: 300, gaplessPlayback: true),
                  ),
                  Positioned(
                    left: 6,
                    bottom: 6,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                      decoration: BoxDecoration(color: const Color(0xCC1B1F24), borderRadius: BorderRadius.circular(8)),
                      child: Text('${i + 1}', style: text.labelSmall?.copyWith(color: Colors.white)),
                    ),
                  ),
                  Positioned(
                    right: 2,
                    top: 2,
                    child: IconButton.filledTonal(
                      visualDensity: VisualDensity.compact,
                      tooltip: 'Remove page ${i + 1}',
                      onPressed: () => onRemove(i),
                      icon: const Icon(Icons.close_rounded, size: 18),
                    ),
                  ),
                ]),
              ),
            ),
        ]);
      }),
    ]);
  }
}

/// Where the scan runs and whether the text is read too, kept small.
class _OptionsCard extends StatelessWidget {
  const _OptionsCard({
    required this.thisPhoneOnly,
    required this.searchable,
    required this.phones,
    required this.onWhere,
    required this.onSearchable,
  });

  final bool thisPhoneOnly;
  final bool searchable;

  /// Coordinator: phones with the plugin (null on a worker, which can't see them).
  final int? phones;
  final ValueChanged<bool>? onWhere;
  final ValueChanged<bool>? onSearchable;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        SegmentedButton<bool>(
          segments: const [
            ButtonSegment(value: false, label: Text('On the mesh'), icon: Icon(Icons.hub_outlined)),
            ButtonSegment(value: true, label: Text('This phone only'), icon: Icon(Icons.smartphone_rounded)),
          ],
          selected: {thisPhoneOnly},
          showSelectedIcon: false,
          onSelectionChanged: onWhere == null ? null : (v) => onWhere!(v.first),
        ),
        if (phones != null && phones! > 0 && !thisPhoneOnly) ...[
          const SizedBox(height: 6),
          Text('${plural(phones!, 'phone')} with the scanner share the pages', style: text.bodySmall),
        ],
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          secondary: const Icon(Icons.text_snippet_outlined),
          title: const Text('Searchable PDF'),
          subtitle: const Text('Read the text too, so it can be searched and copied'),
          value: searchable,
          onChanged: onSearchable,
        ),
      ]),
    );
  }
}

class _EmptyPage extends StatelessWidget {
  const _EmptyPage();

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    // Grows with the text (large font sizes) instead of a fixed shape.
    return ConstrainedBox(
      constraints: const BoxConstraints(minHeight: 220),
      child: Container(
        padding: const EdgeInsets.all(20),
        decoration: BoxDecoration(color: const Color(0xFF0B0D0F), borderRadius: BorderRadius.circular(18)),
        child: Center(
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            const Icon(Icons.document_scanner_outlined, size: 40, color: Color(0xFFA9AFB8)),
            const SizedBox(height: 8),
            Text('Add pages with the camera or from the gallery',
                textAlign: TextAlign.center,
                style: text.bodyMedium?.copyWith(color: const Color(0xFFE6E8EB))),
            const SizedBox(height: 4),
            Text('Several pages become one clean, searchable PDF',
                textAlign: TextAlign.center,
                style: text.bodySmall?.copyWith(color: const Color(0xFFA9AFB8))),
          ]),
        ),
      ),
    );
  }
}

/// One page split into strips: the grey photo underneath, finished strips on top (tap one: which phone, and why).
class _StripView extends StatelessWidget {
  const _StripView({required this.page, required this.strips, required this.showScan, required this.showOwners});

  final _Page page;
  final List<_Piece> strips;
  final bool showScan;
  final bool showOwners;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: 'Page, ${strips.length} strips scanned. Tap a strip to hear which phone scanned it.',
      child: ClipRRect(
        borderRadius: BorderRadius.circular(18),
        child: AspectRatio(
          aspectRatio: page.width / page.height,
          child: LayoutBuilder(builder: (context, box) {
            final scale = box.maxWidth / page.width;
            return GestureDetector(
              onTapUp: (d) {
                final at = d.localPosition / scale;
                for (final s in strips.reversed) {
                  if (s.rect.contains(at) && s.span != null) {
                    showWhySheet(context, s.span!, 'Strip ${s.span!.task + 1}');
                    return;
                  }
                }
              },
              child: Stack(fit: StackFit.expand, children: [
                // The photo stays visible (dimmed) until the strips cover it; "Original" shows it alone.
                Opacity(
                    opacity: showScan ? 0.45 : 1,
                    child: Image.file(File(page.preview), fit: BoxFit.fill, gaplessPlayback: true)),
                if (showScan) CustomPaint(painter: _StripPainter(strips, scale, showOwners)),
              ]),
            );
          }),
        ),
      ),
    );
  }
}

class _StripPainter extends CustomPainter {
  _StripPainter(this.strips, this.scale, this.showOwners);

  final List<_Piece> strips;
  final double scale;
  final bool showOwners;

  @override
  void paint(Canvas canvas, Size size) {
    canvas.scale(scale);
    final paint = Paint()..filterQuality = FilterQuality.medium;
    final edge = Paint()..style = PaintingStyle.fill;
    for (final s in strips) {
      canvas.drawImage(s.image, s.rect.topLeft, paint);
      // A bar down the left edge in the colour of the phone that scanned this strip.
      if (showOwners) {
        canvas.drawRect(Rect.fromLTWH(s.rect.left, s.rect.top, 8 / scale, s.rect.height), edge..color = phoneColor(s.phone));
      }
    }
  }

  @override
  bool shouldRepaint(_StripPainter old) => true;
}

/// Several pages: a grid of thumbnails. A page shows its photo (dimmed) until its scan arrives, then the scan with
/// a border and a label in the colour of the phone that cleaned it.
class _PagesGrid extends StatelessWidget {
  const _PagesGrid({required this.pages, required this.showOwners, required this.onOpen});

  final List<_Page> pages;
  final bool showOwners;
  final ValueChanged<int> onOpen;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return LayoutBuilder(builder: (context, box) {
      final columns = pages.length == 1 ? 1 : (box.maxWidth > 600 ? 4 : 2);
      const gap = 10.0;
      final w = (box.maxWidth - gap * (columns - 1)) / columns;
      return Wrap(spacing: gap, runSpacing: gap, children: [
        for (final (i, p) in pages.indexed)
          SizedBox(
            width: w,
            child: Semantics(
              button: p.scan != null,
              label: 'Page ${i + 1}${p.scan == null ? ', waiting' : ', scanned by ${p.scan!.phone}'}',
              child: GestureDetector(
                onTap: () => onOpen(i),
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 250),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(
                      width: 3,
                      color: p.scan != null && showOwners ? phoneColor(p.scan!.phone) : Colors.transparent,
                    ),
                  ),
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(9),
                    child: AspectRatio(
                      aspectRatio: p.width / p.height,
                      child: Stack(fit: StackFit.expand, children: [
                        if (p.scan == null)
                          Opacity(opacity: 0.45, child: Image.file(File(p.preview), fit: BoxFit.fill, gaplessPlayback: true))
                        else
                          RawImage(image: p.scan!.image, fit: BoxFit.fill, filterQuality: FilterQuality.medium),
                        Positioned(
                          left: 6,
                          bottom: 6,
                          right: 6,
                          child: Align(
                            alignment: Alignment.centerLeft,
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                              decoration: BoxDecoration(
                                color: p.scan != null && showOwners ? phoneColor(p.scan!.phone) : const Color(0xCC1B1F24),
                                borderRadius: BorderRadius.circular(8),
                              ),
                              child: Text(
                                p.scan == null
                                    ? '${i + 1}'
                                    : '${i + 1} · ${p.scan!.phone}${p.reader == null ? '' : ' · text: ${p.reader}'}',
                                overflow: TextOverflow.ellipsis,
                                style: text.labelSmall?.copyWith(color: Colors.white),
                              ),
                            ),
                          ),
                        ),
                      ]),
                    ),
                  ),
                ),
              ),
            ),
          ),
      ]);
    });
  }
}

/// One page full size: pinch to zoom, before / after, and which phone cleaned it (and why).
class _PageViewer extends StatefulWidget {
  const _PageViewer({required this.page, required this.number});

  final _Page page;
  final int number;

  @override
  State<_PageViewer> createState() => _PageViewerState();
}

class _PageViewerState extends State<_PageViewer> {
  bool _scan = true;

  @override
  Widget build(BuildContext context) {
    final p = widget.page;
    final piece = p.scan!;
    return Scaffold(
      appBar: AppBar(
        title: Text('Page ${widget.number}'),
        actions: [
          if (piece.span != null)
            TextButton(onPressed: () => showWhySheet(context, piece.span!, 'Page ${widget.number}'), child: Text('By ${piece.phone}')),
        ],
      ),
      body: Column(children: [
        Expanded(
          child: InteractiveViewer(
            maxScale: 6,
            child: Center(
              child: AspectRatio(
                aspectRatio: p.width / p.height,
                child: _scan
                    ? RawImage(image: piece.image, fit: BoxFit.contain, filterQuality: FilterQuality.medium)
                    : Image.file(File(p.preview), fit: BoxFit.contain),
              ),
            ),
          ),
        ),
        Padding(
          padding: const EdgeInsets.all(kPagePadding),
          child: SegmentedButton<bool>(
            segments: const [
              ButtonSegment(value: false, label: Text('Original'), icon: Icon(Icons.image_outlined)),
              ButtonSegment(value: true, label: Text('Scan'), icon: Icon(Icons.document_scanner_outlined)),
            ],
            selected: {_scan},
            showSelectedIcon: false,
            onSelectionChanged: (v) => setState(() => _scan = v.first),
          ),
        ),
      ]),
    );
  }
}

/// Every finished run this session, newest first: the mesh vs this-phone comparison, as measured. The same numbers
/// are in the log (BENCH docscan_ms) for the results file.
class _RunsCard extends StatelessWidget {
  const _RunsCard({required this.runs, required this.simulated});

  final List<_Run> runs;
  final bool simulated;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        for (final r in runs.take(8))
          Padding(
            padding: const EdgeInsets.only(bottom: 6),
            child: Row(children: [
              Icon(r.thisPhone ? Icons.smartphone_rounded : Icons.hub_outlined, size: 18),
              const SizedBox(width: 10),
              Expanded(
                child: Text(
                    '${plural(r.pages, 'page')} · ${r.thisPhone ? 'this phone only' : 'mesh, ${plural(r.phones, 'phone')} with the plugin'}',
                    style: text.bodyMedium),
              ),
              Text(
                  r.totalMs == null
                      ? '${(r.ms / 1000).toStringAsFixed(1)} s'
                      : '${(r.ms / 1000).toStringAsFixed(1)} s · PDF ${(r.totalMs! / 1000).toStringAsFixed(1)} s',
                  style: AppThemeMono.of(context)),
            ]),
          ),
        Text(
          simulated
              ? 'Simulator: the virtual phones share this one\'s CPU, so these times are not real measurements.'
              : 'Measured on these phones. One page is little work, so the mesh can be slower than one phone; more pages '
                  'give it more to share.',
          style: text.bodySmall,
        ),
      ]),
    );
  }
}

/// The searchable PDF: what's in it, open or send it, and the start of the text that was read.
class _PdfCard extends StatelessWidget {
  const _PdfCard({required this.pdf, required this.onOpen, required this.onShare, required this.onSendToGroup});

  final DocPdfReady pdf;
  final VoidCallback onOpen;
  final VoidCallback onShare;
  final VoidCallback onSendToGroup;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(Icons.picture_as_pdf_rounded, color: s.primary),
          const SizedBox(width: 10),
          Expanded(
            child: Text('Searchable PDF · ${plural(pdf.pages, 'page')} · ${plural(pdf.words, 'word')} · ${pdf.kb} KB',
                style: text.titleSmall),
          ),
        ]),
        const SizedBox(height: 4),
        Text(
          'Text read in ${(pdf.ocrMs / 1000).toStringAsFixed(1)} s'
          '${pdf.failed > 0 ? ' · ${plural(pdf.failed, 'page')} without text' : ''}',
          style: text.bodySmall,
        ),
        if (pdf.preview.trim().isNotEmpty) ...[
          const SizedBox(height: 10),
          Container(
            width: double.infinity,
            constraints: const BoxConstraints(maxHeight: 160),
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(color: s.surfaceContainerHighest, borderRadius: BorderRadius.circular(10)),
            child: SingleChildScrollView(child: Text(pdf.preview, style: AppThemeMono.of(context))),
          ),
        ],
        const SizedBox(height: 10),
        Wrap(spacing: 8, runSpacing: 8, children: [
          FilledButton.icon(onPressed: onOpen, icon: const Icon(Icons.open_in_new_rounded), label: const Text('Open PDF')),
          FilledButton.tonalIcon(onPressed: onShare, icon: const Icon(Icons.share_rounded), label: const Text('Share')),
          FilledButton.tonalIcon(
              onPressed: onSendToGroup, icon: const Icon(Icons.forum_outlined), label: const Text('Send to group')),
          TextButton.icon(
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: await File(pdf.txt).readAsString()));
              if (context.mounted) {
                ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Text copied')));
              }
            },
            icon: const Icon(Icons.copy_rounded),
            label: const Text('Copy text'),
          ),
        ]),
      ]),
    );
  }
}
