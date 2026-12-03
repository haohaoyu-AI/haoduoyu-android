// This prefix runs in the same module as the pinned website build. A first offline launch
// has no verified website workspace. Its empty local view only holds unsubmitted drafts.
let firstOffline = false, guestRuntime;
const guestScope = "apk-first-install", websiteRuntime = getOfflineRuntime;
getOfflineRuntime = () => firstOffline ? guestRuntime : websiteRuntime();

const composerPrefix = "haoduoyu.apk.draft:";
const recoveryPrefix = "pending:";
const composerValues = new Map();
let composerDatabase, openingComposers;
const storedKeys = prefix => Object.keys(localStorage).filter(key => key.startsWith(prefix));
async function loadComposers() {
  const db = await openOfflineDB({name: "haoduoyu-apk-composers"});
  const old = storedKeys(composerPrefix), pending = storedKeys(recoveryPrefix + composerPrefix);
  const rows = await db.transaction(["meta"], "readwrite", async tx => {
    // Earlier previews used WebView localStorage. Keep their unfinished entries.
    if (!(await tx.get("meta", "imported"))) {
      for (const key of old) {
        await tx.put("meta", {key, value: localStorage.getItem(key)});
      }
      await tx.put("meta", {key: "imported"});
    }
    for (const saved of pending) {
      const key = saved.slice(recoveryPrefix.length), value = localStorage.getItem(saved);
      if (value) await tx.put("meta", {key, value});
      else await tx.delete("meta", key);
    }
    return tx.getAll("meta");
  });
  for (const row of rows) if (row.key.startsWith(composerPrefix)) composerValues.set(row.key, row.value);
  composerDatabase = db;
  for (const key of [...old, ...pending]) localStorage.removeItem(key);
}
function saveComposers(changes) {
  for (const [key, value] of changes) {
    if (value) composerValues.set(key, value);
    else composerValues.delete(key);
  }
  const backup = () => {
    for (const [key] of changes) localStorage.setItem(recoveryPrefix + key, composerValues.get(key) || "");
  };
  if (!composerDatabase) { backup(); return; }
  // The original website DB adapter uses a strict-durability IndexedDB transaction.
  // localStorage can still lose the last typed text on abrupt Android process death.
  composerDatabase.transaction(["meta"], "readwrite", async tx => {
    for (const [key, value] of changes) {
      if (value) await tx.put("meta", {key, value});
      else await tx.delete("meta", key);
    }
  }).then(() => {
    for (const [key] of changes) localStorage.removeItem(recoveryPrefix + key);
  }).catch(() => {
    backup();
    toast("本机存储暂不可用，草稿已暂存。", true);
  });
}

function offlineDraftRuntime(db) {
  const journal = createDraftJournal({db, getScope: () => guestScope});
  return {
    state: {scope: guestScope, verifiedScope: null, online: false, phase: "offline"},
    retainDrafts: journal.capture, retainedDrafts: journal.list, retainedDraftRecords: journal.records,
    flushDrafts: journal.flush, discardUnsentNoteDraft: journal.discardUnsent,
    discardSelectedDraft: journal.discardSelected, purgeVerifiedNoteDrafts: journal.purgeVerified,
    purgeUserDeletedNoteDrafts: journal.purgeUserDeleted,
  };
}

