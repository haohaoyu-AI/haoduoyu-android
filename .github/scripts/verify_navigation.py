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
def check_week_tag(selector):
    placement=p.dom("""(tag => {
      const cell=tag.closest('.dj-sunday').getBoundingClientRect();
      const text=tag.querySelector('span').getBoundingClientRect();
      const hit=tag.getBoundingClientRect();
      return [hit.top-cell.top,text.top-cell.top,text.left-cell.right,text.right-cell.right,
              hit.right<=innerWidth,hit.bottom<=innerHeight];
    })("""+'document.querySelector('+json.dumps(selector)+'))')
    hit_y,label_y,left,right,fits_x,fits_y=placement
    print('Sunday tag top offsets and edges relative to upper right',placement,flush=True)
    assert abs(hit_y)<=5 and abs(label_y)<=4 and left<0<right and fits_x and fits_y,placement
def check_week_fullscreen():
    time.sleep(.35)
    bounds=p.dom("""(() => {
      const modal = document.querySelector('.modal-backdrop:has(#weekly) .modal');
      const r=modal.getBoundingClientRect();
      return [r.x,r.y,r.width,r.height,innerWidth,innerHeight,modal.scrollWidth<=modal.clientWidth];
    })()""")
    x,y,w,h,vw,vh,fits=bounds
    print('Weekly modal and viewport, fits',bounds,flush=True)
    assert max(abs(x),abs(y),abs(w-vw),abs(h-vh))<=2 and fits,bounds
def image_ready(selector, expected):
    expression='document.querySelector('+json.dumps(selector)+')'
    wait(expression+'?.naturalWidth>0')
    dimensions=p.dom("""(async img => {
      await img.decode();
      const r=img.getBoundingClientRect();
      return [new URL(img.currentSrc).pathname,img.naturalWidth,img.naturalHeight,r.width,r.height,
              r.top>=0 && r.left>=0 && r.bottom<=innerHeight && r.right<=innerWidth];
    })("""+expression+")")
    path,w,h,rw,rh,visible=dimensions
    assert path==expected and min(w,h,rw,rh)>0 and visible,dimensions
    print('Decoded visible asset',dimensions,flush=True)
