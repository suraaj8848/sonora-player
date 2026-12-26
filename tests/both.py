#!/usr/bin/env python3
"""Drives the real phone app (in the emulator, adb root) and the real PC app (on the hidden display) against each other.
They must be paired already. Usage: both.py <PC data folder> <script that starts the PC app> <parts…>"""
import json, random, signal, sqlite3, sys
from phoneui import *; import phoneui as ui
HOME, PCSTART = sys.argv[1:3]; PARTS = sys.argv[3:] or ['live', 'offline', 'drop', 'killphone', 'killpc', 'strangers']
os.environ['DISPLAY'] = ':77'; random.seed(7)
PCMORE = (598, 330) if "offline" in PARTS else (549, 330); PCPIN = 3; PCRENAME = 5; PCSONG = (520, 225); PCADD = (1104, 720); PCFIRST = (638, 190)  # places in the PC window while the player is open beside the page
QL = "SELECT p.uid, p.name FROM playlist p ORDER BY p.uid"
QI = "SELECT p.uid, i.song FROM item i JOIN playlist p ON p.id=i.playlist_id WHERE i.song LIKE 'yt:%' ORDER BY p.uid, i.pos"
QK = "SELECT song FROM liked WHERE song LIKE 'yt:%' ORDER BY song"
QS = "SELECT id FROM saved ORDER BY id"
QE = "SELECT id, data FROM extra WHERE id GLOB '[cnteb]:*' ORDER BY id"  # pins, covers, sources, trims, equalizers and places of songs
def pcdb(q):
    d = sqlite3.connect(f'file:{HOME}/data/library.db?mode=ro', uri=True, timeout=5)
    try: return ['|'.join(map(str, r)) for r in d.execute(q)]
    finally: d.close()
SQL = "sqlite3 -cmd '.timeout 9000' -readonly"  # waits while the app is writing, instead of coming back empty
def phdb(q): return [l for l in sh(f'{SQL} -separator "|" /data/data/{PK}/databases/library.db "{q}"').replace('\r', '').split('\n') if l]
def views():
    try: return [[f(q) for q in (QL, QI, QK, QS, QE)] for f in (pcdb, phdb)]
    except sqlite3.Error as e: return [['busy', str(e)], ['x']]
def same(): a, b = views(); return a == b
def diff(): a, b = views(); return [(len(x), len(y)) for x, y in zip(a, b)] if len(a) == len(b) else a
def names(db): return [l.split('|', 1)[1] for l in db(QL)]
def x(*c): subprocess.run(['xdotool', *map(str, c)], check=True)
def click(a, b, wait=.8): x('mousemove', a, b, 'click', 1); time.sleep(wait)
def pcshot(n): subprocess.run(['import', '-window', 'root', f'{S}/{n}.png'])
def timed(name, f, s=20):
    t = time.time(); r = wait2(f, s); ok(name, r, diff()); print('   %.1f s' % (time.time() - t)); return r
def wait2(f, s):
    e = time.time() + s
    while time.time() < e:
        if f(): return True
        time.sleep(.15)
    return False
def net(on): sh('svc wifi %s; svc data %s' % (('enable',) * 2 if on else ('disable',) * 2))
def pcnew(n): click(170, 437); x('type', n); x('key', 'Return'); time.sleep(.6)
def pcopen(n): click(140, 545 + 50 * [l for l in pcdb("SELECT p.name FROM playlist p LEFT JOIN extra e ON e.id='c:'||p.uid ORDER BY COALESCE(e.data LIKE '%\"pin\":true%', 0) DESC, p.name COLLATE NOCASE")].index(n), 1.2)
def pcmenu(n, entry):  # the menu of an empty playlist opens with the arrow keys as well, so its entries need no positions
    pcopen(n); click(*PCMORE, .7); [x('key', 'Down') for _ in range(entry)]; x('key', 'Return'); time.sleep(.7)
