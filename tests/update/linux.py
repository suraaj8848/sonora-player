#!/usr/bin/env python3
"""The version before with a full library, then this one, then the next version with the button inside the app.
Usage, inside a display, a session bus and a sound server: linux.py <old.deb> <new.deb> <next version> <address with good/ and damaged/> <folder for pictures>"""
import os, shutil, subprocess, sys, time
OLD, NEW, NEXT, FEED, OUT = sys.argv[1:]; HOME = '/tmp/update-home'; HERE = os.path.dirname(os.path.abspath(__file__)); bad = 0; os.makedirs(OUT, exist_ok=True)
def ok(what, yes, more=''):
    global bad; bad += not yes; print(('ok   ' if yes else 'FAIL ') + what, more, flush=True)
def out(*c): return subprocess.run([str(x) for x in c], capture_output=True, text=True).stdout.strip()
def until(f, s=30):
    end = time.time() + s
    while time.time() < end:
        r = f()
        if r: return r
        time.sleep(.2)
    return False
def window():
    for i in out('xdotool', 'search', '--onlyvisible', '--name', '(Sonora|Tone . .*)$').split():
        g = out('xdotool', 'getwindowgeometry', '--shell', i)
        if 'WIDTH=' in g and int(g.split('WIDTH=')[1].split()[0]) > 300: return i
def pid(): return out('pgrep', '-f', '^/opt/sonora/bin/sonora')
def version(): return out('dpkg-query', '-W', '-f', '${Version}', 'sonora')
def shot(n): subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'x11grab', '-video_size', '1280x840', '-i', os.environ['DISPLAY'], '-frames:v', '1', f'{OUT}/{n}.png'])
def start(feed=None):
    e = dict(os.environ, SONORA_HOME=HOME, SONORA_BIND='127.0.0.1', SONORA_ADDRESS='127.0.0.1'); e.update({'SONORA_FEED': f'{FEED}/{feed}/latest'} if feed else {'SONORA_FEED': 'http://127.0.0.1:1/none'})
    # Not a child of this test in the end: the update must go on when the app is gone.
    subprocess.Popen(['/opt/sonora/bin/sonora'], env=e, stdout=subprocess.DEVNULL, stderr=open(HOME + '/err.log', 'a'), start_new_session=True); r = until(window, 60); time.sleep(4); return r
def stop(): subprocess.run(['/opt/sonora/bin/sonora', '--quit'], env=dict(os.environ, SONORA_HOME=HOME)); ok('quits', until(lambda: not pid(), 20))
def lib(what): r = subprocess.run([sys.executable, HERE + '/library.py', what, HOME], capture_output=True, text=True); return r.returncode == 0, r.stdout + r.stderr[-600:]
def forget():
    p = HOME + '/data/engine.json'
    if os.path.exists(p): os.remove(p)
def place():
    w = window(); subprocess.run(['xdotool', 'windowmove', w, '20', '20', 'windowsize', w, '1180', '760', 'windowfocus', w]); time.sleep(2); g = dict(l.split('=') for l in out('xdotool', 'getwindowgeometry', '--shell', w).split('\n') if '=' in l); return [int(g[k]) for k in ('X', 'Y', 'WIDTH', 'HEIGHT')]
def press():
    """The button "Update" in the row at the very bottom, left of the cross."""
    L, T, W, H = place(); subprocess.run(['xdotool', 'mousemove', str(L + W - 92), str(T + H - 25), 'click', '1'])
shutil.rmtree(HOME, ignore_errors=True); os.makedirs(HOME + '/Music')
apt = lambda f: subprocess.run(['sudo', 'apt-get', 'install', '-yq', '--allow-downgrades', os.path.abspath(f)], capture_output=True, text=True)
r = apt(OLD); ok('the old version installs', r.returncode == 0, r.stderr[-300:]); print('old', version()); ok('it opens', start()); stop(); ok('its library is filled', *lib('fill')); ok('it opens with the full library', start()); shot('1-old'); stop(); ok('and keeps it', *lib('check'))
r = apt(NEW); ok('the new version installs over it', r.returncode == 0, r.stderr[-300:]); mine = version(); print('new', mine); ok('nothing of the package differs', not out('dpkg', '-V', 'sonora')); ok('it opens', start()); shot('2-new'); stop(); ok('everything is still there', *lib('check'))
# Without a server, with a damaged file, and with nobody who gives permission: the app stays as it is.
forget(); start('damaged'); shot('3-damaged-offered'); press(); [(time.sleep(1.2), shot(f'4-damaged-{i}')) for i in range(5)]; ok('a damaged file is refused', version() == mine and bool(pid())); ok('and nothing is left of it', not os.path.exists(HOME + '/data/update') or not os.listdir(HOME + '/data/update')); stop()
forget(); start('good'); press(); [(time.sleep(3), shot(f'5-no-permission-{i}')) for i in range(7)]; ok('without permission nothing is installed', version() == mine and bool(pid())); stop()
rule = '/etc/polkit-1/rules.d/00-test.rules'; subprocess.run(['sudo', 'tee', rule], input='polkit.addRule(function(a, s) { if (a.id == "org.freedesktop.policykit.exec" && s.user == "%s") return polkit.Result.YES; });' % os.environ.get('USER', 'runner'), text=True, stdout=subprocess.DEVNULL); subprocess.run(['sudo', 'systemctl', 'restart', 'polkit']); time.sleep(2)
forget(); start('good'); shot('6-offered'); was = pid(); press(); time.sleep(3); shot('7-installing')
ok('the next version is installed', until(lambda: version() == NEXT, 120), version()); ok('it opens by itself', until(lambda: pid() and pid() != was and window(), 60), pid()); time.sleep(8); shot('8-next'); ok('still runs', bool(pid())); ok('the file is tidied away', not os.path.exists(HOME + '/data/update'), str(os.path.exists(HOME + '/data/update') and os.listdir(HOME + '/data/update')))
now = version(); ok('and it is the next version, whole', now == NEXT and not out('dpkg', '-V', 'sonora'), now)
stop(); ok('and everything is still there', *lib('check')); err = open(HOME + '/err.log').read(); ok('no errors were written', 'Exception' not in err, err[-800:]); subprocess.run(['sudo', 'rm', '-f', rule]); print('failures', bad); sys.exit(bad > 0)
