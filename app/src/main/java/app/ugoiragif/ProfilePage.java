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
        TextView version = a.findViewById(R.id.version_text);

        MainActivity.makeCircle(avatar);
        version.setText("v" + a.versionName());

        loginButton.setOnClickListener(v -> a.startActivity(new Intent(a, LoginActivity.class)));
        logoutRow.setOnClickListener(v -> confirmLogout());

        defaultHq.setChecked(a.prefs().getBoolean("hq", false));
        defaultHq.setOnCheckedChangeListener((v, checked) -> a.prefs().edit().putBoolean("hq", checked).apply());
        a.findViewById(R.id.row_default_hq).setOnClickListener(v -> defaultHq.toggle());

        a.findViewById(R.id.row_folder).setOnClickListener(v ->
                Toast.makeText(a, "GIF 會存在手機相簿的「Pictures/Pixiv」資料夾", Toast.LENGTH_SHORT).show());
        a.findViewById(R.id.row_clear_history).setOnClickListener(v -> confirmClearHistory());
        a.findViewById(R.id.row_version).setOnClickListener(v ->
                Toast.makeText(a, "動圖轉 GIF v" + a.versionName(), Toast.LENGTH_SHORT).show());
    }

    void refresh() {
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
                    Toast.makeText(a, "已清除下載紀錄", Toast.LENGTH_SHORT).show();
                })
                .show();
    }
}