def pcrename(old, new): pcmenu(old, PCRENAME); x('key', 'ctrl+a'); x('type', new); x('key', 'Return'); time.sleep(.5)
def top(): tap('Home', last=True, wait=1); tap('Library', last=True, wait=1); [sh('input swipe 500 900 500 1900 150') for _ in range(4)]; time.sleep(.8)
def phlist(n): top(); scroll(n); tap(n, wait=1)
def phrename(old, new): phlist(old); tap(f'More options for {old}', wait=1); tap('Rename', wait=1); e = [n for n in nodes() if n.get('class', '').endswith('EditText')][-1]; sh('input keyevent KEYCODE_MOVE_END ' + 'KEYCODE_DEL ' * 24); sh(f'input text {new}'); tap('Save', wait=.5)
def phnew(n): top(); tap('New playlist', wait=1); sh(f'input text {n}'); time.sleep(.3); tap('Save', wait=.5)
def settle(s=60):
    r = wait2(same, s)
    return r
def pcpid(): return [int(p) for p in subprocess.run(['pgrep', '-f', 'deb/opt/sonora/bin/sonora$'], capture_output=True, text=True).stdout.split()]
def big(): sh(f"am start -W -n {PK}/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI'"); return wait(lambda: find('Add to my playlists') is not None, 30)
def pos(t):
    n = find(t); a, b, c, d = map(int, re.findall(r'\d+', n.get('bounds'))); return (a + c) // 2, (b + d) // 2

sh('logcat -c; logcat -b crash -c; wm dismiss-keyguard; am force-stop ' + PK); net(True); start()
ok('both start equal', settle(), diff())
if 'live' in PARTS:
    ONE = f'Live{int(time.time())}'; TWO = ONE.replace('Live', 'Twice')  # new names, so lists of earlier runs are never mistaken for these
    pcnew(ONE); timed('new playlist PC -> phone', lambda: ONE in names(phdb))
    ok('it shows on the phone without touching it', (tap('Library', last=True, wait=1), scroll(ONE))[1], texts())
    phrename(ONE, TWO); timed('rename phone -> PC', lambda: TWO in names(pcdb))
    sh(f"am start -W -n {PK}/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'yellow coldplay'"); wait(lambda: find('More options for Yellow', part=True) is not None, 30)
    before = len(pcdb(QI)); tap('More options for Yellow', part=True, wait=1); tap('Add to playlist', wait=1); scroll(TWO); tap(TWO, wait=.3); timed('song added on the phone -> PC', lambda: len(pcdb(QI)) == before + 1); tap('Done', wait=1)
    tap('More options for Yellow', part=True, wait=1)
    if find('Remove from Liked songs') is not None: tap('Remove from Liked songs', wait=1); tap('More options for Yellow', part=True, wait=1)
    time.sleep(3); likes = len(pcdb(QK)); tap('Add to Liked songs', wait=.3); timed('like on the phone -> PC', lambda: len(pcdb(QK)) == likes + 1)
    pcopen(TWO); pcshot('both-pc'); ok('equal', settle(), diff())
if 'new' in PARTS:
    def uid(n): return [l.split('|')[0] for l in pcdb(QL) if l.split('|', 1)[1] == n][0]
    def pinned(f, u): return any(l.startswith(f'c:{u}|') and '"pin":true' in l.replace(' ', '') for l in f(QE))
    def button(n, entry): phlist(n); tap(f'More options for {n}', wait=1); tap(entry, wait=1.2)
    pcnew('ANewList'); wait2(lambda: 'ANewList' in names(phdb), 20); u = uid('ANewList')
    pcmenu('ANewList', PCPIN); timed('pinned on the PC -> phone', lambda: pinned(phdb, u))
    # Kept downloaded on the phone: a song that is added on the PC arrives there as a file by itself.
    button('ANewList', 'Keep it downloaded'); shot('new-1-kept'); print('   phone keeps:', phdb('SELECT id, auto FROM job'))
    click(600, 89, .5); x('key', 'ctrl+a'); x('type', 'https://youtu.be/jNQXAC9IVRw'); x('key', 'Return'); time.sleep(6); pcshot('new-2-song')
    x('keydown', 'ctrl'); click(*PCSONG, .4); x('keyup', 'ctrl'); time.sleep(.5); pcshot('new-3-ticked'); click(*PCADD, 1); pcshot('new-4-lists'); click(*PCFIRST, 1)
    timed('a song put in the list on the PC -> phone', lambda: any(u in l and 'jNQXAC9IVRw' in l for l in phdb(QI)))
    ok('and it is downloaded there by itself', wait2(lambda: phdb("SELECT state FROM download WHERE song='yt:jNQXAC9IVRw'") == ['1'], 60), phdb('SELECT * FROM download')); phlist('ANewList'); shot('new-5-downloaded')
    # Deleted on the phone, brought back on the phone, on both devices.
    button('ANewList', 'Delete'); shot('new-8-deleted'); timed('deleted on the phone -> PC', lambda: 'ANewList' not in names(pcdb)); ok('both keep it under Recently deleted', any('ANewList' in l for l in pcdb('SELECT name FROM trash')) and any('ANewList' in l for l in phdb('SELECT name FROM trash')))
    top(); scroll('Recently deleted'); tap('Recently deleted', wait=1); shot('new-9-trash'); tap('Restore', wait=1) or print(texts()); timed('back on both, with its song and its pin', lambda: 'ANewList' in names(pcdb) and 'ANewList' in names(phdb) and pinned(pcdb, uid('ANewList')) and any(uid('ANewList') in l for l in pcdb(QI)))
    ok('equal', settle(), diff())
