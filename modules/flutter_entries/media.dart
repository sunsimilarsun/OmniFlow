import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:omniflow/src/core/feature_launcher_page.dart';
void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(MaterialApp(debugShowCheckedModeBanner: false, home: FeatureLauncherPage(title: '媒体库', open: () async { await const MethodChannel('dev.omniflow/router').invokeMethod<void>('openMediaLibrary'); })));
}
