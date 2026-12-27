"""Isolated Android emulator. Use the released application and project fixture only."""
import os,re,sys,time,json,subprocess
from datetime import date,timedelta
from pathlib import Path
from urllib.request import urlopen
import pwa_parity as p
reading=sys.argv[2:]==['--reading']
full_331=sys.argv[2:]==['--reading-diary-buddy']
diary_buddy=full_331 or sys.argv[2:]==['--diary-buddy']
apk_version='5.4.3' if full_331 else '5.4.1'
cold_screen=reading or diary_buddy
assert os.environ.get('GITHUB_ACTIONS')=='true'
assert p.sh('getprop ro.kernel.qemu').strip()=='1' or p.sh('getprop ro.boot.qemu').strip()=='1'
assert p.sh('getprop ro.hardware').strip() in ('ranchu','goldfish')
assert p.sh('getprop ro.build.version.sdk').strip()=='34'
p.OUT.mkdir(parents=True,exist_ok=True)
p.adb('reverse','tcp:8797','tcp:8797')
p.adb('install','-r',sys.argv[1],timeout=180)
package=p.sh('dumpsys package '+p.PKG)
assert 'versionName='+apk_version in package
if full_331:assert 'versionCode=50403 ' in package
# Same 360 dp width with the repository's lower pixel count from pwa_cold_start.py.
p.sh('wm size 720x1600' if cold_screen else 'wm size 1080x2400')
p.sh('wm density 320' if cold_screen else 'wm density 480')
p.sh(f'am start-activity -W -n {p.PKG}/{p.LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER --es {p.EXTRA} {p.HOST}')
ready_pid=None
def probe(stage):
    # Emit only resource counts and synthetic emulator state, never logcat or page contents.
    qemu=[row.split() for row in subprocess.check_output(['ps','-eo','comm=,stat=,rss='],text=True).splitlines()
          if row.strip().startswith(('qemu-system','emulator '))]
    mem=next(line.split()[1] for line in Path('/proc/meminfo').read_text().splitlines() if line.startswith('MemAvailable:'))
    counters=Path('/sys/fs/cgroup/memory.events')
    oom=[row for row in counters.read_text().splitlines() if row.startswith('oom_kill ')] if counters.exists() else []
    print('Emulator resource',stage,'QEMU state/RSS KiB',qemu,'free KiB',mem,oom,flush=True)
    phase='get-state'
    try:
        state=p.adb('get-state',timeout=10).strip()
        phase='pidof'
        pid=p.sh('pidof '+p.PKG,check=False,timeout=10).strip()
        phase='foreground'
        focused=p.PKG in p.sh('dumpsys window | grep mCurrentFocus',check=False,timeout=10)
        phase='keyboard'
        keyboard=p.sh('dumpsys input_method | grep mInputShown',check=False,timeout=10)
        print('Emulator device',stage,'adb',state,'pid',pid,'same pid',pid==ready_pid,
              'foreground',focused,'IME shown','mInputShown=true' in keyboard,flush=True)
        return state=='device' and bool(pid) and pid==ready_pid
    except Exception as error:
        print('Emulator device',stage,'adb unavailable at',phase,type(error).__name__,flush=True)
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
            print('WebView wait',type(error).__name__,'attempt',failures,'attached',bool(ready_pid),flush=True)
            # The WebView may still be starting before the first successful connection.
            # Later a lost control channel must not be reported as a focus timeout.
            if ready_pid:
                if not probe('wait') or failures>1 or isinstance(error,RuntimeError):
                    raise
                p.test_webview.socket.close()
                print('CDP reconnect once, same device and package process',flush=True)
        time.sleep(.35)
    raise AssertionError((expr,'connection errors',failures))
root="document.querySelector('dialog.reading-room[open] > .reading-host')?.shadowRoot"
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
    if diary_buddy and not room and not pt:
        # Allow an outgoing calendar body or a delayed layout pass to settle.
        time.sleep(.4)
        pt=p.visible_box(sel)
    assert pt,sel
    x,y,w,h=surface
    scale=(w-x)/p.dom('innerWidth')
    tx,ty=round(x+pt[0]*scale),round(y+pt[1]*scale)
    assert x<=tx<w and y<=ty<h,(sel,tx,ty,surface)
    if sel=='#query':
        print('Reading hit',input_state(),'surface',surface,'scale',scale,flush=True)
    print('tap',sel,tx,ty,flush=True)
    p.sh(f'input tap {tx} {ty}',timeout=12)
    print('Android input dispatched',sel,flush=True)
    time.sleep(.85)
def capture(name):
    Path('validation/pwa-parity/'+name+'.png').write_bytes(subprocess.check_output(['adb','exec-out','screencap','-p'],timeout=12))
    print('Screen',name,flush=True)
def check_reading():
    global ready_pid
    ready_pid=p.sh('pidof '+p.PKG,timeout=5).strip()
    assert ready_pid==p.test_webview.pid and probe('entry')
    entry='.mobile-bar .reading-entry'
    wait(f"window.HaoduoyuApp?.version==='{apk_version}' && document.querySelector('#todo-main')?.getClientRects().length")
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
                  f"r.querySelector('#text .kicker')?.textContent.split(' · 选字后')[0]==='第 {number} / 3 节' && "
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
    print(f'PASS actual APK {apk_version}, web {334 if full_331 else 330}, 43 titles, 石頭記 → 红楼梦, no body prefetch',flush=True)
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
def check_summary_fullscreen():
    time.sleep(.35)
    bounds=p.dom("""(() => {
      const modal = document.querySelector('.modal-backdrop:has(#weekly,#monthly) .modal');
      const r=modal.getBoundingClientRect();
      return [r.x,r.y,r.width,r.height,innerWidth,innerHeight,modal.scrollWidth<=modal.clientWidth];
    })()""")
    x,y,w,h,vw,vh,fits=bounds
    print('Summary modal and viewport, fits',bounds,flush=True)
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

# 331: keep the reading walkthrough available separately. Use the installed shell's
# Back dispatcher, not a direct call to the web router or to history.back().
def android_back():
    p.sh('input keyevent KEYCODE_BACK',timeout=12)
    time.sleep(.85)

def visible(selector):
    wait('document.querySelector('+json.dumps(selector)+')?.getClientRects().length')

def check_revisit():
    with urlopen(p.HOST+'/__fixture',timeout=5) as response:
        fixture=json.load(response)
    assert fixture['synthetic'] and fixture['origin']==p.HOST
    last_week=str(date.fromisoformat(fixture['day'])-timedelta(days=7))
    older=fixture['anniversary']
    assert older[4:]==fixture['day'][4:] and older<last_week
    visible('.dj-memory-head[aria-expanded=false]')
    visible('.dj-day.is-today')
    assert p.dom("!document.querySelector('.dj-memory-story')")
    def read_older():
        return any('/drive-archive/diaries/texts?' in c['path'] and 'revisit-'+older in c['path']
                   and c['status']==200 for c in p.fixture_calls())
    assert not read_older()
    capture('diary-collapsed')
    click('.dj-memory-head')
    def preview(day,phrase):
        visible('.dj-memory-head[aria-expanded=true]')
        visible('.dj-memory-points [aria-pressed=true][data-date="'+day+'"]')
        selector='.dj-memory-story[data-date="'+day+'"] .dj-memory-preview'
        wait("document.querySelector("+json.dumps(selector)+")?.innerText.includes("+json.dumps(phrase)+")")
    preview(last_week,'合成上周日记')
    assert p.dom("document.querySelector('.dj-memory-points [aria-pressed=true]').innerText.trim()==='上周'")
    capture('diary-last-week')
    click('.dj-memory-points [data-date="'+older+'"]')
    preview(older,'桥边的白鹭')
    assert read_older()
    # Move off the top with an actual drag when the month contains enough rows.
    if p.dom('document.scrollingElement.scrollHeight-innerHeight>100'):
        p.sh('input swipe 330 1030 330 890 620')
        time.sleep(.8)
        assert p.dom('scrollY>0')
    position="[scrollY,document.querySelector('.dj-memory-story').getBoundingClientRect().top]"
    before=p.dom(position)
    capture('diary-anniversary')
    click('.dj-memory-story')
    visible('.dj-back')
    wait("document.querySelector('.dj-read')?.innerText.includes('桥边的白鹭飞走了')")
    capture('diary-detail')
    android_back()
    preview(older,'桥边的白鹭')
    time.sleep(.4)
    after=p.dom(position)
    print('Diary scroll and story top before/after Back',before,after,flush=True)
    assert all(abs(a-b)<8 for a,b in zip(before,after))
    capture('diary-return')
    click('.dj-memory-head')
    visible('.dj-memory-head[aria-expanded=false]')
    assert p.dom("!document.querySelector('.dj-memory-story')")
    print('PASS collapsed → last week → anniversary → full diary → Back to same selection and position → collapse',flush=True)