if 'remote' in PARTS:
    # The phone steers the PC. The song that plays there may change at any time, so it is paused before looking closely.
    click(600, 89, .5); x('key', 'ctrl+a'); x('type', 'https://youtu.be/dQw4w9WgXcQ'); x('key', 'Return'); time.sleep(6); click(*PCSONG, 5); tap('Home', last=True, wait=1); tap('Control TestPC', wait=2.5); shot('new-6-remote')
    ok('the phone shows what the PC plays', find('Pause the PC') is not None and find('Never Gonna Give You Up', part=True) is not None, texts()); tap('Pause the PC', wait=1.5); ok('and pauses it', find('Play on the PC') is not None, texts())
    if find('Unlike on the PC') is not None: tap('Unlike on the PC', wait=2)
    tap('Like on the PC', wait=.3); timed('a like through the remote control', lambda: 'yt:dQw4w9WgXcQ' in pcdb(QK) and 'yt:dQw4w9WgXcQ' in phdb(QK)); a = [t for t in texts() if re.fullmatch(r'\d+:\d\d', t)][0]
    tap('Play it here', wait=.5); ok('the music comes over to the phone', wait(lambda: state()[0][0] == 'PLAYING' and 'Never Gonna' in (state()[1] or ''), 30), state()); print(f'   the PC stopped at {a}, the phone is at {state()[0][1] / 1000:.0f} s'); shot('new-7-here')
    tap('Control TestPC', wait=2.5); tap('Play my queue there', wait=4); ok('and back to the PC', find('Pause the PC') is not None and state()[0][0] != 'PLAYING', (texts(), state())); tap('Pause the PC', wait=1); sh('input keyevent 4')
if 'offline' in PARTS:
    for i, first in enumerate(('pc', 'phone')):
        name = f'Away{i}'; pcnew(name); ok('ready', wait2(lambda: name in names(phdb), 20), names(phdb))
        net(False); time.sleep(3)
        last = f'Last{i}-{os.getpid()}'
        for who in ((first, 'phone' if first == 'pc' else 'pc')):
            new = last if who != first else f'First{i}-{os.getpid()}'
            pcrename(name, new) if who == 'pc' else phrename(name, new); time.sleep(1.5)
            ok(f'renamed on the {who}', wait2(lambda: new in names(pcdb if who == 'pc' else phdb), 6), names(pcdb if who == 'pc' else phdb)[:8])
        pcnew(f'PcAway{i}'); phnew(f'PhoneAway{i}')
        ok(f'different while apart ({first} edited first)', not same())
        tap('Settings', wait=1); scroll('Sync now'); t = [v for v in texts() if 'aired' in v or 'found' in v.lower() or 'reach' in v or 'Wi-Fi' in v]; print('   phone says:', t[:3]); shot(f'both-away{i}')
        tap('Sync now', wait=2); shot(f'both-away-now{i}'); click(170, 362, 1.5); pcshot(f'both-pc-away{i}')
        net(True); timed('equal after coming back', same, 90)
        ok('newest name won on both', last in names(pcdb) and last in names(phdb) and f'First{i}-{os.getpid()}' not in names(pcdb) + names(phdb), names(pcdb))
        ok('nothing made while apart is lost', {f'PcAway{i}', f'PhoneAway{i}'} <= set(names(pcdb)) & set(names(phdb)), names(pcdb))
