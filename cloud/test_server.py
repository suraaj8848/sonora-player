"""Stand-in for Supabase, for tests only: real PostgreSQL running setup.sql, plus the few web calls the app makes."""
import base64, hashlib, json, os, secrets, socket, struct, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

BIN = "/usr/lib/postgresql/18/bin/"
DIR = sys.argv[1]
USER = "11111111-1111-4111-8111-111111111111"
OTHER = "22222222-2222-4222-8222-222222222222"
challenges, access, refresh, sockets = {}, {}, {}, []

def sql(text, user=None):
    if user:
        claims = json.dumps({"sub": user, "role": "authenticated"})
        text = f"begin; set local role authenticated; set local request.jwt.claims = '{claims}'; {text}; commit;"
    r = subprocess.run([BIN + "psql", "-h", DIR, "-d", "postgres", "-qAtX", "-v", "ON_ERROR_STOP=1"], input=text, capture_output=True, text=True)
    if r.returncode: raise RuntimeError(r.stderr.strip())
    return r.stdout.strip()

def quote(o): return "'" + (o if isinstance(o, str) else json.dumps(o)).replace("'", "''") + "'"
def push(entries, user=USER):
    out = json.loads(sql(f"select coalesce(json_agg(p), '[]') from public.push({quote(entries)}::jsonb) p", user))
    announce()
    return out

def frame(text):
    b = text.encode()
    return bytes([0x81]) + (bytes([len(b)]) if len(b) < 126 else bytes([126]) + struct.pack(">H", len(b))) + b
def announce():
    for s in sockets[:]:
        try: s.sendall(frame(json.dumps({"topic": "realtime:entries", "event": "postgres_changes", "payload": {}, "ref": None})))
        except OSError: sockets.remove(s)

def start():
    subprocess.run([BIN + "initdb", "-D", DIR + "/db", "-A", "trust", "-E", "UTF8", "--no-sync"], check=True, capture_output=True)
    subprocess.run([BIN + "pg_ctl", "-D", DIR + "/db", "-w", "-l", DIR + "/pg.log", "-o", f"-c listen_addresses='' -c unix_socket_directories={DIR} -c fsync=off", "start"], check=True, capture_output=True)
    sql(f"""create role anon; create role authenticated; create schema auth; grant usage on schema auth, public to anon, authenticated;
      create table auth.users(id uuid primary key); insert into auth.users values ('{USER}'), ('{OTHER}');
      create function auth.uid() returns uuid language sql stable as $$ select (nullif(current_setting('request.jwt.claims', true), '')::jsonb->>'sub')::uuid $$;
      grant execute on function auth.uid() to anon, authenticated; create publication supabase_realtime;""")
    script = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "setup.sql")).read()
    sql(script); sql(script)

