import 'action_core.dart';

enum ActionContextKind { selection, url, meetingNotice, text }

class ActionContext {
  const ActionContext({
    this.selectedText,
    this.url,
    this.contentRef,
    this.sourceScope,
    this.readOnly = true,
  });

  final String? selectedText;
  final String? url;
  final String? contentRef;
  final String? sourceScope;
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
    if (text.isNotEmpty && text.length <= 60000) {
      result.add(ContextActionSuggestion(
        id: 'save',
        label: '保存到内容库',
        detail: '使用现有 B05 ContentBridge，不建立第二份存储',
        draft: ActionDraft(ActionIds.save, {'text': text}),
      ));
    }
    result.add(const ContextActionSuggestion(
      id: 'ai',
      label: 'AI 生成草稿',
      detail: '仅在你再次确认后发送本次选区给已配置模型服务',
      ai: true,
    ));
    return result.take(5).toList(growable: false);
  }

  ActionDraft? meetingDraft(ActionContext context, {ActionClock? clock}) {
    final text = context.selectedText?.trim();
    if (text == null || text.isEmpty) return null;
    final now = (clock ?? DateTime.now)().toLocal();
    final date = _date(text, now);
    final time = _time(text);
    if (date == null || time == null) return null;

    final title = _title(text);
    if (title == null) return null;
    final location = _capture(
      RegExp(r'(?:^|\n)\s*(?:会议地点|地点|地址)\s*[:：]\s*([^\r\n]+)'),
      text,
    );
    final duration = _durationMinutes(text);
    return ActionDraft(ActionIds.calendar, {
      'title': title,
      'date': _dateText(date),
      'hour': time.$1,
      'minute': time.$2,
      'durationMinutes': duration,
      if (location != null) 'location': location,
    });
  }

  static DateTime? _date(String text, DateTime now) {
    final relative = RegExp(r'今天|明天|后天').firstMatch(text)?.group(0);
    if (relative != null) {
      final offset = relative == '今天' ? 0 : relative == '明天' ? 1 : 2;
      return DateTime(now.year, now.month, now.day + offset);
    }
    final full = RegExp(
      r'(?:^|[^\d])(\d{4})[-/年](\d{1,2})[-/月](\d{1,2})(?:日)?(?:$|[^\d])',
    ).firstMatch(text);
    if (full != null) {
      return _safeDate(
        int.parse(full.group(1)!),
        int.parse(full.group(2)!),
        int.parse(full.group(3)!),
      );
    }
    final short = RegExp(r'(?:^|[^\d])(\d{1,2})月(\d{1,2})日?(?:$|[^\d])')
        .firstMatch(text);
    if (short != null) {
      return _safeDate(
        now.year,
        int.parse(short.group(1)!),
        int.parse(short.group(2)!),
      );
    }
    return null;
  }

  static DateTime? _safeDate(int year, int month, int day) {
    final date = DateTime(year, month, day);
    return date.year == year && date.month == month && date.day == day
        ? date
        : null;
  }

  static (int, int)? _time(String text) {
    final clock = RegExp(r'(?:^|[^\d])([01]?\d|2[0-3]):([0-5]\d)(?:$|[^\d])')
        .firstMatch(text);
    if (clock != null) {
      return (int.parse(clock.group(1)!), int.parse(clock.group(2)!));
    }
    try {
      return DeterministicActionParser.parseTime(text);
    } on ActionInputException {
      return null;
    }
  }

  static int _durationMinutes(String text) {
    final match = RegExp(
      r'(?:时长|持续)\s*[:：]?\s*(\d{1,3})\s*(分钟|小时)',
    ).firstMatch(text);
    if (match == null) return 60;
    final value = int.parse(match.group(1)!);
    final minutes = match.group(2) == '小时' ? value * 60 : value;
    return minutes.clamp(1, 1440).toInt();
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
