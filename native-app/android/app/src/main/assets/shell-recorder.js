// Runs at document start in the trusted top frame. The website binds its grant
// through the existing lecture port. Keep the microphone in the service from tap one.
if (connected) (() => {
  const find = selector => document.querySelector(selector);
  const command = (action, fields = {}) => port.postMessage(JSON.stringify({type:'lecture', action, ...fields}));
  let owner, take, timer, selected, choosing, opening, confirmed = new Set();
  let stopAllowedAt = 0;
  let lastToggle;
  window.__recordingOwner = () => {
    try {
      const me = JSON.parse(localStorage.getItem('haoduoyu.session.v1'))?.me;
      return me?.login === true ? me.recordingScope : '';
    } catch { return ''; }
  };
  const clock = ms => new Date(ms).toISOString().slice(ms >= 3600000 ? 11 : 14, 19);
  const put = (element, text) => { if (element && element.textContent !== text) element.textContent = text; };
  function paint() {
    const button = find('.nav-record');
    if (!button || !take) return;
    button.classList.add('is-recording');
    const status = take.finishing ? '保存中' : take.paused ? '已暂停' : '录音中';
    let label = button.querySelector('.nav-record-status');
    if (!label) {
      label = document.createElement('span');
      label.className = 'nav-record-status';
      button.prepend(label);
    }
    put(label, status);
    put(button.querySelector('.nav-label'), clock(take.duration_ms));
    button.setAttribute('aria-label', status + ' ' + clock(take.duration_ms) + '，点按结束录音');
    let bar = find('#phone-pause');
    if (!bar) {
      bar = document.createElement('div');
      bar.id = 'phone-pause';
      bar.className = 'card';
      bar.style.cssText = 'position:fixed;z-index:52;bottom:calc(var(--mobile-nav-height,76px) + 10px + env(safe-area-inset-bottom));left:50%;transform:translateX(-50%);box-sizing:border-box;width:min(92vw,440px);padding:8px 12px;font-size:13px';
      // Keep the controls against the fixed bottom edge. Captions and the retry
      // action can reflow during a tap, before WebView hit-tests the click.
      bar.innerHTML = '<div style="display:flex;gap:8px;align-items:center">' +
        '<div id="phone-words" style="flex:1;min-width:0;white-space:pre-wrap;overflow-wrap:anywhere;max-height:22vh;overflow:auto;font-size:16px;line-height:1.6;margin:6px 0"></div>' +
        '<button type="button" class="btn" data-phone="retry-captions">重试转写</button></div>' +
        '<div style="display:flex;align-items:flex-end;gap:8px">' +
        '<div id="phone-level" aria-hidden="true" style="display:flex;align-items:center;gap:2px;height:20px;align-self:center;color:currentColor">' +
        '<i style="width:3px;height:2px;background:currentColor;border-radius:2px;transition:height .18s"></i>'.repeat(5) + '</div>' +
        '<span style="flex:1;min-width:0;align-self:center;overflow-wrap:anywhere"></span>' +
        '<button type="button" class="btn" data-phone="captions" aria-controls="phone-words" aria-expanded="true"></button>' +
        '<button type="button" class="btn" data-phone="pause"></button></div>';
      document.body.append(bar);
    }
    put(bar.querySelector('span'), take.tip || (take.paused ? '已存手机' : '可锁屏录音'));
    const bars = bar.querySelector('#phone-level').children;
    const height = take.paused || take.finishing ? 2 : Math.min(20, 2 + Math.sqrt(take.level || 0) / 2);
    for (let j = 0; j < bars.length - 1; j++) bars[j].style.height = bars[j + 1].style.height;
    bars[bars.length - 1].style.height = height + 'px';
    const pause = bar.querySelector('[data-phone=pause]');
    put(pause, take.paused ? '继续' : '暂停');
    pause.disabled = take.finishing;
    const toggle = bar.querySelector('[data-phone=captions]');
    const words = bar.querySelector('#phone-words');
    put(toggle, words.hidden ? '展开文字' : '收起文字');
    toggle.setAttribute('aria-expanded', String(!words.hidden));
    bar.querySelector('[data-phone=retry-captions]').style.display =
      words.hidden || take.paused || take.finishing || !take.captions?.unavailable ? 'none' : '';
    const text = take.captions?.text || '';
    const message = take.paused ? '已暂停' : take.captions?.unavailable
      ? '本机暂无法实时转写，原声继续录制' : take.captions?.recovering
      ? '正在恢复转写，原声继续录制' : !text ? '正在听，等待本机转写…' : '';
    const follow = words.scrollHeight - words.scrollTop - words.clientHeight < 24;
    put(words, [text, message].filter(Boolean).join('\n'));
    if (follow) words.scrollTop = words.scrollHeight;
  }
  function resetClock() {
    find('#phone-pause')?.remove();
    const button = find('.nav-record');
    if (!button || !take) return;
    button.classList.remove('is-recording');
    button.querySelector('.nav-record-status')?.remove();
    put(button.querySelector('.nav-label'), '录音');
    button.setAttribute('aria-label', '开始录音');
  }
  function ask(row, dropping = false) {
    let sheet = find('#phone-choice');
    if (!sheet) {
      sheet = document.createElement('div');
      sheet.id = 'phone-choice';
      document.body.append(sheet);
    }
    const kinds = [['note','随手记','碎碎念',row.parts === 1],['diary','日记','当天日记',row.parts <= 24],['long','长录音','录音库',true]];
    if (choosing?.id !== row.id) selected = kinds.find(k => k[3])[0];
    choosing = row;
    sheet.innerHTML = dropping
      ? '<div class="rl-backdrop"></div><div class="rl-dialog rl-drop" role="alertdialog"><h3>不要这段？</h3><p>删除后无法找回。</p><div class="rl-actions"><button class="btn" data-phone="cancel">取消</button><button class="btn rl-solid-danger" data-phone="discard">确认丢弃</button></div></div>'
      : '<div class="rl-backdrop"></div><div class="rl-sheet rl-entry rl-after" role="dialog" aria-modal="true"><div class="rl-grab"></div>' +
        '<div class="rl-sheet-head"><h2>' + (row.saved ? '录好了 · ' + clock(row.saved) : '未录到声音') + '</h2></div>' +
        (row.saved ? '<p class="rl-after-note">原声已存手机，选好种类后上传。</p><div class="rl-kinds">' +
          kinds.map(([mode,name,hint,ok]) => '<button class="rl-kind' + (mode === selected ? ' is-on' : '') +
            '" data-phone="kind" data-mode="' + mode + '" aria-pressed="' + (mode === selected) + '"' + (ok ? '' : ' disabled') +
            '><b>' + name + '</b><small>' + (ok ? hint : '分段过多') + '</small></button>').join('') + '</div>' : '') +
        '<div class="rl-after-acts"><button class="btn" data-phone="drop">丢弃</button>' +
        (row.saved ? '<button class="btn primary" data-phone="done">完成</button>' : '') + '</div></div>';
  }
  let pendingUploads = [], hintTimer;
  function hint(text) {
    let box = find('#phone-record-hint');
    if (!box) {
      box = document.createElement('div');
      box.id = 'phone-record-hint';
      box.className = 'card';
      box.setAttribute('role', 'status');
      box.style.cssText = 'position:fixed;z-index:55;bottom:calc(86px + env(safe-area-inset-bottom));left:50%;transform:translateX(-50%);width:max-content;max-width:92vw;padding:10px 14px;pointer-events:none';
      document.body.append(box);
    }
    put(box, text);
    clearTimeout(hintTimer);
    hintTimer = setTimeout(() => box.remove(), 3200);
  }

  // Keep the phone's queue outside the site's list. Website 177 hardcodes
  // phone rows as long recordings and may replace its entire list on refresh.
  function showUploads() {
    const body = find('#notes-recordings .rl-body');
    let panel = find('#phone-uploads');
    if (!pendingUploads.length || !body || owner !== window.__recordingOwner()) {
      panel?.remove();
      return;
    }
    const key = JSON.stringify(pendingUploads.map(row => [row.id, row.status_label, row.problem]));
    if (panel?.dataset.state === key) return;
    panel?.remove();
    panel = document.createElement('section');
    panel.id = 'phone-uploads';
    panel.dataset.state = key;
    panel.setAttribute('aria-label', '手机待传录音');
    for (const row of pendingUploads) {
      const card = document.createElement('div');
      card.className = 'card';
      card.dataset.id = row.id;
      card.style.cssText = 'display:flex;align-items:center;justify-content:space-between;gap:8px;padding:10px 12px;margin-bottom:8px';
      const label = document.createElement('span');
      label.textContent = (row.mode === 'note' ? '随手记' : '日记') + ' · ' + row.business_day +
        ' · ' + clock(row.duration_ms) + ' · ' + row.status_label;
      card.append(label);
      if (row.problem) {
        const retry = document.createElement('button');
        retry.type = 'button';
        retry.className = 'btn';
        retry.style.flex = 'none';
        retry.dataset.phone = 'retry';
        retry.textContent = '重试';
        card.append(retry);
      }
      panel.append(card);
    }
    body.before(panel);
  }

  function reset() {
    clearTimeout(timer);
    resetClock();
    owner = take = choosing = opening = null;
    stopAllowedAt = 0;
    lastToggle = null;
    confirmed.clear();
    pendingUploads = [];
    find('#phone-uploads')?.remove();
    find('#phone-record-hint')?.remove();
    find('#phone-choice')?.remove();
  }
  window.addEventListener('haoduoyu:lecture-reset', reset);
  if (typeof BroadcastChannel === 'function') {
    const login = new BroadcastChannel('haoduoyu-site-login');
    login.onmessage = event => {
      if (event.data === 'signed-out') { reset(); command('logout', {siteLoginLost:true}); }
    };
    window.addEventListener('pagehide', () => login.close(), {once:true});
  }
  window.addEventListener('storage', () => { if (owner && owner !== window.__recordingOwner()) reset(); });
  window.__phoneRecorder = snapshot => {
    if (!snapshot || snapshot.owner !== window.__recordingOwner() || find('#login-form')) { reset(); return; }
    if (owner && owner !== snapshot.owner) reset();
    owner = snapshot.owner;
    const rows = snapshot.rows;
    pendingUploads = rows.filter(row => !row.active && (row.mode === 'note' || row.mode === 'diary') &&
      (!row.site || row.problem));
    if (choosing && pendingUploads.some(row => row.id === choosing.id))
      hint('原声已留在手机，上传进度见录音库');
    showUploads();
    const active = rows.find(row => row.active);
    if (!active || active.id !== take?.id) {
      resetClock();
      // A restored paused draft already has sealed audio and no start gesture.
      // A new service may initially look paused with zero saved audio. Protect
      // that first snapshot too, even when startup outlasted the retry window.
      stopAllowedAt = active && !(active.paused && active.saved > 0) ? performance.now() + 600 : 0;
    }
    take = active;
    if (take) {
      opening = null;
      paint();
    }
    const pending = rows.find(row => !row.active && row.mode === 'pick');
    if (!pending) { choosing = null; find('#phone-choice')?.remove(); }
    else if (choosing?.id !== pending.id) ask(pending);
    // Website 177 assumes every phone row is a long recording. Only send those
    // cards to its renderer. Refresh the library when other modes reach the site.
    window.__haoduoyuLecture?.({...snapshot, rows:rows.filter(row => !row.active && row.mode === 'long')});
    if (rows.some(row => row.site && !confirmed.has(row.id)) && find('#notes-recordings .rl-list')) {
      const reload = document.createElement('button');
      reload.dataset.rlAction = 'reload';
      reload.hidden = true;
      document.body.append(reload);
      reload.click();
      reload.remove();
    }
    confirmed = new Set(rows.filter(row => row.site).map(row => row.id));
    clearTimeout(timer);
    if (!document.hidden && (take || rows.some(row => !row.site && !row.blocked && row.mode !== 'pick')))
      timer = setTimeout(() => command('snapshot'), take ? 500 : 2500);
  };
  // Android may synthesize a click after a short drag, even back on the key.
  // Record the entire gesture. Keyboard and accessibility clicks have no pointer.
  let press;
  function releaseBar() {
    if (!press?.bar) return;
    press.bar.style.bottom = press.bottom;
    press.bar = null;
  }
  window.addEventListener('blur', releaseBar);
  window.addEventListener('pointerdown', event => {
    if (!event.isPrimary) { if (press) press.cancelled = true; return; }
    releaseBar();
    const key = event.target.closest?.('.nav-record,[data-phone=pause]');
    press = {key, id:event.pointerId, x:event.clientX, y:event.clientY, take:take?.id, paused:take?.paused};
    const bar = key?.closest('#phone-pause');
    if (bar) {
      // The navigation inset can change during unlock. Keep the bottom edge
      // at the same viewport coordinate until WebView resolves this click.
      press.bar = bar;
      press.bottom = bar.style.bottom;
      bar.style.bottom = 'calc(100% - ' + bar.getBoundingClientRect().bottom + 'px)';
    }
  }, true);
  function track(event) {
    if (!press?.key || event.pointerId !== press.id) return;
    const rect = press.key.getBoundingClientRect();
    const x = event.clientX, y = event.clientY;
    if (event.type === 'pointercancel' || Math.hypot(x - press.x, y - press.y) > 8 ||
        x < rect.left || x >= rect.right || y < rect.top || y >= rect.bottom) press.cancelled = true;
    if (press.cancelled) releaseBar();
    else if (event.type === 'pointerup' && press.bar) {
      const ended = press;
      // A browser may suppress click altogether after a touch.
      setTimeout(() => { if (press === ended) releaseBar(); }, 500);
    }
  }
  for (const type of ['pointermove','pointerup','pointercancel']) window.addEventListener(type, track, true);
  window.addEventListener('click', event => {
    if (event.detail) releaseBar();
    const button = event.target.closest?.('[data-phone],.nav-record,[data-rl-action="lecture-start"]');
    if (!button) return;
    // Even before the first grant the website can paint a cached diary button.
    // Consume that gesture now. Never replay it after a later bind.
    event.preventDefault();
    event.stopImmediatePropagation();
    if (event.detail && press && (press.key || button.matches('.nav-record,[data-phone=pause]')) &&
        (press.key !== button || press.cancelled || press.take !== take?.id)) return;
    if (button.dataset.phone === 'pause' && event.detail && press && press.paused !== take?.paused) return;
    if (!owner || owner !== window.__recordingOwner()) {
      hint('录音还没准备好，请稍后再点一次');
      return;
    }
    const action = button.dataset.phone;
    if (action === 'captions' && take) {
      const words = find('#phone-words');
      words.hidden = !words.hidden;
      paint();
      if (!words.hidden) words.scrollTop = words.scrollHeight;
      return;
    }
    if (action === 'retry-captions' && take) {
      command('retry-captions', {id:take.id});
      return;
    }
    if (action === 'retry') {
      const id = button.closest('#phone-uploads [data-id]')?.dataset.id;
      if (pendingUploads.some(row => row.id === id && row.problem)) {
        button.disabled = true;
        command('retry', {id});
      }
      return;
    }
    if (action === 'pause' && take) {
      // A fast reply flips the button, a slow reply leaves it unchanged.
      // Guard both directions across redraws, without waiting for a reply to retry.
      const now = performance.now(), id = take.id;
      if (take.finishing || (lastToggle?.id === id && now < lastToggle.until)) return;
      command(take.paused ? 'resume' : 'pause', {id});
      lastToggle = {id, until:now + 500};
    } else if (choosing) {
      const id = choosing.id;
      if (action === 'kind') { selected = button.dataset.mode; ask(choosing); }
      if (action === 'drop' || action === 'cancel') ask(choosing, action === 'drop');
      if (action === 'discard') command('delete', {id});
      if (action === 'done') command('choose', {id, mode:selected});
    } else if (!action) {
      if (take) {
        if (!take.finishing && performance.now() >= stopAllowedAt) command('finish', {id:take.id});
      } else if (!opening && !find('.app-voice-button.is-recording,#rl-rec-layer,#rl-sheet-layer')) {
        const id = opening = crypto.randomUUID();
        find('#main audio')?.pause();
        command('start', {id});
        setTimeout(() => { if (opening === id) opening = null; }, 1500);
      }
    }
  }, true);
  document.addEventListener('DOMContentLoaded', () => {
    const css = [...document.styleSheets].find(s => s.href && new URL(s.href).origin === location.origin);
    css?.insertRule('.rl-lecture-entry{display:none!important}');
    new MutationObserver(() => {
      if (take && !find('.nav-record-status')) paint();
      if (pendingUploads.length && !find('#phone-uploads')) showUploads();
    })
      .observe(document.body, {childList:true, subtree:true});
  });
})();
