import json, os, sys, tempfile, threading, unittest, urllib.error, urllib.request, uuid
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import reports
from http.server import ThreadingHTTPServer
class T(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.TemporaryDirectory(); self.st = reports.Store(self.d.name); self.s = ThreadingHTTPServer(('127.0.0.1', 0), reports.make(self.st)); threading.Thread(target=self.s.serve_forever, daemon=True).start()
        self.a, self.b, self.c = (str(uuid.uuid4()) for _ in range(3))
    def tearDown(self): self.s.shutdown(); self.s.server_close(); self.st.db.close(); self.d.cleanup()
    def call(self, path, body=None, dev=None):
        q = urllib.request.Request(f'http://127.0.0.1:{self.s.server_port}{path}', None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode()), {'X-Device': dev or self.a})
        try:
            with urllib.request.urlopen(q, timeout=5) as r: return r.status, json.load(r)
        except urllib.error.HTTPError as e:
            with e: return e.code, json.load(e)
    def add(self, dev=None, kind='POLICE', lat=53.0, lon=-1.5, heading=90): return self.call('/reports', dict(kind=kind, lat=lat, lon=lon, heading=heading), dev)
    def near(self, dev=None): return self.call('/reports?lat=53.01&lon=-1.51&km=20', dev=dev)[1]['reports']
    def test_shared(self):
        self.assertEqual(self.add()[0], 200); a, b = self.near()[0], self.near(self.b)[0]; self.assertTrue(a['mine']); self.assertFalse(b['mine']); self.assertNotIn('by', b)
    def test_far_hidden(self): self.add(lat=55.0); self.assertEqual(self.near(), [])
    def test_same_place_merges(self): i = self.add()[1]['id']; r = self.add(self.b, lat=53.001)[1]; self.assertEqual((r['id'], r['votes']), (i, 1)); self.assertEqual(len(self.near()), 1)
    def test_other_carriageway_separate(self): self.add(); self.add(self.b, heading=270); self.assertEqual(len(self.near()), 2)
    def test_two_gone_votes_remove(self):
        i = self.add()[1]['id']; self.call(f'/reports/{i}/vote', dict(there=False), self.b); self.assertEqual(len(self.near()), 1); self.call(f'/reports/{i}/vote', dict(there=False), self.b); self.assertEqual(len(self.near()), 1)
        self.call(f'/reports/{i}/vote', dict(there=False), self.c); self.assertEqual(self.near(), [])
    def test_expires(self): self.add(); self.st.db.execute('UPDATE reports SET until=1'); self.assertEqual(self.near(), [])
    def test_limits(self):
        codes = [self.add(lat=52 + i / 50)[0] for i in range(14)]; self.assertEqual(codes.count(200), 12); self.assertEqual(codes[-1], 429)
    def test_bad_input(self):
        for b in (dict(kind='X', lat=53, lon=-1), dict(kind='POLICE', lat=0, lon=0), dict(kind='POLICE', lat='nan', lon=-1), dict(kind=[], lat=53, lon=-1), dict(kind='POLICE', lat=53, lon=-1, heading='x'), [], b'{', b'x' * 3000): self.assertIn(self.call('/reports', b)[0], (400, 413), b)
        self.assertEqual(self.call('/reports?lat=53&lon=-1', dev='nope')[0], 400); self.assertEqual(self.call("/reports/' OR 1=1--/vote".replace(' ', '%20'), dict(there=True))[0], 404)
    def test_flood(self): self.assertIn(429, [self.call('/reports?lat=53&lon=-1')[0] for _ in range(65)])
    def test_address_limit(self): # new device ids do not get round it
        codes = [self.add(str(uuid.uuid4()), lat=50 + i / 20)[0] for i in range(45)]; self.assertEqual(codes.count(200), 40); self.assertEqual(codes[-1], 429)
    def test_never_fills_disk(self):
        old = reports.MOST; reports.MOST = 2
        try: self.assertEqual([self.add(lat=52 + i)[0] for i in range(3)], [200, 200, 429])
        finally: reports.MOST = old
    def test_cleans_after_12_hours(self):
        ids = [self.add(lat=52 + i, kind='CLOSED')[1]['id'] for i in range(3)]; now = int(reports.time.time()); db = self.st.db
        db.execute('UPDATE reports SET made=?, until=? WHERE id=?', (now - 12 * 3600 - 5, now + 9999, ids[0])); db.execute('UPDATE reports SET until=? WHERE id=?', (now - 5, ids[1]))
        self.call(f'/reports/{ids[0]}/vote', dict(there=True), self.b); self.assertEqual(self.st.clean(), 2)
        self.assertEqual([r['id'] for r in db.execute('SELECT id FROM reports')], [ids[2]]); self.assertEqual(db.execute('SELECT COUNT(*) FROM votes').fetchone()[0], 0)
    def test_still_there_never_passes_12_hours(self):
        i = self.add(kind='CHARGER')[1]['id']; made = int(reports.time.time()) - 6 * 3600; self.st.db.execute('UPDATE reports SET made=?', (made,)); self.call(f'/reports/{i}/vote', dict(there=True), self.b)
        self.assertLessEqual(self.near()[0]['until'], made + 12 * 3600)
if __name__ == '__main__': unittest.main()
