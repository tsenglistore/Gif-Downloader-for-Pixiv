package app.ugoiragif;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

import androidx.viewpager2.widget.ViewPager2;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 「下載」分頁：貼上連結 → 顯示作品卡片 →
 * 動圖：播放預覽，存成 GIF；插畫／漫畫：橫向滑動預覽、勾選要的頁面，存成 PNG／JPG。
 */
final class DownloadPage {

    private final MainActivity a;
    private final EditText urlInput;
    private final Button pasteButton;
    private final Button downloadButton;
    private final TextView inputStatus;
    private final View emptyHint;
    private final View card;
    private final ImageView authorAvatar;
    private final TextView authorName;
    private final ImageView workImage;
    private final ViewPager2 workPager;
    private final TextView pageIndicator;
    private final View pagesBar;
    private final TextView selectCount;
    private final Button selectAll;
    private final ProgressBar workLoading;
    private final TextView workTitle;
    private final TextView workR18;
    private final TextView workMeta;
    private final Switch hqSwitch;
    private final TextView hqDesc;
    private final ProgressBar progress;
    private final TextView status;

    private UgoiraDownloader.WorkInfo work;
    private File previewZip;
    /** 插畫：每一頁是否勾選 */
    private boolean[] checked;
    private PagesAdapter pagesAdapter;
    private String authorAvatarPath = "";
    private UgoiraPlayer player;
    /** 正在讀取作品資訊／預覽（下載本身在背景佇列，不算） */
    private boolean busy;
    private final TextView queueStatus;
    private final Runnable queueListener = this::refreshFromQueue;
    private boolean visible = true;
    private boolean resumed = true;

