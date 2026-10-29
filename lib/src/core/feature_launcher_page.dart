import 'package:flutter/material.dart';

/// A verification-host entry for a native feature; no feature implementation
/// or network work starts until the user explicitly opens it.
class FeatureLauncherPage extends StatefulWidget {
  const FeatureLauncherPage({super.key, required this.title, required this.open});
  final String title;
  final Future<void> Function() open;
  @override
  State<FeatureLauncherPage> createState() => _FeatureLauncherPageState();
}

class _FeatureLauncherPageState extends State<FeatureLauncherPage> {
  bool _opening = false;
  Future<void> _open() async {
    if (_opening) return;
    setState(() => _opening = true);
    try {
      await widget.open();
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('当前模块无法打开，请检查模块状态后重试')),
        );
      }
    } finally {
      if (mounted) setState(() => _opening = false);
    }
  }
  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(widget.title)),
    body: Center(child: FilledButton(
      onPressed: _opening ? null : _open,
      child: Text('打开${widget.title}'),
    )),
  );
}
