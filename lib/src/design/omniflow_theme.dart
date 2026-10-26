import 'package:flutter/material.dart';

/// Final v0.12 palette. Geometry uses logical px / sp, never a scaled screenshot.
class OmniFlowTheme {
  static const searchRadius = 20.0;
  static const cardRadius = 18.0;
  static const controlRadius = 12.0;
  static const minTouch = 48.0;

  static ThemeData build(Brightness brightness) {
    final dark = brightness == Brightness.dark;
    final screen = Color(dark ? 0xff1b2523 : 0xfff7f8f5);
    final panel = Color(dark ? 0xff1f2928 : 0xffffffff);
    final text = Color(dark ? 0xffeff3ef : 0xff1b2424);
    final secondary = Color(dark ? 0xffbac5bf : 0xff536461);
    final line = Color(dark ? 0xff33413d : 0xffe4e9e5);
    final accent = Color(dark ? 0xffd7e9de : 0xff214a45);
    final wash = Color(dark ? 0xff23332d : 0xffedf2ee);
    final scheme = ColorScheme.fromSeed(
      seedColor: const Color(0xff214a45), brightness: brightness,
    ).copyWith(primary: accent, onPrimary: panel, surface: panel,
      onSurface: text, onSurfaceVariant: secondary, outlineVariant: line);
    final base = ThemeData(useMaterial3: true, colorScheme: scheme);
    return base.copyWith(
      scaffoldBackgroundColor: screen,
      dividerColor: line,
      textTheme: base.textTheme.copyWith(
        bodyLarge: TextStyle(fontSize: 15, height: 1.7, color: text),
        bodyMedium: TextStyle(fontSize: 14, height: 1.6, color: text),
        bodySmall: TextStyle(fontSize: 12, height: 1.6, color: secondary),
        titleLarge: TextStyle(fontSize: 21, height: 1.3, fontWeight: FontWeight.w600, color: text),
      ),
      appBarTheme: AppBarTheme(backgroundColor: screen, foregroundColor: text,
        surfaceTintColor: Colors.transparent, elevation: 0),
      inputDecorationTheme: InputDecorationTheme(filled: true, fillColor: wash,
        contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(11), borderSide: BorderSide(color: line))),
      filledButtonTheme: FilledButtonThemeData(style: FilledButton.styleFrom(
        minimumSize: const Size(48, 48), shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)))),
      outlinedButtonTheme: OutlinedButtonThemeData(style: OutlinedButton.styleFrom(
        minimumSize: const Size(48, 48), shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)))),
    );
  }
}
