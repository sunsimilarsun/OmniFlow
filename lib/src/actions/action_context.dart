import 'action_core.dart';

enum ActionContextKind { selection, url, meetingNotice, text }

class ActionContext {
  const ActionContext({
    this.selectedText,
    this.url,
    this.contentRef,
    this.sourceScope,
    this.sourceId,
    this.sourceRevision,
    this.navigationGeneration,
    this.readOnly = true,
  });

  final String? selectedText;
  final String? url;
  final String? contentRef;
  final String? sourceScope;
  /// Stable source identity, not a URI used as execution authority.
  final String? sourceId;
  /// Local record revision for content snapshots (not an action approval).
  final int? sourceRevision;
  /// Page/load generation used to reject stale selections at capture time.
  final int? navigationGeneration;
  final bool readOnly;

  String get primaryText => (selectedText?.trim().isNotEmpty ?? false)
      ? selectedText!.trim()
      : (url?.trim() ?? '');

  factory ActionContext.fromNative(Object? value) {
    if (value is! Map || value['schemaVersion'] != 1) {
      throw const FormatException('Unsupported action context');
    }
    String? checked(String key, int max) {
      final raw = value[key];
      if (raw == null) return null;
      if (raw is! String || raw.length > max || raw.contains('\u0000')) {
        throw FormatException('Invalid action context field: $key');
      }
      final text = raw.trim();
      return text.isEmpty ? null : text;
    }

    final selectedText = checked('selectedText', 60000);
    final url = checked('url', 8000);
    final contentRef = checked('contentRef', 256);
    final sourceScope = checked('sourceScope', 120);
    final sourceId = checked('sourceId', 256);
    int? generation(String key, {bool positive = false}) {
      final raw = value[key];
      if (raw == null) return null;
      if (raw is! int || raw < (positive ? 1 : 0) || raw > 0x7fffffff) {
        throw FormatException('Invalid action context field: ' + key);
      }
      return raw;
    }
    final sourceRevision = generation('sourceRevision', positive: true);
    final navigationGeneration = generation('navigationGeneration');
    if ((sourceScope == 'browser_selection' ||
         sourceScope == 'content_library') &&
        (sourceId == null || navigationGeneration == null)) {
      throw const FormatException('Missing explicit context source identity');
    }
    final readOnly = value['readOnly'];
    if (readOnly != null && readOnly is! bool) {
      throw const FormatException('Invalid action context readOnly flag');
    }
    if (selectedText == null && url == null && contentRef == null) {
      throw const FormatException('Empty action context');
    }
    return ActionContext(
      selectedText: selectedText,
      url: url,
      contentRef: contentRef,
      sourceScope: sourceScope,
      sourceId: sourceId,
      sourceRevision: sourceRevision,
      navigationGeneration: navigationGeneration,
      readOnly: readOnly as bool? ?? true,
    );
  }
}

class ContextActionSuggestion {
  const ContextActionSuggestion({
    required this.id,
    required this.label,
    required this.detail,
    this.draft,
    this.ai = false,
    this.enabled = true,
  });
  final String id;
  final String label;
  final String detail;
  final ActionDraft? draft;
  final bool ai;
  final bool enabled;
}

/// Deterministic, local-only context classification. It uses only the explicit
/// selection/URL supplied in [ActionContext]; it never scans screen/clipboard.
class DeterministicContextActions {
  const DeterministicContextActions();

