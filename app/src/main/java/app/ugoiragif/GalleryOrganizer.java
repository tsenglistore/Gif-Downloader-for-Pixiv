package app.ugoiragif;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 相簿資料夾規則：Pictures/Pixiv/作者名/檔案（同一位作者的作品放在一起）
 * 也負責把舊檔案（Pictures/Pixiv/ 底下任何位置）搬到新資料夾。
 */
final class GalleryOrganizer {

    static final int REQ_WRITE = 4401;
    private static final String ROOT = "Pictures/Pixiv/";
    private static final Pattern ID_IN_NAME =
            Pattern.compile("_(\\d{5,12})(?:_p\\d+)?\\.(?:gif|png|jpe?g|webp)$", Pattern.CASE_INSENSITIVE);
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** 需要使用者同意才能搬的檔案：uri → 目標資料夾 */
    private static final Map<String, String> pending = new LinkedHashMap<>();

    interface Callback {
        /** moved：搬好的數量；needPermission：要使用者同意才能搬的數量；failed：搬不動的數量 */
        void onResult(int moved, int needPermission, int failed);
    }

    private GalleryOrganizer() {}

    // ------------------------------------------------------------------ 資料夾規則

    /** 例：Pictures/Pixiv/Sa-fu/ */
    static String folderFor(String author) {
        return ROOT + clean(author, "未知作者") + "/";
    }

