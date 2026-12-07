package app.ugoiragif;

import android.webkit.CookieManager;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 讀取 WebView 登入後留下的 pixiv Cookie。 */
public final class PixivSession {

    // 登入後的 PHPSESSID 長這樣：「使用者ID_一串亂碼」
    private static final Pattern LOGGED_IN = Pattern.compile("(?:^|;\\s*)PHPSESSID=(\\d+)_");

    private PixivSession() {}

    /** 給 HTTP 請求用的 Cookie 字串；沒有就回傳空字串 */
    public static String cookieHeader() {
        String c = CookieManager.getInstance().getCookie("https://www.pixiv.net");
        return c == null ? "" : c;
    }

    public static boolean isLoggedIn() {
        return userId() != null;
    }

    /** 登入中的 pixiv 使用者 ID，未登入回傳 null */
    public static String userId() {
        Matcher m = LOGGED_IN.matcher(cookieHeader());
        return m.find() ? m.group(1) : null;
    }

    public static void logout() {
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(null);
        cm.flush();
    }
}
