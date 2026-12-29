#!/usr/bin/env python3
"""The installed app in a real window: clicks on the seek bar while a song plays, and spaces while writing.
Usage, inside a display, a session bus and a sound server: tests/window.py <folder for its library> <command that starts Sonora...>
Needs xdotool, ffmpeg, gdbus and a window manager."""
import os, re, shutil, subprocess, sys, threading, time
HOME, CMD = sys.argv[1], sys.argv[2:]; bad = 0
def ok(what, yes, more=''):
    global bad; bad += not yes; print(('ok   ' if yes else 'FAIL ') + what, more, flush=True)
def out(*c): return subprocess.run([str(x) for x in c], capture_output=True, text=True).stdout
def until(f, s=20):
    end = time.time() + s
    while time.time() < end:
        if f(): return True
        time.sleep(.1)
    return False
def status(): return next(iter(re.findall(r"'(\w+)'", out('gdbus', 'call', '--session', '--dest', 'org.mpris.MediaPlayer2.sonora', '--object-path', '/org/mpris/MediaPlayer2', '--method', 'org.freedesktop.DBus.Properties.Get', 'org.mpris.MediaPlayer2.Player', 'PlaybackStatus'))), '')
def window():
    for i in out('xdotool', 'search', '--onlyvisible', '--name', '(Sonora|Tone . .*)$').split():
        if int(out('xdotool', 'getwindowgeometry', '--shell', i).split('WIDTH=')[1].split()[0]) > 300: return i
shutil.rmtree(HOME, ignore_errors=True); os.makedirs(HOME + '/Music')
for i, hz in ((1, 300), (2, 500)): subprocess.run(['ffmpeg', '-v', 'error', '-f', 'lavfi', '-i', f'sine={hz}:d=900', '-metadata', f'title=Tone {i}', f'{HOME}/Music/{i}.flac'], check=True)
app = subprocess.Popen(CMD, env=dict(os.environ, SONORA_HOME=HOME, SONORA_BIND='127.0.0.1', SONORA_ADDRESS='127.0.0.1'), stdout=subprocess.DEVNULL, stderr=open(HOME + '/err.log', 'w'))
ok('opens', until(window, 60)); w = window(); time.sleep(4)
out('xdotool', 'windowmove', w, 20, 20); out('xdotool', 'windowsize', w, 1180, 760); time.sleep(2)
g = dict(re.findall(r'(\w+)=(-?\d+)', out('xdotool', 'getwindowgeometry', '--shell', w))); L, T, W, H = (int(g[k]) for k in ('X', 'Y', 'WIDTH', 'HEIGHT'))
print('window', L, T, W, H)
def click(x, y): out('xdotool', 'mousemove', L + x, T + y, 'click', 1)
def shot(n): subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'x11grab', '-video_size', f'{W}x{H}', '-i', f'{os.environ["DISPLAY"]}+{L},{T}', '-frames:v', '1', f'{HOME}/{n}.png'])
click(110, 254); time.sleep(3); shot('1-downloads'); click(500, 452); ok('a song plays', until(lambda: status() == 'Playing')); time.sleep(2); shot('2-plays')

# Shuffle, previous and play, filmed while somebody jumps around in the song.
bw, bh = 148, 56
film = subprocess.Popen(['ffmpeg', '-v', 'error', '-f', 'x11grab', '-draw_mouse', '0', '-framerate', '60', '-video_size', f'{bw}x{bh}', '-i', f'{os.environ["DISPLAY"]}+{L + W - 417},{T + H - 58}', '-t', '9', '-pix_fmt', 'gray', '-f', 'rawvideo', HOME + '/bar.raw'])
kw, places = 400, (450, 640, 500, 690, 420, 600, 470, 660)
knobs = subprocess.Popen(['ffmpeg', '-v', 'error', '-f', 'x11grab', '-draw_mouse', '0', '-framerate', '60', '-video_size', f'{kw}x16', '-i', f'{os.environ["DISPLAY"]}+{L + 360},{T + H - 38}', '-t', '9', '-pix_fmt', 'rgb24', '-f', 'rawvideo', HOME + '/knob.raw'])
time.sleep(1.5)
for x in places: click(x, H - 30); time.sleep(.75)
film.wait(); knobs.wait(); raw = open(HOME + '/bar.raw', 'rb').read(); n = bw * bh; frames = [raw[i:i + n] for i in range(0, len(raw) - n + 1, n)]
# On a slow computer a jump takes long enough for the circle in the play button. That may turn; what lies beside it may not move.
beside = lambda f: b''.join(f[y * bw:y * bw + 95] for y in range(bh)); circle = sum(1 for f in frames if f != frames[0]); frames = [beside(f) for f in frames]
still = max(set(frames), key=frames.count); moved = [i for i, f in enumerate(frames) if sum(abs(a - b) > 40 for a, b in zip(f, still)) > 60] if len(set(frames)) > 1 else []
ok('the buttons stand still while jumping in the song', not moved, f'{len(moved)} of {len(frames)} pictures differ, {circle} with the play button'); # Only the round knob is red a few pixels above and below the line. It has to go from place to place, never back in between.
kr = open(HOME + '/knob.raw', 'rb').read(); way = []
for f in range(len(kr) // (kw * 48)):
    p = kr[f * kw * 48:(f + 1) * kw * 48]; red = [x for y in (3, 13) for x in range(kw) if p[(y * kw + x) * 3] > 180 and p[(y * kw + x) * 3 + 1] < 110]
    if red:
        at = 360 + sum(red) // len(red)
        if not way or abs(at - way[-1]) > 6: way.append(at)
want = list(places); got = way[1:]
ok('the knob goes straight to every new place', len(got) == len(want) and all(abs(a - b) <= 8 for a, b in zip(got, want)), f'{got} instead of {want}')
ok('it still plays', until(lambda: status() == 'Playing', 5)); shot('3-after-jumps')

seen = []; run = True
def watch():
    while run: seen.append(status()); time.sleep(.03)
click(int(W * .59), 67); time.sleep(.8); t = threading.Thread(target=watch); t.start()
out('xdotool', 'type', '--delay', '90', 'one two three'); time.sleep(1.5); run = False; t.join(); shot('4-written')
ok('spaces while writing do not pause', set(seen) == {'Playing'}, f'{seen.count("Paused")} of {len(seen)} times paused')
if status() != 'Playing': click(W - 302, H - 30); until(lambda: status() == 'Playing')
click(110, 640); time.sleep(.6); out('xdotool', 'key', 'space'); ok('after a click elsewhere the space bar pauses', until(lambda: status() == 'Paused', 4))
out('xdotool', 'key', 'space'); ok('and plays again', until(lambda: status() == 'Playing', 4)); shot('5-end')
ok('no errors were written', 'Exception' not in open(HOME + '/err.log').read(), open(HOME + '/err.log').read()[-600:])
app.terminate()
try: app.wait(10)
except subprocess.TimeoutExpired: app.kill()
print('failures', bad); sys.exit(bad > 0)
