import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_context.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/portable_ai_archive.dart';
import 'package:omniflow/src/ai/portable_ai_draft.dart';

void main() {
  final now = DateTime.utc(2026, 10, 27, 12);

  test('Unicode messages and stable references round-trip without secrets', () {
    final archive = PortableAiArchive(
      activeConversationId: 'conversation-1',
      configuredModelId: 'models/gpt-4.1',
      conversations: [
        PortableAiConversation(
          id: 'conversation-1', title: '数学 √2 与 emoji',
          updatedAt: now,
          messages: [
            PortableAiMessage(
              id: 'msg-1', role: AiRole.user,
              state: AiMessageState.complete,
              text: '研究 f(x)=x²；含有换行\n第二行 🙂',
              createdAt: now,
              sources: const [
                PortableAiSourceRef(
                  module: 'b05', nativeId: 'content-7',
                  kind: 'NOTE', revision: 3, contentHash: 'abc123',
                ),
              ],
            ),
          ],
        ),
      ],
    );
    final text = archive.encode();
    expect(text, isNot(contains('apiKey')));
    expect(text, isNot(contains('Authorization')));
    expect(text, isNot(contains('approval')));
    expect(text, isNot(contains('baseUrl')));
    final decoded = PortableAiArchive.decode(text);
    expect(decoded.activeConversationId, 'conversation-1');
    expect(decoded.conversations.single.messages.single.text,
        '研究 f(x)=x²；含有换行\n第二行 🙂');
    expect(decoded.conversations.single.messages.single.sources.single.revision, 3);
  });

  test('unrecognized metadata, duplicate identities and unknown schema fail closed', () {
    final archive = PortableAiArchive(
      conversations: [
        PortableAiConversation(
          id: 'chat', title: 'x', updatedAt: now,
          messages: const [
            PortableAiMessage(id: '1', role: AiRole.user,
                text: 'x', state: AiMessageState.complete),
          ],
        ),
      ],
    );
    final original = jsonDecode(archive.encode()) as Map<String, dynamic>;
    original['apiKey'] = 'should-never-be-imported';
    expect(() => PortableAiArchive.decode(jsonEncode(original)),
        throwsFormatException);
    original.remove('apiKey');
    original['schemaVersion'] = 2;
    expect(() => PortableAiArchive.decode(jsonEncode(original)),
        throwsFormatException);
    original['schemaVersion'] = 1;
    original['conversations'].add(original['conversations'][0]);
    expect(() => PortableAiArchive.decode(jsonEncode(original)),
        throwsFormatException);
  });

  test('reopen converts streaming to interrupted, never claims a live stream', () {
    final archive = PortableAiArchive(conversations: [
      PortableAiConversation(
        id: 'chat', title: 'x', updatedAt: now,
        messages: const [
          PortableAiMessage(id: 'msg', role: AiRole.assistant,
              text: 'partial', state: AiMessageState.streaming),
        ],
      ),
    ]);
    final decoded = PortableAiArchive.decode(archive.encode());
    expect(decoded.conversations.single.messages.single.state,
        AiMessageState.interrupted);
  });

  test('revoked source invalidates the entire related conversation', () {
    final archive = PortableAiArchive(
      activeConversationId: 'a',
      conversations: [
        PortableAiConversation(
          id: 'a', title: 'source-linked', updatedAt: now,
          messages: const [
            PortableAiMessage(
              id: 'm', role: AiRole.user, state: AiMessageState.complete,
              text: '引用', sources: [
                PortableAiSourceRef(module: 'b05', nativeId: 'deleted'),
              ],
            ),
            PortableAiMessage(
              id: 'reply', role: AiRole.assistant,
              text: 'possibly copied secret',
              state: AiMessageState.complete,
            ),
          ],
        ),
        PortableAiConversation(
          id: 'b', title: 'unrelated', updatedAt: now,
          messages: const [],
        ),
      ],
    );
    final cleaned = archive.withoutRevokedSources({'b05:deleted'});
    expect(cleaned.conversations.map((c) => c.id), ['b']);
    expect(cleaned.activeConversationId, isNull);
    expect(cleaned.encode(), isNot(contains('possibly copied secret')));
  });

  test('backup restore requires applying durable source revocations', () {
    final archive = PortableAiArchive(conversations: [
      PortableAiConversation(
        id: 'source-chat', title: 'sensitive', updatedAt: now,
        messages: const [
          PortableAiMessage(
            id: 'm', role: AiRole.user, state: AiMessageState.complete,
            text: 'private body', sources: [
              PortableAiSourceRef(module: 'b05', nativeId: 'revoked'),
            ],
          ),
        ],
      ),
    ]);
    final restored = PortableAiArchive.decodeForRestore(
      archive.encode(), revokedSourceKeys: {'b05:revoked'},
    );
    expect(restored.conversations, isEmpty);
    expect(restored.encode(), isNot(contains('private body')));

    final draft = PortableAiDraft(
      requestId: 'revoked-draft', sourceScreen: 'router',
      createdAt: now, rawInput: 'private excerpt',
      sourceRefs: const [
        PortableAiSourceRef(module: 'b05', nativeId: 'revoked'),
      ],
    );
    expect(() => PortableAiDraft.restoreFromMarkdown(
      draft.toMarkdown(), revokedSourceKeys: {'b05:revoked'},
    ), throwsA(isA<PortableAiDraftSourceRevoked>()));
  });

  test('legacy selected snapshots block cutover instead of silently losing excerpts', () {
    final legacy = AiChatData(
      activeConversationId: 'with-ref',
      conversations: [
        AiConversation(
          id: 'with-ref', title: '旧内容引用', updatedAt: now,
          messages: const [
            AiChatMessage(
              id: '1', role: AiRole.user, content: '总结',
              contexts: [
                AiChatContext(
                  kind: 'content_snapshot',
                  referenceId: 'content:some-id:rev3',
                  title: '源', excerpt: '源内容可能含敏感正文',
                ),
              ],
            ),
          ],
        ),
        AiConversation(
          id: 'plain', title: '纯文本', updatedAt: now,
          messages: const [
            AiChatMessage(id: '2', role: AiRole.user, content: '安全内容'),
          ],
        ),
      ],
    );
    final preview = LegacyAiPortablePreview.inspect(
      legacy, purgedSourceIds: const {},
    );
    expect(preview.isComplete, isFalse);
    expect(preview.blockedConversationIds, ['with-ref']);
    expect(preview.candidate.conversations.single.id, 'plain');
    expect(preview.candidate.encode(), isNot(contains('源内容可能含敏感正文')));

    final purged = LegacyAiPortablePreview.inspect(
      legacy, purgedSourceIds: {'some-id'},
    );
    expect(purged.purgedConversationCount, 1);
    expect(purged.candidate.conversations.single.id, 'plain');
  });

  test('Markdown draft preserves original input and reports uncertain restart', () {
    const raw = '原问题？\n\n<!-- another -->\n求 x² 的导数 🙂';
    final draft = PortableAiDraft(
      requestId: 'router-1', rawInput: raw, createdAt: now,
      sourceScreen: 'router', searchScope: 'all',
      sourceRefs: const [
        PortableAiSourceRef(module: 'b05', nativeId: 'note-1'),
      ],
    );
    final text = draft.toMarkdown();
    expect(PortableAiDraft.fromMarkdown(text).rawInput, raw);
    expect(PortableAiDraft.fromMarkdown(text)
        .referencesRevokedSources({'b05:note-1'}), isTrue);

    final reserved = draft.withState(PortableAiDraftState.dispatchReserved);
    final restored = PortableAiDraft.fromMarkdown(reserved.toMarkdown());
    expect(restored.state, PortableAiDraftState.deliveryUnknown);
    expect(restored.mustNotAutoSend, isTrue);
  });

  test('Markdown draft rejects forged credentials, replay and missing receipt', () {
    final draft = PortableAiDraft(
      requestId: 'request-2', rawInput: '问题', sourceScreen: 'router',
      createdAt: now,
    );
    final raw = draft.toMarkdown();
    final injected = raw.replaceFirst(
      '"schemaVersion":1,', '"schemaVersion":1,"authorization":"Bearer x",',
    );
    expect(() => PortableAiDraft.fromMarkdown(injected),
        throwsFormatException);
    expect(() => draft.withState(PortableAiDraftState.acknowledged)
        .toMarkdown(), throwsFormatException);
    final acked = draft.withState(
      PortableAiDraftState.acknowledged, deliveredMessageId: 'b07-msg-7',
    );
    expect(PortableAiDraft.fromMarkdown(acked.toMarkdown())
        .deliveredMessageId, 'b07-msg-7');
  });
}
