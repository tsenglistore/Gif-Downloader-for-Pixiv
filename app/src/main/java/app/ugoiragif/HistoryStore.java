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

    private HistoryStore() {}

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), "history.json");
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
        List<Record> list = new ArrayList<>();
        File f = file(ctx);
        if (!f.exists()) return list;
        try (FileInputStream in = new FileInputStream(f)) {
            JSONArray arr = new JSONArray(UgoiraDownloader.readAll(in));
            for (int i = 0; i < arr.length(); i++) list.add(Record.fromJson(arr.getJSONObject(i)));
        } catch (Exception ignored) {
        }
        return list;
    }

    private static void save(Context ctx, List<Record> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Record r : list) arr.put(r.toJson());
            File tmp = new File(ctx.getFilesDir(), "history.json.tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(file(ctx));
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
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (Record r : list) keys.add(r.id + "_" + r.time);
        for (Record r : incoming) {
            if (!keys.add(r.id + "_" + r.time)) continue;
            // 路徑換成這台手機上的位置（檔案稍後才從雲端下載）
            r.thumbPath = thumbFile(ctx, r.id, r.time).getAbsolutePath();
            r.avatarPath = r.userId.isEmpty() ? "" : authorAvatarFile(ctx, r.userId).getAbsolutePath();
            list.add(r);
        }
        list.sort((x, y) -> Long.compare(y.time, x.time));
        while (list.size() > MAX_RECORDS) list.remove(list.size() - 1);
        save(ctx, list);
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
