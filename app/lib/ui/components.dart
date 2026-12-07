import 'package:flutter/material.dart';
import 'package:flutter/semantics.dart';

import 'theme.dart';

/// Shared building blocks. Spacing scale: 4 / 8 / 12 / 16 / 20 / 24 / 32.
const double kPagePadding = 20;

/// What a status means, independent of the colour used to show it. Status is never shown by colour alone:
/// every [Tone] use also carries an icon and/or words.
enum Tone { neutral, primary, success, warning, error, info }

/// (background, foreground) for a tone, from the theme.
(Color, Color) toneColors(BuildContext context, Tone tone) {
  final s = Theme.of(context).colorScheme;
  final t = MeshTokens.of(context);
  return switch (tone) {
    Tone.neutral => (s.surfaceContainerHighest, s.onSurfaceVariant),
    Tone.primary => (s.primaryContainer, s.onPrimaryContainer),
    Tone.success => (t.successContainer, t.onSuccessContainer),
    Tone.warning => (t.warningContainer, t.onWarningContainer),
    Tone.error => (s.errorContainer, s.onErrorContainer),
    Tone.info => (s.tertiaryContainer, s.onTertiaryContainer),
  };
}

/// The strong colour of a tone (icons, dots, chart marks).
Color toneAccent(BuildContext context, Tone tone) {
  final s = Theme.of(context).colorScheme;
  final t = MeshTokens.of(context);
  return switch (tone) {
    Tone.neutral => s.onSurfaceVariant,
    Tone.primary => s.primary,
    Tone.success => t.success,
    Tone.warning => t.warning,
    Tone.error => s.error,
    Tone.info => s.tertiary,
  };
}

/// Standard page: app bar, the simulator banner when needed, then padded scrolling content.
class PageScaffold extends StatelessWidget {
  const PageScaffold({
    super.key,
    required this.title,
    required this.children,
    this.simulated = false,
    this.actions,
    this.bottomBar,
    this.header,
  });

  final String title;
  final List<Widget> children;
  final bool simulated;
  final List<Widget>? actions;

  /// A pinned action area (e.g. the main "Run" button), kept above the system navigation.
  final Widget? bottomBar;

  /// Pinned under the title, above the scrolling content: the mesh strip (MeshBar) on feature screens.
  final Widget? header;

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: Text(title), actions: actions),
      body: Column(children: [
        if (simulated) const SimulatedBanner(),
        ?header,
        Expanded(
          child: ListView(
            padding: const EdgeInsets.fromLTRB(kPagePadding, 8, kPagePadding, 32),
            children: children,
          ),
        ),
      ]),
      bottomNavigationBar: bottomBar == null
          ? null
          : SafeArea(
              top: false,
              child: Container(
                padding: const EdgeInsets.fromLTRB(kPagePadding, 12, kPagePadding, 12),
                decoration: BoxDecoration(
                  color: Theme.of(context).colorScheme.surface,
                  border: Border(top: BorderSide(color: Theme.of(context).colorScheme.outlineVariant)),
                ),
                child: bottomBar,
              ),
            ),
    );
  }
}

/// Shown on every screen of a simulator session, so a recording can never pass simulated phones off as real ones.
class SimulatedBanner extends StatelessWidget {
  const SimulatedBanner({super.key});

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Semantics(
      container: true,
      label: 'Simulator. The other phones and the links between them are simulated on this phone. Times are not real measurements.',
      excludeSemantics: true,
      child: Container(
        width: double.infinity,
        color: s.tertiaryContainer,
        padding: const EdgeInsets.symmetric(horizontal: kPagePadding, vertical: 8),
        child: Row(children: [
          Icon(Icons.science_outlined, size: 18, color: s.onTertiaryContainer),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              'Simulator · virtual phones, times aren\'t real measurements',
              style: Theme.of(context).textTheme.labelMedium?.copyWith(color: s.onTertiaryContainer),
            ),
          ),
        ]),
      ),
    );
  }
}

/// A section title with optional supporting text and a trailing action.
class SectionHeader extends StatelessWidget {
  const SectionHeader(this.title, {super.key, this.subtitle, this.action, this.top = 28});

