import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_context_adapter.dart';

void main() {
  test('Browser selection captures exact identity and generation', () {
    final snapshot = ActionContextAdapter.fromBrowserSelection(
      pageId: 'page-1', navigationGeneration: 3,
      selectedText: '明确选择', url: 'https://example.org/page');
    expect(snapshot.sourceScope, 'browser_selection');
    expect(snapshot.selectedText, '明确选择');
    expect(snapshot.url, 'https://example.org/page');
    expect(ActionContextAdapter.isCurrent(snapshot,
        sourceId: 'page-1', navigationGeneration: 3), isTrue);
    expect(ActionContextAdapter.isCurrent(snapshot,
        sourceId: 'page-1', navigationGeneration: 4), isFalse);
    expect(ActionContextAdapter.isCurrent(snapshot,
        sourceId: 'page-2', navigationGeneration: 3), isFalse);
  });

  test('Browser snapshot rejects unsafe and oversized inputs', () {
    expect(() => ActionContextAdapter.fromBrowserSelection(
        pageId: '', navigationGeneration: 0, selectedText: 'hello'),
        throwsFormatException);
    expect(() => ActionContextAdapter.fromBrowserSelection(
        pageId: 'p', navigationGeneration: -1, selectedText: 'hello'),
        throwsFormatException);
    expect(() => ActionContextAdapter.fromBrowserSelection(
        pageId: 'p', navigationGeneration: 1, url: 'javascript:alert(1)'),
        throwsFormatException);
    expect(() => ActionContextAdapter.fromBrowserSelection(
        pageId: 'p', navigationGeneration: 1, selectedText: List<String>.filled(60001, 'x').join()),
        throwsFormatException);
  });
}
