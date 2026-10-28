import 'package:flutter/material.dart';

import 'content_client.dart';
import 'documents_workspace_client.dart';
import 'primary_markdown_notes_page.dart';

/// F0 retired entry compatibility shim. The former Room -> SAF candidate
/// migration, batch stage, attestation, commit and source-recovery controls
/// are no longer part of the user workflow.
///
/// Retain the constructor temporarily so historical callers/tests still build,
/// but DO NOT open/read ContentClient, copy old NOTE rows, or stage old data.
/// The only active destination is new file-primary Notes/Fresh.
class DocumentsWorkspacePage extends StatelessWidget {
  const DocumentsWorkspacePage({
    super.key,
    required this.client,
    this.documents = const DocumentsWorkspaceClient(),
  });

  /// A historical argument. Never consulted by this retired entry.
  final ContentClient client;
  final DocumentsWorkspaceClient documents;

  @override
  Widget build(BuildContext context) => PrimaryMarkdownNotesPage(
    documents: documents,
  );
}
