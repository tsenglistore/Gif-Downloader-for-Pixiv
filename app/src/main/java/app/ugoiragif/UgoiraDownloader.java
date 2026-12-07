package app.ugoiragif;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 下載 pixiv 動圖（ugoira）並轉成 GIF 存進相簿。這個類別會在背景執行緒被呼叫。 */
public final class UgoiraDownloader {

    public interface Listener {
        void onProgress(String message, int percent);
    }

    public static final class Result {
        public final Uri uri;
        public final String fileName;
        public final int frameCount;
        public final long bytes;
        public final int width;
        public final int height;
        /** 原圖本身就不超過 600px，高畫質和一般尺寸相同 */
        public boolean originalIsSmall;
        public boolean highQuality;

        Result(Uri uri, String fileName, int frameCount, long bytes, int width, int height) {
            this.uri = uri;
            this.fileName = fileName;
            this.frameCount = frameCount;
            this.bytes = bytes;
            this.width = width;
            this.height = height;
        }
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";

    private UgoiraDownloader() {}

    /** cookie：登入後的 pixiv Cookie（未登入就傳空字串） */
    public static Result download(Context context, long id, boolean highQuality, String cookie,
                                  Listener listener) throws Exception {
        boolean loggedIn = cookie != null && cookie.matches("(?s).*PHPSESSID=\\d+_.*");
        // 1. 作品基本資料（標題、是不是動圖）
        listener.onProgress("讀取作品資料…", 0);
        JSONObject info = getJson("https://www.pixiv.net/ajax/illust/" + id + "?lang=zh_tw", id, cookie, loggedIn);
        String title = info.optString("illustTitle", "");
        String author = info.optString("userName", "");
        int type = info.optInt("illustType", -1);
        int origW = info.optInt("width", 0);
        int origH = info.optInt("height", 0);
        if (type != 2) {
            throw new UserFacingException("這個作品不是動圖（ugoira），是一般插畫或漫畫。");
        }

        // 2. 動圖的影格資訊
        JSONObject meta = getJson("https://www.pixiv.net/ajax/illust/" + id + "/ugoira_meta?lang=zh_tw", id, cookie, loggedIn);
        String zipUrl = highQuality ? meta.optString("originalSrc", "") : "";
        if (zipUrl.isEmpty()) zipUrl = meta.optString("src", "");
        if (zipUrl.isEmpty()) throw new UserFacingException("找不到動圖的檔案位置。");
        JSONArray frames = meta.getJSONArray("frames");
        int frameCount = frames.length();
        if (frameCount == 0) throw new UserFacingException("這個動圖沒有任何影格。");

        // 3. 下載影格 ZIP 到暫存資料夾
        File zipFile = new File(context.getCacheDir(), "ugoira_" + id + ".zip");
        try {
            downloadFile(zipUrl, zipFile, listener);
            // 4. 逐格解碼 → 編碼成 GIF → 寫進相簿
            String fileName = buildFileName(title, author, id);
            Result r = encodeToGallery(context, zipFile, frames, fileName, highQuality, listener);
            r.highQuality = highQuality;
            r.originalIsSmall = origW > 0 && origH > 0 && Math.max(origW, origH) <= 600;
            return r;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zipFile.delete();
        }
    }

    // ------------------------------------------------------------------ 網路

    static HttpURLConnection open(String url, String referer, String cookie) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Referer", referer);
        c.setRequestProperty("Accept-Language", "zh-TW,zh;q=0.9,ja;q=0.8,en;q=0.7");
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        return c;
    }

