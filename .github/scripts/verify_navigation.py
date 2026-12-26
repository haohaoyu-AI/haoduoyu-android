"""Isolated Android emulator. Use the released application and project fixture only."""
import os,sys,time,json,subprocess
from pathlib import Path
import pwa_parity as p
reading=sys.argv[2:]==['--reading']
assert os.environ.get('GITHUB_ACTIONS')=='true'
assert p.sh('getprop ro.kernel.qemu').strip()=='1' or p.sh('getprop ro.boot.qemu').strip()=='1'
assert p.sh('getprop ro.hardware').strip() in ('ranchu','goldfish')
assert p.sh('getprop ro.build.version.sdk').strip()=='34'
p.OUT.mkdir(parents=True,exist_ok=True)
p.adb('reverse','tcp:8797','tcp:8797')
p.adb('install','-r',sys.argv[1],timeout=180)
assert 'versionName=5.4.1' in p.sh('dumpsys package '+p.PKG)
# Same 360 dp width with the repository's lower pixel count from pwa_cold_start.py.
p.sh('wm size 720x1600' if reading else 'wm size 1080x2400')
p.sh('wm density 320' if reading else 'wm density 480')
p.sh(f'am start-activity -W -n {p.PKG}/{p.LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER --es {p.EXTRA} {p.HOST}')
ready_pid=None
def probe(stage):
    # Emit only resource counts and synthetic emulator state, never logcat or page contents.
    qemu=[row.split() for row in subprocess.check_output(['ps','-eo','comm=,stat=,rss='],text=True).splitlines()
          if row.strip().startswith(('qemu-system','emulator '))]
    mem=next(line.split()[1] for line in Path('/proc/meminfo').read_text().splitlines() if line.startswith('MemAvailable:'))
    counters=Path('/sys/fs/cgroup/memory.events')
    oom=[row for row in counters.read_text().splitlines() if row.startswith('oom_kill ')] if counters.exists() else []
    print('Reading resource',stage,'QEMU state/RSS KiB',qemu,'free KiB',mem,oom,flush=True)
    phase='get-state'
    try:
        state=p.adb('get-state',timeout=10).strip()
        phase='pidof'
        pid=p.sh('pidof '+p.PKG,check=False,timeout=10).strip()
        phase='foreground'
        focused=p.PKG in p.sh('dumpsys window | grep mCurrentFocus',check=False,timeout=10)
        phase='keyboard'
        keyboard=p.sh('dumpsys input_method | grep mInputShown',check=False,timeout=10)
        print('Reading device',stage,'adb',state,'pid',pid,'same pid',pid==ready_pid,
              'foreground',focused,'IME shown','mInputShown=true' in keyboard,flush=True)
        return state=='device' and bool(pid) and pid==ready_pid
    except Exception as error:
        print('Reading device',stage,'adb unavailable at',phase,type(error).__name__,flush=True)
        return False

def input_state():
    return p.dom("""(r=>{
        const q=r?.querySelector('#query');
        if(!q)return {query:false};
        const b=q.getBoundingClientRect(), x=b.left+b.width/2, y=b.top+b.height/2;
        return {width:innerWidth,height:innerHeight,cssCenter:[x,y],inView:q.getClientRects().length>0,
                hit:r.elementFromPoint(x,y)===q,focused:r.activeElement===q,disabled:q.disabled,
                textLength:q.value.length};
    })("""+root+')')

def wait(expr):
    until=time.monotonic()+28
    failures=0
    while time.monotonic()<until:
        try:
            if p.dom("Boolean("+expr+")"):return
        except Exception as error:
            failures+=1
            print('Reading wait',type(error).__name__,'attempt',failures,'attached',bool(ready_pid),flush=True)
            # The WebView may still be starting before the first successful connection.
            # Later a lost control channel must not be reported as a focus timeout.
            if ready_pid:
                if not probe('wait') or failures>1 or isinstance(error,RuntimeError):
                    raise
                p.test_webview.socket.close()
                print('Reading CDP reconnect once, same device and package process',flush=True)
        time.sleep(.35)
    raise AssertionError((expr,'connection errors',failures))
