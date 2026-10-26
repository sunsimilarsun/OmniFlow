#!/usr/bin/env python3
"""Execute the B05 reference schema on host SQLite, NOT Room/Android migration tests."""
from pathlib import Path
import hashlib
import json
import sqlite3
import unittest
import uuid

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT/'native/android/content/schema/content_v1_reference.sql'
VECTORS = ROOT/'native/android/content/schema/codec_v1_vectors.json'

class ContentSchemaContractTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.db.executescript(SCHEMA.read_text(encoding='utf-8'))
        self.seq = 0
        fixture = json.loads(VECTORS.read_text(encoding='utf-8'))
        self.assertEqual(fixture['tokenizer_version'],1)
        self.vectors = {v['text']:v for v in fixture['vectors']}
    def tearDown(self):
        self.db.close()
    def item(self, **changes):
        self.seq += 1
        values = dict(item_id=str(uuid.uuid5(uuid.NAMESPACE_URL,f'fixture:{self.seq}')),
            kind='note',title='真实测试标题',body='原文',body_state='user_authored',
            body_coverage='full',body_hash=hashlib.sha256('原文'.encode()).hexdigest(),
            created_at=10,updated_at=10)
        values.update(changes)
        columns = ','.join(values)
        placeholders = ','.join('?' for _ in values)
        cursor = self.db.execute(f'INSERT INTO content_item ({columns}) VALUES ({placeholders})',tuple(values.values()))
        return values['item_id'], cursor.lastrowid
    def source(self, item_id, owner='rss', key='item-a'):
        self.db.execute('INSERT INTO source_link(owner,source_key,item_id,captured_at) VALUES (?,?,?,?)',(owner,key,item_id,10))
    def index(self, item_id, rowid, text, state='indexed', version=1, revision=1):
        terms = self.vectors[text]['index']
        self.db.execute('INSERT INTO content_fts(rowid,title_terms,body_terms,source_terms) VALUES (?,?,?,?)',(rowid,terms,'',''))
        self.db.execute('INSERT INTO index_state(item_id,indexed_revision,tokenizer_version,state) VALUES (?,?,?,?)',(item_id,revision,version,state))
    def search(self, match):
        return self.db.execute('''SELECT c.item_id FROM content_fts f
          JOIN content_item c ON c.local_id=f.rowid
          JOIN index_state s ON s.item_id=c.item_id
          WHERE content_fts MATCH ? AND c.deleted_at IS NULL AND c.archived_at IS NULL
            AND s.state='indexed' AND s.tokenizer_version=1 AND s.indexed_revision=c.revision
          ORDER BY c.updated_at DESC,c.local_id DESC''',(match,)).fetchall()
    def test_business_id_and_fts_integer_id_are_separate(self):
        item, local = self.item();self.assertIsInstance(local,int);self.assertNotEqual(item,str(local))
    def test_duplicate_business_id_rejected(self):
        item,_=self.item()
        with self.assertRaises(sqlite3.IntegrityError): self.item(item_id=item)
    def test_source_unique_inside_owner(self):
        a,_=self.item();b,_=self.item();self.source(a)
        with self.assertRaises(sqlite3.IntegrityError): self.source(b)
    def test_same_key_separate_owners_is_not_merged(self):
        a,_=self.item();b,_=self.item();self.source(a);self.source(b,'browser')
        self.assertEqual(self.db.execute('SELECT count(*) FROM source_link').fetchone()[0],2)
    def test_same_source_cannot_reference_missing_content(self):
        with self.assertRaises(sqlite3.IntegrityError): self.source('absent')
    def test_duplicate_capture_transaction_leaves_no_orphan(self):
        first,_=self.item();self.source(first);self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                second,_=self.item();self.source(second)
        self.assertEqual(self.db.execute('SELECT count(*) FROM content_item').fetchone()[0],1)
    def test_tag_normalized_name_unique(self):
        self.db.execute("INSERT INTO tag VALUES('a','ＡＩ','ai')")
        with self.assertRaises(sqlite3.IntegrityError):self.db.execute("INSERT INTO tag VALUES('b','AI','ai')")
    def test_tag_relation_unique(self):
        item,_=self.item();self.db.execute("INSERT INTO tag VALUES('a','工作','工作')")
        self.db.execute('INSERT INTO content_tag VALUES (?,?)',(item,'a'))
        with self.assertRaises(sqlite3.IntegrityError):self.db.execute('INSERT INTO content_tag VALUES (?,?)',(item,'a'))
    def test_orphan_tag_relation_rejected(self):
        item,_=self.item()
        with self.assertRaises(sqlite3.IntegrityError):self.db.execute('INSERT INTO content_tag VALUES (?,?)',(item,'absent'))
    def test_delete_content_does_not_delete_shared_tag(self):
        item,_=self.item();self.db.execute("INSERT INTO tag VALUES('a','工作','工作')")
        self.db.execute('INSERT INTO content_tag VALUES (?,?)',(item,'a'));self.source(item)
        self.db.execute('DELETE FROM content_item WHERE item_id=?',(item,))
        self.assertEqual(self.db.execute('SELECT count(*) FROM content_tag').fetchone()[0],0)
        self.assertEqual(self.db.execute('SELECT count(*) FROM source_link').fetchone()[0],0)
        self.assertEqual(self.db.execute('SELECT count(*) FROM tag').fetchone()[0],1)
    def test_note_must_be_authored(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(body_state='generated')
    def test_ai_summary_must_be_generated(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(kind='ai_summary')
    def test_ai_summary_valid(self):
        self.item(kind='ai_summary',body_state='generated')
    def test_web_must_retain_url(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(kind='web',body_state='extracted')
    def test_link_without_body_allowed(self):
        self.item(kind='web',body='',body_state='link_only',body_coverage='none',origin_url='https://example.test/a')
    def test_link_fake_body_rejected(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(kind='web',body_state='link_only',body_coverage='none',origin_url='https://example.test/a')
    def test_link_empty_url_rejected(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(kind='web',body='',body_state='link_only',body_coverage='none',origin_url='')
    def test_rss_excerpt_is_not_full(self):
        item,_=self.item(kind='rss',body_state='extracted',body_coverage='excerpt')
        self.assertEqual(self.db.execute('SELECT body_coverage FROM content_item WHERE item_id=?',(item,)).fetchone()[0],'excerpt')
    def test_generated_excerpt_state_rejected(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(kind='ai_summary',body_state='generated',body_coverage='excerpt')
    def test_unknown_kind_rejected(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(kind='mail')
    def test_revision_must_be_positive(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(revision=0)
    def test_time_cannot_precede_creation(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(updated_at=9)
    def test_favorite_is_boolean(self):
        with self.assertRaises(sqlite3.IntegrityError):self.item(favorite=2)
    def test_read_and_favorite_are_independent(self):
        item,_=self.item(favorite=1)
        self.db.execute('UPDATE content_item SET read_at=20 WHERE item_id=?',(item,))
        self.assertEqual(self.db.execute('SELECT read_at,favorite FROM content_item').fetchone(),(20,1))
    def test_revision_compare_and_set(self):
        item,_=self.item()
        sql='UPDATE content_item SET title=?,revision=revision+1,updated_at=20 WHERE item_id=? AND revision=? AND deleted_at IS NULL'
        self.assertEqual(self.db.execute(sql,('第一编辑',item,1)).rowcount,1)
        self.assertEqual(self.db.execute(sql,('过期编辑',item,1)).rowcount,0)
        self.assertEqual(self.db.execute('SELECT title,revision FROM content_item').fetchone(),('第一编辑',2))
    def test_compare_and_set_preserves_favorite_and_created_time(self):
        item,_=self.item(favorite=1)
        self.db.execute('UPDATE content_item SET title=?,revision=revision+1 WHERE item_id=? AND revision=1',('修改',item))
        self.assertEqual(self.db.execute('SELECT favorite,created_at FROM content_item').fetchone(),(1,10))
    def test_deleted_content_not_edited_by_normal_cas(self):
        item,_=self.item(deleted_at=20)
        self.assertEqual(self.db.execute('UPDATE content_item SET revision=revision+1 WHERE item_id=? AND deleted_at IS NULL',(item,)).rowcount,0)
    def test_fts4_actual_generated_chinese_vector(self):
        item,row=self.item();self.index(item,row,'中文')
        self.assertEqual(self.search(self.vectors['中文']['query']),[(item,)])
    def test_fts4_normalization_vector(self):
        item,row=self.item();self.index(item,row,'ＡＰＩ１２３')
        self.assertEqual(self.search('"w617069313233"'),[(item,)])
    def test_fts4_supplementary_plane_vector(self):
        item,row=self.item();self.index(item,row,'𠀀研究')
        self.assertEqual(self.search(self.vectors['𠀀研究']['query']),[(item,)])
    def test_fts4_does_not_interpret_encoded_or_as_operator(self):
        item,row=self.item();self.index(item,row,"内容 ' OR 1")
        self.assertEqual(self.search('"w6f72"'),[(item,)])
        self.assertEqual(self.db.execute('SELECT count(*) FROM content_item').fetchone()[0],1)
    def test_fts4_is_candidate_superset_postfilter_still_required(self):
        a,ar=self.item();self.index(a,ar,'中国人')
        b,br=self.item();self.index(b,br,'国人和中国')
        self.assertEqual({r[0] for r in self.search(self.vectors['中国人']['query'])},{a,b})
        # Continuous-phrase verification is independently tested in the Kotlin codec.
    def test_deleted_rows_never_exposed_even_with_old_fts(self):
        item,row=self.item(deleted_at=20);self.index(item,row,'中文')
        self.assertEqual(self.search(self.vectors['中文']['query']),[])
    def test_archived_rows_excluded_from_default_search(self):
        item,row=self.item(archived_at=20);self.index(item,row,'中文')
        self.assertEqual(self.search(self.vectors['中文']['query']),[])
    def test_stale_index_revision_not_reported_as_current(self):
        item,row=self.item(revision=2);self.index(item,row,'中文',revision=1)
        self.assertEqual(self.search(self.vectors['中文']['query']),[])
    def test_wrong_tokenizer_version_not_used(self):
        item,row=self.item();self.index(item,row,'中文',version=2)
        self.assertEqual(self.search(self.vectors['中文']['query']),[])
    def test_pending_index_not_claimed_ready(self):
        item,row=self.item();self.index(item,row,'中文',state='pending')
        self.assertEqual(self.search(self.vectors['中文']['query']),[])
    def test_index_transaction_failure_keeps_saved_content(self):
        item,row=self.item();self.db.commit()
        with self.assertRaises(sqlite3.IntegrityError):
            with self.db:
                self.index(item,row,'中文')
                self.db.execute("INSERT INTO index_state VALUES (?,1,1,'indexed')",(item,))
        self.assertEqual(self.db.execute('SELECT count(*) FROM content_item').fetchone()[0],1)
        self.assertEqual(self.db.execute('SELECT count(*) FROM content_fts').fetchone()[0],0)
    def test_orphan_fts_rows_never_directly_returned(self):
        self.db.execute('INSERT INTO content_fts(rowid,title_terms) VALUES (?,?)',(999,self.vectors['中文']['index']))
        self.assertEqual(self.search(self.vectors['中文']['query']),[])
    def test_deleting_index_does_not_delete_source_content(self):
        item,row=self.item();self.index(item,row,'中文')
        self.db.execute('DELETE FROM content_fts WHERE rowid=?',(row,))
        self.assertEqual(self.db.execute('SELECT item_id FROM content_item').fetchall(),[(item,)])

if __name__=='__main__':
    print('Host SQLite version:',sqlite3.sqlite_version)
    unittest.main()
