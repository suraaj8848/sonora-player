#!/usr/bin/env python3
"""The magnifying glass and the size slider with real touch signals on the test phone (emulator, adb root)."""
import struct, sys, math
from phoneui import *; import phoneui as ui
W, H = map(int, re.findall(r'(\d+)x(\d+)', sh('wm size'))[-1]); DEV = '/dev/input/event2'
def ev(t, c, v): return struct.pack('<qqHHi', 0, 0, t, c, v)
class Hand:
    """Collects touches as raw signals and plays them on the phone at 100 a second, as a real screen does."""
    def __init__(s): s.steps = []; s.id = 100; s.down = {}
    def frame(s, pts):
        b = b''
        for k in list(s.down):
            if k not in pts: b += ev(3, 0x2f, k) + ev(3, 0x39, -1); del s.down[k]
        for k, (x, y) in pts.items():
            b += ev(3, 0x2f, k)
            if k not in s.down: s.id += 1; b += ev(3, 0x39, s.id); s.down[k] = 1
            b += ev(3, 0x35, int(x * 32767 / W)) + ev(3, 0x36, int(y * 32767 / H)) + ev(3, 0x3a, 600)
        s.steps.append(b + ev(0, 0, 0)); return s
    def pinch(s, cx, cy, a, b, n=30, dx=0, dy=0, hold=3):
        for i in range(n + 1 + hold):
            t = min(1, i / n); r = a + (b - a) * t; s.frame({0: (cx - r * .6 + dx * t, cy - r * .8 + dy * t), 1: (cx + r * .6 + dx * t, cy + r * .8 + dy * t)})
        return s.frame({})
    def swipe(s, x, y, x2, y2, n=12, hold=0):
        for i in range(n + 1 + hold): t = min(1, i / n); s.frame({0: (x + (x2 - x) * t, y + (y2 - y) * t)})
        return s.frame({})
    def play(s, wait=.9):
        # One file for each moment; the phone itself keeps the time.
        import tarfile, io; f = io.BytesIO(); t = tarfile.open(fileobj=f, mode='w')
        for i, b in enumerate(s.steps): n = tarfile.TarInfo(f'{i:04d}'); n.size = len(b); t.addfile(n, io.BytesIO(b))
        t.close(); subprocess.run(ADB + ['shell', 'rm -rf /data/local/tmp/t; mkdir -p /data/local/tmp/t; tar -xf - -C /data/local/tmp/t'], input=f.getvalue(), check=True)
        sh(f'cd /data/local/tmp/t; exec 3>{DEV}; for f in *; do cat $f >&3; usleep 7000; done'); time.sleep(wait)
def box(t, **k): n = find(t, **k); return None if n is None else list(map(int, re.findall(r'\d+', n.get('bounds'))))
def height(t): b = box(t, last=True); return b and b[3] - b[1]
def frames(f):
    sh(f'dumpsys gfxinfo {PK} reset'); f(); g = sh(f'dumpsys gfxinfo {PK}'); return {k: int(re.search(k + r': (\d+)', g)[1]) for k in ('Total frames rendered', '50th percentile', '90th percentile')} | {'janky': re.search(r'Janky frames: (.*)', g)[1]}