    private static JSONObject getJson(String url, long id, String cookie, boolean loggedIn) throws Exception {
        HttpURLConnection c = open(url, "https://www.pixiv.net/artworks/" + id, cookie);
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : readAll(in);
            JSONObject json;
            try {
                json = new JSONObject(text);
            } catch (Exception e) {
                throw new UserFacingException("pixiv 回應異常（HTTP " + code + "），請稍後再試。");
            }
            if (json.optBoolean("error", false) || code >= 400) {
                String msg = json.optString("message", "");
                String hint = loggedIn
                        ? "\n\n如果是 R-18 作品：請到 pixiv 網頁版「設定 → 顯示設定 → 瀏覽限制」開啟 R-18（R-18G 要另外開）。"
                        : "\n\n如果是 R-18 作品：請先點右上角的人像圖示登入 pixiv。";
                if (code == 404 || code == 403) {
                    throw new UserFacingException("找不到這個作品，或沒有權限瀏覽。" + hint);
                }
                throw new UserFacingException("pixiv 回傳錯誤：" + (msg.isEmpty() ? "HTTP " + code : msg) + hint);
            }
            return json.getJSONObject("body");
        } finally {
            c.disconnect();
        }
    }

    private static void downloadFile(String url, File dest, Listener listener) throws Exception {
        HttpURLConnection c = open(url, "https://www.pixiv.net/", null);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new UserFacingException("下載影格失敗（HTTP " + code + "）。");
            long total = c.getContentLengthLong();
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int lastPercent = -1;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    int p = total > 0 ? (int) (done * 30 / total) : 10;
                    if (p != lastPercent) {
                        lastPercent = p;
                        listener.onProgress("下載影格 " + formatSize(done)
                                + (total > 0 ? " / " + formatSize(total) : ""), p);
                    }
                }
            }
        } finally {
            c.disconnect();
        }
    }

    static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------ 編碼與儲存

    private static Result encodeToGallery(Context context, File zipPath, JSONArray frames,
                                          String fileName, boolean dither, Listener listener) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        try (ZipFile zip = new ZipFile(zipPath)) {
            Bitmap first = decodeFrame(zip, frames.getJSONObject(0).getString("file"));
            int w = first.getWidth();
            int h = first.getHeight();

            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/gif");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Pixiv");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new UserFacingException("無法在相簿建立檔案。");

            boolean ok = false;
            long bytes;
            try {
                CountingOutputStream counter;
                try (OutputStream raw = resolver.openOutputStream(uri)) {
                    if (raw == null) throw new UserFacingException("無法寫入相簿。");
                    counter = new CountingOutputStream(raw);
                    BufferedOutputStream out = new BufferedOutputStream(counter, 256 * 1024);
                    GifEncoder encoder = new GifEncoder(out, w, h);
                    int[] pixels = new int[w * h];
                    int n = frames.length();
                    for (int i = 0; i < n; i++) {
                        JSONObject f = frames.getJSONObject(i);
                        Bitmap bmp = i == 0 ? first : decodeFrame(zip, f.getString("file"));
                        if (bmp.getWidth() != w || bmp.getHeight() != h) {
                            Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, h, true);
                            bmp.recycle();
                            bmp = scaled;
                        }
                        bmp.getPixels(pixels, 0, w, 0, 0, w, h);
                        bmp.recycle();
                        encoder.addFrame(pixels, f.optInt("delay", 100), dither);
                        listener.onProgress("轉成 GIF：第 " + (i + 1) + " / " + n + " 格",
                                30 + (i + 1) * 70 / n);
                    }
                    encoder.finish();
                    out.flush();
                }
                bytes = counter.count;
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, values, null, null);
                ok = true;
            } finally {
                if (!ok) {
                    try {
                        resolver.delete(uri, null, null);
                    } catch (Exception ignored) {
                    }
                }
            }
            return new Result(uri, fileName, frames.length(), bytes, w, h);
        }
    }

    private static Bitmap decodeFrame(ZipFile zip, String name) throws Exception {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) throw new UserFacingException("壓縮檔裡缺少影格 " + name);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try (InputStream in = zip.getInputStream(entry)) {
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp == null) throw new UserFacingException("影格 " + name + " 無法解碼。");
            return bmp;
        }
    }

    // ------------------------------------------------------------------ 小工具

    static String buildFileName(String title, String author, long id) {
        String base = (title + (author.isEmpty() ? "" : "_" + author)).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "").trim();
        if (base.length() > 60) base = base.substring(0, 60).trim();
        return (base.isEmpty() ? "pixiv" : base) + "_" + id + ".gif";
    }

    static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    /** 錯誤訊息可以直接顯示給使用者看的例外 */
    public static final class UserFacingException extends Exception {
        public UserFacingException(String message) {
            super(message);
        }
    }

    private static final class CountingOutputStream extends OutputStream {
        private final OutputStream target;
        long count;

        CountingOutputStream(OutputStream target) {
            this.target = target;
        }

        @Override public void write(int b) throws IOException { target.write(b); count++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { target.write(b, off, len); count += len; }
        @Override public void flush() throws IOException { target.flush(); }
        @Override public void close() throws IOException { target.close(); }
    }
}
