import 'package:flutter/material.dart';

/// DeviceMesh design system: graphite neutrals + one signal orange, dark first (light available).
///
/// Every colour on screen comes from here (ColorScheme + [MeshTokens]); screens never hard-code colours. Text/background
/// pairs meet WCAG AA (4.5:1 for text, 3:1 for large text and UI parts) in both themes. That's why the light theme
/// uses a deeper orange: the bright signal orange is only 2.6:1 on white.
class AppTheme {
  static const fontFamily = 'Manrope';
  static const monoFamily = 'RobotoMono';

  static ThemeData dark() => _build(_darkScheme, MeshTokens.dark);
  static ThemeData light() => _build(_lightScheme, MeshTokens.light);

  static const _darkScheme = ColorScheme(
    brightness: Brightness.dark,
    primary: Color(0xFFFF7A1A), // signal orange: 7.3:1 with onPrimary, 7.1:1 on surface
    onPrimary: Color(0xFF1C0D02),
    primaryContainer: Color(0xFF3D2410),
    onPrimaryContainer: Color(0xFFFFC199),
    secondary: Color(0xFF9FB0C2),
    onSecondary: Color(0xFF111418),
    secondaryContainer: Color(0xFF2A3038),
    onSecondaryContainer: Color(0xFFDCE3EA),
    tertiary: Color(0xFFA99BFF), // simulator / info accent (never orange, so "simulated" can't be mistaken for an action)
    onTertiary: Color(0xFF16112E),
    tertiaryContainer: Color(0xFF2C2650),
    onTertiaryContainer: Color(0xFFE2DCFF),
    error: Color(0xFFFF6B6B),
    onError: Color(0xFF2A0505),
    errorContainer: Color(0xFF431A1A),
    onErrorContainer: Color(0xFFFFC9C5),
    surface: Color(0xFF111316),
    onSurface: Color(0xFFE9EBEE), // 15.6:1 on surface
    onSurfaceVariant: Color(0xFFA9AFB8), // 8.4:1 on surface
    surfaceContainerLowest: Color(0xFF0B0D0F),
    surfaceContainerLow: Color(0xFF171A1E),
    surfaceContainer: Color(0xFF1C1F24),
    surfaceContainerHigh: Color(0xFF22262C),
    surfaceContainerHighest: Color(0xFF2B3037),
    outline: Color(0xFF6B727C),
    outlineVariant: Color(0xFF30353C),
    inverseSurface: Color(0xFFE9EBEE),
    onInverseSurface: Color(0xFF16191D),
    inversePrimary: Color(0xFFB4470A),
    shadow: Colors.black,
    scrim: Colors.black,
    surfaceTint: Colors.transparent,
  );

  static const _lightScheme = ColorScheme(
    brightness: Brightness.light,
    primary: Color(0xFFC2470B), // deep orange: 5.0:1 on white (white text on it too), 4.6:1 on surface
    onPrimary: Color(0xFFFFFFFF),
    primaryContainer: Color(0xFFFFE2D0),
    onPrimaryContainer: Color(0xFF4A1C00),
    secondary: Color(0xFF4F5D6B),
    onSecondary: Color(0xFFFFFFFF),
    secondaryContainer: Color(0xFFE2E7EC),
    onSecondaryContainer: Color(0xFF1C242C),
    tertiary: Color(0xFF5B47D6),
    onTertiary: Color(0xFFFFFFFF),
    tertiaryContainer: Color(0xFFE7E2FF),
    onTertiaryContainer: Color(0xFF1E1554),
    error: Color(0xFFC62828),
    onError: Color(0xFFFFFFFF),
    errorContainer: Color(0xFFFDE2E1),
    onErrorContainer: Color(0xFF5A0B0B),
    surface: Color(0xFFF5F6F8),
    onSurface: Color(0xFF15181C),
    onSurfaceVariant: Color(0xFF4A515A), // 7.4:1 on surface
    surfaceContainerLowest: Color(0xFFFFFFFF),
    surfaceContainerLow: Color(0xFFFFFFFF),
    surfaceContainer: Color(0xFFEFF1F4),
    surfaceContainerHigh: Color(0xFFE9ECEF),
    surfaceContainerHighest: Color(0xFFE1E5E9),
    outline: Color(0xFF7A828C),
    outlineVariant: Color(0xFFD7DBE0),
    inverseSurface: Color(0xFF22262C),
    onInverseSurface: Color(0xFFF0F2F4),
    inversePrimary: Color(0xFFFF9A55),
    shadow: Colors.black,
    scrim: Colors.black,
    surfaceTint: Colors.transparent,
  );

