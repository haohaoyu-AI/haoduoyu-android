// Installed on the shell's origin-scoped message port for this navigation.
(send, enabled) => {
    let timer;
    const refresh = () => {
        clearTimeout(timer);
        timer = setTimeout(() => send({todayRefresh: true}), 200);
    };
    // Older WebViews without the recorder port still need the cross-tab lock.
    if (!window.HaoduoyuApp?.nativeLecture && typeof BroadcastChannel === 'function') {
        const login = new BroadcastChannel('haoduoyu-site-login');
        login.onmessage = event => { if (event.data === 'signed-out') send({siteLoginLost:true}); };
        window.addEventListener('pagehide', () => login.close(), {once:true});
    }
    const fetch = window.fetch;
    window.fetch = async function(input, init) {
        const response = await fetch.call(this, input, init);
        const url = new URL(input.url || input, location.href);
        const method = (init?.method || input.method || "GET").toUpperCase();
        if (response.ok && url.origin === location.origin && url.pathname.startsWith("/api/v1/") &&
            (/todo|focus|widget-settings/.test(url.pathname)) && method !== "GET" && method !== "HEAD") refresh();
        // 2026-12-17 网站要登录：退出、退出所有设备成功，或者网站答「请先登录」，挂件和通知栏马上遮住正文。
        if (url.origin === location.origin && url.pathname.startsWith("/api/v1/")) {
            if (response.ok && method === "POST" && /^\/api\/v1\/auth\/sign-out(-everywhere)?$/.test(url.pathname)) send({siteLoginLost: true});
            else if (response.ok && method === "POST" && /^\/api\/v1\/auth\/(login|setup)$/.test(url.pathname)) send({siteLoginCheck: true});
            else if (response.ok && method === "GET" && url.pathname === "/api/v1/auth/me") response.clone().json().then(body => {
                if (body?.data?.login === true) send({siteLoginSeen: true});
            }, () => {});
            else if (response.status === 401) response.clone().json().then(body => {
                if (body?.error?.code === "LOGIN_REQUIRED") send({siteLoginLost: true});
            }, () => {});
        }
        return response;
    };
    const wire = section => {
        const toggle = section.querySelector("input");
        if (toggle) {
            toggle.checked = enabled;
            toggle.onchange = () => { enabled = toggle.checked; send({todayEnabled: enabled}); };
        }
        for (const [name, message] of [["pin", {todayPin: true}], ["focus", {offlineFocus: true}], ["update", {checkUpdate: true}]]) {
            const button = section.querySelector(`[data-${name}]`);
            if (button) button.onclick = () => send(message);
        }
        return section;
    };
    const card = (id, html) => {
        const section = document.createElement("section");
        section.id = id;
        section.className = "card panel";
        section.innerHTML = html;
        return wire(section);
    };
    const TOGGLE = '<label><input type="checkbox"> 通知栏显示今日待办和跨设备专注</label>';
    const TOOLS = '<button type="button" class="btn text" data-pin>添加桌面挂件</button> <button type="button" class="btn text" data-focus>离线专注</button>';
    // 网站给 App 留了位置时各归各位。页面重画会清空这些位置，所以每次都看一眼，缺了才补，放错地方的先拿掉。
    const place = (name, id, html) => {
        const slot = document.querySelector(`[data-client-slot="${name}"]`);
        const old = document.getElementById(id);
        if (old && old.parentNode === slot) return;
        old?.remove();
        slot?.append(card(id, html()));
    };
    const settings = () => {
        if (document.querySelector("[data-client-slot]")) {
            place("todo", "android-today-settings", () => `<h2>通知栏和挂件</h2>${TOGGLE}<div>${TOOLS}</div>`);
            place("about", "android-update-settings", () => '<h2>应用更新</h2><p>当前版本 <b data-version></b></p><button type="button" class="btn" data-update>检查更新</button>');
            const version = document.querySelector("#android-update-settings [data-version]");
            const current = window.HaoduoyuApp?.version || "";
            if (version && version.textContent !== current) version.textContent = current;
            return;
        }
        // 5.2.4: the website alone writes the top-left label (just "5.2.3 · 12-07 09:36"); the App no longer appends its release time.
        const entry = document.querySelector("#offline-settings-entry");
        if (!entry || document.querySelector("#android-today-settings")) return;
        entry.closest("section").after(card("android-today-settings",
            `<h2>今日待办</h2>${TOGGLE} ${TOOLS} <button type="button" class="btn text" data-update>检查 App 更新</button>`));
    };
    settings();
    new MutationObserver(settings).observe(document.body, {childList: true, subtree: true});
}
