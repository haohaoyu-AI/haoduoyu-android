// Read-only check run by the app after each page load. Returns "" until the website's own app has
// rendered a signed-in or public workspace (as the desktop 3.7 host checks), otherwise
// "width height ratio view language shell": view is "today" once the today input, the list and the
// phone navigation are on screen.
(() => {
  const shell = document.querySelector('meta[name="haoduoyu-shell-version"]');
  if (!shell || !document.querySelector('.shell[data-user] #main')) return "";
  const input = document.querySelector('#todo-form #todo-text');
  const today = Boolean(input && input.getClientRects().length && document.querySelector('#todo-items') &&
    document.querySelector('.mobile-nav'));
  return [innerWidth, innerHeight, devicePixelRatio, today ? "today" : "site", navigator.language,
    (shell.content || "").slice(0, 12)].join(" ");
})()
