#!/usr/bin/env python3
"""Fills the library of an installed older version, and looks whether everything is still there after an update.
Usage: library.py fill|check <SONORA_HOME>   (the old version must have made its library first, and be closed)"""
import hashlib, json, os, sqlite3, sys, time
what, home = sys.argv[1:]; data = os.path.join(home, 'data'); db = sqlite3.connect(os.path.join(data, 'library.db')); now = int(time.time() * 1000)
song = lambda n: 'yt:fill%07d' % n
file = os.path.join(home, 'Music', 'fill.m4a')
TABLES = {'playlist': 'id,name,uid', 'item': 'playlist_id,song,pos', 'liked': 'song,at', 'plays': 'song,count,last', 'saved': 'id,title', 'extra': 'id,data', 'download': 'song,state,uri,size', 'job': 'id,name,paused,auto', 'jobsong': 'job,song', 'trash': 'name,data'}
def state():
    s = {t: sorted(map(repr, db.execute(f"SELECT {c} FROM {t}" + (" WHERE song LIKE 'yt:fill%'" if t == 'plays' else ''))) ) for t, c in TABLES.items()}
    s['names'] = sorted(map(repr, db.execute("SELECT song,title,artist,duration FROM track WHERE song LIKE 'yt:fill%'"))); s['file'] = hashlib.sha256(open(file, 'rb').read()).hexdigest()
    ui = json.load(open(os.path.join(data, 'ui.json'), encoding='utf-8')); s['settings'] = {k: ui.get(k) for k in ('accent', 'mode', 'fade')}
    s['key'] = open(os.path.join(data, 'secrets.json'), encoding='utf-8').read(); return s
if what == 'fill':
    x = lambda q, *a: db.execute(q, a)
    for n in range(1, 301): x("INSERT INTO track(song,title,artist,album,duration,art) VALUES(?,?,?,?,?,NULL)", song(n), f'Fill {n}', f'Artist {n}', 'YouTube', 200000)
    for i, (name, l) in enumerate({'Gym': range(1, 251), 'Köln 🎵': (9, 7, 8)}.items(), 101):
        x("INSERT INTO playlist(id,name,uid) VALUES(?,?,?)", i, name, f'0000000{i % 10}-0000-4000-8000-000000000000'); [x("INSERT INTO item VALUES(?,?,?)", i, song(n), p) for p, n in enumerate(l)]
    for n in range(5, 26): x("INSERT INTO liked VALUES(?,?)", song(n), now - n)
    x("INSERT INTO plays VALUES(?,4,?)", song(3), now - 5000); x("INSERT INTO extra VALUES(?,?)", 't:' + song(1), '{"a":5000,"z":0}'); x("INSERT INTO saved VALUES('VLPLfill',NULL,'Theirs','x',NULL,0,?)", now)
    open(file, 'wb').write(b'\7' * 5000); x("INSERT INTO job(id,name,at,paused) VALUES('p:102','Köln 🎵',?,1)", now); x("INSERT INTO jobsong(job,song,pos) VALUES('p:102',?,0)", song(7))
    x("INSERT INTO download(song,state,progress,uri,at,size) VALUES(?,1,100,?,?,5000)", song(7), 'file:' + file, now); x("INSERT INTO trash(name,data,at) VALUES('Old one','{\"songs\":[],\"note\":\"\",\"seen\":\"\",\"download\":false,\"auto\":false}',?)", now)
    db.commit(); p = os.path.join(data, 'ui.json'); ui = json.load(open(p, encoding='utf-8')) if os.path.exists(p) else {}; ui.update(accent='3', mode='2', fade='4'); json.dump(ui, open(p, 'w', encoding='utf-8'))
    json.dump({'yt': 'not-a-real-key'}, open(os.path.join(data, 'secrets.json'), 'w', encoding='utf-8')); json.dump(state(), open(os.path.join(home, 'before.json'), 'w')); print('filled, version of the library', db.execute('PRAGMA user_version').fetchone()[0])
else:
    was, now_ = json.load(open(os.path.join(home, 'before.json'))), state(); bad = [k for k in was if was[k] != now_[k]]
    for k in bad: print('CHANGED', k, str(was[k])[:300], '->', str(now_[k])[:300])
    ok = db.execute('PRAGMA integrity_check').fetchone()[0]; print('library version', db.execute('PRAGMA user_version').fetchone()[0], 'integrity', ok, 'same' if not bad else 'NOT THE SAME'); sys.exit(bool(bad) or ok != 'ok')
