import 'package:flutter/material.dart';
import 'package:omniflow/src/core/feature_launcher_page.dart';
import 'package:omniflow/src/services/android_router.dart';
void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(MaterialApp(debugShowCheckedModeBanner: false, home: FeatureLauncherPage(title: '浏览器', open: AndroidRouter().openNativeBrowser)));
}
