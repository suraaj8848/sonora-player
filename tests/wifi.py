#!/usr/bin/env python3
"""Phone and PC link code on a private virtual network. Needs no root: everything happens inside `unshare`.
Run: ./tests/wifi.py   (after: gradle :desktop:testClasspath)
To let one side be another version, give its class path in CP_pc or CP_phone, and its folder of engines in RES_pc or RES_phone."""
import json, os, random, shutil, subprocess, sys, tempfile, time

if os.environ.get('INSIDE') != '1':
    os.execvpe('unshare', ['unshare', '-Urn', sys.executable, os.path.abspath(__file__)] + sys.argv[1:], {**os.environ, 'INSIDE': '1'})

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CP = {r: os.environ.get('CP_' + r) or open(f'{ROOT}/desktop/build/test-classpath.txt').read() for r in ('pc', 'phone')}
JAVA = next((j for j in [os.path.expanduser('~/Android/jdk-21/bin/java')] if os.path.exists(j)), 'java')
HOME = tempfile.mkdtemp(prefix='sonora-wifi-')
bad = 0

def run(*c): subprocess.run(c, check=True)
def ok(name, good, info=''):
    global bad
    bad += not good
    print(('PASS ' if good else 'FAIL ') + name, '' if good else str(info)[:600], flush=True)

class Side:
    def __init__(self, role): self.role = role; self.start()
    def start(self):
        env = {**os.environ, 'SONORA_HOME': f'{HOME}/{self.role}', 'SONORA_NAME': 'Test ' + self.role, 'SONORA_RESOURCES': os.environ.get('RES_' + self.role) or f'{ROOT}/desktop/resources/linux-x64'}
        cmd = [JAVA, '-Xmx256m', '-Djava.awt.headless=true', '-cp', CP[self.role], 'app.sonora.player.Harness', self.role]
        if self.role == 'phone': cmd = ['nsenter', f'--net=/proc/{NS.pid}/ns/net'] + cmd
        self.p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=open(f'{HOME}/{self.role}.log', 'a'), text=True, bufsize=1, env=env)
        while self.p.stdout.readline().strip() != 'ready':
            if self.p.poll() is not None: sys.exit(open(f'{HOME}/{self.role}.log').read()[-2000:])
    def __call__(self, line):
        self.p.stdin.write(line + '\n')
        while True:
            r = self.p.stdout.readline()
            if not r: raise RuntimeError(self.role + ' died')
            if r.startswith('= '): return r[2:].strip()
    def js(self, line): return json.loads(self(line))
    def kill(self): self.p.kill(); self.p.wait()

def wait(f, t=20):
    end = time.time() + t
    while time.time() < end:
        try:
            if f(): return True
        except (KeyError, ValueError): pass
        time.sleep(.1)
    return False
def same(): a, b = phone.js('view'), pc.js('view'); return a == b
def wifi(on): run('ip', 'link', 'set', 'wifi0', 'up' if on else 'down')

run('ip', 'link', 'set', 'lo', 'up')
NS = subprocess.Popen(['unshare', '-n', 'sleep', '100000']); time.sleep(.5)
inside = lambda *c: run('nsenter', f'--net=/proc/{NS.pid}/ns/net', *c)
run('ip', 'link', 'add', 'wifi0', 'type', 'veth', 'peer', 'name', 'wlan0', 'netns', str(NS.pid))
run('ip', 'addr', 'add', '192.168.77.1/24', 'broadcast', '192.168.77.255', 'dev', 'wifi0'); wifi(True)
inside('ip', 'link', 'set', 'lo', 'up'); inside('ip', 'addr', 'add', '192.168.77.2/24', 'broadcast', '192.168.77.255', 'dev', 'wlan0'); inside('ip', 'link', 'set', 'wlan0', 'up')