def summary(selector,kind,phrase,shot):
    visible(selector+' .dj-bookmark')
    assert p.dom('document.querySelectorAll('+json.dumps(selector+' .dj-bookmark path')+').length')==(2 if kind=='monthly' else 1)
    click(selector)
    visible('#'+kind)
    wait("document.querySelector('#"+kind+"')?.innerText.includes("+json.dumps(phrase)+")")
    if kind=='monthly':
        assert p.dom("!document.querySelector('#monthly').innerText.includes('五月旧稿') && !document.querySelector('#monthly button,#monthly textarea')")
    check_summary_fullscreen()
    capture(shot)
    android_back()
    wait("!document.querySelector('#"+kind+"')")
    visible(selector)
    print('PASS',shot,'correct full-screen content and Android Back',flush=True)

def check_calendar():
    click('.dj-top [data-dj=calendar]')
    click('.dj-calendar-title')
    click('.dj-calendar-title')
    click('.dj-decade [data-value="2026"]')
    may='.dj-months [data-value="5"]'
    month_tag='.dj-month-tag[data-month="2026-05"]'
    month_text='这个月学会了折纸船'
    week_tag='.dj-week-tag[data-week="2026-05-04"]'
    week_text='五月第一周，沿湖散步'
    sunday='.dj-days [data-value="2026-05-10"]'
    click(may)
    def may_visible():
        wait("!document.querySelector('.dj-calendar-body[inert]') && document.querySelector('.dj-calendar-title')?.innerText.includes('2026 年 5 月')")
        visible(sunday)
        visible('.dj-period '+month_tag)
        visible('.dj-days '+week_tag)
        # Same score on initial open, after year/month changes and on Back from detail.
        visible(sunday+'[data-points="8"] .dj-rating')
        assert p.dom("""(() => {
            const grid=document.querySelector('.dj-days');
            const rated=grid.querySelector('[data-value="2026-05-10"] .dj-rating');
            const blank=grid.querySelector('[data-value="2026-05-06"]');
            return rated.innerText.trim()==='8' && !blank.hasAttribute('data-points') && !blank.querySelector('.dj-rating')
              && document.querySelector('.dj-calendar .dj-stats > div:last-child b')?.textContent==='8.00';
        })()"""),'Incorrect archive score, unscored day or monthly average'
    may_visible()
    # A week tag now sits inside its Sunday cell. Verify both hit regions independently.
    hit=p.dom("""(() => {
        const grid=document.querySelector('.dj-days'), day=grid.querySelector('[data-value="2026-05-10"]');
        const tag=day.nextElementSibling, cell=day.getBoundingClientRect(), mark=tag.getBoundingClientRect();
        const label=day.querySelector('span').getBoundingClientRect(),rating=day.querySelector('.dj-rating').getBoundingClientRect();
        const widths=Array.from(grid.querySelectorAll('button[data-value]'),b=>b.getBoundingClientRect().width);
        return {columns:getComputedStyle(grid).gridTemplateColumns.split(' ').length,spread:Math.max(...widths)-Math.min(...widths),
          week:tag.dataset.week,inside:mark.x>=cell.x && mark.y>=cell.y && mark.right<=cell.right+.5 && mark.bottom<cell.bottom,
          target:Math.min(mark.width,mark.height),date:[label.left+1,label.right-1,label.left+label.width/2].every(x=>
            document.elementFromPoint(x,label.top+label.height/2)?.closest('button')===day),
          score:document.elementFromPoint(rating.left+rating.width/2,rating.top+rating.height/2)?.closest('button')===day,
          overflow:grid.closest('.dj-calendar').scrollWidth-grid.closest('.dj-calendar').clientWidth};
    })()""")
    print('May Sunday hit test',hit,flush=True)
    assert hit['columns']==7 and hit['spread']<1 and hit['overflow']<=1
    assert hit['week']=='2026-05-04' and hit['target']>=24 and hit['inside'] and hit['date']
    assert hit['score'],hit
    capture('may-calendar')
    summary('.dj-days '+week_tag,'weekly',week_text,'sunday-week')
    summary('.dj-period '+month_tag,'monthly',month_text,'month-tag')
    click('.dj-calendar-title')
    wait("!document.querySelector('.dj-calendar-body[inert]') && document.querySelectorAll('.dj-months button[data-value]').length===12")
    capture('year')
    summary('.dj-month-cell '+month_tag,'monthly',month_text,'year-tag')
    click(may)
    may_visible()
    print('PASS month → year → May with both bookmarks',flush=True)
    click('.dj-period [data-value=prev]')
    wait("document.querySelector('.dj-calendar-title')?.innerText.includes('2026 年 4 月')")
    crossing='.dj-days .dj-week-tag[data-week="2026-04-27"]'
    visible(crossing)
    assert p.dom("!document.querySelector('.dj-calendar .dj-month-tag')")
    summary(crossing,'weekly','四月末到五月初','april-crossing')
    click('.dj-period [data-value=next]')
    may_visible()
    day_y='document.querySelector('+json.dumps(sunday)+').getBoundingClientRect().y'
    before=p.dom(day_y)
    click(sunday+' span')
    wait("document.querySelector('.dj-read')?.innerText.includes('合成周日日记')")
    until=time.monotonic()+10
    while not any(c.get('noSeparateScore') for c in p.fixture_calls()):
        if time.monotonic()>=until:raise AssertionError('Missing empty daily score from the local Worker')
        time.sleep(.2)
    wait("""document.querySelector('[data-meta="2026-05-10"] .dj-pts b')?.textContent==='8'""")
    capture('sunday-diary')
    android_back()
    may_visible()
    visible(sunday+'[aria-pressed=true]')
    after=p.dom(day_y)
    assert abs(before-after)<8,(before,after)
    capture('sunday-return')
    android_back()
    wait("!document.querySelector('.dj-calendar')")
    visible('.dj-picked[data-date="2026-05-10"]')
    wait("""document.querySelector('.dj-picked[data-date="2026-05-10"] .t em')?.textContent.trim()==='8 分'""")
    print('PASS empty daily score, archive 8 retained in detail, calendar and list, May average 8.00, unscored day blank',flush=True)
    print('PASS Sunday date opens distinct diary, Back → selected calendar day → list',before,after,flush=True)
    summary('.dj-tl [data-dj=monthly][data-month="2026-05"]','monthly',month_text,'list-month')
    summary('.dj-tl [data-dj=weekly][data-week="2026-05-04"]','weekly',week_text,'list-week')


def buddy_layout(stage):
    metrics=p.dom("""(() => {
        const rect=s=>{
            const el=document.querySelector(s),b=el.getBoundingClientRect();
            return {x:b.x,y:b.y,right:b.right,bottom:b.bottom,height:b.height,
                    hit:el.contains(document.elementFromPoint(b.x+b.width/2,b.y+b.height/2)),overflow:el.scrollWidth-el.clientWidth};
        };
        const top=['.buddy-chat-head .site-back','#buddy-chat-tab-aya','#buddy-chat-tab-erha','#buddy-direct-select','#buddy-chat-more'].map(rect);
        const head=rect('.buddy-chat-head'),log=rect('#buddy-chat-log'),form=rect('#buddy-chat-form'),nav=rect('.mobile-nav');
        const row=['.buddy-chat-text','.buddy-chat-mic','#buddy-model-select','.buddy-chat-send'].map(rect);
        const visible=s=>[...document.querySelectorAll(s)].filter(e=>e.getClientRects().length).length;
        return {viewport:visualViewport.height,nav:nav.height,head:head.height,chat:log.height,scroll:scrollY,
          overflow:Math.max(head.overflow,form.overflow,document.documentElement.scrollWidth-innerWidth,rect('#buddy-direct > label > span').overflow),
          single:visible('.site-back')===1 && !visible('.mobile-bar,#page-header,.buddy-hero,.buddy-entry'),
          controls:top.every((b,i)=>b.hit && b.height>=34 && b.y>=head.y && b.bottom<=head.bottom && (!i || b.x>=top[i-1].right)),
          tappable:row.map(b=>b.hit),fits:log.y>=head.bottom && log.bottom<=row[0].y+1 && (!nav.height || form.bottom<=nav.y+1)
            && row[3].bottom<=visualViewport.height+visualViewport.offsetTop+1};
    })()""")
    print('Buddy layout',stage,metrics,flush=True)
    return (metrics['single'] and metrics['controls'] and metrics['head']<=64 and
            metrics['chat']>=36 and metrics['fits'] and all(metrics['tappable']) and
            metrics['overflow']<=1 and not metrics['scroll'])