def check_buddy():
    image_ready('.mobile-bar .buddy-entry img','/buddy-thumb-2.webp')
    click('.mobile-bar .buddy-entry')
    wait("document.querySelector('#buddy-chat-log')?.innerText.includes('合成阿雅消息')")
    assert p.dom("document.querySelectorAll('.buddy-chat-tab').length===2")
    for role in ['aya','erha']:
        image_ready('#buddy-chat-tab-'+role+' img','/buddy-avatar-'+role+'.webp')
    assert p.visible_box('#buddy-direct-select'),'Missing direct model entry'
    for who, value in [('aya','cli-opus:high'),('erha','cli-neon:high')]:
        if who=='erha':
            click('#buddy-chat-tab-erha')
            wait("document.querySelector('#buddy-chat-log')?.innerText.includes('合成二哈消息')")
        wait("Array.from(document.querySelectorAll('#buddy-model-select option')).some(o=>o.value==="+json.dumps(value)+")")
        time.sleep(.4)
        metrics=p.dom("""(() => {
          const select = document.querySelector('#buddy-model-select');
          const r = select.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
          const send = document.querySelector('.buddy-chat-send').getBoundingClientRect();
          return [x,y,r.right,r.bottom,innerWidth,innerHeight,document.elementFromPoint(x,y)===select,
                  document.documentElement.scrollWidth<=innerWidth,
                  r.right<=send.left+1 && send.left-r.right<16 && y>=send.top && y<=send.bottom];
        })()""")
        x,y,right,bottom,w,h,tappable,fits,beside_send=metrics
        print('Buddy synthetic model center, bounds, viewport, tappable, fits, next to send',who,metrics,flush=True)
        assert x>w/2 and y>h/2 and right<=w+1 and bottom<=h+1 and tappable and fits and beside_send,metrics
        capture('buddy-'+who)
        if who=='aya':
            click('#buddy-model-select')
            option=next((n for n in p.ui_nodes() if 'Opus' in (n.get('text') or '')),None)
            assert option is not None,'Missing synthetic Opus option in native selector'
            left,top,right,bottom=p.bounds(option)
            assert 0<=left<right<=1080 and 0<=top<bottom<=2400
            capture('buddy-picker')
            p.tap((left+right)//2,(top+bottom)//2)
            wait("document.querySelector('#buddy-model-select')?.value==='cli-opus:high'")
    click('#buddy-chat-tab-aya')
    wait("document.querySelector('#buddy-model-select')?.value==='cli-opus:high'")
    wait("document.querySelector('#buddy-chat-log')?.innerText.includes('合成阿雅消息')")
    print('PASS two synthetic buddy tabs and model choices in bottom-right',flush=True)
def check():
    global surface
    wait("location.origin==='http://127.0.0.1:8797' && document.querySelector('.mobile-nav .library-link')")
    wait("document.querySelector('meta[name=haoduoyu-web-build]')?.content==='328'")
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
    weekly='.dj-days .dj-week-tag[data-week="2026-05-04"]'
    crossing='.dj-days .dj-week-tag[data-week="2026-04-27"]'
    sunday='.dj-days [data-value="2026-05-10"]'
    wait("document.querySelector("+json.dumps(weekly)+")?.getClientRects().length")
    assert p.dom("!document.querySelector('.dj-calendar [data-value=weeks],.dj-weeks')")
    assert p.dom("document.querySelector('.dj-calendar').scrollWidth<=document.querySelector('.dj-calendar').clientWidth")
    row=p.dom("""(() => {
      const rect = el => el.getBoundingClientRect();
      const days = Array.from(document.querySelectorAll('.dj-days [data-value^="2026-05-"]')).slice(3,10).map(rect);
      const grid = document.querySelector('.dj-days');
      const cells = grid.querySelectorAll('.dj-week-tag');
      return [days.length,getComputedStyle(grid).gridTemplateColumns.split(' ').length,
              Math.max(...days.map(d=>d.top))-Math.min(...days.map(d=>d.top)),
              Math.max(...days.map(d=>d.width))-Math.min(...days.map(d=>d.width)),
              Array.from(cells).filter(el=>el.getClientRects().length).length];
    })()""")
    count,columns,top_delta,spread,tags=row
    print('May calendar days, columns, top delta, width delta, Sunday tags',row,flush=True)
    assert count==columns==7 and top_delta<=2 and spread<=2 and tags==2,row
    assert p.dom("document.querySelector("+json.dumps(sunday)+").nextElementSibling?.matches("+json.dumps(weekly)+")")
    check_week_tag(weekly)
    capture('calendar')
    click(weekly)
    wait("document.querySelector('#weekly')?.innerText.includes('五月第一周，沿湖散步')")
    check_week_fullscreen()
    capture('weekly')
    click('.modal-head button')
    wait("!document.querySelector('#weekly')")
    click(sunday)
    wait("document.querySelector('.dj-read')?.innerText.includes('合成周日日记')")
    capture('sunday')
    click('.dj-back')
    wait("document.querySelector("+json.dumps(sunday)+")?.getAttribute('aria-pressed')==='true'")
    click('.dj-calendar [data-value=prev]')
    wait("document.querySelector('.dj-calendar-title')?.innerText.includes('2026 年 4 月')")
    wait("document.querySelector("+json.dumps(crossing)+")?.getClientRects().length")
    assert p.dom("!document.querySelector("+json.dumps(crossing)+").previousElementSibling")
    check_week_tag(crossing)
    capture('april')
    click(crossing)
    wait("document.querySelector('#weekly')?.innerText.includes('四月末到五月初')")
    check_week_fullscreen()
    capture('april-week')
    click('.modal-head button')
    click('.dj-calendar [data-value=next]')
    wait("document.querySelector('.dj-calendar-title')?.innerText.includes('2026 年 5 月')")
    wait("document.querySelector("+json.dumps(weekly)+")?.getClientRects().length")
    print('PASS Sunday and cross-month weekly tags, distinct Sunday diary, return to May',flush=True)
    selected='.dj-days [data-value="2026-05-06"]'
    day_y="document.querySelector("+json.dumps(selected)+").getBoundingClientRect().y"
    assert p.visible_box(selected)
    before=p.dom(day_y)
    click(selected)
    wait("document.querySelector('.dj-read')?.innerText.includes('合成五月日记')")
    capture('day')
    p.sh('input keyevent KEYCODE_BACK')
    wait("document.querySelector("+json.dumps(selected)+")?.getAttribute('aria-pressed')==='true'")
    time.sleep(.4)
    after=p.dom(day_y)
    assert abs(before-after)<8,(before,after)
    print('PASS system back to selected 2026-05-06, positions',before,after,flush=True)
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
    click('.mobile-nav [data-nav="diary"]')
    check_buddy()
    print('PASS Android 5.4.1 + web 328, date, system back, recording month, summary, transcript')
try:check()
except Exception:
    capture('failure')
    try:print('fixture page controls',p.dom("Array.from(document.querySelectorAll('.mobile-nav button,.mobile-nav a, .dj-calendar button, .rl-kind-tabs button')).filter(x=>x.getClientRects().length).map(x=>[x.className,x.dataset.nav,x.innerText.slice(0,16)]).slice(0,15)"))
    except Exception:pass
    raise
