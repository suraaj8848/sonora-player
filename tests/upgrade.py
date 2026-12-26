#!/usr/bin/env python3
"""Fills the old signed app through its own screens, installs the new one over it and compares everything. Usage: upgrade.py old.apk new.apk (test phone only; needs adb root)"""
import sys; from phoneui import *; import phoneui as ui
OLD,NEW=sys.argv[1:3]
def prefs(): return {f:sh(f'cat /data/data/{PK}/shared_prefs/{f}') for f in sh(f'ls /data/data/{PK}/shared_prefs').split() if 'sonora' in f or 'settings' in f or f in('app.xml','player.xml','eq.xml','prefs.xml')}
Q={'playlists':'SELECT id,name FROM playlist ORDER BY id','items':'SELECT playlist_id,song,pos FROM item ORDER BY 1,3','liked':'SELECT song,at FROM liked ORDER BY 1','plays':'SELECT song,count FROM plays ORDER BY 1','tracks':'SELECT song,title,artist FROM track ORDER BY 1','downloads':'SELECT song,state,uri FROM download ORDER BY 1'}
sh(f'pm uninstall {PK}'); print(install(OLD)); sh(f'pm grant {PK} android.permission.READ_MEDIA_AUDIO; pm grant {PK} android.permission.POST_NOTIFICATIONS')
sh('logcat -c; logcat -b crash -c; svc wifi enable; svc data enable; wm dismiss-keyguard'); start()
tap('Playlists',last=True,wait=1); tap('New playlist'); field('Mine'); tap('Save'); tap('Import from file',wait=3)
if find('My_Mix.csv') is None: tap('Show roots',wait=1.5); tap('Downloads',last=True,wait=2)
tap('My_Mix.csv',wait=2); tap('Add for online',wait=2); ok('old app imported a list',wait(lambda:db('SELECT COUNT(*) FROM wanted WHERE missing=0')=='0' and int(db('SELECT COUNT(*) FROM item') or 0)>10,120))
tap('Library',last=True); tap('More options for Test Tone 1',wait=1); tap('Add to Liked songs'); tap('More options for Test Tone 2',wait=1); tap('Add to playlist',wait=1); tap('Mine',wait=1)
tap('Test Tone 1',wait=12)
tap('Equalizer',last=True,wait=1); tap('Rock',wait=1) or print(texts()[:30])
tap('Settings',last=True,wait=1); tap('Spotify green'); tap('Dark'); sh('input keyevent 3'); time.sleep(2); sh(f'am force-stop {PK}')
old={k:db(q) for k,q in Q.items()}; ls=sh(f'ls /data/data/{PK}/shared_prefs /data/data/{PK}/files'); print(ls); p0=sh(f'cat /data/data/{PK}/shared_prefs/*.xml'); print(p0[:2500]); print({k:len(v.splitlines()) for k,v in old.items()})
print('install over it:',install(NEW)); start(); time.sleep(2)
new={k:db(q) for k,q in Q.items()}
for k in Q: ok('kept: '+k,old[k]==new[k] and old[k]!='' or k in('downloads','plays'),(old[k][:300],new[k][:300]))
print('schema',db('PRAGMA user_version')); print(sh(f'cat /data/data/{PK}/shared_prefs/*.xml')[:2500])
p1=sh(f'cat /data/data/{PK}/shared_prefs/*.xml'); ok('theme kept',re.search(r'name="accent" value="7"|name="accent">7<',p1) and re.search(r'name="mode" value="1"|name="mode">1<',p1),p1[:600])
shot('up-home'); ok('new sections',all(find(t) is not None for t in('Home','Explore','Library','Downloads','Equalizer','Settings')),texts())
tap('Library',last=True,wait=1); shot('up-lib'); ok('playlists on screen',find('Liked songs') is not None and (find('Mine') is not None or scroll('Mine')),texts())
tap('Equalizer',wait=1); shot('up-eq'); tap('Downloads',last=True,wait=1); ok('music on this phone',find('Test Tone 1') is not None,texts()); tap('Test Tone 1',wait=2); ok('plays',state()[0][0]=='PLAYING',state())
c=crashes(); ok('no crash',PK not in c,c[:2500]); print('failures',ui.bad)
