package xyz.haoduoyu.personal.pwa;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The live phone website, opened like the installed Edge PWA.
 *
 * <p>The app loads https://haoduoyu.xyz directly. The website's own service worker keeps its shell
 * for offline launches and its own IndexedDB keeps records and the outbox, so a website release
 * reaches the app on the next launch, exactly as it reaches the PWA. The package carries no copy of
 * the website; only the first-offline page ({@link FirstOfflinePage}) is native.
 */
public final class LiveSite {
    public static final String HOST = "haoduoyu.xyz";
    public static final String ORIGIN = "https://" + HOST;
    /** The web app manifest's start_url. */
    public static final String START_PATH = "/?page=todos";
    /** The site's sign-in page; the website shows no sign-in button (public workspace mode). */
    public static final String LOGIN_PATH = "/?page=login";
    /** The manifest's theme and background colour (#eee7e2), until the website reports its skin. */
    public static final int PAGE_COLOR = 0xFFEEE7E2;
    /** The default skin's phone navigation colour (--color-nav-solid, #fbf5f0). */
    public static final int NAV_COLOR = 0xFFFBF5F0;

    private static final Pattern HEX = Pattern.compile("^#([0-9a-f]{3}|[0-9a-f]{6})$");
    private static final Pattern RGB = Pattern.compile(
            "^rgba?\\(\\s*(\\d{1,3})[\\s,]+(\\d{1,3})[\\s,]+(\\d{1,3})(?:\\s*[,/]\\s*([0-9.]+%?))?\\s*\\)$");

    private LiveSite() { }

    public static boolean isFirstParty(String scheme, String host, int port) {
        return "https".equalsIgnoreCase(scheme) && HOST.equalsIgnoreCase(host) && (port == -1 || port == 443);
    }

    /**
     * An opaque CSS colour as ARGB, or null. Accepts what the website's theme-color meta and its
     * computed custom properties produce: #rgb, #rrggbb and rgb()/rgba() with full opacity.
     */
    public static Integer parseColor(String value) {
        if (value == null) return null;
        String text = value.trim().toLowerCase(Locale.ROOT);
        Matcher hex = HEX.matcher(text);
        if (hex.matches()) {
            String digits = hex.group(1);
            if (digits.length() == 3) {
                StringBuilder full = new StringBuilder();
                for (char c : digits.toCharArray()) full.append(c).append(c);
                digits = full.toString();
            }
            return 0xFF000000 | Integer.parseInt(digits, 16);
        }
        Matcher rgb = RGB.matcher(text);
        if (!rgb.matches()) return null;
        String alpha = rgb.group(4);
        if (alpha != null) {
            double a = alpha.endsWith("%") ? Double.parseDouble(alpha.substring(0, alpha.length() - 1)) / 100
                    : Double.parseDouble(alpha);
            if (a < 0.999) return null;
        }
        int r = Integer.parseInt(rgb.group(1)), g = Integer.parseInt(rgb.group(2)), b = Integer.parseInt(rgb.group(3));
        if (r > 255 || g > 255 || b > 255) return null;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** True when dark system-bar icons contrast better than light ones (WCAG relative luminance). */
    public static boolean isLight(int color) {
        double l = luminance(color);
        return (l + 0.05) / 0.05 > 1.05 / (l + 0.05);
    }

    static double luminance(int color) {
        double r = channel((color >> 16) & 0xFF), g = channel((color >> 8) & 0xFF), b = channel(color & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int value) {
        double c = value / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
