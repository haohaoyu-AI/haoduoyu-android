// This prefix runs in the same module as the pinned website build. A first offline launch
// has no verified website workspace. Its empty local view only holds unsubmitted drafts.
let firstOffline = false;
const originalCall = api, originalNetwork = apiNetwork;
const reconnectMessage = "首次连接网站后即可提交，本机草稿已保留。";
async function localRead(path, options) {
  const route = path.split("?")[0];
  if ((options.method || "GET") !== "GET") throw new Error(reconnectMessage);
  if (route === "/auth/me") return {id: "apk-local-draft", username: "本机草稿"};
  if (route === "/accounts") return [];
  if (route === "/todos" || route === "/unscheduled-todos" || route === "/todo-templates")
    return {items: [], completed_mode: "strike", preferences_version: 0};
  if (route === "/todo-preferences") return {completed_mode: "strike", version: 0};
  throw new Error("首次读取这项内容需要联网。");
}
api = async function(path, options = {}) {
  if (path === "/auth/me" && !firstOffline && !navigator.onLine) {
    const db = await openOfflineDB();
    try { firstOffline = !(await identityMethods(db, Date.now).readIdentity()); }
    finally { db.close(); }
  }
  return firstOffline ? localRead(path, options) : originalCall(path, options);
};
apiNetwork = function(path, options = {}) {
  return firstOffline ? localRead(path, options) : originalNetwork(path, options);
};

// Bind the actual controller value so successful submissions clear precisely the draft
// cleared by the website. Unbound first-launch text is claimed by the first verified scope.
function bindComposer(model, slot) {
  const scope = firstOffline ? null : getOfflineRuntime()?.state.scope;
  if (model.apkDraftKey || (!firstOffline && !scope)) return model;
  const prefix = "haoduoyu.apk.draft:" + slot + ":";
  const key = prefix + (scope || "first-install");
  const unbound = prefix + "first-install";
  if (scope && localStorage.getItem(key) === null && localStorage.getItem(unbound) !== null) {
    localStorage.setItem(key, localStorage.getItem(unbound));
    localStorage.removeItem(unbound);
  }
  let value = localStorage.getItem(key) ?? model.draft;
  Object.defineProperty(model, "draft", {configurable: true, get: () => value, set: raw => {
    if (raw) localStorage.setItem(key, raw);
    else localStorage.removeItem(key);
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
  if (firstOffline) location.reload();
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
