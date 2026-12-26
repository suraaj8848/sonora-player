#!/usr/bin/env python3
"""The shape of the mouse pointer at the edge of a panel, with KDE's real window manager on a hidden display.
Usage: tests/hidden.sh python3 tests/cursor.py <folder for its library> <command that starts Sonora...>"""
import ctypes as C, os, re, subprocess, sys, time, zlib
HOME, CMD = sys.argv[1], sys.argv[2:]; bad = 0
class Image(C.Structure): _fields_ = [('x', C.c_short), ('y', C.c_short), ('w', C.c_ushort), ('h', C.c_ushort), ('xhot', C.c_ushort), ('yhot', C.c_ushort), ('serial', C.c_ulong), ('pixels', C.POINTER(C.c_ulong)), ('atom', C.c_ulong), ('name', C.c_char_p)]
X = C.CDLL('libX11.so.6'); F = C.CDLL('libXfixes.so.3'); X.XOpenDisplay.restype = C.c_void_p; F.XFixesGetCursorImage.restype = C.POINTER(Image); F.XFixesGetCursorImage.argtypes = [C.c_void_p]; X.XFree.argtypes = [C.c_void_p]
d = X.XOpenDisplay(None); F.XFixesQueryExtension(C.c_void_p(d), C.byref(C.c_int()), C.byref(C.c_int()))
def shape():
    p = F.XFixesGetCursorImage(d); i = p.contents; s = (i.w, i.h, zlib.crc32(b''.join(i.pixels[k].to_bytes(8, 'little') for k in range(i.w * i.h)))); X.XFree(p); return s
def x(*a): return subprocess.run(['xdotool', *map(str, a)], capture_output=True, text=True).stdout
def geo(i): return [int(v) for v in re.findall(r'=(-?\d+)', x('getwindowgeometry', '--shell', i))[1:5]]
def ok(what, yes):
    global bad; bad += not yes; print(('ok   ' if yes else 'FAIL ') + what, flush=True)
os.makedirs(HOME + '/config', exist_ok=True); os.makedirs(HOME + '/data', exist_ok=True)
try: os.remove(HOME + '/data/ui.json')
except FileNotFoundError: pass
env = dict(os.environ, SONORA_HOME=HOME, SONORA_BIND='127.0.0.1', SONORA_ADDRESS='127.0.0.1', XDG_CONFIG_HOME=HOME + '/config')
kwin = subprocess.Popen(['kwin_x11'], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL); time.sleep(3)
app = subprocess.Popen(CMD, env=env); w = None
for _ in range(80):
    w = next((i for i in x('search', '--onlyvisible', '--name', '.').split() if 'sonora' in subprocess.run(['xprop', '-id', i, 'WM_CLASS'], capture_output=True, text=True).stdout.lower() and geo(i)[2] > 300), None)
    if w: break
    time.sleep(.5)
time.sleep(5); x('windowmove', w, 30, 20); x('windowsize', w, 1180, 760); time.sleep(1.5)
L, T, W, H = geo(w)
def to(a, b, pause=.12): x('mousemove', L + a, T + b); time.sleep(pause)
def glide(a, b, c, e, n=12, pause=.012):
    for k in range(n + 1): x('mousemove', L + a + (c - a) * k // n, T + b + (e - b) * k // n); time.sleep(pause)
    time.sleep(.15)
def settle(): time.sleep(.25); return shape()
to(700, 400, .5); ARROW = settle()
# Before the mouse has been at the edge of the window. The sidebar begins at its normal width.
E = next((a for a in range(222, 244, 2) if (to(a, 400, .05), settle())[1] != ARROW), None)
SIDE = shape(); E = (E or 228) + 4; print('arrow', ARROW, 'sideways', SIDE, 'edge at', E)
def at(what, want=None): s = settle(); ok(what, s == (want or SIDE)); return s
ok('the edge has a shape', SIDE != ARROW); to(700, 400); at('arrow on the page', ARROW)
for i in range(3): glide(700, 400, E, 400); at(f'slowly from the page {i}'); to(700, 400); to(E, 400); at(f'in one jump {i}'); glide(E, 400, 100, 400); at(f'arrow or hand in the sidebar {i}', settle())
to(700, 400); to(E, H - 2, .3); glide(E, H - 2, E, 500); at('from the lower edge of the window up along it')
to(E, 15, .3); glide(E, 15, E, 300); at('from the title bar down along it')
to(E, 1, .3); glide(E, 1, E, 300); at('from the upper edge of the window down along it')
to(W - 2, 400, .3); to(E, 400); at('in one jump from the right edge of the window')
to(1, 400, .3); to(E, 400); at('in one jump from the left edge of the window')
x('mousemove', 1270, 830); time.sleep(.3); to(E, 400); at('from outside the window')
to(E, 400); x('mousedown', 1); time.sleep(.1); held = []
for a in list(range(E, E + 120, 6)) + list(range(E + 120, E - 10, -9)): to(a, 400, .03); held.append(shape() == SIDE)
ok(f'stays while pulling ({held.count(False)} of {len(held)} wrong)', all(held)); time.sleep(.3)
held = []
for a in list(range(E, 700, 20)): to(a, 400, .03); held.append(shape() == SIDE)
time.sleep(.3); held.append(shape() == SIDE); ok(f'stays when the hand goes further than the panel ({held.count(False)} of {len(held)} wrong)', all(held))
for a in range(700, E, -20): to(a, 400, .02)
to(E, 400, .3); x('mouseup', 1); at('after letting go')
to(700, 400, .3); at('arrow again on the page', ARROW)
to(E, 400); x('mousedown', 1); glide(E, 400, 650, 400); x('mouseup', 1); at('arrow after letting go far away', ARROW)
app.terminate(); kwin.terminate(); print('failures', bad)
