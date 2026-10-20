import 'package:flutter/services.dart';

class AndroidAppInfo {
  const AndroidAppInfo(this.label, this.packageName);
  final String label;
  final String packageName;
  factory AndroidAppInfo.fromMap(Map<dynamic, dynamic> value) => AndroidAppInfo(
    value['label'] as String, value['packageName'] as String,
  );
}

class AndroidRouter {
  static const MethodChannel _channel = MethodChannel('dev.omniflow/router');

  Future<List<AndroidAppInfo>> getLaunchableApps() async {
    final apps = await _channel.invokeMethod<List<dynamic>>('getLaunchableApps');
    return (apps ?? []).map((e) => AndroidAppInfo.fromMap(e as Map)).toList();
  }

  Future<void> openUrl(String url, {String? packageName,String? targetClass}) async {
    await _channel.invokeMethod('openUrl', <String, Object?>{
      'url': url, 'packageName':packageName, 'targetClass':targetClass,
    });
  }

  Future<void> openActivity(String packageName, String targetClass) async {
    await _channel.invokeMethod('openActivity', <String, Object?>{
      'packageName': packageName, 'targetClass':targetClass,
    });
  }
}
