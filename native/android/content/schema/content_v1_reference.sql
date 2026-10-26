-- B05 executable contract fixture, NOT a production Room migration script.
-- Room entities/DAO must reproduce and test these invariants before integration.
PRAGMA foreign_keys = ON;
CREATE TABLE content_item (
    local_id INTEGER PRIMARY KEY AUTOINCREMENT,
    item_id TEXT NOT NULL UNIQUE,
    kind TEXT NOT NULL CHECK(kind IN ('web','rss','note','ai_summary','file_ref','media_ref')),
    title TEXT NOT NULL CHECK(length(title) BETWEEN 1 AND 300),
    body TEXT NOT NULL DEFAULT '',
    body_format TEXT NOT NULL DEFAULT 'plain' CHECK(body_format = 'plain'),
    body_state TEXT NOT NULL CHECK(body_state IN ('link_only','extracted','user_authored','generated','unavailable')),
    body_coverage TEXT NOT NULL CHECK(body_coverage IN ('none','excerpt','full')),
    origin_url TEXT,
    source_label TEXT NOT NULL DEFAULT '',
    revision INTEGER NOT NULL DEFAULT 1 CHECK(revision >= 1),
    body_hash TEXT NOT NULL CHECK(length(body_hash) = 64),
    created_at INTEGER NOT NULL CHECK(created_at >= 0),
    updated_at INTEGER NOT NULL CHECK(updated_at >= created_at),
    read_at INTEGER CHECK(read_at IS NULL OR read_at >= 0),
    favorite INTEGER NOT NULL DEFAULT 0 CHECK(favorite IN (0,1)),
    archived_at INTEGER CHECK(archived_at IS NULL OR archived_at >= 0),
    deleted_at INTEGER CHECK(deleted_at IS NULL OR deleted_at >= 0),
    CHECK((body_state IN ('link_only','unavailable') AND body = '' AND body_coverage = 'none') OR
          (body_state NOT IN ('link_only','unavailable') AND length(body) > 0 AND body_coverage != 'none')),
    CHECK(body_state != 'link_only' OR (origin_url IS NOT NULL AND length(origin_url) > 0)),
    CHECK(kind != 'web' OR (origin_url IS NOT NULL AND length(origin_url) > 0)),
    CHECK(kind != 'note' OR body_state = 'user_authored'),
    CHECK(kind != 'ai_summary' OR body_state = 'generated'),
    CHECK(kind NOT IN ('web','rss') OR body_state IN ('link_only','extracted','unavailable')),
    CHECK(body_state NOT IN ('user_authored','generated') OR body_coverage = 'full')
);
CREATE INDEX content_updated ON content_item(updated_at DESC, local_id DESC);
CREATE TABLE source_link (
    owner TEXT NOT NULL, source_key TEXT NOT NULL,
    item_id TEXT NOT NULL REFERENCES content_item(item_id) ON DELETE CASCADE,
    captured_at INTEGER NOT NULL CHECK(captured_at >= 0),
    source_revision TEXT, original_url TEXT,
    PRIMARY KEY(owner, source_key)
);
CREATE INDEX source_by_item ON source_link(item_id);
CREATE TABLE tag (
    tag_id TEXT PRIMARY KEY NOT NULL,
    display_name TEXT NOT NULL,
    normalized_name TEXT NOT NULL UNIQUE
);
CREATE TABLE content_tag (
    item_id TEXT NOT NULL REFERENCES content_item(item_id) ON DELETE CASCADE,
    tag_id TEXT NOT NULL REFERENCES tag(tag_id) ON DELETE CASCADE,
    PRIMARY KEY(item_id, tag_id)
);
CREATE TABLE index_state (
    item_id TEXT PRIMARY KEY NOT NULL REFERENCES content_item(item_id) ON DELETE CASCADE,
    indexed_revision INTEGER NOT NULL CHECK(indexed_revision >= 1),
    tokenizer_version INTEGER NOT NULL CHECK(tokenizer_version >= 1),
    state TEXT NOT NULL CHECK(state IN ('pending','indexed','failed'))
);
CREATE VIRTUAL TABLE content_fts USING fts4(title_terms, body_terms, source_terms);
-- Index writes run in a DAO transaction. Search must join content_item and
-- filter deleted_at/archived_at. It must verify candidate text with the same
-- tokenizer version; do not return raw FTS rows to the UI.
