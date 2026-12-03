// The website hides its bottom navigation while the soft keyboard is open
// (html[data-mobile-keyboard="true"] .mobile-nav { display:none }). It detects the keyboard from
// visualViewport, which a WebView resized for the keyboard cannot report, so the app marks the
// document while Android shows the keyboard and applies the same rule. Nothing else changes.
(open => {
  const root = document.documentElement;
  if (!root) return false;
  if (!document.getElementById("haoduoyu-apk-keyboard")) {
    const style = document.createElement("style");
    style.id = "haoduoyu-apk-keyboard";
    style.textContent = "@media (max-width:767px){html[data-apk-keyboard] .mobile-nav{display:none!important}}";
    (document.head || root).append(style);
  }
  root.toggleAttribute("data-apk-keyboard", open);
  return open;
})
