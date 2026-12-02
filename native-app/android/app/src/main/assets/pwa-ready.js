(() => {
  const root = document.querySelector("#daily-todos[data-apk-today-ready=true]");
  if (!root?.querySelector("#todo-text")?.getClientRects().length ||
      !root.querySelector("#todo-items") || !document.querySelector(".mobile-nav")) return "";
  return [innerWidth, innerHeight, devicePixelRatio, "today", navigator.language].join(" ");
})()
