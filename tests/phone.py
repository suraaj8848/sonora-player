#!/usr/bin/env python3
"""Uses the finished phone app like a person would. Needs the internet, adb root and tones named "Test Tone 1" and so on in Music."""
import sys
from phoneui import *; import phoneui as ui
PARTS = sys.argv[1:] or ['back', 'themes', 'search', 'dead', 'podcast', 'download', 'player', 'sound', 'survive', 'random']
def share(t): sh(f"am start -W -n {PK}/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '{t}'"); time.sleep(1)
def keyboard(): return 'mInputShown=true' in sh('dumpsys input_method')
def net(on): sh('svc wifi %s; svc data %s' % (('enable',) * 2 if on else ('disable',) * 2))
def playing(what=''): s = state(); return s[0][0] == 'PLAYING' and what.lower() in (s[1] or '').lower()
def pos(): return state()[0][1]
def pid(): return sh(f'pidof {PK}').strip()
def box(n): return list(map(int, re.findall(r'\d+', n.get('bounds'))))
def tab(t): tap(t, last=True, wait=1.2)
def moves():
    a = pos(); time.sleep(4); sh('input keyevent 85'); time.sleep(.7); b = pos(); sh('input keyevent 85'); time.sleep(.7); return b - a > 2500, (a, b)
def row(t):
    """The buttons under the title are one row that can be swiped. Brings one of them in."""
    for _ in range(5):
        if find(t) is not None: return
        b = next((n for n in map(find, ('Share', 'Save to a playlist', 'Start radio')) if n is not None), None)
        if b is None: return
        y = (box(b)[1] + box(b)[3]) // 2; sh(f'input swipe 900 {y} 450 {y} 250'); time.sleep(.6)
def player():
    """Opens the big player by tapping the small one."""
    n = box(find('Next', last=True)); sh(f'input tap 420 {(n[1] + n[3]) // 2}'); time.sleep(1.6)

sh('settings put secure show_ime_with_hard_keyboard 1; logcat -c; logcat -b crash -c; wm dismiss-keyguard; settings put system accelerometer_rotation 0; settings put system user_rotation 0'); net(True)
sh(f'am force-stop {PK}'); start()
if 'back' in PARTS:
    # The phone's own back key: every press is one step back, the way the user came.
    def key(): sh('input keyevent 4'); time.sleep(1.2)
    def front(): return PK in sh('dumpsys activity activities | grep -m1 topResumedActivity')
    def has(*t): s = set(texts()); return all(x in s for x in t)
    def here(name, what, s=8): ok('back leads to ' + name, wait(what, s), texts()[:25])
    def section(t): return lambda: any(n.get('selected') == 'true' and any(m.get('text') == t for m in n.iter('node')) for n in nodes())
    def cards():
        '''Whole covers that open an album or playlist.'''
        return [n for n in nodes() if n.get('clickable') == 'true' and box(n)[3] < 1880 and box(n)[3] - box(n)[1] > 250 and box(n)[2] < 1000 and any(re.match('(Album|Playlist|Single|EP) •', m.get('text') or '') for m in n.iter('node'))]
    tab('Explore'); wait(lambda: len(cards()) > 1, 25); sh('input swipe 500 1500 500 1250 600'); time.sleep(1.5); c = [box(n) for n in cards()][:2]; was = texts()
    sh(f'input tap {(c[0][0] + c[0][2]) // 2} {(c[0][1] + c[0][3]) // 2}'); ok('Explore: a playlist or album opens', wait(lambda: has('Back'), 20), texts()[:20]); first = texts()[:6]; shot('bk-1-page')
    key(); here('Explore', lambda: section('Explore')() and find('Back') is None); ok('at the same height as before', len(set(was) & set(texts())) > len(set(was)) * .7, (was, texts())); shot('bk-2-explore')
    sh(f'input tap {(c[1][0] + c[1][2]) // 2} {(c[1][1] + c[1][3]) // 2}'); ok('another one opens from there', wait(lambda: has('Back') and texts()[:6] != first, 20), texts()[:20]); sh('settings put system user_rotation 1'); time.sleep(2); sh('settings put system user_rotation 0'); time.sleep(2); ok('turning the phone keeps the page', has('Back'), texts()[:20])
    key(); here('Explore again', lambda: section('Explore')() and find('Back') is None); key(); here('Home', section('Home')); ok('and the app is still open', front()); key(); ok('from Home the phone leaves the app', wait(lambda: not front(), 6)); start()
    tab('Library'); tap('Liked songs', wait=1.2); ok('a playlist opens', has('Back')); tab('Downloads'); tap('Settings', wait=1.2); key(); here('Downloads', section('Downloads')); key(); here('the playlist', lambda: has('Back', 'Liked songs')); key(); here('Library', lambda: section('Library')() and find('Back') is None); key(); here('Home', section('Home'))
    # Search: open something, come back to the same results, open something else.
    tap('Search music', wait=1.5); sh('input text eminem'); time.sleep(.5); sh('input keyevent 66'); ok('results', wait(lambda: find('More options for', part=True) is not None, 25), texts()[:20]); key() if keyboard() else None
    def lists(): return [n for n in nodes() if n.get('clickable') == 'true' and box(n)[1] > 420 and box(n)[3] < 2050 and any(re.match('(Artist|Album|Playlist|Single|EP) •|Artist$', m.get('text') or '') for m in n.iter('node'))]
    for _ in range(8):
        if len(lists()) > 1: break
        sh('input swipe 500 1500 500 900 300'); time.sleep(1.2)
    l = [box(n) for n in lists()][:2]; was = texts(); ok('results that open a page', len(l) == 2, was); shot('bk-3-results')
    for i, b in enumerate(l):
        sh(f'input tap {(b[0] + b[2]) // 3} {(b[1] + b[3]) // 2}'); ok(f'result {i + 1} opens', wait(lambda: has('Back'), 20), texts()[:20]); key(); here('the same results at the same height', lambda: 'eminem' in texts() and len(set(was) & set(texts())) > len(set(was)) * .7)
    shot('bk-4-same-results'); share('adele'); wait(lambda: find('More options for', part=True) is not None and 'adele' in texts(), 25); key(); here('the search before', lambda: 'eminem' in texts()); key(); here('Home', section('Home')); ok('the search box is empty again', find('Search music') is not None, texts()[:5])
    # The big player closes first. Killed by Android in the background, the app opens in the same section.
    tab('Downloads'); tap('Songs', wait=1); scroll('Test Tone 1'); tap('Test Tone 1', wait=1.5); wait(playing, 10); player(); ok('the big player opens', has('Repeat') or find('Repeat', part=True) is not None, texts()); key(); ok('back closes only the player', section('Downloads')() and playing(), texts()[:20]); sh('input keyevent 127')
    sh('input keyevent 3'); time.sleep(2); p = pid(); sh(f'am kill {PK}; kill -9 {p}'); time.sleep(1.5); start(); ok('after a restart back still works', front()); key(); time.sleep(.5); print('   after restart:', [t for t in ('Home', 'Explore', 'Library', 'Downloads') if section(t)()], front()); start()
