import subprocess,re,time,os,sys,xml.etree.ElementTree as E
ADB=[os.path.expanduser('~/Android/Sdk/platform-tools/adb'),'-s',os.environ.get('PHONE','emulator-5584')]; PK='app.sonora.player'; S=os.environ.get('SHOTS','/tmp')
def sh(c,t=30): return subprocess.run(ADB+['shell',c],capture_output=True,text=True,timeout=t).stdout
def nodes():
    for _ in range(4):
        sh('uiautomator dump /sdcard/u.xml'); x=subprocess.run(ADB+['exec-out','cat','/sdcard/u.xml'],capture_output=True,text=True).stdout
        try: return list(E.fromstring(x).iter('node'))
        except E.ParseError: time.sleep(.5)
    return []
def texts(): return [n.get('text') or n.get('content-desc') for n in nodes() if n.get('text') or n.get('content-desc')]
def find(t,part=False,last=False):
    m=[n for n in nodes() if any((t.lower() in v.lower()) if part else t.lower()==v.lower() for v in (n.get('text'),n.get('content-desc')))]
    return m[-1 if last else 0] if m else None
def tap(t,part=False,last=False,wait=.7):
    n=find(t,part,last)
    if n is None: print('   !! not on screen:',t,'| saw',texts()[:25]); return False
    a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds'))); sh(f'input tap {(a+c)//2} {(b+d)//2}'); time.sleep(wait); return True
def state():
    d=sh('dumpsys media_session'); i=d.find('package='+PK); d=d[i:i+3000] if i>=0 else ''
    m=re.search(r'state=PlaybackState \{state=(\w+)(?:\(\d\))?, position=(\d+)',d); q=re.search(r'description=([^\n]*)',d)
    return ({'3':'PLAYING','2':'PAUSED'}.get(m.group(1),m.group(1)),int(m.group(2))) if m else (None,0), (q.group(1) if q else None)
def shot(n): open(f'{S}/{n}.png','wb').write(subprocess.run(ADB+['exec-out','screencap','-p'],capture_output=True).stdout)
def crashes(): return sh('logcat -d -b crash')
bad=0
def ok(n,c,x=''):
    global bad; bad+=not c; print(('PASS ' if c else 'FAIL ')+n,x if not c else '',flush=True)
def start(): sh(f'am start -W -n {PK}/.MainActivity'); time.sleep(1.5)
def wait(c,s=20):
    e=time.time()+s
    while time.time()<e:
        if c(): return True
        time.sleep(.7)
    return False
def db(q,p=None): return sh(f"sqlite3 -cmd '.timeout 9000' -readonly /data/data/{p or PK}/databases/library.db \"{q}\"").strip()
def scroll(t,n=9,part=False):
    for _ in range(n):
        if find(t,part) is not None: return True
        sh('input swipe 500 1500 500 800 250'); time.sleep(.7)
    return False
def install(f): return subprocess.run(ADB+['install','-r',f],capture_output=True,text=True).stdout.strip()
def field(text,i=-1):
    e=[x for x in nodes() if x.get('class','').endswith('EditText')][i]; q=list(map(int,re.findall(r'\d+',e.get('bounds')))); sh(f'input tap {(q[0]+q[2])//2} {(q[1]+q[3])//2}; input text "{text}"'); time.sleep(.5)
