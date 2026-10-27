import 'package:flutter/material.dart';

import 'content_client.dart';
import 'content_library_page.dart';

/// Exact native Router search target. B05 remains the sole repository/writer.
/// Constructed only after an explicit tap, never during Router first frame.
class ContentSearchTargetPage extends StatefulWidget {
  const ContentSearchTargetPage({super.key, required this.itemId});
  final String itemId;

  @override
  State<ContentSearchTargetPage> createState() => _ContentSearchTargetPageState();
}

class _ContentSearchTargetPageState extends State<ContentSearchTargetPage> {
  late final ContentClient _client;

  @override
  void initState() {
    super.initState();
    _client = ContentClient();
  }

  @override
  void dispose() {
    _client.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) =>
      ContentDetailPage(itemId: widget.itemId, client: _client);
}
