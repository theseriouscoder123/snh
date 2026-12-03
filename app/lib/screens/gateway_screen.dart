import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../widgets/common.dart';
import '../widgets/task_chart.dart';
import '../engine/models.dart';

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
    return Scaffold(
      appBar: AppBar(
        title: const Text('Shared internet'),
        bottom: widget.simulated ? const PreferredSize(preferredSize: Size.fromHeight(30), child: SimulatedBanner()) : null,
      ),
      body: StreamBuilder<MeshState>(
        stream: widget.engine.states,
        builder: (context, snap) {
          final state = snap.data ?? const MeshState();
          final online = state.workers.where((w) => w.hasInternet).toList();
          final idle = state.busy == null;
          return ListView(
            padding: const EdgeInsets.all(16),
            children: [
              const Text('Phones without internet send small requests through a phone that has it. '
                  'Only allow-listed services can be reached, so the gateway phone is never an open proxy.'),
              const SizedBox(height: 12),
              Card(
                child: ListTile(
                  leading: Icon(online.isEmpty ? Icons.wifi_off : Icons.wifi,
                      color: online.isEmpty ? Theme.of(context).colorScheme.error : Colors.green),
                  title: Text(online.isEmpty
                      ? 'No phone in the mesh has internet right now'
                      : 'Internet via: ${online.map((w) => w.name).join(', ')}'),
                  subtitle: online.isEmpty ? const Text('Requests will wait until a phone with internet joins.') : null,
                ),
              ),
              const SizedBox(height: 8),
              Wrap(spacing: 8, children: [
                FilledButton.icon(
                    onPressed: idle ? _weather : null, icon: const Icon(Icons.cloud), label: const Text('Weather, 4 cities')),
                OutlinedButton.icon(
                    onPressed: idle ? _check : null, icon: const Icon(Icons.network_check), label: const Text('Internet check ×5')),
              ]),
              const SizedBox(height: 12),
              if (_error != null) Text('Failed: $_error', style: TextStyle(color: Theme.of(context).colorScheme.error)),
              if (_ms != null) Text('All answered in $_ms ms'),
              if (_rows.isNotEmpty) ...[
                const SizedBox(height: 6),
                PhoneShareBar(counts: {
                  for (final r in _rows.where((r) => r.phone != null))
                    r.phone!: _rows.where((x) => x.phone == r.phone).length,
                }, total: _rows.length),
              ],
              for (final r in _rows) _ResultTile(r),
              JobTaskChart(log: widget.engine.tasks, kinds: const {'fetch'}, label: (s) => 'Request ${s.task + 1}'),
              const SizedBox(height: 16),
              Text('Weather data by Open-Meteo.com (CC BY 4.0)', style: Theme.of(context).textTheme.bodySmall),
            ],
          );
        },
      ),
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
    return Card(
      child: ListTile(
        leading: CircleAvatar(backgroundColor: r.phone == null ? Colors.grey : phoneColor(r.phone!)),
        title: Text(r.label),
        subtitle: Text(r.phone == null ? detail : '$detail\nvia ${r.phone}'),
        isThreeLine: r.phone != null,
      ),
    );
  }
}
