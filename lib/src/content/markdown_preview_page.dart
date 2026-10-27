import 'package:flutter/material.dart';
import 'package:flutter_markdown_plus/flutter_markdown_plus.dart';

/// Opt-in preview of a user-authored, locally saved Markdown note.
/// Never download remote Markdown images or follow links implicitly.
class MarkdownPreviewPage extends StatelessWidget {
  const MarkdownPreviewPage({
    super.key,
    required this.title,
    required this.source,
  });

  final String title;
  final String source;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(title)),
    body: SafeArea(child: SingleChildScrollView(
      padding: const EdgeInsets.all(16),
      child: MarkdownBody(
        data: source,
        selectable: true,
        imageBuilder: (uri, title, alt) => Text('[图片：${alt ?? uri.toString()}，未自动加载]'),
        onTapLink: (label, href, title) {},
      ),
    )),
  );
}
