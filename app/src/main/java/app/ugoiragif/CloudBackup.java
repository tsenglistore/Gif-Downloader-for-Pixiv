package app.ugoiragif;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 把下載紀錄、封面縮圖、作者頭像備份到 Google 雲端硬碟的「App 專用隱藏資料夾」(appDataFolder)。
 * 使用者在雲端硬碟介面看不到這個資料夾，其他 App 也讀不到。
 *
 * 規則：
 * - 每個 Google 帳號各有一份紀錄（手機上分開存，雲端也是各自的），換帳號只顯示那個帳號的紀錄。
 * - 換帳號前會先把目前帳號同步一次；就算當下沒網路，資料也還留在手機上那個帳號的檔案裡。
 * - 某帳號在這台手機第一次同步時（剛登入、或重裝 App 後），雲端與手機的紀錄「合併」，兩邊都不會丟。
 * - 之後以手機為準，上傳覆蓋雲端（所以在手機上刪除紀錄，雲端也會跟著刪）。
 */
final class CloudBackup {

    static final int REQ_AUTH = 4201;
    static final int REQ_PICK = 4202;
    private static final String SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata";
    private static final String SCOPE_EMAIL = "https://www.googleapis.com/auth/userinfo.email";
    private static final String HISTORY_NAME = "history.json";
    private static final String FAVORITES_NAME = "favorites.json";

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    /** 狀態改變時（同步完成、失敗）通知畫面更新 */
    static volatile Runnable onChanged;
    private static volatile boolean syncing;
    /** 同步時從雲端拿到了別台手機的收藏變更（畫面要重新整理） */
    static volatile boolean favoritesChanged;

    private CloudBackup() {}

    // ------------------------------------------------------------------ 狀態

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("cloud", Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context ctx) { return prefs(ctx).getBoolean("enabled", false); }
    static String email(Context ctx) { return prefs(ctx).getString("email", ""); }
    static long lastSync(Context ctx) { return prefs(ctx).getLong("lastSync_" + email(ctx), 0); }
    static String lastError(Context ctx) { return prefs(ctx).getString("error", ""); }
    static boolean isSyncing() { return syncing; }

    private static void setError(Context ctx, String msg) {
        prefs(ctx).edit().putString("error", msg).apply();
    }

    private static void notifyChanged() {
        Runnable r = onChanged;
        if (r != null) main.post(r);
    }

    /** 指定帳號的授權要求（一定指定帳號，才不會被系統拿去用別的帳號） */
    private static AuthorizationRequest request(String email) {
        AuthorizationRequest.Builder b = AuthorizationRequest.builder()
                .setRequestedScopes(Arrays.asList(new Scope(SCOPE_APPDATA), new Scope(SCOPE_EMAIL)));
        if (email != null && !email.isEmpty()) b.setAccount(new Account(email, "com.google"));
        return b.build();
    }

    /** 舊版只有一份紀錄：升級後歸到已開啟備份的那個帳號 */
    static void migrate(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String email = email(ctx);
        if (email.isEmpty() || !HistoryStore.LOCAL.equals(HistoryStore.profile(ctx))) return;
        if (!isEnabled(ctx)) return;
        HistoryStore.migrateLocalTo(ctx, email);
        HistoryStore.setProfile(ctx, email);
        SharedPreferences.Editor e = p.edit();
        if (p.getBoolean("merged", false)) e.putBoolean("merged_" + email, true);
        if (p.contains("lastSync")) e.putLong("lastSync_" + email, p.getLong("lastSync", 0));
        e.remove("merged").remove("lastSync").apply();
    }

    // ------------------------------------------------------------------ 開啟／切換帳號

    /** 跳出 Android 的 Google 帳號選擇畫面（也可以在那裡新增帳號） */
    static void startPickAccount(Activity a) {
        String cur = email(a);
        Intent i = AccountManager.newChooseAccountIntent(
                cur.isEmpty() ? null : new Account(cur, "com.google"), null,
                new String[]{"com.google"}, "選擇要用來備份下載紀錄的 Google 帳號", null, null, null);
        try {
            a.startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            failEnable(a, e);
        }
    }

