#!/usr/bin/env python3
"""The title bar Sonora draws itself, with KDE's real window manager on a hidden display.
Usage: tests/hidden.sh python3 tests/bar.py <folder for its library> <command that starts Sonora...>"""
import os, subprocess, sys, time, re
HOME, CMD = sys.argv[1], sys.argv[2:]; bad = 0
def x(*a): return subprocess.run(['xdotool', *map(str, a)], capture_output=True, text=True).stdout
def ok(what, yes, more=''):
    global bad; bad += not yes; print(('ok   ' if yes else 'FAIL ') + what, '' if yes else more, flush=True)
env = dict(os.environ, SONORA_HOME=HOME, SONORA_BIND='127.0.0.1', SONORA_ADDRESS='127.0.0.1', XDG_CONFIG_HOME=HOME + '/config'); os.makedirs(HOME + '/config', exist_ok=True)
kwin = subprocess.Popen(['kwin_x11'], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL); time.sleep(3)
app = subprocess.Popen(CMD, env=env)
def find():
    for i in x('search', '--onlyvisible', '--name', '.').split():
        if 'sonora' in subprocess.run(['xprop', '-id', i, 'WM_CLASS'], capture_output=True, text=True).stdout.lower() and geo(i)[2] > 300: return i
def geo(i): return [int(v) for v in re.findall(r'=(-?\d+)', x('getwindowgeometry', '--shell', i))[1:5]]
def prop(p): return subprocess.run(['xprop', '-id', w, p], capture_output=True, text=True).stdout
w = None
for _ in range(60):
    w = find()
    if w: break
    time.sleep(.5)
time.sleep(4)
def drag(a, b, c, d):
    x('mousemove', a, b); time.sleep(.3); x('mousedown', 1); time.sleep(.15)
    for k in range(1, 13): x('mousemove', a + (c - a) * k // 12, b + (d - b) * k // 12); time.sleep(.03)
    time.sleep(.2); x('mouseup', 1); time.sleep(.6)
def click(a, b, n=1): x('mousemove', a, b); time.sleep(.3); x('click', '--repeat', n, '--delay', 90, 1); time.sleep(1)
full = lambda: 'MAXIMIZED_VERT' in prop('_NET_WM_STATE')
a = geo(w); ok('KDE adds no title bar', '0, 0, 0, 0' in prop('_NET_FRAME_EXTENTS') or 'not found' in prop('_NET_FRAME_EXTENTS'), prop('_NET_FRAME_EXTENTS'))
x('windowmove', w, 40, 20); x('windowsize', w, 1000, 700); time.sleep(1); a = geo(w)
drag(a[0] + 400, a[1] + 17, a[0] + 460, a[1] + 57); b = geo(w); ok('dragging moves it', abs(b[0] - a[0] - 60) < 9 and abs(b[1] - a[1] - 40) < 9 and b[2:] == a[2:], (a, b))
drag(b[0] + 400, b[1] + 17, b[0] + 380, b[1] + 7); c = geo(w); ok('and once more', c != b and c[2:] == b[2:], (b, c))
drag(c[0] + c[2] - 2, c[1] + 300, c[0] + c[2] - 82, c[1] + 300); d = geo(w); ok('the right edge', abs(d[2] - c[2] + 80) < 9 and d[0] == c[0], (c, d))
drag(d[0] + 1, d[1] + 300, d[0] + 61, d[1] + 300); e = geo(w); ok('the left edge', abs(e[2] - d[2] + 60) < 9 and abs(e[0] - d[0] - 60) < 9, (d, e))
drag(e[0] + 300, e[1] + 1, e[0] + 300, e[1] + 31); f = geo(w); ok('the upper edge', abs(f[3] - e[3] + 30) < 9, (e, f))
drag(f[0] + f[2] - 2, f[1] + f[3] - 2, f[0] + f[2] - 42, f[1] + f[3] - 32); g = geo(w); ok('a corner', abs(g[2] - f[2] + 40) < 9 and abs(g[3] - f[3] + 30) < 9, (f, g))
click(g[0] + 300, g[1] + 17, 2); ok('two clicks fill the screen', full(), prop('_NET_WM_STATE')); h = geo(w)
click(h[0] + h[2] - 69, h[1] + 17); ok('the middle button brings it back', not full()); i = geo(w)
click(i[0] + i[2] - 69, i[1] + 17); ok('and fills the screen', full()); h = geo(w); drag(h[0] + 300, h[1] + 17, h[0] + 330, h[1] + 160); ok('pulling it down brings it back', not full()); i = geo(w)
x('mousemove', i[0] + i[2] - 23, i[1] + 17); time.sleep(.6); subprocess.run(['import', '-window', 'root', HOME + '/bar.png'])
click(i[0] + 300, i[1] + 300); ok('the page still hears clicks', app.poll() is None); i = geo(w)
click(i[0] + i[2] - 115, i[1] + 17); ok('smallest', 'HIDDEN' in prop('_NET_WM_STATE') or 'Iconic' in prop('WM_STATE'), prop('_NET_WM_STATE')); x('windowactivate', w); time.sleep(1); i = geo(w)
drag(i[0] + i[2] - 23, i[1] + 17, i[0] + i[2] - 23, i[1] + 200); ok('letting go elsewhere closes nothing', app.poll() is None)
click(i[0] + i[2] - 23, i[1] + 17); time.sleep(4); ok('X closes it, without a tray', app.poll() is not None or not find())
if app.poll() is None: app.terminate()
kwin.terminate(); print('failures', bad)
