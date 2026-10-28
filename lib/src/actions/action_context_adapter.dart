import 'action_context.dart';

/// Immutable, explicitly captured context. Never reads the clipboard, WebView
/// state or B05 database on its own. Callers must verify source freshness.
class ActionContextAdapter {
  const ActionContextAdapter._();

  static const int maxSelectedText = 60000;
  static const int maxUrl = 8000;

  static void _identity(String sourceId, int navigationGeneration,
      {int? revision}) {
    if (sourceId.trim().isEmpty || sourceId.length > 256 ||
        sourceId.contains('\u0000') ||
        navigationGeneration < 0 || navigationGeneration > 0x7fffffff ||
        (revision != null && (revision < 1 || revision > 0x7fffffff))) {
      throw const FormatException('Invalid action source identity or generation');
    }
  }

  static String? _webUrl(String? raw) {
    if (raw == null || raw.trim().isEmpty) return null;
    final value = raw.trim();
    if (value.length > maxUrl || value.contains(RegExp(r'\s')) ||
        value.contains('\u0000')) return null;
    final uri = Uri.tryParse(value);
    if (uri == null || !uri.hasAuthority || uri.host.isEmpty ||
        uri.userInfo.isNotEmpty ||
        (uri.scheme != 'http' && uri.scheme != 'https')) return null;
    return value;
  }

  /// Contract for a later native Browser entry. Only explicit selection/URL
  /// snapshots may reach Action Hub, and navigation generations never mix.
  static ActionContext fromBrowserSelection({
    required String pageId,
    required int navigationGeneration,
    String? selectedText,
    String? url,
  }) {
    _identity(pageId, navigationGeneration);
    final text = selectedText?.trim();
    if (text != null &&
        (text.length > maxSelectedText || text.contains('\u0000'))) {
      throw const FormatException('Selected text exceeds context limit');
    }
    final checkedUrl = _webUrl(url);
    if ((text == null || text.isEmpty) && checkedUrl == null) {
      throw const FormatException('No explicit browser selection or URL');
    }
    return ActionContext(
      selectedText: text == null || text.isEmpty ? null : text,
      url: checkedUrl,
      sourceId: pageId,
      navigationGeneration: navigationGeneration,
      sourceScope: 'browser_selection',
      readOnly: true,
    );
  }

  /// Check again *after* an async read, before displaying a captured context.
  /// No stale page/record is silently rebound to a different source.
  static bool isCurrent(ActionContext context, {
    required String sourceId,
    required int navigationGeneration,
    int? sourceRevision,
  }) => context.sourceId != null &&
      context.navigationGeneration != null &&
      context.sourceId == sourceId &&
      context.navigationGeneration == navigationGeneration &&
      (context.sourceRevision == null ||
          context.sourceRevision == sourceRevision);
}
