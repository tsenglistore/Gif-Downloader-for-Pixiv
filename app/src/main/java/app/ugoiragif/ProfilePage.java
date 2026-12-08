package app.ugoiragif;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** 「個人首頁」分頁：pixiv 帳號與設定。 */
final class ProfilePage {

    private final MainActivity a;
    private final ImageView headerBg;
    private final ImageView avatar;
    private final TextView name;
    private final TextView sub;
    private final Button loginButton;
    private final View logoutRow;
    private final Switch defaultHq;
    private final TextView cloudStatus;
    private final View cloudProgress;

    private PixivAccount account;
    private String fetchingUid;

    ProfilePage(MainActivity activity) {
        a = activity;
        headerBg = a.findViewById(R.id.header_bg);
        avatar = a.findViewById(R.id.profile_avatar);
        name = a.findViewById(R.id.profile_name);
        sub = a.findViewById(R.id.profile_sub);
        loginButton = a.findViewById(R.id.login_button);
        logoutRow = a.findViewById(R.id.row_logout);
        defaultHq = a.findViewById(R.id.default_hq_switch);
        cloudStatus = a.findViewById(R.id.cloud_status);
        cloudProgress = a.findViewById(R.id.cloud_progress);
        a.findViewById(R.id.row_cloud).setOnClickListener(v -> onCloudClicked());
        TextView version = a.findViewById(R.id.version_text);

        MainActivity.makeCircle(avatar);
        version.setText("v" + a.versionName());

        loginButton.setOnClickListener(v -> a.startActivity(new Intent(a, LoginActivity.class)));
        logoutRow.setOnClickListener(v -> confirmLogout());

        defaultHq.setChecked(a.prefs().getBoolean("hq", false));
        defaultHq.setOnCheckedChangeListener((v, checked) -> a.prefs().edit().putBoolean("hq", checked).apply());
        a.findViewById(R.id.row_default_hq).setOnClickListener(v -> defaultHq.toggle());

        a.findViewById(R.id.row_folder).setOnClickListener(v -> new AlertDialog.Builder(a)
                .setTitle("儲存位置")
                .setMessage("GIF 和圖片會依作者、角色分資料夾存進手機相簿：\n\nPictures/Pixiv/作者名/角色名/\n\n"
                        + "角色是依 pixiv 標籤自動判斷，下載時可以在作品卡片上改；沒有角色就直接放作者資料夾。\n\n"
                        + "要把舊檔案也重新整理到對應的資料夾嗎？（需要連網向 pixiv 查詢標籤，作品多時會花一點時間）")
                .setNegativeButton("關閉", null)
                .setPositiveButton("整理舊檔案", (d, w) -> a.runOrganize(true))
                .show());
        a.findViewById(R.id.row_clear_history).setOnClickListener(v -> confirmClearHistory());
        a.findViewById(R.id.row_version).setOnClickListener(v ->
                Toast.makeText(a, "動圖轉 GIF v" + a.versionName(), Toast.LENGTH_SHORT).show());
    }

    // ------------------------------------------------------------------ 雲端備份

