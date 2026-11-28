"""Exercise production read-state and recycle-bin queries without an Android device."""
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DAO = ROOT / 'app/src/main/kotlin/org/fossify/messages/interfaces'

class ConversationFeedbackTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.executescript(
            'CREATE TABLE conversations(thread_id INTEGER, read INTEGER, unread_count INTEGER); '
            'CREATE TABLE messages(id INTEGER NOT NULL, thread_id INTEGER, is_mms INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(id, is_mms)); '
            'CREATE TABLE recycle_bin_messages(id INTEGER NOT NULL, is_mms INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(id, is_mms));'
        )
        self.db.executemany('INSERT INTO conversations VALUES(?,?,?)', [(1, 0, 3), (2, 0, 4)])
        self.db.executemany('INSERT INTO messages(id, thread_id, is_mms) VALUES(?,?,?)', [(10, 1, 0), (11, 1, 0), (20, 2, 0), (21, 2, 0)])
        self.db.executemany('INSERT INTO recycle_bin_messages(id, is_mms) VALUES(?,?)', [(10, 0), (11, 0), (20, 0)])

    def hidden(self):
        sql = re.search(r'@Query\("([^"]+)"\)\s+fun getFullyRecycledThreadIds', (DAO / 'MessagesDao.kt').read_text(encoding='utf-8')).group(1)
        return {row[0] for row in self.db.execute(sql)}

    def test_mark_read_clears_count_only_for_selected_thread(self):
        sql = re.search(r'@Query\("([^"]+)"\)\s+fun markRead', (DAO / 'ConversationsDao.kt').read_text(encoding='utf-8')).group(1)
        self.db.execute(sql, {'threadId': 1})
        self.assertEqual([(1, 0), (0, 4)], self.db.execute('SELECT read,unread_count FROM conversations ORDER BY thread_id').fetchall())

    def test_partial_recycle_keeps_thread_visible(self):
        self.assertEqual({1}, self.hidden())

    def test_new_sms_restores_thread_visibility(self):
        self.db.execute('INSERT INTO messages(id, thread_id, is_mms) VALUES(12, 1, 0)')
        self.assertEqual(set(), self.hidden())

    def test_recycled_sms_does_not_hide_mms_with_same_id(self):
        self.db.execute('INSERT INTO messages(id, thread_id, is_mms) VALUES(10, 1, 1)')
        self.assertEqual(set(), self.hidden())

    def test_restore_from_recycle_keeps_thread_visible(self):
        self.db.execute('DELETE FROM recycle_bin_messages WHERE id=10 AND is_mms=0')
        self.assertEqual(set(), self.hidden())

class IncomingConversationVisibilityTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.executescript('''
            CREATE TABLE conversations(thread_id INTEGER PRIMARY KEY, date INTEGER,
                snippet TEXT, is_scheduled INTEGER);
            CREATE TABLE messages(id INTEGER NOT NULL, thread_id INTEGER, date INTEGER,
                body TEXT, is_scheduled INTEGER, is_mms INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(id, is_mms));
            CREATE TABLE recycle_bin_messages(id INTEGER NOT NULL,
                is_mms INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(id, is_mms));
        ''')
        self.sql = re.search(r'@Query\("([^"]+)"\)\s+fun getAllRegularWithLatestSnippet',
                             (DAO / 'ConversationsDao.kt').read_text(encoding='utf-8')).group(1)

    def visible(self):
        return self.db.execute(self.sql).fetchall()

    def test_message_without_conversation_is_invisible_until_metadata_repaired(self):
        self.db.execute("INSERT INTO messages(id,thread_id,date,body,is_scheduled) VALUES(123,9,100,'incoming',0)")
        self.assertEqual([], self.visible())
        self.db.execute("INSERT INTO conversations VALUES(9,100,'incoming',0)")
        self.assertEqual('incoming', self.visible()[0][0])
        self.assertEqual(9, self.visible()[0][2])

    def test_repeated_local_upsert_does_not_duplicate_message_or_thread(self):
        for _ in range(3):
            self.db.execute("INSERT OR REPLACE INTO messages(id,thread_id,date,body,is_scheduled) VALUES(123,9,100,'incoming',0)")
            self.db.execute("INSERT OR REPLACE INTO conversations VALUES(9,100,'incoming',0)")
        self.assertEqual(1, len(self.visible()))
        self.assertEqual(1, self.db.execute('SELECT COUNT(*) FROM messages').fetchone()[0])

    def test_new_sms_keeps_partly_recycled_thread_visible_with_latest_snippet(self):
        self.db.execute("INSERT INTO conversations VALUES(9,50,'old',0)")
        self.db.execute("INSERT INTO messages(id,thread_id,date,body,is_scheduled) VALUES(122,9,50,'old',0)")
        self.db.execute('INSERT INTO recycle_bin_messages(id,is_mms) VALUES(122,0)')
        self.assertEqual([], self.visible())
        self.db.execute("INSERT INTO messages(id,thread_id,date,body,is_scheduled) VALUES(123,9,100,'incoming',0)")
        self.assertEqual(('incoming', 100), self.visible()[0][:2])

    def test_recycled_sms_keeps_mms_with_same_id_visible(self):
        self.db.execute("INSERT INTO conversations VALUES(9,50,'old',0)")
        self.db.execute("INSERT INTO messages(id,thread_id,date,body,is_scheduled,is_mms) VALUES(122,9,50,'sms_old',0,0)")
        self.db.execute("INSERT INTO messages(id,thread_id,date,body,is_scheduled,is_mms) VALUES(122,9,120,'mms_live',0,1)")
        self.db.execute('INSERT INTO recycle_bin_messages(id,is_mms) VALUES(122,0)')
        self.assertEqual(('mms_live', 120), self.visible()[0][:2])

