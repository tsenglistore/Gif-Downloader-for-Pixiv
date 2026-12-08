package app.ugoiragif;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 依角色分資料夾：查 pixiv 百科事典（有快取）、記住你選過的角色、猜這個作品的角色。
 * 網路相關的方法都在背景執行緒呼叫。
 */
final class CharacterFolders {

    /** 每個作品最多查幾個標籤，避免標籤很多的作品等太久 */
    private static final int MAX_LOOKUPS_PER_WORK = 12;

    private CharacterFolders() {}

    // ------------------------------------------------------------------ 你選過的角色

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("characters", Context.MODE_PRIVATE);
    }

    static Set<String> known(Context ctx) {
        return new HashSet<>(prefs(ctx).getStringSet("known", new HashSet<>()));
    }

    /** 下載時你選了某個標籤當角色：記住，之後遇到這個標籤就優先用它 */
    static void rememberChoice(Context ctx, String chosen) {
        if (chosen == null || chosen.isEmpty()) return;
        Set<String> k = known(ctx);
        if (k.add(chosen)) prefs(ctx).edit().putStringSet("known", k).apply();
    }

    // ------------------------------------------------------------------ 猜角色

    /** 猜這個作品的角色；猜不到回傳 null（放作者資料夾） */
    static String guess(Context ctx, List<CharacterGuesser.Tag> tags, String cookie) {
        int[] budget = {MAX_LOOKUPS_PER_WORK};
        return CharacterGuesser.guess(tags, known(ctx), null, tag -> {
            String cached = cachedAbstract(ctx, tag);
            if (cached != null) return cached;
            if (budget[0]-- <= 0) return null;
            return fetchAbstract(ctx, tag, cookie);
        });
    }

    // ------------------------------------------------------------------ pixiv 百科事典（快取）

    private static SharedPreferences dict(Context ctx) {
        return ctx.getSharedPreferences("pixpedia", Context.MODE_PRIVATE);
    }

    /** 快取裡的說明；沒查過回傳 null，查過但沒有說明回傳 "" */
    private static String cachedAbstract(Context ctx, String tag) {
        return dict(ctx).getString(tag, null);
    }

    private static String fetchAbstract(Context ctx, String tag, String cookie) {
        try {
            HttpURLConnection c = UgoiraDownloader.open("https://www.pixiv.net/ajax/search/tags/"
                    + URLEncoder.encode(tag, "UTF-8").replace("+", "%20") + "?lang=zh_tw",
                    "https://www.pixiv.net/", cookie);
            c.setRequestProperty("Accept", "application/json");
            try {
                if (c.getResponseCode() != 200) return null;
                JSONObject body = new JSONObject(UgoiraDownloader.readAll(c.getInputStream())).optJSONObject("body");
                JSONObject p = body == null ? null : body.optJSONObject("pixpedia");
                String abs = p == null ? "" : p.optString("abstract", "");
                if (abs.length() > 160) abs = abs.substring(0, 160);
                dict(ctx).edit().putString(tag, abs).apply();
                return abs;
            } finally {
                c.disconnect();
            }
        } catch (Exception e) {
            return null; // 沒網路：這次不判斷，也不寫進快取
        }
    }
}
