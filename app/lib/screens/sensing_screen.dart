import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import '../ui/permissions.dart';
import '../ui/illustrations.dart';
import '../widgets/mesh_bar.dart';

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
        return PageScaffold(
          title: 'Sensing',
          header: MeshBar(engine: widget.engine),
          simulated: widget.simulated,
            children: [
              const FeatureHeader(Art.sensing, 'Read sound, light and motion from every phone at the same moment.'),
              const SectionHeader('Room snapshot', top: 12),
              FilledButton.icon(
                onPressed: idle && alive.isNotEmpty
                    ? () async {
                        // Noise needs the mic: asked the first time (the snapshot still runs without it).
                        await ensurePermission(context, widget.engine, 'microphone');
                        widget.engine.roomSnapshot();
                      }
                    : null,
                icon: state.busy == 'Room snapshot'
                    ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.sensors),
                label: Text('Take a room snapshot (${alive.length} phones, 2 s)'),
              ),
              if (_snapshot case final s?) ...[
                const SizedBox(height: 16),
                Semantics(
                  liveRegion: true,
                  child: AppCard(
                    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Text('Summary', style: theme.textTheme.titleSmall),
                      const SizedBox(height: 6),
                      for (final line in s.summary)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 4),
                          child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                            Icon(Icons.arrow_right_rounded, size: 20, color: theme.colorScheme.primary),
                            Expanded(child: Text(line, style: theme.textTheme.bodyMedium)),
                          ]),
                        ),
                    ]),
                  ),
                ),
                const SizedBox(height: 10),
                for (final r in s.readings) ...[_ReadingCard(r), const SizedBox(height: 8)],
              ],
              PermissionsCard(engine: widget.engine, groups: const ['camera'], onlyMissing: true),
              SectionHeader('Cameras',
                  subtitle: cameras.isEmpty
                      ? 'No phone offers its camera yet (it needs camera permission and the app open).'
                      : 'Take a photo with another phone\'s camera, or with every camera at the same moment.'),
              if (cameras.isNotEmpty)
                Row(children: [
                  Expanded(
                    child: DropdownButtonFormField<String>(
                      initialValue: camera,
                      style: theme.textTheme.bodyMedium,
                      decoration: const InputDecoration(labelText: 'Camera'),
                      onChanged: idle ? (p) => setState(() => _camera = p) : null,
                      items: [for (final p in cameras) DropdownMenuItem(value: p, child: Text(p))],
                    ),
                  ),
                  const SizedBox(width: 10),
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
              if (cameras.length >= 2) ...[
                const SizedBox(height: 10),
                FilledButton.icon(
                  onPressed: idle ? () => widget.engine.capturePhotos(leadMs: _syncLeadMs) : null,
                  icon: const Icon(Icons.burst_mode),
                  label: Text('Capture on all ${cameras.length} at once'),
                ),
              ],
              if (state.busy == 'Remote camera' || state.busy == 'Synced capture')
                const Padding(padding: EdgeInsets.only(top: 8), child: LinearProgressIndicator()),
              if (_photos case final p?) ...[
                const SizedBox(height: 8),
                if (p.mode == 'synced')
                  Text('Shots are lined up using each phone\'s round-trip time.', style: theme.textTheme.bodySmall),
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
              const SizedBox(height: 20),
              const Notice(
                tone: Tone.info,
                icon: Icons.privacy_tip_outlined,
                title: 'Privacy',
                body: 'Phones always show when their mic or camera is in use. No audio is recorded or sent.',
              ),
            ],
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
    Widget metric(IconData icon, String text) => StatusPill(text, icon: icon);
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Container(width: 12, height: 12, decoration: BoxDecoration(color: phoneColor(r.phone), borderRadius: BorderRadius.circular(4))),
            const SizedBox(width: 8),
            Text(r.phone, style: Theme.of(context).textTheme.titleSmall),
          ]),
          const SizedBox(height: 10),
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
              Container(width: 10, height: 10, decoration: BoxDecoration(color: phoneColor(shot.phone), borderRadius: BorderRadius.circular(3))),
              const SizedBox(width: 6),
              Expanded(child: Text(shot.phone, style: const TextStyle(fontWeight: FontWeight.w600), overflow: TextOverflow.ellipsis)),
            ]),
            Text(caption, style: Theme.of(context).textTheme.bodySmall),
          ]),
        ),
      ]),
    );
  }
}
