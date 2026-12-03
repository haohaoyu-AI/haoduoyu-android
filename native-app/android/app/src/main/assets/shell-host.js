// Android transfers a private port to this main frame for the current navigation.
(() => {
  const receive = event => {
    if (event.source || event.ports.length !== 1) return;
    window.removeEventListener("message", receive);
    const port = event.ports[0];
    const send = data => port.postMessage(JSON.stringify(data));
    const root = document.documentElement;
    const colors = () => send({
      status: document.querySelector('meta[name="theme-color"]')?.content,
      nav: getComputedStyle(root).getPropertyValue("--color-nav-solid").trim()
    });
    // Touching a panel switches lists. The website focuses its input after the async
    // list read; keep navigation focus on the tab until the user touches a field.
    let touchedTab;
    document.addEventListener("pointerdown", event => {
      touchedTab = event.pointerType === "touch" && event.target.closest(".todo-page-tab");
      root.toggleAttribute("data-apk-touch", event.pointerType === "touch");
    }, true);
    document.addEventListener("keydown", () => { touchedTab = null; }, true);
    document.addEventListener("focusin", event => {
      if (touchedTab && event.target.matches("#todo-future-text,#todo-text,#todo-template-text,#todo-calendar-month-input")) {
        document.querySelector(".todo-page-tab[aria-current=page]")?.focus({preventScroll:true});
      }
    }, true);

    // Android WebView can retain :hover after a tap. Reuse the website's selected
    // colour, and leave room for its date badge with Android's wider CJK glyphs.
    const sheet = [...document.styleSheets].find(sheet => sheet.href && new URL(sheet.href).origin === location.origin);
    if (sheet) {
      sheet.insertRule("html[data-apk-touch] .todo-page-tabs .todo-page-tab[aria-current=page]:hover{color:var(--site-accent)!important}");
      sheet.insertRule("@media (max-width:767px){#todo-future .daily-todo-main>.todo-future-due{margin-left:4px}}");
    }
    // Return to the website's full-height editor placement after the keyboard closes.
    // A manual scroll or a new gesture supersedes the original opening position.
    let placement;
    document.addEventListener("pointerdown", event => {
      placement = event.target.closest("[data-notes-action=new]")
        ? {height:innerHeight, top:scrollY, shrank:false} : null;
    }, true);
    document.addEventListener("touchmove", () => { placement = null; }, {passive:true});
    window.addEventListener("resize", () => {
      const p = placement;
      if (!p) return;
      if (innerHeight < p.height - 80) p.shrank = true;
      if (!p.shrank || innerHeight < p.height - 1) return;
      placement = null;
      requestAnimationFrame(() => {
        const card = document.querySelector("#notes-composer");
        if (!card?.contains(document.activeElement)) return;
        const rect = card.getBoundingClientRect();
        const bottom = innerHeight - (parseFloat(getComputedStyle(root).scrollPaddingBottom) || 0);
        if (rect.height < bottom) scrollTo(0, Math.max(0, Math.min(p.top, rect.top + scrollY), rect.bottom + scrollY - bottom));
      });
    });

    colors();
    new MutationObserver(colors).observe(root, {attributes:true, attributeFilter:["data-skin"]});

    let draft = event.data;
    if (!draft) return;
    let field;
    const restore = () => {
      const input = document.querySelector("#todo-text");
      if (!draft || !input?.getClientRects().length || input === field || (input.value && input.value !== draft)) return;
      field = input;
      input.value = draft;
      input.dispatchEvent(new Event("input", {bubbles:true}));
    };
    restore();
    const rows = () => document.querySelectorAll("#todo-items li[data-id]");
    let submitted;
    // The site chooses the date and title. Remember the proposal the owner confirms,
    // including confirmation via Enter, without parsing dates or opening another list.
    const rememberProposal = () => {
      if (!submitted || submitted.raw !== field.value.trim()) return;
      const proposal = document.querySelector("#todo-smart .todo-smart-line");
      if (!proposal) return;
      const place = proposal.querySelector(".todo-smart-day")?.textContent.trim();
      submitted.destination = place?.startsWith("加到 ") ? place.slice(3).trim() : "";
      submitted.title = proposal.querySelector(".todo-smart-text")?.textContent.trim() || submitted.raw;
    };
    document.addEventListener("submit", e => {
      if (e.target.id !== "todo-form" || field?.form !== e.target) return;
      const raw = field.value.trim();
      submitted = {raw, title:raw, date:e.target.dataset.date, ids:new Set(Array.from(rows(), row => row.dataset.id))};
      if (document.querySelector("#todo-smart button.primary")) rememberProposal();
    }, true);
    document.addEventListener("click", e => {
      const button = e.target.closest("#todo-smart button");
      if (!button || !submitted) return;
      if (button.matches(".primary")) rememberProposal();
      else {
        // "按原文添加" submits the original title to the displayed date.
        submitted.destination = "";
        submitted.title = submitted.raw;
      }
    }, true);
    const changes = new MutationObserver(() => {
      const input = document.querySelector("#todo-text");
      if (submitted?.raw && submitted.raw === draft.trim() && input?.value === "" && input.form?.dataset.date === submitted.date) {
        // A different day's row is absent from this list. The website acknowledges
        // its actual destination here only after its own save has succeeded.
        const status = document.querySelector("#todo-status")?.textContent.trim();
        const destination = submitted.destination;
        const savedElsewhere = destination && (status === "已添加到 " + destination || status === "已加到未来待办 · " + destination);
        const savedHere = Array.from(rows()).some(row => !submitted.ids.has(row.dataset.id) &&
          row.querySelector(".daily-todo-text")?.textContent.trim() === submitted.title);
        if (savedElsewhere || savedHere) {
          draft = "";
          send({draft});
          changes.disconnect();
          return;
        }
      }
      restore();
    });
    changes.observe(document.body, {childList:true, subtree:true});
    document.addEventListener("input", e => {
      if (!e.isTrusted || !draft || e.target !== field) return;
      submitted = null;
      draft = field.value;
      send({draft});
    });
  };
  window.addEventListener("message", receive);
})()
