import 'package:flutter/services.dart';

enum LocalItemKind { app, contact, calendar }

class LocalSearchItem {
  const LocalSearchItem({
    required this.kind,
    required this.title,
    required this.subtitle,
    this.packageName,
    this.id,
    this.startMillis,
  });

  final LocalItemKind kind;
  final String title;
  final String subtitle;
  final String? packageName;
  final int? id;
  final int? startMillis;

  factory LocalSearchItem.fromMap(Map<dynamic, dynamic> data) {
    final raw = data['kind'];
    final kind = LocalItemKind.values.where((e) => e.name == raw).firstOrNull;
    if (kind == null) throw FormatException('未知的本机搜索结果类型：$raw');
    return LocalSearchItem(
      kind: kind,
      title: data['title'] as String,
      subtitle: data['subtitle'] as String? ?? '',
      packageName: data['packageName'] as String?,
      id: (data['id'] as num?)?.toInt(),
      startMillis: (data['startMillis'] as num?)?.toInt(),
    );
  }
}

class LocalSearchResponse {
  const LocalSearchResponse({
    required this.items,
    required this.contactsGranted,
    required this.calendarGranted,
  });
  final List<LocalSearchItem> items;
  final bool contactsGranted;
  final bool calendarGranted;

  factory LocalSearchResponse.fromMap(Map<dynamic, dynamic> data) =>
      LocalSearchResponse(
        items: (data['items'] as List<dynamic>? ?? [])
            .map((e) => LocalSearchItem.fromMap(e as Map))
            .toList(growable: false),
        contactsGranted: data['contactsGranted'] == true,
        calendarGranted: data['calendarGranted'] == true,
      );
}

class LocalSearchService {
  const LocalSearchService();
  static const channel = MethodChannel('dev.omniflow/router');

  Future<LocalSearchResponse> search(String text) async {
    final value = await channel.invokeMethod<Map<dynamic, dynamic>>(
      'searchLocalContent', {'query': text});
    if (value == null) throw const FormatException('本机搜索未返回数据');
    return LocalSearchResponse.fromMap(value);
  }

  Future<bool> requestPermission(LocalItemKind kind) async {
    if (kind == LocalItemKind.app) return true;
    return await channel.invokeMethod<bool>(
      'requestLocalPermission', {'kind': kind.name}) ?? false;
  }

  Future<void> open(LocalSearchItem item) async {
    await channel.invokeMethod<void>('openLocalResult', {
      'kind': item.kind.name,
      'packageName': item.packageName,
      'id': item.id,
    });
  }
}