if 'themes' in PARTS:
    # Every theme on the real screen, with a song on. The colour and the song stay.
    def ui_pref(k): return (re.findall(rf'name="{k}">([^<]*)<', sh(f'cat /data/data/{PK}/shared_prefs/ui.xml')) or [None])[0]
    tab('Settings'); scroll('Ocean'); tap('Ocean', wait=1); colour = ui_pref('accent'); ok('a colour is chosen', colour is not None, colour); share('https://youtu.be/dQw4w9WgXcQ'); wait(lambda: find('More options for', part=True) is not None, 25); n = box(find('More options for', part=True)); sh(f'input tap 400 {(n[1] + n[3]) // 2}'); ok('a song plays', wait(playing, 40), state())
    for name in ('Cinema', 'Dusk', 'Studio', 'Gallery', 'Quiet', 'Classic'):
        tab('Settings'); [sh('input swipe 500 700 500 1900 150') for _ in range(3)]; time.sleep(.6); tap(name, wait=1); ok(f'{name}: saved, the colour stays', ui_pref('style') == name and ui_pref('accent') == colour, (ui_pref('style'), ui_pref('accent'), colour)); shot(f'th-{name}-settings')
        for t, sign in (('Home', 'Listen again'), ('Explore', 'Explore'), ('Library', 'Liked songs')): tab(t); ok(f'{name}: {t}', wait(lambda: find(sign) is not None, 20), texts()[:15]); time.sleep(1); shot(f'th-{name}-{t}')
        tap('Equalizer', wait=1.2); ok(f'{name}: Equalizer', find('Flat') is not None); shot(f'th-{name}-eq'); player(); ok(f'{name}: the big player', find('Comments') is not None and find('Repeat', part=True) is not None, texts()); time.sleep(1); shot(f'th-{name}-player')
        sh('input keyevent 4'); time.sleep(1.2); ok(f'{name}: back closes the player, the song goes on', find('Flat') is not None and state()[0][0] == 'PLAYING', state())
    p = pid(); sh('cmd uimode night no'); time.sleep(1); ok('still the same app', pid() == p); tab('Settings'); [sh('input swipe 500 700 500 1900 150') for _ in range(3)]; scroll('YouTube red'); tap('YouTube red', wait=.8); ok('the colour changes, the theme stays', ui_pref('accent') != colour and ui_pref('style') == 'Classic'); sh('input keyevent 85')