  final String title;
  final String? subtitle;
  final Widget? action;
  final double top;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: EdgeInsets.only(top: top, bottom: 12),
      child: Row(crossAxisAlignment: subtitle == null ? CrossAxisAlignment.center : CrossAxisAlignment.end, children: [
        Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Semantics(header: true, child: Text(title, style: text.titleMedium)),
            if (subtitle != null) ...[
              const SizedBox(height: 4),
              Text(subtitle!, style: text.bodySmall),
            ],
          ]),
        ),
        ?action,
      ]),
    );
  }
}

/// Small rounded label: icon + words in a tone.
class StatusPill extends StatelessWidget {
  const StatusPill(this.label, {super.key, this.tone = Tone.neutral, this.icon});

  final String label;
  final Tone tone;
  final IconData? icon;

  @override
  Widget build(BuildContext context) {
    final (bg, fg) = toneColors(context, tone);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
      decoration: BoxDecoration(color: bg, borderRadius: BorderRadius.circular(999)),
      child: Row(mainAxisSize: MainAxisSize.min, children: [
        if (icon != null) ...[Icon(icon, size: 14, color: fg), const SizedBox(width: 5)],
        Flexible(
          child: Text(label,
              style: Theme.of(context).textTheme.labelMedium?.copyWith(color: fg), overflow: TextOverflow.ellipsis),
        ),
      ]),
    );
  }
}

/// A message block: what happened / what to do. Used for warnings, tips, errors and empty-but-explained states.
class Notice extends StatelessWidget {
  const Notice({super.key, required this.title, this.body, this.tone = Tone.info, this.icon, this.action});

  final String title;
  final String? body;
  final Tone tone;
  final IconData? icon;
  final Widget? action;

  @override
  Widget build(BuildContext context) {
    final (bg, fg) = toneColors(context, tone);
    final text = Theme.of(context).textTheme;
    final ic = icon ??
        switch (tone) {
          Tone.success => Icons.check_circle_rounded,
          Tone.warning => Icons.warning_rounded,
          Tone.error => Icons.error_rounded,
          _ => Icons.info_rounded,
        };
    return Semantics(
      container: true,
      liveRegion: tone == Tone.error || tone == Tone.warning,
      child: Container(
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(color: bg, borderRadius: BorderRadius.circular(16)),
        child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Icon(ic, color: fg, size: 22),
          const SizedBox(width: 12),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(title, style: text.titleSmall?.copyWith(color: fg)),
              if (body != null) ...[
                const SizedBox(height: 4),
                Text(body!, style: text.bodyMedium?.copyWith(color: fg.withValues(alpha: 0.92))),
              ],
              if (action != null) ...[const SizedBox(height: 10), action!],
            ]),
          ),
        ]),
      ),
    );
  }
}

/// Nothing to show yet, explained, with the next step.
class EmptyState extends StatelessWidget {
  const EmptyState({super.key, required this.icon, required this.title, this.body, this.action});

  final IconData icon;
  final String title;
  final String? body;
  final Widget? action;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 24, horizontal: 8),
      child: Column(children: [
        Container(
          width: 56,
          height: 56,
          decoration: BoxDecoration(color: s.surfaceContainerHigh, shape: BoxShape.circle),
          child: Icon(icon, color: s.onSurfaceVariant, size: 28),
        ),
        const SizedBox(height: 12),
        Text(title, style: text.titleSmall, textAlign: TextAlign.center),
        if (body != null) ...[
          const SizedBox(height: 4),
          Text(body!, style: text.bodySmall, textAlign: TextAlign.center),
        ],
        if (action != null) ...[const SizedBox(height: 12), action!],
      ]),
    );
  }
}

/// A labelled number: label on top, big monospaced value.
class MetricTile extends StatelessWidget {
  const MetricTile({super.key, required this.label, required this.value, this.unit, this.icon});

  final String label;
  final String value;
  final String? unit;
  final IconData? icon;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    return Semantics(
      container: true,
      label: '$label: $value${unit == null ? '' : ' $unit'}',
      excludeSemantics: true,
      child: Container(
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(color: s.surfaceContainer, borderRadius: BorderRadius.circular(14)),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            if (icon != null) ...[Icon(icon, size: 16, color: s.onSurfaceVariant), const SizedBox(width: 6)],
            Expanded(child: Text(label, style: text.labelMedium?.copyWith(color: s.onSurfaceVariant), overflow: TextOverflow.ellipsis)),
          ]),
          const SizedBox(height: 6),
          Text.rich(
            TextSpan(children: [
              TextSpan(text: value, style: AppTheme.mono(context, size: 22, weight: FontWeight.w600)),
              if (unit != null) TextSpan(text: ' $unit', style: text.bodySmall),
            ]),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        ]),
      ),
    );
  }
}

