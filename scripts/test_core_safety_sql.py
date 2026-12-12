"""Offline SQL regression checks using the queries embedded in production Kotlin."""
from pathlib import Path
import sqlite3
import unittest

SRC = Path(__file__).resolve().parents[1] / "app/src/main/kotlin/org/fossify/messages"


def query(dao, method):
    text = (SRC / "interfaces" / (dao + ".kt")).read_text()
    before = text.split("fun " + method + "(", 1)[0].rsplit("@Query(", 1)[1]
    return before.strip().removesuffix(")").strip().strip('"')


class CoreSafetyTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE messages(id INTEGER,thread_id INTEGER,is_mms INTEGER,read INTEGER,
                type INTEGER DEFAULT 1,is_scheduled INTEGER DEFAULT 0,date INTEGER DEFAULT 100,
                PRIMARY KEY(id,is_mms));
            CREATE TABLE recycle_bin_messages(id INTEGER,is_mms INTEGER);
            INSERT INTO messages(id,thread_id,is_mms,read) VALUES(10,1,0,0),(11,1,0,0),(10,1,1,0);
            CREATE TABLE conversations(thread_id INTEGER,phone_number TEXT,title TEXT,
                is_group_conversation INTEGER, read INTEGER, unread_count INTEGER);
            INSERT INTO conversations VALUES(1,'10001','Shop',0,0,3),(2,'10002','Shop',0,0,1);
        """)

    def test_matching_id_never_marks_other_sms_or_mms(self):
        self.db.execute(query("MessagesDao", "markReadByKey"), {"id": 10, "isMms": 0})
        remaining = self.db.execute(query("MessagesDao","countUnreadNonRecycledInboxMessages"),
                                    {"threadId": 1}).fetchone()[0]
        self.assertEqual(remaining, 2)
        self.db.execute(query("ConversationsDao","updateUnreadAfterForward"),
                        {"threadId": 1, "remaining": remaining})
        self.assertEqual(self.db.execute("SELECT id,is_mms FROM messages WHERE read=1").fetchall(), [(10,0)])
        self.assertEqual(self.db.execute("SELECT read,unread_count FROM conversations ORDER BY thread_id").fetchall(),
                         [(0,2),(0,1)])

    def test_display_name_is_not_an_address(self):
        sql = query("ConversationsDao", "findConversationByAddress")
        self.assertEqual(self.db.execute(sql, {"sender":"Shop","alternate":"Shop"}).fetchall(), [])
        self.assertEqual(self.db.execute(sql, {"sender":"10001","alternate":"10001"}).fetchone()[0], 1)

    def test_no_recycled_scheduled_or_mms_draft_is_claimed(self):
        self.db.execute("INSERT INTO recycle_bin_messages VALUES(10,0)")
        self.db.execute("INSERT INTO messages VALUES(12,1,0,0,1,1,100)")
        ids = self.db.execute(query("MessagesDao","getSyntheticMessagesBetween"),
                              {"syntheticBase":10,"fromSeconds":98,"toSeconds":102}).fetchall()
        self.assertEqual([r[0] for r in ids],[11])

    def test_exact_root_ranges_and_competing_ids(self):
        self.db.executescript("""
            CREATE TABLE history(record_id TEXT PRIMARY KEY,is_test INTEGER);
            INSERT INTO history VALUES('sms-100-x::a',0),('sms-10-a::test',1);
            CREATE TABLE ingress_forwarding_proof(work_id TEXT PRIMARY KEY);
            INSERT INTO ingress_forwarding_proof VALUES('sms-100-x');
        """)
        source = (SRC / "forwarding/ForwardingHistoryStore.kt").read_text()
        statement = source.split("fun hasRegisteredSmsTarget",1)[1].split('"""')[1]
        args = ("sms-10::","sms-10:;","sms-10-","sms-10.")
        self.assertIsNone(self.db.execute(statement,args).fetchone())
        self.db.execute("INSERT INTO history VALUES('sms-10-step-1::a',0)")
        self.assertEqual(self.db.execute(statement,args).fetchone()[0],1)
        self.db.execute("DELETE FROM history")
        self.db.execute("INSERT INTO history VALUES('sms-10::a',0)")
        self.assertEqual(self.db.execute(statement,args).fetchone()[0],1)
        source = (SRC / "messaging/SmsForwardingProof.kt").read_text()
        sql = source.split("fun hasAny",1)[1].split('"""')[1]
        args = ("sms-10","sms-10-","sms-10.")
        self.assertIsNone(self.db.execute(sql,args).fetchone())
        self.db.execute("INSERT INTO ingress_forwarding_proof VALUES('sms-10-action')")
        self.assertEqual(self.db.execute(sql,args).fetchone()[0],1)
        plan = " ".join(row[-1] for row in self.db.execute("EXPLAIN QUERY PLAN " + sql,args))
        self.assertNotIn("SCAN ingress_forwarding_proof", plan)

    def test_queued_veto_does_not_capture_reused_provider_id(self):
        self.db.executescript("""
            CREATE TABLE ingress(work_id TEXT PRIMARY KEY);
            CREATE TABLE ingress_forwarding_proof(work_id TEXT PRIMARY KEY);
            INSERT INTO ingress VALUES('sms-42'),('sms-42-new');
            INSERT INTO ingress_forwarding_proof VALUES('sms-veto:sms-42');
        """)
        text = (SRC / "messaging/SmsForwardingProof.kt").read_text().split("fun hasQueuedVeto", 1)[1]
        veto_sql = text.split('"SELECT work_id FROM', 1)[1].split('"', 1)[0]
        alias_sql = text.split('"SELECT 1 FROM', 1)[1].split('"', 1)[0]

        def has_veto(owners):
            slots = ",".join("?" for _ in owners)
            veto = self.db.execute("SELECT work_id FROM" + veto_sql.replace("$slots", slots),
                                   ["sms-veto:" + key for key in owners]).fetchone()
            if not veto:
                return False
            length = len(veto[0].removeprefix("sms-veto:"))
            return not self.db.execute("SELECT 1 FROM" + alias_sql.replace("$slots", slots),
                                       owners + [str(length)]).fetchone()

        self.assertTrue(has_veto(["sms-42", "sms-42-step", "sms-42-step-0"]))
        self.assertFalse(has_veto(["sms-420", "sms-420-step"]))
        self.assertFalse(has_veto(["sms-42", "sms-42-new", "sms-42-new-step"]))
        self.db.execute("INSERT INTO ingress_forwarding_proof VALUES('sms-veto:sms-42-new')")
        self.assertTrue(has_veto(["sms-42", "sms-42-new", "sms-42-new-step"]))

    def test_batch_completion_uses_index_and_correct_receipt_time(self):
        self.db.executescript("""
            CREATE TABLE history(record_id TEXT PRIMARY KEY, sms_phase TEXT, is_test INTEGER,
                                 received_at INTEGER, status TEXT);
            CREATE INDEX history_received ON history(is_test, received_at, status);
            INSERT INTO history VALUES('a','',0,100,'success'),('b','sent',0,100,'success'),
                ('c','',0,100,'queued'),('d','',1,100,'success'),('e','',0,101,'success');
        """)
        text = (SRC / "forwarding/SmsReadBatch.kt").read_text().split("val successes = db.rawQuery(", 1)[1]
        sql = text.split('"', 2)[1]
        args = ("100", "success")
        self.assertEqual(sorted(self.db.execute(sql, args)), [("a", ""), ("b", "sent")])
        plan = " ".join(row[-1] for row in self.db.execute("EXPLAIN QUERY PLAN " + sql, args))
        self.assertIn("history_received", plan)
