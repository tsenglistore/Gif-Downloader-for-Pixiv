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

    /** 插畫／漫畫的其中一張 */
    public static final class PageInfo {
        public int index;          // pixiv 頁碼 p0、p1…
        public String regular = ""; // 長邊 1200px 的 JPG
        public String original = ""; // 原圖（PNG 或 JPG）
        public int width;
        public int height;

        String url(boolean hq) { return hq && !original.isEmpty() ? original : regular; }

        String ext(boolean hq) {
            String u = url(hq);
            int q = u.indexOf('?');
            if (q >= 0) u = u.substring(0, q);
            int dot = u.lastIndexOf('.');
            String e = dot >= 0 ? u.substring(dot + 1).toLowerCase(java.util.Locale.US) : "jpg";
            return e.matches("png|jpe?g|gif|webp") ? (e.equals("jpeg") ? "jpg" : e) : "jpg";
        }
    }

    /** 一個作品的資訊（動圖或插畫／漫畫） */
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
        /** 0 = 插畫、1 = 漫畫、2 = 動圖 */
        public int illustType = 2;
        public java.util.List<PageInfo> pages = new java.util.ArrayList<>();

        public boolean isUgoira() { return illustType == 2; }

        public String typeName() { return illustType == 2 ? "ugoira" : (illustType == 1 ? "manga" : "illust"); }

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

        /** 插畫檔名：標題_作者_ID_p0.png */
        String pageFileName(PageInfo p, boolean hq) {
            String gif = fileName();
            return gif.substring(0, gif.length() - 4) + "_p" + p.index + "." + p.ext(hq);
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
        JSONObject info = getJson("https://www.pixiv.net/ajax/illust/" + id + "?lang=zh_tw", id, cookie, loggedIn)
                .getJSONObject("body");
        int type = info.optInt("illustType", -1);
        if (type < 0 || type > 2) throw new UserFacingException("不支援這種作品類型。");

        WorkInfo w = new WorkInfo();
        w.id = id;
        w.illustType = type;
        w.title = info.optString("illustTitle", "");
        w.userId = info.optString("userId", "");
        w.userName = info.optString("userName", "");
        w.width = info.optInt("width", 0);
        w.height = info.optInt("height", 0);
        w.xRestrict = info.optInt("xRestrict", 0);

        if (type == 2) {
            JSONObject meta = getJson("https://www.pixiv.net/ajax/illust/" + id + "/ugoira_meta?lang=zh_tw",
                    id, cookie, loggedIn).getJSONObject("body");
            w.src = meta.optString("src", "");
            w.originalSrc = meta.optString("originalSrc", "");
            if (w.originalSrc.isEmpty()) w.originalSrc = w.src;
            if (w.src.isEmpty()) w.src = w.originalSrc;
            if (w.src.isEmpty()) throw new UserFacingException("找不到動圖的檔案位置。");
            w.frames = meta.getJSONArray("frames");
            if (w.frames.length() == 0) throw new UserFacingException("這個動圖沒有任何影格。");
        } else {
            JSONArray arr = getJson("https://www.pixiv.net/ajax/illust/" + id + "/pages?lang=zh_tw",
                    id, cookie, loggedIn).getJSONArray("body");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                JSONObject urls = o.optJSONObject("urls");
                PageInfo pg = new PageInfo();
                pg.index = i;
                if (urls != null) {
                    pg.regular = urls.optString("regular", "");
                    pg.original = urls.optString("original", "");
                }
                if (pg.regular.isEmpty()) pg.regular = pg.original;
                pg.width = o.optInt("width", 0);
                pg.height = o.optInt("height", 0);
                if (!pg.regular.isEmpty()) w.pages.add(pg);
            }
            if (w.pages.isEmpty()) throw new UserFacingException("找不到這個作品的圖片。");
            w.width = w.pages.get(0).width > 0 ? w.pages.get(0).width : w.width;
            w.height = w.pages.get(0).height > 0 ? w.pages.get(0).height : w.height;
        }

        // 作者頭像（失敗就算了）
        if (!w.userId.isEmpty()) {
            try {
                JSONObject u = getJson("https://www.pixiv.net/ajax/user/" + w.userId + "?full=0&lang=zh_tw",
                        id, cookie, loggedIn).getJSONObject("body");
                w.authorImageUrl = u.optString("imageBig", u.optString("image", ""));
            } catch (Exception ignored) {
            }
        }
        return w;
    }

    /** 只查作者名與標題（整理舊檔案用）；失敗回傳 null */
    static WorkInfo fetchBasicInfo(long id, String cookie) {
        try {
            JSONObject b = getJson("https://www.pixiv.net/ajax/illust/" + id + "?lang=zh_tw", id, cookie, false)
                    .getJSONObject("body");
            WorkInfo w = new WorkInfo();
            w.id = id;
            w.userName = b.optString("userName", "");
            w.title = b.optString("illustTitle", "");
            return w;
        } catch (Exception e) {
            return null;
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

    /** 網路暫時斷線（例如進電梯、切換 Wi-Fi）時自動重試的次數 */
    static final int MAX_ATTEMPTS = 3;

    /** 這種錯誤值得重試：連線被切斷、逾時、暫時找不到伺服器 */
    static boolean isTransient(Throwable e) {
        return e instanceof java.net.SocketException || e instanceof java.io.InterruptedIOException
                || e instanceof java.net.UnknownHostException || e instanceof javax.net.ssl.SSLException
                || (e instanceof IOException && !(e instanceof java.io.FileNotFoundException));
    }

    private static void waitBeforeRetry(int attempt) throws InterruptedException {
        Thread.sleep(3000L * attempt); // 3 秒、6 秒
    }

    private static JSONObject getJson(String url, long id, String cookie, boolean loggedIn) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                return getJsonOnce(url, id, cookie, loggedIn);
            } catch (UserFacingException e) {
                throw e;
            } catch (Exception e) {
                if (attempt >= MAX_ATTEMPTS || !isTransient(e)) throw e;
                waitBeforeRetry(attempt);
            }
        }
    }

    private static JSONObject getJsonOnce(String url, long id, String cookie, boolean loggedIn) throws Exception {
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
            return json;
        } finally {
            c.disconnect();
        }
    }

    /** 下載檔案，進度換算成 from~to 的百分比 */
    /** 下載檔案；網路暫時斷線時自動重試（最多 3 次） */
    public static void downloadFile(String url, File dest, Listener listener, int from, int to) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                downloadFileOnce(url, dest, listener, from, to);
                return;
            } catch (UserFacingException e) {
                throw e;
            } catch (Exception e) {
                if (attempt >= MAX_ATTEMPTS || !isTransient(e)) throw e;
                listener.onProgress("網路中斷，" + (3 * attempt) + " 秒後重試（第 " + (attempt + 1) + " / "
                        + MAX_ATTEMPTS + " 次）…", from);
                waitBeforeRetry(attempt);
            }
        }
    }

    private static void downloadFileOnce(String url, File dest, Listener listener, int from, int to) throws Exception {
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
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, GalleryOrganizer.folderFor(work.userName));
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

    /** 一張存好的插畫 */
    public static final class SavedPage {
        public Uri uri;
        public String mime;
        public int pageNum;
        public long bytes;
        public int width;
        public int height;
        public File thumb;
    }

    /** 預覽用的 1200px 圖片暫存位置（不勾高畫質時，存檔直接沿用，不用再下載一次） */
    static File previewPageFile(Context ctx, long id, int page) {
        return new File(ctx.getCacheDir(), "page_" + id + "_" + page + ".jpg");
    }

    /**
     * 把選到的頁面存進相簿 Pictures/Pixiv。hq = 原圖，否則 1200px JPG。
     * thumbFor：每張縮圖要存在哪裡（可為 null）。
     */
    public static java.util.List<SavedPage> savePages(Context context, WorkInfo work, java.util.List<PageInfo> selected,
                                                      boolean hq, java.util.function.IntFunction<File> thumbFor,
                                                      Listener listener) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        java.util.List<SavedPage> saved = new java.util.ArrayList<>();
        int n = selected.size();
        try {
            for (int i = 0; i < n; i++) {
                PageInfo pg = selected.get(i);
                int from = i * 100 / n;
                int to = (i + 1) * 100 / n;
                String label = "第 " + (i + 1) + " / " + n + " 張";

                // 1. 取得檔案：不勾高畫質而且預覽已經下載過，就直接沿用
                File src;
                boolean temp;
                File cached = previewPageFile(context, work.id, pg.index);
                if (!hq && cached.exists() && pg.url(false).equals(pg.regular)) {
                    src = cached;
                    temp = false;
                    listener.onProgress(label, from);
                } else {
                    src = new File(context.getCacheDir(), "save_" + work.id + "_" + pg.index + "." + pg.ext(hq));
                    temp = true;
                    downloadFile(pg.url(hq), src, (msg, p) -> listener.onProgress(label + "：" + msg, p), from, to);
                }

                try {
                    // 2. 寫進相簿
                    String ext = pg.ext(hq);
                    String mime = ext.equals("png") ? "image/png" : ext.equals("gif") ? "image/gif"
                            : ext.equals("webp") ? "image/webp" : "image/jpeg";
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, work.pageFileName(pg, hq));
                    values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                            GalleryOrganizer.folderFor(work.userName));
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new UserFacingException("無法在相簿建立檔案。");
                    boolean ok = false;
                    try {
                        try (OutputStream out = resolver.openOutputStream(uri);
                             InputStream in = new java.io.FileInputStream(src)) {
                            if (out == null) throw new UserFacingException("無法寫入相簿。");
                            byte[] buf = new byte[64 * 1024];
                            int r;
                            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                        }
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

                    // 3. 尺寸與縮圖
                    SavedPage sp = new SavedPage();
                    sp.uri = uri;
                    sp.mime = mime;
                    sp.pageNum = pg.index;
                    sp.bytes = src.length();
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(src.getAbsolutePath(), bounds);
                    sp.width = bounds.outWidth > 0 ? bounds.outWidth : pg.width;
                    sp.height = bounds.outHeight > 0 ? bounds.outHeight : pg.height;
                    if (thumbFor != null) {
                        File t = thumbFor.apply(pg.index);
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inSampleSize = 1;
                        while (sp.width / (o.inSampleSize * 2) >= 720) o.inSampleSize *= 2;
                        Bitmap b = BitmapFactory.decodeFile(src.getAbsolutePath(), o);
                        if (b != null) {
                            saveThumbnail(b, t);
                            b.recycle();
                            if (t.exists()) sp.thumb = t;
                        }
                    }
                    saved.add(sp);
                    listener.onProgress(label + " 完成", to);
                } finally {
                    if (temp) //noinspection ResultOfMethodCallIgnored
                        src.delete();
                }
            }
        } catch (Exception e) {
            // 中途失敗：已經存好的那幾張保留在相簿，但仍要回報錯誤
            if (saved.isEmpty()) throw e;
            throw new PartialSaveException(saved, e);
        }
        return saved;
    }

    /** 部分頁面已經存好、後面失敗 */
    public static final class PartialSaveException extends Exception {
        public final java.util.List<SavedPage> saved;

        PartialSaveException(java.util.List<SavedPage> saved, Exception cause) {
            super(cause.getMessage(), cause);
            this.saved = saved;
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
