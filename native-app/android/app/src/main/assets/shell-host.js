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
    const changes = new MutationObserver(() => {
      if (field?.isConnected && !field.value && Array.from(document.querySelectorAll("#todo-items .daily-todo-text"))
          .some(item => item.textContent === draft)) {
        draft = "";
        send({draft});
        changes.disconnect();
      } else restore();
    });
    changes.observe(document.body, {childList:true, subtree:true});
    document.addEventListener("input", e => {
      if (!e.isTrusted || !draft || e.target !== field) return;
      draft = field.value;
      send({draft});
    });
  };
  window.addEventListener("message", receive);
})()
