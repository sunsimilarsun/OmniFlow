import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

enum OmniThemePreference {
  light, auto, dark;
  ThemeMode get mode => switch (this) {
    OmniThemePreference.light => ThemeMode.light,
    OmniThemePreference.auto => ThemeMode.system,
    OmniThemePreference.dark => ThemeMode.dark,
  };
}

class SearchUiPreferences {
  const SearchUiPreferences({this.theme = OmniThemePreference.auto, this.defaultRuleId,
    this.apps = true, this.contacts = true, this.calendar = true,
    this.content = true, this.memos = true, this.todos = true,
    this.sourceIcons = const {}, this.showSourceLabels = true});
  final OmniThemePreference theme;
  final String? defaultRuleId;
  final bool apps, contacts, calendar, content, memos, todos;
  final Map<String, String> sourceIcons;
  /// Shared Router/Browser dock display; does not affect accessible labels.
  final bool showSourceLabels;
  static const iconNames = {'app','globe','search','compass','bookmark','chat','grid','rss','zap'};
  static bool isValidSourceIcon(String value) {
    if (iconNames.contains(value)) return true;
    if (value.length > 335) return false;
    final parts = value.split(':');
    if (parts.length < 2 || parts.length > 3 || parts[1].length > 200 ||
        !RegExp(r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$').hasMatch(parts[1])) return false;
    return parts[0] == 'app' && parts.length == 2 || parts[0] == 'pack' &&
      (parts.length == 2 || RegExp(r'^[a-z][a-z0-9_]{0,127}$').hasMatch(parts[2]));
  }
  static const _wireFields = {
    'schemaVersion','theme','defaultRuleId','scopes','sourceIcons','showSourceLabels',
  };
  static const _scopeFields = {'apps','contacts','calendar','content','memos','todos'};
  SearchUiPreferences copyWith({OmniThemePreference? theme, String? defaultRuleId,
    bool? apps, bool? contacts, bool? calendar,
    bool? content, bool? memos, bool? todos,
    Map<String,String>? sourceIcons, bool? showSourceLabels}) => SearchUiPreferences(
    theme: theme ?? this.theme, defaultRuleId: defaultRuleId ?? this.defaultRuleId,
    apps: apps ?? this.apps, contacts: contacts ?? this.contacts, calendar: calendar ?? this.calendar,
    content: content ?? this.content, memos: memos ?? this.memos, todos: todos ?? this.todos,
    sourceIcons: Map.unmodifiable(sourceIcons ?? this.sourceIcons),
    showSourceLabels: showSourceLabels ?? this.showSourceLabels);
  Map<String,Object?> toWire() => {'schemaVersion':1,'theme':theme.name,'defaultRuleId':defaultRuleId,
    'scopes':{'apps':apps,'contacts':contacts,'calendar':calendar,
      'content':content,'memos':memos,'todos':todos},'sourceIcons':sourceIcons,'showSourceLabels':showSourceLabels};
  factory SearchUiPreferences.fromWire(Object? value) {
    if (value is! Map || value['schemaVersion'] != 1) {
      throw const FormatException('搜索外观版本无效');
    }
    if (value.keys.any((key) => key is! String || !_wireFields.contains(key))) {
      throw const FormatException('搜索外观含有未知字段');
    }
    final theme = OmniThemePreference.values.where((x) => x.name == value['theme']).firstOrNull;
    final id = value['defaultRuleId'], scopes = value['scopes'], icons = value['sourceIcons'];
    if (theme == null || id != null && (id is! String || id.isEmpty || id.length > 200) ||
        scopes is! Map || scopes.keys.any((k) => k is! String || !_scopeFields.contains(k)) ||
        icons is! Map || icons.length > 200 ||
        value.containsKey('showSourceLabels') && value['showSourceLabels'] is! bool ||
        ['apps','contacts','calendar'].any((key) => scopes[key] is! bool) ||
        ['content','memos','todos'].any((key) =>
            scopes.containsKey(key) && scopes[key] is! bool)) {
      throw const FormatException('搜索外观字段无效');
    }
    final parsed = <String,String>{};
    for (final item in icons.entries) {
      if (item.key is! String || (item.key as String).isEmpty || (item.key as String).length > 200 ||
          item.value is! String || !isValidSourceIcon(item.value as String)) throw const FormatException('来源图标无效');
      parsed[item.key as String] = item.value as String;
    }
    return SearchUiPreferences(theme: theme, defaultRuleId: id as String?, apps: scopes['apps'] as bool,
      contacts: scopes['contacts'] as bool, calendar: scopes['calendar'] as bool,
      content: scopes['content'] as bool? ?? true, memos: scopes['memos'] as bool? ?? true,
      todos: scopes['todos'] as bool? ?? true,
      sourceIcons: Map.unmodifiable(parsed),
      showSourceLabels: value['showSourceLabels'] as bool? ?? true);
  }
}

abstract class SearchUiTransport {
  Future<SearchUiPreferences> read();
  Future<SearchUiPreferences> write(SearchUiPreferences value);
}
class NativeSearchUiTransport implements SearchUiTransport {
  const NativeSearchUiTransport();
  static const channel = MethodChannel('dev.omniflow/router');
  @override Future<SearchUiPreferences> read() async => SearchUiPreferences.fromWire(
    await channel.invokeMethod<Object?>('getSearchUiPreferences').timeout(const Duration(seconds:8)));
  @override Future<SearchUiPreferences> write(SearchUiPreferences value) async => SearchUiPreferences.fromWire(
    await channel.invokeMethod<Object?>('setSearchUiPreferences',value.toWire()).timeout(const Duration(seconds:8)));
}

/// One native persistent owner; widgets observe a single in-process snapshot.
/// Queued transforms run on the newest snapshot, so rapid edits cannot overwrite
/// a newer selection with an older captured entire form.
class SearchAppearance extends ChangeNotifier {
  SearchAppearance({SearchUiTransport? transport}): _transport = transport ?? const NativeSearchUiTransport();
  static final instance = SearchAppearance();
  final SearchUiTransport _transport;
  SearchUiPreferences _value = const SearchUiPreferences();
  SearchUiPreferences get value => _value;
  Future<void>? _tail;
  Future<void> _queue(Future<void> Function() action) {
    final result = (_tail ?? Future<void>.value()).then((_) => action());
    // An idle queue must not retain a completed caller's async context.
    late final Future<void> settled;
    void clear() { if (identical(_tail, settled)) _tail = null; }
    settled = result.then<void>((_) => clear(), onError: (Object _, StackTrace __) => clear());
    _tail = settled;
    return result;
  }
  Future<void> load() => _queue(() async { _value = await _transport.read(); notifyListeners(); });
  Future<void> update(SearchUiPreferences Function(SearchUiPreferences) change) => _queue(() async {
    _value = await _transport.write(change(_value)); notifyListeners();
  });
}

class AppearancePreference extends StatelessWidget {
  const AppearancePreference({super.key});
  @override Widget build(BuildContext context) => AnimatedBuilder(
    animation: SearchAppearance.instance,
    builder: (context, _) => Padding(padding: const EdgeInsets.all(16), child: Column(
      crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text('外观',style: Theme.of(context).textTheme.titleMedium),
        const SizedBox(height:8),
        SegmentedButton<OmniThemePreference>(
          segments: const [ButtonSegment(value:OmniThemePreference.light, label:Text('浅色'),icon:Icon(Icons.light_mode_outlined)),
            ButtonSegment(value:OmniThemePreference.auto,label:Text('自动'),icon:Icon(Icons.brightness_auto_outlined)),
            ButtonSegment(value:OmniThemePreference.dark,label:Text('深色'),icon:Icon(Icons.dark_mode_outlined))],
          selected:{SearchAppearance.instance.value.theme},
          onSelectionChanged:(value) async {
            try {await SearchAppearance.instance.update((p)=>p.copyWith(theme:value.single));}
            catch (_) {if(context.mounted)ScaffoldMessenger.of(context).showSnackBar(
              const SnackBar(content:Text('外观保存未完成；请重新进入设置核对。')));}
          }),
        const SizedBox(height:6),const Text('自动跟随系统；手动选择会保留。'),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('显示搜索来源名称'),
          subtitle: const Text('同时应用于快速搜索与浏览器；关闭后保留来源图标和无障碍名称。'),
          value: SearchAppearance.instance.value.showSourceLabels,
          onChanged: (visible) async {
            try {
              await SearchAppearance.instance.update(
                (p) => p.copyWith(showSourceLabels: visible));
            } catch (_) {
              if (context.mounted) ScaffoldMessenger.of(context).showSnackBar(
                const SnackBar(content: Text('来源名称设置未保存；原配置保持不变。')));
            }
          },
        ),
      ])),
  );
}
