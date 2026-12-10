package app.ugoiragif;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;

public class MainActivity extends Activity {

    static final int TAB_DOWNLOAD = 0;
    static final int TAB_GALLERY = 1;
    static final int TAB_HISTORY = 2;
    static final int TAB_PROFILE = 3;
    private static final String[] TITLES = {"下載", "鑑賞", "下載紀錄", "個人首頁"};

    final ImageLoader images = new ImageLoader();

    private TextView titleText;
    private View[] pages;
    private ViewGroup[] navItems;
    private int currentTab = -1;

    private DownloadPage downloadPage;
    private int seenFinished = DownloadQueue.finishedCount;
    private final Runnable historyRefresher = () -> {
        if (seenFinished != DownloadQueue.finishedCount) {
            seenFinished = DownloadQueue.finishedCount;
            if (this.currentTab == TAB_HISTORY) this.historyPage.refresh();
            if (this.currentTab == TAB_GALLERY) this.galleryPage.refresh();
        }
    };
    private HistoryPage historyPage;
    private GalleryPage galleryPage;
    private ProfilePage profilePage;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        SystemBars.apply(this, findViewById(R.id.root), findViewById(R.id.top_bar), 56,
                findViewById(R.id.bottom_nav), 60);

        titleText = findViewById(R.id.title_text);
        pages = new View[]{
                findViewById(R.id.page_download),
                findViewById(R.id.page_gallery),
                findViewById(R.id.page_history),
                findViewById(R.id.page_profile)};
        navItems = new ViewGroup[]{
                findViewById(R.id.nav_download),
                findViewById(R.id.nav_gallery),
                findViewById(R.id.nav_history),
                findViewById(R.id.nav_profile)};
        for (int i = 0; i < navItems.length; i++) {
            int tab = i;
            navItems[i].setOnClickListener(v -> selectTab(tab));
        }

        CloudBackup.migrate(this);
        downloadPage = new DownloadPage(this);
        historyPage = new HistoryPage(this);
        galleryPage = new GalleryPage(this);
        profilePage = new ProfilePage(this);

        CloudBackup.onChanged = () -> {
            profilePage.refreshCloud();
            if (currentTab == TAB_HISTORY) historyPage.refresh();
            if (currentTab == TAB_GALLERY) galleryPage.refresh();
        };

        // 背景下載完成時，紀錄頁如果開著就重新整理
        DownloadQueue.addListener(historyRefresher);

