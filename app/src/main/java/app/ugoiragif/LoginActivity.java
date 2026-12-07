package app.ugoiragif;

import android.app.Activity;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 用 pixiv 官方登入頁登入。App 不經手帳號密碼，
 * 只在登入完成後沿用 WebView 裡的 pixiv Cookie（PHPSESSID）。
 */
public class LoginActivity extends Activity {

    private static final String LOGIN_URL =
            "https://accounts.pixiv.net/login?return_to=https%3A%2F%2Fwww.pixiv.net%2F&lang=zh_tw";

    private WebView webView;
    private boolean finishedLogin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));

        // 跟主畫面一樣的藍色標題列，左邊是關閉鍵
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(getColor(R.color.top_bar));
        bar.setElevation(4 * d);
        ImageButton close = new ImageButton(this);
        close.setImageResource(R.drawable.ic_close);
        close.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        close.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), null, null));
        close.setContentDescription("關閉");
        close.setOnClickListener(v -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(Math.round(56 * d), Math.round(56 * d)));
        TextView title = new TextView(this);
        title.setText("登入 pixiv");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        bar.addView(title);
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(56 * d)));

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        webView = new WebView(this);
        cm.setAcceptThirdPartyCookies(webView, true);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        // 去掉 WebView 標記，避免部分登入流程把它當成不支援的瀏覽器
        s.setUserAgentString(s.getUserAgentString().replace("; wv", ""));
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                checkLoggedIn();
            }
        });
        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        SystemBars.apply(this, root, bar, 56, null, 0);
        webView.loadUrl(LOGIN_URL);
    }

    private void checkLoggedIn() {
        if (finishedLogin) return;
        if (PixivSession.isLoggedIn()) {
            finishedLogin = true;
            CookieManager.getInstance().flush();
            Toast.makeText(this, "登入成功", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
        }
        super.onDestroy();
    }
}
