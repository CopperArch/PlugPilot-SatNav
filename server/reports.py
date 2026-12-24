#!/usr/bin/env python3
"""Plug Pilot community reports. One file, standard library only.
Stores what was reported, where and when. No accounts, no IP addresses; device ids are hashed with a local secret."""
import hashlib, hmac, json, math, os, secrets, socket, socketserver, sqlite3, threading, time, uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

DATA = os.environ.get('DATA', './data'); PORT = int(os.environ.get('PORT', '8790'))
MINUTES = dict(POLICE=60, VAN=90, STOPPED=45, CRASH=90, HAZARD=120, OBSTRUCTION=120, TRAFFIC=30, CLOSED=720, CHARGER=720)
PER_10_MIN = 12          # new reports one phone may send
REQUESTS_PER_MIN = 60    # requests of any sort from one phone
ADDRESS_PER_MIN = 600    # requests from one internet address; mobile networks put many phones behind one
ADDRESS_REPORTS = 40     # new reports from one internet address in 10 minutes
MOST = 100000            # reports kept at once, so the disk can never fill (about 60 MB)
LONGEST = 12 * 3600      # nothing is kept longer than this after it was entered, however many say it is still there
CLEAN_EVERY = 600        # seconds between clean-ups
MERGE_M = 250            # same kind this close together is one report

def metres(a, b, c, d):
    k = math.cos(math.radians((a + c) / 2)); return math.hypot(a - c, (b - d) * k) * 111195