    /** 去掉資料夾名稱不能用的字元 */
    static String clean(String s, String fallback) {
        String t = s == null ? "" : s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "").trim();
        t = t.replaceAll("^[.\\s]+|[.\\s]+$", "");
        if (t.length() > 50) t = t.substring(0, 50).trim();
        return t.isEmpty() ? fallback : t;
    }

    // ------------------------------------------------------------------ 搬移舊檔案

    /** 在背景整理；結果在主執行緒回呼 */
    static void organize(Context context, Callback cb) {
        Context ctx = context.getApplicationContext();
        String cookie = PixivSession.cookieHeader();
        new Thread(() -> {
            int moved = 0, failed = 0;
            Map<String, String> targets = new LinkedHashMap<>();
            Map<String, String> oldFolders = new HashMap<>();   // uri → 目前資料夾（之後清空舊資料夾用）

            // 每個作品只算一次資料夾：紀錄裡有作者名就直接用，否則向 pixiv 查作者名
            Map<Long, String> folderById = new HashMap<>();
            Map<Long, HistoryStore.Record> recordById = new HashMap<>();
            List<HistoryStore.Record> records = HistoryStore.loadAllProfiles(ctx);
            for (HistoryStore.Record r : records) {
                HistoryStore.Record prev = recordById.get(r.id);
                if (prev == null || (prev.userName.isEmpty() && !r.userName.isEmpty())) recordById.put(r.id, r);
            }

            // 1. 下載紀錄裡的檔案（所有 Google 帳號的紀錄都算）
            for (HistoryStore.Record r : records) {
                String folder = folderForWork(ctx, r.id, recordById.get(r.id), cookie, folderById);
                if (folder == null) continue;
                for (int i = 0; i < r.pageCount(); i++) {
                    String u = r.uriAt(i);
                    if (u != null && !u.isEmpty()) targets.put(u, folder);
                }
            }

            // 2. Pictures/Pixiv/ 底下（任何一層）不在紀錄裡的檔案：從檔名找作品 ID
            ContentResolver resolver = ctx.getContentResolver();
            try (Cursor c = resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.RELATIVE_PATH},
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", new String[]{ROOT + "%"}, null)) {
                while (c != null && c.moveToNext()) {
                    String uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            c.getLong(0)).toString();
                    String rel = c.getString(2);
                    oldFolders.put(uri, rel);
                    if (targets.containsKey(uri)) continue;
                    if (isAuthorFolder(rel)) continue; // 已經在某個作者資料夾裡，不用向 pixiv 查
                    Matcher m = ID_IN_NAME.matcher(c.getString(1) == null ? "" : c.getString(1));
                    if (!m.find()) continue;
                    long id = Long.parseLong(m.group(1));
                    String folder = folderForWork(ctx, id, recordById.get(id), cookie, folderById);
                    if (folder != null) targets.put(uri, folder);
                }
            } catch (Exception ignored) {
            }

            // 3. 搬移
            List<String> needPermission = new ArrayList<>();
            for (Map.Entry<String, String> e : targets.entrySet()) {
                int r = move(resolver, Uri.parse(e.getKey()), e.getValue());
                if (r == MOVED) moved++;
                else if (r == NEED_PERMISSION) needPermission.add(e.getKey());
                else if (r == FAILED) failed++;
            }
            synchronized (pending) {
                pending.clear();
                for (String u : needPermission) pending.put(u, targets.get(u));
            }
            removeEmptyFolders(new java.util.HashSet<>(oldFolders.values()));
            int m = moved, f = failed, p = needPermission.size();
            main.post(() -> cb.onResult(m, p, f));
        }, "organize-gallery").start();
    }

    /** Pictures/Pixiv/某某/ 這種剛好一層的作者資料夾 */
    private static boolean isAuthorFolder(String rel) {
        if (rel == null || !rel.startsWith(ROOT) || rel.length() <= ROOT.length()) return false;
        String rest = rel.substring(ROOT.length());
        return rest.endsWith("/") && rest.indexOf('/') == rest.length() - 1;
    }

    /** 算出這個作品該放的資料夾；查不到作品資訊又沒有紀錄時回傳 null（不搬） */
    private static String folderForWork(Context ctx, long id, HistoryStore.Record rec, String cookie,
                                        Map<Long, String> cache) {
        if (cache.containsKey(id)) return cache.get(id);
        String folder = null;
        if (rec != null && rec.userName != null && !rec.userName.isEmpty()) {
            folder = folderFor(rec.userName);
        } else {
            UgoiraDownloader.WorkInfo w = UgoiraDownloader.fetchBasicInfo(id, cookie);
            if (w != null) folder = folderFor(w.userName);
        }
        cache.put(id, folder);
        return folder;
    }

    /** 盡量刪掉搬空的舊資料夾（Pixiv 資料夾本身保留）；刪不掉就算了 */
    private static void removeEmptyFolders(java.util.Set<String> relativePaths) {
        java.io.File base = android.os.Environment.getExternalStorageDirectory();
        java.util.List<String> paths = new ArrayList<>(relativePaths);
        // 先刪比較深的資料夾
        paths.sort((x, y) -> Integer.compare(y.length(), x.length()));
        for (String rel : paths) {
            if (rel == null || !rel.startsWith(ROOT) || rel.equals(ROOT)) continue;
            String p = rel;
            while (p.startsWith(ROOT) && !p.equals(ROOT)) {
                java.io.File dir = new java.io.File(base, p);
                String[] children = dir.list();
                if (children == null || children.length > 0 || !dir.delete()) break;
                p = p.substring(0, p.lastIndexOf('/', p.length() - 2) + 1); // 往上一層
            }
        }
    }

    private static final int MOVED = 0, ALREADY = 1, NEED_PERMISSION = 2, FAILED = 3, MISSING = 4;

    private static int move(ContentResolver resolver, Uri uri, String folder) {
        // 先讀目前位置：已經在對的資料夾就不動；讀不到（檔案不在了，或重裝後還沒給讀取權限）就跳過，
        // 避免每天為了其實已經整理好的檔案跳出「同意搬移」
        boolean readable = false;
        try (Cursor c = resolver.query(uri, new String[]{MediaStore.MediaColumns.RELATIVE_PATH}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                readable = true;
                if (folder.equals(c.getString(0))) return ALREADY;
            }
        } catch (Exception ignored) {
        }
        if (!readable) return MISSING;
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
            int n = resolver.update(uri, v, null, null);
            if (n > 0) return MOVED;
            return readable ? FAILED : MISSING;
        } catch (SecurityException e) {
            return NEED_PERMISSION;
        } catch (Exception e) {
            return readable ? FAILED : MISSING;
        }
    }

    static boolean canAskPermission() {
        return Build.VERSION.SDK_INT >= 30;
    }

    /** 跳出 Android 的「允許修改這些檔案」對話框（Android 11 以上） */
    static void askPermission(Activity a) {
        if (!canAskPermission()) return;
        List<Uri> uris = new ArrayList<>();
        synchronized (pending) {
            for (String u : pending.keySet()) uris.add(Uri.parse(u));
        }
        if (uris.isEmpty()) return;
        try {
            PendingIntent pi = MediaStore.createWriteRequest(a.getContentResolver(), uris);
            a.startIntentSenderForResult(pi.getIntentSender(), REQ_WRITE, null, 0, 0, 0, null);
        } catch (Exception ignored) {
        }
    }

    /** 使用者同意後，再搬一次需要權限的檔案 */
    static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data, Callback cb) {
        if (requestCode != REQ_WRITE) return false;
        if (resultCode != Activity.RESULT_OK) {
            cb.onResult(0, pendingCount(), 0);
            return true;
        }
        ContentResolver resolver = a.getContentResolver();
        Map<String, String> todo;
        synchronized (pending) {
            todo = new LinkedHashMap<>(pending);
        }
        new Thread(() -> {
            int moved = 0, failed = 0;
            for (Map.Entry<String, String> e : todo.entrySet()) {
                int r = move(resolver, Uri.parse(e.getKey()), e.getValue());
                if (r == MOVED || r == ALREADY) {
                    moved++;
                    synchronized (pending) {
                        pending.remove(e.getKey());
                    }
                } else if (r != MISSING) {
                    failed++;
                } else {
                    synchronized (pending) {
                        pending.remove(e.getKey());
                    }
                }
            }
            int m = moved, f = failed;
            main.post(() -> cb.onResult(m, 0, f));
        }, "organize-gallery-retry").start();
        return true;
    }

    static int pendingCount() {
        synchronized (pending) {
            return pending.size();
        }
    }
}