root="document.querySelector('dialog.reading-room[open] > div:last-child')?.shadowRoot"
def click(sel,room=False):
    scope=root if room else 'document'
    wait(scope+'?.querySelector('+json.dumps(sel)+')?.getClientRects().length')
    # Resolve the actual hit target in the shadow tree. Dispatch all taps through Android.
    pt=p.dom("""((root,selector)=>{
        const el=root.querySelector(selector);
        if(!el||el.disabled)return null;
        const center=()=>{
            const r=el.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
            return el.contains(root.elementFromPoint(x,y)) ? [x,y] : null;
        };
        const visible=center();
        if(visible)return visible;
        el.scrollIntoView({block:'center',inline:'nearest',behavior:'instant'});
        return center();
    })("""+root+','+json.dumps(sel)+')') if room else p.visible_box(sel)
    assert pt,sel
    x,y,w,h=surface
    scale=(w-x)/p.dom('innerWidth')
    tx,ty=round(x+pt[0]*scale),round(y+pt[1]*scale)
    assert x<=tx<w and y<=ty<h,(sel,tx,ty,surface)
    if sel=='#query':
        print('Reading hit',input_state(),'surface',surface,'scale',scale,flush=True)
    print('tap',sel,tx,ty,flush=True)
    p.sh(f'input tap {tx} {ty}',timeout=12)
    print('Reading input dispatched',sel,flush=True)
    time.sleep(.85)
def capture(name):
    Path('validation/pwa-parity/'+name+'.png').write_bytes(subprocess.check_output(['adb','exec-out','screencap','-p'],timeout=12))
    print('Screen',name,flush=True)