class Store:
    def __init__(self, folder):
        os.makedirs(folder, exist_ok=True); self.lock = threading.Lock()
        self.used = {}
        self.db = sqlite3.connect(os.path.join(folder, 'reports.db'), check_same_thread=False); self.db.row_factory = sqlite3.Row
        self.db.executescript('''PRAGMA journal_mode=WAL;
          CREATE TABLE IF NOT EXISTS reports(id TEXT PRIMARY KEY, kind TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, heading INTEGER, made INTEGER NOT NULL, until INTEGER NOT NULL, by TEXT NOT NULL);
          CREATE INDEX IF NOT EXISTS place ON reports(lat, lon); CREATE INDEX IF NOT EXISTS ends ON reports(until);
          CREATE TABLE IF NOT EXISTS votes(report TEXT NOT NULL REFERENCES reports(id) ON DELETE CASCADE, by TEXT NOT NULL, there INTEGER NOT NULL, PRIMARY KEY(report, by));
          CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT); PRAGMA foreign_keys=ON;''')
        self.db.execute("INSERT OR IGNORE INTO meta VALUES('salt', ?)", (secrets.token_hex(32),)); self.db.commit()
        self.salt = self.db.execute("SELECT v FROM meta WHERE k='salt'").fetchone()[0].encode(); self.hits = {}

    def who(self, device): return hmac.new(self.salt, device.encode(), hashlib.sha256).hexdigest()[:24]

    def allow(self, key, most, seconds):
        """Counts uses of key in the current stretch of time. False once there are too many."""
        slot = int(time.time() // seconds)
        with self.lock:
            if len(self.used) > 50000: self.used.clear()
            was, n = self.used.get(key, (slot, 0)); n = n + 1 if was == slot else 1; self.used[key] = (slot, n); return n <= most

    def clean(self):
        """Deletes reports that have run out or were entered over 12 hours ago, with their votes."""
        now = int(time.time())
        with self.lock:
            n = self.db.execute('DELETE FROM reports WHERE until<=? OR made<=?', (now, now - LONGEST)).rowcount; self.db.commit()
            self.db.execute('PRAGMA wal_checkpoint(TRUNCATE)'); return n
    def keep_clean(self):
        while True:
            try: self.clean()
            except Exception as e: print('clean-up failed:', e, flush=True)
            time.sleep(CLEAN_EVERY)

    def busy(self, me):
        now = time.time()
        with self.lock:
            if len(self.hits) > 20000: self.hits = {k: v for k, v in self.hits.items() if v[-1] > now - 60}
            h = [t for t in self.hits.get(me, []) if t > now - 60] + [now]; self.hits[me] = h[-REQUESTS_PER_MIN - 1:]
            return len(h) > REQUESTS_PER_MIN

    def view(self, r, me):
        v = self.db.execute('SELECT COALESCE(SUM(there),0) FROM votes WHERE report=?', (r['id'],)).fetchone()[0]
        return dict(id=r['id'], kind=r['kind'], lat=r['lat'], lon=r['lon'], heading=r['heading'], until=r['until'], votes=v, mine=r['by'] == me)

    def near(self, lat, lon, km, me):
        dy = km / 111.2; dx = dy / max(0.1, math.cos(math.radians(lat)))
        with self.lock:
            rows = self.db.execute('SELECT * FROM reports WHERE until>? AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? ORDER BY made DESC LIMIT 300', (time.time(), lat - dy, lat + dy, lon - dx, lon + dx)).fetchall()
            return [self.view(r, me) for r in rows]

    def add(self, kind, lat, lon, heading, me):
        now = int(time.time()); end = now + MINUTES[kind] * 60
        with self.lock:
            for r in self.db.execute('SELECT * FROM reports WHERE kind=? AND until>? AND lat BETWEEN ? AND ?', (kind, now, lat - 0.004, lat + 0.004)).fetchall():
                same = heading is None or r['heading'] is None or abs((heading - r['heading'] + 180) % 360 - 180) < 100
                if same and metres(lat, lon, r['lat'], r['lon']) < MERGE_M: # someone else saw it too
                    if r['by'] != me: self._vote(r, True, me, now)
                    self.db.commit(); return self.view(self.db.execute('SELECT * FROM reports WHERE id=?', (r['id'],)).fetchone(), me)
            if self.db.execute('SELECT COUNT(*) FROM reports WHERE by=? AND made>?', (me, now - 600)).fetchone()[0] >= PER_10_MIN: return None
            if self.db.execute('SELECT COUNT(*) FROM reports').fetchone()[0] >= MOST: return None
            i = uuid.uuid4().hex; self.db.execute('INSERT INTO reports VALUES(?,?,?,?,?,?,?,?)', (i, kind, lat, lon, heading, now, end, me)); self.db.commit()
            return self.view(self.db.execute('SELECT * FROM reports WHERE id=?', (i,)).fetchone(), me)

    def _vote(self, r, there, me, now):
        first = self.db.execute('INSERT INTO votes VALUES(?,?,?) ON CONFLICT(report, by) DO UPDATE SET there=excluded.there WHERE there<>excluded.there', (r['id'], me, 1 if there else -1)).rowcount
        if not first: return
        life = MINUTES[r['kind']] * 60
        if there: end = min(max(r['until'], now + life), r['made'] + min(life * 6, LONGEST))
        else:
            gone = self.db.execute('SELECT COUNT(*) FROM votes WHERE report=? AND there<0', (r['id'],)).fetchone()[0]
            end = now if gone >= 2 or r['by'] == me else min(r['until'], now + (r['until'] - now) // 2)
        self.db.execute('UPDATE reports SET until=? WHERE id=?', (end, r['id']))

    def vote(self, i, there, me):
        now = int(time.time())
        with self.lock:
            r = self.db.execute('SELECT * FROM reports WHERE id=? AND until>?', (i, now)).fetchone()
            if not r: return False
            self._vote(r, there, me, now); self.db.commit(); return True

def make(store):
    class H(BaseHTTPRequestHandler):
        protocol_version = 'HTTP/1.1'; timeout = 15; server_version = 'reports'; sys_version = ''
        def log_message(self, *a): pass
        def out(self, code, o):
            b = json.dumps(o, separators=(',', ':')).encode(); self.send_response(code); self.send_header('Content-Type', 'application/json'); self.send_header('Content-Length', str(len(b)))
            self.send_header('Cache-Control', 'no-store'); self.end_headers(); self.wfile.write(b)
        def me(self):
            try: d = str(uuid.UUID(self.headers.get('X-Device', '')))
            except ValueError: self.out(400, dict(error='device id needed')); return None
            m = store.who(d)
            if store.busy(m) or not store.allow(self.address(), ADDRESS_PER_MIN, 60): self.out(429, dict(error='slow down')); return None
            return m
        def address(self):
            # Kept in memory for minutes, hashed, and never written down
            return store.who('ip ' + (self.headers.get('CF-Connecting-IP') or (self.client_address or ['local'])[0]))
        @staticmethod
        def at(lat, lon):
            lat, lon = float(lat), float(lon)
            if not (49 <= lat <= 61.5 and -11 <= lon <= 2.5): raise ValueError('outside the UK and Ireland')
            return round(lat, 5), round(lon, 5)
        def do_GET(self):
            u = urlparse(self.path)
            if u.path == '/health': return self.out(200, dict(ok=True))
            if u.path != '/reports': return self.out(404, dict(error='not found'))
            me = self.me()
            if not me: return
            try: q = parse_qs(u.query); lat, lon = self.at(q['lat'][0], q['lon'][0]); km = min(100.0, max(1.0, float(q.get('km', ['50'])[0])))
            except (KeyError, ValueError): return self.out(400, dict(error='bad place'))
            self.out(200, dict(reports=store.near(lat, lon, km, me)))
        def do_POST(self):
            try: n = int(self.headers.get('Content-Length', '0'))
            except ValueError: n = -1
            if not 0 <= n <= 2000: self.close_connection = True; return self.out(413, dict(error='too big'))
            body = self.rfile.read(n); me = self.me()
            if not me: return
            p = urlparse(self.path).path.strip('/').split('/')
            try: o = json.loads(body); assert isinstance(o, dict)
            except (ValueError, AssertionError): return self.out(400, dict(error='bad json'))
            if p == ['reports']:
                try:
                    kind = o['kind']; lat, lon = self.at(o['lat'], o['lon']); h = o.get('heading'); h = None if h is None else int(h) % 360
                    if kind not in MINUTES: raise ValueError
                except (KeyError, ValueError, TypeError, OverflowError): return self.out(400, dict(error='bad report'))
                if not store.allow('new ' + self.address(), ADDRESS_REPORTS, 600): return self.out(429, dict(error='too many reports'))
                r = store.add(kind, lat, lon, h, me); return self.out(200, r) if r else self.out(429, dict(error='too many reports'))
            if len(p) == 3 and p[0] == 'reports' and p[2] == 'vote' and isinstance(o.get('there'), bool):
                return self.out(200, dict(ok=True)) if store.vote(p[1], o['there'], me) else self.out(404, dict(error='gone'))
            self.out(404, dict(error='not found'))
    return H

class SocketServer(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
    """Listens on a file instead of a network port, so the container needs no network at all."""
    daemon_threads = True; request_queue_size = 128

if __name__ == '__main__':
    path = os.environ.get('SOCKET', ''); store = Store(DATA); threading.Thread(target=store.keep_clean, daemon=True).start()
    if path:
        if os.path.exists(path): os.unlink(path)
        server = SocketServer(path, make(store)); os.chmod(path, 0o600)
    else: server = ThreadingHTTPServer(('127.0.0.1' if os.environ.get('LOCAL') else '0.0.0.0', PORT), make(store))
    print(f'reports on {path or PORT}', flush=True); server.serve_forever()