    private static void onPicked(Activity a, String newEmail) {
        Context ctx = a.getApplicationContext();
        String cur = isEnabled(ctx) ? email(ctx) : "";
        prefs(ctx).edit().putString("pending", newEmail).apply();
        syncing = true;
        notifyChanged();
        worker.execute(() -> {
            // 換帳號前，先把目前帳號的紀錄同步到它自己的雲端
            if (!cur.isEmpty() && !cur.equals(newEmail)) {
                try {
                    AuthorizationResult r = Tasks.await(
                            Identity.getAuthorizationClient(ctx).authorize(request(cur)), 30, TimeUnit.SECONDS);
                    if (!r.hasResolution() && r.getAccessToken() != null) sync(ctx, r.getAccessToken(), cur);
                } catch (Exception ignored) {
                    // 沒網路也沒關係：資料還在手機上這個帳號的檔案裡，切回來時會再同步
                }
            }
            syncing = false;
            main.post(() -> authorizeFor(a, newEmail));
        });
    }

    /** 「開啟雲端備份」或「重新登入」：一律先選帳號 */
    static void startEnable(Activity a) {
        startPickAccount(a);
    }

    private static void authorizeFor(Activity a, String email) {
        Identity.getAuthorizationClient(a).authorize(request(email))
                .addOnSuccessListener(result -> {
                    if (result.hasResolution() && result.getPendingIntent() != null) {
                        try {
                            a.startIntentSenderForResult(result.getPendingIntent().getIntentSender(),
                                    REQ_AUTH, null, 0, 0, 0, null);
                        } catch (Exception e) {
                            failEnable(a, e);
                        }
                    } else {
                        onAuthorized(a, result.getAccessToken(), email);
                    }
                })
                .addOnFailureListener(e -> failEnable(a, e));
    }

