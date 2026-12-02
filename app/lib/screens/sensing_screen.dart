import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../widgets/common.dart';

/// Feature #6: the phones' sensors and cameras as one instrument. A room snapshot (every phone's noise, light, motion,
/// battery at the same moment), a remote camera, and a synced capture (every camera at the same moment).
class SensingScreen extends StatefulWidget {
  const SensingScreen({super.key, required this.engine, this.simulated = false});

  final MeshEngine engine;
  final bool simulated;

  @override
  State<SensingScreen> createState() => _SensingScreenState();
}

class _SensingScreenState extends State<SensingScreen> {
  StreamSubscription<JobEvent>? _sub;
  SensingResult? _snapshot;
  SensingResult? _photos;
  String? _camera; // phone for the remote camera; null = first camera phone

  /// Synced capture: every phone shoots this long after the command goes out. Long enough to open a camera.
  static const _syncLeadMs = 3000;

  /// Remote photo: wait a little after opening the camera so auto-exposure settles (a first frame can be dark).
  static const _remoteLeadMs = 1200;

  @override
  void initState() {
    super.initState();
    _sub = widget.engine.jobs.listen((e) {
      if (e is! SensingResult) return;
      setState(() => e.mode == 'snapshot' ? _snapshot = e : _photos = e);
    });
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        final idle = state.busy == null;
        final alive = [for (final w in state.workers) if (w.status == WorkerStatus.alive) w];
        final cameras = [for (final w in alive) if (w.kinds.contains('camera')) w.name];
        final camera = cameras.contains(_camera) ? _camera : cameras.firstOrNull;
        final theme = Theme.of(context);
        return Scaffold(
          appBar: AppBar(
            title: const Text('Sensing mesh'),
            bottom: widget.simulated
                ? const PreferredSize(preferredSize: Size.fromHeight(30), child: SimulatedBanner())
                : null,
          ),
          body: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              Text('Room snapshot', style: theme.textTheme.titleMedium),
              const SizedBox(height: 4),
              const Text('Every phone measures its own spot at the same moment: noise, light, motion and battery. '
                  'Spread the phones around a room to see which corner is loud, dark or shaking.'),
              const SizedBox(height: 8),
              FilledButton.icon(
                onPressed: idle && alive.isNotEmpty ? () => widget.engine.roomSnapshot() : null,
                icon: state.busy == 'Room snapshot'
                    ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.sensors),
                label: Text('Take a room snapshot (${alive.length} phones, 2 s)'),
              ),
              if (_snapshot case final s?) ...[
                const SizedBox(height: 8),
                for (final line in s.summary) Text('• $line'),
                const SizedBox(height: 4),
                for (final r in s.readings) _ReadingCard(r),
              ],
              const Divider(height: 32),
              Text('Cameras', style: theme.textTheme.titleMedium),
              const SizedBox(height: 4),
              Text(cameras.isEmpty
                  ? 'No phone offers its camera yet (it needs camera permission and the app open).'
                  : 'Take a photo with another phone\'s camera, or with every camera at the same moment.'),
              const SizedBox(height: 8),
              if (cameras.isNotEmpty)
                Row(children: [
                  DropdownButton<String>(
                    value: camera,
                    onChanged: idle ? (p) => setState(() => _camera = p) : null,
                    items: [for (final p in cameras) DropdownMenuItem(value: p, child: Text(p))],
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: idle && camera != null
                          ? () => widget.engine.capturePhotos(phone: camera, leadMs: _remoteLeadMs)
                          : null,
                      icon: const Icon(Icons.photo_camera),
                      label: const Text('Take photo'),
                    ),
                  ),
                ]),
              if (cameras.length >= 2)
                FilledButton.icon(
                  onPressed: idle ? () => widget.engine.capturePhotos(leadMs: _syncLeadMs) : null,
                  icon: const Icon(Icons.burst_mode),
                  label: Text('Capture on all ${cameras.length} at the same moment'),
                ),
              if (state.busy == 'Remote camera' || state.busy == 'Synced capture')
                const Padding(padding: EdgeInsets.only(top: 8), child: LinearProgressIndicator()),
              if (_photos case final p?) ...[
                const SizedBox(height: 8),
                if (p.mode == 'synced')
                  Text('Each phone waited 3 s minus half its round trip, so the shots line up. "Late" = its camera took '
                      'longer to open than that.', style: theme.textTheme.bodySmall),
                const SizedBox(height: 4),
                GridView.count(
                  crossAxisCount: p.photos.length == 1 ? 1 : 2,
                  shrinkWrap: true,
                  physics: const NeverScrollableScrollPhysics(),
                  mainAxisSpacing: 8,
                  crossAxisSpacing: 8,
                  childAspectRatio: p.photos.length == 1 ? 1.0 : 0.75,
                  children: [for (final shot in p.photos) _PhotoTile(shot)],
                ),
              ],
              const SizedBox(height: 16),
              Text('Privacy: a phone shows a notice in its timeline every time the mesh uses its microphone or camera. '
                  'The noise reading keeps only the sound level; no audio leaves the phone.',
                  style: theme.textTheme.bodySmall),
            ],
          ),
        );
      },
    );
  }
}