if __name__ == '__main__':
    P = sys.argv[1:] or ['lens', 'size', 'wild']
    sh(f'settings put system user_rotation 0; logcat -c; am force-stop {PK}'); sh(f'am start -n {PK}/.MainActivity'); time.sleep(4)
    if 'lens' in P:
        tap('Settings', wait=1.2); scroll('Colour'); scroll('Sleep timer', 2) if box('Colour')[1] > 1700 else 0; h = height('Colour'); b = box('Colour'); at = (b[0] + 60, (b[1] + b[3]) // 2)
        print('  ', 'pinching', frames(lambda: Hand().pinch(*at, 120, 300, 40).play())); g = height('Colour'); ok('two fingers enlarge', g and 2 < g / h < 2.6, (h, g)); n = box('Colour'); ok('the place under them stays', n and n[0] <= at[0] <= n[2] and n[1] <= at[1] <= n[3], (at, n)); shot('lens-1')
        y = box('Colour')[1]; Hand().swipe(500, 1300, 500, 1000, 30, 30).play(); n = box('Colour'); ok('one finger moves the view', n and 265 < y - n[1] < 300, (y, n))
        x = box('Colour')[0]; Hand().swipe(640, 1300, 600, 1300, 20, 30).swipe(500, 1000, 500, 1080, 20, 30).play(); n = box('Colour'); ok('and to the side', n and n != box('Violet'), (x, n)); shot('lens-2')
        a = texts(); print('  ', 'quick swipes', frames(lambda: [Hand().swipe(500, 800, 500, 150, 8).play(.6) for _ in range(9)])); c = texts(); ok('at its edge the page scrolls on', any(t in c for t in ('Sleep timer', 'Crossfade', 'Speed', 'Sync with your PC', 'Updates')), c[:20]); shot('lens-3')
        Hand().pinch(540, 1200, 320, 90, 30).play(1.2); [sh('input swipe 500 700 500 1900 150') for _ in range(5)]; time.sleep(1); scroll('Colour'); ok('two fingers together: normal size', height('Colour') == h, (h, height('Colour')))
        tap('Home', last=True, wait=2); print('  ', 'the same on Home', frames(lambda: Hand().pinch(540, 1100, 120, 380, 40).pinch(540, 1100, 380, 100, 40).play())); ok('no list moved under two fingers', find('Home', last=True) is not None)
    if 'size' in P:
        def bar():
            """The slider itself, away from the player at the lower edge."""
            scroll('Size of the app')
            for _ in range(4):
                b = next((list(map(int, re.findall(r'\d+', n.get('bounds')))) for n in nodes() if 'SeekBar' in (n.get('class') or '')), None)
                if b and b[3] < H * .7: return b
                sh('input swipe 500 1300 500 900 400'); time.sleep(.8)
        def top(): [sh('input swipe 500 900 500 1900 120') for _ in range(4)]; time.sleep(.8); scroll('Size of the app')
        def now(): m = re.search(r'zoom">(\d+)', sh(f'grep zoom /data/data/{PK}/shared_prefs/ui.xml')); return int(m[1]) if m else 100
        def drag(to): b = bar(); l = box('Size of the app')[0]; r = box(f'{now()}%')[2]; k = (r - l) * .047; at = lambda q: l + k + (r - l - 2 * k) * (q - 75) / 75; Hand().swipe(at(now()), (b[1] + b[3]) // 2, at(to) + (90 if to == 150 else -90 if to == 75 else 0), (b[1] + b[3]) // 2, 30, 25).play(2.2); top()
        tap('Settings', wait=1.2); drag(100); h = height('Size of the app'); p = sh(f'pidof {PK}'); ok('normal', now() == 100, now())
        for to in (150, 75, 125): drag(to); g = height('Size of the app'); shot(f'size-{to}'); ok(f'{to} %', abs(now() - to) <= 5 and g and abs(g / h - now() / 100) < .06, (now(), h, g))
        ok('same page, same app', p == sh(f'pidof {PK}')); tap('Library', last=True, wait=1); scroll('New playlist'); tap('New playlist', wait=1.5); ok('dialogs too', abs((height('Cancel') or 0) / now() * 100 - 53) < 4, height('Cancel'))
        for _ in range(2):
            if find('Cancel') is not None: sh('input keyevent 4'); time.sleep(1)
        sh(f'am force-stop {PK}; am start -n {PK}/.MainActivity'); time.sleep(4); tap('Settings', wait=1.5); scroll('Size of the app'); ok('remembered', f'{now()}%' in texts() and now() > 115, texts()); drag(100); ok('back to normal', now() == 100 and height('Size of the app') == h, (now(), h))
    if 'wild' in P:
        import random; r = random.Random(5); p = sh(f'pidof {PK}'); q = lambda: (r.uniform(60, W - 60), r.uniform(200, H - 260))
        def mess():
            for _ in range(6):
                h = Hand()
                for _ in range(8):
                    if r.random() < .6: h.pinch(*q(), r.uniform(60, 400), r.uniform(60, 400), r.randint(2, 15), r.uniform(-200, 200), r.uniform(-200, 200), 0)
                    else: h.swipe(*q(), *q(), r.randint(2, 10))
                    if r.random() < .4: h.frame({k: q() for k in range(4)}).frame({k: q() for k in range(3)}).frame({2: q()}).frame({})
                h.play(.1)
        print('  ', 'wild fingers', frames(mess)); ok('same app', p == sh(f'pidof {PK}'), (p, sh(f'pidof {PK}'))); sh(f'am start -n {PK}/.MainActivity'); time.sleep(1.5); Hand().pinch(540, 1200, 420, 60, 20).play(1); Hand().pinch(540, 1200, 420, 60, 20).play(1); ok('still answers', len(texts()) > 4, texts()); shot('wild')
    c = crashes(); ok('no crash', PK not in c, c[:1500]); ok('never froze', f'ANR in {PK}' not in sh('logcat -d')); print('failures', ui.bad)
