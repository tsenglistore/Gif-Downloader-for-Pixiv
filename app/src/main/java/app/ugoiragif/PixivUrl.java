package app.ugoiragif;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 從使用者貼上的文字裡找出 pixiv 作品 ID。 */
public final class PixivUrl {

    private static final Pattern[] PATTERNS = {
            Pattern.compile("artworks/(\\d+)"),
            Pattern.compile("illust_id=(\\d+)"),
            Pattern.compile("pixiv\\.net/i/(\\d+)"),
            Pattern.compile("pixiv\\.net/(?:[a-z]{2}(?:-[a-z]+)?/)?artworks/(\\d+)"),
    };
    private static final Pattern BARE_ID = Pattern.compile("^\\s*(\\d{5,12})\\s*$");

    // 連結：https:// 開頭，到空白或全形標點為止
    private static final Pattern URL = Pattern.compile("https?://[^\\s\u3000「」『』（）()<>\"'，。、]+");

    private PixivUrl() {}

    /**
     * 從分享文字（例如「標題 | 作者 #pixiv https://www.pixiv.net/artworks/123」）裡只取出連結。
     * 優先取 pixiv 的連結；找不到任何連結就原樣回傳（去掉頭尾空白）。
     */
    public static String extractUrl(String text) {
        if (text == null) return "";
        Matcher m = URL.matcher(text);
        String first = null;
        while (m.find()) {
            String u = m.group().replaceAll("[.,;:!?]+$", "");
            if (first == null) first = u;
            if (u.contains("pixiv.net")) return u;
        }
        return first != null ? first : text.trim();
    }

    /** 找不到就回傳 -1 */
    public static long parseId(String text) {
        if (text == null) return -1;
        for (Pattern p : PATTERNS) {
            Matcher m = p.matcher(text);
            if (m.find()) return safeParse(m.group(1));
        }
        Matcher m = BARE_ID.matcher(text);
        if (m.find()) return safeParse(m.group(1));
        return -1;
    }

    private static long safeParse(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