  static TextTheme _text(ColorScheme s) {
    TextStyle t(double size, FontWeight w, {double height = 1.3, double spacing = 0, Color? color}) => TextStyle(
          fontFamily: fontFamily,
          fontSize: size,
          fontWeight: w,
          height: height,
          letterSpacing: spacing,
          color: color ?? s.onSurface,
        );
    return TextTheme(
      displaySmall: t(34, FontWeight.w800, height: 1.15, spacing: -0.5),
      headlineMedium: t(28, FontWeight.w800, height: 1.2, spacing: -0.4),
      headlineSmall: t(23, FontWeight.w700, height: 1.25, spacing: -0.2),
      titleLarge: t(20, FontWeight.w700, height: 1.3),
      titleMedium: t(16.5, FontWeight.w700, height: 1.35),
      titleSmall: t(14.5, FontWeight.w700, height: 1.35),
      bodyLarge: t(16, FontWeight.w500, height: 1.5),
      bodyMedium: t(14.5, FontWeight.w500, height: 1.5),
      bodySmall: t(13, FontWeight.w500, height: 1.45, color: s.onSurfaceVariant),
      labelLarge: t(15, FontWeight.w700, height: 1.2, spacing: 0.1),
      labelMedium: t(13, FontWeight.w700, height: 1.2, spacing: 0.2),
      labelSmall: t(11.5, FontWeight.w700, height: 1.2, spacing: 0.6),
    );
  }

  static ThemeData _build(ColorScheme s, MeshTokens tokens) {
    final text = _text(s);
    final shape14 = RoundedRectangleBorder(borderRadius: BorderRadius.circular(14));
    const buttonSize = Size(64, 52); // comfortably above the 48 dp minimum touch target
    return ThemeData(
      useMaterial3: true,
      colorScheme: s,
      brightness: s.brightness,
      fontFamily: fontFamily,
      textTheme: text,
      scaffoldBackgroundColor: s.surface,
      extensions: [tokens],
      materialTapTargetSize: MaterialTapTargetSize.padded,
      splashFactory: InkSparkle.splashFactory,
      appBarTheme: AppBarTheme(
        backgroundColor: s.surface,
        foregroundColor: s.onSurface,
        elevation: 0,
        scrolledUnderElevation: 0,
        centerTitle: false,
        titleTextStyle: text.titleLarge,
      ),
      cardTheme: CardThemeData(
        color: s.surfaceContainerLow,
        elevation: 0,
        margin: EdgeInsets.zero,
        clipBehavior: Clip.antiAlias,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18), side: BorderSide(color: s.outlineVariant)),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(minimumSize: buttonSize, shape: shape14, textStyle: text.labelLarge),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
          minimumSize: buttonSize,
          shape: shape14,
          textStyle: text.labelLarge,
          foregroundColor: s.onSurface,
          side: BorderSide(color: s.outline),
        ),
      ),
      textButtonTheme: TextButtonThemeData(
        style: TextButton.styleFrom(minimumSize: const Size(48, 48), shape: shape14, textStyle: text.labelLarge),
      ),
      iconButtonTheme: IconButtonThemeData(style: IconButton.styleFrom(minimumSize: const Size(48, 48))),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: s.surfaceContainerHigh,
        contentPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide.none),
        enabledBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide(color: s.outlineVariant)),
        focusedBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide(color: s.primary, width: 2)),
        errorBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(14), borderSide: BorderSide(color: s.error)),
        labelStyle: text.bodyMedium?.copyWith(color: s.onSurfaceVariant),
        helperStyle: text.bodySmall,
      ),
      navigationBarTheme: NavigationBarThemeData(
        height: 72,
        backgroundColor: s.surfaceContainerLow,
        indicatorColor: s.primaryContainer,
        surfaceTintColor: Colors.transparent,
        iconTheme: WidgetStateProperty.resolveWith((st) =>
            IconThemeData(color: st.contains(WidgetState.selected) ? s.onPrimaryContainer : s.onSurfaceVariant)),
        labelTextStyle: WidgetStateProperty.resolveWith((st) => text.labelMedium?.copyWith(
            color: st.contains(WidgetState.selected) ? s.onSurface : s.onSurfaceVariant)),
      ),
      chipTheme: ChipThemeData(
        backgroundColor: s.surfaceContainerHigh,
        side: BorderSide(color: s.outlineVariant),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
        labelStyle: text.labelMedium?.copyWith(color: s.onSurface),
      ),
      listTileTheme: ListTileThemeData(
        iconColor: s.onSurfaceVariant,
        titleTextStyle: text.bodyLarge?.copyWith(fontWeight: FontWeight.w600),
        subtitleTextStyle: text.bodySmall,
        contentPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 2),
        minVerticalPadding: 10,
      ),
      dividerTheme: DividerThemeData(color: s.outlineVariant, thickness: 1, space: 1),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        backgroundColor: s.inverseSurface,
        contentTextStyle: text.bodyMedium?.copyWith(color: s.onInverseSurface),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
      ),
      dialogTheme: DialogThemeData(
        backgroundColor: s.surfaceContainerHigh,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
        titleTextStyle: text.titleLarge,
        contentTextStyle: text.bodyMedium?.copyWith(color: s.onSurfaceVariant),
      ),
      bottomSheetTheme: BottomSheetThemeData(
        backgroundColor: s.surfaceContainerLow,
        surfaceTintColor: Colors.transparent,
        showDragHandle: true,
        dragHandleColor: s.outline,
        shape: const RoundedRectangleBorder(borderRadius: BorderRadius.vertical(top: Radius.circular(28))),
      ),
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith((st) => st.contains(WidgetState.selected) ? s.onPrimary : s.outline),
        trackColor: WidgetStateProperty.resolveWith((st) => st.contains(WidgetState.selected) ? s.primary : s.surfaceContainerHighest),
        trackOutlineColor: WidgetStateProperty.resolveWith((st) => st.contains(WidgetState.selected) ? s.primary : s.outline),
      ),
      sliderTheme: SliderThemeData(
        activeTrackColor: s.primary,
        inactiveTrackColor: s.surfaceContainerHighest,
        thumbColor: s.primary,
        valueIndicatorColor: s.inverseSurface,
        valueIndicatorTextStyle: text.labelMedium?.copyWith(color: s.onInverseSurface),
      ),
      progressIndicatorTheme: ProgressIndicatorThemeData(
        color: s.primary,
        linearTrackColor: s.surfaceContainerHighest,
        circularTrackColor: Colors.transparent,
      ),
      segmentedButtonTheme: SegmentedButtonThemeData(
        style: SegmentedButton.styleFrom(
          selectedBackgroundColor: s.primaryContainer,
          selectedForegroundColor: s.onPrimaryContainer,
          foregroundColor: s.onSurfaceVariant,
          side: BorderSide(color: s.outlineVariant),
          minimumSize: const Size(48, 48),
          textStyle: text.labelMedium,
        ),
      ),
      tooltipTheme: TooltipThemeData(
        decoration: BoxDecoration(color: s.inverseSurface, borderRadius: BorderRadius.circular(8)),
        textStyle: text.bodySmall?.copyWith(color: s.onInverseSurface),
      ),
      pageTransitionsTheme: const PageTransitionsTheme(builders: {
        TargetPlatform.android: FadeForwardsPageTransitionsBuilder(),
      }),
    );
  }

  /// Numbers, codes and timings: monospaced with tabular figures, so live values don't jiggle as they change.
  static TextStyle mono(BuildContext context, {double size = 14, FontWeight weight = FontWeight.w500, Color? color}) =>
      TextStyle(
        fontFamily: monoFamily,
        fontSize: size,
        fontWeight: weight,
        color: color ?? Theme.of(context).colorScheme.onSurface,
        fontFeatures: const [FontFeature.tabularFigures()],
        height: 1.3,
      );
}

