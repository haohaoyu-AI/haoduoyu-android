package xyz.haoduoyu.personal.pwa;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * The phone website's own front end, shipped inside the APK.
 *
 * <p>The files under {@code assets/pwa/} are byte-for-byte copies of the website's {@code public/}
 * build that production serves (see {@code assets/pwa-source.json}). The WebView keeps the site's
 * origin so the page, its cookies, IndexedDB records and same-origin API calls behave exactly as in
 * the installed Edge PWA, but the document, script, styles and icons always come from the package:
 * the first screen never waits for the network. Only {@code /api/} requests reach the website.
 *
 * <p>The host adapts standalone media queries, touch focus and CJK text rendering. The packaged
 * host module also preserves drafts before a website workspace has been verified.
 */
public final class LocalShell {
    public static final String HOST = "haoduoyu.xyz";
    public static final String ORIGIN = "https://" + HOST;
    /** The PWA manifest's start_url. */
    public static final String START_URL = ORIGIN + "/?page=todos";
    /** The site's sign-in page; there is no sign-in button on the site itself. */
    public static final String LOGIN_URL = ORIGIN + "/?page=login";
    public static final String ASSET_DIR = "pwa/";
    /** The page background and the manifest's theme/background colour (#eee7e2). */
    public static final int PAGE_COLOR = 0xFFEEE7E2;
    /** The phone navigation bar's solid colour in glass.css (--color-nav-solid, #fbf5f0). */
    public static final int NAV_COLOR = 0xFFFBF5F0;

    static final Set<String> FILES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "index.html", "app.js", "tokens.css", "style.css", "memos.css", "glass.css", "workbench.css",
            "mobile.css", "sw-update.css", "offline.css", "review.css", "favicon.svg", "manifest.webmanifest",
            "icon-192.png", "icon-512.png")));

    /** Runs before the page's module script, so the app sees the same media features as in the PWA window. */
    static final String STANDALONE_SHIM = "<script>(()=>{const q=/\\(\\s*display-mode\\s*:\\s*standalone\\s*\\)/gi;"
            + "const m=window.matchMedia.bind(window);"
            + "window.matchMedia=function(s){return m(typeof s==='string'?s.replace(q,'(min-width:0px)'):s);};})();</script>";

    static byte[] hostModule(byte[] prefix, byte[] original) throws java.io.IOException {
        String script = new String(original, StandardCharsets.UTF_8);
        String focus = "$(selector)?.focus();";
        if (script.indexOf(focus) < 0 || script.indexOf(focus) != script.lastIndexOf(focus))
            throw new java.io.IOException("Unexpected panel focus in packaged website");
        // Keep focus on the tab for touchscreen navigation. Tapping the field still opens the IME.
        String noteFocus = "editor?.focus();";
        if (script.indexOf(noteFocus) < 0 || script.indexOf(noteFocus) != script.lastIndexOf(noteFocus))
            throw new java.io.IOException("Unexpected note editor focus in packaged website");
        String adapted = script.replace(focus,
                "if (document.activeElement === document.body) "
                        + "document.querySelector('.todo-page-tab[aria-current=page]')?.focus({preventScroll:true});")
                .replace(noteFocus, "focusNoteEditor(editor);")
                .replace("touchMode = () => matches2(\"(pointer: coarse)\")",
                        "touchMode = () => document.documentElement.hasAttribute('data-apk-touch') || matches2('(pointer: coarse)')");
        return (new String(prefix, StandardCharsets.UTF_8) + "\n" + adapted).getBytes(StandardCharsets.UTF_8);
    }

    private LocalShell() { }

    public static boolean isFirstParty(String scheme, String host, int port) {
        return "https".equalsIgnoreCase(scheme) && HOST.equalsIgnoreCase(host) && (port == -1 || port == 443);
    }

    /** The packaged file for a first-party GET path, or null when the path is not part of the shell. */
    public static String assetFor(String path) {
        if (path == null || path.isEmpty() || "/".equals(path) || "/index.html".equals(path)) return "index.html";
        if (!path.startsWith("/") || path.indexOf('/', 1) >= 0) return null;
        String name = path.substring(1);
        return FILES.contains(name) ? name : null;
    }

    public static boolean isApi(String path) { return path != null && path.startsWith("/api/"); }

    /** The service worker would replace the packaged shell with a downloaded one, so the APK never installs it. */
    public static boolean isServiceWorker(String path) { return "/sw.js".equals(path); }

    public static String mimeFor(String file) {
        if (file.endsWith(".html")) return "text/html";
        if (file.endsWith(".js")) return "text/javascript";
        if (file.endsWith(".css")) return "text/css";
        if (file.endsWith(".svg")) return "image/svg+xml";
        if (file.endsWith(".webmanifest")) return "application/manifest+json";
        if (file.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    public static String charsetFor(String file) { return file.endsWith(".png") ? null : "utf-8"; }

    public static boolean adapted(String file) { return "index.html".equals(file) || file.endsWith(".css"); }

    /** Applies the standalone-window adaptation; other bytes stay as shipped. */
    public static byte[] adapt(String file, byte[] bytes) {
        if ("index.html".equals(file)) {
            String html = new String(bytes, StandardCharsets.UTF_8);
            int head = html.indexOf("<head>");
            if (head < 0) return bytes;
            int at = head + "<head>".length();
            return (html.substring(0, at) + STANDALONE_SHIM + html.substring(at)).getBytes(StandardCharsets.UTF_8);
        }
        if (file.endsWith(".css")) {
            String css = new String(bytes, StandardCharsets.UTF_8);
            String changed = css.replaceAll("\\(\\s*display-mode\\s*:\\s*standalone\\s*\\)\\s+and\\s+", "")
                    .replaceAll("\\(\\s*display-mode\\s*:\\s*standalone\\s*\\)", "all");
            changed = changed.replace("font-weight:600", "font-weight:var(--apk-semibold,600)")
                    .replace("--font-weight-semibold:600", "--font-weight-semibold:var(--apk-semibold,600)");
            if ("workbench.css".equals(file)) {
                // Touch leaves :hover behind on WebView 113. Let the website's own
                // selected-tab colours win after the tap. Keep hover for mouse input.
                String hover = " > :is(button,.btn):hover:not(:disabled)";
                changed = changed.replace(hover, hover + ":where(:not(html[data-apk-touch] [aria-current=page],"
                        + "html[data-apk-touch] [aria-pressed=true]))");
                changed += "\n#todo-future .daily-todo-main > .todo-future-due {"
                        + "margin-left:var(--apk-due-margin,8px);}\n";
            }
            return changed.equals(css) ? bytes : changed.getBytes(StandardCharsets.UTF_8);
        }
        return bytes;
    }
}
