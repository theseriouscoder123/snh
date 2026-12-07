import 'package:devicemesh/engine/mesh_engine.dart';
import 'package:devicemesh/engine/models.dart';
import 'package:devicemesh/engine/saved_group.dart';
import 'package:devicemesh/screens/chat_screen.dart';
import 'package:devicemesh/screens/diagnostics_screen.dart';
import 'package:devicemesh/screens/docscan_screen.dart';
import 'package:devicemesh/screens/fractal_screen.dart';
import 'package:devicemesh/screens/gateway_screen.dart';
import 'package:devicemesh/screens/interpreter_screen.dart';
import 'package:devicemesh/screens/media/shrink_screen.dart';
import 'package:devicemesh/screens/media/transcribe_screen.dart';
import 'package:devicemesh/screens/media/video_screen.dart';
import 'package:devicemesh/screens/onboarding_screen.dart';
import 'package:devicemesh/screens/photo_screen.dart';
import 'package:devicemesh/screens/plugins_screen.dart';
import 'package:devicemesh/screens/relay_screen.dart';
import 'package:devicemesh/screens/sensing_screen.dart';
import 'package:devicemesh/screens/trust_screen.dart';
import 'package:devicemesh/screens/setup_screen.dart';
import 'package:devicemesh/screens/shell.dart';
import 'package:devicemesh/screens/speakers_screen.dart';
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
              // Every state of the permission rows: allowed, can ask, refused for good.
              'permissions': {
                'nearby': 'granted',
                'notifications': 'ask',
                'microphone': 'granted', // the interpreter asks for it on open
                'camera': 'blocked',
                'sms': 'ask',
                'location': 'ask',
              },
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

  // Synced speakers: the coordinator with a track playing and two phones reporting (one long name).
  final speakerState = MeshState.fromJson({
    'role': 'COORDINATOR',
    'name': 'Pixel',
    'simulated': true,
    'speakers': {
      'state': 'playing', 'synced': true, 'playing': true, 'errorMs': 3, 'seeks': 1,
      'track': {'id': 'a1', 'name': 'Metronome (120 bpm)', 'durationMs': 30000, 'from': 'Pixel'},
      'phones': [
        {'name': 'Galaxy M04 with a long name', 'state': 'playing', 'errorMs': -12, 'syncBoundMs': 9, 'ageS': 1},
        {'name': 'A31', 'state': 'playing', 'errorMs': 61, 'syncBoundMs': 22, 'ageS': 1},
      ],
    },
  });

  // Feature #10: every message state, positions, a long phone name and simulated signal switches.
  final now = DateTime.now().millisecondsSinceEpoch;
  final relayState = MeshState.fromJson({
    'role': 'COORDINATOR',
    'name': 'Pixel',
    'simulated': true,
    'relay': {
      'messages': [
        {'id': '1', 'from': 'Galaxy M04 with a long name', 'kind': 'sos', 'text': 'Twisted ankle near the stream, need help getting down', 'state': 'sending', 'via': 'Sim-Fast', 'attempts': 2, 'at': now, 'note': "Sim-Mid couldn't send it: no signal"},
        {'id': '2', 'from': 'Pixel', 'kind': 'checkin', 'text': '', 'state': 'waiting', 'attempts': 0, 'at': now},
        {'id': '3', 'from': 'A31', 'kind': 'checkin', 'text': 'Reached the ridge', 'state': 'sent', 'via': 'Sim-Fast', 'attempts': 1, 'at': now},
        {'id': '4', 'from': 'Pixel', 'kind': 'checkin', 'text': '', 'state': 'unposted', 'attempts': 0, 'at': now},
      ],
      'positions': [
        {'phone': 'Pixel', 'lat': 18.52041, 'lon': 73.85674, 'accuracyM': 12, 'at': now},
        {'phone': 'Galaxy M04 with a long name', 'lat': 18.52101, 'lon': 73.85690, 'accuracyM': 40, 'at': now - 300000},
      ],
      'senders': ['Sim-Fast'],
      'sender': true,
      'smsPermitted': true,
      'locationPermitted': true,
      'inService': false,
      'hasTelephony': true,
      'canText': false,
      'simSignal': {'Sim-Fast': true, 'Sim-Mid': false, 'Sim-Slow': false},
    },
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
        final prefs = AppPrefs()
          ..deviceName = 'Pixel'
          ..savedGroup = const SavedGroup(code: '482913', role: MeshRole.coordinator, mesh: 'Pixel', extendedRange: true);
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
          'docscan': DocScanScreen(engine: engine, simulated: true),
          'interpreter': InterpreterScreen(engine: engine),
          'photo': PhotoScreen(engine: engine),
          'gateway': GatewayScreen(engine: engine),
          'sensing': SensingScreen(engine: engine),
          'plugins': PluginsScreen(engine: engine, initial: coordinator),
          'trust': TrustScreen(engine: engine, initial: coordinator),
          'diagnostics': DiagnosticsScreen(engine: engine),
          'relay': RelayScreen(engine: engine, prefs: AppPrefs()..relayTo = '+91 98000 00000', simulated: true, initial: relayState),
          'chat': ChatScreen(engine: engine),
          'speakers': SpeakersScreen(engine: engine, initial: speakerState),
          'speakers-worker': SpeakersScreen(engine: engine, initial: const MeshState()),
          'relay-empty': RelayScreen(engine: engine, prefs: AppPrefs(), initial: const MeshState()),
          'shrink': ShrinkScreen(engine: engine, simulated: true),
          'transcribe': TranscribeScreen(engine: engine, simulated: true),
          'video': VideoScreen(engine: engine, simulated: true),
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

      testWidgets('photo triage results lay out ($tag)', (tester) async {
        await pump(tester, PhotoScreen(engine: MeshEngine(), initialPhotos: const ['/none/a.jpg', '/none/b.jpg', '/none/c.jpg']),
            dark: dark, text: scale);
        await tester.pump();
        expect(jobsSink, isNotNull, reason: 'the screen listens to job events');
        await tester.tap(find.text('Triage 3 photos'));
        await tester.pump();
        expect(find.text('Blurring faces…'), findsOneWidget);
        jobsSink!.success({
          'type': 'prepared', 'jobId': 'photos', 'blurred': true,
          'photos': [for (final (i, f) in [(0, 2), (1, 0), (2, 0)]) {'path': '/none/sent-$i.jpg', 'faces': f}],
        });
        jobsSink!.success({'type': 'start', 'jobId': 'p1', 'kind': 'label', 'total': 3});
        const results = [
          ('Galaxy M04 with a long name', '{"labels":[{"text":"Smoke","confidence":0.91},{"text":"Building","confidence":0.7}],"text":"","ms":420}', 'URGENT', ['Smoke', '2 people visible']),
          ('A31', '{"labels":[{"text":"Road","confidence":0.88}],"text":"ROAD CLOSED due to flooding near the river bridge","ms":310}', 'HIGH', ['"ROAD CLOSED" sign', '"FLOOD" sign']),
          ('Pixel', '{"labels":[{"text":"Sky","confidence":0.8}],"text":"","ms":120}', 'NORMAL', <String>[]),
        ];
        for (final (i, (phone, json, priority, reasons)) in results.indexed) {
          jobsSink!.success({'type': 'task', 'jobId': 'p1', 'taskId': i, 'phone': phone, 'result': json,
            'priority': priority, 'reasons': reasons, 'stage': 0, 'kind': 'label', 'computeMs': 100, 'endMs': 500 + i});
        }
        jobsSink!.success({'type': 'triage', 'jobId': 'p1', 'report': 'Photo triage: 3 photos'});
        jobsSink!.success({'type': 'done', 'jobId': 'p1', 'kind': 'label', 'ms': 1900, 'byPhone': {'A31': 1}});
        // Platform-channel events are delivered on the real event loop, outside the test's fake clock.
        await tester.runAsync(() => Future<void>.delayed(const Duration(milliseconds: 50)));
        await tester.pump();
        final list = find.byType(Scrollable).first;
        await tester.scrollUntilVisible(find.text('2 photos need attention'), 200, scrollable: list);
        // Worst first: the urgent photo's reasons, then the high one, then the plain photo.
        await tester.scrollUntilVisible(find.text('Smoke · 2 people visible'), 200, scrollable: list);
        await tester.scrollUntilVisible(find.textContaining('Photo 3 · Pixel'), 200, scrollable: list);
        final urgent = find.text('Smoke · 2 people visible');
        if (urgent.evaluate().isNotEmpty) { // at 2x text it has scrolled out of the built range
          expect(tester.getTopLeft(urgent).dy < tester.getTopLeft(find.textContaining('Photo 3 · Pixel')).dy, isTrue);
        }
        expect(tester.takeException(), isNull);
      });

      testWidgets('onboarding name and permissions lay out ($tag)', (tester) async {
        await pump(tester, OnboardingScreen(engine: MeshEngine(), prefs: AppPrefs()), dark: dark, text: scale);
        for (var i = 0; i < 2; i++) {
          await tester.tap(find.byType(FilledButton).last);
          await tester.pump(const Duration(milliseconds: 400));
          expect(tester.takeException(), isNull);
        }
        await tester.pumpWidget(const SizedBox.shrink());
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

  // Bug from the 4 Dec phone check: clearing the name refilled it with the phone's model on the next status poll.
  testWidgets('a cleared phone name stays empty and blocks Get started', (tester) async {
    await tester.pumpWidget(MaterialApp(theme: AppTheme.dark(), home: OnboardingScreen(engine: MeshEngine(), prefs: AppPrefs())));
    await tester.pump(const Duration(milliseconds: 100));
    for (var i = 0; i < 2; i++) {
      await tester.tap(find.text('Continue'));
      await tester.pumpAndSettle(const Duration(milliseconds: 100));
    }
    final field = find.byType(TextField);
    expect(field, findsOneWidget);
    expect(tester.widget<TextField>(field).controller!.text, 'Pixel8');
    await tester.enterText(field, '');
    await tester.pump(const Duration(milliseconds: 2500)); // two status polls
    expect(tester.widget<TextField>(field).controller!.text, '');
    final getStarted = find.widgetWithText(FilledButton, 'Get started');
    expect(tester.widget<FilledButton>(getStarted).onPressed, isNull);
    expect(find.text('Give this phone a name to continue'), findsOneWidget);
    await tester.enterText(field, 'Kitchen');
    await tester.pump();
    expect(tester.widget<FilledButton>(getStarted).onPressed, isNotNull);
    await tester.pumpWidget(const SizedBox.shrink());
  });
}