// Move only editor snapshots, in one local transaction. No request or outbox operation
// is created. Archived copies retain their owner, write ID and original revision.
async function attachFirstDrafts(scope) {
  const bound = localStorage.getItem("apk.firstDraftScope");
  if (bound && bound !== scope) return;
  localStorage.setItem("apk.firstDraftScope", scope);
  const db = await openOfflineDB();
  try {
    await db.transaction(["meta"], "readwrite", async tx => {
      for (const row of await tx.getAll("meta")) {
        if (row.scope !== guestScope || row.draft_kind !== "note_entry") continue;
        const key = entityKey(scope, JSON.parse(row.key)[1]);
        if (await tx.get("meta", key)) throw new Error("目标工作区草稿已存在，两个版本均已保留。");
        await tx.put("meta", {...row, key, scope});
        await tx.delete("meta", row.key);
      }
    });
    localStorage.removeItem("apk.firstOfflineDrafts");
  } finally { db.close(); }
}
const originalCall = api, originalNetwork = apiNetwork;
const reconnectMessage = "首次连接网站后即可提交，本机草稿已保留。";
async function localRead(path, options) {
  const route = path.split("?")[0];
  if ((options.method || "GET") !== "GET") throw Object.assign(new Error(reconnectMessage), {localNotSaved: true});
  if (route === "/auth/me") return {id: "apk-local-draft", username: "本机草稿"};
  const params = new URL(path, location.href).searchParams;
  const date = params.get("date") || bjtDate();
  const category = params.get("category") || "life";
  if (route === "/note-entries") return {date, category, labels_version: 3, entries: [], can_edit: true};
  if (route === "/note-entries/labels") return {labels_version: 3, labels: [], archived_labels: []};
  if (route === "/daily-notes") return {date, text: "", version: 0, updated_at: null, deleted: false, can_edit: false};
  if (route === "/daily-scores") return params.has("month") ? {items: []} : {date, score: null, version: 0, can_edit: false};
  if (route === "/accounts") return [];
  if (route === "/todos" || route === "/unscheduled-todos" || route === "/todo-templates")
    return {items: [], completed_mode: "strike", preferences_version: 0};
  if (route === "/todo-preferences") return {completed_mode: "strike", version: 0};
  throw new Error("首次读取这项内容需要联网。");
}
api = async function(path, options = {}) {
  if (path === "/auth/me") await (openingComposers ??= loadComposers().catch(() => {
    for (const key of storedKeys(composerPrefix)) composerValues.set(key, localStorage.getItem(key));
    for (const saved of storedKeys(recoveryPrefix + composerPrefix)) {
      const key = saved.slice(recoveryPrefix.length), value = localStorage.getItem(saved);
      if (value) composerValues.set(key, value);
      else composerValues.delete(key);
    }
  }));
  if (path === "/auth/me" && !firstOffline && !navigator.onLine && !localStorage.getItem("apk.hasWorkspace")) {
    const db = await openOfflineDB();
    try {
      if (!(await identityMethods(db, Date.now).readIdentity())) {
        guestRuntime = offlineDraftRuntime(db);
        firstOffline = true;
        localStorage.setItem("apk.firstOfflineDrafts", "1");
      }
    } finally { if (!firstOffline) db.close(); }
  }
  if (firstOffline) return localRead(path, options);
  const value = await originalCall(path, options);
  if (path === "/auth/me") {
    const verified = websiteRuntime()?.state.verifiedScope;
    if (verified) {
      localStorage.setItem("apk.hasWorkspace", "1");
      if (localStorage.getItem("apk.firstOfflineDrafts") ||
          Array.from(composerValues.keys()).some(key => key.endsWith(":first-install"))) await attachFirstDrafts(verified);
    }
  }
  return value;
};
apiNetwork = function(path, options = {}) {
  return firstOffline ? localRead(path, options) : originalNetwork(path, options);
};

// Bind the actual controller value so successful submissions clear precisely the draft
// cleared by the website. Unbound first-launch text is claimed by the first verified scope.
function bindComposer(model, slot) {
  const scope = firstOffline ? null : getOfflineRuntime()?.state.scope;
  if (model.apkDraftKey || (!firstOffline && !scope)) return model;
  const prefix = composerPrefix + slot + ":";
  const key = prefix + (scope || "first-install");
  const unbound = prefix + "first-install";
  if (scope && localStorage.getItem("apk.firstDraftScope") === scope &&
      !composerValues.has(key) && composerValues.has(unbound)) {
    saveComposers([[key, composerValues.get(unbound)], [unbound, ""]]);
  }
  let value = composerValues.get(key) ?? model.draft;
  Object.defineProperty(model, "draft", {configurable: true, get: () => value, set: raw => {
    if (value !== raw) saveComposers([[key, raw]]);
    value = raw;
  }});
  model.apkDraftKey = key;
  return model;
}
const originalDay = todoDay;
todoDay = function(date) {
  const day = originalDay(date);
  return bindComposer(day, "today:" + day.date);
};
const originalFuture = current2;
current2 = function() {
  if (cache.owner !== owner() && cache.apkDraftKey) {
    delete cache.draft;
    delete cache.apkDraftKey;
  }
  return bindComposer(originalFuture(), "future");
};

window.addEventListener("online", () => {
  if (firstOffline) guestRuntime.flushDrafts().then(() => location.reload()).catch(() =>
    toast("草稿暂未保存，请保留页面并重试。", true));
});

