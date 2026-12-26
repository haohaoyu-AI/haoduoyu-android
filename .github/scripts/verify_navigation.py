"""Isolated Android emulator. Use the released application and project fixture only."""
import os,sys,time,json
from pathlib import Path
import pwa_parity as p
assert os.environ.get('GITHUB_ACTIONS')=='true'
assert p.sh('getprop ro.kernel.qemu').strip()=='1' or p.sh('getprop ro.boot.qemu').strip()=='1'
p.OUT.mkdir(parents=True,exist_ok=True)
p.adb('reverse','tcp:8797','tcp:8797')
p.adb('install','-r',sys.argv[1],timeout=180)
p.sh('wm size 1080x2400')
p.sh('wm density 480')
p.sh(f'am start-activity -W -n {p.PKG}/{p.LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER --es {p.EXTRA} {p.HOST}')
def wait(expr):
    until=time.monotonic()+28
    while time.monotonic()<until:
        try:
            if p.dom("Boolean("+expr+")"):return
        except Exception:pass
        time.sleep(.35)
    raise AssertionError(expr)
def click(sel):
    wait('document.querySelector('+json.dumps(sel)+')?.getClientRects().length')
    pt=p.visible_box(sel)
    assert pt,sel
    x,y,w,h=surface
    scale=(w-x)/p.dom('innerWidth')
    tx,ty=round(x+pt[0]*scale),round(y+pt[1]*scale)
    assert x<=tx<w and y<=ty<h,(sel,tx,ty,surface)
    print('tap',sel,tx,ty,flush=True)
    p.tap(tx,ty)
    time.sleep(.85)
def capture(name):
    import subprocess
    Path('validation/pwa-parity/'+name+'.png').write_bytes(subprocess.check_output(['adb','exec-out','screencap','-p']))
    print('Screen',name,flush=True)
def check():
    global surface
    wait("location.origin==='http://127.0.0.1:8797' && document.querySelector('.mobile-nav .library-link')")
    wait("document.querySelector('meta[name=haoduoyu-web-build]')?.content==='320'")
    time.sleep(3)
    surface=p.webview_box()
    if not surface:
        packages={n.get('package') for n in p.ui_nodes()}
        print('Emulator foreground',packages,flush=True)
        if any((v or '').endswith('permissioncontroller') for v in packages):
            p.sh('input keyevent KEYCODE_BACK')
            time.sleep(2)
        surface=p.webview_box()
    if not surface:
        # Stock WebView sometimes omits its accessibility root. Only use system touch
        # dispatch in the emulator fixture after confirming the synthetic origin.
        assert p.dom("location.origin")==p.HOST
        assert p.PKG in p.sh("dumpsys window | grep mCurrentFocus")
        width,height=p.dom('[innerWidth,innerHeight]')
        assert width==360 and 660<height<=800
        surface=(0,72,1080,72+3*height)
        print('Using Pixel 6 synthetic 3x viewport',surface,flush=True)
    assert surface,surface
    print('WebView',surface,p.dom('[innerWidth,innerHeight]'),flush=True)
    capture('entry')
    click('.mobile-nav [data-nav="diary"]')
    click('.dj-top [data-dj=calendar]')
    click('.dj-calendar-title')
    click('.dj-calendar-title')
    click('.dj-decade [data-value="2026"]')
    click('.dj-months [data-value="5"]')
    selected='.dj-days [data-value="2026-05-06"]'
    click(selected)
    wait("document.querySelector('.dj-read')?.innerText.includes('合成五月日记')")
    capture('day')
    p.sh('input keyevent KEYCODE_BACK')
    wait("document.querySelector("+json.dumps(selected)+")?.getAttribute('aria-pressed')==='true'")
    capture('returned')
    click('.dj-calendar [data-dj=unpick]')
    click('.mobile-nav .library-link')
    click('.rl-kind-tabs [data-mode=history]')
    click('.rl-month-choice')
    click('.rl-month-nav [data-years]')
    click('.rl-month-grid [data-value="2026"]')
    click('.rl-month-grid [data-value="5"]')
    wait("document.querySelector('.rl-month-choice')?.innerText.includes('2026年5月') && document.querySelector('.rl-history .rl-title')?.innerText.includes('合成录音')")
    click('.rl-read-toggle')
    wait("document.querySelector('.rl-reading-text')?.innerText==='合成摘要'")
    click('.rl-reading-tabs button:last-child')
    wait("document.querySelector('.rl-reading-text')?.innerText==='合成转写'")
    assert p.dom('document.documentElement.scrollWidth<=innerWidth')
    capture('history')
    print('PASS Android 5.4.1 + web 320, date, system back, recording month, summary, transcript')
try:check()
except Exception:
    capture('failure')
    try:print('fixture page controls',p.dom("Array.from(document.querySelectorAll('.mobile-nav button,.mobile-nav a, .dj-calendar button, .rl-kind-tabs button')).filter(x=>x.getClientRects().length).map(x=>[x.className,x.dataset.nav,x.innerText.slice(0,16)]).slice(0,15)"))
    except Exception:pass
    raise