def flood(n=3):
    """Makes several long playlists in a row, so a sync is surely on its way."""
    p = pos('Add to my playlists'); sh(';'.join([f'input tap {p[0]} {p[1]}'] * n))
def cleanup():
    """Empties the lists made by flood() the way a user would not, but fast: straight in the phone's own database while the app is closed."""
    sh(f'am force-stop {PK}'); sh(f"sqlite3 /data/data/{PK}/databases/library.db \"PRAGMA foreign_keys=ON; DELETE FROM playlist WHERE name LIKE 'Popular%'\""); start(); return settle(90)
if 'drop' in PARTS:
    good = 0; N = 8
    for i in range(N):
        big(); a = len(pcdb(QI)); flood(); time.sleep(random.uniform(0, 1.6)); net(False); time.sleep(1.5); mid = len(pcdb(QI)) - a; there = len(phdb(QI)) - a; time.sleep(random.uniform(.5, 3)); net(True)
        r = settle(90); good += r; print(f'   drop {i+1}: {mid} of {there} songs had arrived when the line went; equal again: {r}', diff() if not r else '', flush=True)
    ok(f'Wi-Fi dropped during a sync: {good} of {N} recovered', good == N); ok('lists removed again on both', cleanup(), diff())
if 'killphone' in PARTS:
    good = 0; N = 6
    for i in range(N):
        big(); a = len(pcdb(QI)); flood(); time.sleep(random.uniform(0, 1.6)); sh(f'kill -9 $(pidof {PK})'); time.sleep(.5); mid = len(pcdb(QI)) - a; there = len(phdb(QI)) - a; start()
        r = settle(90) and phdb('PRAGMA integrity_check') == ['ok']; good += r; print(f'   phone killed {i+1}: {mid} of {there} songs had arrived; equal again: {r}', diff() if not r else '', flush=True)
    ok(f'phone app killed during a sync: {good} of {N} recovered', good == N); ok('lists removed again on both', cleanup(), diff())
if 'killpc' in PARTS:
    good = 0; N = 6
    for i in range(N):
        big(); a = len(pcdb(QI)); flood(); time.sleep(random.uniform(0, 1.6)); [os.kill(p, signal.SIGKILL) for p in pcpid()]; time.sleep(1.5); mid = len(pcdb(QI)) - a; there = len(phdb(QI)) - a; subprocess.run(['bash', PCSTART])
        r = settle(120) and pcdb('PRAGMA integrity_check') == ['ok']; good += r; print(f'   PC killed {i+1}: {mid} of {there} songs had arrived; equal again: {r}', diff() if not r else '', flush=True)
    ok(f'PC app killed during a sync: {good} of {N} recovered', good == N); ok('lists removed again on both', cleanup(), diff())
def quick():
    """A shell on the phone that is already open, so a command lands within milliseconds."""
    return subprocess.Popen(ADB + ['shell'], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, text=True, bufsize=1)
