import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'engine/mesh_engine.dart';
import 'engine/models.dart';
import 'screens/onboarding_screen.dart';
import 'screens/setup_screen.dart';
import 'screens/shell.dart';
import 'screens/trust_screen.dart';
import 'ui/app_prefs.dart';
import 'ui/brand.dart';
import 'ui/theme.dart';

void main() {
  // Needed before main() touches a platform channel (JobHistory starts listening right away).
  WidgetsFlutterBinding.ensureInitialized();
  _registerFontLicences();
  final engine = MeshEngine();
  engine.history; // start recording jobs from app start
  engine.tasks; // and every task, for the live task chart (feature #8)
  final prefs = AppPrefs()..load();
  runApp(DeviceMeshApp(engine: engine, prefs: prefs));
}

/// The bundled fonts' licences, shown on the open-source licences page (Settings → About).
void _registerFontLicences() {
  LicenseRegistry.addLicense(() async* {
    yield LicenseEntryWithLineBreaks(['Manrope'], await rootBundle.loadString('assets/fonts/OFL-Manrope.txt'));
    yield LicenseEntryWithLineBreaks(['Roboto Mono'], await rootBundle.loadString('assets/fonts/LICENSE-RobotoMono.txt'));
  });
}

class DeviceMeshApp extends StatelessWidget {
  const DeviceMeshApp({super.key, required this.engine, required this.prefs});

  final MeshEngine engine;
  final AppPrefs prefs;

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: prefs,
      builder: (context, _) => MaterialApp(
        title: kAppName,
        debugShowCheckedModeBanner: false,
        theme: AppTheme.light(),
        darkTheme: AppTheme.dark(),
        themeMode: prefs.themeMode,
        home: _Root(engine: engine, prefs: prefs),
        // Feature #9: on every screen, a red bar while the mesh is using this phone's microphone or camera.
        builder: (context, child) => StreamBuilder<MeshState>(
          stream: engine.states,
          builder: (context, snap) {
            final inUse = snap.data?.inUse ?? const <String>[];
            if (inUse.isEmpty) return child!;
            return Column(children: [
              SafeArea(bottom: false, child: InUseBanner(inUse)),
              // The bar already covers the status bar area: the screen below shouldn't pad for it again.
              Expanded(child: MediaQuery.removePadding(context: context, removeTop: true, child: child!)),
            ]);
          },
        ),
      ),
    );
  }
}

/// Welcome on first launch, then the start screen until a session is running, then the session tabs. Driven by the
/// engine's state stream, so the UI stays right even if the activity is recreated while the native session runs.
class _Root extends StatelessWidget {
  const _Root({required this.engine, required this.prefs});

  final MeshEngine engine;
  final AppPrefs prefs;

  @override
  Widget build(BuildContext context) {
    if (!prefs.loaded) return const Scaffold(body: SizedBox.shrink());
    return StreamBuilder<MeshState>(
      stream: engine.states,
      builder: (context, snap) {
        final state = snap.data ?? const MeshState();
        final Widget page = state.running
            ? SessionShell(engine: engine, prefs: prefs, state: state)
            : prefs.onboarded
                ? SetupScreen(engine: engine, prefs: prefs)
                : OnboardingScreen(engine: engine, prefs: prefs);
        return AnimatedSwitcher(duration: const Duration(milliseconds: 250), child: KeyedSubtree(key: ValueKey(page.runtimeType), child: page));
      },
    );
  }
}
