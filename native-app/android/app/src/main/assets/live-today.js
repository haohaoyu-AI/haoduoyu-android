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
    const settings = () => {
        // 5.2.4: the website alone writes the top-left label (just "5.2.3 · 12-07 09:36"); the App no longer appends its release time.
        const entry = document.querySelector("#offline-settings-entry");
        if (!entry || document.querySelector("#android-today-settings")) return;
        const section = document.createElement("section");
        section.id = "android-today-settings";
        section.className = "card panel";
        section.innerHTML = '<h2>今日待办</h2><label><input type="checkbox"> 通知栏显示今日待办和跨设备专注</label> <button type="button" class="btn text">添加桌面挂件</button> <button type="button" class="btn text" data-focus>离线专注</button> <button type="button" class="btn text" data-update>检查 App 更新</button>';
        const toggle = section.querySelector("input");
        toggle.checked = enabled;
        toggle.onchange = () => { enabled = toggle.checked; send({todayEnabled: enabled}); };
        section.querySelector("button").onclick = () => send({todayPin: true});
        section.querySelector("[data-focus]").onclick = () => send({offlineFocus: true});
        section.querySelector("[data-update]").onclick = () => send({checkUpdate: true});
        entry.closest("section").after(section);
    };
    settings();
    new MutationObserver(settings).observe(document.body, {childList: true, subtree: true});
}
