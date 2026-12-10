package app.ugoiragif;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 我的最愛（以作品 ID 為單位）。跟下載紀錄一樣，每個 Google 帳號各一份。
 * 取消收藏也會留下「取消＋時間」，雲端同步時以較新的那次操作為準，兩支手機之間也不會互相蓋掉。
 */
final class FavoritesStore {

    static final class Entry {
        final long id;
        boolean fav;
        long time;
        Entry(long id, boolean fav, long time) { this.id = id; this.fav = fav; this.time = time; }
    }

    private FavoritesStore() {}

    private static File fileFor(Context ctx, String profile) {
        if (HistoryStore.LOCAL.equals(profile)) return new File(ctx.getFilesDir(), "favorites.json");
        return new File(ctx.getFilesDir(), "favorites_" + profile.replaceAll("[^A-Za-z0-9._@-]", "_") + ".json");
    }

    private static File file(Context ctx) {
        return fileFor(ctx, HistoryStore.profile(ctx));
    }

    static synchronized boolean isFavorite(Context ctx, long id) {
        Entry e = load(ctx).get(id);
        return e != null && e.fav;
    }

    /** 收藏中的作品 ID，最近收藏的在前 */
    static synchronized List<Long> favoriteIds(Context ctx) {
        List<Entry> list = new ArrayList<>();
        for (Entry e : load(ctx).values()) if (e.fav) list.add(e);
        list.sort((x, y) -> Long.compare(y.time, x.time));
        List<Long> ids = new ArrayList<>();
        for (Entry e : list) ids.add(e.id);
        return ids;
    }

    static synchronized void set(Context ctx, long id, boolean fav) {
        Map<Long, Entry> map = load(ctx);
        map.put(id, new Entry(id, fav, System.currentTimeMillis()));
        saveFile(file(ctx), map);
        CloudBackup.requestSync(ctx);
    }

    /** 切換收藏；回傳切換後是否為收藏 */
    static boolean toggle(Context ctx, long id) {
        boolean now = !isFavorite(ctx, id);
        set(ctx, id, now);
        return now;
    }

    /** 記憶體快取（格狀清單每一格都會查，避免每次讀檔） */
    private static File cachedFile;
    private static long cachedModified = -1;
    private static Map<Long, Entry> cached;

    static synchronized Map<Long, Entry> load(Context ctx) {
        File f = file(ctx);
        if (cached != null && f.equals(cachedFile) && f.lastModified() == cachedModified) return new HashMap<>(cached);
        Map<Long, Entry> m = loadFile(f);
        cachedFile = f;
        cachedModified = f.lastModified();
        cached = m;
        return new HashMap<>(m);
    }

    // ------------------------------------------------------------------ 雲端同步用

    static synchronized byte[] toJsonBytes(Context ctx) {
        return toJson(load(ctx)).getBytes(StandardCharsets.UTF_8);
    }

    /** 把雲端的版本併進來（每個作品以較新的操作為準）；回傳手機上的資料是否有變 */
    static synchronized boolean mergeIn(Context ctx, byte[] remoteJson) {
        Map<Long, Entry> local = load(ctx);
        boolean changed = false;
        try {
            Map<Long, Entry> remote = parse(new String(remoteJson, StandardCharsets.UTF_8));
            for (Entry r : remote.values()) {
                Entry l = local.get(r.id);
                if (l == null || r.time > l.time) {
                    local.put(r.id, r);
                    changed = true;
                }
            }
        } catch (Exception ignored) {
        }
        if (changed) saveFile(file(ctx), local);
        return changed;
    }

    /** 第一次綁定 Google 帳號：未綁定時的收藏併進這個帳號 */
    static synchronized void migrateLocalTo(Context ctx, String email) {
        File local = fileFor(ctx, HistoryStore.LOCAL);
        if (!local.exists()) return;
        File target = fileFor(ctx, email);
        Map<Long, Entry> merged = loadFile(target);
        for (Entry e : loadFile(local).values()) {
            Entry t = merged.get(e.id);
            if (t == null || e.time > t.time) merged.put(e.id, e);
        }
        saveFile(target, merged);
        //noinspection ResultOfMethodCallIgnored
        local.delete();
    }

    // ------------------------------------------------------------------ 檔案

    private static Map<Long, Entry> loadFile(File f) {
        if (!f.exists()) return new HashMap<>();
        try (FileInputStream in = new FileInputStream(f)) {
            return parse(UgoiraDownloader.readAll(in));
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    private static Map<Long, Entry> parse(String json) throws Exception {
        Map<Long, Entry> map = new HashMap<>();
        JSONArray arr = new JSONObject(json).optJSONArray("items");
        if (arr == null) return map;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            long id = o.getLong("id");
            map.put(id, new Entry(id, o.optBoolean("fav", true), o.optLong("t", 0)));
        }
        return map;
    }

    private static String toJson(Map<Long, Entry> map) {
        try {
            JSONArray arr = new JSONArray();
            for (Entry e : map.values()) {
                arr.put(new JSONObject().put("id", e.id).put("fav", e.fav).put("t", e.time));
            }
            return new JSONObject().put("items", arr).toString();
        } catch (Exception e) {
            return "{\"items\":[]}";
        }
    }

    private static void saveFile(File target, Map<Long, Entry> map) {
        cached = null; // 寫入後重讀
        try {
            File tmp = new File(target.getPath() + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(toJson(map).getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(target);
        } catch (Exception ignored) {
        }
    }
}