    DownloadPage(MainActivity activity) {
        a = activity;
        urlInput = a.findViewById(R.id.url_input);
        pasteButton = a.findViewById(R.id.paste_button);
        downloadButton = a.findViewById(R.id.download_button);
        inputStatus = a.findViewById(R.id.input_status);
        emptyHint = a.findViewById(R.id.empty_hint);
        card = a.findViewById(R.id.work_card);
        authorAvatar = a.findViewById(R.id.author_avatar);
        authorName = a.findViewById(R.id.author_name);
        workImage = a.findViewById(R.id.work_image);
        workPager = a.findViewById(R.id.work_pager);
        pageIndicator = a.findViewById(R.id.page_indicator);
        pagesBar = a.findViewById(R.id.pages_bar);
        selectCount = a.findViewById(R.id.select_count);
        selectAll = a.findViewById(R.id.select_all);
        workLoading = a.findViewById(R.id.work_loading);
        workTitle = a.findViewById(R.id.work_title);
        workR18 = a.findViewById(R.id.work_r18);
        workMeta = a.findViewById(R.id.work_meta);
        hqSwitch = a.findViewById(R.id.hq_switch);
        hqDesc = a.findViewById(R.id.hq_desc);
        progress = a.findViewById(R.id.progress);
        status = a.findViewById(R.id.status_text);
        queueStatus = a.findViewById(R.id.queue_status);
        DownloadQueue.addListener(queueListener);

        MainActivity.makeCircle(authorAvatar);
        authorAvatar.setOnClickListener(v -> { if (work != null) WorkActions.openAuthorOnPixiv(a, work.userId); });
        pasteButton.setOnClickListener(v -> pasteFromClipboard());
        downloadButton.setOnClickListener(v -> onDownloadClicked());
        a.findViewById(R.id.hq_row).setOnClickListener(v -> hqSwitch.toggle());
        selectAll.setOnClickListener(v -> toggleSelectAll());
        workPager.setOffscreenPageLimit(1);
        workPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                updatePageIndicator();
            }
        });
        clearOldCache(-1);
    }

    // ------------------------------------------------------------------ 輸入

    void onSharedText(String text) {
        urlInput.setText(PixivUrl.extractUrl(text));
        long id = PixivUrl.parseId(urlInput.getText().toString());
        if (id > 0) load(id, false);
        else showInputError("分享的內容裡找不到 pixiv 作品連結。");
    }

    private void pasteFromClipboard() {
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = cm == null ? null : cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            showInputError("剪貼簿是空的。");
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(a);
        urlInput.setText(text == null ? "" : PixivUrl.extractUrl(text.toString()));
        long id = PixivUrl.parseId(urlInput.getText().toString());
        if (id > 0) load(id, false);
        else showInputError("剪貼簿裡好像不是 pixiv 連結。");
    }

    private void onDownloadClicked() {
        long id = PixivUrl.parseId(urlInput.getText().toString());
        if (id <= 0) {
            showInputError("看不懂這個連結。請貼上像 https://www.pixiv.net/artworks/12345678 的網址。");
            return;
        }
        boolean ready = work != null && work.id == id
                && (!work.isUgoira() || (previewZip != null && previewZip.exists()));
        if (ready) startDownload();
        else load(id, true);
    }

    private void showInputError(String msg) {
        inputStatus.setText(msg);
        inputStatus.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ 讀取作品＋預覽

    private void load(long id, boolean thenDownload) {
        if (busy) return;
        busy = true;
        setButtons(false, "讀取中…");
        stopPlayer();
        work = null;
        previewZip = null;
        checked = null;
        authorAvatarPath = "";
        inputStatus.setVisibility(View.GONE);
        emptyHint.setVisibility(View.GONE);
        card.setVisibility(View.VISIBLE);
        authorAvatar.setImageDrawable(null);
        authorName.setText("");
        workImage.setImageDrawable(null);
        workImage.setVisibility(View.VISIBLE);
        workPager.setVisibility(View.GONE);
        workPager.setAdapter(null);
        pageIndicator.setVisibility(View.GONE);
        pagesBar.setVisibility(View.GONE);
        setMediaHeight(1, 1);
        workLoading.setVisibility(View.VISIBLE);
        workTitle.setText("讀取作品中…");
        workR18.setVisibility(View.GONE);
        workMeta.setText("作品 ID " + id);
        hqSwitch.setChecked(a.prefs().getBoolean("hq", false));
        setStatus("", false, false);
        progress.setProgress(0);
        clearOldCache(id);

        String cookie = PixivSession.cookieHeader();
        Context ctx = a.getApplicationContext();
        new Thread(() -> {
            try {
                UgoiraDownloader.WorkInfo w = UgoiraDownloader.fetchWork(id, cookie);
                java.util.Set<Integer> saved = SavedFiles.savedPages(ctx, id);
                a.runOnUiThread(() -> {
                    savedPages = saved;
                    fillCard(w);
                });

                // 作者頭像
                Bitmap av = UgoiraDownloader.fetchBitmap(w.authorImageUrl, 160);
                if (av != null) {
                    File f = HistoryStore.authorAvatarFile(ctx, w.userId);
                    try (OutputStream out = new FileOutputStream(f)) {
                        av.compress(Bitmap.CompressFormat.PNG, 100, out);
                    } catch (Exception ignored) {
                    }
                    String path = f.getAbsolutePath();
                    a.runOnUiThread(() -> {
                        if (work == w) {
                            authorAvatarPath = path;
                            authorAvatar.setImageBitmap(av);
                        }
                    });
                }

                if (!w.isUgoira()) {
                    // 插畫：預覽圖在滑動時才逐張載入
                    a.runOnUiThread(() -> {
                        if (work != w) return;
                        busy = false;
                        updateSelection();
                        setStatus(savedHint(w), false, false);
                        appliedFinal = null;
                        refreshFromQueue();
                        if (thenDownload) startDownload();
                    });
                    return;
                }

                // 動圖：預覽用的小尺寸影格
                File zip = new File(ctx.getCacheDir(), "preview_" + id + ".zip");
                if (!zip.exists()) {
                    UgoiraDownloader.downloadFile(w.src, zip,
                            (msg, p) -> a.runOnUiThread(() -> {
                                status.setText("載入預覽：" + msg);
                                progress.setProgress(p);
                            }), 0, 100);
                }
                a.runOnUiThread(() -> {
                    if (work != w) return;
                    previewZip = zip;
                    workLoading.setVisibility(View.GONE);
                    progress.setProgress(0);
                    busy = false;
                    startPlayer();
                    setButtons(true, "下載 GIF");
                    setStatus(savedPages.contains(SavedFiles.GIF) ? "✓ 這個動圖已經存過了。"
                            : "確認是這個作品後，按「下載 GIF」存到相簿。", false, false);
                    appliedFinal = null;
                    refreshFromQueue();
                    if (thenDownload) startDownload();
                });
            } catch (Throwable e) {
                String msg = describe(e);
                a.runOnUiThread(() -> {
                    busy = false;
                    setButtons(true, "下載");
                    if (work == null) {
                        card.setVisibility(View.GONE);
                        emptyHint.setVisibility(View.VISIBLE);
                        showInputError(msg);
                    } else {
                        workLoading.setVisibility(View.GONE);
                        setStatus(msg, true, false);
                    }
                });
            }
        }, "load-work").start();
    }

    private void fillCard(UgoiraDownloader.WorkInfo w) {
        work = w;
        authorName.setText(w.userName);
        workTitle.setText(w.title.isEmpty() ? "（無標題）" : w.title);
        workR18.setVisibility(w.isR18() ? View.VISIBLE : View.GONE);
        workR18.setText(w.xRestrict >= 2 ? "R-18G" : "R-18");
        setMediaHeight(w.width, w.height);

        if (w.isUgoira()) {
            hqDesc.setText("原始尺寸＋抖色減少色帶，檔案較大");
            workMeta.setText(w.width + "×" + w.height + "・" + w.frameCount() + " 格・"
                    + String.format(java.util.Locale.US, "%.1f", w.totalDurationMs() / 1000.0) + " 秒");
            return;
        }

        // 插畫／漫畫
        int n = w.pages.size();
        hqDesc.setText("開：原圖（PNG／JPG 原檔）・關：長邊 1200px 的 JPG");
        workMeta.setText((w.illustType == 1 ? "漫畫" : "插畫") + "・共 " + n + " 張・" + w.width + "×" + w.height
                + (n > 1 ? "（第 1 張）" : ""));
        workLoading.setVisibility(View.GONE);
        workImage.setVisibility(View.GONE);
        workPager.setVisibility(View.VISIBLE);
        checked = new boolean[n];
        boolean[] savedFlags = new boolean[n];
        for (int i = 0; i < n; i++) {
            savedFlags[i] = savedPages.contains(w.pages.get(i).index);
            checked[i] = !savedFlags[i]; // 存過的預設不勾，只存還沒存過的
        }
        int maxSize = a.getResources().getDisplayMetrics().widthPixels;
        Context ctx = a.getApplicationContext();
        pagesAdapter = new PagesAdapter(n, (image, loading, pos) -> {
            UgoiraDownloader.PageInfo pg = w.pages.get(pos);
            loading.setVisibility(View.VISIBLE);
            a.images.loadRemote(image, pg.regular, UgoiraDownloader.previewPageFile(ctx, w.id, pg.index), maxSize,
                    () -> loading.setVisibility(View.GONE));
        }, checked, this::updateSelection, null);
        pagesAdapter.setSaved(savedFlags);
        workPager.setAdapter(pagesAdapter);
        workPager.setCurrentItem(0, false);
        pageIndicator.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        pagesBar.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        updatePageIndicator();
        updateSelection();
    }

    /** 依作品比例設定預覽高度（太長的圖最多 1.25 倍寬） */
    private void setMediaHeight(int w, int h) {
        int width = a.getResources().getDisplayMetrics().widthPixels;
        int height = (w > 0 && h > 0) ? Math.min(width * h / w, width * 5 / 4) : width * 3 / 4;
        for (View v : new View[]{workImage, workPager}) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            lp.height = height;
            v.setLayoutParams(lp);
        }
    }

    // ------------------------------------------------------------------ 插畫：頁碼與勾選

    private void updatePageIndicator() {
        if (work == null || work.isUgoira()) return;
        int n = work.pages.size();
        int cur = workPager.getCurrentItem();
        pageIndicator.setText((cur + 1) + " / " + n);
    }

    private int selectedCount() {
        if (checked == null) return 0;
        int c = 0;
        for (boolean b : checked) if (b) c++;
        return c;
    }

    private void updateSelection() {
        if (work == null || work.isUgoira() || checked == null) return;
        int n = checked.length;
        int c = selectedCount();
        selectCount.setText("已選 " + c + " / " + n + " 張");
        selectAll.setText(c == n ? "全不選" : "全選");
        DownloadQueue.Job job = DownloadQueue.latestFor(work.id);
        if (!busy && (job == null || !job.active())) {
            setButtons(c > 0, n == 1 ? "下載圖片" : (c == 0 ? "請勾選圖片" : "下載 " + c + " 張圖片"));
        }
    }

    private void toggleSelectAll() {
        if (checked == null || busy) return;
        boolean all = selectedCount() == checked.length;
        java.util.Arrays.fill(checked, !all);
        if (pagesAdapter != null) pagesAdapter.notifyDataSetChanged();
        updateSelection();
    }

    // ------------------------------------------------------------------ 下載

    /** 按「下載」：加入下載佇列，由背景服務處理（離開 App 也會繼續） */
    private void startDownload() {
        if (busy || work == null) return;
        UgoiraDownloader.WorkInfo w = work;
        DownloadQueue.Job existing = DownloadQueue.latestFor(w.id);
        if (existing != null && existing.active()) return;
        DownloadQueue.Job job;
        if (w.isUgoira()) {
            if (previewZip == null) return;
            job = new DownloadQueue.Job(w, hqSwitch.isChecked(), previewZip, null, authorAvatarPath);
        } else {
            if (checked == null || selectedCount() == 0) return;
            List<UgoiraDownloader.PageInfo> selected = new ArrayList<>();
            for (int i = 0; i < w.pages.size(); i++) if (checked[i]) selected.add(w.pages.get(i));
            job = new DownloadQueue.Job(w, hqSwitch.isChecked(), null, selected, authorAvatarPath);
        }
        enqueueChecked(w, job);
    }

    /** 這個作品已經存過的頁碼（動圖是 SavedFiles.GIF） */
    private java.util.Set<Integer> savedPages = new java.util.HashSet<>();

    private String savedHint(UgoiraDownloader.WorkInfo w) {
        int n = w.pages.size(), s = 0;
        for (UgoiraDownloader.PageInfo p : w.pages) if (savedPages.contains(p.index)) s++;
        if (s == 0) return "左右滑動可以看每一張，按「下載」存到相簿。";
        if (s == n) return n == 1 ? "✓ 這張圖已經存過了。" : "✓ 這個作品的 " + n + " 張都已經存過了。";
        return "其中 " + s + " 張已經存過（標示「已存過」，預設不勾），按「下載」只會存還沒存過的。";
    }

    /** 有已經存過的就先問；沒有就直接加入佇列 */
    private void enqueueChecked(UgoiraDownloader.WorkInfo w, DownloadQueue.Job job) {
        if (w.isUgoira()) {
            if (!savedPages.contains(SavedFiles.GIF)) { enqueue(job); return; }
            new AlertDialog.Builder(a)
                    .setTitle("已經存過了")
                    .setMessage("這個動圖已經存在相簿裡了，要再存一份嗎？")
                    .setNegativeButton("略過", null)
                    .setPositiveButton("仍要再存一份", (d, x) -> enqueue(job))
                    .show();
            return;
        }
        List<UgoiraDownloader.PageInfo> fresh = new ArrayList<>();
        for (UgoiraDownloader.PageInfo p : job.pages) if (!savedPages.contains(p.index)) fresh.add(p);
        int dup = job.pages.size() - fresh.size();
        if (dup == 0) { enqueue(job); return; }
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle("已經存過了");
        if (fresh.isEmpty()) {
            b.setMessage(dup == 1 ? "勾選的圖片已經存在相簿裡了，要再存一份嗎？"
                            : "勾選的 " + dup + " 張都已經存在相簿裡了，要再存一份嗎？")
                    .setNegativeButton("略過", null)
                    .setPositiveButton("仍要再存一份", (d, x) -> enqueue(job));
        } else {
            b.setMessage("勾選的 " + job.pages.size() + " 張裡，有 " + dup + " 張已經存過了。")
                    .setNeutralButton("取消", null)
                    .setNegativeButton("全部再存", (d, x) -> enqueue(job))
                    .setPositiveButton("只存沒存過的 " + fresh.size() + " 張", (d, x) -> enqueue(
                            new DownloadQueue.Job(w, job.hq, null, fresh, job.avatarPath)));
        }
        b.show();
    }

    private void enqueue(DownloadQueue.Job job) {
        if (work == null || work.id != job.work.id) return;
        DownloadQueue.Job existing = DownloadQueue.latestFor(job.work.id);
        if (existing != null && existing.active()) return;
        appliedFinal = null;
        DownloadQueue.enqueue(a, job);
        refreshFromQueue();
    }

    /** 已經顯示過結果的工作（避免之後每次佇列更新都蓋掉按鈕文字） */
    private DownloadQueue.Job appliedFinal;

    /** 依下載佇列的狀態，更新上方的佇列列與這張作品卡片 */
    void refreshFromQueue() {
        updateQueueBar();
        if (work == null || busy) return;
        DownloadQueue.Job job = DownloadQueue.latestFor(work.id);
        if (job == null) return;
        switch (job.state) {
            case DownloadQueue.WAITING: {
                int ahead = DownloadQueue.aheadOf(job);
                progress.setProgress(0);
                setStatus(ahead > 0 ? "已加入下載佇列，前面還有 " + ahead + " 個。可以先貼下一個連結。"
                        : "已加入下載佇列。", false, false);
                setButtons(false, "排隊中…");
                break;
            }
            case DownloadQueue.RUNNING:
                progress.setProgress(job.percent);
                setStatus(job.message + "\n離開 App 也會繼續下載，可以先貼下一個連結。", false, false);
                setButtons(false, "下載中…");
                break;
            default:
                if (appliedFinal == job) return;
                appliedFinal = job;
                boolean ok = job.state == DownloadQueue.DONE;
                markSaved(job);
                progress.setProgress(ok ? 100 : 0);
                setStatus(job.result, !ok, ok);
                if (ok) setButtons(true, "再存一次");
                else if (work.isUgoira()) setButtons(true, "下載 GIF");
                else updateSelection();
        }
    }

    /** 下載完成（或部分完成）的頁面記成「已存過」 */
    private void markSaved(DownloadQueue.Job job) {
        if (job.work.isUgoira()) {
            if (job.state == DownloadQueue.DONE) savedPages.add(SavedFiles.GIF);
        } else if (job.savedPageNums != null) {
            savedPages.addAll(job.savedPageNums);
        }
        if (pagesAdapter != null && work != null && !work.isUgoira()) {
            boolean[] f = new boolean[work.pages.size()];
            for (int i = 0; i < f.length; i++) f[i] = savedPages.contains(work.pages.get(i).index);
            pagesAdapter.setSaved(f);
        }
    }

    private void updateQueueBar() {
        DownloadQueue.Job run = DownloadQueue.running();
        int waiting = DownloadQueue.waitingCount();
        if (run == null && waiting == 0) {
            queueStatus.setVisibility(View.GONE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        if (run != null) {
            String t = run.work.title.isEmpty() ? "作品 " + run.work.id : run.work.title;
            sb.append("背景下載中：").append(t).append("（").append(run.percent).append("%）");
        }
        if (waiting > 0) sb.append(sb.length() > 0 ? "・" : "").append("排隊中 ").append(waiting).append(" 個");
        queueStatus.setText(sb.toString());
        queueStatus.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ 動圖播放控制

    private void startPlayer() {
        stopPlayer();
        if (work == null || previewZip == null) return;
        player = new UgoiraPlayer(workImage, previewZip, work.frames);
        player.start();
        if (!visible || !resumed) player.pause();
    }

    private void stopPlayer() {
        if (player != null) {
            player.stop();
            player = null;
        }
    }

    void setVisible(boolean v) {
        visible = v;
        updatePlayback();
    }

    void onResume() {
        resumed = true;
        updatePlayback();
    }

    void onPause() {
        resumed = false;
        updatePlayback();
    }

    void release() {
        DownloadQueue.removeListener(queueListener);
        stopPlayer();
    }

    private void updatePlayback() {
        if (player == null) return;
        if (visible && resumed) player.resume();
        else player.pause();
    }

    // ------------------------------------------------------------------ 小工具

    private void setButtons(boolean enabled, String downloadText) {
        downloadButton.setEnabled(enabled);
        pasteButton.setEnabled(!busy);
        downloadButton.setText(downloadText);
    }

    private void setStatus(String msg, boolean error, boolean success) {
        status.setText(msg);
        int color = error ? R.color.error : (success ? R.color.success : R.color.text_secondary);
        status.setTextColor(a.getColor(color));
    }

    private static String describe(Throwable e) {
        if (e instanceof UgoiraDownloader.UserFacingException) return e.getMessage();
        if (e instanceof OutOfMemoryError) return "記憶體不足，這個檔案太大了。請關閉「高畫質」再試一次。";
        if (e instanceof java.net.UnknownHostException) return "連不上 pixiv，請檢查網路連線。";
        if (e instanceof java.net.SocketTimeoutException) return "連線逾時，請稍後再試。";
        return "發生錯誤：" + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : "：" + e.getMessage());
    }

    /** 刪掉其他作品的預覽暫存檔（keepId = 要保留的作品） */
    private void clearOldCache(long keepId) {
        File[] files = a.getCacheDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            boolean ours = n.startsWith("preview_") || n.startsWith("orig_") || n.startsWith("ugoira_")
                    || n.startsWith("page_") || n.startsWith("save_");
            boolean keep = n.equals("preview_" + keepId + ".zip") || n.startsWith("page_" + keepId + "_");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(?:preview|orig|page|save|ugoira)_(\\d+)").matcher(n);
            if (m.find() && DownloadQueue.isActive(Long.parseLong(m.group(1)))) keep = true;
            if (ours && !keep) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
