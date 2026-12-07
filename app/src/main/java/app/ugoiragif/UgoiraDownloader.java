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

/** 跟 pixiv 溝通、下載影格、轉成 GIF 存進相簿。這些方法都在背景執行緒呼叫。 */
public final class UgoiraDownloader {

    public interface Listener {
        void onProgress(String message, int percent);
    }

    /** 一個動圖作品的資訊 */
    public static final class WorkInfo {
        public long id;
        public String title = "";
        public String userId = "";
        public String userName = "";
        public String authorImageUrl = "";
        public int width;
        public int height;
        public int xRestrict;
        public String src = "";
        public String originalSrc = "";
        public JSONArray frames;

        public boolean isR18() { return xRestrict > 0; }

        /** 原圖本身就不超過 600px：高畫質和一般尺寸一樣 */
        public boolean originalIsSmall() {
            return width > 0 && height > 0 && Math.max(width, height) <= 600;
        }

        public int frameCount() { return frames == null ? 0 : frames.length(); }

        public long totalDurationMs() {
            long t = 0;
            for (int i = 0; i < frameCount(); i++) t += frames.optJSONObject(i).optInt("delay", 100);
            return t;
        }

        String fileName() {
            String base = (title + (userName.isEmpty() ? "" : "_" + userName))
                    .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "").trim();
            if (base.length() > 60) base = base.substring(0, 60).trim();
            return (base.isEmpty() ? "pixiv" : base) + "_" + id + ".gif";
        }
    }

    public static final class Result {
        public final Uri uri;
        public final String fileName;
        public final int frameCount;
        public final long bytes;
        public final int width;
        public final int height;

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

    // ------------------------------------------------------------------ 作品資訊

    public static WorkInfo fetchWork(long id, String cookie) throws Exception {
        boolean loggedIn = cookie != null && cookie.matches("(?s).*PHPSESSID=\\d+_.*");
        JSONObject info = getJson("https://www.pixiv.net/ajax/illust/" + id + "?lang=zh_tw", id, cookie, loggedIn);
        if (info.optInt("illustType", -1) != 2) {
            throw new UserFacingException("這個作品不是動圖（ugoira），是一般插畫或漫畫。");
        }
        JSONObject meta = getJson("https://www.pixiv.net/ajax/illust/" + id + "/ugoira_meta?lang=zh_tw", id, cookie, loggedIn);

        WorkInfo w = new WorkInfo();
        w.id = id;
        w.title = info.optString("illustTitle", "");
        w.userId = info.optString("userId", "");
        w.userName = info.optString("userName", "");
        w.width = info.optInt("width", 0);
        w.height = info.optInt("height", 0);
        w.xRestrict = info.optInt("xRestrict", 0);
        w.src = meta.optString("src", "");
        w.originalSrc = meta.optString("originalSrc", "");
        if (w.originalSrc.isEmpty()) w.originalSrc = w.src;
        if (w.src.isEmpty()) w.src = w.originalSrc;
        if (w.src.isEmpty()) throw new UserFacingException("找不到動圖的檔案位置。");
        w.frames = meta.getJSONArray("frames");
        if (w.frames.length() == 0) throw new UserFacingException("這個動圖沒有任何影格。");

        // 作者頭像（失敗就算了）
        if (!w.userId.isEmpty()) {
            try {
                JSONObject u = getJson("https://www.pixiv.net/ajax/user/" + w.userId + "?full=0&lang=zh_tw", id, cookie, loggedIn);
                w.authorImageUrl = u.optString("imageBig", u.optString("image", ""));
            } catch (Exception ignored) {
            }
        }
        return w;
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
                        : "\n\n如果是 R-18 作品：請先到「個人首頁」登入 pixiv。";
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

    /** 下載檔案，進度換算成 from~to 的百分比 */
    public static void downloadFile(String url, File dest, Listener listener, int from, int to) throws Exception {
        File tmp = new File(dest.getPath() + ".part");
        HttpURLConnection c = open(url, "https://www.pixiv.net/", null);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new UserFacingException("下載影格失敗（HTTP " + code + "）。");
            long total = c.getContentLengthLong();
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int last = -1;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    int p = total > 0 ? from + (int) (done * (to - from) / total) : from;
                    if (p != last) {
                        last = p;
                        listener.onProgress("下載影格 " + formatSize(done)
                                + (total > 0 ? " / " + formatSize(total) : ""), p);
                    }
                }
            }
            if (!tmp.renameTo(dest)) throw new IOException("無法儲存暫存檔");
        } finally {
            c.disconnect();
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** 下載一張圖（頭像等），長邊縮到 maxSize 以內；失敗回傳 null */
    public static Bitmap fetchBitmap(String url, int maxSize) {
        if (url == null || url.isEmpty()) return null;
        try {
            HttpURLConnection c = open(url, "https://www.pixiv.net/", null);
            try {
                if (c.getResponseCode() != 200) return null;
                byte[] bytes;
                try (InputStream in = c.getInputStream()) {
                    bytes = readBytes(in);
                }
                Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (b == null) return null;
                int longSide = Math.max(b.getWidth(), b.getHeight());
                if (longSide > maxSize) {
                    float s = (float) maxSize / longSide;
                    Bitmap scaled = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)),
                            Math.max(1, Math.round(b.getHeight() * s)), true);
                    if (scaled != b) b.recycle();
                    b = scaled;
                }
                return b;
            } finally {
                c.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    static String readAll(InputStream in) throws IOException {
        return new String(readBytes(in), StandardCharsets.UTF_8);
    }

    static byte[] readBytes(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    // ------------------------------------------------------------------ 編碼與儲存

    /**
     * 把 zip 裡的影格轉成 GIF 存進相簿，並把第一格存成縮圖（thumbOut，可為 null）。
     * 進度換算成 from~to 的百分比。
     */
    public static Result encodeToGallery(Context context, File zipPath, WorkInfo work, boolean dither,
                                         File thumbOut, Listener listener, int from, int to) throws Exception {
        JSONArray frames = work.frames;
        String fileName = work.fileName();
        ContentResolver resolver = context.getContentResolver();
        try (ZipFile zip = new ZipFile(zipPath)) {
            Bitmap first = decodeFrame(zip, frames.getJSONObject(0).getString("file"));
            int w = first.getWidth();
            int h = first.getHeight();
            if (thumbOut != null) saveThumbnail(first, thumbOut);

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
                                from + (i + 1) * (to - from) / n);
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

    private static void saveThumbnail(Bitmap frame, File out) {
        try {
            File dir = out.getParentFile();
            if (dir != null && !dir.exists()) //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            Bitmap t = frame;
            if (frame.getWidth() > 720) {
                int h = Math.round(frame.getHeight() * 720f / frame.getWidth());
                t = Bitmap.createScaledBitmap(frame, 720, Math.max(1, h), true);
            }
            try (OutputStream os = new FileOutputStream(out)) {
                t.compress(Bitmap.CompressFormat.JPEG, 85, os);
            }
            if (t != frame) t.recycle();
        } catch (Exception ignored) {
            // 縮圖失敗不影響下載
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
