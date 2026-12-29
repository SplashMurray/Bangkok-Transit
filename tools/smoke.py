#!/usr/bin/env python3
"""Drives the app on an emulator and saves screenshots to shots/. Used by the 'Try on emulator' workflow."""
import os, re, subprocess, sys, time
PKG = 'com.splashmurray.bangkoktransit'
os.makedirs('shots', exist_ok=True)
problems = []

def adb(*a, raw=False):
    r = subprocess.run(['adb', *a], capture_output=True, timeout=120)
    return r.stdout if raw else r.stdout.decode(errors='replace') + r.stderr.decode(errors='replace')
def sh(c): return adb('shell', c)
def shot(n): open(f'shots/{n}.png', 'wb').write(adb('exec-out', 'screencap', '-p', raw=True)); print('shot', n, flush=True)
def nodes():
    sh('uiautomator dump /sdcard/u.xml')
    x = sh('cat /sdcard/u.xml')
    return [(m[1], m[2], tuple(map(int, m.groups()[2:]))) for m in re.finditer(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)]
def tap(what, wait=2.0, tries=6):
    for _ in range(tries):
        hits = [n for n in nodes() if what.lower() in n[0].lower() or what.lower() in n[1].lower()]
        exact = [n for n in hits if what in n[:2]]
        for t, d, (a, b, c, e) in (exact or hits)[:1]:
                sh(f'input tap {(a + c) // 2} {(b + e) // 2}'); time.sleep(wait); return True
        time.sleep(1.5)
    problems.append('could not find: ' + what); print(problems[-1], flush=True); shot('missing-' + re.sub(r'\W+', '-', what)); return False
def texts(): return [t or d for t, d, _ in nodes() if t or d]
def geo(q): sh(f"am start -a android.intent.action.VIEW -d '{q}' {PKG}")

print(adb('install', '-r', '-g', sys.argv[1]))
adb('emu', 'geo', 'fix', '100.5347', '13.7466')
sh('settings put system screen_off_timeout 1800000')
w, h = map(int, re.search(r'(\d+)x(\d+)', sh('wm size')).groups())
print('screen', w, h, sh('wm density'))
sh(f'am start -W -n {PKG}/.MainActivity'); time.sleep(30)
shot('01-home')
tap('From:'); sh('input text siam%sparagon'); time.sleep(3); tap('Siam Paragon', 3); shot('01b-start')
tap('To:'); sh('input text khaosan'); time.sleep(3); shot('02-search')
tap('Khao San Road', 8); time.sleep(6); shot('03-routes'); print(texts())
tap('Steps', 3); shot('04-steps'); print(texts())
sh(f'input swipe {w//2} {int(h*.62)} {w//2} {int(h*.3)} 300'); time.sleep(2); shot('04b-steps')
sh(f'input swipe {w//2} {int(h*.62)} {w//2} {int(h*.3)} 300'); time.sleep(2); shot('04c-steps'); print(texts())
tap('Walk 3', 5); shot('04d-walk'); tap('Bear left', 5); shot('04e-turn')
sh('input keyevent 4'); time.sleep(1); sh('input keyevent 4'); time.sleep(2)
geo('geo:0,0?q=PGXR%2B4Q%20Bangkok'); time.sleep(8); shot('05-plus-code'); print(texts())
sh('input keyevent 4'); time.sleep(2)
sh(f'input swipe {w//2} {h//2} {w//2} {h//2} 1200'); time.sleep(3); shot('06-pin'); print(texts())
sh('input keyevent 4'); time.sleep(1)
tap('Menu'); tap('My songthaews'); tap('Add a route'); time.sleep(2)
for x, y in ((.3, .35), (.5, .4), (.7, .45)): sh(f'input tap {int(w*x)} {int(h*y)}'); time.sleep(1.5)
shot('07-songthaew'); print(texts())
tap('Save', 6); shot('08-my-songthaews'); print(texts())
sh('input keyevent 4'); time.sleep(1)
tap('Menu'); tap('About'); shot('09-about')
sh('input keyevent 4'); sh('cmd uimode night yes'); time.sleep(4)
geo('geo:13.7563,100.5650'); time.sleep(10); shot('10-dark')
sh('cmd uimode night no'); sh('svc wifi disable'); sh('svc data disable'); sh(f'am force-stop {PKG}'); sh(f'pm clear {PKG}'); 
sh(f'pm grant {PKG} android.permission.ACCESS_FINE_LOCATION'); geo('geo:13.8000,100.5500'); time.sleep(16); shot('11-offline')
log = adb('logcat', '-d', '-v', 'time')
crash = [l for l in log.splitlines() if 'AndroidRuntime' in l and ('E/' in l)]
open('shots/log.txt', 'w').write('\n'.join(l for l in log.splitlines() if PKG in l or 'AndroidRuntime' in l or ('Mbgl' in l and 'successful' not in l) or 'bangkok' in l.lower())[-60000:])
print('CRASHES', crash[:60]); print('PROBLEMS', problems)
