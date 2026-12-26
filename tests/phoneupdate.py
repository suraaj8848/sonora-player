#!/usr/bin/env python3
"""The phone updates itself from the PC, with the real apps. They must be paired, and the phone must have an older release.
Usage: phoneupdate.py <script that starts the PC app> <shelf folder> <new release.apk> <its version code> <same.apk signed with another key>"""
import hashlib, json, shutil, signal, sys
from phoneui import *; import phoneui as ui
PCSTART, SHELF, GOOD, CODE, STRANGE = sys.argv[1:6]
def version(): return re.search(r'versionCode=(\d+)', sh(f'dumpsys package {PK}')).group(1)
def pcpid(): return [int(p) for p in subprocess.run(['pgrep', '-f', os.environ.get('PCAPP', 'deb') + '/opt/sonora/bin/sonora$'], capture_output=True, text=True).stdout.split()]
def shelve(apk, sha=None):
    shutil.copy(apk, f'{SHELF}/x86_64.apk'); sha = sha or hashlib.sha256(open(apk, 'rb').read()).hexdigest()
    open(f'{SHELF}/update.json', 'w').write(json.dumps({'versionCode': int(CODE), 'versionName': 'test', 'apks': {'x86_64': {'url': '/apk/x86_64', 'sha256': sha}}}))
def said(t, s=40): return wait(lambda: any(t in v for v in texts()), s)
def press(): return tap('Update', wait=.1)
def library(): return {q: db(q) for q in ('SELECT uid, name FROM playlist ORDER BY uid', 'SELECT playlist_id, song, pos FROM item ORDER BY 1, 3', 'SELECT song FROM liked ORDER BY song', 'SELECT id FROM saved ORDER BY id', 'SELECT song, count FROM plays ORDER BY song', 'SELECT song, state, uri FROM download ORDER BY song')} | {'settings': sh(f'cd /data/data/{PK}/shared_prefs; cat $(ls | grep -vE "pages|mixes|widget") | grep -v last | cut -c1-200 | sort')}

OPEN = 'while iptables -D OUTPUT -d 10.0.2.2 -j DROP 2>/dev/null; do :; done; while iptables -D INPUT -s 10.0.2.2 -j DROP 2>/dev/null; do :; done'
sh(OPEN + '; cmd connectivity airplane-mode disable'); sh('logcat -c; logcat -b crash -c; wm dismiss-keyguard; cmd notification cancel_all 2>/dev/null'); old = version(); print('   installed now:', old)
good = open(GOOD, 'rb').read(); bad = bytearray(good); bad[len(bad) // 2] ^= 1; open(f'{SHELF}/../altered.apk', 'wb').write(bad)
shelve(f'{SHELF}/../altered.apk', hashlib.sha256(good).hexdigest())
[os.kill(p, signal.SIGTERM) for p in pcpid()]; time.sleep(3); subprocess.run(['bash', PCSTART]); start()
there = said('Version test is ready', 60); ok('the phone says a new version is ready, on every screen', there, texts()); shot('up-1-banner')
if not there: sys.exit('no offer, so nothing to test')
press(); time.sleep(2); t = texts(); shot('up-2-allow'); ask = next((w for w in ('Allow from this source', 'Always allow') if any(w in v for v in t)), None); first = ask is not None; print('   Android asks once:', t[:6])
if first:
    tap(ask, wait=1); shot('up-3-allowed'); sh('input keyevent BACK'); time.sleep(1)
    if any('Allowing this source' in v for v in texts()): sys.exit('stuck on the page where Android asks')
ok('an altered file is refused', said('damaged or altered') and version() == old, texts()); shot('up-4-altered')
shelve(STRANGE); wait(lambda: find('Update') is not None, 20); press()
r = said('was not installed. Your current version still works'); shot('up-5-strange'); ok("a file signed with a stranger's key is refused by Android", r and version() == old, texts())
shelve(GOOD); wait(lambda: find('Update') is not None, 20)
q = subprocess.Popen(ADB + ['shell'], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, text=True, bufsize=1)
q.stdin.write(f'while [ ! -s /data/data/{PK}/cache/update/app.apk ]; do :; done; iptables -I OUTPUT -d 10.0.2.2 -j DROP; iptables -I INPUT -s 10.0.2.2 -j DROP\n'); sh(f'rm -rf /data/data/{PK}/cache/update')
press(); time.sleep(1); size = sh(f'stat -c %s /data/data/{PK}/cache/update/app.apk').strip(); r = said('The update stopped', 90); shot('up-6-cut'); ok(f'Wi-Fi cut during the download ({size} of {len(good)} bytes): stopped with a clear message', r and version() == old, texts())
q.stdin.close(); sh(OPEN)
before = library(); wait(lambda: find('Update') is not None, 60); t = time.time(); press(); saw = []
while version() == old and time.time() < t + 90: saw += [v for v in texts() if v not in saw]; time.sleep(.2)
ok('one press installs the new version', version() == CODE, version()); print('   %.0f s, and the screen said:' % (time.time() - t), [v for v in saw if 'nstall' in v or 'ownload' in v or 'repar' in v])
ok('Android asked nothing more', not any('Do you want to' in v or 'Update this app' in v for v in saw), saw)
time.sleep(3); sh('cmd statusbar expand-notifications'); time.sleep(1.5); shot('up-7-done'); ok('a notification says it is done', said('Sonora is updated', 10), texts()); tap('Sonora is updated', wait=3)
after = library(); ok('playlists, songs, likes and settings are untouched', all(before[k] == after[k] for k in before), [k for k in before if before[k] != after[k]])
ok('no more offer, still paired', wait(lambda: not any('is ready' in v for v in texts()), 20)); tap('Settings', wait=1); scroll('Sync now'); ok('connected again', said('Connected.', 30), texts()); shot('up-8-paired')
c = crashes(); ok('no crash', PK not in c, c[:2000]); print('failures', ui.bad)
