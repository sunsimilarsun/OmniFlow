import 'package:flutter/services.dart';

import '../info_sources/home_info_snapshot.dart';

class AndroidAppInfo {
  const AndroidAppInfo(this.label, this.packageName);
  final String label;
  final String packageName;
  factory AndroidAppInfo.fromMap(Map<dynamic, dynamic> value) => AndroidAppInfo(
    value['label'] as String, value['packageName'] as String,
  );
}

class AndroidAccessibilityStatus {
  const AndroidAccessibilityStatus({required this.registered, required this.enabled});
  final bool registered;
  final bool enabled;

  factory AndroidAccessibilityStatus.fromMap(Map<dynamic, dynamic> value) =>
      AndroidAccessibilityStatus(
        registered: value['registered'] == true,
        enabled: value['enabled'] == true,
      );
}

class AndroidRouter {
  static const MethodChannel _channel = MethodChannel('dev.omniflow/router');

  Future<AndroidAccessibilityStatus> getAccessibilityServiceStatus() async {
    final result = await _channel.invokeMethod<Map<dynamic, dynamic>>(
      'getAccessibilityServiceStatus',
    );
    if (result == null) {
      throw PlatformException(
        code: 'ACCESSIBILITY_STATUS_FAILED',
        message: 'Android 未返回无障碍服务状态',
      );
    }
    return AndroidAccessibilityStatus.fromMap(result);
  }

  /// Opens a separate native browser document on an explicit user action.
  /// Does not start Flutter's former WebView page.
  /// Explicitly opens the optional native HOME preview without changing defaults.
  Future<void> openHomePreview() async {
    await _channel.invokeMethod<void>('openHomePreview');
  }

  /// The native RouterEntryActivity reads this preference after its first frame.
  Future<bool> getRouterAutoKeyboard() async =>
      await _channel.invokeMethod<bool>('getRouterAutoKeyboard') ?? true;

  Future<void> setRouterAutoKeyboard(bool enabled) async {
    await _channel.invokeMethod<void>(
      'setRouterAutoKeyboard',
      {'enabled': enabled},
    );
  }

  Future<void> openRssReader(String httpsUrl) async {
    await _channel.invokeMethod<void>('openRssReader', {'url': httpsUrl});
  }

  Future<void> updateHomeRss(List<String> titles, DateTime updated) async {
    await _channel.invokeMethod<void>('updateHomeRss', {
      'titles': titles.take(2).toList(),
      'updated': updated.millisecondsSinceEpoch,
    });
  }

  /// Publishes a bounded, display-only projection for native Home.
  /// No URL, credential reference or raw API payload crosses this channel.
  Future<void> updateHomeInfoCards(
    List<HomeInfoCardSnapshot> cards,
  ) async {
    await _channel.invokeMethod<void>('updateHomeInfoCards', {
      'cards': cards.take(maxHomeInfoCards).map((card) => card.toWire()).toList(),
    });
  }

  Future<void> openNativeBrowser() async {
    await _channel.invokeMethod<void>('openNativeBrowser');
  }

  Future<void> openAccessibilitySettings() async {
    await _channel.invokeMethod<void>('openAccessibilitySettings');
  }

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
