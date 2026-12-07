import 'package:flutter/material.dart';

/// Design tokens. Neutral dark surfaces (from the UI/UX Pro Max dense-dashboard
/// system) plus broadcast tally colors. Tally state is always shown with a text
/// label too, never by color alone.
class NbssColors {
  static const background = Color(0xFF000000);
  static const card = Color(0xFF0C0C0C);
  static const muted = Color(0xFF181818);
  static const border = Color(0xFF3F3F46);
  static const foreground = Color(0xFFFAFAFA);
  static const mutedForeground = Color(0xFF94A3B8);
  static const program = Color(0xFFEF4444); // on air
  static const preview = Color(0xFF22C55E); // next
  static const warning = Color(0xFFF59E0B);
  static const accent = Color(0xFFF8FAFC);
  static const onAccent = Color(0xFF0F172A);
}

class NbssSpace {
  static const xs = 4.0;
  static const sm = 8.0;
  static const md = 12.0;
  static const lg = 16.0;
  static const xl = 24.0;
  static const radius = 10.0;
  static const minTouch = 48.0; // Android touch target
}

ThemeData buildTheme() {
  final scheme = const ColorScheme.dark(
    primary: NbssColors.accent,
    onPrimary: NbssColors.onAccent,
    secondary: NbssColors.preview,
    surface: NbssColors.card,
    onSurface: NbssColors.foreground,
    error: NbssColors.program,
    outline: NbssColors.border,
  );
  return ThemeData(
    useMaterial3: true,
    colorScheme: scheme,
    scaffoldBackgroundColor: NbssColors.background,
    // System font: on Android this is Roboto + Noto Sans Arabic, works offline.
    textTheme: const TextTheme(
      bodyMedium: TextStyle(fontSize: 16, height: 1.5),
      bodySmall: TextStyle(fontSize: 13, height: 1.4, color: NbssColors.mutedForeground),
      titleMedium: TextStyle(fontSize: 18, fontWeight: FontWeight.w600),
      labelLarge: TextStyle(fontSize: 16, fontWeight: FontWeight.w700, letterSpacing: 0.5),
    ),
    dividerColor: NbssColors.border,
    filledButtonTheme: FilledButtonThemeData(
      style: FilledButton.styleFrom(
        minimumSize: const Size(NbssSpace.minTouch, NbssSpace.minTouch),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(NbssSpace.radius)),
      ),
    ),
    outlinedButtonTheme: OutlinedButtonThemeData(
      style: OutlinedButton.styleFrom(
        minimumSize: const Size(NbssSpace.minTouch, NbssSpace.minTouch),
        foregroundColor: NbssColors.foreground,
        side: const BorderSide(color: NbssColors.border),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(NbssSpace.radius)),
      ),
    ),
    inputDecorationTheme: const InputDecorationTheme(
      border: OutlineInputBorder(),
      filled: true,
      fillColor: NbssColors.muted,
    ),
  );
}
