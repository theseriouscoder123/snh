import 'package:devicemesh/engine/mesh_engine.dart';
import 'package:devicemesh/engine/models.dart';
import 'package:devicemesh/screens/diagnostics_screen.dart';
import 'package:devicemesh/screens/fractal_screen.dart';
import 'package:devicemesh/screens/gateway_screen.dart';
import 'package:devicemesh/screens/interpreter_screen.dart';
import 'package:devicemesh/screens/onboarding_screen.dart';
import 'package:devicemesh/screens/photo_screen.dart';
import 'package:devicemesh/screens/plugins_screen.dart';
import 'package:devicemesh/screens/sensing_screen.dart';
import 'package:devicemesh/screens/trust_screen.dart';
import 'package:devicemesh/screens/setup_screen.dart';
import 'package:devicemesh/screens/shell.dart';
import 'package:devicemesh/ui/app_prefs.dart';
import 'package:devicemesh/ui/theme.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

/// Renders the main screens at phone size, in both themes and at 100 % and 200 % text size. Any layout overflow fails
/// the test, so large-text (accessibility) breakage is caught without a device.
void main() {
  const methods = MethodChannel('dev.snh26.devicemesh/engine');
  MockStreamHandlerEventSink? jobsSink;

  setUp(() {
    jobsSink = null;
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(methods, (call) async => switch (call.method) {
          'status' => {
              'missingPermissions': <String>[],
              'bluetooth': true,
              'wifi': true,
              'location': true,
              'model': 'Pixel 8',
              'sdk': 37,
            },
          'getUiPrefs' => {'themeMode': 'dark', 'onboarded': true, 'deviceName': 'Pixel'},
          _ => null,
        });
    messenger.setMockStreamHandler(
        const EventChannel('dev.snh26.devicemesh/state'), MockStreamHandler.inline(onListen: (_, _) {}));
    messenger.setMockStreamHandler(
        const EventChannel('dev.snh26.devicemesh/jobs'), MockStreamHandler.inline(onListen: (_, sink) {
          jobsSink = sink;
        }));
  });

  final coordinator = MeshState.fromJson({
    'role': 'COORDINATOR',
    'name': 'Pixel',
    'pairingCode': '482913',
    'requireApproval': true,
    'busy': 'Fractal',
    'workers': [
      {'id': 'p', 'name': 'Pixel', 'status': 'ALIVE', 'inFlight': 1, 'completed': 30, 'cores': 9, 'battery': 41, 'charging': true, 'isLocal': true, 'avgTaskMs': 120, 'kinds': ['mandelbrot', 'label', 'camera']},
      {'id': 'm', 'name': 'Galaxy M04 with a long name', 'status': 'SUSPECT', 'inFlight': 2, 'completed': 12, 'cores': 8, 'battery': 55, 'charging': false, 'kinds': ['mandelbrot']},
      {'id': 'a', 'name': 'A31', 'status': 'ALIVE', 'inFlight': 0, 'completed': 9, 'cores': 8, 'battery': 12, 'charging': false, 'kinds': ['mandelbrot', 'fetch'], 'paused': 'battery 12% is below its 15% floor'},
    ],
    'pendingJoins': [
      {'id': 'n', 'name': 'Tablet', 'verifyCode': '4821', 'cores': 4},
    ],
    'pluginOffers': [
      {'offerId': 1, 'id': 'julia', 'name': 'Julia set', 'version': 1, 'description': 'A fractal the app cannot draw.', 'publisher': 'F1D6-662B-2E7E-6F20', 'trusted': false, 'sharedBy': 'A31', 'bytes': 487},
    ],
    'timeline': [
      {'t': 1.2, 'type': 'join', 'text': 'A31 joined the mesh'},
      {'t': 9.8, 'type': 'error', 'text': 'Galaxy M04 with a long name went quiet: suspect, and its tasks will move'},
    ],
    'pausedReason': 'paused by its owner',
    'myKinds': ['mandelbrot', 'label'],
  });

  final worker = MeshState.fromJson({
    'role': 'WORKER',
    'name': 'M04',
    'workerState': 'AWAITING_APPROVAL',
    'verifyCode': '4821',
    'tasksExecuted': 12,
    'heldResults': 3,
    'heldBytes': 20480,
    'runningTasks': 1,
    'myKinds': ['mandelbrot', 'label', 'stt.hi', 'translate.hi-en', 'plugin.julia'],
  });

  Future<void> pump(WidgetTester tester, Widget page, {required bool dark, required double text}) async {
    tester.view.physicalSize = const Size(1080, 2340);
    tester.view.devicePixelRatio = 2.75; // ~393 x 851 dp, a typical phone
    addTearDown(tester.view.reset);
    await tester.pumpWidget(MaterialApp(
      theme: AppTheme.light(),
      darkTheme: AppTheme.dark(),
      themeMode: dark ? ThemeMode.dark : ThemeMode.light,
      home: MediaQuery.withClampedTextScaling(minScaleFactor: text, maxScaleFactor: text, child: page),
    ));
    await tester.pump(const Duration(milliseconds: 300));
  }

  for (final dark in [true, false]) {
    for (final scale in [1.0, 2.0]) {
      final tag = '${dark ? 'dark' : 'light'}, text ${scale}x';

      testWidgets('coordinator tabs lay out ($tag)', (tester) async {
        final engine = MeshEngine();
        final prefs = AppPrefs();
        await pump(tester, SessionShell(engine: engine, prefs: prefs, state: coordinator), dark: dark, text: scale);
        for (final tab in ['Mesh', 'Activity', 'Settings', 'Home']) {
          await tester.tap(find.text(tab).last);
          await tester.pump(const Duration(milliseconds: 300));
          // Scroll to the end, so every card in the tab is built and laid out.
          await tester.drag(find.byType(Scrollable).last, const Offset(0, -4000));
          await tester.pump(const Duration(milliseconds: 300));
        }
        expect(tester.takeException(), isNull);
      });

      testWidgets('worker tabs lay out ($tag)', (tester) async {
        await pump(tester, SessionShell(engine: MeshEngine(), prefs: AppPrefs(), state: worker), dark: dark, text: scale);
        for (final tab in ['Mesh', 'Activity', 'Settings', 'Home']) {
          await tester.tap(find.text(tab).last);
          await tester.pump(const Duration(milliseconds: 300));
        }
        expect(tester.takeException(), isNull);
      });

      testWidgets('start screen lays out ($tag)', (tester) async {
        final prefs = AppPrefs()..deviceName = 'Pixel';
        await pump(tester, SetupScreen(engine: MeshEngine(), prefs: prefs), dark: dark, text: scale);
        await tester.pump(const Duration(milliseconds: 100));
        await tester.drag(find.byType(Scrollable).first, const Offset(0, -3000));
        await tester.pump(const Duration(milliseconds: 300));
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink()); // stop the 1 s status poll
      });

      testWidgets('feature screens lay out ($tag)', (tester) async {
        final engine = MeshEngine();
        final pages = <String, Widget>{
          'fractal': FractalScreen(engine: engine, simulated: true),
          'interpreter': InterpreterScreen(engine: engine),
          'photo': PhotoScreen(engine: engine),
          'gateway': GatewayScreen(engine: engine),
          'sensing': SensingScreen(engine: engine),
          'plugins': PluginsScreen(engine: engine, initial: coordinator),
          'trust': TrustScreen(engine: engine, initial: coordinator),
          'diagnostics': DiagnosticsScreen(engine: engine),
        };
        for (final MapEntry(key: name, value: page) in pages.entries) {
          await pump(tester, page, dark: dark, text: scale);
          final scrollables = find.byType(Scrollable);
          if (scrollables.evaluate().isNotEmpty) {
            await tester.drag(scrollables.first, const Offset(0, -4000));
            await tester.pump(const Duration(milliseconds: 300));
          }
          expect(tester.takeException(), isNull, reason: name);
        }
      });

      testWidgets('welcome lays out ($tag)', (tester) async {
        await pump(tester, OnboardingScreen(engine: MeshEngine(), prefs: AppPrefs()), dark: dark, text: scale);
        await tester.pump(const Duration(milliseconds: 100));
        expect(find.text('Continue'), findsOneWidget);
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox.shrink());
      });
    }
  }
}
