import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'engine/mesh_engine.dart';
import 'engine/models.dart';
import 'screens/onboarding_screen.dart';
import 'screens/setup_screen.dart';
import 'screens/shell.dart';
import 'ui/app_prefs.dart';
import 'ui/brand.dart';
import 'ui/session_overlays.dart';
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
  DeviceMeshApp({super.key, required this.engine, required this.prefs});

  final MeshEngine engine;
  final AppPrefs prefs;

  /// The overlays above every page open pages (chat, player) and close them all when the mesh is closed.
  final _navigator = GlobalKey<NavigatorState>();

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
        navigatorKey: _navigator,
        home: _Root(engine: engine, prefs: prefs),
        // On every screen: the "in use" bar (feature #9), chat banner, now-playing bar and the mesh-closed redirect.
        builder: (context, child) => SessionOverlays(engine: engine, navigator: _navigator, child: child!),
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
