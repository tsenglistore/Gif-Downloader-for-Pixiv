package app.ugoiragif;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;

/**
 * Android 15 起 App 會畫到狀態列與手機底部導覽列下面（edge-to-edge）。
 * 這裡把頂部標題列往下推、底部導覽列往上墊高，避免跟系統列重疊。
 */
final class SystemBars {

    private SystemBars() {}

    /**
     * @param root      整個畫面的根 View
     * @param topBar    頂部標題列（高度會加上狀態列高度）
     * @param topHeightDp 標題列原本的高度
     * @param bottomBar 底部導覽列（可為 null；高度會加上系統導覽列高度，鍵盤打開時隱藏）
     * @param bottomHeightDp 底部導覽列原本的高度
     */
    static void apply(Activity activity, View root, View topBar, int topHeightDp,
                      View bottomBar, int bottomHeightDp) {
        float density = activity.getResources().getDisplayMetrics().density;
        int topH = Math.round(topHeightDp * density);
        int bottomH = Math.round(bottomHeightDp * density);

        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
        }
        activity.getWindow().setNavigationBarContrastEnforced(false);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, bottom, ime;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = bars.left;
                top = bars.top;
                right = bars.right;
                bottom = bars.bottom;
                ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
                ime = 0;
            }
            boolean keyboardOpen = ime > bottom;

            // 左右（橫向時的瀏海／導覽列）與鍵盤高度
            v.setPadding(left, 0, right, keyboardOpen ? ime : (bottomBar == null ? bottom : 0));

            setHeight(topBar, topH + top);
            topBar.setPadding(topBar.getPaddingLeft(), top, topBar.getPaddingRight(), 0);

            if (bottomBar != null) {
                bottomBar.setVisibility(keyboardOpen ? View.GONE : View.VISIBLE);
                setHeight(bottomBar, bottomH + bottom);
                bottomBar.setPadding(0, 0, 0, bottom);
            }
            return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : insets.consumeSystemWindowInsets();
        });
        root.requestApplyInsets();
    }

    private static void setHeight(View v, int h) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp.height != h) {
            lp.height = h;
            v.setLayoutParams(lp);
        }
    }
}
