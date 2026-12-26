#!/usr/bin/env python3
"""The icon beside the clock, with the real app and a stand-in for the desktop's panel.
PART=1 looks at the icon, its menu and the window, PART=2 at quitting and the switch; without PART both.
Usage: tests/hidden.sh python3 tests/tray.py <folder for its library> <command that starts Sonora...>"""
import json, os, shutil, signal, subprocess, sys, time
import dbus, dbus.service
from dbus.mainloop.glib import DBusGMainLoop
from gi.repository import GLib
HOME, CMD = sys.argv[1], sys.argv[2:]
W = 'org.kde.StatusNotifierWatcher'; MENU = 'com.canonical.dbusmenu'; ITEM = 'org.kde.StatusNotifierItem'; bad = 0
DBusGMainLoop(set_as_default=True); bus = dbus.SessionBus(); ctx = GLib.MainContext.default()
def ok(what, yes, more=''):
    global bad; bad += not yes; print(('ok   ' if yes else 'FAIL ') + what, '' if yes else more, flush=True)
def until(f, s=15):
    end = time.time() + s
    while time.time() < end:
        while ctx.iteration(False): pass
        try:
            r = f()
            if r: return r
        except dbus.DBusException: pass
        time.sleep(.1)
    return None
class Panel(dbus.service.Object):
    def __init__(s): s.items = []; s.name = dbus.service.BusName(W, bus, replace_existing=True, allow_replacement=True, do_not_queue=True); super().__init__(bus, '/StatusNotifierWatcher')
    @dbus.service.method(W, in_signature='s')
    def RegisterStatusNotifierItem(s, n): s.items.append(str(n))
    @dbus.service.method(dbus.PROPERTIES_IFACE, in_signature='ss', out_signature='v')
    def Get(s, i, p): return dbus.Boolean(True)
    def away(s): s.remove_from_connection(); s.name = None; bus.release_name(W)
def out(*c): return subprocess.run(c, capture_output=True, text=True).stdout
def window(): return [w for w in out('xdotool', 'search', '--onlyvisible', '--name', '(Sonora|Tone . .*)$').split() if int(out('xdotool', 'getwindowgeometry', '--shell', w).split('WIDTH=')[1].split()[0]) > 300]
def close():
    """Presses the X: the same request that a window manager sends."""
    from ctypes import CDLL, Structure, Union, byref, c_int, c_long, c_ulong, c_void_p, c_char_p
    class Msg(Structure): _fields_ = [('type', c_int), ('serial', c_ulong), ('send', c_int), ('display', c_void_p), ('window', c_ulong), ('kind', c_ulong), ('format', c_int), ('l', c_long * 5)]
    class Ev(Union): _fields_ = [('m', Msg), ('pad', c_long * 24)]
    x = CDLL('libX11.so.6'); x.XOpenDisplay.restype = c_void_p; x.XInternAtom.restype = c_ulong; x.XInternAtom.argtypes = [c_void_p, c_char_p, c_int]
    x.XSendEvent.argtypes = [c_void_p, c_ulong, c_int, c_long, c_void_p]; x.XCloseDisplay.argtypes = [c_void_p]
    d = x.XOpenDisplay(None); w = int(window()[0]); e = Ev()
    e.m.type = 33; e.m.window = w; e.m.kind = x.XInternAtom(d, b'WM_PROTOCOLS', 0); e.m.format = 32; e.m.l[0] = x.XInternAtom(d, b'WM_DELETE_WINDOW', 0)
    x.XSendEvent(d, w, 0, 0, byref(e)); x.XCloseDisplay(d)
def start(): return subprocess.Popen(CMD, env=dict(os.environ, SONORA_HOME=HOME, SONORA_BIND='127.0.0.1', SONORA_ADDRESS='127.0.0.1'), stdout=subprocess.DEVNULL, stderr=open(HOME + '/err.log', 'a'))
def get(p): return dbus.Interface(bus.get_object(panel.items[-1], '/StatusNotifierItem'), dbus.PROPERTIES_IFACE).Get(ITEM, p)
def menu(): return dbus.Interface(bus.get_object(panel.items[-1], '/MenuBar'), MENU)
def entries(): return {int(c[0]): dict(c[1]) for c in menu().GetLayout(0, -1, [])[1][2]}
def click(n): menu().Event(n, 'clicked', dbus.String('', variant_level=1), dbus.UInt32(0))
def status(): return str(dbus.Interface(bus.get_object('org.mpris.MediaPlayer2.sonora', '/org/mpris/MediaPlayer2'), dbus.PROPERTIES_IFACE).Get('org.mpris.MediaPlayer2.Player', 'PlaybackStatus'))
def setting(k, v): f = HOME + '/data/ui.json'; o = json.load(open(f)) if os.path.exists(f) else {}; o[k] = v; json.dump(o, open(f, 'w'))

