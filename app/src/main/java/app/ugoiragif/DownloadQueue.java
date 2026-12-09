package app.ugoiragif;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 下載佇列：按「下載」就排進來，由 DownloadService 在背景依序處理。
 * 離開 App 也會繼續；畫面打開時透過 listener 更新進度。
 */
final class DownloadQueue {

    static final int WAITING = 0, RUNNING = 1, DONE = 2, FAILED = 3;

    static final class Job {
        final UgoiraDownloader.WorkInfo work;
        final boolean hq;
        final File previewZip;                              // 動圖：預覽用的小尺寸影格
        final List<UgoiraDownloader.PageInfo> pages;        // 插畫：要存的頁面
        final String avatarPath;
        volatile int state = WAITING;
        volatile String message = "排隊中";
        volatile int percent;
        volatile String result = "";                        // 完成或失敗的訊息
        volatile String retryLabel = "下載";                 // 失敗後按鈕要顯示的字
        volatile List<Integer> savedPageNums;               // 插畫：實際存好的頁碼

        Job(UgoiraDownloader.WorkInfo work, boolean hq, File previewZip,
            List<UgoiraDownloader.PageInfo> pages, String avatarPath) {
            this.work = work;
            this.hq = hq;
            this.previewZip = previewZip;
            this.pages = pages;
            this.avatarPath = avatarPath;
        }

        boolean active() { return state == WAITING || state == RUNNING; }
    }

    private static final List<Job> jobs = new ArrayList<>();
    /** 已經做完（成功或失敗）的數量；畫面用來判斷要不要重新整理紀錄頁 */
    static volatile int finishedCount;
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private DownloadQueue() {}

    // ------------------------------------------------------------------ 佇列

    static void enqueue(Context ctx, Job job) {
        synchronized (DownloadQueue.class) {
            jobs.add(job);
            // 只保留最近的結果，避免越存越多
            while (jobs.size() > 50 && !jobs.get(0).active()) jobs.remove(0);
        }
        notifyChanged();
        Context app = ctx.getApplicationContext();
        app.startForegroundService(new Intent(app, DownloadService.class));
    }

    static synchronized Job nextWaiting() {
        for (Job j : jobs) if (j.state == WAITING) return j;
        return null;
    }

    static synchronized Job running() {
        for (Job j : jobs) if (j.state == RUNNING) return j;
        return null;
    }

    static synchronized int waitingCount() {
        int n = 0;
        for (Job j : jobs) if (j.state == WAITING) n++;
        return n;
    }

    /** 排在這個工作前面、還沒做完的數量 */
    static synchronized int aheadOf(Job job) {
        int n = 0;
        for (Job j : jobs) {
            if (j == job) break;
            if (j.active()) n++;
        }
        return n;
    }

    /** 這個作品最近一次的下載工作（沒有則 null） */
    static synchronized Job latestFor(long workId) {
        for (int i = jobs.size() - 1; i >= 0; i--) if (jobs.get(i).work.id == workId) return jobs.get(i);
        return null;
    }

    /** 還在排隊或下載中的作品（這些作品的暫存檔不能刪） */
    static synchronized boolean isActive(long workId) {
        for (Job j : jobs) if (j.work.id == workId && j.active()) return true;
        return false;
    }

    // ------------------------------------------------------------------ 通知畫面

    static void addListener(Runnable r) { listeners.add(r); }

    static void removeListener(Runnable r) { listeners.remove(r); }

    static void notifyChanged() {
        main.post(() -> {
            for (Runnable r : listeners) r.run();
        });
    }

    // ------------------------------------------------------------------ 執行（在 DownloadService 的背景執行緒）

    static void run(Context ctx, Job job, Runnable onProgress) {
        job.state = RUNNING;
        job.message = "準備中…";
        job.percent = 0;
        notifyChanged();
        UgoiraDownloader.Listener listener = (msg, p) -> {
            job.message = msg;
            job.percent = p;
            notifyChanged();
            onProgress.run();
        };
        try {
            if (job.work.isUgoira()) runGif(ctx, job, listener);
            else runImages(ctx, job, listener);
        } catch (Throwable e) {
            job.state = FAILED;
            job.result = describe(e);
        }
        finishedCount++;
        notifyChanged();
    }

