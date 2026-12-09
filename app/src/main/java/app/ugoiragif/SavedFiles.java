package app.ugoiragif;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 找出相簿裡已經存過的作品／頁面，避免重複儲存；也負責清掉已經重複的檔案。
 * 「同一張」的判斷：同一個作品 ID ＋ 同一個頁碼（動圖算一張），不管畫質或副檔名。
 */
final class SavedFiles {

    static final int REQ_DELETE = 4402;
    /** 動圖 GIF 用的「頁碼」 */
    static final int GIF = -1;

    private static final String ROOT = "Pictures/Pixiv/";
    /** 例：標題_作者_12345678_p0.png、標題_作者_12345678.gif、Android 自動改名的「… (1).jpg」 */
    private static final Pattern NAME = Pattern.compile(
            "_(\\d{5,12})(?:_p(\\d+))?(?:\\s*\\(\\d+\\))?\\.(gif|png|jpe?g|webp)$", Pattern.CASE_INSENSITIVE);
    private static final Handler main = new Handler(Looper.getMainLooper());

    private SavedFiles() {}

    static final class Item {
        Uri uri;
        long id;
        int page;
        long size;
        long added;
    }

    // ------------------------------------------------------------------ 已存過的頁面

    /** 這個作品已經存在相簿裡的頁碼（動圖是 GIF = -1）。請在背景執行緒呼叫。 */
    static Set<Integer> savedPages(Context ctx, long id) {
        Set<Integer> pages = new HashSet<>();
        for (Item it : scan(ctx, "%_" + id + "%")) if (it.id == id) pages.add(it.page);
        // 紀錄裡有、但這台手機看不到列表的檔案（例如重裝後沒給相簿權限）：確認檔案還在才算
        ContentResolver resolver = ctx.getContentResolver();
        for (HistoryStore.Record r : HistoryStore.loadAllProfiles(ctx)) {
            if (r.id != id) continue;
            for (int i = 0; i < r.pageCount(); i++) {
                int page = r.isIllust() ? (i < r.pageNums.size() ? r.pageNums.get(i) : i) : GIF;
                if (pages.contains(page)) continue;
                String u = r.uriAt(i);
                if (u != null && !u.isEmpty() && exists(resolver, Uri.parse(u))) pages.add(page);
            }
        }
        return pages;
    }