try:
    pc, phone = Side('pc'), Side('phone')
    print(phone('fill OnPhone 1 20')); pc('fill OnPc 21 30')
    code = pc('invite'); print('code', code[:12] + '…' + code[-60:])
    ok('pairs with the code', phone('pair ' + code) == 'ok')
    ok('both have both playlists', wait(lambda: same() and len(pc.js('view')['lists']) == 2), (phone('view'), pc('view')))
    ok('phone knows the time of the last sync', phone.js('state')['last'] > time.time() * 1000 - 20000, phone('state'))
    ok('PC knows it too', wait(lambda: pc.js('state')['last'] > time.time() * 1000 - 20000 and pc.js('state')['online']), pc('state'))

    t = time.time(); pc('like 21'); ok('PC change reaches the phone', wait(lambda: phone.js('view')['liked'] == '21')); print('   %.1f s' % (time.time() - t))
    t = time.time(); phone('like 5'); ok('phone change reaches the PC', wait(lambda: pc.js('view')['liked'] == '21 5')); print('   %.1f s' % (time.time() - t))

    # ---- edits on both sides while apart
    wifi(False); time.sleep(1)
    phone('rename OnPhone PhoneName'); time.sleep(.05); pc('rename OnPhone PcName')          # PC is newer
    pc('order OnPc reverse'); time.sleep(.05); phone('order OnPc reverse'); time.sleep(.05); phone('drop OnPc 25')   # phone is newer
    phone('fill Holiday 40 45'); pc('fill Work 50 55'); pc('unlike 5'); phone('like 6')
    ok('phone says the PC is not found', wait(lambda: "Can't find" in phone.js('state')['problem'], 60), phone('state')); print('  ', phone.js('state')['problem'])
    ok('PC says the phone is not found', wait(lambda: not pc.js('state')['online'], 30) and "Can't find" in pc('now'), pc('now')); print('  ', pc('now'))
    wifi(True); ok('they meet again', wait(same, 40), (phone('view'), pc('view')))
    v = pc.js('view')
    ok('newest name wins', 'PcName' in v['lists'] and 'PhoneName' not in v['lists'], v)
    ok('newest order wins, removed song stays removed', v['lists']['OnPc'] == ' '.join(str(i) for i in range(30, 20, -1) if i != 25), v['lists'].get('OnPc'))
    ok('new playlists and likes from both sides are there', 'Holiday' in v['lists'] and 'Work' in v['lists'] and v['liked'] == '21 6', v)

    # ---- the PC gets another address
    phone('away'); time.sleep(.5)
    run('ip', 'addr', 'del', '192.168.77.1/24', 'dev', 'wifi0'); run('ip', 'addr', 'add', '192.168.77.99/24', 'broadcast', '192.168.77.255', 'dev', 'wifi0')
    pc('like 50'); phone('back')
    ok('phone finds the PC at a new address', wait(same, 30), phone('state'))

    # ---- the connection drops in the middle of a big sync, many times
    run('tc', 'qdisc', 'add', 'dev', 'wifi0', 'root', 'netem', 'rate', '4mbit', 'delay', '15ms') if shutil.which('tc') else print('no tc: full speed')
    rnd = random.Random(1); n = 1000; cut = 0
    for i in range(6):
        phone(f'fill BigA {n} {n + 599}'); pc(f'fill BigB {n + 3000} {n + 3599}'); n += 600
        time.sleep(.75 + rnd.random() * 1.2)
        partial = not same(); wifi(False); cut += partial; time.sleep(.5 + rnd.random())
        phone(f'like {n}'); pc(f'like {n + 1}'); wifi(True); time.sleep(rnd.random() * 2); phone('now')
    ok(f'same after 6 drops ({cut} hit an unfinished sync)', cut >= 3 and wait(lambda: same() and len(pc.js('view')['lists']['BigA'].split()) == 3600 and len(phone.js('view')['lists']['BigB'].split()) == 3600, 120), (phone('state'), pc('state')))

    # ---- either app is killed in the middle of a sync
    n = 10000; hit = 0
    for i in range(8):
        side = (phone, pc)[i % 2]
        phone(f'fill KillA {n} {n + 599}'); pc(f'fill KillB {n + 5000} {n + 5599}'); n += 600
        time.sleep(.75 + rnd.random() * 1.2); hit += not same()
        side.kill(); side.start()
        ok(f'{side.role} database is whole after a kill', side('check') == 'ok')
    want = 8 * 600
    ok(f'same after 8 kills ({hit} hit an unfinished sync)', hit >= 4 and wait(lambda: same() and len(pc.js('view')['lists']['KillA'].split()) == want and len(phone.js('view')['lists']['KillB'].split()) == want, 180), (phone('state'), pc('state'), len(phone('view')), len(pc('view'))))
    if shutil.which('tc'): run('tc', 'qdisc', 'del', 'dev', 'wifi0', 'root')

    # ---- unpairing
    phone('unpair'); ok('unpairing on the phone reaches the PC', wait(lambda: not pc.js('state')['paired']))
    k = len(phone.js('view')['lists']); ok('playlists stay after unpairing', k >= 7 and same())
    phone('fill Private 1 3'); time.sleep(2); ok('nothing syncs any more', 'Private' not in pc.js('view')['lists'])
    ok('pairs again', phone('pair ' + pc('invite')) == 'ok'); ok('and merges without duplicates', wait(same, 180) and len(pc.js('view')['lists']) == k + 1, (len(pc.js('view')['lists']), k))
    pc('unpair'); ok('unpairing on the PC reaches the phone', wait(lambda: not phone.js('state')['paired'], 10)); print('  ', phone.js('state')['problem'])

    # ---- the PC app starts with an empty library after its data was lost
    phone('pair ' + pc('invite')); wait(same, 180); pc.kill()
    for f in os.listdir(f'{HOME}/pc/data'):
        if f.startswith('library.db'): os.remove(f'{HOME}/pc/data/{f}')
    pc.start(); ok('a PC that lost its library gets it back from the phone', wait(lambda: same() and len(pc.js('view')['lists']) == k + 1, 300), (phone('state'), len(pc.js('view')['lists'])))
finally:
    for f in ('pc', 'phone'):
        e = [l for l in open(f'{HOME}/{f}.log') if 'Exception' in l]
        if e: print(f, 'log:', e[:8])
    for s in ('pc', 'phone'):
        if s in globals(): globals()[s].kill()
    NS.kill(); shutil.rmtree(HOME, ignore_errors=True)
print('failures', bad); sys.exit(bool(bad))