// reportFullyDrawn is meaningful only after today's read succeeded and its controls
// were painted. The CI also exercises this predicate with login and failed pages.
const websitePaint = paintTodos;
paintTodos = function() {
  websitePaint();
  const root = document.querySelector("#daily-todos");
  if (root && state.page === "todos") {
    const day = todoDay();
    root.dataset.apkTodayReady = String(!state.todoPanel && day.date === bjtDate() &&
      day.loaded && !day.error && !day.loading && root.dataset.date === day.date);
  }
};

// Older Android WebViews can resolve 600 and 400 to the same CJK glyph. Apply the
// next available weight only on devices where the font rasterizer does this.
function distinguishChineseWeights() {
  const canvas = document.createElement("canvas");
  canvas.width = 180;
  canvas.height = 32;
  const ctx = canvas.getContext("2d", {willReadFrequently: true});
  if (!ctx) return;
  const coverage = weight => {
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    ctx.font = weight + " 20px sans-serif";
    ctx.fillText("好多鱼工作台", 1, 24);
    const pixels = ctx.getImageData(0, 0, canvas.width, canvas.height).data;
    let sum = 0;
    for (let i = 3; i < pixels.length; i += 4) sum += pixels[i];
    return sum;
  };
  const normal = coverage(400);
  if (normal && coverage(600) === normal && coverage(650) > normal) {
    document.documentElement.style.setProperty("--apk-semibold", "650");
    // The synthesized date badge is wider. Keep the flex gap and use a smaller
    // extra margin so a short task and its due date still share the reference row.
    document.documentElement.style.setProperty("--apk-due-margin", "4px");
  }
}
distinguishChineseWeights();

// Opening a note leaves the caret in its original editor. The mobile reference
// still shows the full page at that point. Open the IME on explicit field input.
function focusNoteEditor(editor) {
  if (!editor) return;
  if (editor.matches("textarea") && document.documentElement.hasAttribute("data-apk-touch") &&
      !editor.hasAttribute("data-apk-input-mode")) {
    editor.dataset.apkInputMode = editor.getAttribute("inputmode") || "";
    editor.inputMode = "none";
  }
  editor.focus();
}
function enableNoteKeyboard(target) {
  if (!target?.matches?.("textarea[data-apk-input-mode]")) return false;
  const previous = target.dataset.apkInputMode;
  delete target.dataset.apkInputMode;
  if (previous) target.setAttribute("inputmode", previous);
  else target.removeAttribute("inputmode");
  if (target === document.activeElement) target.blur();
  return true;
}
// A phone WebView can advertise a mouse as the primary pointer even when this
// event came from the screen. Preserve the website's touch handling for that tap.
addEventListener("pointerdown", event => {
  document.documentElement.toggleAttribute("data-apk-touch", event.pointerType === "touch");
  enableNoteKeyboard(event.target);
}, {capture: true, passive: true});
addEventListener("click", event => {
  if (enableNoteKeyboard(event.target)) event.target.focus();
}, {capture: true});

// Opening a note uses the website's own focus and "nearest" scroll. WebView shrinks
// the layout for the IME. Restore the full-height alignment when it expands again,
// unless the user has scrolled the document or left the editor in the meantime.
let notePlacement;
const websiteOpenEditor = openEditor;
openEditor = function(key) {
  const height = innerHeight;
  const previousTop = scrollY;
  websiteOpenEditor(key);
  const card = document.querySelector("#notes-composer");
  if (!card || !card.contains(document.activeElement)) return;
  const rect = card.getBoundingClientRect();
  const padding = parseFloat(getComputedStyle(document.documentElement).scrollPaddingBottom) || 0;
  const visibleBottom = height - padding;
  if (rect.height >= visibleBottom) return;
  const top = rect.top + scrollY;
  const desired = Math.max(0, Math.min(previousTop, top), rect.bottom + scrollY - visibleBottom);
  notePlacement = {height, desired, card, shrank: false};
};
addEventListener("touchmove", () => { notePlacement = null; }, {passive: true});
addEventListener("resize", () => {
  const p = notePlacement;
  if (!p) return;
  if (!p.card.isConnected || p.card.hidden) { notePlacement = null; return; }
  if (innerHeight < p.height - 80) p.shrank = true;
  if (p.shrank && innerHeight >= p.height - 1) {
    notePlacement = null;
    requestAnimationFrame(() => { if (p.card.isConnected && !p.card.hidden) scrollTo(0, p.desired); });
  }
});