    private static boolean exists(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri, new String[]{MediaStore.MediaColumns._ID}, null, null, null)) {
            return c != null && c.moveToFirst();
        } catch (SecurityException e) {
            return true; // 沒權限確認，當作還在
        } catch (Exception e) {
            return false;
        }
    }

    /** 列出 Pictures/Pixiv/ 底下、檔名看得出作品 ID 的檔案 */
    private static List<Item> scan(Context ctx, String nameLike) {
        List<Item> out = new ArrayList<>();
        String sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
        String[] args = {ROOT + "%"};
        if (nameLike != null) {
            sel += " AND " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
            args = new String[]{ROOT + "%", nameLike};
        }
        try (Cursor c = ctx.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED},
                sel, args, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                Matcher m = NAME.matcher(name == null ? "" : name);
                if (!m.find()) continue;
                Item it = new Item();
                it.uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                it.id = Long.parseLong(m.group(1));
                boolean gif = "gif".equalsIgnoreCase(m.group(3));
                it.page = gif ? GIF : (m.group(2) != null ? Integer.parseInt(m.group(2)) : 0);
                it.size = c.getLong(2);
                it.added = c.getLong(3);
                out.add(it);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    // ------------------------------------------------------------------ 清除重複

    static final class Duplicate {
        final Uri uri;      // 要刪的
        final Uri keep;     // 保留的那份
        Duplicate(Uri uri, Uri keep) { this.uri = uri; this.keep = keep; }
    }

    interface FoundCallback { void onFound(List<Duplicate> duplicates); }

    interface DoneCallback { void onDone(int deleted); }

    /** 在背景找出重複的檔案；每一張保留檔案最大（畫質最好）的那份 */
    static void findDuplicates(Context context, FoundCallback cb) {
        Context ctx = context.getApplicationContext();
        new Thread(() -> {
            Map<String, List<Item>> groups = new LinkedHashMap<>();
            for (Item it : scan(ctx, null)) {
                String key = it.id + "_" + it.page;
                List<Item> g = groups.get(key);
                if (g == null) groups.put(key, g = new ArrayList<>());
                g.add(it);
            }
            List<Duplicate> dups = new ArrayList<>();
            for (List<Item> g : groups.values()) {
                if (g.size() < 2) continue;
                Item best = g.get(0);
                for (Item it : g) {
                    if (it.size > best.size || (it.size == best.size && it.added < best.added)) best = it;
                }
                for (Item it : g) if (it != best) dups.add(new Duplicate(it.uri, best.uri));
            }
            main.post(() -> cb.onFound(dups));
        }, "find-duplicates").start();
    }

    /** 等使用者在 Android 對話框同意後才能刪的檔案 */
    private static final List<Duplicate> pending = new ArrayList<>();
    private static DoneCallback pendingCb;
    private static int deletedBeforeAsk;

    /** 刪除重複檔案：App 自己存的直接刪；其他的跳出 Android 的確認視窗 */
    static void delete(Activity a, List<Duplicate> dups, DoneCallback cb) {
        Context ctx = a.getApplicationContext();
        new Thread(() -> {
            ContentResolver resolver = ctx.getContentResolver();
            List<Duplicate> done = new ArrayList<>();
            List<Duplicate> needAsk = new ArrayList<>();
            for (Duplicate d : dups) {
                try {
                    if (resolver.delete(d.uri, null, null) > 0) done.add(d);
                } catch (SecurityException e) {
                    needAsk.add(d);
                } catch (Exception ignored) {
                }
            }
            remapHistory(ctx, done);
            int n = done.size();
            main.post(() -> {
                if (!needAsk.isEmpty() && Build.VERSION.SDK_INT >= 30) {
                    List<Uri> uris = new ArrayList<>();
                    for (Duplicate d : needAsk) uris.add(d.uri);
                    try {
                        PendingIntent pi = MediaStore.createDeleteRequest(a.getContentResolver(), uris);
                        synchronized (pending) {
                            pending.clear();
                            pending.addAll(needAsk);
                        }
                        pendingCb = cb;
                        deletedBeforeAsk = n;
                        a.startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0, null);
                        return;
                    } catch (Exception ignored) {
                    }
                }
                cb.onDone(n);
            });
        }, "delete-duplicates").start();
    }

    /** Android 的刪除確認視窗關閉後 */
    static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_DELETE) return false;
        List<Duplicate> list;
        synchronized (pending) {
            list = new ArrayList<>(pending);
            pending.clear();
        }
        DoneCallback cb = pendingCb;
        pendingCb = null;
        int before = deletedBeforeAsk;
        Context ctx = a.getApplicationContext();
        if (resultCode == Activity.RESULT_OK) {
            new Thread(() -> {
                remapHistory(ctx, list);
                main.post(() -> { if (cb != null) cb.onDone(before + list.size()); });
            }, "delete-duplicates-done").start();
        } else if (cb != null) {
            cb.onDone(before);
        }
        return true;
    }

    /** 下載紀錄裡指向被刪檔案的，改指向保留的那份 */
    private static void remapHistory(Context ctx, List<Duplicate> deleted) {
        if (deleted.isEmpty()) return;
        Map<String, String> map = new HashMap<>();
        for (Duplicate d : deleted) map.put(d.uri.toString(), d.keep.toString());
        HistoryStore.remapUris(ctx, map);
    }

    static boolean canSeeAllPhotos(Context ctx) {
        String p = Build.VERSION.SDK_INT >= 33 ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
        return ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    static String photoPermission() {
        return Build.VERSION.SDK_INT >= 33 ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
    }
}
