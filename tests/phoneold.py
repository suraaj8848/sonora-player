"""Android 8: the main pages, own music, and that no keyboard comes up by itself. PHONE=emulator-5586 python3 tests/phoneold.py"""
from phoneui import *; import phoneui as ui
go = lambda: (sh(f'am start -n {PK}/.MainActivity'), time.sleep(4))
keyboard = lambda: 'mInputShown=true' in sh('dumpsys input_method')
sh(f'pm grant {PK} android.permission.READ_EXTERNAL_STORAGE'); sh(f'am force-stop {PK}'); go()
ok('no keyboard at the start', not keyboard())
for n in ('Explore', 'Library', 'Downloads', 'Home'):
    tap(n, last=True, wait=2.5); ok(f'{n} opens, no keyboard', find(n) is not None and len(texts()) > 6 and not keyboard(), texts()[:12])
sh('input keyevent 3'); time.sleep(1.5); go(); ok('no keyboard after coming back', not keyboard())
tap('Search music', wait=2); ok('a tap on the search box opens it', keyboard())
sh('input keyevent 4'); time.sleep(1); ok('back closes it', not keyboard())
tap('Downloads', last=True, wait=2); tap('Songs', wait=1.5); ok('own music is found', scroll('Test Tone 1'), texts()[:25]); tap('Test Tone 1', wait=3)
ok('it plays', wait(lambda: state()[0][0] == 'PLAYING', 10), state()); a = state()[0][1]
sh('input keyevent 3'); time.sleep(3); ok('and in the background too', state()[0][0] == 'PLAYING', state())
sh('input keyevent 85'); ok('no crash', PK not in crashes()); print('failures', ui.bad)