def ime_shown():
    return 'mInputShown=true' in p.sh('dumpsys input_method | grep mInputShown',timeout=10)

fixed_drafts={'aya':'合成阿雅草稿，留在本机','erha':'合成二哈草稿，明天再读'}

def check_compact_buddy():
    entry='.mobile-bar .buddy-entry'
    field='.buddy-chat-text:not([readonly])'
    aya,erha=fixed_drafts['aya'],fixed_drafts['erha']
    def chat(role,draft):
        message='合成阿雅消息' if role=='aya' else '合成二哈消息'
        visible('#buddy-chat-tab-'+role+'[aria-selected=true]')
        visible('#buddy-chat-form[data-who="agent-'+role+'"] '+field)
        wait("document.querySelector('#buddy-chat-log')?.innerText.includes("+json.dumps(message)+")")
        visible('#buddy-chat-form .buddy-chat-send:enabled')
        wait("document.querySelector('.buddy-chat-text')?.value==="+json.dumps(draft))
    def return_to_diary():
        visible('#diary[data-mode=list]')
        visible(entry)
        assert p.dom("!document.querySelector('#buddy-chat')")
    def enter_chat():
        # The diary centers its selected day. Its top bar scrolls with the list.
        visible(entry)
        position="[scrollY,document.querySelector('.mobile-bar .buddy-entry img').getBoundingClientRect().top]"
        print('Diary scroll and buddy icon top before positioning',p.dom(position),flush=True)
        for _ in range(3):
            if p.dom('scrollY<=1'):break
            p.sh('input swipe 330 540 330 1160 460')
            time.sleep(.8)
        print('Diary scroll and buddy icon top at entry',p.dom(position),flush=True)
        image_ready(entry+' img','/buddy-thumb-2.webp')
        click(entry)
    enter_chat()
    chat('aya','')
    for role in ('aya','erha'):
        image_ready('#buddy-chat-tab-'+role+' img','/buddy-avatar-'+role+'.webp')
    compact=buddy_layout('open')
    capture('buddy-compact')
    if compact:print('PASS real buddy entry, single compact header and hit targets',flush=True)
    height=p.dom('visualViewport.height')
    click(field)
    wait("document.activeElement.matches('.buddy-chat-text') && visualViewport.height<"+str(height-80))
    assert ime_shown()
    # The emulator IME has no Chinese dictionary. Insert only into the Android-focused
    # textarea through the existing loopback WebView test bridge. Never press Send.
    p.web_command('Input.insertText',{'text':aya})
    chat('aya',aya)
    keyboard=buddy_layout('keyboard')
    capture('buddy-keyboard')
    android_back()
    wait('visualViewport.height>='+str(height-4))
    assert not ime_shown()
    chat('aya',aya)
    print('PASS actual Android keyboard opened, draft entered, Back hid only the keyboard',flush=True)
    click('#buddy-chat-tab-erha')
    chat('erha','')
    if not p.dom("document.activeElement.matches('.buddy-chat-text')"):
        click(field)
    wait("document.activeElement.matches('.buddy-chat-text')")
    p.web_command('Input.insertText',{'text':erha})
    chat('erha',erha)
    capture('buddy-erha')
    for role,draft in [('aya',aya),('erha',erha),('aya',aya)]:
        click('#buddy-chat-tab-'+role)
        chat(role,draft)
    if ime_shown():
        android_back()
        wait('visualViewport.height>='+str(height-4))
    chat('aya',aya)
    print('PASS distinct Aya and Erha messages and unsent drafts survive repeated tab switches',flush=True)
    click('#buddy-chat-more')
    visible('#buddy-chat-menu:not([hidden]) .reading-entry')
    capture('buddy-menu')
    android_back()
    wait("document.querySelector('#buddy-chat-menu')?.hidden")
    chat('aya',aya)
    android_back()
    return_to_diary()
    enter_chat()
    chat('aya',aya)
    capture('buddy-reentered')
    click('.buddy-chat-head .site-back')
    return_to_diary()
    print('PASS Back dismisses menu → chat → diary, reopening restores draft, header Back returns to diary',flush=True)
    assert compact and keyboard,('Buddy layout with IME hidden, shown',compact,keyboard)
    print('PASS chat controls remain visible and hittable with keyboard shown',flush=True)

def check_update_entry():
    # After returning to the diary, verify the actual injected
    # update controls in the released app, without starting any download.
    trigger='.mobile-bar .mobile-settings-trigger'
    visible(trigger)
    for _ in range(4):
        if p.dom('scrollY<=1'):break
        p.sh('input swipe 330 540 330 1160 460')
        time.sleep(.8)
    click(trigger)
    about='[data-action="settings-tab"][data-tab="about"]'
    visible(about)
    assert '关于与更新' in p.dom('document.querySelector('+json.dumps(about)+').innerText')
    click(about)
    # On narrow screens the metadata lives on a hidden page heading.
    wait("!!document.querySelector('#page-header[data-settings-tab=about]')")
    visible('[data-client-slot=about] #android-update-settings')
    update='#android-update-settings'
    wait("document.querySelector('#android-update-settings [data-version]')?.textContent==="+json.dumps(apk_version))
    assert p.dom("document.querySelector('#android-update-settings h2')?.textContent")=='应用更新'
    button=update+' [data-update]'
    visible(button)
    assert p.dom('document.querySelector('+json.dumps(button)+').textContent')=='检查更新'
    assert p.visible_box(button)
    capture('about-update-543')
    print('PASS released app Settings, About, app update card, installed version',apk_version,'Check updates reachable without tap',flush=True)

def onscreen_text(selector,expected):
    # Require rendered, unobscured text at the screenshot position, including on 360 dp screens.
    wait("""((el,text)=>{
        if(!el || el.innerText.trim()!==text || (el.clientWidth && el.scrollWidth>el.clientWidth+1))return false;
        const r=el.getBoundingClientRect();
        return r.width>0 && r.height>0 && r.top>=0 && r.left>=0 && r.bottom<=innerHeight+1 && r.right<=innerWidth+1 &&
            el.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}) &&
            el.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));
    })(document.querySelector("""+json.dumps(selector)+"),"+json.dumps(expected)+")")

def check_ai_resources():
    tab='[data-action="settings-tab"][data-tab="ai"]'
    click(tab)
    wait("!!document.querySelector('#page-header[data-settings-tab=ai]')")
    resources='#ai-key-settings [data-ai-provider=openai] .ai-resources'
    paused='#ai-feature-settings [data-ai-feature-row=body]'
    def center(selector):
        visible(selector)
        p.dom('document.querySelector('+json.dumps(selector)+").scrollIntoView({block:'center',behavior:'instant'})")
        time.sleep(.4)
    center(resources)
    api=resources+' > div:first-child'
    cli=resources+' > div:last-child'
    onscreen_text(api+' > b','API 赠额')
    onscreen_text(api+' > span:first-of-type','每月参考 $8')
    onscreen_text(api+' > span:last-child','待核实 · 余额和有效期未知')
    onscreen_text(cli+' > b','CLI 订阅')
    onscreen_text(cli+' > span','直聊已连接 · 自动使用待核实')
    assert p.dom("!(/已核实余额|已确认不会额外扣款/).test(document.querySelector("+json.dumps(resources)+").innerText)")
    capture('333-ai-unverified')
    center(paused)
    onscreen_text(paused+' h3','身体小结')
    onscreen_text(paused+' .ai-now.is-warn','自动选用已暂停 · CLI 直聊没有自动使用的费用凭据')
    assert not p.dom('!!document.querySelector('+json.dumps(paused+' .ai-order')+')')
    capture('333-ai-paused')
    print('PASS API gift remains unverified, CLI connectivity alone cannot cover cost, automatic mode paused',flush=True)