  List<ContextActionSuggestion> suggestions(
    ActionContext context, {
    ActionClock? clock,
  }) {
    final text = context.primaryText;
    final result = <ContextActionSuggestion>[];
    final meeting = meetingDraft(context, clock: clock);
    if (meeting != null) {
      result.add(ContextActionSuggestion(
        id: 'calendar',
        label: '建立日历草稿',
        detail: '核对日期、时间、地点并选择实际日历应用',
        draft: meeting,
      ));
    } else if (RegExp(r'会议|日程|活动').hasMatch(text) &&
        RegExp(r'时间|日期|今天|明天|后天').hasMatch(text)) {
      // A partial draft is a form, not a plan: no preview or dispatch until
      // the user explicitly supplies every safety-critical parameter.
      result.add(ContextActionSuggestion(
        id: 'calendar_review',
        label: '手动核对日历草稿',
        detail: '日期、时间、时区或时长存在歧义；请逐项填写，再选择日历 App',
        draft: ActionDraft(ActionIds.calendar, {
          'title': _title(text) ?? '会议',
          'date': '',
          'hour': null,
          'minute': null,
          'durationMinutes': '',
        }),
      ));
    }

    final uri = Uri.tryParse(text);
    final isWeb = uri != null &&
        uri.userInfo.isEmpty &&
        uri.host.isNotEmpty &&
        (uri.scheme == 'http' || uri.scheme == 'https') &&
        !text.contains(RegExp(r'\s'));
    if (isWeb) {
      result.add(const ContextActionSuggestion(
        id: 'open_url',
        label: '打开链接',
        detail: '当前 Action Hub 尚未注册独立 URL 打开动作',
        enabled: false,
      ));
      result.add(const ContextActionSuggestion(
        id: 'extract_url',
        label: '提取正文',
        detail: '浏览器正文提取尚未接入本轮上下文动作',
        enabled: false,
      ));
    }

    if (text.isNotEmpty && text.length <= 10000) {
      result.add(ContextActionSuggestion(
        id: 'copy',
        label: '复制',
        detail: '复制本次明确选中的内容',
        draft: ActionDraft(ActionIds.copy, {'text': text}),
      ));
    }
    if (context.sourceScope != 'content_library' &&
        text.isNotEmpty && text.length <= 60000) {
      result.add(ContextActionSuggestion(
        id: 'save',
        label: '保存到 Markdown 笔记',
        detail: '写入用户授权的 Notes/Fresh 文件夹，需确认后执行',
        draft: ActionDraft(ActionIds.save, {'text': text}),
      ));
    }
    // Saved content already lives in B05. Do not offer a second save or
    // treat referenced material as an AI instruction. Its separate B07 page
    // provides explicit content processing with its own consent.
    if (context.sourceScope != 'content_library') {
      result.add(const ContextActionSuggestion(
        id: 'ai',
        label: 'AI 生成草稿',
        detail: '仅在你再次确认后发送本次选区给已配置模型服务',
        ai: true,
      ));
    }
    return result.take(5).toList(growable: false);
  }

  ActionDraft? meetingDraft(ActionContext context, {ActionClock? clock}) {
    final text = context.selectedText?.trim();
    if (text == null || text.isEmpty) return null;
    // The current MVP intentionally does not convert named time zones.
    // Treat an explicit zone as a clarification request, not as local time.
    if (RegExp(
      r'\b(?:UTC|GMT|PST|PDT|EST|EDT|CST|CDT|JST)\b'
      r'|北京时间|东京时间|美东时间|美西时间|上海时间',
      caseSensitive: false,
    ).hasMatch(text)) {
      return null;
    }
    final now = (clock ?? DateTime.now)().toLocal();
    final date = _date(text, now);
    final time = _time(text);
    if (date == null || time == null) return null;

    final title = _title(text);
    if (title == null) return null;
    final placePattern =
        RegExp(r'(?:^|\n)[ \t]*(?:会议地点|地点|地址)[ \t]*[:：][ \t]*([^\r\n]+)');
    final places = placePattern.allMatches(text)
        .map((m) => m.group(1)!.trim())
        .where((place) => place.isNotEmpty)
        .toSet();
    // Two different explicit venues must not silently select the first one.
    if (places.length > 1 || places.any((place) => place.length > 500)) {
      return null;
    }
    final location = places.isEmpty ? null : places.single;
    final duration = _durationMinutes(text);
    if (duration == null) return null;
    return ActionDraft(ActionIds.calendar, {
      'title': title,
      'date': _dateText(date),
      'hour': time.$1,
      'minute': time.$2,
      'durationMinutes': duration,
      if (location != null) 'location': location,
    });
  }

  static bool _bounded(String text, RegExpMatch match) {
    bool isDigit(int index) => RegExp(r'\d').hasMatch(text[index]);
    return (match.start == 0 || !isDigit(match.start - 1)) &&
        (match.end == text.length || !isDigit(match.end));
  }

