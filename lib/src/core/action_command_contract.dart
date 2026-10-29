/// Shared finite command grammar and immutable draft; no execution approval.
typedef ActionClock = DateTime Function();

class ActionInputException implements Exception {
  const ActionInputException(this.message, {this.field});
  final String message;
  final String? field;
  @override
  String toString() => message;
}

class ActionIds {
  static const openApp = 'open_app',
      search = 'search',
      alarm = 'alarm',
      calendar = 'calendar_draft',
      copy = 'copy_text',
      save = 'save_content';
  static const all = {openApp, search, alarm, calendar, copy, save};
}

class ActionDraft {
  ActionDraft(this.actionId, Map<String, Object?> values)
    : arguments = Map.unmodifiable(values);
  final String actionId;
  final Map<String, Object?> arguments;
}

/// Deliberately finite grammar. Time always uses the device-local clock.
class DeterministicActionParser {
  const DeterministicActionParser();
  static final _time = RegExp(
    r'(凌晨|早上|上午|中午|下午|晚上)?([0-2]?\d|[一二三四五六七八九十]{1,3})点(半|[0-9]{1,2}分?|[一二三四五六七八九十]{1,3}分?)?',
  );
  ActionDraft parse(String raw, {ActionClock? clock}) {
    final value = raw.trim();
    if (value.isEmpty || value.length > 12000) {
      throw const ActionInputException('请输入不超过 12000 字的明确指令');
    }
    if (value.startsWith('打开')) {
      return ActionDraft(ActionIds.openApp, {
        'appName': value.substring(2).trim(),
      });
    }
    final search = RegExp(r'^用(.+?)搜索(.+)$').firstMatch(value);
    if (search != null) {
      return ActionDraft(ActionIds.search, {
        'sourceName': search.group(1)!.trim(),
        'query': search.group(2)!.trim(),
      });
    }
    if (value.startsWith('设置') && value.endsWith('闹钟')) {
      if (RegExp(r'今天|明天|后天|\d{4}[-/年]\d').hasMatch(value)) {
        throw const ActionInputException('闹钟 Intent 不支持指定日期，请使用日历草稿');
      }
      final time = parseTime(value);
      return ActionDraft(ActionIds.alarm, {'hour': time.$1, 'minute': time.$2});
    }
    if (value.startsWith('新建') && value.endsWith('日程')) {
      final dateMatch = RegExp(
        r'今天|明天|后天|\d{4}-\d{1,2}-\d{1,2}',
      ).firstMatch(value);
      if (dateMatch == null) {
        throw const ActionInputException(
          '请输入日程日期（今天、明天、后天或 YYYY-MM-DD）',
          field: 'date',
        );
      }
      final time = parseTime(value);
      final timeMatch = _time.firstMatch(value)!;
      var title = value
          .substring(2, value.length - 2)
          .replaceFirst(dateMatch.group(0)!, '')
          .replaceFirst(timeMatch.group(0)!, '')
          .trim();
      title = title
          .replaceFirst(RegExp(r'^的'), '')
          .replaceFirst(RegExp(r'的$'), '')
          .trim();
      if (title.isEmpty) {
        throw const ActionInputException('日程标题不能为空', field: 'title');
      }
      final now = (clock ?? DateTime.now)().toLocal();
      final date = switch (dateMatch.group(0)!) {
        '今天' => DateTime(now.year, now.month, now.day),
        '明天' => DateTime(now.year, now.month, now.day + 1),
        '后天' => DateTime(now.year, now.month, now.day + 2),
        final String text => _date(text),
      };
      return ActionDraft(ActionIds.calendar, {
        'title': title,
        'date': _dateText(date),
        'hour': time.$1,
        'minute': time.$2,
        'durationMinutes': 60,
      });
    }
    final save = RegExp(
      r'^把(.+?)保存(?:为笔记|到内容库)$',
      dotAll: true,
    ).firstMatch(value);
    if (save != null) {
      final text = save.group(1)!.trim();
      return ActionDraft(ActionIds.save, {
        'text': text == '这段文字' || text == '选中文字' ? '' : text,
      });
    }
    final copy = RegExp(r'^复制(.+)$', dotAll: true).firstMatch(value);
    if (copy != null) {
      final text = copy.group(1)!.trim();
      return ActionDraft(ActionIds.copy, {
        'text': text == '这段文字' || text == '选中文字' ? '' : text,
      });
    }
    throw const ActionInputException('支持：打开应用、用来源搜索、设置时分闹钟、新建日程、复制文字和保存笔记');
  }

  // Expose the same finite grammar to explicit-context detection so multiple
  // conflicting times can be rejected instead of choosing the first match.
  static Iterable<RegExpMatch> timeMatches(String value) =>
      _time.allMatches(value);

  static (int, int) parseTime(String value) {
    final match = _time.firstMatch(value);
    if (match == null) {
      throw const ActionInputException('请输入明确时间，例如下午三点半', field: 'hour');
    }
    final tail = value.substring(match.end);
    if (RegExp(r'^[0-9]+').hasMatch(tail)) {
      throw const ActionInputException('分钟必须在 0—59 之间', field: 'minute');
    }
    var hour = _cnNumber(match.group(2)!);
    final prefix = match.group(1);
    if (prefix != null) {
      if (hour < 1 || hour > 12) {
        throw const ActionInputException('带上午/下午前缀须使用 1—12 点');
      }
      if ((prefix == '下午' || prefix == '晚上') && hour < 12) hour += 12;
      if ((prefix == '凌晨' || prefix == '早上' || prefix == '上午') && hour == 12)
        hour = 0;
      if (prefix == '中午' && hour < 11) hour += 12;
    }
    final suffix = match.group(3);
    final minute = suffix == '半'
        ? 30
        : suffix == null
        ? 0
        : _cnNumber(suffix.replaceAll('分', ''));
    if (hour > 23 || minute > 59) {
      throw const ActionInputException('时间必须在 00:00—23:59 范围内');
    }
    return (hour, minute);
  }

  static int _cnNumber(String raw) {
    if (RegExp(r'^\d+$').hasMatch(raw)) return int.parse(raw);
    const values = {
      '一': 1,
      '二': 2,
      '三': 3,
      '四': 4,
      '五': 5,
      '六': 6,
      '七': 7,
      '八': 8,
      '九': 9,
    };
    if (raw == '十') return 10;
    if (values.containsKey(raw)) return values[raw]!;
    if (raw.startsWith('十') && values.containsKey(raw.substring(1))) {
      return 10 + values[raw.substring(1)]!;
    }
    if (raw.endsWith('十') &&
        values.containsKey(raw.substring(0, raw.length - 1))) {
      return values[raw.substring(0, raw.length - 1)]! * 10;
    }
    final parts = raw.split('十');
    if (parts.length == 2 &&
        values.containsKey(parts[0]) &&
        values.containsKey(parts[1])) {
      return values[parts[0]]! * 10 + values[parts[1]]!;
    }
    throw const ActionInputException('无法识别中文时间数字');
  }

  static DateTime _date(String text) {
    final parts = text.split('-').map(int.parse).toList();
    final d = DateTime(parts[0], parts[1], parts[2]);
    if (d.year != parts[0] || d.month != parts[1] || d.day != parts[2]) {
      throw const ActionInputException('日期不存在', field: 'date');
    }
    return d;
  }

  static String _dateText(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
}
