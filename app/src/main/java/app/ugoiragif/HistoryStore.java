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
        /** "ugoira"（動圖 GIF）、"illust"（插畫）、"manga"（漫畫） */
        String type = "ugoira";
        /** 插畫／漫畫：每一張存進相簿的檔案、對應 pixiv 的頁碼（p0、p1…）與縮圖 */
        List<String> uris = new ArrayList<>();
        List<Integer> pageNums = new ArrayList<>();
        List<String> pageThumbs = new ArrayList<>();
        List<String> mimes = new ArrayList<>();

        boolean isIllust() { return !"ugoira".equals(type); }

        /** 卡片裡可滑動的張數 */
        int pageCount() { return isIllust() ? uris.size() : 1; }

        String uriAt(int i) { return isIllust() ? uris.get(i) : uri; }

        String mimeAt(int i) {
            if (!isIllust()) return "image/gif";
            return i < mimes.size() ? mimes.get(i) : "image/*";
        }

        String thumbPathAt(int i) { return isIllust() ? (i < pageThumbs.size() ? pageThumbs.get(i) : "") : thumbPath; }

        /** 雲端上的縮圖檔名（動圖沿用舊名稱，相容之前的備份） */
        String thumbName(int i) {
            return isIllust() ? "thumb_" + id + "_" + time + "_p" + pageNums.get(i) + ".jpg"
                    : "thumb_" + id + "_" + time + ".jpg";
        }

        File thumbFileAt(Context ctx, int i) {
            return isIllust() ? pageThumbFile(ctx, id, time, pageNums.get(i)) : thumbFile(ctx, id, time);
        }

        void setThumbPathAt(int i, String path) {
            if (isIllust()) {
                while (pageThumbs.size() <= i) pageThumbs.add("");
                pageThumbs.set(i, path);
                if (i == 0) thumbPath = path;
            } else {
                thumbPath = path;
            }
        }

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
            o.put("type", type);
            if (isIllust()) {
                o.put("uris", new JSONArray(uris));
                o.put("pageNums", new JSONArray(pageNums));
                o.put("pageThumbs", new JSONArray(pageThumbs));
                o.put("mimes", new JSONArray(mimes));
            }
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
            r.type = o.optString("type", "ugoira");
            JSONArray u = o.optJSONArray("uris");
            JSONArray pn = o.optJSONArray("pageNums");
            JSONArray pt = o.optJSONArray("pageThumbs");
            JSONArray mm = o.optJSONArray("mimes");
            if (u != null) for (int i = 0; i < u.length(); i++) r.uris.add(u.optString(i));
            if (pn != null) for (int i = 0; i < pn.length(); i++) r.pageNums.add(pn.optInt(i));
            if (pt != null) for (int i = 0; i < pt.length(); i++) r.pageThumbs.add(pt.optString(i));
            if (mm != null) for (int i = 0; i < mm.length(); i++) r.mimes.add(mm.optString(i));
            while (r.pageNums.size() < r.uris.size()) r.pageNums.add(r.pageNums.size());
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
        FavoritesStore.migrateLocalTo(ctx, email);
    }

    static File thumbFile(Context ctx, long id, long time) {
        return new File(new File(ctx.getFilesDir(), "thumbs"), id + "_" + time + ".jpg");
    }

    static File pageThumbFile(Context ctx, long id, long time, int page) {
        return new File(new File(ctx.getFilesDir(), "thumbs"), id + "_" + time + "_p" + page + ".jpg");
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

    /** 這台手機上所有帳號（含未綁定）的紀錄，整理相簿資料夾時用 */
    static synchronized List<Record> loadAllProfiles(Context ctx) {
        List<Record> all = new ArrayList<>();
        File[] files = ctx.getFilesDir().listFiles();
        if (files == null) return all;
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("history") && n.endsWith(".json")) all.addAll(loadFile(f));
        }
        return all;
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
                for (int i = 0; i < r.pageCount(); i++) r.setThumbPathAt(i, r.thumbFileAt(ctx, i).getAbsolutePath());
                if (!r.isIllust()) r.thumbPath = thumbFile(ctx, r.id, r.time).getAbsolutePath();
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
                r.pageThumbs = new ArrayList<>(u.pageThumbs);
                r.avatarPath = u.avatarPath;
            }
        }
        save(ctx, list);
    }

    /** 把紀錄裡的檔案位置換掉（清除重複檔案後，指向保留的那份）；所有帳號的紀錄都改 */
    static synchronized void remapUris(Context ctx, java.util.Map<String, String> map) {
        File[] files = ctx.getFilesDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (!n.startsWith("history") || !n.endsWith(".json")) continue;
            List<Record> list = loadFile(f);
            boolean changed = false;
            for (Record r : list) {
                String u = map.get(r.uri);
                if (u != null) { r.uri = u; changed = true; }
                for (int i = 0; i < r.uris.size(); i++) {
                    String v = map.get(r.uris.get(i));
                    if (v != null) { r.uris.set(i, v); changed = true; }
                }
            }
            if (changed) saveFile(ctx, f, list);
        }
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
        for (String t : r.pageThumbs) {
            if (t != null && !t.isEmpty()) //noinspection ResultOfMethodCallIgnored
                new File(t).delete();
        }
    }
}