    void refreshCloud() {
        boolean on = CloudBackup.isEnabled(a);
        boolean syncing = CloudBackup.isSyncing();
        cloudProgress.setVisibility(syncing ? View.VISIBLE : View.GONE);
        String err = CloudBackup.lastError(a);
        StringBuilder sb = new StringBuilder();
        if (!on) {
            sb.append("未開啟・開啟後刪除 App 也能找回紀錄");
            String email = CloudBackup.email(a);
            if (!email.isEmpty()) sb.append("\n目前顯示 ").append(email).append(" 的紀錄");
        } else {
            String email = CloudBackup.email(a);
            sb.append(email.isEmpty() ? "已開啟" : email);
            sb.append("\n");
            if (syncing) sb.append("備份中…");
            else if (CloudBackup.lastSync(a) > 0)
                sb.append("上次備份：").append(new java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.TAIWAN)
                        .format(new java.util.Date(CloudBackup.lastSync(a))));
            else sb.append("尚未備份");
        }
        if (!err.isEmpty() && !syncing) sb.append("\n").append(err);
        cloudStatus.setText(sb.toString());
        cloudStatus.setTextColor(a.getColor(!err.isEmpty() && !syncing ? R.color.error : R.color.text_secondary));
    }

    private void onCloudClicked() {
        if (!CloudBackup.isEnabled(a)) {
            new AlertDialog.Builder(a)
                    .setTitle("開啟 Google 雲端備份")
                    .setMessage("下載紀錄、封面縮圖與作者頭像會備份到你 Google 雲端硬碟裡的「App 專用隱藏資料夾」，"
                            + "只有這個 App 讀得到。\n\n每個 Google 帳號各自一份紀錄；選擇帳號後，"
                            + "手機上這個帳號的紀錄會和雲端合併，不會丟失。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("選擇 Google 帳號", (d, w) -> CloudBackup.startPickAccount(a))
                    .show();
            return;
        }
        String[] items = {"立即備份", "切換 Google 帳號", "停止雲端備份"};
        new AlertDialog.Builder(a)
                .setTitle(CloudBackup.email(a))
                .setItems(items, (d, which) -> {
                    if (which == 0) CloudBackup.requestSync(a);
                    else if (which == 1) confirmSwitchAccount();
                    else confirmDisableCloud();
                })
                .show();
    }

    private void confirmSwitchAccount() {
        new AlertDialog.Builder(a)
                .setTitle("切換 Google 帳號")
                .setMessage("會先把 " + CloudBackup.email(a) + " 的紀錄備份到它自己的雲端，"
                        + "再切換到你選的帳號，只顯示那個帳號的紀錄。\n\n每個帳號的紀錄都會保留，之後切回來就看得到。")
                .setNegativeButton("取消", null)
                .setPositiveButton("選擇帳號", (d, w) -> CloudBackup.startPickAccount(a))
                .show();
    }

    private void confirmDisableCloud() {
        new AlertDialog.Builder(a)
                .setTitle("停止雲端備份？")
                .setMessage("之後的下載不會再備份。雲端上已經備份的資料會保留，之後重新開啟就能再合併回來。")
                .setNegativeButton("取消", null)
                .setPositiveButton("停止", (d, w) -> CloudBackup.disable(a))
                .show();
    }

    // ------------------------------------------------------------------ 帳號

    void refresh() {
        refreshCloud();
        String uid = PixivSession.userId();
        if (uid == null) {
            account = null;
            name.setText("尚未登入");
            sub.setText("登入後可以下載 R-18 動圖");
            showDefaultAvatar();
            headerBg.setImageDrawable(null);
            loginButton.setVisibility(View.VISIBLE);
            logoutRow.setVisibility(View.GONE);
            return;
        }
        loginButton.setVisibility(View.GONE);
        logoutRow.setVisibility(View.VISIBLE);
        if (account == null || !uid.equals(account.userId)) account = PixivAccount.loadCached(a, uid);
        showAccount(uid);

        if ((account == null || account.avatar == null) && !uid.equals(fetchingUid)) {
            fetchingUid = uid;
            String cookie = PixivSession.cookieHeader();
            new Thread(() -> {
                PixivAccount fetched = null;
                try {
                    fetched = PixivAccount.fetch(a.getApplicationContext(), uid, cookie);
                } catch (Throwable ignored) {
                }
                PixivAccount result = fetched;
                a.runOnUiThread(() -> {
                    fetchingUid = null;
                    if (result != null && uid.equals(PixivSession.userId())) {
                        account = result;
                        showAccount(uid);
                    }
                });
            }, "pixiv-account").start();
        }
    }

    private void showAccount(String uid) {
        String n = account != null && !account.name.isEmpty() ? account.name : "pixiv 使用者";
        name.setText(n);
        sub.setText("pixiv ID " + uid + "・可下載 R-18");
        if (account != null && account.avatar != null) {
            avatar.setImageTintList(null);
            avatar.setPadding(0, 0, 0, 0);
            avatar.setImageBitmap(account.avatar);
            headerBg.setImageBitmap(blur(account.avatar));
        } else {
            showDefaultAvatar();
        }
    }

    private void showDefaultAvatar() {
        int pad = Math.round(14 * a.getResources().getDisplayMetrics().density);
        avatar.setPadding(pad, pad, pad, pad);
        avatar.setImageResource(R.drawable.ic_person);
        avatar.setImageTintList(ColorStateList.valueOf(0xFF9E9E9E));
    }

    /** 先縮到很小再放大，做出柔和的模糊背景 */
    private static Bitmap blur(Bitmap src) {
        Bitmap tiny = Bitmap.createScaledBitmap(src, 12, 12, true);
        Bitmap mid = Bitmap.createScaledBitmap(tiny, 48, 48, true);
        Bitmap big = Bitmap.createScaledBitmap(mid, 240, 240, true);
        tiny.recycle();
        mid.recycle();
        return big;
    }

    private void confirmLogout() {
        new AlertDialog.Builder(a)
                .setTitle("登出 pixiv？")
                .setMessage("登出後就不能下載 R-18 作品，之後可以再登入。")
                .setNegativeButton("取消", null)
                .setPositiveButton("登出", (d, w) -> {
                    PixivSession.logout();
                    PixivAccount.clear(a);
                    account = null;
                    refresh();
                    Toast.makeText(a, "已登出", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void confirmClearHistory() {
        new AlertDialog.Builder(a)
                .setTitle("清除下載紀錄？")
                .setMessage("只會清掉 App 裡的紀錄，相簿裡的 GIF 不會被刪除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> {
                    HistoryStore.clear(a);
                    CloudBackup.requestSync(a);
                    Toast.makeText(a, "已清除下載紀錄", Toast.LENGTH_SHORT).show();
                })
                .show();
    }
}
