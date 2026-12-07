package app.ugoiragif;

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

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** 「下載」分頁：貼上連結 → 顯示作品卡片並播放動圖 → 存成 GIF。 */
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
    private final ProgressBar workLoading;
    private final TextView workTitle;
    private final TextView workR18;
    private final TextView workMeta;
    private final Switch hqSwitch;
    private final ProgressBar progress;
    private final TextView status;

    private UgoiraDownloader.WorkInfo work;
    private File previewZip;
    private String authorAvatarPath = "";
    private UgoiraPlayer player;
    private boolean busy;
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
        workLoading = a.findViewById(R.id.work_loading);
        workTitle = a.findViewById(R.id.work_title);
        workR18 = a.findViewById(R.id.work_r18);
        workMeta = a.findViewById(R.id.work_meta);
        hqSwitch = a.findViewById(R.id.hq_switch);
        progress = a.findViewById(R.id.progress);
        status = a.findViewById(R.id.status_text);

        MainActivity.makeCircle(authorAvatar);
        pasteButton.setOnClickListener(v -> pasteFromClipboard());
        downloadButton.setOnClickListener(v -> onDownloadClicked());
        a.findViewById(R.id.hq_row).setOnClickListener(v -> hqSwitch.toggle());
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
        if (work != null && work.id == id && previewZip != null && previewZip.exists()) startDownload();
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
        authorAvatarPath = "";
        inputStatus.setVisibility(View.GONE);
        emptyHint.setVisibility(View.GONE);
        card.setVisibility(View.VISIBLE);
        authorAvatar.setImageDrawable(null);
        authorName.setText("");
        workImage.setImageDrawable(null);
        setImageHeight(1, 1);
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
                a.runOnUiThread(() -> fillCard(w));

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

                // 預覽用的小尺寸影格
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
                    if (thenDownload) {
                        startDownload();
                    } else {
                        setButtons(true, "下載 GIF");
                        setStatus("確認是這個作品後，按「下載 GIF」存到相簿。", false, false);
                    }
                });
            } catch (Throwable e) {
                String msg = describe(e);
                a.runOnUiThread(() -> {
                    busy = false;
                    setButtons(true, "下載 GIF");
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
        workMeta.setText(w.width + "×" + w.height + "・" + w.frameCount() + " 格・"
                + String.format(java.util.Locale.US, "%.1f", w.totalDurationMs() / 1000.0) + " 秒");
        setImageHeight(w.width, w.height);
    }

    /** 依作品比例設定預覽高度（太長的圖最多 1.25 倍寬） */
    private void setImageHeight(int w, int h) {
        int width = a.getResources().getDisplayMetrics().widthPixels;
        int height = (w > 0 && h > 0) ? Math.min(width * h / w, width * 5 / 4) : width * 3 / 4;
        ViewGroup.LayoutParams lp = workImage.getLayoutParams();
        lp.height = height;
        workImage.setLayoutParams(lp);
    }

    // ------------------------------------------------------------------ 下載

    private void startDownload() {
        if (busy || work == null || previewZip == null) return;
        busy = true;
        UgoiraDownloader.WorkInfo w = work;
        File preview = previewZip;
        boolean hq = hqSwitch.isChecked();
        String avatarPath = authorAvatarPath;
        setButtons(false, "處理中…");
        hqSwitch.setEnabled(false);
        setStatus("準備中…", false, false);
        progress.setProgress(0);
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        Context ctx = a.getApplicationContext();
        UgoiraDownloader.Listener listener = (msg, p) -> a.runOnUiThread(() -> {
            status.setText(msg);
            progress.setProgress(p);
        });
        new Thread(() -> {
            File origZip = null;
            try {
                File zip = preview;
                int from = 0;
                if (hq && !w.originalSrc.equals(w.src)) {
                    origZip = new File(ctx.getCacheDir(), "orig_" + w.id + ".zip");
                    UgoiraDownloader.downloadFile(w.originalSrc, origZip, listener, 0, 30);
                    zip = origZip;
                    from = 30;
                }
                long time = System.currentTimeMillis();
                File thumb = HistoryStore.thumbFile(ctx, w.id, time);
                UgoiraDownloader.Result r = UgoiraDownloader.encodeToGallery(ctx, zip, w, hq, thumb, listener, from, 100);

                HistoryStore.Record rec = new HistoryStore.Record();
                rec.id = w.id;
                rec.time = time;
                rec.title = w.title;
                rec.userId = w.userId;
                rec.userName = w.userName;
                rec.uri = r.uri.toString();
                rec.width = r.width;
                rec.height = r.height;
                rec.frames = r.frameCount;
                rec.bytes = r.bytes;
                rec.hq = hq;
                rec.r18 = w.isR18();
                rec.thumbPath = thumb.exists() ? thumb.getAbsolutePath() : "";
                rec.avatarPath = avatarPath;
                HistoryStore.add(ctx, rec);
                CloudBackup.requestSync(ctx);

                a.runOnUiThread(() -> onDone(w, r, hq));
            } catch (Throwable e) {
                String msg = describe(e);
                a.runOnUiThread(() -> onFailed(msg));
            } finally {
                if (origZip != null) //noinspection ResultOfMethodCallIgnored
                    origZip.delete();
            }
        }, "save-gif").start();
    }

    private void onDone(UgoiraDownloader.WorkInfo w, UgoiraDownloader.Result r, boolean hq) {
        busy = false;
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hqSwitch.setEnabled(true);
        progress.setProgress(100);
        setButtons(true, "再存一次");
        String detail = r.width + "×" + r.height + "・" + r.frameCount + " 格・"
                + UgoiraDownloader.formatSize(r.bytes) + (hq ? "・高畫質" : "");
        String note = hq && w.originalIsSmall()
                ? "\n這個作品原圖不超過 600px，尺寸和一般相同，但有抖色處理減少色帶。" : "";
        setStatus("✓ 已存到相簿「Pictures/Pixiv」\n" + detail + note, false, true);
    }

    private void onFailed(String msg) {
        busy = false;
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hqSwitch.setEnabled(true);
        progress.setProgress(0);
        setButtons(true, "下載 GIF");
        setStatus(msg, true, false);
    }

    // ------------------------------------------------------------------ 播放控制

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
        pasteButton.setEnabled(enabled);
        downloadButton.setText(downloadText);
    }

    private void setStatus(String msg, boolean error, boolean success) {
        status.setText(msg);
        int color = error ? R.color.error : (success ? R.color.success : R.color.text_secondary);
        status.setTextColor(a.getColor(color));
    }

    private static String describe(Throwable e) {
        if (e instanceof UgoiraDownloader.UserFacingException) return e.getMessage();
        if (e instanceof OutOfMemoryError) return "記憶體不足，這個動圖太大了。請關閉「高畫質」再試一次。";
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
            if ((n.startsWith("preview_") || n.startsWith("orig_") || n.startsWith("ugoira_"))
                    && !n.equals("preview_" + keepId + ".zip")) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
