(() => {
  if (window !== top || location.origin !== 'https://haoduoyu.xyz') return false;
  if (!document.head || !document.body) return false;
  if (window.hdyRefreshPage) return true;
  const controls = 'button,summary,a[href],[role=tab],[role=button],[role=checkbox],input[type=checkbox],[data-action],[data-nav]';
  const routes = '[data-nav],[role=tab],[data-ai-daily-tab],[data-action=todo-panel]';
  const reduced = matchMedia('(prefers-reduced-motion: reduce)');
  const style = document.createElement('style');
  style.textContent = `
    html { -webkit-tap-highlight-color: transparent; overscroll-behavior: none }
    :is(${controls}) { touch-action: manipulation; user-select: none; -webkit-user-select: none;
      transition: filter 100ms ease-out }
    :is(${controls}):active { filter: brightness(.89) }
    input:not([type=checkbox]),textarea,[contenteditable=true] { user-select: text; -webkit-user-select:text }
    ::view-transition-old(root),::view-transition-new(root) { animation-duration: 175ms }
    #shell-network { position:fixed; inset:0 0 auto; height:2px; pointer-events:none;
      background:#a44e38; z-index:2147483647; animation:shell-progress 1.1s ease-in-out infinite }
    @keyframes shell-progress { from {transform:translateX(-85%)} to {transform:translateX(85%)} }
    @media(prefers-reduced-motion:reduce) { #shell-network {animation:none} }
  `;
  document.head.append(style);
  const bar = document.createElement('div');
  bar.id = 'shell-network';
  bar.hidden = true;
  document.body.append(bar);
  let pending = 0;
  const fetchSite = window.fetch;
  window.fetch = async function (...args) {
    const input = args[0];
    const url = new URL(input instanceof Request ? input.url : input, location.href);
    if (url.origin !== location.origin || !url.pathname.startsWith('/api/')) return fetchSite.apply(this, args);
    pending++;
    bar.hidden = false;
    try {
      const response = await fetchSite.apply(this, args);
      if (response.status >= 500) feedback?.postMessage('network-error');
      return response;
    } catch (error) {
      if (error.name !== 'AbortError') feedback?.postMessage('network-error');
      throw error;
    }
    finally { if (--pending === 0) bar.hidden = true; }
  };

  let feedback;
  window.addEventListener('message', event => {
    if (event.data === 'shell-feedback' && event.ports.length === 1 && (!event.source || event.source === window)) {
      feedback?.close();
      feedback = event.ports[0];
    }
  });
  function tap(event) { if (event.isTrusted) feedback?.postMessage('tap'); }
  document.addEventListener('submit', tap, true);
  document.addEventListener('change', event => {
    if (event.target.matches('input[type=checkbox]')) tap(event);
  }, true);

  function transition(update) {
    if (!reduced.matches && document.startViewTransition) document.startViewTransition(update);
    else {
      update();
      if (!reduced.matches) document.querySelector('#main')?.animate([{opacity:.82},{opacity:1}], 175);
    }
  }
  document.addEventListener('click', event => {
    if (!event.isTrusted || event.defaultPrevented || event.button !== 0) return;
    const target = event.target.closest(routes);
    if (!target) return;
    if (target.closest('.mobile-nav')) tap(event);
    event.preventDefault();
    event.stopImmediatePropagation();
    transition(() => { if (target.isConnected) target.click(); });
  }, true);

  let replaying = false;
  window.addEventListener('popstate', event => {
    if (replaying || !event.isTrusted) return;
    event.stopImmediatePropagation();
    transition(() => {
      replaying = true;
      try { window.dispatchEvent(new PopStateEvent('popstate', {state:event.state})); }
      finally { replaying = false; }
    });
  }, true);

  const edited = new Set();
  document.addEventListener('input', event => {
    if (event.target.matches('textarea,input:not([type]),input[type=text],input[type=search],[contenteditable=true]'))
      edited.add(event.target);
  }, true);
  document.addEventListener('submit', event => {
    for (const field of event.target.elements || []) edited.delete(field);
  }, true);
  window.hdyRefreshPage = () => {
    for (const field of edited) if (!field.isConnected) edited.delete(field);
    if (document.querySelector('#overlay > *,.popover,.is-recording,.is-transcribing,[role=dialog]') || !document.querySelector('.shell')) return;
    const params = new URLSearchParams(location.search);
    if (params.get('page') === 'todos' && !params.get('todo_panel')) {
      window.dispatchEvent(new Event('focus'));
      return;
    }
    if (edited.size || document.activeElement?.matches('input,textarea,[contenteditable=true]')) return;
    const refreshReview = document.querySelector('[data-review-action="refresh"]');
    if (refreshReview) {
      refreshReview.click();
      return;
    }
    const x = scrollX, y = scrollY;
    const main = document.querySelector('#main');
    const innerY = main?.scrollTop || 0;
    const route = location.href;
    // Use the website's current-route reader. Its popstate handler refreshes without adding history.
    window.dispatchEvent(new PopStateEvent('popstate', {state:history.state}));
    const page = document.querySelector('#page-content');
    if (!page || (!y && !innerY)) return;
    const restore = () => {
      if (page.getAttribute('aria-busy') === 'true') return;
      observer.disconnect();
      if (route !== location.href) return;
      window.scrollTo(x, y);
      if (main) main.scrollTop = innerY;
    };
    const observer = new MutationObserver(restore);
    observer.observe(page, {attributes:true, attributeFilter:['aria-busy']});
    restore();
    setTimeout(() => observer.disconnect(), 10000);
  };

  let start;
  function atTop(node) {
    for (; node instanceof Element; node = node.parentElement) if (node.scrollTop > 0) return false;
    return scrollY <= 0;
  }
  document.addEventListener('touchstart', event => {
    start = event.touches.length === 1 && atTop(event.target) &&
      !event.target.closest('input,textarea,[contenteditable],#overlay') ? event.touches[0] : null;
  }, {passive:true});
  document.addEventListener('touchcancel', () => { start = null; });
  document.addEventListener('touchend', event => {
    const end = event.changedTouches[0];
    if (start && !event.touches.length && atTop(event.target) &&
        end.clientY - start.clientY > 80 && Math.abs(end.clientX - start.clientX) < 40) window.hdyRefreshPage();
    start = null;
  }, {passive:true});
  return true;
})()