def stop(): subprocess.run([BIN + "pg_ctl", "-D", DIR + "/db", "-m", "immediate", "stop"], capture_output=True)

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def reply(self, code, body=b"", **headers):
        body = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        for k, v in {"Content-Type": "application/json", "Content-Length": len(body), **headers}.items(): self.send_header(k, str(v))
        self.end_headers(); self.wfile.write(body)
    def user(self): return access.get(self.headers.get("Authorization", "").removeprefix("Bearer "))
    def do_GET(self):
        u = urlparse(self.path); q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if u.path == "/auth/v1/authorize":
            code = secrets.token_hex(8); challenges[code] = q["code_challenge"]; server.last = q
            return self.reply(302, Location=f"{q['redirect_to']}?code={code}")
        if u.path == "/realtime/v1/websocket":
            key = base64.b64encode(hashlib.sha1((self.headers["Sec-WebSocket-Key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
            self.connection.sendall(f"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {key}\r\n\r\n".encode())
            sockets.append(self.connection)
            try:
                while self.connection.recv(65536): pass
            except OSError: pass
            self.close_connection = True
            return
        if u.path == "/rest/v1/entry":
            if not self.user(): return self.reply(401, {})
            return self.reply(200, json.loads(sql(f"select coalesce(json_agg(t), '[]') from (select id, data, at, seq from public.entry where seq > {int(q['seq'][3:])} order by seq limit {int(q['limit'])}) t", self.user())))
        self.reply(404, {})
    def do_POST(self):
        u = urlparse(self.path); raw = self.rfile.read(int(self.headers.get("Content-Length") or 0)); body = json.loads(raw or b"{}")
        if u.path == "/auth/v1/token":
            if "pkce" in u.query:
                want = challenges.pop(body["auth_code"], None)
                got = base64.urlsafe_b64encode(hashlib.sha256(body["code_verifier"].encode()).digest()).decode().rstrip("=")
                if want != got: return self.reply(400, {})
            elif not refresh.pop(body.get("refresh_token"), None): return self.reply(400, {})
            a, r = secrets.token_hex(8), secrets.token_hex(8); access[a] = USER; refresh[r] = USER
            return self.reply(200, {"access_token": a, "refresh_token": r, "expires_in": 3600, "user": {"id": USER, "email": "tester@example.com"}})
        if u.path == "/auth/v1/logout": return self.reply(204)
        if u.path == "/rest/v1/rpc/push":
            if not self.user(): return self.reply(401, {})
            return self.reply(200, push(body["entries"], self.user()))
        self.reply(404, {})

def rules():
    """The server's own promises."""
    def refused(f):
        try: f(); return False
        except RuntimeError: return True
    now = int(time.time() * 1000)
    n = "l:" + "a" * 8 + "-0000-4000-8000-" + "0" * 12
    yield "stores", push([{"id": n, "data": {"name": "one"}, "at": now - 50}])[0]["data"] == {"name": "one"}
    yield "older edit loses", push([{"id": n, "data": {"name": "old"}, "at": now - 99}])[0]["data"] == {"name": "one"}
    yield "newer edit wins", push([{"id": n, "data": None, "at": now - 10}])[0]["data"] is None
    yield "future clock is corrected", push([{"id": n, "data": {"name": "x"}, "at": now + 10**9}])[0]["at"] < now + 60000
    yield "other user sees nothing", sql("select count(*) from public.entry", OTHER) == "0"
    push([{"id": n, "data": {"name": "theirs"}, "at": now}], OTHER)
    yield "same id, separate users", sql(f"select data->>'name' from public.entry where id='{n}'", USER) == "x"
    yield "cannot write as someone else", refused(lambda: sql(f"insert into public.entry(user_id,id,data,at) values ('{OTHER}','l:zzz','{{}}',1)", USER))
    yield "cannot edit someone else", sql(f"update public.entry set data='{{}}' where user_id='{OTHER}' returning 1", USER) == ""
    yield "cannot hard-delete", refused(lambda: sql("delete from public.entry", USER))
    yield "signed out cannot read", refused(lambda: sql("set role anon; select * from public.entry"))
    yield "signed out cannot push", refused(lambda: sql("set role anon; select public.push('[]')"))
    yield "oversized data refused", refused(lambda: push([{"id": n, "data": {"name": secrets.token_hex(9000)}, "at": now + 5}]))
    yield "oversized batch refused", refused(lambda: push([{"id": f"k:{i}xx", "data": {}, "at": 1} for i in range(501)]))
    yield "realtime is on", sql("select count(*) from pg_publication_tables where tablename='entry'") == "1"
    def many(i): push([{"id": f"k:t{i}-{j}", "data": {"at": 1}, "at": 1} for j in range(20)])
    ts = [threading.Thread(target=many, args=(i,)) for i in range(8)]; [t.start() for t in ts]; [t.join() for t in ts]
    yield "parallel pushes keep every row", sql("select count(*), count(distinct seq) from public.entry where id like 'k:t%'", USER) == "160|160"
    sql("delete from public.entry")

server = ThreadingHTTPServer(("127.0.0.1", 8098), H); server.daemon_threads = True
if __name__ == "__main__":
    start()
    try:
        bad = 0
        for name, good in rules(): bad += not good; print("PASS" if good else "FAIL", name, flush=True)
        print("rule failures", bad, flush=True)
    finally: stop(); server.server_close()