shutil.rmtree(HOME, ignore_errors=True); os.makedirs(HOME + '/Music')
for i, hz in ((1, 300), (2, 500)): subprocess.run(['ffmpeg', '-v', 'error', '-f', 'lavfi', '-i', f'sine={hz}:d=60', '-metadata', f'title=Tone {i}', f'{HOME}/Music/{i}.flac'])
part = os.environ.get('PART'); panel = Panel()
if part != '2':
    p = start()
    ok('opens as a normal window', until(window, 40)); ok('the taskbar knows it as Sonora', 'app-sonora-player-MainKt' in out('xprop', '-id', window()[0], 'WM_CLASS')); ok('and has an icon as well', until(lambda: panel.items)); time.sleep(2)
    pic = get('IconPixmap'); ok('the icon has pictures in several sizes', len(pic) >= 4 and all(len(x[2]) == x[0] * x[1] * 4 for x in pic), [(int(x[0]), len(x[2])) for x in pic])
    e = entries(); ok('the menu has play, next, open and quit', [str(x.get('label', '-')) for x in e.values()] == ['Play', 'Next', '-', 'Open Sonora', 'Quit'], e); ok('without a song play is grey', not e[1]['enabled'])
    x = window()[0]; subprocess.run(['xdotool', 'mousemove', '--window', x, '110', '254', 'click', '1']); time.sleep(3); out('gm', 'import', '-window', 'root', f'{HOME}/tray-1.png')
    subprocess.run(['xdotool', 'mousemove', '--window', x, *os.environ.get('SONG', '500 399').split(), 'click', '1'])
    ok('a song plays', until(lambda: status() == 'Playing', 10)); out('gm', 'import', '-window', 'root', f'{HOME}/tray-2.png')
    ok('the icon tells its name', until(lambda: 'Tone' in str(get('ToolTip')[3])), get('ToolTip')); ok('the menu offers a pause', until(lambda: entries()[1]['label'] == 'Pause'))
    click(1); ok('pause from the menu', until(lambda: status() == 'Paused')); ok('the menu offers play', until(lambda: entries()[1]['label'] == 'Play')); click(1); ok('play from the menu', until(lambda: status() == 'Playing'))
    t = str(get('ToolTip')[3]); click(2); ok('next from the menu', until(lambda: str(get('ToolTip')[3]) != t and status() == 'Playing'))
    time.sleep(4); ok('the window never leaves by itself', window())
    close(); ok('the X hides the window', until(lambda: not window())); time.sleep(3); ok('and the music plays on', p.poll() is None and status() == 'Playing')
    q = start(); ok('opened again from the app menu: the normal window is back', until(window)); ok('it is the same Sonora', until(lambda: q.poll() is not None) and p.poll() is None and status() == 'Playing'); time.sleep(6); ok('and it stays open', window()); out('gm', 'import', '-window', 'root', f'{HOME}/tray-3.png')
    close(); until(lambda: not window()); dbus.Interface(bus.get_object(panel.items[-1], '/StatusNotifierItem'), ITEM).Activate(0, 0); ok('a click on the icon opens the window', until(window))
    close(); until(lambda: not window()); click(4); ok('Open Sonora opens the window', until(window))
    n = len(panel.items); panel.away(); time.sleep(1); panel = Panel(); ok('after a restart of the panel the icon comes back', until(lambda: panel.items))
    time.sleep(1); click(5); ok('Quit really quits', until(lambda: p.poll() is not None), p.poll()); ok('and the icon is gone', until(lambda: not bus.name_has_owner(panel.items[-1])))
if part != '1':
    panel.items.clear()
    p = start(); until(window, 40); until(lambda: panel.items); close(); until(lambda: not window()); subprocess.run(CMD + ['--quit'], env=dict(os.environ, SONORA_HOME=HOME), timeout=20); ok('a new version can close the hidden app', until(lambda: p.poll() is not None))
    for i in range(6):
        p = start(); until(window, 40); close(); until(lambda: not window()); time.sleep(.3 * i); (p.send_signal(signal.SIGTERM) if i % 2 else subprocess.run(CMD + ['--quit'], env=dict(os.environ, SONORA_HOME=HOME), timeout=20)); ok(f'quitting while hidden, {i + 1}', until(lambda: p.poll() is not None, 8))
        if p.poll() is None: p.kill(); p.wait()
    setting('tray', 'false'); n = len(panel.items); p = start(); until(window, 40); time.sleep(3); ok('switched off: no icon', len(panel.items) == n); close(); ok('switched off: the X quits', until(lambda: p.poll() is not None))
    setting('tray', 'true'); panel.away(); time.sleep(1); p = start(); until(window, 40); time.sleep(3); close(); ok('a desktop without a tray: the X quits', until(lambda: p.poll() is not None))
if p.poll() is None: p.kill()
print('failures', bad); sys.exit(bad > 0)