CUT = 'iptables -I OUTPUT -d 10.0.2.2 -j DROP; iptables -I INPUT -s 10.0.2.2 -j DROP'
JOIN = 'while iptables -D OUTPUT -d 10.0.2.2 -j DROP 2>/dev/null; do :; done; while iptables -D INPUT -s 10.0.2.2 -j DROP 2>/dev/null; do :; done'
if 'mid' in PARTS:
    count = QI.replace('p.uid, i.song', 'COUNT(*)').split(' ORDER')[0]; sh(JOIN)
    def pcpage(): click(140, 142, 1); click(600, 89, .5); x('type', 'https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI'); x('key', 'Return'); time.sleep(7)
    for way in ('phone -> PC', 'PC -> phone'):
        for what in ('Wi-Fi cut', 'phone app killed', 'PC app killed'):
            if os.environ.get('ONLY', what) not in f'{way}, {what}': continue
            good = mid = 0; N = 4
            if way[0] == 'P': pcpage()
            for i in range(N):
                if way[0] == 'p': big()
                elif what == 'PC app killed' and i: pcpage()
                pid = sh(f'pidof {PK}').strip(); a = int(pcdb(count)[0]); q = quick(); line = CUT if what[0] == 'W' else f'kill -9 {pid}'
                if way[0] == 'p':
                    flood(8); e = time.time() + 40
                    while int(pcdb(count)[0]) <= a and time.time() < e: time.sleep(.004)
                    if what == 'PC app killed': [os.kill(p, signal.SIGKILL) for p in pcpid()]
                    else: q.stdin.write(line + '\n')
                    time.sleep(1.2); here, whole = int(pcdb(count)[0]) - a, int(phdb(count)[0]) - a
                else:
                    if what != 'PC app killed': q.stdin.write(f'while c=$({SQL} /data/data/{PK}/databases/library.db "{count}"); [ -z "$c" ] || [ "$c" -le {a} ]; do :; done; {line}\n')
                    x('mousemove', 925, 328); [(x('click', 1), time.sleep(.05)) for _ in range(8)]
                    if what == 'PC app killed':
                        e = time.time() + 40
                        while int(phdb(count)[0]) <= a and time.time() < e: pass
                        [os.kill(p, signal.SIGKILL) for p in pcpid()]
                    if what[0] == 'W' and not wait2(lambda: '10.0.2.2' in sh('iptables -S OUTPUT'), 40): print('   !! the cut never came')
                    if what[0] == 'p' and not wait2(lambda: sh('pidof ' + PK).strip() != pid, 40): print('   !! the kill never came')
                    time.sleep(1.2); here, whole = int(phdb(count)[0]) - a, int(pcdb(count)[0]) - a
                q.stdin.close()
                if what[0] == 'p' and not wait2(lambda: sh('pidof ' + PK).strip() != pid, 40): print('   !! the kill never came')
                time.sleep(random.uniform(0, 2))
                if what[0] == 'W': sh(JOIN); print(end='' if '10.0.2.2' not in sh('iptables -S') else '   !! still cut\n')
                elif what[0] == 'p': start()
                else: subprocess.run(['bash', PCSTART])
                r = settle(120) and phdb('PRAGMA integrity_check') == ['ok'] and pcdb('PRAGMA integrity_check') == ['ok']; good += r; mid += 0 < here < whole
                print(f'   {way}, {what} {i+1}: {here} of {whole} songs across; equal and undamaged again: {r}', diff() if not r else '', flush=True)
                cleanup()
            ok(f'{way}, {what} during a sync: {good} of {N} recovered, {mid} of them cut in the middle', good == N)
if 'strangers' in PARTS:
    import tempfile
    port = subprocess.run("ss -ltnp | grep -oE '4765[5-9]' | head -1", shell=True, capture_output=True, text=True).stdout.strip(); d = tempfile.mkdtemp(); print('   port', port)
    c = subprocess.run(['curl', '-sk', '-m', '8', f'https://127.0.0.1:{port}/pull?after=0'], capture_output=True, text=True); ok('a stranger without a certificate gets nothing', c.returncode != 0 and not c.stdout, (c.returncode, c.stdout[:200]))
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes', '-keyout', f'{d}/k', '-out', f'{d}/c', '-days', '9', '-subj', '/CN=Sonora'], capture_output=True)
    c = subprocess.run(['curl', '-sk', '-m', '8', '--cert', f'{d}/c', '--key', f'{d}/k', f'https://127.0.0.1:{port}/pull?after=0'], capture_output=True, text=True); ok('a stranger with an own certificate gets nothing', c.returncode != 0 and not c.stdout, (c.returncode, c.stdout[:200]))
    c = subprocess.run(['curl', '-s', '-m', '8', f'http://127.0.0.1:{port}/pull?after=0'], capture_output=True, text=True); ok('an unencrypted request gets nothing', not c.stdout, c.stdout[:200])
    ok('the paired phone still works', settle(), diff())
c = crashes(); ok('no crash on the phone', PK not in c, c[:2500]); print('failures', ui.bad)