    private static void runGif(Context ctx, Job job, UgoiraDownloader.Listener listener) throws Exception {
        UgoiraDownloader.WorkInfo w = job.work;
        job.retryLabel = "下載 GIF";
        File origZip = null;
        try {
            File zip = job.previewZip;
            int from = 0;
            if (job.hq && !w.originalSrc.equals(w.src)) {
                origZip = new File(ctx.getCacheDir(), "orig_" + w.id + ".zip");
                UgoiraDownloader.downloadFile(w.originalSrc, origZip, listener, 0, 30);
                zip = origZip;
                from = 30;
            } else if (zip == null || !zip.exists()) {
                // 預覽檔被清掉了：重新下載一次
                zip = new File(ctx.getCacheDir(), "preview_" + w.id + ".zip");
                UgoiraDownloader.downloadFile(w.src, zip, listener, 0, 30);
                from = 30;
            }
            long time = System.currentTimeMillis();
            File thumb = HistoryStore.thumbFile(ctx, w.id, time);
            UgoiraDownloader.Result r = UgoiraDownloader.encodeToGallery(ctx, zip, w, job.hq, thumb, listener, from, 100);

            HistoryStore.Record rec = baseRecord(job, time);
            rec.uri = r.uri.toString();
            rec.width = r.width;
            rec.height = r.height;
            rec.frames = r.frameCount;
            rec.bytes = r.bytes;
            rec.thumbPath = thumb.exists() ? thumb.getAbsolutePath() : "";
            HistoryStore.add(ctx, rec);
            CloudBackup.requestSync(ctx);

            String where = GalleryOrganizer.folderFor(w.userName).replaceFirst("^Pictures/", "");
            String note = job.hq && w.originalIsSmall()
                    ? "\n這個作品原圖不超過 600px，尺寸和一般相同，但有抖色處理減少色帶。" : "";
            job.result = "✓ 已存到相簿「" + where + "」\n" + r.width + "×" + r.height + "・" + r.frameCount + " 格・"
                    + UgoiraDownloader.formatSize(r.bytes) + (job.hq ? "・高畫質" : "") + note;
            job.percent = 100;
            job.state = DONE;
        } finally {
            if (origZip != null) //noinspection ResultOfMethodCallIgnored
                origZip.delete();
        }
    }

    private static void runImages(Context ctx, Job job, UgoiraDownloader.Listener listener) throws Exception {
        UgoiraDownloader.WorkInfo w = job.work;
        job.retryLabel = "下載 " + job.pages.size() + " 張圖片";
        long time = System.currentTimeMillis();
        List<UgoiraDownloader.SavedPage> saved;
        String error = null;
        try {
            saved = UgoiraDownloader.savePages(ctx, w, job.pages, job.hq,
                    page -> HistoryStore.pageThumbFile(ctx, w.id, time, page), listener);
        } catch (UgoiraDownloader.PartialSaveException e) {
            saved = e.saved;
            error = describe(e.getCause() != null ? e.getCause() : e);
        }

        // 存好的部分寫進紀錄（就算後面失敗，已存的也記下來）
        HistoryStore.Record rec = baseRecord(job, time);
        rec.type = w.typeName();
        long total = 0;
        for (UgoiraDownloader.SavedPage sp : saved) {
            rec.uris.add(sp.uri.toString());
            rec.pageNums.add(sp.pageNum);
            rec.mimes.add(sp.mime);
            rec.pageThumbs.add(sp.thumb != null ? sp.thumb.getAbsolutePath() : "");
            total += sp.bytes;
        }
        List<Integer> nums = new ArrayList<>();
        for (UgoiraDownloader.SavedPage sp : saved) nums.add(sp.pageNum);
        job.savedPageNums = nums;
        UgoiraDownloader.SavedPage first = saved.get(0);
        rec.uri = rec.uris.get(0);
        rec.thumbPath = rec.pageThumbs.get(0);
        rec.width = first.width;
        rec.height = first.height;
        rec.frames = saved.size();
        rec.bytes = total;
        HistoryStore.add(ctx, rec);
        CloudBackup.requestSync(ctx);

        int n = saved.size();
        if (error == null) {
            String where = GalleryOrganizer.folderFor(w.userName).replaceFirst("^Pictures/", "");
            job.result = "✓ 已存 " + n + " 張到相簿「" + where + "」\n" + n + " 張・"
                    + UgoiraDownloader.formatSize(total) + (job.hq ? "・原圖" : "・1200px JPG");
            job.percent = 100;
            job.state = DONE;
        } else {
            job.result = "已存 " + n + " / " + job.pages.size() + " 張，其餘失敗：" + error;
            job.state = FAILED;
        }
    }

    private static HistoryStore.Record baseRecord(Job job, long time) {
        UgoiraDownloader.WorkInfo w = job.work;
        HistoryStore.Record rec = new HistoryStore.Record();
        rec.id = w.id;
        rec.time = time;
        rec.title = w.title;
        rec.userId = w.userId;
        rec.userName = w.userName;
        rec.hq = job.hq;
        rec.r18 = w.isR18();
        rec.avatarPath = job.avatarPath;
        return rec;
    }

    static String describe(Throwable e) {
        if (e instanceof UgoiraDownloader.UserFacingException) return e.getMessage();
        if (e instanceof OutOfMemoryError) return "記憶體不足，這個檔案太大了。請關閉「高畫質」再試一次。";
        if (e instanceof java.net.UnknownHostException) return "連不上 pixiv，請檢查網路連線。";
        if (e instanceof java.net.SocketTimeoutException) return "連線逾時，請稍後再試。";
        if (e instanceof java.net.SocketException || e instanceof java.io.InterruptedIOException) {
            return "網路連線中斷（已自動重試 3 次），請確認網路後再試一次。";
        }
        return "發生錯誤：" + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : "：" + e.getMessage());
    }
}