  static DateTime? _date(String text, DateTime now) {
    final found = <DateTime>[];
    var invalid = false;
    void add(DateTime? date) {
      if (date == null) {
        invalid = true;
      } else {
        found.add(date);
      }
    }

    for (final match in RegExp(r'今天|明天|后天').allMatches(text)) {
      final offset = switch (match.group(0)!) {
        '今天' => 0, '明天' => 1, _ => 2,
      };
      add(DateTime(now.year, now.month, now.day + offset));
    }
    final fullMatches = RegExp(
      r'(\d{4})[-/年](\d{1,2})[-/月](\d{1,2})日?',
    ).allMatches(text).where((m) => _bounded(text, m)).toList();
    for (final match in fullMatches) {
      add(_safeDate(
        int.parse(match.group(1)!),
        int.parse(match.group(2)!),
        int.parse(match.group(3)!),
      ));
    }
    for (final match in RegExp(
      r'(\d{1,2})月(\d{1,2})日?',
    ).allMatches(text)) {
      // "2030年10月28日" has both full and short regex matches; do not
      // reinterpret the short substring using the device's current year.
      final withinFull = fullMatches.any(
        (full) => match.start >= full.start && match.end <= full.end,
      );
      if (!withinFull && _bounded(text, match)) {
        add(_safeDate(
          now.year,
          int.parse(match.group(1)!),
          int.parse(match.group(2)!),
        ));
      }
    }

    if (invalid || found.isEmpty) return null;
    final days = found.map(_dateText).toSet();
    return days.length == 1 ? found.first : null;
  }

  static DateTime? _safeDate(int year, int month, int day) {
    final date = DateTime(year, month, day);
    return date.year == year && date.month == month && date.day == day
        ? date
        : null;
  }

  static (int, int)? _time(String text) {
    final found = <String, (int, int)>{};
    void add(int hour, int minute) {
      found['$hour:$minute'] = (hour, minute);
    }

    for (final match in RegExp(r'(\d{1,2}):(\d{2})').allMatches(text)) {
      if (!_bounded(text, match)) continue;
      final hour = int.parse(match.group(1)!);
      final minute = int.parse(match.group(2)!);
      if (hour > 23 || minute > 59) return null;
      add(hour, minute);
    }
    for (final match in DeterministicActionParser.timeMatches(text)) {
      try {
        final time = DeterministicActionParser.parseTime(match.group(0)!);
        add(time.$1, time.$2);
      } on ActionInputException {
        return null;
      }
    }
    return found.length == 1 ? found.values.single : null;
  }

  static int? _durationMinutes(String text) {
    final matches = RegExp(
      r'(?:时长|持续)\s*[:：]?\s*(\d+)\s*(分钟|小时)',
    ).allMatches(text);
    final durations = <int>{};
    for (final match in matches) {
      final number = int.tryParse(match.group(1)!);
      if (number == null) return null;
      final minutes = match.group(2) == '小时' ? number * 60 : number;
      // Clamping would silently change the user's stated duration.
      if (minutes < 1 || minutes > 1440) return null;
      durations.add(minutes);
    }
    if (durations.isEmpty && RegExp(r'时长\s*[:：]').hasMatch(text)) {
      // An explicit but unparseable duration must not become "60 minutes".
      return null;
    }
    return durations.isEmpty ? 60 : durations.length == 1
        ? durations.single : null;
  }

  static String? _title(String text) {
    final explicit = _capture(
      RegExp(r'(?:^|\n)\s*(?:主题|标题|会议主题)\s*[:：]\s*([^\r\n]+)'),
      text,
    );
    if (explicit != null) return explicit.length <= 160 ? explicit : null;
    final lines = text
        .split(RegExp(r'[\r\n]+'))
        .map((line) => line.trim())
        .where((line) => line.isNotEmpty)
        .where((line) => !RegExp(
          r'^(?:会议通知|通知|时间|日期|地点|会议地点|地址|时长|持续)\s*[:：]?',
        ).hasMatch(line))
        .toList();
    if (lines.isEmpty) return '会议';
    final first = lines.first;
    return first.length <= 160 ? first : null;
  }

  static String? _capture(RegExp pattern, String text) {
    final value = pattern.firstMatch(text)?.group(1)?.trim();
    return value == null || value.isEmpty ? null : value;
  }

  static String _dateText(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-'
      '${d.month.toString().padLeft(2, '0')}-'
      '${d.day.toString().padLeft(2, '0')}';
}
