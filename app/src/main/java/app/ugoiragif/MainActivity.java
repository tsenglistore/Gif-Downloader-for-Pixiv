package app.ugoiragif;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

public class MainActivity extends Activity {

    private EditText urlInput;
    private Button pasteButton;
    private Button downloadButton;
    private Button shareButton;
    private CheckBox hqCheck;
    private ProgressBar progressBar;
    private TextView statusText;
    private ImageView preview;
    private static final int MENU_ACCOUNT = 1;
    private MenuItem accountItem;
    private PixivAccount account;
    private String loadingUid;

    private boolean working;
    private Uri lastUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        urlInput = findViewById(R.id.url_input);
        pasteButton = findViewById(R.id.paste_button);
        downloadButton = findViewById(R.id.download_button);
        shareButton = findViewById(R.id.share_button);
        hqCheck = findViewById(R.id.hq_check);
        progressBar = findViewById(R.id.progress);
        statusText = findViewById(R.id.status_text);
        preview = findViewById(R.id.preview);
        showVersionInTitle();

        SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);
        hqCheck.setChecked(prefs.getBoolean("hq", false));
        hqCheck.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean("hq", checked).apply());

        pasteButton.setOnClickListener(v -> pasteFromClipboard());
        downloadButton.setOnClickListener(v -> startDownload());
        shareButton.setOnClickListener(v -> shareLast());

        handleShareIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateLoginUi();
    }

    private void showVersionInTitle() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (getActionBar() != null) getActionBar().setSubtitle("v" + v);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------- 右上角帳號按鈕

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        accountItem = menu.add(Menu.NONE, MENU_ACCOUNT, Menu.NONE, "pixiv 帳號");
        accountItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        updateAccountIcon();
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_ACCOUNT) {
            onAccountClicked();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void onAccountClicked() {
        String uid = PixivSession.userId();
        if (uid == null) {
            startActivity(new Intent(this, LoginActivity.class));
            return;
        }
        String name = account != null && !account.name.isEmpty() ? account.name : "pixiv 使用者";
        new AlertDialog.Builder(this)
                .setTitle(name)
                .setMessage("已登入 pixiv（ID " + uid + "）\n可以下載 R-18 作品。")
                .setPositiveButton("關閉", null)
                .setNegativeButton("登出", (d, w) -> {
                    PixivSession.logout();
                    PixivAccount.clear(this);
                    account = null;
                    updateLoginUi();
                    showStatus("已登出 pixiv。", false);
                })
                .show();
    }

    private void updateAccountIcon() {
        if (accountItem == null) return;
        if (account != null && account.avatar != null) {
            BitmapDrawable d = new BitmapDrawable(getResources(), account.avatar);
            accountItem.setIcon(d);
            accountItem.setTitle(account.name.isEmpty() ? "pixiv 帳號" : account.name);
        } else {
            accountItem.setIcon(R.drawable.ic_account);
            accountItem.setTitle(PixivSession.isLoggedIn() ? "pixiv 帳號" : "登入 pixiv");
        }
    }

    private int avatarPx() {
        return Math.round(32 * getResources().getDisplayMetrics().density);
    }

    private void updateLoginUi() {
        String uid = PixivSession.userId();
        if (uid == null) {
            account = null;
            updateAccountIcon();
            return;
        }
        if (account == null || !uid.equals(account.userId)) {
            account = PixivAccount.loadCached(this, uid);
        }
        updateAccountIcon();
        // 沒有頭像或剛登入，就去 pixiv 抓一次
        if ((account == null || account.avatar == null) && !uid.equals(loadingUid)) {
            loadingUid = uid;
            String cookie = PixivSession.cookieHeader();
            int px = avatarPx();
            new Thread(() -> {
                try {
                    PixivAccount a = PixivAccount.fetch(getApplicationContext(), uid, cookie, px);
                    runOnUiThread(() -> {
                        loadingUid = null;
                        if (uid.equals(PixivSession.userId())) {
                            account = a;
                            updateAccountIcon();
                        }
                    });
                } catch (Throwable e) {
                    runOnUiThread(() -> loadingUid = null);
                }
            }, "pixiv-avatar").start();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** 從 pixiv App 按「分享」→ 選這個 App 時，會直接帶網址進來並開始下載 */
    private void handleShareIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return;
        urlInput.setText(text.trim());
        if (!working) startDownload();
    }

    private void pasteFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            showStatus("剪貼簿是空的。", false);
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            showStatus("剪貼簿是空的。", false);
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        urlInput.setText(text == null ? "" : text.toString().trim());
        if (PixivUrl.parseId(urlInput.getText().toString()) > 0) {
            showStatus("已貼上，按「下載 GIF」開始。", false);
        } else {
            showStatus("剪貼簿裡好像不是 pixiv 連結。", true);
        }
    }

    private void startDownload() {
        if (working) return;
        String text = urlInput.getText().toString();
        long id = PixivUrl.parseId(text);
        if (id <= 0) {
            showStatus("看不懂這個連結。請貼上像 https://www.pixiv.net/artworks/12345678 的網址。", true);
            return;
        }
        boolean hq = hqCheck.isChecked();
        String cookie = PixivSession.cookieHeader();
        setWorking(true);
        lastUri = null;
        shareButton.setVisibility(View.GONE);
        preview.setImageDrawable(null);
        preview.setVisibility(View.GONE);
        progressBar.setProgress(0);
        showStatus("作品 ID：" + id, false);

        new Thread(() -> {
            try {
                UgoiraDownloader.Result r = UgoiraDownloader.download(getApplicationContext(), id, hq, cookie,
                        (msg, percent) -> runOnUiThread(() -> {
                            statusText.setText(msg);
                            progressBar.setProgress(percent);
                        }));
                runOnUiThread(() -> onDone(r));
            } catch (UgoiraDownloader.UserFacingException e) {
                runOnUiThread(() -> onFailed(e.getMessage()));
            } catch (OutOfMemoryError e) {
                runOnUiThread(() -> onFailed("記憶體不足，這個動圖太大了。請取消勾選「高畫質」再試一次。"));
            } catch (java.net.UnknownHostException e) {
                runOnUiThread(() -> onFailed("連不上 pixiv，請檢查網路連線。"));
            } catch (Throwable e) {
                String msg = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : "：" + e.getMessage());
                runOnUiThread(() -> onFailed("發生錯誤：" + msg));
            }
        }, "ugoira-download").start();
    }

    private void onDone(UgoiraDownloader.Result r) {
        setWorking(false);
        progressBar.setProgress(100);
        lastUri = r.uri;
        showStatus("完成！已存到相簿「Pictures/Pixiv」\n" + r.fileName + "\n"
                + r.frameCount + " 格・" + UgoiraDownloader.formatSize(r.bytes), false);
        shareButton.setVisibility(View.VISIBLE);
        showPreview(r.uri);
    }

    private void onFailed(String message) {
        setWorking(false);
        progressBar.setProgress(0);
        showStatus(message, true);
    }

    private void showPreview(Uri uri) {
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(getContentResolver(), uri);
            Drawable d = ImageDecoder.decodeDrawable(src);
            preview.setImageDrawable(d);
            preview.setVisibility(View.VISIBLE);
            if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
        } catch (Throwable ignored) {
            // 預覽失敗不影響檔案本身
        }
    }

    private void shareLast() {
        if (lastUri == null) return;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("image/gif");
        send.putExtra(Intent.EXTRA_STREAM, lastUri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "分享 GIF"));
    }

    private void setWorking(boolean w) {
        working = w;
        downloadButton.setEnabled(!w);
        pasteButton.setEnabled(!w);
        hqCheck.setEnabled(!w);
        downloadButton.setText(w ? "處理中…" : "下載 GIF");
        if (w) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void showStatus(String msg, boolean isError) {
        statusText.setText(msg);
        statusText.setTextColor(isError ? 0xFFD32F2F : 0xFF444444);
    }
}
