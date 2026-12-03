import 'package:flutter/material.dart';

import 'engine/mesh_engine.dart';
import 'engine/models.dart';
import 'screens/session_screen.dart';
import 'screens/setup_screen.dart';

void main() {
  // Needed before main() touches a platform channel (JobHistory starts listening right away).
  WidgetsFlutterBinding.ensureInitialized();
  final engine = MeshEngine();
  engine.history; // start recording jobs from app start
  engine.tasks; // and every task, for the live task chart (feature #8)
  runApp(DeviceMeshApp(engine: engine));
}

class DeviceMeshApp extends StatelessWidget {
  const DeviceMeshApp({super.key, required this.engine});

  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'DeviceMesh',
      theme: ThemeData(colorSchemeSeed: Colors.teal, useMaterial3: true),
      darkTheme: ThemeData(colorSchemeSeed: Colors.teal, brightness: Brightness.dark, useMaterial3: true),
      home: _Root(engine: engine),
    );
  }
}

/// Shows setup until a session is running, then the session screen. Driven purely by the engine's state stream,
/// so the UI stays correct even if the activity is recreated while the native session keeps running.
class _Root extends StatelessWidget {
  const _Root({required this.engine});

  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: engine.states,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        return state.running ? SessionScreen(engine: engine, state: state) : SetupScreen(engine: engine);
      },
    );
  }
}