    /** 從 MainActivity.onActivityResult 轉過來；回傳 true 代表已處理 */
    static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_AUTH && requestCode != REQ_PICK) return false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            notifyChanged();
            return true;
        }
        if (requestCode == REQ_PICK) {
            String name = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
            if (name != null && !name.isEmpty()) onPicked(a, name);
            return true;
        }
        try {
            AuthorizationResult r = Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(data);
            onAuthorized(a, r.getAccessToken(), prefs(a).getString("pending", ""));
        } catch (Exception e) {
            failEnable(a, e);
        }
        return true;
    }

    private static void failEnable(Context ctx, Exception e) {
        setError(ctx, "Google 授權失敗：" + e.getMessage());
        notifyChanged();
    }

    private static void onAuthorized(Context context, String token, String pickedEmail) {
        Context ctx = context.getApplicationContext();
        if (token == null) {
            failEnable(ctx, new Exception("沒有取得授權"));
            return;
        }
        syncing = true;
        notifyChanged();
        worker.execute(() -> {
            try {
                String email = pickedEmail;
                if (email == null || email.isEmpty()) {
                    email = fetchEmail(token);
                    if (email == null) email = "google";
                }
                // 第一次綁定帳號：把未綁定時的紀錄併進這個帳號；之後換帳號就各用各的
                if (HistoryStore.LOCAL.equals(HistoryStore.profile(ctx))) HistoryStore.migrateLocalTo(ctx, email);
                HistoryStore.setProfile(ctx, email);
                // 這個帳號在這台手機上的第一次同步一定是「合併」，避免任一邊的紀錄被蓋掉
                prefs(ctx).edit().putBoolean("enabled", true).putString("email", email)
                        .putBoolean("merged_" + email, false).putString("error", "").remove("pending").apply();
                notifyChanged();
                sync(ctx, token, email);
            } catch (Exception e) {
                setError(ctx, describe(e));
            } finally {
                syncing = false;
                notifyChanged();
            }
        });
    }

    /** 停止備份：紀錄留在手機上（仍顯示這個帳號的紀錄），雲端資料也保留 */
    static void disable(Context ctx) {
        prefs(ctx).edit().putBoolean("enabled", false).putString("error", "").apply();
        notifyChanged();
    }

    // ------------------------------------------------------------------ 背景同步

    /** 紀錄有變動、或開 App 時呼叫；沒開啟備份就什麼都不做 */
    static void requestSync(Context context) {
        Context ctx = context.getApplicationContext();
        if (!isEnabled(ctx)) return;
        worker.execute(() -> {
            if (isEnabled(ctx) && email(ctx).isEmpty()) adoptUnknownAccount(ctx);
            String email = email(ctx);
            if (!isEnabled(ctx) || !email.equals(HistoryStore.profile(ctx))) return;
            syncing = true;
            notifyChanged();
            try {
                AuthorizationResult r = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request(email)),
                        30, TimeUnit.SECONDS);
                if (r.hasResolution() || r.getAccessToken() == null) {
                    setError(ctx, "Google 授權已過期，請點「Google 雲端備份」重新登入");
                } else {
                    sync(ctx, r.getAccessToken(), email);
                }
            } catch (Exception e) {
                setError(ctx, describe(e));
            } finally {
                syncing = false;
                notifyChanged();
            }
        });
    }

    /** 舊版開啟備份時若沒存到 Email：先問 Google 是哪個帳號，再把手機紀錄歸到那個帳號 */
    private static void adoptUnknownAccount(Context ctx) {
        try {
            AuthorizationResult r = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request("")),
                    30, TimeUnit.SECONDS);
            if (r.hasResolution() || r.getAccessToken() == null) return;
            String email = fetchEmail(r.getAccessToken());
            if (email == null || email.isEmpty()) return;
            SharedPreferences p = prefs(ctx);
            p.edit().putString("email", email).apply();
            migrate(ctx);
        } catch (Exception ignored) {
        }
    }

    /** 距離上次同步超過 minutes 分鐘才同步（開 App 時用） */
    static void syncIfStale(Context ctx, int minutes) {
        if (isEnabled(ctx) && System.currentTimeMillis() - lastSync(ctx) > minutes * 60_000L) requestSync(ctx);
    }

    /** 同步 email 這個帳號；手機上目前顯示的必須就是這個帳號的紀錄 */
    private static void sync(Context ctx, String token, String email) throws Exception {
        if (!email.equals(HistoryStore.profile(ctx))) return;
        Map<String, String> remote = listFiles(token);

        // 1. 這個帳號在這台手機第一次同步：合併雲端紀錄
        if (!prefs(ctx).getBoolean("merged_" + email, false)) {
            String hid = remote.get(HISTORY_NAME);
            if (hid != null) {
                JSONArray arr = new JSONArray(new String(download(token, hid), StandardCharsets.UTF_8));
                List<HistoryStore.Record> recs = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) recs.add(HistoryStore.Record.fromJson(arr.getJSONObject(i)));
                HistoryStore.mergeIn(ctx, recs);
            }
            prefs(ctx).edit().putBoolean("merged_" + email, true).apply();
        }
        List<HistoryStore.Record> local = HistoryStore.load(ctx);

        // 1b. 我的最愛：每次都合併（以較新的操作為準），再把合併結果上傳
        String fid = remote.get(FAVORITES_NAME);
        if (fid != null) {
            if (FavoritesStore.mergeIn(ctx, download(token, fid))) favoritesChanged = true;
        }
        byte[] favJson = FavoritesStore.toJsonBytes(ctx);
        if (fid == null) remote.put(FAVORITES_NAME, create(token, FAVORITES_NAME, "application/json", favJson));
        else update(token, fid, FAVORITES_NAME, "application/json", favJson);

        // 2. 補下載手機上缺少的縮圖、頭像
        boolean changedPaths = false;
        Set<String> referenced = new HashSet<>();
        Set<String> authorsDone = new HashSet<>();
        for (HistoryStore.Record r : local) {
            // 每一張縮圖（動圖 1 張；插畫／漫畫每頁 1 張）
            for (int i = 0; i < r.pageCount(); i++) {
                File thumb = r.thumbFileAt(ctx, i);
                String tName = r.thumbName(i);
                referenced.add(tName);
                if (!thumb.exists() && remote.containsKey(tName)) {
                    writeFile(thumb, download(token, remote.get(tName)));
                }
                if (thumb.exists() && !thumb.getAbsolutePath().equals(r.thumbPathAt(i))) {
                    r.setThumbPathAt(i, thumb.getAbsolutePath());
                    changedPaths = true;
                }
            }
            if (!r.userId.isEmpty()) {
                File av = HistoryStore.authorAvatarFile(ctx, r.userId);
                String aName = avatarName(r.userId);
                referenced.add(aName);
                if (!av.exists() && remote.containsKey(aName) && authorsDone.add(r.userId)) {
                    writeFile(av, download(token, remote.get(aName)));
                }
                if (av.exists() && !av.getAbsolutePath().equals(r.avatarPath)) {
                    r.avatarPath = av.getAbsolutePath();
                    changedPaths = true;
                }
            }
        }
        if (changedPaths) HistoryStore.updatePaths(ctx, local);

        // 3. 上傳雲端缺少的縮圖、頭像
        Set<String> uploadedAuthors = new HashSet<>();
        for (HistoryStore.Record r : local) {
            for (int i = 0; i < r.pageCount(); i++) {
                File thumb = r.thumbFileAt(ctx, i);
                String tName = r.thumbName(i);
                if (thumb.exists() && !remote.containsKey(tName)) {
                    remote.put(tName, create(token, tName, "image/jpeg", readFile(thumb)));
                }
            }
            if (!r.userId.isEmpty() && uploadedAuthors.add(r.userId)) {
                File av = HistoryStore.authorAvatarFile(ctx, r.userId);
                if (av.exists() && !remote.containsKey(avatarName(r.userId))) {
                    remote.put(avatarName(r.userId), create(token, avatarName(r.userId), "image/png", readFile(av)));
                }
            }
        }

        // 4. 上傳紀錄本身（以手機為準）
        JSONArray arr = new JSONArray();
        for (HistoryStore.Record r : local) arr.put(r.toJson());
        byte[] json = arr.toString().getBytes(StandardCharsets.UTF_8);
        String hid = remote.get(HISTORY_NAME);
        if (hid == null) create(token, HISTORY_NAME, "application/json", json);
        else update(token, hid, HISTORY_NAME, "application/json", json);

        // 5. 刪掉雲端上已經沒有對應紀錄的縮圖／頭像
        for (Map.Entry<String, String> e : remote.entrySet()) {
            String n = e.getKey();
            if ((n.startsWith("thumb_") || n.startsWith("author_")) && !referenced.contains(n)) {
                try {
                    delete(token, e.getValue());
                } catch (Exception ignored) {
                }
            }
        }

        prefs(ctx).edit().putLong("lastSync_" + email, System.currentTimeMillis()).putString("error", "").apply();
    }

    private static String avatarName(String userId) { return "author_" + userId + ".png"; }

    // ------------------------------------------------------------------ Google Drive REST

    private static HttpURLConnection open(String url, String method, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    private static byte[] check(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        if (code >= 400) {
            InputStream err = c.getErrorStream();
            String body = err == null ? "" : new String(readAll(err), StandardCharsets.UTF_8);
            throw new IOException("HTTP " + code + " " + body);
        }
        InputStream in = code == 204 ? null : c.getInputStream();
        return in == null ? new byte[0] : readAll(in);
    }

    /** 檔名 → 檔案 ID */
    private static Map<String, String> listFiles(String token) throws Exception {
        Map<String, String> map = new HashMap<>();
        String pageToken = null;
        do {
            String url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=1000"
                    + "&fields=nextPageToken,files(id,name)"
                    + (pageToken == null ? "" : "&pageToken=" + URLEncoder.encode(pageToken, "UTF-8"));
            HttpURLConnection c = open(url, "GET", token);
            try {
                JSONObject o = new JSONObject(new String(check(c), StandardCharsets.UTF_8));
                JSONArray files = o.optJSONArray("files");
                if (files != null) {
                    for (int i = 0; i < files.length(); i++) {
                        JSONObject f = files.getJSONObject(i);
                        map.put(f.getString("name"), f.getString("id"));
                    }
                }
                pageToken = o.optString("nextPageToken", "");
                if (pageToken.isEmpty()) pageToken = null;
            } finally {
                c.disconnect();
            }
        } while (pageToken != null);
        return map;
    }

    private static byte[] download(String token, String fileId) throws Exception {
        HttpURLConnection c = open("https://www.googleapis.com/drive/v3/files/" + fileId + "?alt=media", "GET", token);
        try {
            return check(c);
        } finally {
            c.disconnect();
        }
    }

    /** 新增檔案到 appDataFolder，回傳檔案 ID */
    private static String create(String token, String name, String mime, byte[] data) throws Exception {
        String boundary = "ugoiragif" + System.nanoTime();
        JSONObject meta = new JSONObject();
        meta.put("name", name);
        meta.put("parents", new JSONArray().put("appDataFolder"));
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
                + meta + "\r\n--" + boundary + "\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(data);
        body.write(("\r\n--" + boundary + "--").getBytes(StandardCharsets.UTF_8));

        HttpURLConnection c = open("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id",
                "POST", token);
        try {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
            c.setFixedLengthStreamingMode(body.size());
            try (OutputStream out = c.getOutputStream()) {
                body.writeTo(out);
            }
            return new JSONObject(new String(check(c), StandardCharsets.UTF_8)).getString("id");
        } finally {
            c.disconnect();
        }
    }

    /** 覆寫檔案內容；如果伺服器不接受，就刪掉重建 */
    private static void update(String token, String fileId, String name, String mime, byte[] data) throws Exception {
        HttpURLConnection c = open("https://www.googleapis.com/upload/drive/v3/files/" + fileId + "?uploadType=media",
                "POST", token);
        try {
            c.setDoOutput(true);
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
            c.setRequestProperty("Content-Type", mime);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(data);
            }
            check(c);
        } catch (IOException e) {
            delete(token, fileId);
            create(token, name, mime, data);
        } finally {
            c.disconnect();
        }
    }

    private static void delete(String token, String fileId) throws Exception {
        HttpURLConnection c = open("https://www.googleapis.com/drive/v3/files/" + fileId, "DELETE", token);
        try {
            check(c);
        } finally {
            c.disconnect();
        }
    }

    private static String fetchEmail(String token) {
        try {
            HttpURLConnection c = open("https://www.googleapis.com/oauth2/v3/userinfo", "GET", token);
            try {
                return new JSONObject(new String(check(c), StandardCharsets.UTF_8)).optString("email", null);
            } finally {
                c.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 小工具

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static byte[] readFile(File f) throws IOException {
        return readAll(new FileInputStream(f));
    }

    private static void writeFile(File f, byte[] data) throws IOException {
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    private static String describe(Exception e) {
        Throwable t = e.getCause() != null && e instanceof java.util.concurrent.ExecutionException ? e.getCause() : e;
        if (t instanceof java.net.UnknownHostException) return "沒有網路，稍後會再試";
        String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        if (m.contains("HTTP 401")) return "Google 授權已過期，請點「Google 雲端備份」重新登入";
        if (m.contains("HTTP 403")) return "Google 拒絕存取（" + (m.length() > 120 ? m.substring(0, 120) + "…" : m) + "）";
        return "備份失敗：" + (m.length() > 150 ? m.substring(0, 150) + "…" : m);
    }
}