if 'search' in PARTS:
    tab('Home'); tap('Search music', wait=1.5)
    ok('the keyboard opens', keyboard()); sh('input text rap'); ok('suggestions while typing', wait(lambda: len([t for t in texts() if t.startswith('rap')]) > 3, 10), texts()); shot('ph-typing')
    w, h = map(int, re.findall(r'(\d+)x(\d+)', sh('wm size'))[0]); sh(f'input tap {int(w * .93)} {int(h * .925)}'); time.sleep(1.5); shot('ph-search')
    ok("the keyboard's search key closes it and searches", not keyboard() and wait(lambda: find('More options for', part=True) is not None, 20), texts()[:20])
    seen = set()
    for _ in range(9): seen |= set(texts()); sh('input swipe 500 1700 500 600 300'); time.sleep(.6)
    for kind in ('Playlist', 'Podcast', 'Episode'): ok(f'a plain search also finds: {kind}', any(kind in t for t in seen), sorted(seen)[:60])
if 'dead' in PARTS:
    # Every open connection dies without a word, as after a change of network. The app must notice by itself.
    share('abba'); wait(lambda: find('More options for', part=True) is not None, 20); uid = re.search(r'(?:appId|userId)=(\d+)', sh(f'dumpsys package {PK}')).group(1); ports = set()
    for v in ('tcp', 'tcp6'):
        for l in sh(f'cat /proc/net/{v}').splitlines()[1:]:
            f = l.split()
            if f[7] == uid and f[3] == '01' and int(f[2].split(':')[1], 16) == 443: ports.add(int(f[1].split(':')[1], 16))
    rules = [f'{t} {{}} {c} -p tcp --{w} {p} -j DROP' for t in ('iptables', 'ip6tables') for c, w in (('OUTPUT', 'sport'), ('INPUT', 'dport')) for p in ports]
    sh('; '.join(r.format('-I') for r in rules)); print('   connections cut:', len(ports)); t = time.time()
    try: share('queen'); ok('a search over dead connections still works', wait(lambda: any('queen' in (t or '').lower() and t != 'queen' for t in texts()) and find('More options for', part=True) is not None, 60), texts()[:20]); print(f'   after {time.time() - t:.0f} s'); shot('ph-dead')
    finally: sh('; '.join(r.format('-D') for r in rules))
if 'podcast' in PARTS:
    share('rap'); wait(lambda: find('More options for', part=True) is not None, 20); row = box(find('All'))[1] + 40
    for _ in range(6):
        if find('Episodes') is not None: break
        sh(f'input swipe 900 {row} 200 {row} 300'); time.sleep(.7)
    tap('Episodes', wait=2); wait(lambda: find('More options for', part=True) is not None, 20); shot('ph-episodes')
    n = box(find('More options for', part=True)); sh(f'input tap 400 {(n[1] + n[3]) // 2}'); ok('a podcast episode plays', wait(playing, 40), state()); r, x = moves(); ok('and goes on', r, x); print('  ', state()[1])
if 'download' in PARTS:
    share('https://youtu.be/jNQXAC9IVRw'); wait(lambda: find('More options for Me at the zoo') is not None, 20); tap('More options for Me at the zoo', wait=1.2); there = find('Remove download') is not None; print('   already downloaded:', there); ok('downloads', there or tap('Download', last=True)); sh('input keyevent 4') if there else None; time.sleep(.8)
    key = 'yt:jNQXAC9IVRw'; ok('finishes', wait(lambda: db(f"SELECT state FROM download WHERE song='{key}'") == '1', 60), db('SELECT * FROM download')); tab('Downloads'); tap('Downloaded', wait=1); find('Me at the zoo') is not None or tap('Show songs of', part=True, wait=1); ok('is listed under Downloads', find('Me at the zoo') is not None, texts()); shot('ph-downloaded')
    net(False); time.sleep(2); tap('Me at the zoo', wait=.5); ok('plays without internet', wait(lambda: playing('zoo'), 15), state()); r, x = moves(); ok('and goes on', r, x); net(True); time.sleep(2)