/// Status colours the Material scheme doesn't have. Read with `MeshTokens.of(context)`.
@immutable
class MeshTokens extends ThemeExtension<MeshTokens> {
  const MeshTokens({
    required this.success,
    required this.onSuccessContainer,
    required this.successContainer,
    required this.warning,
    required this.onWarningContainer,
    required this.warningContainer,
  });

  final Color success;
  final Color successContainer;
  final Color onSuccessContainer;
  final Color warning;
  final Color warningContainer;
  final Color onWarningContainer;

  static const dark = MeshTokens(
    success: Color(0xFF41D69A),
    successContainer: Color(0xFF123526),
    onSuccessContainer: Color(0xFFB9F5DA),
    warning: Color(0xFFFFC542),
    warningContainer: Color(0xFF3B2E0C),
    onWarningContainer: Color(0xFFFFE6A8),
  );

  static const light = MeshTokens(
    success: Color(0xFF0F7A45),
    successContainer: Color(0xFFD9F5E6),
    onSuccessContainer: Color(0xFF07331D),
    warning: Color(0xFF9A5B00),
    warningContainer: Color(0xFFFFEFCC),
    onWarningContainer: Color(0xFF3D2400),
  );

  /// Falls back to the defaults for the current brightness, so a widget shown outside the app theme (tests, dialogs
  /// with their own Theme) never crashes.
  static MeshTokens of(BuildContext context) {
    final theme = Theme.of(context);
    return theme.extension<MeshTokens>() ?? (theme.brightness == Brightness.dark ? dark : light);
  }

  @override
  MeshTokens copyWith({
    Color? success,
    Color? successContainer,
    Color? onSuccessContainer,
    Color? warning,
    Color? warningContainer,
    Color? onWarningContainer,
  }) =>
      MeshTokens(
        success: success ?? this.success,
        successContainer: successContainer ?? this.successContainer,
        onSuccessContainer: onSuccessContainer ?? this.onSuccessContainer,
        warning: warning ?? this.warning,
        warningContainer: warningContainer ?? this.warningContainer,
        onWarningContainer: onWarningContainer ?? this.onWarningContainer,
      );

  @override
  MeshTokens lerp(MeshTokens? other, double t) {
    if (other == null) return this;
    return MeshTokens(
      success: Color.lerp(success, other.success, t)!,
      successContainer: Color.lerp(successContainer, other.successContainer, t)!,
      onSuccessContainer: Color.lerp(onSuccessContainer, other.onSuccessContainer, t)!,
      warning: Color.lerp(warning, other.warning, t)!,
      warningContainer: Color.lerp(warningContainer, other.warningContainer, t)!,
      onWarningContainer: Color.lerp(onWarningContainer, other.onWarningContainer, t)!,
    );
  }
}