        selectTab(TAB_DOWNLOAD);
        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** 從 pixiv App 按「分享」→ 選這個 App */
    private void handleShareIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return;
        selectTab(TAB_DOWNLOAD);
        downloadPage.onSharedText(text);
    }

    @Override
    protected void onResume() {
        super.onResume();
        profilePage.refresh();
        if (currentTab == TAB_HISTORY) historyPage.refresh();
        if (currentTab == TAB_GALLERY) galleryPage.refresh();
        downloadPage.onResume();
        downloadPage.refreshFromQueue(); // 回到 App 時顯示背景下載的最新狀態
        CloudBackup.syncIfStale(this, 30);
        if (!organizing) runDedupe();
        // 更新到依「作者」分資料夾的版本後，自動整理一次舊檔案；之後每天最多檢查一次有沒有漏掉的檔案
        if (!organizing) {
            boolean first = !prefs().getBoolean("organized_v3", false);
            long last = prefs().getLong("organize_checked", 0);
            if (first || System.currentTimeMillis() - last > 24 * 60 * 60 * 1000L) runOrganize(first);
        }
    }

    // ------------------------------------------------------------------ 清除重複的圖片（只做一次）

    private static final int REQ_PHOTOS_DEDUPE = 4302;
    private boolean deduping;

    private void runDedupe() {
        if (deduping || prefs().getBoolean("dedup_v1", false)) return;
        deduping = true;
        // 要能看到相簿裡所有 Pixiv 檔案（包含重裝 App 前存的），才找得到全部的重複
        if (!SavedFiles.canSeeAllPhotos(this)) {
            requestPermissions(new String[]{SavedFiles.photoPermission()}, REQ_PHOTOS_DEDUPE);
            return;
        }
        findDuplicates();
    }

    private void findDuplicates() {
        SavedFiles.findDuplicates(this, dups -> {
            if (isFinishing()) { deduping = false; return; }
            if (dups.isEmpty()) {
                finishDedupe();
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("清除重複的圖片")
                    .setMessage("相簿裡有 " + dups.size() + " 個重複的檔案（同一張圖存了好幾份）。\n\n"
                            + "要刪掉多出來的、每張只留一份嗎？會保留檔案最大（畫質最好）的那份。")
                    .setCancelable(false)
                    .setNegativeButton("保留", (d, w) -> finishDedupe())
                    .setPositiveButton("刪除重複", (d, w) -> SavedFiles.delete(this, dups, n -> {
                        Toast.makeText(this, n > 0 ? "已刪除 " + n + " 個重複的檔案" : "沒有刪除任何檔案",
                                Toast.LENGTH_LONG).show();
                        finishDedupe();
                        if (currentTab == TAB_HISTORY) historyPage.refresh();
                    }))
                    .show();
        });
    }

    private void finishDedupe() {
        deduping = false;
        prefs().edit().putBoolean("dedup_v1", true).apply();
    }

    // ------------------------------------------------------------------ 整理相簿資料夾

    private boolean organizing;

    /** first = 更新後第一次整理（會顯示「整理中」）；其他時候安靜檢查，有整理到東西才提示 */
    void runOrganize(boolean first) {
        if (organizing) return;
        organizing = true;
        if (first) Toast.makeText(this, "正在依「作者」整理相簿資料夾…", Toast.LENGTH_SHORT).show();
        GalleryOrganizer.organize(this, (moved, need, failed) -> {
            organizing = false;
            prefs().edit().putBoolean("organized_v3", true)
                    .putLong("organize_checked", System.currentTimeMillis()).apply();
            // 上一版依角色分類時留下的標籤快取，已經用不到了
            getSharedPreferences("pixpedia", MODE_PRIVATE).edit().clear().apply();
            getSharedPreferences("characters", MODE_PRIVATE).edit().clear().apply();
            if (need > 0 && GalleryOrganizer.canAskPermission()) {
                new AlertDialog.Builder(this)
                        .setTitle("整理相簿資料夾")
                        .setMessage((moved > 0 ? "已把 " + moved + " 個檔案搬到「作者」資料夾。\n\n" : "")
                                + "還有 " + need + " 個檔案是之前（例如重裝 App 前）存的，Android 需要你同意，App 才能搬移它們。")
                        .setNegativeButton("之後再說", (d, w) -> Toast.makeText(this,
                                "明天打開 App 時會再問你一次", Toast.LENGTH_LONG).show())
                        .setPositiveButton("同意搬移", (d, w) -> GalleryOrganizer.askPermission(this))
                        .show();
                return;
            }
            String msg;
            if (moved > 0) msg = "已把 " + moved + " 個檔案整理到「作者」資料夾";
            else msg = null;
            if (failed > 0) msg = (msg == null ? "" : msg + "，") + failed + " 個檔案無法搬移";
            if (need > 0) msg = (msg == null ? "" : msg + "，") + need + " 個檔案需要到相簿手動搬移";
            if (msg != null) Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (GalleryOrganizer.handleActivityResult(this, requestCode, resultCode, data, (moved, need, failed) -> {
            String msg = resultCode == RESULT_OK
                    ? "已把 " + moved + " 個檔案整理到「作者」資料夾" + (failed > 0 ? "，" + failed + " 個無法搬移" : "")
                    : "已取消，明天打開 App 時會再問你一次";
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        })) return;
        if (SavedFiles.handleActivityResult(this, requestCode, resultCode, data)) return;
        if (WorkActions.handleActivityResult(this, requestCode, resultCode)) return;
        if (!CloudBackup.handleActivityResult(this, requestCode, resultCode, data)) {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == GalleryPage.REQ_PHOTOS) {
            galleryPage.onPhotoPermissionResult(grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (requestCode == REQ_PHOTOS_DEDUPE) {
            findDuplicates(); // 沒給權限也照樣清 App 自己存的檔案
            return;
        }
        if (requestCode == HistoryPage.REQ_PHOTOS) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            historyPage.onPhotoPermissionResult(granted);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        downloadPage.onPause();
    }

    @Override
    protected void onDestroy() {
        downloadPage.release();
        DownloadQueue.removeListener(historyRefresher);
        CloudBackup.onChanged = null;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (currentTab == TAB_GALLERY && galleryPage.onBack()) return;
        if (currentTab != TAB_DOWNLOAD) selectTab(TAB_DOWNLOAD);
        else super.onBackPressed();
    }

    void selectTab(int tab) {
        if (tab == currentTab) return;
        currentTab = tab;
        titleText.setText(TITLES[tab]);
        int on = getColor(R.color.nav_item_selected);
        int off = getColor(R.color.nav_item);
        for (int i = 0; i < pages.length; i++) {
            boolean selected = i == tab;
            pages[i].setVisibility(selected ? View.VISIBLE : View.GONE);
            ImageView icon = (ImageView) navItems[i].getChildAt(0);
            TextView label = (TextView) navItems[i].getChildAt(1);
            icon.setImageTintList(ColorStateList.valueOf(selected ? on : off));
            label.setTextColor(selected ? on : off);
            navItems[i].setSelected(selected);
        }
        downloadPage.setVisible(tab == TAB_DOWNLOAD);
        if (tab == TAB_HISTORY) historyPage.refresh();
        if (tab == TAB_GALLERY) galleryPage.refresh();
        if (tab == TAB_PROFILE) profilePage.refresh();
    }

    // ------------------------------------------------------------------ 共用小工具

    SharedPreferences prefs() {
        return getSharedPreferences("settings", MODE_PRIVATE);
    }

    String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** 把 ImageView 裁成圓形 */
    static void makeCircle(View v) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        v.setClipToOutline(true);
    }
}
