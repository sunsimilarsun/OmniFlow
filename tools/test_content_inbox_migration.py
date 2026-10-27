#!/usr/bin/env python3
"""Host SQLite check of the actual Room v2 export and 2→3 migration SQL.

No claim of Android Room/KAPT compilation, identity-hash export, or a physical
device upgrade. Those remain separate required acceptance gates.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
DATABASE_KT = ROOT / "native/android/content/ContentDatabase.kt"
ROOM_V2 = ROOT / "native/android/content/schema/room/dev.omniflow.omniflow.content.ContentDatabase/2.json"


def migration_2_3() -> str:
    source = DATABASE_KT.read_text(encoding="utf-8")
    block = source.split("val MIGRATION_2_3", 1)
    if len(block) != 2:
        raise AssertionError("Missing production MIGRATION_2_3")
    migration = block[1].split("@Volatile", 1)[0]
    result = re.search(r'"(ALTER TABLE [^"]+)"', migration)
    if not result:
        raise AssertionError("Missing v2→v3 SQLite migration statement")
    return result.group(1)


def create_exported_v2(connection: sqlite3.Connection) -> None:
    schema = json.loads(ROOM_V2.read_text(encoding="utf-8"))["database"]
    if schema["version"] != 2:
        raise AssertionError("Fixture is not compiler-generated Room v2 schema")
    for entity in schema["entities"]:
        name = entity["tableName"]
        connection.execute(entity["createSql"].replace("${TABLE_NAME}", name))
        for index in entity.get("indices", []):
            connection.execute(index["createSql"].replace("${TABLE_NAME}", name))
    connection.execute("PRAGMA user_version=2")


class ContentInboxMigrationSqlTests(unittest.TestCase):
    def test_v2_rows_and_receipts_survive_v3_sqlite_migration_and_reopen(self):
        with tempfile.TemporaryDirectory(prefix="b05-inbox-migration-") as directory:
            file = Path(directory) / "content.db"
            db = sqlite3.connect(file)
            try:
                create_exported_v2(db)
                content_id = "550e8400-e29b-41d4-a716-446655440000"
                original = "历史笔记与原文"
                db.execute("""
                    INSERT INTO content_item(
                        item_id, kind, title, body, body_format, body_state,
                        body_coverage, source_label, revision, body_hash,
                        created_at, updated_at, read_at, favorite
                    ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, (content_id, "note", "迁移前的标题", original, "plain",
                      "user_authored", "full", "旧来源", 2,
                      hashlib.sha256(original.encode("utf-8")).hexdigest(),
                      100, 200, 180, 1))
                db.execute("""
                    INSERT INTO source_link(owner,source_key,item_id,captured_at)
                    VALUES ('rss','saved-source',?,100)
                """, (content_id,))
                db.execute("""
                    INSERT INTO content_command_receipt(
                        idempotency_key,method,request_digest,response_json,committed_at
                    ) VALUES ('key-legacy-00001','create','digest','{"itemId":"saved"}',100)
                """)
                db.commit()
                db.execute(migration_2_3())
                db.execute("PRAGMA user_version=3")
                db.commit()
            finally:
                db.close()
            db = sqlite3.connect(file)
            try:
                self.assertEqual(db.execute("PRAGMA user_version").fetchone()[0], 3)
                row = db.execute("""
                    SELECT item_id,title,body,revision,read_at,favorite,inbox_pending
                    FROM content_item WHERE item_id=?
                """, (content_id,)).fetchone()
                self.assertEqual(row, (content_id, "迁移前的标题", original, 2, 180, 1, 0))
                self.assertEqual(db.execute(
                    "SELECT source_key FROM source_link").fetchone()[0], "saved-source")
                self.assertEqual(db.execute(
                    "SELECT idempotency_key FROM content_command_receipt").fetchone()[0],
                    "key-legacy-00001")
                db.execute("UPDATE content_item SET inbox_pending=1 WHERE item_id=?",
                           (content_id,))
                db.commit()
            finally:
                db.close()
            db = sqlite3.connect(file)
            try:
                self.assertEqual(db.execute(
                    "SELECT inbox_pending FROM content_item WHERE item_id=?",
                    (content_id,)).fetchone()[0], 1)
            finally:
                db.close()

    def test_migration_defaults_legacy_to_organized_without_drop(self):
        statement = migration_2_3()
        self.assertIn("ADD COLUMN", statement)
        self.assertIn("NOT NULL DEFAULT 0", statement)
        self.assertNotIn("DROP TABLE", statement.upper())
        self.assertNotIn("fallbackToDestructiveMigration(",
                         DATABASE_KT.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
