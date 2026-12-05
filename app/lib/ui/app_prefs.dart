import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../engine/saved_group.dart';

/// App-level preferences: theme, whether the welcome was completed, and this phone's name. Stored natively
/// (Android SharedPreferences via the engine channel), so no extra package is needed.
class AppPrefs extends ChangeNotifier {
  AppPrefs({MethodChannel? channel}) : _ch = channel ?? const MethodChannel('dev.snh26.devicemesh/engine');

  final MethodChannel _ch;

  /// Dark is the designed default.
  ThemeMode themeMode = ThemeMode.dark;
  bool onboarded = false;
  String? deviceName;

  /// Feature #10: the number this phone's Relay messages are texted to (family / base camp). Stays on this phone.
  String relayTo = '';

  /// Persistent groups: the last real group this phone started or joined (app-private storage only).
  SavedGroup? savedGroup;
  bool loaded = false;

  Future<void> load() async {
    try {
      final m = await _ch.invokeMapMethod<String, Object?>('getUiPrefs') ?? const {};
      themeMode = switch (m['themeMode']) { 'light' => ThemeMode.light, 'system' => ThemeMode.system, _ => ThemeMode.dark };
      onboarded = m['onboarded'] as bool? ?? false;
      deviceName = m['deviceName'] as String?;
      relayTo = m['relayTo'] as String? ?? '';
      savedGroup = SavedGroup.decode(m['savedGroup'] as String?);
    } on MissingPluginException {
      // Tests / non-Android: keep the defaults.
    }
    loaded = true;
    notifyListeners();
  }

  Future<void> setThemeMode(ThemeMode m) async {
    themeMode = m;
    notifyListeners();
    await _set('themeMode', m.name);
  }

  Future<void> setDeviceName(String name) async {
    deviceName = name;
    notifyListeners();
    await _set('deviceName', name);
  }

  Future<void> setRelayTo(String number) async {
    relayTo = number;
    notifyListeners();
    await _set('relayTo', number);
  }

  /// Null forgets the group.
  Future<void> setSavedGroup(SavedGroup? g) async {
    savedGroup = g;
    notifyListeners();
    await _set('savedGroup', g?.encode());
  }

  Future<void> completeOnboarding() async {
    onboarded = true;
    notifyListeners();
    await _set('onboarded', true);
  }

  Future<void> _set(String key, Object? value) async {
    try {
      await _ch.invokeMethod('setUiPref', {'key': key, 'value': value});
    } on MissingPluginException {
      // Tests: nothing to persist to.
    }
  }
}
