package app.ugoiragif;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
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
        setTitle("登入 pixiv");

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
        setContentView(webView);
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
