package app.ugoiragif;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;

/** 讀取登入中 pixiv 帳號的名稱與頭像，並快取在 App 裡。 */
public final class PixivAccount {

    public final String userId;
    public final String name;
    public final Bitmap avatar; // 正方形頭像，可能為 null

    private PixivAccount(String userId, String name, Bitmap avatar) {
        this.userId = userId;
        this.name = name;
        this.avatar = avatar;
    }

    private static File avatarFile(Context ctx, String uid) {
        return new File(ctx.getFilesDir(), "me_" + uid + ".png");
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("account", Context.MODE_PRIVATE);
    }

    /** 從快取讀取（不連網路），沒有快取就回傳 null */
    public static PixivAccount loadCached(Context ctx, String uid) {
        SharedPreferences p = prefs(ctx);
        if (!uid.equals(p.getString("uid", ""))) return null;
        Bitmap bmp = null;
        File f = avatarFile(ctx, uid);
        if (f.exists()) bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
        return new PixivAccount(uid, p.getString("name", ""), bmp);
    }

    /** 連網路取得名稱與頭像並存進快取。在背景執行緒呼叫。 */
    public static PixivAccount fetch(Context ctx, String uid, String cookie) throws Exception {
        HttpURLConnection c = UgoiraDownloader.open(
                "https://www.pixiv.net/ajax/user/" + uid + "?full=0&lang=zh_tw", "https://www.pixiv.net/", cookie);
        c.setRequestProperty("Accept", "application/json");
        JSONObject body;
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            body = new JSONObject(UgoiraDownloader.readAll(c.getInputStream())).getJSONObject("body");
        } finally {
            c.disconnect();
        }
        String name = body.optString("name", "");
        String imageUrl = body.optString("imageBig", body.optString("image", ""));
        Bitmap avatar = UgoiraDownloader.fetchBitmap(imageUrl, 256);
        if (avatar != null) {
            try (OutputStream out = new FileOutputStream(avatarFile(ctx, uid))) {
                avatar.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
        prefs(ctx).edit().putString("uid", uid).putString("name", name).apply();
        return new PixivAccount(uid, name, avatar);
    }

    public static void clear(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String uid = p.getString("uid", "");
        if (!uid.isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            avatarFile(ctx, uid).delete();
        }
        p.edit().clear().apply();
    }
}
