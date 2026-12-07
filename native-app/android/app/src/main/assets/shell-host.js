// Android transfers a private port to this main frame for the current navigation.
(() => {
  const receive = event => {
    if (event.source || event.ports.length !== 1) return;
    window.removeEventListener("message", receive);
    const port = event.ports[0];
    const send = data => port.postMessage(JSON.stringify(data));
    window.addEventListener("haoduoyu:native-record", ({detail}) => {
      if (detail?.type !== "native-record") return;
      const {type, action, id, maxMs} = detail;
      send({type, action, id, maxMs});
    });
    window.dispatchEvent(new Event("haoduoyu:native-record-connected"));
    attachShellAudio(port, send);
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

    const [draftId, original, todayEnabled] = JSON.parse(event.data);
    installToday(send, todayEnabled);
    let draft = original;
    if (!draft || !draftId) return;
    const key = "android-first-offline-future:" + draftId;
    let field, submitted, proposal, capture, receipt, verifying;
    let ready = false, reading = false, consumed = false, retryRequested = false;
    const confirmedIds = new Set();
    const originalFetch = window.fetch;
    const fetchSite = originalFetch.bind(window);
    let previousPut;
    const requestValue = request => new Promise((resolve, reject) => {
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    async function receiptStore(action) {
      // Only the website creates/upgrades its database. Its writable routes already
      // require this database before they can acknowledge a local save.
      const open = indexedDB.open("haoduoyu-offline");
      open.onupgradeneeded = () => open.transaction.abort();
      const db = await requestValue(open);
      try {
        const tx = db.transaction("meta", action === "read" ? "readonly" : "readwrite");
        const meta = tx.objectStore("meta");
        return await requestValue(action === "read" ? meta.get(key) : meta.delete(key));
      } finally { db.close(); }
    }
    function stopCapture() {
      capture = null;
      if (IDBObjectStore.prototype.put === captureCreate) IDBObjectStore.prototype.put = previousPut;
    }
    function captureCreate(record, ...args) {
      const put = previousPut;
      const request = put.call(this, record, ...args);
      const tx = this.transaction, target = capture;
      if (!target || tx.db.name !== "haoduoyu-offline" || this.name !== "outbox" ||
          record.path !== "/unscheduled-todos" || record.method !== "POST" || record.status !== "queued" ||
          !tx.objectStoreNames.contains("entities") || !tx.objectStoreNames.contains("meta") ||
          !(record.body.text === target.title || target.change.recurrence && target.title.includes(record.body.text))) return request;
      // Commit the website's chosen UUID and absolute period in the *same* durable
      // transaction as its create. An abort or process death cannot split the two.
      const meta = tx.objectStore("meta");
      const read = meta.get(key);
      read.onsuccess = () => {
        const entry = read.result || {...target, scope:record.scope, key, items:[]};
        if (entry.scope !== record.scope) { tx.abort(); return; }
        if (!entry.items.some(row => row.id === record.body.id))
          entry.items.push({id:record.body.id, text:record.body.text});
        put.call(meta, entry);
        tx.addEventListener("complete", () => { receipt = entry; renderRecovery(); });
      };
      return request;
    }
    // Read the site's actual interpretation (including the ISO week). Relative
    // words such as “下周” must never be reinterpreted on a later retry.
    async function observeSite(input, options) {
      const response = await fetchSite(input, options);
      if (input === "/api/v1/todo-parse" && options?.method === "POST" && response.ok) {
        const raw = JSON.parse(options.body).text;
        if (raw === draft.trim()) proposal = {raw, data:(await response.clone().json()).data};
      } else if (receipt && response.ok && typeof input === "string" && input.startsWith("/api/v1/unscheduled-todos/")) {
        const match = receipt.items.find(row => input === rowPath(row) || input === rowPath(row) + "/period");
        if (match) markConfirmed(match, (await response.clone().json()).data);
      }
      return response;
    }
    window.fetch = observeSite;
    const rowPath = row => "/api/v1/unscheduled-todos/" + encodeURIComponent(row.id);
    function markConfirmed(item, saved) {
      if (!receipt || saved?.id !== item.id || saved.text !== item.text || saved.deleted_at ||
          !Object.entries(receipt.change).every(([name, value]) => (saved[name] ?? null) === value)) return;
      confirmedIds.add(item.id);
      if (consumed && receipt.items.every(row => confirmedIds.has(row.id))) finish();
    }
    async function api(path, options) {
      const response = await fetchSite("/api/v1/" + path, {cache:"no-store", ...options});
      if (!response.ok) throw new Error("暂时无法核实网站记录");
      return (await response.json()).data;
    }
    async function verify(retry) {
      if (!receipt || !draft) return;
      if (verifying) { retryRequested ||= retry; return; }
      verifying = true;
      try {
        const scope = await api("workbench-snapshot/scope");
        if (scope.scope_id !== receipt.scope) throw new Error("请切回原来的工作区");
        for (const item of receipt.items) {
          const path = "unscheduled-todos/" + encodeURIComponent(item.id);
          let saved = await api(path);
          if (saved.id !== item.id || saved.deleted_at || saved.text !== item.text) throw new Error("请核对原事项");
          if (retry && Object.entries(receipt.change).some(([name,value]) => (saved[name] ?? null) !== value)) {
            if (Object.entries(receipt.change).some(([name,value]) => saved[name] != null && saved[name] !== value))
              throw new Error("网站上的时间已被修改，请先核对原事项");
            const me = await api("auth/me");
            const headers = {"Content-Type":"application/json"};
            if (me.publicBusiness) headers["X-Public-Business"] = "1";
            else if (me.csrfToken) headers["X-CSRF-Token"] = me.csrfToken;
            saved = await api(path + "/period", {method:"PATCH", headers,
              body:JSON.stringify({...receipt.change, version:saved.version})});
          }
          markConfirmed(item, saved);
        }
      } catch (error) { if (receipt) renderRecovery(error.message); }
      finally {
        verifying = false;
        if (retryRequested) { retryRequested = false; void verify(true); }
      }
    }

    function renderRecovery(message) {
      const form = document.querySelector("#todo-form");
      if (!receipt || !consumed || !form || !draft) return;
      let hint = document.getElementById("apk-future-retry");
      if (!hint) {
        hint = document.createElement("div");
        hint.id = "apk-future-retry";
        hint.setAttribute("role", "status");
        hint.className = "todo-smart";
        const button = document.createElement("button");
        button.type = "button"; button.className = "btn small"; button.textContent = "重试保存时间";
        button.onclick = () => verify(true);
        hint.append(document.createElement("span"), button);
        form.after(hint);
      }
      const target = [receipt.label, receipt.change.period, receipt.change.due_date].filter(Boolean).join(" ");
      const label = (message || "原稿已保留，等待核实时间") + " · " + receipt.raw + " · " + target + " ";
      if (message || !hint.firstChild.textContent) hint.firstChild.textContent = label;
    }
    function restore() {
      const input = document.querySelector("#todo-text");
      if (!draft || !input?.getClientRects().length) return;
      if (receipt && consumed) renderRecovery();
      if (input.value && input.value !== draft) return;
      if (receipt && consumed) {
        input.readOnly = true;
      } else if (input === field) return;
      field = input;
      if (input.value !== draft) {
        input.value = draft;
        input.dispatchEvent(new Event("input", {bubbles:true}));
      }
    }
    function finish() {
      if (!draft) return;
      const raw = draft;
      draft = "";
      stopCapture();
      if (window.fetch === observeSite) window.fetch = originalFetch;
      changes.disconnect();
      document.getElementById("apk-future-retry")?.remove();
      if (field) {
        field.readOnly = false;
        if (field.value.trim() === raw.trim()) {
          field.value = "";
          field.dispatchEvent(new Event("input", {bubbles:true}));
        }
      }
      send({draft, draftId});
    }
    port.onmessage = event => {
      if (event.data === "cleared" && receipt) receiptStore("delete").catch(() => {});
    };
    const rows = () => document.querySelectorAll("#todo-items li[data-id]");
    function rememberProposal(e) {
      if (!submitted || submitted.raw !== field.value.trim()) return;
      const line = document.querySelector("#todo-smart .todo-smart-line");
      if (!line) return;
      const place = line.querySelector(".todo-smart-day")?.textContent.trim();
      submitted.destination = place?.startsWith("加到 ") ? place.slice(3).trim() : "";
      submitted.title = line.querySelector(".todo-smart-text")?.textContent.trim() || submitted.raw;
      if (!submitted.destination.startsWith("未来 · ") || submitted.raw !== draft.trim()) return;
      const data = proposal?.data;
      if (proposal?.raw !== submitted.raw || data?.text !== submitted.title || !(data.period || data.due_date)) {
        e.preventDefault();
        e.stopImmediatePropagation();
        const warning = document.querySelector("#todo-status");
        if (warning) warning.textContent = "未取得目标时间，请取消后重新点添加。原稿已保留。";
        return;
      }
      const change = {period:data.period || null};
      if (data.recurrence) change.recurrence = data.recurrence;
      if (data.due_date) change.due_date = data.due_date;
      capture = {raw:draft, title:submitted.title, label:submitted.destination, change};
      if (IDBObjectStore.prototype.put !== captureCreate) {
        previousPut = IDBObjectStore.prototype.put;
        IDBObjectStore.prototype.put = captureCreate;
      }
    }
    function interceptRetry(e) {
      const input = document.querySelector("#todo-text");
      if (!ready || receipt && input?.value.trim() === receipt.raw.trim()) {
        e.preventDefault();
        e.stopImmediatePropagation();
        if (!ready) void loadReceipt();
        else if (receipt && consumed) void verify(true);
        return true;
      }
      return false;
    }
    document.addEventListener("submit", e => {
      if (e.target.id !== "todo-form" || !draft || interceptRetry(e) || field?.form !== e.target) return;
      const raw = field.value.trim();
      submitted = {raw, title:raw, date:e.target.dataset.date, ids:new Set(Array.from(rows(), row => row.dataset.id))};
      if (document.querySelector("#todo-smart button.primary")) rememberProposal(e);
    }, true);
    document.addEventListener("click", e => {
      const button = e.target.closest("#todo-smart button");
      if (!button || !submitted || !draft) return;
      if (button.matches(".primary")) {
        if (!interceptRetry(e)) rememberProposal(e);
      } else {
        stopCapture();
        submitted.destination = "";
        submitted.title = submitted.raw;
      }
    }, true);
    const changes = new MutationObserver(() => {
      const input = document.querySelector("#todo-text");
      if (submitted?.raw && submitted.raw === draft.trim() && input?.value === "" && input.form?.dataset.date === submitted.date) {
        const status = document.querySelector("#todo-status")?.textContent.trim();
        const destination = submitted.destination;
        if (destination?.startsWith("未来 · ")) {
          if (status === "已加到未来待办 · " + destination) {
            consumed = true;
            stopCapture();
            if (receipt?.items.every(row => confirmedIds.has(row.id))) { finish(); return; }
          }
        } else {
          const savedElsewhere = destination && status === "已添加到 " + destination;
          const savedHere = Array.from(rows()).some(row => !submitted.ids.has(row.dataset.id) &&
            row.querySelector(".daily-todo-text")?.textContent.trim() === submitted.title);
          if (savedElsewhere || savedHere) { finish(); return; }
        }
      }
      restore();
    });
    changes.observe(document.body, {childList:true, subtree:true});
    document.addEventListener("input", e => {
      if (!e.isTrusted || !draft || receipt || e.target !== field) return;
      submitted = null;
      stopCapture();
      draft = field.value;
      send({draft, draftId});
    });
    async function loadReceipt() {
      if (reading) return;
      reading = true;
      try {
        const stored = await receiptStore("read");
        if (stored && stored.raw.trim() === draft.trim()) receipt = stored;
        consumed = Boolean(receipt);
        ready = true;
        restore();
        if (receipt) void verify(false);
      } catch {
        // A failed read is not proof that there was no earlier create.
        restore();
        const status = document.querySelector("#todo-status");
        if (status) status.textContent = "暂时无法核对本机草稿，请点添加重试。";
      } finally { reading = false; }
    }
    void loadReceipt();
  };
  window.addEventListener("message", receive);
})()