def check_reading():
    global ready_pid
    ready_pid=p.sh('pidof '+p.PKG,timeout=5).strip()
    assert ready_pid==p.test_webview.pid and probe('entry')
    entry='.mobile-bar .reading-entry'
    wait("window.HaoduoyuApp?.version==='5.4.1' && document.querySelector('#todo-main')?.getClientRects().length")
    print('Reading support',p.dom(r"""({
      webview:navigator.userAgent.match(/Chrome\/[0-9.]+/)?.[0],
      any:typeof AbortSignal.any,timeout:typeof AbortSignal.timeout,
      throwIfAborted:typeof AbortSignal.prototype.throwIfAborted,
      indexedDB:typeof indexedDB
    })"""),flush=True)
    initial=p.dom('[location.href,performance.timeOrigin,innerHeight]')
    def room_wait(expr):
        wait('((r)=>r && ('+expr+'))('+root+')')
    def tap(selector):
        click(selector,room=True)
    def back():
        p.sh('input keyevent KEYCODE_BACK')
        time.sleep(.8)
    def book_requests():
        return sum(c['path']=='/api/reading/public/lib-24264' for c in p.fixture_calls() if c.get('synthetic'))
    def workbench():
        wait("!document.querySelector('dialog.reading-room') && document.querySelector('#todo-main')?.getClientRects().length")
        assert p.dom('[location.href,performance.timeOrigin]')==initial[:2]
        assert p.visible_box(entry)
        assert p.PKG in p.sh('dumpsys window | grep mCurrentFocus')
    def chapter(number,phrase):
        room_wait("r.querySelector('#reader')?.getClientRects().length && r.querySelector('#current')?.textContent==='红楼梦' && "
                  f"r.querySelector('#text .kicker')?.textContent==='第 {number} / 3 节' && "
                  f"r.querySelector('#text p')?.innerText.includes('{phrase}') && r.querySelector('#text p').getClientRects().length")
    assert p.dom("document.querySelector('.mobile-bar .reading-entry')?.innerText.trim()==='书房'")
    click(entry)
    room_wait("r.querySelector('#books .open') || r.querySelector('#note strong') || r.querySelector('.locked')")
    print('Reading support after entry',p.dom("""(r=>({
      titles:r.querySelectorAll('#books .open').length,
      disabled:r.querySelector('#query')?.disabled,
      bootstrapFailed:r.querySelector('#note strong')?.innerText==='书房暂时无法打开',
      locked:!!r.querySelector('.locked')
    }))("""+root+')'),flush=True)
    if p.dom(root+"?.querySelector('#note strong')?.innerText==='书房暂时无法打开'"):
        raise AssertionError('Bookroom bootstrap displayed its failure message')
    room_wait("r.querySelectorAll('#books .open').length===43 && !r.querySelector('#query').disabled")
    capture('library')
    assert probe('before tap')
    tap('#query')
    assert probe('after tap')
    print('Reading input after tap',input_state(),flush=True)
    room_wait("r.activeElement===r.querySelector('#query')")
    p.web_command('Input.insertText',{'text':'石頭記'})
    room_wait("r.querySelector('#query').value==='石頭記'")
    print('Reading input after text',input_state(),flush=True)
    tap('#search button')
    room_wait("r.querySelectorAll('#books .open').length===1 && r.querySelector('#books .open strong').innerText==='红楼梦'")
    wait('innerHeight>='+str(initial[2]-8))
    assert probe('search')
    print('Reading input after submit',input_state(),flush=True)
    assert book_requests()==0
    capture('search')
    print('PASS actual APK 5.4.1, web 330, 43 titles, 石頭記 → 红楼梦, no body prefetch',flush=True)
    tap('#books .open')
    chapter(1,'合成试读首段')
    assert book_requests()==1
    capture('first')
    tap('#next')
    chapter(2,'合成续读段落')
    tap('#toc')
    room_wait("r.querySelectorAll('#panel[open] .chapters button').length===3")
    if p.dom('innerHeight') < initial[2]-100:
        back()  # Hide an IME that opened on the directory search field.
        room_wait("r.querySelector('#panel').open")
    capture('directory')
    back()
    room_wait("!r.querySelector('#panel').open")
    chapter(2,'合成续读段落')
    back()
    room_wait("r.querySelector('#library')?.getClientRects().length && r.querySelector('#query').value==='石頭記'")
    back()
    workbench()
    capture('returned')
    print('PASS synthetic body, next chapter, directory, Android Back to reader → library → same workbench',flush=True)
    click(entry)
    room_wait("r.querySelector('#resume .resume strong')?.textContent==='红楼梦'")
    capture('continue')
    tap('#resume .resume')
    chapter(2,'合成续读段落')
    assert book_requests()==2
    capture('resumed')
    tap('#back')
    tap('#return-home')
    workbench()
    assert not any(c['path'].startswith('/api/reading/drive') for c in p.fixture_calls())
    assert probe('resumed and returned')
    print('PASS session.drive=false, no reading drive request',flush=True)
    print('PASS reopened room, resumed chapter 2 on-device, returned by on-screen controls',flush=True)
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
    build='330' if reading else '329'
    wait(f"document.querySelector('meta[name=haoduoyu-web-build]')?.content==='{build}'")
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
        dpr=p.dom('devicePixelRatio')
        assert dpr==(2 if reading else 3)
        surface=(0,24*dpr,width*dpr,(24+height)*dpr)
        print('Using Pixel 6 synthetic viewport',surface,flush=True)
    assert surface,surface
    print('WebView',surface,p.dom('[innerWidth,innerHeight]'),flush=True)
    capture('entry')
    if reading:return check_reading()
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
    print('PASS Android 5.4.1 + web 329, date, system back, recording month, summary, transcript')
try:check()
except Exception as error:
    if reading:
        print('Reading failure',type(error).__name__,flush=True)
        try:
            if probe('failure'):
                capture('failure')
                print('Reading state',input_state(),flush=True)
        except Exception as diag:
            print('Reading failure while collecting diagnostic',type(diag).__name__,flush=True)
        try:
            print('Reading requests',[(c.get('agent','fixture'),c['method'],c['path'].split('?')[0],c.get('status','synthetic'))
                  for c in p.fixture_calls() if c['path'].startswith(('/api/reading/','/reading/'))])
        except Exception as diag:
            print('Reading failure collecting fixture calls',type(diag).__name__,flush=True)
        raise
    capture('failure')
    try:print('fixture page controls',p.dom("Array.from(document.querySelectorAll('.mobile-nav button,.mobile-nav a, .dj-calendar button, .rl-kind-tabs button')).filter(x=>x.getClientRects().length).map(x=>[x.className,x.dataset.nav,x.innerText.slice(0,16)]).slice(0,15)"))
    except Exception:pass
    raise