if 'player' in PARTS:
    share('https://youtu.be/dQw4w9WgXcQ'); wait(lambda: find('More options for Rick Astley', part=True) is not None or find('More options for Never', part=True) is not None, 25); n = box(find('More options for', part=True)); sh(f'input tap 400 {(n[1] + n[3]) // 2}')
    ok('an online song plays', wait(playing, 40), state()); r, x = moves(); ok('and goes on', r, x); player(); shot('ph-player')
    ok('the numbers and the buttons', all(find(t) is not None for t in ('Comments', 'Share')) and find('views', part=True) is not None, texts()); shot('ph-actions'); row('Download') or shot('ph-row1')
    if find('Take out of Liked songs') is not None: tap('Take out of Liked songs', wait=1)
    tap('Put into Liked songs', wait=.8); ok('the heart, and the way to the playlists', find('Change') is not None, texts()); tap('Change', wait=1.5); ok('the lists', find('Save to') is not None and find('Liked songs') is not None, texts()); shot('ph-save'); tap('Done', wait=1); ok('liked', find('Unlike') is not None, texts()); tap('Take out of Liked songs', wait=1)
    tap('Comments', wait=5); ok('comments open', find('Likes') is not None, texts()); shot('ph-comments'); sh('input keyevent 4'); time.sleep(1); row('Live chat'); ok('the row ends with the live chat', find('Live chat') is not None and find('Start radio') is not None, texts()); shot('ph-row2')
    tap('Lyrics', last=True, wait=1); ok('lyrics', wait(lambda: any(find(t, part=True) is not None for t in ('strangers to love', 'run around and desert you')), 25), texts()); shot('ph-lyrics')
    tap('Video', last=True, wait=1); wait(playing, 40); time.sleep(6); r, x = moves(); ok('video plays', r, x); shot('ph-video'); tap('Video', last=True, wait=1); ok('back to sound only', wait(playing, 30), state())
    sh('input keyevent 4'); time.sleep(1); ok('similar songs follow by themselves', wait(lambda: len(sh(f'cat /data/data/{PK}/shared_prefs/queue.xml').split('yt:')) > 8, 40), sh(f'cat /data/data/{PK}/shared_prefs/queue.xml')[:300])
if 'sound' in PARTS:
    tab('Downloads'); tap('Songs', wait=1); scroll('Test Tone 1'); tap('Test Tone 1', wait=2); ok('local music plays', wait(lambda: playing('Test Tone'), 10), state())
    tap('Equalizer', wait=1.5); tap('Flat', wait=.6); scroll('Beats'); n = box(find('Beats')); y = n[3] + 60; sh(f'input tap 980 {y}'); time.sleep(.6); t = texts(); i = t.index('Beats'); ok('the Beats slider works', t[i + 1] not in ('0%', None) and t[i + 1].endswith('%'), t[:30]); shot('ph-eq'); scroll('Even volume')
    ok('the sound goes on while changing it', playing('Test Tone'), state()); [sh('input swipe 500 700 500 1700 200') for _ in range(3)]; tap('Flat', wait=.5)
if 'survive' in PARTS:
    tab('Downloads'); tap('Songs', wait=1); scroll('Test Tone 1'); tap('Test Tone 1', wait=1); wait(lambda: playing('Test Tone 1'), 10); player(); tap('Shuffle', last=True, wait=.5); tap('Repeat', part=True, last=True, wait=.5); sh('input keyevent 4'); time.sleep(9)
    was = state(); sh(f'kill -9 {pid()}'); time.sleep(1.5); start(); time.sleep(1.5); tap('Play', last=True, wait=1.5); s = state(); ok('after a sudden kill: same song, same place', playing('Test Tone 1') and s[0][1] >= 4000, (was, s)); q = sh(f'cat /data/data/{PK}/shared_prefs/queue.xml'); ok('shuffle and repeat are remembered', 'name="shuffle" value="true"' in q and 'name="repeat" value="0"' not in q, q[-300:])
    player(); tap('Shuffle', last=True, wait=.5); [tap('Repeat', part=True, last=True, wait=.4) for _ in range(2)]; sh('input keyevent 4')
    p = pid(); tab('Library')
    for i in (1, 0, 3, 0): sh(f'settings put system user_rotation {i}'); time.sleep(1)
    ok('turning the phone: same app, still playing, same page', pid() == p and state()[0][0] == 'PLAYING' and find('New playlist') is not None, texts())
    # Leaving the app keeps the music on; the notification controls it.
    sh('input keyevent 3'); time.sleep(3); ok('music goes on in the background', state()[0][0] == 'PLAYING'); sh('cmd statusbar expand-notifications'); time.sleep(1.5); shot('ph-notification'); sh('cmd statusbar collapse'); start(); sh('input keyevent 127'); time.sleep(1)
    # Little memory: Android asks every app to let go of what it can.
    for level in ('RUNNING_CRITICAL', 'COMPLETE'): sh(f'am send-trim-memory {PK} {level} 2>&1')
    ok('alive after a low memory warning', pid() == p)
if 'random' in PARTS:
    for seed in (11, 22, 33):
        out = sh(f'monkey -p {PK} -s {seed} --throttle 15 --pct-syskeys 0 --pct-appswitch 3 --pct-anyevent 0 2500 2>&1', 200); done = 'Events injected: 2500' in out and 'CRASH' not in out and 'NOT RESPONDING' not in out; ok(f'2500 random touches, round {seed}', done, out[-600:]); sh('settings put system user_rotation 0'); start()
c = crashes(); ok('no crash', PK not in c, c[:2500]); ok('never froze', f'ANR in {PK}' not in sh('logcat -d')); print('failures', ui.bad)
