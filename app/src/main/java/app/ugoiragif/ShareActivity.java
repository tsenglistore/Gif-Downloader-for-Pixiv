package app.ugoiragif;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * 從 pixiv 按「分享」時的中繼畫面（看不到）。
 * 直接把連結交給 App 自己的主畫面，避免在 pixiv 的分頁裡另外開一個新的 App 畫面。
 */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        Intent i = new Intent(this, MainActivity.class);
        if (in != null) {
            i.setAction(in.getAction());
            i.setType(in.getType());
            String text = in.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null) i.putExtra(Intent.EXTRA_TEXT, text);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
        overridePendingTransition(0, 0);
    }
}