/// A row of metrics that wraps on narrow screens or large text.
class MetricRow extends StatelessWidget {
  const MetricRow(this.tiles, {super.key});

  final List<MetricTile> tiles;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (context, box) {
      final perRow = box.maxWidth < 330 || MediaQuery.textScalerOf(context).scale(1) > 1.3 ? 2 : tiles.length.clamp(1, 3);
      final w = (box.maxWidth - 10 * (perRow - 1)) / perRow;
      return Wrap(spacing: 10, runSpacing: 10, children: [for (final t in tiles) SizedBox(width: w, child: t)]);
    });
  }
}

/// A short code (pairing / verification) in large monospace, read out digit by digit by screen readers.
class CodeText extends StatelessWidget {
  const CodeText(this.code, {super.key, this.size = 30, this.color});

  final String code;
  final double size;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    // "482913" shown as "482 913"; spoken as "4 8 2 9 1 3".
    final shown = code.length == 6 ? '${code.substring(0, 3)} ${code.substring(3)}' : code;
    return Semantics(
      label: code.split('').join(' '),
      excludeSemantics: true,
      child: Text(shown,
          style: AppTheme.mono(context, size: size, weight: FontWeight.w600, color: color).copyWith(letterSpacing: 2)),
    );
  }
}

/// A card with standard padding.
class AppCard extends StatelessWidget {
  const AppCard({super.key, required this.child, this.padding = const EdgeInsets.all(16), this.onTap, this.color});

  final Widget child;
  final EdgeInsets padding;
  final VoidCallback? onTap;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    final body = Padding(padding: padding, child: child);
    return Card(color: color, child: onTap == null ? body : InkWell(onTap: onTap, child: body));
  }
}

/// Asks before doing something that can't be undone. Returns true if confirmed.
Future<bool> confirmAction(
  BuildContext context, {
  required String title,
  required String body,
  required String confirmLabel,
  bool destructive = false,
}) async {
  final s = Theme.of(context).colorScheme;
  final ok = await showDialog<bool>(
    context: context,
    builder: (context) => AlertDialog(
      title: Text(title),
      content: Text(body),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
        FilledButton(
          style: destructive ? FilledButton.styleFrom(backgroundColor: s.error, foregroundColor: s.onError) : null,
          onPressed: () => Navigator.pop(context, true),
          child: Text(confirmLabel),
        ),
      ],
    ),
  );
  return ok == true;
}

/// Tells screen-reader users about a change they can't see happen (e.g. "Render finished").
void announce(BuildContext context, String message) {
  SemanticsService.sendAnnouncement(View.of(context), message, Directionality.of(context));
}

/// "1 phone", "3 phones".
String plural(int n, String one, [String? many]) => '$n ${n == 1 ? one : (many ?? '${one}s')}';

/// Fades a widget in while it rises a few pixels, once, after [delay]. Used on the first screens so their parts arrive
/// in order (staggered) instead of all at once. Skipped when Android's "remove animations" setting is on.
class FadeSlideIn extends StatefulWidget {
  const FadeSlideIn({super.key, required this.child, this.delay = Duration.zero});

  final Widget child;
  final Duration delay;

  @override
  State<FadeSlideIn> createState() => _FadeSlideInState();
}

class _FadeSlideInState extends State<FadeSlideIn> with SingleTickerProviderStateMixin {
  static const _run = Duration(milliseconds: 380);

  // One controller covers the delay too (an Interval holds the value at 0 until the delay is over), so there is no
  // separate timer to cancel if the screen closes early.
  late final AnimationController _c = AnimationController(vsync: this, duration: widget.delay + _run);
  late final _curve = CurvedAnimation(
    parent: _c,
    curve: Interval(widget.delay.inMilliseconds / (widget.delay + _run).inMilliseconds, 1, curve: Curves.easeOutCubic),
  );
  bool _started = false;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_started) return;
    _started = true;
    if (MediaQuery.of(context).disableAnimations) {
      _c.value = 1;
    } else {
      _c.forward();
    }
  }

  @override
  void dispose() {
    _curve.dispose();
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return FadeTransition(
      opacity: _curve,
      child: SlideTransition(
        position: Tween(begin: const Offset(0, 0.08), end: Offset.zero).animate(_curve),
        child: widget.child,
      ),
    );
  }
}
