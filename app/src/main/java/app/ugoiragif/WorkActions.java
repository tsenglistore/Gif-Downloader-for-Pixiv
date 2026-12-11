package app.ugoiragif;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** 紀錄頁與鑑賞頁共用的作品操作：在 pixiv 查看、從紀錄移除、刪除檔案 */
final class WorkActions {

    static final int REQ_DELETE = 4403;
    private static final String PIXIV_PACKAGE = "jp.pxv.android";

    private WorkActions() {}

    /** 在 pixiv App 打開作品（沒裝 pixiv App 才用瀏覽器） */
    static void openOnPixiv(Activity a, long id) {
        openPixiv(a, "pixiv://illusts/" + id, "https://www.pixiv.net/artworks/" + id);
    }

    /** 在 pixiv App 打開作者主頁 */
    static void openAuthorOnPixiv(Activity a, String userId) {
        if (userId == null || userId.isEmpty()) {
            Toast.makeText(a, "找不到這位作者的資料", Toast.LENGTH_SHORT).show();
            return;
        }
        openPixiv(a, "pixiv://users/" + userId, "https://www.pixiv.net/users/" + userId);
    }

    /**
     * 以「新工作」開啟，切換到 pixiv App 本身（不會疊在動圖轉 GIF 的分頁裡）。
     * 先試 pixiv App 的專屬連結，再試網址交給 pixiv App，最後才用瀏覽器。
     */
    private static void openPixiv(Activity a, String appUri, String web) {
        for (String u : new String[]{appUri, web}) {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
            i.setPackage(PIXIV_PACKAGE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                a.startActivity(i);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(web));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
            Toast.makeText(a, "沒有安裝 pixiv App，改用瀏覽器開啟", Toast.LENGTH_SHORT).show();
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, "找不到可以開啟的 App", Toast.LENGTH_SHORT).show();
        }
    }

    /** 確認後從紀錄移除（相簿裡的檔案不動）；times = 要移除的紀錄 */
    static void confirmRemove(Activity a, String title, List<Long> times, Runnable done) {
        new AlertDialog.Builder(a)
                .setTitle("從紀錄移除？")
                .setMessage("「" + title + "」會從下載紀錄和鑑賞頁移除，相簿裡的檔案會保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (d, w) -> {
                    for (long t : times) HistoryStore.remove(a, t);
                    CloudBackup.requestSync(a);
                    Toast.makeText(a, "已從紀錄移除", Toast.LENGTH_SHORT).show();
                    if (done != null) done.run();
                })
                .show();
    }

    private static List<Uri> pendingUris;
    private static List<Long> pendingTimes;
    private static Runnable pendingDone;

    /** 確認後從相簿刪除檔案，並移除紀錄。重裝前存的檔案會跳出 Android 的刪除確認。 */
    static void confirmDelete(Activity a, String title, boolean gif, List<String> uris, List<Long> times,
                              Runnable done) {
        int n = uris.size();
        new AlertDialog.Builder(a)
                .setTitle(gif ? "刪除 GIF？" : "刪除圖片？")
                .setMessage("會從相簿刪除「" + title + "」" + (n > 1 ? "的 " + n + " 張圖片" : "") + "，而且無法復原。")
                .setNegativeButton("取消", null)
                .setPositiveButton("刪除", (d, w) -> delete(a, uris, times, done))
                .show();
    }

    private static void delete(Activity a, List<String> uris, List<Long> times, Runnable done) {
        List<Uri> needAsk = new ArrayList<>();
        for (String u : uris) {
            Uri uri = Uri.parse(u);
            try {
                a.getContentResolver().delete(uri, null, null);
            } catch (SecurityException e) {
                needAsk.add(uri);
            } catch (Exception ignored) {
                // 檔案本來就不在了
            }
        }
        if (!needAsk.isEmpty()) {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    PendingIntent pi = MediaStore.createDeleteRequest(a.getContentResolver(), needAsk);
                    pendingUris = needAsk;
                    pendingTimes = times;
                    pendingDone = done;
                    a.startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0, null);
                    return;
                } catch (Exception ignored) {
                }
            }
            Toast.makeText(a, "有 " + needAsk.size() + " 個檔案沒有權限刪除，請到相簿手動刪除。", Toast.LENGTH_LONG).show();
            return;
        }
        finishDelete(a, times, done);
    }

    private static void finishDelete(Context ctx, List<Long> times, Runnable done) {
        for (long t : times) HistoryStore.remove(ctx, t);
        CloudBackup.requestSync(ctx);
        Toast.makeText(ctx, "已刪除", Toast.LENGTH_SHORT).show();
        if (done != null) done.run();
    }

    /** Android 的刪除確認視窗關閉後 */
    static boolean handleActivityResult(Activity a, int requestCode, int resultCode) {
        if (requestCode != REQ_DELETE) return false;
        List<Long> times = pendingTimes;
        Runnable done = pendingDone;
        pendingUris = null;
        pendingTimes = null;
        pendingDone = null;
        if (resultCode == Activity.RESULT_OK && times != null) finishDelete(a, times, done);
        else Toast.makeText(a, "已取消刪除", Toast.LENGTH_SHORT).show();
        return true;
    }
}