class IncomingSummaryQueriesTest(unittest.TestCase):
    def test_production_queries_exclude_recycled_and_count_only_unread_inbox(self):
        import re
        from pathlib import Path
        source=(Path(__file__).resolve().parents[1]/'app/src/main/kotlin/org/fossify/messages/interfaces/MessagesDao.kt').read_text(encoding='utf-8')
        queries=re.findall(r'@Query\("""(.*?)"""\)\s*fun (getLatestNonRecycledMessage|countUnreadNonRecycledInboxMessages)',source,re.S)
        self.assertEqual(len(queries),2)
        with sqlite3.connect(':memory:') as db:
            db.executescript(
                'CREATE TABLE messages(id INTEGER NOT NULL,thread_id INTEGER,date INTEGER,read INTEGER,type INTEGER,is_mms INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(id,is_mms));'
                'CREATE TABLE recycle_bin_messages(id INTEGER NOT NULL,is_mms INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(id,is_mms));'
            )
            db.executemany('INSERT INTO messages VALUES(?,?,?,?,?,?)',[(1,4,100,0,1,0),(2,4,200,1,1,0),(3,4,200,0,1,0),(4,4,300,0,1,0),(5,9,999,0,1,0),(6,4,150,0,2,0)])
            db.execute('INSERT INTO recycle_bin_messages VALUES(4,0)')
            for query,name in queries:
                self.assertEqual(db.execute(query,{'threadId':4}).fetchall(),
                    [(3,4,200,0,1,0)] if name=='getLatestNonRecycledMessage' else [(2,)])

class NotificationUnreadSelectionTest(unittest.TestCase):
    def test_reading_old_message_keeps_newer_unread_candidate(self):
        source = (DAO / 'MessagesDao.kt').read_text(encoding='utf-8')
        query = dict((name, sql) for sql, name in re.findall(r'@Query\("""(.*?)"""\)\s*fun (\w+)', source, re.S))['getLatestUnreadInboxMessage']
        with sqlite3.connect(':memory:') as db:
            db.executescript(
                'CREATE TABLE messages(id INTEGER NOT NULL,thread_id INTEGER,date INTEGER,read INTEGER,type INTEGER,is_mms INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(id,is_mms));'
                'CREATE TABLE recycle_bin_messages(id INTEGER NOT NULL,is_mms INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(id,is_mms));'
            )
            db.executemany('INSERT INTO messages VALUES(?,?,?,?,?,?)', [(10,4,100,0,1,0),(11,4,100,0,1,0),(12,4,200,0,1,0),(13,4,300,0,2,0)])
            db.execute('INSERT INTO recycle_bin_messages VALUES(12,0)')
            db.execute('UPDATE messages SET read=1 WHERE id=10 AND is_mms=0')
            self.assertEqual(11, db.execute(query, {'threadId':4}).fetchone()[0])
            db.execute('UPDATE messages SET read=1 WHERE id=11 AND is_mms=0')
            self.assertIsNone(db.execute(query, {'threadId':4}).fetchone())

class EnrichmentIsolationTest(unittest.TestCase):
    def test_contact_update_preserves_newer_receipt_and_user_title(self):
        with sqlite3.connect(':memory:') as db:
            db.executescript("CREATE TABLE messages(id INTEGER, sender_phone_number TEXT,sender_name TEXT,sender_photo_uri TEXT,body TEXT,read INTEGER,subscription_id INTEGER);CREATE TABLE conversations(thread_id INTEGER,phone_number TEXT,title TEXT,photo_uri TEXT,uses_custom_title INTEGER,is_group_conversation INTEGER,read INTEGER,unread_count INTEGER,snippet TEXT);")
            db.execute("INSERT INTO messages VALUES(1,'123','123','','new',1,7)")
            db.execute("INSERT INTO conversations VALUES(4,'123','mine','',1,0,0,2,'newer')")
            for filename in ['MessagesDao.kt','ConversationsDao.kt']:
                query = next(sql for sql,name in re.findall(r'@Query\("([^"\n]+)"\)\s*fun (\w+)', (DAO/filename).read_text(encoding='utf-8')) if name=='updateSenderDisplay')
                db.execute(query, {'id':1,'threadId':4,'address':'123','name':'contact','photo':'image'})
            self.assertEqual(('new',1,7,'contact'),db.execute('SELECT body,read,subscription_id,sender_name FROM messages').fetchone())
            self.assertEqual(('mine',0,2,'newer'),db.execute('SELECT title,read,unread_count,snippet FROM conversations').fetchone())

if __name__ == '__main__':
    unittest.main()
