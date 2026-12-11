package app.ugoiragif;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.RecyclerView;

/**
 * 「上下滑動」模式用：讓整條連續捲動的圖片清單可以兩指縮放、點兩下放大。
 * 放大後單指上下滑照常捲動清單、左右滑則平移畫面。
 */
final class ZoomLayout extends FrameLayout {

    private static final float MAX_SCALE = 4f;
    private static final float DOUBLE_TAP_SCALE = 2.5f;

    private final RecyclerView list;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private float scale = 1f;
    private float tx;
    private float lastX, lastY;
    private boolean pinching;
    private ValueAnimator anim;

    ZoomLayout(Context c, RecyclerView list) {
        super(c);
        this.list = list;
        list.setClipToPadding(false);
        addView(list, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                zoomTo(scale * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        tapDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (tapListener == null) return false;
                // 換算成清單本身的座標（清單被縮放／平移過）
                int h = getHeight();
                float lx = (e.getX() - tx) / scale;
                float ly = h / 2f + (e.getY() - h / 2f) / scale;
                tapListener.onTap(lx, ly);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                animateZoom(scale > 1.05f ? 1f : DOUBLE_TAP_SCALE, e.getX(), e.getY());
                return true;
            }
        });
    }

    float scale() { return scale; }

    /** 單點（確定不是點兩下）時，告訴外面點在清單的哪個位置 */
    interface TapListener { void onTap(float listX, float listY); }

    private TapListener tapListener;

    void setOnTapListener(TapListener l) { tapListener = l; }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        scaleDetector.onTouchEvent(ev);
        tapDetector.onTouchEvent(ev);
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            pinching = false;
            if (anim != null) anim.cancel();
            // 放大中：先不讓外層（左右換作品）搶走手勢
            if (scale > 1.01f) disallowParent(true);
        }
        if (ev.getPointerCount() > 1 || scaleDetector.isInProgress()) {
            disallowParent(true);
            if (!pinching) {
                pinching = true;
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel); // 兩指時停止清單捲動
                cancel.recycle();
            }
            lastX = ev.getX();
            lastY = ev.getY();
            return true;
        }
        if (pinching) {
            // 縮放完剩一指：這一輪手勢都不交給清單，避免畫面亂跳
            lastX = ev.getX();
            lastY = ev.getY();
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE && scale > 1f) {
            float dx = ev.getX() - lastX, dy = ev.getY() - lastY;
            float min = getWidth() - getWidth() * scale;
            // 已經拖到左右邊緣還往外拖：交給外層換作品
            boolean atEdge = (tx >= -1f && dx > 0) || (tx <= min + 1f && dx < 0);
            if (atEdge && Math.abs(dx) > Math.abs(dy)) {
                disallowParent(false);
            } else {
                tx += dx;
                clampAndApply();
            }
        }
        lastX = ev.getX();
        lastY = ev.getY();
        return super.dispatchTouchEvent(ev);
    }

    private void disallowParent(boolean disallow) {
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(disallow);
    }

    /** 以 (fx, fy) 為中心縮放到 s 倍 */
    private void zoomTo(float s, float fx, float fy) {
        s = Math.max(1f, Math.min(MAX_SCALE, s));
        int h = getHeight();
        if (h == 0) return;
        float half = h / 2f;
        // 縱向：清單以畫面中線為軸縮放，靠捲動清單讓手指下的內容不動
        float ly = half + (fy - half) / scale;
        float ly2 = half + (fy - half) / s;
        // 橫向：以左邊為軸，靠平移讓手指下的內容不動
        float cx = (fx - tx) / scale;
        scale = s;
        tx = fx - cx * s;
        int pad = Math.round(half * (1f - 1f / s)); // 放大後上下被裁掉的範圍，加成內距才捲得到清單頭尾
        if (list.getPaddingTop() != pad) list.setPadding(0, pad, 0, pad);
        list.setPivotX(0);
        list.setPivotY(half);
        list.setScaleX(s);
        list.setScaleY(s);
        clampAndApply();
        int dy = Math.round(ly - ly2);
        if (dy != 0) list.scrollBy(0, dy);
    }

    private void animateZoom(float target, float fx, float fy) {
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(scale, target);
        anim.setDuration(220);
        anim.addUpdateListener(va -> zoomTo((float) va.getAnimatedValue(), fx, fy));
        anim.start();
    }

    private void clampAndApply() {
        float min = getWidth() - getWidth() * scale;
        if (tx > 0) tx = 0;
        if (tx < min) tx = min;
        list.setTranslationX(tx);
    }

    void reset() {
        if (anim != null) anim.cancel();
        scale = 1f;
        tx = 0;
        list.setScaleX(1f);
        list.setScaleY(1f);
        list.setTranslationX(0);
        list.setPadding(0, 0, 0, 0);
    }
}