def pick_conversation(selector,label):
    # Exercise the actual WebView native picker. Never tap the chat form or a Send control.
    click(selector)
    option=p.find_node(p.ui_nodes(),label)
    assert option is not None,('Missing native conversation option',label)
    left,top,right,bottom=p.bounds(option)
    assert 0<=left<right<=720 and 0<=top<bottom<=1600
    p.tap((left+right)//2,(top+bottom)//2)
    time.sleep(.85)

def check_home_buddy():
    entry='.mobile-bar .buddy-entry'
    names={'aya':'阿雅','erha':'二哈'}
    samples={
        'aya':[('Codex','Aster-1','最高','idle','合成提问：花市在哪？','合成近况：花市在南岸。'),
               ('Codex','Aster-2','高','busy','合成提问：花市几点开？','合成近况：花市八点开。')],
        'erha':[('Claude','Pine-1','持续','busy','合成提问：书店在哪？','合成近况：书店在北桥。'),
                ('Claude','Pine-2','中','idle','合成提问：书店几点关？','合成近况：书店六点关。')]}
    tab='#buddy-chat-tab-'
    summary='#buddy-model .buddy-home-info > summary'
    def conversation(who,draft,lines):
        visible('#buddy-chat-form[data-who="'+who+'"] .buddy-chat-text:not([readonly])')
        wait("document.querySelector('.buddy-chat-text')?.value==="+json.dumps(draft))
        wait("document.querySelector('#buddy-chat-log')?.innerText.includes("+json.dumps(lines[-1][1])+")")
        if ime_shown():
            android_back()
            assert not ime_shown()
        # Compare the full conversation, not just the last bubble. The site and the
        # sealed sample share one question id, which must appear exactly once.
        actual=p.dom("""[...document.querySelectorAll('#buddy-chat-log .buddy-chat-msg')].map(row=>
            [row.classList.contains('me')?'me':'buddy',row.querySelector('.buddy-chat-bubble').innerText.trim()])""")
        assert actual==lines,('Wrong or duplicate messages',who,len(actual))
        for role,text in lines:
            onscreen_text('#buddy-chat-log .buddy-chat-msg.'+role+' .buddy-chat-bubble',text)
    def fixed(who,shot):
        conversation('agent-'+who,fixed_drafts[who],[['buddy','合成'+names[who]+'消息']])
        visible('#buddy-model-select')
        assert p.dom("document.querySelector('#buddy-model .buddy-model-pick > span').innerText.startsWith('固定 · ')")
        assert p.visible_box('#buddy-model-select')
        capture(shot)
    def home(who,round_no,inspect=True):
        provider,model,effort,state,question,answer=samples[who][round_no-1]
        conversation(who,'',[['me',question],['buddy',answer]])
        selected=tab+who+'[aria-selected=true][data-who='+who+'][data-state='+state+']'
        onscreen_text(selected+' small','在办' if state=='busy' else '主聊天')
        onscreen_text(summary+' > span',model)
        onscreen_text(summary+' > small','· '+effort)
        assert p.dom("!document.querySelector('#buddy-home-select,#buddy-model-select,#buddy-model select,#buddy-model button')")
        assert p.visible_box('#buddy-direct-select') and p.visible_box(summary)
        if not inspect:return
        shot='333-home-'+who+'-'+str(round_no)
        capture(shot)
        click(summary)
        card='.buddy-home-info[open] .buddy-home-card'
        onscreen_text(card+' strong',names[who]+' · Orca 主聊天')
        onscreen_text(card+' p',provider+' · '+model+'\n推理强度 · '+effort)
        hint='请到 Orca 打开'+names[who]+'的主聊天调整。上方「模型直连」只打开独立对话。'
        assert p.dom("""((el,hint)=>{
            const r=el.getBoundingClientRect();
            return el.innerText.includes(hint) && !el.querySelector('button,select,input,a') &&
              el.scrollHeight<=el.clientHeight+1 && r.top>=0 && r.left>=0 && r.right<=innerWidth+1 &&
              r.bottom<=document.querySelector('.buddy-home-info summary').getBoundingClientRect().top+1;
        })(document.querySelector('.buddy-home-card'),"""+json.dumps(hint)+")")
        capture(shot+'-orca')
        click(summary)
        wait("!document.querySelector('.buddy-home-info[open]')")
    def leave():
        click('.buddy-chat-head .site-back')
        wait("!document.querySelector('#buddy-chat')")
        visible(entry)
    click(entry)
    # Discovery after the original agent-only walkthrough must keep the pinned draft.
    fixed('aya','333-pinned-draft')
    for who in names:
        click(tab+who+'[data-who='+who+']')
        home(who,1)
    for who in names:
        click('#buddy-chat-more')
        pick_conversation('#buddy-history-select',names[who]+' · 固定助手记录')
        fixed(who,'333-fixed-'+who)
    assert p.dom("document.querySelectorAll('#buddy-direct-select option[value^=cli-]').length===6")
    pick_conversation('#buddy-direct-select','Claude · Opus')
    conversation('cli-opus','',[['buddy','合成直聊：独立记录']])
    assert p.dom("document.querySelector('#buddy-direct-select').value==='cli-opus' && !document.querySelector('.buddy-home-info')")
    capture('333-direct')
    click(tab+'aya[data-who=aya]')
    home('aya',1,inspect=False)
    print('PASS separate fixed drafts, native history and direct chat, both home snapshots and Orca-only guidance',flush=True)
    leave()
    click(entry)
    home('aya',2)
    click(tab+'erha[data-who=erha]')
    home('erha',2)
    click(tab+'aya[data-who=aya]')
    home('aya',2,inspect=False)
    leave()
    assert p.dom("""Object.keys(localStorage).filter(k=>k.startsWith('hdy-buddy-chat:'))
        .every(k=>!(/合成近况|合成提问|Aster-|Pine-/).test(localStorage.getItem(k)))""")
    print('PASS reopened with changed models, efforts, activity and sealed messages, no stale or duplicate rows',flush=True)

READER_ASK='/api/v1/buddy/chat/reader'

def check_companion():
    """334: the reading companion, on its own synthetic book, with real Android touches."""
    problems=[]
    entry='.mobile-bar .reading-entry'
    title,first_chapter='浮生六记','第一回 雨后小院'
    sentence,rest='霁，是雨停以后天色转晴。','檐下的水滴慢慢停了。'
    thought='雨停了，心里也亮起来。合成感悟，还没保存'
    quote_label,question_label,thought_label='书中原文','我的问题','我的感悟'
    panel="r.querySelector('.companion[open]')"
    def js(expr):
        return p.dom('(r=>'+expr+')('+root+')')
    def room_wait(expr):
        wait('((r)=>r && ('+expr+'))('+root+')')
    def named(label,within='.companion[open]'):
        return "[...r.querySelectorAll("+json.dumps(within+' button')+")].find(n=>n.textContent==="+json.dumps(label)+" && n.getClientRects().length)"
    def field(label):
        return "[...r.querySelectorAll('.companion[open] label')].find(n=>n.firstChild?.textContent==="+json.dumps(label)+")?.querySelector('textarea')"
    def screen(pt):
        x,y,w,h=surface
        scale=(w-x)/p.dom('innerWidth')
        spot=round(x+pt[0]*scale),round(y+pt[1]*scale)
        assert x<=spot[0]<w and y<=spot[1]<h,(pt,spot,surface)
        return spot
    def tap(expr,name):
        # Controls in the panel have no ids. Find them by label, then touch their real hit target.
        until=time.monotonic()+12
        pt=None
        while not pt and time.monotonic()<until:
            pt=js("""(el=>{
                if(!el || el.disabled || !el.getClientRects().length)return null;
                const center=()=>{
                    const b=el.getBoundingClientRect(),x=b.left+b.width/2,y=b.top+b.height/2;
                    return el.contains(r.elementFromPoint(x,y)) ? [x,y] : null;
                };
                const now=center();
                if(now)return now;
                el.scrollIntoView({block:'center',behavior:'instant'});
                return center();
            })("""+expr+')')
            if not pt:time.sleep(.3)
        assert pt,('No reachable control',name)
        x,y=screen(pt)
        print('tap',name,x,y,flush=True)
        p.sh(f'input tap {x} {y}',timeout=12)
        time.sleep(.85)
    def in_view(expr):
        # Fully inside both the panel and the visible page, and hittable, without scrolling to it.
        return js("""(el=>{
            const d=el?.closest('dialog').getBoundingClientRect(),b=el?.getBoundingClientRect();
            if(!b?.height)return null;
            const inside=b.top>=Math.max(d.top,0)-1 && b.bottom<=Math.min(d.bottom,visualViewport.height)+1 && b.left>=-1 && b.right<=innerWidth+1;
            return {top:b.top,bottom:b.bottom,panel:[d.top,d.bottom],viewport:visualViewport.height,
                shown:inside && el.contains(r.elementFromPoint(b.left+b.width/2,b.top+b.height/2))};
        })("""+expr+')')
    def writes():
        return [c for c in p.fixture_calls() if c['method']!='GET' and c['path']!='/api/v1/todo-carry']
    def session_checks():
        return sum(c['path']=='/api/reading/session' for c in p.fixture_calls())
    def chapter(number):
        room_wait("!r.querySelector('#reader').hidden && r.querySelector('#current').textContent==="+json.dumps(title)+
                  " && !r.querySelector('#reader-companion').disabled && "
                  f"r.querySelector('#text .kicker')?.textContent.split(' · 选字后')[0]==='第 {number} / 3 节'")
    def place():
        # Wait for the fling and the page's own delayed progress save to finish.
        time.sleep(1.2)
        read="[r.querySelector('#text .kicker').textContent.split(' · 选字后')[0],r.querySelector('#percent').textContent,r.querySelector('#viewport').scrollTop]"
        before=js(read)
        until=time.monotonic()+8
        while time.monotonic()<until:
            time.sleep(.4)
            now=js(read)
            if now==before:return now
            before=now
        raise AssertionError(('Reader still scrolling',before))
    def same_place(expected,stage):
        actual=place()
        print('Reading place',stage,expected,actual,flush=True)
        assert actual[:2]==expected[:2] and abs(actual[2]-expected[2])<4,(stage,expected,actual)
    def drafts():
        return p.dom("Object.keys(localStorage).filter(k=>k.startsWith('hdy-reader-draft:')).length")
    def hide_keyboard():
        assert ime_shown()
        android_back()
        wait('visualViewport.height>='+str(height-4))
        assert not ime_shown()
    def write_thought():
        tap(field(thought_label),thought_label)
        wait('visualViewport.height<'+str(height-80))
        room_wait('r.activeElement==='+field(thought_label))
        p.web_command('Input.insertText',{'text':thought})
        room_wait(field(thought_label)+'?.value==='+json.dumps(thought))
        hide_keyboard()
    def thought_kept():
        room_wait("!r.querySelector('[data-checking]') && "+field(thought_label)+'?.value==='+json.dumps(thought))
        assert js(panel+'.getClientRects().length>0')
    def leave_app():
        p.sh('input keyevent KEYCODE_HOME')
        until=time.monotonic()+15
        while p.PKG in p.sh('dumpsys window | grep mCurrentFocus',check=False):
            assert time.monotonic()<until,'Application stayed in the foreground'
            time.sleep(.4)
        time.sleep(2)
    def return_to_app():
        # The launcher icon intent, without the fixture extra, so the page is not reloaded.
        p.sh(f'am start-activity -W -n {p.PKG}/{p.LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER')
        until=time.monotonic()+15
        while p.PKG not in p.sh('dumpsys window | grep mCurrentFocus',check=False):
            assert time.monotonic()<until,'Application did not return to the foreground'
            time.sleep(.4)
        time.sleep(1.2)
        assert p.sh('pidof '+p.PKG).strip()==ready_pid
        assert p.dom('performance.timeOrigin')==document

    click('.mobile-nav [data-nav="todos"]')
    visible('#todo-main')
    height,document=p.dom('[visualViewport.height,performance.timeOrigin]')
    assert not any(c['path']==READER_ASK for c in p.fixture_calls())
    before=len(writes())
    click(entry)
    room_wait("r.querySelectorAll('#books .open').length===43 && !r.querySelector('#query').disabled")
    click('#query',room=True)
    room_wait("r.activeElement===r.querySelector('#query')")
    p.web_command('Input.insertText',{'text':title})
    click('#search button',room=True)
    room_wait("r.querySelectorAll('#books .open').length===1 && r.querySelector('#books .open strong').innerText==="+json.dumps(title))
    wait('visualViewport.height>='+str(height-4))
    click('#books .open',room=True)
    chapter(1)

    # Real long presses. Android selects the word at the caret position nearest to the finger, so the
    # right half of a one-character word already belongs to the comma after it. Record what happens.
    selected="((s)=>s?.rangeCount?s.getRangeAt(0).toString():'')(r.getSelection?.()||window.getSelection())"
    selections="""(show=>({shadow:r.getSelection?show(r.getSelection()):'unsupported',window:show(getSelection())}))(
        s=>s&&{type:s.type,count:s.rangeCount,text:s.rangeCount?s.getRangeAt(0).toString().slice(0,40):''})"""
    p.dom("""(() => {
        window.__touchLog=[];
        const start=performance.now();
        for(const name of ['touchstart','touchend','touchcancel','contextmenu','selectionchange','scroll','resize'])
            window.addEventListener(name,event=>{
                const node=event.composedPath()[0],row=[name,Math.round(performance.now()-start),node.nodeName||'window'];
                if(['touchstart','touchend','contextmenu'].includes(name)){
                    const at=event.changedTouches?.[0]||event;
                    row.push(at.clientX,at.clientY);
                }
                window.__touchLog.push(row);
                setTimeout(()=>{if(event.defaultPrevented)row.push('prevented');},0);
            },{capture:true,passive:true});
        return true;
    })()""")
    def letter(paragraph,index):
        return js("""((node,i)=>{
            const range=document.createRange();range.setStart(node,i);range.setEnd(node,i+1);
            const b=range.getBoundingClientRect();return [b.left,b.top,b.right,b.bottom];
        })(r.querySelectorAll('#text p')["""+str(paragraph)+'].firstChild,'+str(index)+')')
    def popups():
        # Selection handles and the floating toolbar are separate system windows. Names and frames only.
        found=[]
        for block in p.sh('dumpsys window windows',check=False).split('Window #')[1:]:
            head=block.split('\n',1)[0]
            frame=re.search(r'\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]',block)
            if 'PopupWindow' in head and frame:found.append([int(n) for n in frame.groups()])
        return found
    def press(paragraph,index,fraction,hold=900):
        left,top,right,bottom=letter(paragraph,index)
        point=[left+(right-left)*fraction,(top+bottom)/2]
        x,y=screen(point)
        hit=js("""(el=>el&&[el.nodeName,el.textContent.slice(0,14),getComputedStyle(el).userSelect])(r.elementFromPoint("""+f'{point[0]},{point[1]}))')
        before=js(selections)
        scroll=js("r.querySelector('#viewport').scrollTop")
        p.dom('(window.__touchLog.length=0,true)')
        began=time.monotonic()
        p.sh(f'input swipe {x} {y} {x} {y} {hold}',timeout=12)
        held=round((time.monotonic()-began)*1000)
        until=time.monotonic()+4
        text=''
        while not text and time.monotonic()<until:
            time.sleep(.3)
            text=js(selected)
        time.sleep(.6)
        text=js(selected)
        print('Long press',json.dumps({'char':[paragraph,index,fraction],'box':[left,top,right,bottom],'css':point,'screen':[x,y],
            'hit':hit,'hold':hold,'commandMs':held,'before':before,'after':js(selections),
            'scroll':[scroll,js("r.querySelector('#viewport').scrollTop")],'popups':popups(),
            'events':p.dom('window.__touchLog.slice(0,24)')},ensure_ascii=False),flush=True)
        return text
    def clear_selection():
        left,top,right,bottom=letter(2,8)
        x,y=screen([(left+right)/2,(top+bottom)/2])
        p.sh(f'input tap {x} {y}')
        room_wait('!'+selected)
        time.sleep(.6)
    def long_press():
        text=press(0,0,.25)
        if '霁' not in text:
            capture('334-press-failed')
            for spot in ((0,0,.25,1800),(1,3,.25,900)):press(*spot)
        assert '霁' in text and len(text)<=4 and text in sentence,('Unexpected long press selection',text)
        return text
    # The exact middle is where the first walkthrough pressed. Print it, whichever side it lands on.
    middle=press(0,0,.5)
    capture('334-press-middle')
    clear_selection()
    word=long_press()
    print('Long press in the middle selected',middle or 'nothing','and in the left part',word,flush=True)
    capture('334-long-press')
    # Drag the end handle by three characters. Aim at its real window, else just below the selection.
    left,top,right,bottom=letter(0,len(word)-1)
    end=screen([right,bottom])
    handles=[f for f in popups() if f[2]-f[0]<160 and f[3]-f[1]<160 and f[0]-8<=end[0]<=f[2]+8 and abs(f[1]-end[1])<40]
    spots=[((f[0]+f[2])//2,(f[1]+f[3])//2) for f in sorted(handles,key=lambda f:-f[0])[:1]]
    spots+=[screen([right+dx,bottom+dy]) for dx,dy in ((11,11),(6,16))]
    distance=round(3*(right-left)*(surface[2]-surface[0])/p.dom('innerWidth'))
    longer=word
    for x,y in spots:
        p.sh(f'input swipe {x} {y} {x+distance} {y} 800',timeout=12)
        time.sleep(.8)
        longer=js(selected)
        print('Handle drag from',(x,y),'by',distance,'end of selection',end,'selected',longer,'handle windows',handles,flush=True)
        if longer!=word:break
    assert longer.startswith(word) and len(longer)>len(word) and (sentence+rest).startswith(longer),('Selection handle did not extend',longer)
    chapter(1)
    capture('334-handle')
    # Clear it by touching another paragraph, then select the one character again.
    clear_selection()
    word=long_press()
    click('#reader-companion',room=True)
    room_wait(field(quote_label)+'?.value==='+json.dumps(word))
    assert js(field(quote_label)+'.readOnly') and js(field(thought_label)+".value===''")
    assert js(panel+'.scrollWidth<='+panel+'.clientWidth')
    capture('334-panel')
    print('PASS real long press, end handle extends the selection, companion button takes the selected text',word,flush=True)

    question='「'+word+'」怎么读、什么意思、在这句里怎么讲？'
    tap(named('查字'),'查字')
    room_wait(field(question_label)+'?.value==='+json.dumps(question)+' && !'+named('发送问题')+'?.disabled')
    send=in_view(named('发送问题'))
    print('Send button after lookup',send,flush=True)
    capture('334-lookup')
    assert send and send['shown'],send
    model="r.querySelector('.companion-ask select')"
    assert js(model+".value==='cli-astra' && "+model+'.options.length===2')
    summary="r.querySelector('.companion-preview summary')"
    assert js(summary+'.textContent')=='将发送：所在句子和这个问题'
    assert js("!r.querySelector('.companion-preview').open && "+panel+".innerText.includes('不使用 API')")

    # Read-only record of what the page is told about pointers and in which order things happen.
    def pointers(stage):
        print('Pointer media',stage,json.dumps(p.dom("""(()=>{
            const on=q=>matchMedia(q).matches;
            return {coarse:on('(pointer:coarse)'),fine:on('(pointer:fine)'),anyCoarse:on('(any-pointer:coarse)'),
                anyFine:on('(any-pointer:fine)'),hoverNone:on('(hover:none)'),maxTouchPoints:navigator.maxTouchPoints};
        })()""")),flush=True)
    def input_devices():
        # Device names and source classes of this disposable emulator, nothing else.
        found,name=[],None
        for line in p.sh('dumpsys input',check=False,timeout=15).splitlines():
            device=re.match(r'\s*Device (-?\d+): (.+)',line)
            if device:name=device.group(2).strip()
            sources=re.match(r'\s*Sources: (.+)',line)
            if sources and name:
                found.append([name,sources.group(1).strip()])
                name=None
        return found
    js("""((input,panel)=>{
        const log=window.__keyLog=[],start=performance.now();
        const note=(name,event)=>{
            const node=event?.composedPath?.()[0],row={at:Math.round(performance.now()-start),name,
                on:node===input?'question':node?.nodeName||'window',question:r.activeElement===input,
                panel:panel.clientHeight,top:panel.scrollTop,view:visualViewport.height,inner:innerHeight};
            if(event?.pointerType)row.pointer=event.pointerType;
            if(log.length<60)log.push(row);
        };
        const options={capture:true,passive:true};
        for(const name of ['focus','blur','click','pointerdown','touchstart','touchmove','touchend','wheel','scroll'])
            panel.addEventListener(name,event=>note(name,event),options);
        window.addEventListener('resize',()=>{note('window resize');requestAnimationFrame(()=>note('frame after resize'));},options);
        visualViewport.addEventListener('resize',()=>note('visualViewport resize'),options);
        return true;
    })("""+field(question_label)+','+panel+')')
    def key_events(stage):
        print('Keyboard events',stage,flush=True)
        for row in p.dom('window.__keyLog.splice(0)'):print('  ',json.dumps(row,ensure_ascii=False),flush=True)
    print('Input devices',json.dumps(input_devices(),ensure_ascii=False),flush=True)
    pointers('before the tap')

    tap(field(question_label),question_label)
    wait('visualViewport.height<'+str(height-80))
    assert ime_shown()
    room_wait('r.activeElement==='+field(question_label))
    def with_keyboard():
        # Wait until the resized panel stops moving before judging it.
        last=None
        for _ in range(12):
            time.sleep(.5)
            now=[in_view(field(question_label)),in_view(named('发送问题')),js('(d=>[d.scrollTop,d.clientHeight,d.scrollHeight])('+panel+')')]
            if now==last:return now
            last=now
        raise AssertionError(('Panel still moving with the keyboard',last))
    shown=with_keyboard()
    print('Question and send with the Android keyboard',shown,flush=True)
    pointers('with the keyboard')
    key_events('site code')
    capture('334-keyboard')
    if all(box and box['shown'] for box in shown[:2]):
        print('PASS question field and send button visible and tappable above the Android keyboard',flush=True)
    else:
        # Still a failure, raised at the end of the walkthrough. Collect evidence, then check the later steps.
        problems.append(AssertionError(('Question or send button hidden behind the Android keyboard',shown)))
        # Diagnostic only, never a pass. Same start, same real tap, but trusting the actual touch, not media queries.
        hide_keyboard()
        js('((d,q)=>{q.blur();d.scrollTop='+str(shown[2][0])+';return true;})('+panel+','+field(question_label)+')')
        js("""((input,action,panel)=>{
            const {signal}=window.__keyProbe=new AbortController(),options={signal,passive:true};
            let touched=false,moved=false;
            const show=()=>{
                if(!touched)return;
                requestAnimationFrame(()=>{
                    if(signal.aborted||moved||!input.isConnected||input.getRootNode().activeElement!==input)return;
                    for(const node of [action,input])node.scrollIntoView({block:'nearest'});
                });
            };
            panel.addEventListener('pointerdown',e=>{touched=e.pointerType!=='mouse';},{...options,capture:true});
            input.addEventListener('focus',()=>{moved=false;show();},options);
            input.addEventListener('click',()=>{moved=false;},options);
            for(const type of ['touchmove','wheel'])panel.addEventListener(type,()=>{moved=true;},options);
            for(const target of [window,visualViewport])target.addEventListener('resize',show,options);
            return true;
        })("""+field(question_label)+','+named('发送问题')+','+panel+')')
        p.dom('(window.__keyLog.length=0,true)')
        tap(field(question_label),question_label)
        wait('visualViewport.height<'+str(height-80))
        print('Diagnostic only, touch based version',with_keyboard(),'keyboard shown',ime_shown(),flush=True)
        key_events('touch based version')
        capture('334-keyboard-probe')
        p.dom('(window.__keyProbe.abort(),true)')
    hide_keyboard()
    assert js(field(question_label)+'.value')==question

    tap(summary,'将发送')
    preview=js("r.querySelector('.companion-preview[open] p').textContent")
    for part in ('书名：'+title,'章节：'+first_chapter,sentence,'问题：'+question):
        assert part in preview,('Missing from preview',part)
    assert rest not in preview and '合成随笔' not in preview and '\\n' not in preview
    capture('334-preview')
    assert not any(c['path']==READER_ASK and c['method']!='GET' for c in p.fixture_calls()),'Sent before the owner tapped send'
    tap(named('发送问题'),'发送问题')
    answer="r.querySelector('.companion-answer')"
    room_wait(answer+"?.textContent.includes('这是合成回答，只供走查。')")
    time.sleep(.5)
    text=js(answer+'.textContent')
    assert text.startswith('AI 整理 · Codex · GPT-6.3 Astra · ') and '（北京时间）\n「霁」读 jì' in text,text
    sent=[c for c in p.fixture_calls() if c['path']==READER_ASK and c['method']!='GET']
    assert len(sent)==1 and sent[0].get('op')=='ask' and sent[0]['text']==preview,('Preview differs from the sent text',len(sent))
    assert js(field(quote_label)+'.value')==word and js(field(thought_label)+'.value')==''
    shown=in_view(answer)
    print('Answer position',shown,flush=True)
    capture('334-answer')
    assert shown and shown['shown'],shown
    print('PASS lookup, exact preview, one send by the owner, answer after a pending receipt',flush=True)

    tap(named('存为笔记'),'存为笔记')
    room_wait("r.querySelectorAll('.companion[open] article').length===1")
    note=js("[r.querySelector('article blockquote').textContent,...[...r.querySelectorAll('.companion[open] article p')].map(n=>n.textContent)]")
    assert note==[word,'我的问题 · '+question,text],note
    source="r.querySelector('.companion[open] .companion-source')"
    assert js(source+'.textContent')=='《'+title+'》 · 沈复 · '+first_chapter
    assert drafts()==0
    capture('334-note')
    print('PASS answer saved as one local note with its question, source and model time',flush=True)

    # Tick the shared-notes box, review, then cancel. Nothing may leave the device.
    count=len(writes())
    agree="r.querySelector('.companion[open] article input[type=checkbox]')"
    assert js('!'+agree+'.checked && '+named('预览入库')+'.disabled')
    tap(agree,'选入生活碎碎念')
    room_wait(agree+'.checked && !'+named('预览入库')+'.disabled')
    tap(named('预览入库'),'预览入库')
    confirm="r.querySelector('.companion-confirm')"
    room_wait(confirm+"?.innerText.includes('确认将以下内容存进生活碎碎念？')")
    assert js(confirm+".innerText.includes('《"+title+"》')")
    capture('334-confirm')
    tap(named('取消','.companion-confirm'),'取消')
    room_wait('!'+confirm)
    time.sleep(1.5)
    assert len(writes())==count and not any('/note-entries' in c['path'] for c in writes()),'Cancelled note still wrote'
    assert js(agree+'.checked && !'+panel+".innerText.includes('已入库')")
    print('PASS ticking, reviewing and cancelling leaves no write request',flush=True)
    android_back()
    room_wait('!'+panel)
    chapter(1)

    # Read on, jump to the note's source, then return to the same place.
    click('#next',room=True)
    chapter(2)
    p.sh('input swipe 360 1150 360 750 700')
    here=place()
    room_wait("r.querySelector('#viewport').scrollTop>60 && r.querySelector('#viewport').scrollTop<r.querySelector('#viewport').scrollHeight-r.querySelector('#viewport').clientHeight-20")
    capture('334-before-source')
    click('#reader-companion',room=True)
    room_wait(field(quote_label)+"?.value===''")
    tap(named('本书笔记'),'本书笔记')
    tap(source,'笔记出处')
    chapter(1)
    located="r.querySelector('#text p[data-located]')"
    room_wait('!'+panel+' && '+located+'?.textContent.startsWith('+json.dumps(sentence)+") && r.querySelector('#return-position')?.getClientRects().length && r.querySelector('#continue-here')?.getClientRects().length")
    capture('334-source')
    click('#return-position',room=True)
    chapter(2)
    room_wait("r.querySelector('#review-location').hidden")
    same_place(here,'after the source')
    capture('334-source-return')
    click('#back',room=True)
    room_wait("r.querySelectorAll('#books .open').length===1 && r.querySelector('#books .open').getClientRects().length")
    click('#books .open',room=True)
    chapter(2)
    same_place(here,'reopened from saved progress')
    print('PASS note source opens the original paragraph, return button and saved progress unchanged',flush=True)

    # An unsaved thought survives the background, then an offline return that locks the room.
    click('#reader-companion',room=True)
    room_wait(field(quote_label)+"?.value===''")
    write_thought()
    assert drafts()==1
    capture('334-draft')
    checks=session_checks()
    leave_app()
    return_to_app()
    thought_kept()
    assert session_checks()>checks,'The page never noticed the background'
    capture('334-draft-foreground')
    print('PASS unsaved thought intact after Home and return, same document',flush=True)
    leave_app()
    p.set_network(False)
    try:
        return_to_app()
        # The room cannot confirm the sign-in offline, so it covers all book and note text.
        room_wait("r.querySelector('#library.locked')?.innerText.includes('请先登录好多鱼，再打开书房')")
        assert js('!'+panel+" && !r.querySelector('#reading-app').textContent.includes("+json.dumps(thought)+')')
        assert drafts()==1
        capture('334-draft-offline')
    finally:
        p.set_network(True)
    click('#library.locked button',room=True)
    wait("!document.querySelector('dialog.reading-room') && document.querySelector('#todo-main')?.getClientRects().length")
    assert p.dom('performance.timeOrigin')==document
    click(entry)
    room_wait("r.querySelector('#resume .resume strong')?.textContent==="+json.dumps(title)+" && !r.querySelector('#shelf-companion').disabled")
    click('#resume .resume',room=True)
    chapter(2)
    same_place(here,'after the offline return')
    click('#reader-companion',room=True)
    thought_kept()
    assert js(panel+".innerText.includes('已恢复本机草稿')")
    capture('334-draft-restored')
    print('PASS offline return locks the room, the same unsaved thought is restored after reconnecting',flush=True)
    # Discard only this synthetic draft before leaving.
    android_back()
    tap(named('放弃修改','.companion-confirm'),'放弃修改')
    room_wait('!'+panel)
    assert drafts()==0
    click('#back',room=True)
    click('#return-home',room=True)
    wait("!document.querySelector('dialog.reading-room') && document.querySelector('#todo-main')?.getClientRects().length")
    mine=writes()[before:]
    assert [(c['method'],c['path'],c.get('op')) for c in mine]==[('POST',READER_ASK,'ask')],[(c['method'],c['path']) for c in mine]
    assert not any(c['path'].startswith('/api/reading/drive') for c in p.fixture_calls())
    print('PASS one synthetic question is the only companion write',flush=True)
    return problems

def companion_state():
    # Synthetic text and positions only, to explain a stopped companion step.
    try:
        print('Companion state',json.dumps(p.dom("""(r=>r?{
            selection:r.getSelection?.()?.toString(),current:r.querySelector('#current')?.textContent,
            kicker:r.querySelector('#text .kicker')?.textContent,scroll:r.querySelector('#viewport')?.scrollTop,
            locked:!!r.querySelector('#library.locked'),checking:!!r.querySelector('[data-checking]'),
            panel:r.querySelector('.companion[open]')?.innerText.slice(0,700),
            fields:[...r.querySelectorAll('.companion[open] textarea')].map(n=>n.value.slice(0,80)),
            drafts:Object.keys(localStorage).filter(k=>k.startsWith('hdy-reader-draft:')).length
        }:'no room')("""+root+')'),ensure_ascii=False),'online',p.dom('navigator.onLine'),flush=True)
        print('Companion requests',[(c['method'],c['path'].split('?')[0],c.get('status'),c.get('op')) for c in p.fixture_calls()[-14:]],flush=True)
    except Exception as error:print('Companion state unavailable',type(error).__name__,flush=True)

def check_notes_and_reports():
    # App + real packaged web code, isolated worker. All writes for these samples happened before boot.
    visible('#tp-list-priority .tp-timer[aria-label="开始专注：花市挑一束花"]')
    visible('#tp-list-priority .tp-star[aria-pressed="true"]')
    link='#tp-list-priority [data-note-origin-for] button'
    visible(link)
    capture('332-star')
    click(link)
    wait("document.querySelector('.nw-sheet .nw-original mark')?.textContent==='今天去花市挑一束花。'")
    capture('332-original')
    android_back()
    wait("!document.querySelector('#overlay .nw-sheet')")
    click('.mobile-nav [data-nav="notes"]')
    progress='#notes-entry-list [data-nw-progress]'
    visible(progress)
    wait("document.querySelector('#notes-entry-list [data-nw-progress]')?.innerText==='待办 0/2'")
    click(progress)
    wait("document.querySelectorAll('#notes-entry-list .nw-inline .nw-task').length===2")
    assert p.dom("document.querySelector('#notes-entry-list .nw-inline').innerText.includes('给朋友寄书')")
    capture('332-note')
    click(progress)
    click('#notes-entry-list [data-note-actions-for]:has([data-nw-progress]) button[data-nw-source]:not([data-nw-mode])')
    visible('#overlay [data-nw-doc] [data-nw-select]')
    assert p.dom("!document.querySelector('#overlay [data-nw-check]:checked')")
    capture('332-phrases')
    android_back()
    wait("!document.querySelector('#overlay .nw-sheet')")
    # The native recorder takes a bottom slot. Daily reports are then under More.
    if p.dom("!!document.querySelector('.mobile-nav [data-nav=ai-reports]')?.getClientRects().length"):
        click('.mobile-nav [data-nav=ai-reports]')
    else:
        click('.mobile-bar .module-menu > summary')
        click('.mobile-bar .module-menu [data-nav=ai-reports]')
    visible('[data-ai-row] summary')
    assert p.dom("document.querySelectorAll('[data-ai-row]').length===1 && !document.querySelector('[data-ai-row][open]')")
    click('[data-ai-row] summary')
    wait("document.querySelector('[data-ai-row][open] .ai-report-markdown')?.innerText.includes('整理了三条阅读心得')")
    capture('332-report')
    click('[data-ai-range]')
    wait("document.querySelectorAll('[data-ai-row]').length===2 && document.querySelector('#ai-reports').innerText.includes('上月书店走访')")
    capture('332-months')
    click('[data-ai-daily-tab="weekly"]')
    visible('.ai-weekly-note')
    assert p.dom("document.querySelector('.ai-weekly-note').innerText.includes('二哈')")
    capture('332-weekly')
    click('.mobile-nav [data-nav="todos"]')
    visible('#todo-main')
    assert not any(c['method']!='GET' and c['path'].startswith(('/api/v1/ideas/organize','/api/v1/todos/plan',
        '/api/v1/ai-reports','/api/v1/review/reports','/api/v1/note-entries')) for c in p.fixture_calls())
    print('PASS 332 focus shortcut, two tasks, exact quote, note picker, daily read, submission across months and weekly note',flush=True)

def check_331():
    global ready_pid
    ready_pid=p.sh('pidof '+p.PKG,timeout=5).strip()
    assert ready_pid==p.test_webview.pid and probe('334')
    wait(f"window.HaoduoyuApp?.version==='{apk_version}' && document.querySelector('#todo-main')?.getClientRects().length")
    chrome,width,dpr=p.dom(r"[navigator.userAgent.match(/Chrome\/[0-9.]+/)?.[0],innerWidth,devicePixelRatio]")
    assert chrome.startswith('Chrome/113.') and width==360 and dpr==2,(chrome,width,dpr)
    assert p.sh('wm size').strip().endswith('720x1600') and p.sh('wm density').strip().endswith('320')
    print('PASS Android',apk_version,'API 34 WebView',chrome,'720x1600 360dp web 334 loopback',flush=True)
    if full_331:
        # Reading returns to this same workbench before the original diary and buddy path.
        check_reading()
        check_notes_and_reports()
    click('.mobile-nav [data-nav="diary"]')
    visible('#diary[data-mode=list]')
    print('PASS entered diary via mobile navigation',flush=True)
    errors,problems=[],[]
    for test in (check_revisit,check_calendar,check_compact_buddy):
        try:
            test()
        except Exception as error:
            errors.append(error)
            print('FAIL',test.__name__,type(error).__name__,flush=True)
            if not probe(test.__name__):raise
            capture('failure-'+test.__name__)
            print('Controls at failure',p.dom("""(() => ({
                mode:document.querySelector('#diary')?.dataset.mode, memory:document.querySelector('.dj-memory-head')?.ariaExpanded,
                calendar:!!document.querySelector('.dj-calendar'),weekly:!!document.querySelector('#weekly'),monthly:!!document.querySelector('#monthly'),
                buddy:document.querySelector('#buddy-chat')?.dataset.who,menu:document.querySelector('#buddy-chat-menu')?.hidden,
                input:document.activeElement.matches('.buddy-chat-text'),viewport:[innerWidth,innerHeight,visualViewport.height]
            }))()"""),flush=True)
            # A diary assertion must not prevent collecting independent chat evidence.
            if test!=check_compact_buddy:
                for _ in range(3):
                    if p.dom("!document.querySelector('#weekly,#monthly,.dj-calendar,.dj-back')"):break
                    android_back()
    if full_331 and not errors:check_update_entry()
    # Keep the original walkthrough strictly GET-only, including both draft checks.
    assert not any(c['method']!='GET' and c['path'].startswith(('/api/v1/buddy','/api/v1/auth/buddy-chat-devices',
                   '/api/v1/assistant/monthly','/api/v1/assistant/weekly','/api/v1/daily-scores')) for c in p.fixture_calls())
    if full_331 and not errors:
        check_ai_resources()
        check_home_buddy()
        try:problems=check_companion()
        except Exception:
            companion_state()
            raise
    calls=p.fixture_calls()
    required=['/api/v1/assistant/weekly','/api/v1/assistant/monthly','/api/v1/buddy/chat/agent-aya','/api/v1/buddy/chat/agent-erha']
    if full_331:required.extend(['/api/v1/ai-providers','/api/v1/buddy/chat','/api/v1/buddy/chat/cli-opus'])
    for path in required:
        reads=[c for c in calls if c['path'].split('?')[0]==path and c['method']=='GET' and c.get('status',200)==200]
        print('Loopback reads',path,len(reads),flush=True)
        if not reads:errors.append(AssertionError('No successful read '+path))
    # Deny every non-GET device API call except validated, single-use synthetic home reads.
    # This also covers buddy sends, grants, AI settings, scores, summaries and Drive.
    views={(f'/api/v1/buddy/chat/{who}/home',n):[] for who in ('aya','erha') for n in (1,2)}
    questions=0
    for c in calls:
        if c['method']=='GET':continue
        # The todo page has carried unfinished items forward on its own for months. The fixture denies that write.
        if c['method']=='POST' and c['path']=='/api/v1/todo-carry' and c.get('status')==405:continue
        # The single reader question is the only synthetic send. The fixture accepted its exact fields.
        if (full_331 and c['method']=='POST' and c['path']==READER_ASK and c.get('synthetic') is True and
                c.get('status')==200 and c.get('op')=='ask'):
            questions+=1
            continue
        key=(c['path'],c.get('round'))
        valid=(full_331 and c['method']=='POST' and key in views and c.get('synthetic') is True and
               c.get('status')==200 and c.get('op') in ('start','read'))
        assert valid,('Unexpected device request',c['method'],c['path'].split('?')[0])
        views[key].append(c['op'])
    if full_331 and not errors:
        for key,ops in views.items():
            assert ops and ops==['start','read']*(len(ops)//2),(key,ops)
            print('PASS sealed synthetic home round trips',key,len(ops)//2,flush=True)
        assert questions==1,('Reader questions',questions)
    assert p.dom('location.origin')==p.HOST and probe('334 finish')
    print('PASS one synthetic reader question, no other buddy, note, authorization, AI, Drive, summary or score writes from device',flush=True)
    if errors or problems:raise ExceptionGroup('Web 334 Android walkthrough',errors+problems)

def check():
    global surface
    wait("location.origin==='http://127.0.0.1:8797' && document.querySelector('.mobile-nav .library-link')")
    build='334' if diary_buddy else '330' if reading else '329'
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
        assert dpr==(2 if cold_screen else 3)
        surface=(0,24*dpr,width*dpr,(24+height)*dpr)
        print('Using Pixel 6 synthetic viewport',surface,flush=True)
    assert surface,surface
    print('WebView',surface,p.dom('[innerWidth,innerHeight]'),flush=True)
    capture('entry')
    if reading:return check_reading()
    if diary_buddy:return check_331()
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
    check_summary_fullscreen()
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
    check_summary_fullscreen()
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
    if diary_buddy:
        if probe('334 failure'):capture('failure')
        raise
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
