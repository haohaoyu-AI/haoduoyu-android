// Installed on the shell's origin-scoped message port for this navigation.
(send, enabled) => {
    let timer;
    const refresh = () => {
        clearTimeout(timer);
        timer = setTimeout(() => send({todayRefresh: true}), 200);
    };
    const fetch = window.fetch;
    window.fetch = async function(input, init) {
        const response = await fetch.call(this, input, init);
        const url = new URL(input.url || input, location.href);
        const method = (init?.method || input.method || "GET").toUpperCase();
        if (response.ok && url.origin === location.origin && url.pathname.startsWith("/api/v1/") &&
            (/todo|focus|widget-settings/.test(url.pathname)) && method !== "GET" && method !== "HEAD") refresh();
        return response;
    };
    const settings = () => {
        const label = document.querySelector(".mobile-build-info");
        const app = window.HaoduoyuApp;
        const stamp = app?.releaseTime ? "发布于" : "构建于";
        if (label && app?.buildTime && label.textContent.includes(app.version) && !label.textContent.includes(stamp)) {
            const time = new Date(app.releaseTime || app.buildTime).toLocaleString("sv-SE", {timeZone: "Asia/Shanghai"});
            label.style.whiteSpace = "normal";
            label.textContent = label.textContent.replace(app.version, app.version + " " + stamp + " " + time + "（北京时间）");
        }
        const entry = document.querySelector("#offline-settings-entry");
        if (!entry || document.querySelector("#android-today-settings")) return;
        const section = document.createElement("section");
        section.id = "android-today-settings";
        section.className = "card panel";
        section.innerHTML = '<h2>今日待办</h2><label><input type="checkbox"> 通知栏显示今日待办和跨设备专注</label> <button type="button" class="btn text">添加桌面挂件</button> <button type="button" class="btn text" data-focus>离线专注</button>';
        const toggle = section.querySelector("input");
        toggle.checked = enabled;
        toggle.onchange = () => { enabled = toggle.checked; send({todayEnabled: enabled}); };
        section.querySelector("button").onclick = () => send({todayPin: true});
        section.querySelector("[data-focus]").onclick = () => send({offlineFocus: true});
        entry.closest("section").after(section);
    };
    settings();
    new MutationObserver(settings).observe(document.body, {childList: true, subtree: true});
}
