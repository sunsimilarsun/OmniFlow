import 'package:flutter/material.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';

class BrowserPage extends StatefulWidget {
  const BrowserPage({super.key, required this.url});
  final String url;
  @override
  State<BrowserPage> createState() => _BrowserPageState();
}

class _BrowserPageState extends State<BrowserPage> {
  double _progress = 0;
  String? _error;
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('简易浏览器（v0.1）')),
      body: Column(children: [
        if (_progress < 1) LinearProgressIndicator(value: _progress),
        if (_error != null) MaterialBanner(
          content: Text(_error!), actions: [TextButton(onPressed: () => setState(() => _error = null), child: const Text('关闭'))]),
        Expanded(child: InAppWebView(
          initialUrlRequest: URLRequest(url: WebUri(widget.url)),
          onProgressChanged: (controller, value) {
            if (mounted) setState(() => _progress = value / 100);
          },
          onReceivedError: (controller, request, error) {
            if (request.isForMainFrame == true && mounted) {
              setState(() => _error = '页面加载失败：${error.description}');
            }
          },
        )),
      ]),
    );
  }
}
