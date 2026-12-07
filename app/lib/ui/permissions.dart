import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import 'brand.dart';
import 'components.dart';

/// What each permission group is for, in the words the user sees.
/// Only Nearby is essential (asked at onboarding); notifications are recommended there; everything else is asked the
/// first time a feature needs it, or from Settings > Permissions.
class PermInfo {
  const PermInfo(this.title, this.why, this.icon, {this.essential = false});

  final String title;
  final String why;
  final IconData icon;
  final bool essential;
}

const permInfo = <String, PermInfo>{
  'nearby': PermInfo('Nearby devices', 'Finds and connects to the phones around you. Needed for any mesh.',
      Icons.bluetooth_searching_rounded, essential: true),
  'notifications': PermInfo('Notifications', 'Shows that $kAppName is running while the screen is off. Recommended.',
      Icons.notifications_outlined),
  'microphone': PermInfo('Microphone', 'Lets this phone listen for the interpreter and measure noise for sensing.',
      Icons.mic_none_rounded),
  'camera': PermInfo('Camera', 'Take photos for triage or scanning, and lend this camera to sensing.',
      Icons.photo_camera_outlined),
  'sms': PermInfo('Send SMS', 'Relay: lets this phone text check-ins for the group when it has signal.',
      Icons.sms_outlined),
  'location': PermInfo('Location', 'Relay: adds where you are to a check-in or SOS.', Icons.place_outlined),
};

/// One permission with its state and the right button: Allow (a prompt will show) or Settings (refused for good).
class PermissionRow extends StatelessWidget {
  const PermissionRow({super.key, required this.group, required this.state, required this.engine, this.onChanged});

  final String group;
  final PermState state;
  final MeshEngine engine;

  /// Called after the user tapped Allow / Settings (to re-check sooner).
  final VoidCallback? onChanged;

  @override
  Widget build(BuildContext context) {
    final info = permInfo[group]!;
    final ok = state == PermState.granted;
    final color = toneAccent(context, ok ? Tone.success : (info.essential ? Tone.warning : Tone.neutral));
    return ListTile(
      leading: Icon(ok ? Icons.check_circle_rounded : info.icon, color: color),
      title: Text(info.essential ? '${info.title} · essential' : info.title),
      subtitle: Text(ok ? 'Allowed' : (state == PermState.blocked ? 'Turned off. Allow it in Android settings.' : info.why)),
      trailing: ok
          ? null
          : FilledButton.tonal(
              onPressed: () async {
                if (state == PermState.blocked) {
                  await engine.openAppSettings();
                } else {
                  await engine.requestPermissions(group);
                }
                onChanged?.call();
              },
              child: Text(state == PermState.blocked ? 'Settings' : 'Allow'),
            ),
    );
  }
}

/// Every permission the app uses, each with its own button (Settings tab).
class PermissionsCard extends StatefulWidget {
  const PermissionsCard({super.key, required this.engine, this.groups, this.onlyMissing = false, this.framed = true});

  final MeshEngine engine;

  /// Which groups to list (default: all of them).
  final List<String>? groups;

  /// Hide the ones already allowed (and show nothing when all are).
  final bool onlyMissing;

  /// In its own card (Settings) or bare, inside another card.
  final bool framed;

  @override
  State<PermissionsCard> createState() => _PermissionsCardState();
}

class _PermissionsCardState extends State<PermissionsCard> with WidgetsBindingObserver {
  DeviceStatus? _status;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  // The permission prompt and Android settings both pause the app: re-check when it comes back.
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    final s = await widget.engine.status();
    if (mounted) setState(() => _status = s);
  }

  @override
  Widget build(BuildContext context) {
    final st = _status;
    if (st == null) return widget.framed ? const AppCard(child: SizedBox(height: 48)) : const SizedBox.shrink();
    final rows = [
      for (final e in st.permissions.entries)
        if (permInfo.containsKey(e.key) &&
            (widget.groups?.contains(e.key) ?? true) &&
            !(widget.onlyMissing && e.value == PermState.granted))
          PermissionRow(group: e.key, state: e.value, engine: widget.engine, onChanged: _refresh),
    ];
    if (!widget.framed) return Column(children: rows);
    return AppCard(padding: const EdgeInsets.symmetric(vertical: 6), child: Column(children: rows));
  }
}

/// Asks for [group] at the moment a feature needs it. Returns true once it's allowed.
/// Refused for good → explains and offers Android settings instead (Android won't show the prompt again).
Future<bool> ensurePermission(BuildContext context, MeshEngine engine, String group) async {
  final before = (await engine.status()).permissions[group];
  if (before == null || before == PermState.granted) return true; // null: not a runtime permission on this Android
  if (!context.mounted) return false;
  final info = permInfo[group]!;
  if (before == PermState.blocked) {
    final open = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        icon: Icon(info.icon),
        title: Text('${info.title} is off'),
        content: Text('${info.why}\n\nAndroid won\'t ask again, so allow it in the app\'s settings.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Not now')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Open settings')),
        ],
      ),
    );
    if (open == true) await engine.openAppSettings();
    return false;
  }
  // The answer isn't returned by the platform call: wait for the prompt to close (the app resumes), then re-check.
  final resumed = Completer<void>();
  var paused = false;
  final listener = AppLifecycleListener(
    onInactive: () => paused = true,
    onResume: () {
      if (paused && !resumed.isCompleted) resumed.complete();
    },
  );
  await engine.requestPermissions(group);
  // If Android shows no prompt at all (refused, or blocked as a restricted setting), don't wait for one.
  final prompt = Future<void>.delayed(const Duration(milliseconds: 1500)).then((_) => paused ? resumed.future : null);
  await prompt.timeout(const Duration(seconds: 60), onTimeout: () {});
  listener.dispose();
  return (await engine.status()).permissions[group] == PermState.granted;
}