class _ReadingCard extends StatelessWidget {
  const _ReadingCard(this.r);
  final PhoneReading r;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    Widget metric(IconData icon, String text) => Chip(
          visualDensity: VisualDensity.compact,
          avatar: Icon(icon, size: 16),
          label: Text(text, style: const TextStyle(fontSize: 12)),
        );
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(10),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            CircleAvatar(radius: 6, backgroundColor: phoneColor(r.phone)),
            const SizedBox(width: 6),
            Text(r.phone, style: Theme.of(context).textTheme.labelLarge),
          ]),
          const SizedBox(height: 4),
          if (r.missing)
            Text('No answer (left the mesh)', style: TextStyle(color: scheme.error))
          else if (r.error != null)
            Text('Failed: ${r.error}', style: TextStyle(color: scheme.error))
          else
            Wrap(spacing: 6, runSpacing: 4, children: [
              metric(Icons.graphic_eq, r.noiseDbfs == null ? 'no mic' : '${r.noiseDbfs!.round()} dBFS'),
              metric(Icons.light_mode, r.lux == null ? 'no light sensor' : '${r.lux!.round()} lux'),
              metric(Icons.vibration,
                  r.motion == null ? 'no motion sensor' : (r.motion! >= 0.15 ? 'moving (${r.motion!.toStringAsFixed(2)})' : 'still')),
              if (r.battery != null) metric(Icons.battery_std, '${r.battery}%${r.charging == true ? ' charging' : ''}'),
            ]),
        ]),
      ),
    );
  }
}

class _PhotoTile extends StatelessWidget {
  const _PhotoTile(this.shot);
  final PhotoShot shot;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final caption = shot.missing
        ? 'no answer'
        : shot.error != null
            ? 'failed: ${shot.error}'
            : 'late ${shot.lateMs ?? 0} ms · camera opened in ${shot.openMs ?? 0} ms';
    return Card(
      clipBehavior: Clip.antiAlias,
      child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Expanded(
          child: shot.path == null
              ? Container(color: scheme.surfaceContainerHighest, child: const Icon(Icons.no_photography))
              : Image.file(File(shot.path!), fit: BoxFit.cover),
        ),
        Padding(
          padding: const EdgeInsets.all(6),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(children: [
              CircleAvatar(radius: 5, backgroundColor: phoneColor(shot.phone)),
              const SizedBox(width: 4),
              Expanded(child: Text(shot.phone, style: const TextStyle(fontWeight: FontWeight.w600), overflow: TextOverflow.ellipsis)),
            ]),
            Text(caption, style: const TextStyle(fontSize: 11)),
          ]),
        ),
      ]),
    );
  }
}
