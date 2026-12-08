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
    private final View characterRow;
    private final android.widget.LinearLayout characterChips;
    private final TextView characterPath;
    /** 目前選的角色資料夾；null = 直接放作者資料夾 */
    private String selectedCharacter;
    /** 使用者自己點過標籤（要記住這個選擇） */
    private boolean userPickedCharacter;

    private UgoiraDownloader.WorkInfo work;
    private File previewZip;
    /** 插畫：每一頁是否勾選 */
    private boolean[] checked;
    private PagesAdapter pagesAdapter;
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
        characterRow = a.findViewById(R.id.character_row);
        characterChips = a.findViewById(R.id.character_chips);
        characterPath = a.findViewById(R.id.character_path);

        MainActivity.makeCircle(authorAvatar);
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
        selectedCharacter = null;
        userPickedCharacter = false;
        characterRow.setVisibility(View.GONE);
        characterChips.removeAllViews();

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

                // 猜角色資料夾（會查 pixiv 百科事典，查過的會快取）
                a.runOnUiThread(() -> {
                    if (work == w) status.setText("判斷角色資料夾…");
                });
                String guessed = CharacterFolders.guess(ctx, w.tags, cookie);
                a.runOnUiThread(() -> {
                    if (work == w) showCharacterChips(w, guessed);
                });

                if (!w.isUgoira()) {
                    // 插畫：預覽圖在滑動時才逐張載入
                    a.runOnUiThread(() -> {
                        if (work != w) return;
                        busy = false;
                        if (thenDownload) {
                            startDownload();
                        } else {
                            updateSelection();
                            setStatus("左右滑動可以看每一張，按「下載」存到相簿。", false, false);
                        }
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
        java.util.Arrays.fill(checked, true);
        int maxSize = a.getResources().getDisplayMetrics().widthPixels;
        Context ctx = a.getApplicationContext();
        pagesAdapter = new PagesAdapter(n, (image, loading, pos) -> {
            UgoiraDownloader.PageInfo pg = w.pages.get(pos);
            loading.setVisibility(View.VISIBLE);
            a.images.loadRemote(image, pg.regular, UgoiraDownloader.previewPageFile(ctx, w.id, pg.index), maxSize,
                    () -> loading.setVisibility(View.GONE));
        }, checked, this::updateSelection, null);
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

    // ------------------------------------------------------------------ 角色資料夾

    private void showCharacterChips(UgoiraDownloader.WorkInfo w, String guessed) {
        if (!userPickedCharacter) selectedCharacter = guessed;
        characterChips.removeAllViews();
        addChip(w, null, "不分角色");
        for (CharacterGuesser.Tag t : w.tags) {
            if (!t.name.isEmpty()) addChip(w, t.name, t.name);
        }
        characterRow.setVisibility(View.VISIBLE);
        updateCharacterUi(w);
    }

    private void addChip(UgoiraDownloader.WorkInfo w, String value, String label) {
        TextView chip = new TextView(a);
        chip.setText(label);
        chip.setTextSize(13);
        float d = a.getResources().getDisplayMetrics().density;
        chip.setPadding(Math.round(12 * d), Math.round(6 * d), Math.round(12 * d), Math.round(6 * d));
        chip.setTag(value == null ? "" : value);
        chip.setOnClickListener(v -> {
            if (busy) return;
            selectedCharacter = value;
            userPickedCharacter = true;
            updateCharacterUi(w);
        });
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(Math.round(4 * d));
        lp.setMarginEnd(Math.round(4 * d));
        characterChips.addView(chip, lp);
    }

    private void updateCharacterUi(UgoiraDownloader.WorkInfo w) {
        String sel = selectedCharacter == null ? "" : selectedCharacter;
        for (int i = 0; i < characterChips.getChildCount(); i++) {
            TextView chip = (TextView) characterChips.getChildAt(i);
            boolean on = sel.equals(chip.getTag());
            chip.setBackgroundResource(on ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
            chip.setTextColor(on ? 0xFFFFFFFF : a.getColor(R.color.text_primary));
        }
        characterPath.setText("存到：" + GalleryOrganizer.folderFor(w.userName, selectedCharacter)
                .replaceFirst("^Pictures/", ""));
    }

    /** 開始存檔前：把選好的角色交給下載流程，並記住你自己挑的角色 */
    private void applyCharacter(UgoiraDownloader.WorkInfo w) {
        w.character = selectedCharacter;
        if (userPickedCharacter) CharacterFolders.rememberChoice(a, selectedCharacter);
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
        if (!busy) {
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

    private void startDownload() {
        if (busy || work == null) return;
        if (work.isUgoira()) startGifDownload();
        else startImagesDownload();
    }

    private void startGifDownload() {
        if (previewZip == null) return;
        busy = true;
        UgoiraDownloader.WorkInfo w = work;
        applyCharacter(w);
        File preview = previewZip;
        boolean hq = hqSwitch.isChecked();
        String avatarPath = authorAvatarPath;
        beginWork();

        Context ctx = a.getApplicationContext();
        UgoiraDownloader.Listener listener = progressListener();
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

                HistoryStore.Record rec = baseRecord(w, time, hq, avatarPath);
                rec.uri = r.uri.toString();
                rec.width = r.width;
                rec.height = r.height;
                rec.frames = r.frameCount;
                rec.bytes = r.bytes;
                rec.thumbPath = thumb.exists() ? thumb.getAbsolutePath() : "";
                HistoryStore.add(ctx, rec);
                CloudBackup.requestSync(ctx);

                String detail = r.width + "×" + r.height + "・" + r.frameCount + " 格・"
                        + UgoiraDownloader.formatSize(r.bytes) + (hq ? "・高畫質" : "");
                String note = hq && w.originalIsSmall()
                        ? "\n這個作品原圖不超過 600px，尺寸和一般相同，但有抖色處理減少色帶。" : "";
                String where = GalleryOrganizer.folderFor(w.userName, w.character).replaceFirst("^Pictures/", "");
                a.runOnUiThread(() -> onDone("✓ 已存到相簿「" + where + "」\n" + detail + note, "再存一次"));
            } catch (Throwable e) {
                String msg = describe(e);
                a.runOnUiThread(() -> onFailed(msg, "下載 GIF"));
            } finally {
                if (origZip != null) //noinspection ResultOfMethodCallIgnored
                    origZip.delete();
            }
        }, "save-gif").start();
    }

    private void startImagesDownload() {
        if (checked == null || selectedCount() == 0) return;
        busy = true;
        UgoiraDownloader.WorkInfo w = work;
        applyCharacter(w);
        List<UgoiraDownloader.PageInfo> selected = new ArrayList<>();
        for (int i = 0; i < w.pages.size(); i++) if (checked[i]) selected.add(w.pages.get(i));
        boolean hq = hqSwitch.isChecked();
        String avatarPath = authorAvatarPath;
        beginWork();

        Context ctx = a.getApplicationContext();
        UgoiraDownloader.Listener listener = progressListener();
        long time = System.currentTimeMillis();
        new Thread(() -> {
            List<UgoiraDownloader.SavedPage> saved;
            String error = null;
            try {
                saved = UgoiraDownloader.savePages(ctx, w, selected, hq,
                        page -> HistoryStore.pageThumbFile(ctx, w.id, time, page), listener);
            } catch (UgoiraDownloader.PartialSaveException e) {
                saved = e.saved;
                error = describe(e.getCause() != null ? e.getCause() : e);
            } catch (Throwable e) {
                String msg = describe(e);
                a.runOnUiThread(() -> onFailed(msg, "下載 " + selected.size() + " 張圖片"));
                return;
            }

            // 存好的部分寫進紀錄（就算後面失敗，已存的也記下來）
            HistoryStore.Record rec = baseRecord(w, time, hq, avatarPath);
            rec.type = w.typeName();
            long total = 0;
            for (UgoiraDownloader.SavedPage sp : saved) {
                rec.uris.add(sp.uri.toString());
                rec.pageNums.add(sp.pageNum);
                rec.mimes.add(sp.mime);
                rec.pageThumbs.add(sp.thumb != null ? sp.thumb.getAbsolutePath() : "");
                total += sp.bytes;
            }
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
            String detail = n + " 張・" + UgoiraDownloader.formatSize(total) + (hq ? "・原圖" : "・1200px JPG");
            String err = error;
            a.runOnUiThread(() -> {
                if (err == null) {
                    String where = GalleryOrganizer.folderFor(w.userName, w.character).replaceFirst("^Pictures/", "");
                    onDone("✓ 已存 " + n + " 張到相簿「" + where + "」\n" + detail, "再存一次");
                } else {
                    onFailed("已存 " + n + " / " + selected.size() + " 張，其餘失敗：" + err, "再試一次");
                }
            });
        }, "save-images").start();
    }

    private HistoryStore.Record baseRecord(UgoiraDownloader.WorkInfo w, long time, boolean hq, String avatarPath) {
        HistoryStore.Record rec = new HistoryStore.Record();
        rec.id = w.id;
        rec.time = time;
        rec.title = w.title;
        rec.userId = w.userId;
        rec.userName = w.userName;
        rec.hq = hq;
        rec.r18 = w.isR18();
        rec.avatarPath = avatarPath;
        rec.character = w.character == null ? "" : w.character;
        return rec;
    }

    private UgoiraDownloader.Listener progressListener() {
        return (msg, p) -> a.runOnUiThread(() -> {
            status.setText(msg);
            progress.setProgress(p);
        });
    }

    private void beginWork() {
        setButtons(false, "處理中…");
        hqSwitch.setEnabled(false);
        selectAll.setEnabled(false);
        setStatus("準備中…", false, false);
        progress.setProgress(0);
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void endWork() {
        busy = false;
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hqSwitch.setEnabled(true);
        selectAll.setEnabled(true);
    }

    private void onDone(String msg, String buttonText) {
        endWork();
        progress.setProgress(100);
        setButtons(true, buttonText);
        setStatus(msg, false, true);
    }

    private void onFailed(String msg, String buttonText) {
        endWork();
        progress.setProgress(0);
        setButtons(true, buttonText);
        setStatus(msg, true, false);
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
            if (ours && !keep) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
