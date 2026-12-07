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
import java.util.List;

/** 下載紀錄，存成 App 內部的 history.json。 */
final class HistoryStore {

    static final class Record {
        long id;
        long time;
        String title = "";
        String userId = "";
        String userName = "";
        String uri = "";
        int width;
        int height;
        int frames;
        long bytes;
        boolean hq;
        boolean r18;
        String thumbPath = "";
        String avatarPath = "";

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("time", time);
            o.put("title", title);
            o.put("userId", userId);
            o.put("userName", userName);
            o.put("uri", uri);
            o.put("width", width);
            o.put("height", height);
            o.put("frames", frames);
            o.put("bytes", bytes);
            o.put("hq", hq);
            o.put("r18", r18);
            o.put("thumb", thumbPath);
            o.put("avatar", avatarPath);
            return o;
        }

        static Record fromJson(JSONObject o) {
            Record r = new Record();
            r.id = o.optLong("id");
            r.time = o.optLong("time");
            r.title = o.optString("title", "");
            r.userId = o.optString("userId", "");
            r.userName = o.optString("userName", "");
            r.uri = o.optString("uri", "");
            r.width = o.optInt("width");
            r.height = o.optInt("height");
            r.frames = o.optInt("frames");
            r.bytes = o.optLong("bytes");
            r.hq = o.optBoolean("hq");
            r.r18 = o.optBoolean("r18");
            r.thumbPath = o.optString("thumb", "");
            r.avatarPath = o.optString("avatar", "");
            return r;
        }
    }

    private static final int MAX_RECORDS = 500;
    /** 沒有綁定 Google 帳號時的紀錄 */
    static final String LOCAL = "local";

    private HistoryStore() {}

    // ------------------------------------------------------------------ 每個 Google 帳號各一份紀錄

    static synchronized String profile(Context ctx) {
        return ctx.getSharedPreferences("history", Context.MODE_PRIVATE).getString("profile", LOCAL);
    }

    static synchronized void setProfile(Context ctx, String key) {
        ctx.getSharedPreferences("history", Context.MODE_PRIVATE).edit().putString("profile", key).commit();
    }

    private static File fileFor(Context ctx, String profile) {
        if (LOCAL.equals(profile)) return new File(ctx.getFilesDir(), "history.json");
        return new File(ctx.getFilesDir(), "history_" + profile.replaceAll("[^A-Za-z0-9._@-]", "_") + ".json");
    }

    private static File file(Context ctx) {
        return fileFor(ctx, profile(ctx));
    }

    /** 第一次綁定 Google 帳號：把未綁定時的紀錄併進這個帳號（不會丟） */
    static synchronized void migrateLocalTo(Context ctx, String email) {
        File local = fileFor(ctx, LOCAL);
        if (!local.exists()) return;
        File target = fileFor(ctx, email);
        List<Record> merged = loadFile(target);
        mergeInto(ctx, merged, loadFile(local), false);
        saveFile(ctx, target, merged);
        //noinspection ResultOfMethodCallIgnored
        local.delete();
    }

    static File thumbFile(Context ctx, long id, long time) {
        return new File(new File(ctx.getFilesDir(), "thumbs"), id + "_" + time + ".jpg");
    }

    static File authorAvatarFile(Context ctx, String userId) {
        File dir = new File(ctx.getFilesDir(), "authors");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, userId + ".png");
    }

    static synchronized List<Record> load(Context ctx) {
        return loadFile(file(ctx));
    }

    private static List<Record> loadFile(File f) {
        List<Record> list = new ArrayList<>();
        if (!f.exists()) return list;
        try (FileInputStream in = new FileInputStream(f)) {
            JSONArray arr = new JSONArray(UgoiraDownloader.readAll(in));
            for (int i = 0; i < arr.length(); i++) list.add(Record.fromJson(arr.getJSONObject(i)));
        } catch (Exception ignored) {
        }
        return list;
    }

    private static void save(Context ctx, List<Record> list) {
        saveFile(ctx, file(ctx), list);
    }

    private static void saveFile(Context ctx, File target, List<Record> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Record r : list) arr.put(r.toJson());
            File tmp = new File(target.getPath() + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(target);
        } catch (Exception ignored) {
        }
    }

    static synchronized void add(Context ctx, Record r) {
        List<Record> list = load(ctx);
        list.add(0, r);
        while (list.size() > MAX_RECORDS) {
            Record old = list.remove(list.size() - 1);
            deleteThumb(old);
        }
        save(ctx, list);
    }

    static synchronized void remove(Context ctx, long time) {
        List<Record> list = load(ctx);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).time == time) {
                deleteThumb(list.remove(i));
                break;
            }
        }
        save(ctx, list);
    }

    /** 把雲端的紀錄併進手機（同一筆不重複），兩邊都保留 */
    static synchronized void mergeIn(Context ctx, List<Record> incoming) {
        List<Record> list = load(ctx);
        mergeInto(ctx, list, incoming, true);
        save(ctx, list);
    }

    private static void mergeInto(Context ctx, List<Record> list, List<Record> incoming, boolean fixPaths) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (Record r : list) keys.add(r.id + "_" + r.time);
        for (Record r : incoming) {
            if (!keys.add(r.id + "_" + r.time)) continue;
            if (fixPaths) {
                // 路徑換成這台手機上的位置（檔案稍後才從雲端下載）
                r.thumbPath = thumbFile(ctx, r.id, r.time).getAbsolutePath();
                r.avatarPath = r.userId.isEmpty() ? "" : authorAvatarFile(ctx, r.userId).getAbsolutePath();
            }
            list.add(r);
        }
        list.sort((x, y) -> Long.compare(y.time, x.time));
        while (list.size() > MAX_RECORDS) list.remove(list.size() - 1);
    }

    /** 只更新縮圖／頭像路徑（不會蓋掉同步期間新增的紀錄） */
    static synchronized void updatePaths(Context ctx, List<Record> updated) {
        java.util.Map<Long, Record> byTime = new java.util.HashMap<>();
        for (Record r : updated) byTime.put(r.time, r);
        List<Record> list = load(ctx);
        for (Record r : list) {
            Record u = byTime.get(r.time);
            if (u != null && u.id == r.id) {
                r.thumbPath = u.thumbPath;
                r.avatarPath = u.avatarPath;
            }
        }
        save(ctx, list);
    }

    static synchronized void clear(Context ctx) {
        for (Record r : load(ctx)) deleteThumb(r);
        save(ctx, new ArrayList<>());
    }

    private static void deleteThumb(Record r) {
        if (r.thumbPath != null && !r.thumbPath.isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            new File(r.thumbPath).delete();
        }
    }
}
