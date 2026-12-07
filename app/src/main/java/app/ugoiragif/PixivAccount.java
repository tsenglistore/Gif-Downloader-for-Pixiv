package app.ugoiragif;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;

/** 讀取登入中 pixiv 帳號的名稱與頭像，並快取在 App 裡。 */
public final class PixivAccount {

    public final String userId;
    public final String name;
    public final Bitmap avatar; // 已裁成圓形，可能為 null

    private PixivAccount(String userId, String name, Bitmap avatar) {
        this.userId = userId;
        this.name = name;
        this.avatar = avatar;
    }

    private static File avatarFile(Context ctx, String uid) {
        return new File(ctx.getFilesDir(), "avatar_" + uid + ".png");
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
    public static PixivAccount fetch(Context ctx, String uid, String cookie, int avatarPx) throws Exception {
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
        String imageUrl = body.optString("imageBig", "");
        if (imageUrl.isEmpty()) imageUrl = body.optString("image", "");

        Bitmap circle = null;
        if (!imageUrl.isEmpty()) {
            HttpURLConnection ic = UgoiraDownloader.open(imageUrl, "https://www.pixiv.net/", null);
            try {
                if (ic.getResponseCode() == 200) {
                    byte[] bytes;
                    try (InputStream in = ic.getInputStream()) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                        bytes = bos.toByteArray();
                    }
                    Bitmap src = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (src != null) {
                        circle = toCircle(src, avatarPx);
                        src.recycle();
                    }
                }
            } finally {
                ic.disconnect();
            }
        }

        if (circle != null) {
            try (OutputStream out = new FileOutputStream(avatarFile(ctx, uid))) {
                circle.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
        prefs(ctx).edit().putString("uid", uid).putString("name", name).apply();
        return new PixivAccount(uid, name, circle);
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

    /** 裁成圓形並加白色外框 */
    static Bitmap toCircle(Bitmap src, int size) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        float scale = (float) size / Math.min(src.getWidth(), src.getHeight());
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate((size - src.getWidth() * scale) / 2f, (size - src.getHeight() * scale) / 2f);
        BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        shader.setLocalMatrix(m);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        fill.setShader(shader);
        float r = size / 2f;
        canvas.drawCircle(r, r, r, fill);

        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0xFFFFFFFF);
        float stroke = Math.max(2f, size / 16f);
        ring.setStrokeWidth(stroke);
        canvas.drawCircle(r, r, r - stroke / 2f, ring);
        return out;
    }
}
