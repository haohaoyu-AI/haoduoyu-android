// Android reports the IME even when visualViewport shrinks with the WebView.
(open => {
  const nav = document.querySelector(".mobile-nav");
  if (!nav) return;
  if (open) nav.style.setProperty("display", "none", "important");
  else nav.style.removeProperty("display");
})
