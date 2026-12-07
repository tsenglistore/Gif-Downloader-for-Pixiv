package app.ugoiragif;

import android.app.Activity;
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
    static final int TAB_HISTORY = 1;
    static final int TAB_PROFILE = 2;
    private static final String[] TITLES = {"下載", "下載紀錄", "個人首頁"};

    final ImageLoader images = new ImageLoader();

    private TextView titleText;
    private View[] pages;
    private ViewGroup[] navItems;
    private int currentTab = -1;

    private DownloadPage downloadPage;
    private HistoryPage historyPage;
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
                findViewById(R.id.page_history),
                findViewById(R.id.page_profile)};
        navItems = new ViewGroup[]{
                findViewById(R.id.nav_download),
                findViewById(R.id.nav_history),
                findViewById(R.id.nav_profile)};
        for (int i = 0; i < navItems.length; i++) {
            int tab = i;
            navItems[i].setOnClickListener(v -> selectTab(tab));
        }

        CloudBackup.migrate(this);
        downloadPage = new DownloadPage(this);
        historyPage = new HistoryPage(this);
        profilePage = new ProfilePage(this);

        CloudBackup.onChanged = () -> {
            profilePage.refreshCloud();
            if (currentTab == TAB_HISTORY) historyPage.refresh();
        };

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
        downloadPage.onResume();
        CloudBackup.syncIfStale(this, 30);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (!CloudBackup.handleActivityResult(this, requestCode, resultCode, data)) {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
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
        CloudBackup.onChanged = null;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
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
