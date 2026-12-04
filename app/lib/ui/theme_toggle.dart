import 'package:flutter/material.dart';

import 'app_prefs.dart';

/// One tap between dark and light (from "System", it flips whatever is showing now). Settings keeps the full choice.
class ThemeToggleButton extends StatelessWidget {
  const ThemeToggleButton({super.key, required this.prefs});

  final AppPrefs prefs;

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: prefs,
      builder: (context, _) {
        final dark = Theme.of(context).brightness == Brightness.dark;
        return IconButton(
          tooltip: dark ? 'Switch to light theme' : 'Switch to dark theme',
          onPressed: () => prefs.setThemeMode(dark ? ThemeMode.light : ThemeMode.dark),
          icon: AnimatedSwitcher(
            duration: const Duration(milliseconds: 250),
            transitionBuilder: (child, a) => RotationTransition(turns: Tween(begin: 0.75, end: 1.0).animate(a), child: FadeTransition(opacity: a, child: child)),
            child: Icon(dark ? Icons.light_mode_outlined : Icons.dark_mode_outlined, key: ValueKey(dark)),
          ),
        );
      },
    );
  }
}
