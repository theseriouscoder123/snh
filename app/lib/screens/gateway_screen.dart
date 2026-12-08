import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../ui/components.dart';
import '../widgets/common.dart';
import '../widgets/mesh_bar.dart';
import '../widgets/task_chart.dart';
import '../engine/models.dart';
import '../ui/illustrations.dart';

/// Use case B: phones without internet use the one phone that has it. Only phones that currently advertise internet
/// (capability 'fetch') receive these tasks, and only allow-listed HTTPS hosts can be reached.
class GatewayScreen extends StatefulWidget {
  const GatewayScreen({super.key, required this.engine, this.simulated = false});

  final MeshEngine engine;
  final bool simulated;

  @override
  State<GatewayScreen> createState() => _GatewayScreenState();
}

class _Place {
  const _Place(this.name, this.lat, this.lon);
  final String name;
  final double lat, lon;
}

const _places = [
  _Place('Mumbai', 19.076, 72.8777),
  _Place('Delhi', 28.6139, 77.209),
  _Place('Bengaluru', 12.9716, 77.5946),
  _Place('Pune', 18.5204, 73.8567),
];

class _Row {
  _Row(this.label);
  final String label;
  String? phone;
  GatewayOutcome? outcome;
}

class _GatewayScreenState extends State<GatewayScreen> {
  StreamSubscription<JobEvent>? _sub;
  String? _jobId;
  List<_Row> _rows = [];
  List<_Row> _pending = [];
  int? _ms;
  String? _error;

  @override
  void initState() {
    super.initState();
    _sub = widget.engine.jobs.listen(_onEvent);
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  void _onEvent(JobEvent e) {
    switch (e) {
      case JobStarted(kind: 'fetch'):
        setState(() {
          _jobId = e.jobId;
          _rows = _pending;
          _ms = null;
          _error = null;
        });
      case TaskDone(result: final r?) when e.jobId == _jobId && e.taskId < _rows.length:
        setState(() {
          _rows[e.taskId]
            ..phone = e.phone
            ..outcome = GatewayOutcome.fromJson(r);
        });
      case JobDone() when e.jobId == _jobId:
        setState(() => _ms = e.ms);
      case JobFailed() when e.jobId == _jobId:
        setState(() => _error = e.message);
      default:
    }
  }

  void _weather() {
    _pending = [for (final p in _places) _Row('Weather · ${p.name}')];
    widget.engine.gatewayJob([
      for (final p in _places) {'type': 'weather', 'latitude': p.lat, 'longitude': p.lon, 'place': p.name},
    ]);
  }

  void _check() {
    _pending = [for (var i = 1; i <= 5; i++) _Row('Internet check #$i')];
    widget.engine.gatewayJob([for (var i = 0; i < 5; i++) {'type': 'internet_check'}]);
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        final online = state.workers.where((w) => w.hasInternet).toList();
        final idle = state.busy == null;
        final text = Theme.of(context).textTheme;
        return PageScaffold(
          title: 'Shared internet',
          simulated: widget.simulated,
          header: MeshBar(engine: widget.engine, kinds: const {'fetch'}, unit: 'request'),
          children: [
            const FeatureHeader(Art.internet, 'Phones without a connection go online through one that has it.'),
            const SizedBox(height: 8),
            state.role != MeshRole.coordinator
                ? const Notice(
                    tone: Tone.info,
                    icon: Icons.public_rounded,
                    title: 'Requests go through the mesh',
                    body: 'The coordinator hands each request to a phone that has internet.')
                : online.isEmpty
                ? const Notice(
                    tone: Tone.warning,
                    icon: Icons.wifi_off_rounded,
                    title: 'No phone has internet right now',
                    body: 'Requests wait until a phone with internet joins.')
                : Notice(
                    tone: Tone.success,
                    icon: Icons.public_rounded,
                    title: 'Online through ${online.map((w) => w.name).join(', ')}',
                    body: 'Other phones reach the internet through ${online.length == 1 ? 'it' : 'them'}.'),
            const SizedBox(height: 16),
            Row(children: [
              Expanded(
                child: FilledButton.icon(
                    onPressed: idle ? _weather : null, icon: const Icon(Icons.cloud_rounded), label: const Text('Weather ×4')),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: OutlinedButton.icon(
                    onPressed: idle ? _check : null, icon: const Icon(Icons.network_check_rounded), label: const Text('Check ×5')),
              ),
            ]),
            if (_error != null) ...[
              const SizedBox(height: 16),
              Notice(tone: Tone.error, title: 'The job failed', body: _error),
            ],
            if (_ms != null) ...[
              const SizedBox(height: 16),
              Semantics(liveRegion: true, child: Text('All answered in $_ms ms', style: text.titleSmall)),
            ],
            if (_rows.isNotEmpty) ...[
              const SectionHeader('Results', top: 20),
              for (final r in _rows) ...[_ResultTile(r), const SizedBox(height: 8)],
              const SectionHeader('How the mesh shared it', top: 12),
              PhoneShareBar(counts: {
                for (final r in _rows.where((r) => r.phone != null))
                  r.phone!: _rows.where((x) => x.phone == r.phone).length,
              }, total: _rows.length),
              const SizedBox(height: 12),
              JobTaskChart(log: widget.engine.tasks, kinds: const {'fetch'}, label: (s) => 'Request ${s.task + 1}'),
            ],
            const SizedBox(height: 16),
            Text('Weather data by Open-Meteo.com (CC BY 4.0)', style: text.bodySmall),
          ],
        );
      },
    );
  }
}

class _ResultTile extends StatelessWidget {
  const _ResultTile(this.r);
  final _Row r;

  @override
  Widget build(BuildContext context) {
    final o = r.outcome;
    final String detail;
    if (o == null) {
      detail = 'waiting…';
    } else if (!o.ok) {
      detail = 'failed: ${o.error ?? 'HTTP ${o.status}'}';
    } else if (o.temperatureC != null) {
      detail = '${o.temperatureC!.toStringAsFixed(1)} °C · wind ${o.windKmh?.toStringAsFixed(0)} km/h · '
          'humidity ${o.humidity}% · ${o.ms} ms';
    } else {
      detail = 'online (HTTP ${o.status}) · ${o.ms} ms';
    }
    final s = Theme.of(context).colorScheme;
    return Card(
      child: ListTile(
        leading: Container(
          width: 12,
          height: 12,
          decoration: BoxDecoration(color: r.phone == null ? s.outline : phoneColor(r.phone!), borderRadius: BorderRadius.circular(4)),
        ),
        minLeadingWidth: 12,
        title: Text(r.label),
        subtitle: Text(r.phone == null ? detail : '$detail\nvia ${r.phone}'),
        isThreeLine: r.phone != null,
      ),
    );
  }
}
