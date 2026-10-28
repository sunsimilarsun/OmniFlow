#!/usr/bin/env python3
"""Run the actual B05 Room SQL declarations in host SQLite.

This smoke test validates migration/DAO SQL semantics only. It does not compile
Room annotations, generate schema hashes or substitute for Android tests.
"""
from __future__ import annotations

from pathlib import Path
import re
import sqlite3
import unittest

ROOT = Path(__file__).resolve().parents[1]
DATABASE_KT = ROOT / "native/android/content/ContentDatabase.kt"
DAO_KT = ROOT / "native/android/content/ContentDao.kt"
TOKEN = "w616c706861"  # CjkTokenCodec.index("alpha")


def production_sql_for(method: str) -> str:
    code = DAO_KT.read_text(encoding="utf-8")
    method_at = code.find("fun " + method + "(")
    if method_at < 0:
        raise AssertionError("Missing DAO method: " + method)
    prefix = code[:method_at]
    query_at = prefix.rfind('@Query("""')
    if query_at < 0:
        raise AssertionError("Missing @Query for: " + method)
    suffix = code[query_at + len('@Query("""'):]
    return suffix.split('""")', 1)[0]


def migration_fts_sql() -> str:
    code = DATABASE_KT.read_text(encoding="utf-8")
    match = re.search(
        r'"(CREATE VIRTUAL TABLE IF NOT EXISTS `content_fts` USING FTS4\([^"]+\))"',
        code,
    )
    if not match:
        raise AssertionError("Room v2 FTS migration SQL is absent")
    return match.group(1)


class ContentFtsSqlTests(unittest.TestCase):
    def setUp(self) -> None:
        self.db = sqlite3.connect(":memory:")
        self.db.executescript("""
            CREATE TABLE content_item(
                local_id INTEGER PRIMARY KEY, item_id TEXT NOT NULL UNIQUE,
                kind TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL,
                body_hash TEXT NOT NULL,
                source_label TEXT NOT NULL, body_state TEXT NOT NULL,
                body_coverage TEXT NOT NULL, revision INTEGER NOT NULL,
                updated_at INTEGER NOT NULL, read_at INTEGER,
                favorite INTEGER NOT NULL, deleted_at INTEGER, archived_at INTEGER,
                inbox_pending INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE index_state(
                item_id TEXT PRIMARY KEY, indexed_revision INTEGER NOT NULL,
                tokenizer_version INTEGER NOT NULL, state TEXT NOT NULL
            );
            CREATE TABLE content_tag(item_id TEXT, tag_id TEXT);
            CREATE TABLE tag(tag_id TEXT, normalized_name TEXT);
        """)
        self.db.execute(migration_fts_sql())

    def tearDown(self) -> None:
        self.db.close()

    def item(self, row: int, state: str = "indexed", revision: int = 1) -> None:
        self.db.execute(
            "INSERT INTO content_item VALUES (?,?,'note','A','alpha','hash','','user_authored','full',?, ?,NULL,0,NULL,NULL,0)",
            (row, str(row), revision, row),
        )
        self.db.execute(
            "INSERT INTO content_fts(rowid,title_terms,body_terms,source_terms) VALUES (?, '', ?, '')",
            (row, TOKEN),
        )
        self.db.execute(
            "INSERT INTO index_state VALUES (?,?,1,?)",
            (str(row), revision, state),
        )

    def candidates(self, skip: int = 0, take: int = 20, inbox_only: bool = False,
                   exclude_kind: str | None = None):
        return self.db.execute(production_sql_for("searchCandidates"), {
            "matchArgument": '"' + TOKEN + '"',
            "tokenizerVersion": 1, "kind": None, "excludeKind": exclude_kind,
            "favoriteOnly": False, "unreadOnly": False, "inboxOnly": inbox_only,
            "tagName": None,
            "take": take, "skip": skip,
        }).fetchall()

    def test_inbox_filter_uses_real_fts_and_list_dao_sql(self):
        self.item(1)
        self.item(2)
        self.db.execute("UPDATE content_item SET inbox_pending=1 WHERE item_id='1'")
        self.assertEqual([row[1] for row in self.candidates(inbox_only=True)], ["1"])
        self.assertEqual(len(self.candidates(inbox_only=False)), 2)
        params = {
            "kind": None, "favoriteOnly": False, "unreadOnly": False,
            "inboxOnly": True, "archivedOnly": False,
            "tagName": None, "titlePattern": None, "textPattern": None,
            "beforeTime": None, "beforeId": None, "take": 10,
        }
        rows = self.db.execute(production_sql_for("page"), params).fetchall()
        self.assertEqual([row[1] for row in rows], ["1"])
        self.db.execute("UPDATE content_item SET inbox_pending=0 WHERE item_id='1'")
        self.assertEqual(len(self.candidates(inbox_only=True)), 0)

    def test_fts4_migration_creates_expected_columns(self):
        columns = [entry[1] for entry in self.db.execute("PRAGMA table_info(content_fts)")]
        self.assertEqual(columns, ["title_terms", "body_terms", "source_terms"])
        self.item(1)
        self.assertEqual(len(self.candidates()), 1)

    def test_search_can_exclude_notes_without_hiding_other_content(self):
        self.item(1)
        self.item(2)
        self.db.execute("UPDATE content_item SET kind='web' WHERE item_id='2'")
        self.assertEqual({row[1] for row in self.candidates()}, {"1", "2"})
        self.assertEqual([row[1] for row in self.candidates(exclude_kind="note")], ["2"])
        self.assertEqual([row[1] for row in self.candidates(exclude_kind="web")], ["1"])

    def test_actual_search_dao_excludes_stale_failed_and_deleted_rows(self):
        for row in range(1, 74):
            self.item(row)
        found = []
        skip = 0
        while True:
            batch = self.candidates(skip=skip)
            found.extend(row[1] for row in batch)
            skip += len(batch)
            if len(batch) < 20:
                break
        self.assertEqual(len(found), 73)
        self.assertEqual(len(set(found)), 73)
        self.db.execute("UPDATE content_item SET revision=2 WHERE item_id='4'")
        self.db.execute("UPDATE index_state SET state='failed' WHERE item_id='8'")
        self.db.execute("UPDATE content_item SET deleted_at=10 WHERE item_id='9'")
        self.assertEqual(len(self.candidates(take=100)), 70)

    def test_actual_pending_dao_bounds_rebuild_scope(self):
        for row in range(1, 41):
            self.item(row)
        self.db.execute("DELETE FROM index_state")
        result = self.db.execute(production_sql_for("pendingIndexItemIds"), {
            "tokenizerVersion": 1, "take": 32,
        }).fetchall()
        self.assertEqual(len(result), 32)
        has_pending = self.db.execute(production_sql_for("hasPendingIndex"), {
            "tokenizerVersion": 1,
        }).fetchone()[0]
        self.assertEqual(has_pending, 1)

    def test_carry_revision_query_preserves_fts_readiness(self):
        self.item(1)
        self.db.execute("UPDATE content_item SET revision=2 WHERE item_id='1'")
        self.assertEqual(len(self.candidates()), 0)
        updated = self.db.execute(production_sql_for("carryIndexRevision"), {
            "itemId": "1", "expectedRevision": 1,
            "nextRevision": 2, "tokenizerVersion": 1,
        }).rowcount
        self.assertEqual(updated, 1)
        self.assertEqual(len(self.candidates()), 1)


if __name__ == "__main__":
    unittest.main()
