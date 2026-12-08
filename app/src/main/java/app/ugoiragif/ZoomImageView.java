package app.ugoiragif;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewParent;
import android.widget.ImageView;

/**
 * 可以縮放的圖片：兩指捏合縮放、放大後單指拖曳、點兩下放大／還原。
 * 放在 ViewPager2 裡時，放大狀態下左右拖曳會移動圖片，拖到邊緣才換頁。
 * GIF（AnimatedImageDrawable）也適用，放大時繼續播放。
 */
final class ZoomImageView extends ImageView {

    /** 放大到一定程度時呼叫一次，用來載入更清楚的版本 */
    interface HighResLoader {
        void load(ZoomImageView view);
    }

    private static final float MAX_ZOOM = 6f;        // 最多放大到「剛好塞滿畫面」的 6 倍
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private float fitScale = 1f;
    private ValueAnimator animator;

    private Drawable lowRes;
    private boolean hasHighRes;
    private boolean highResRequested;
    private HighResLoader highResLoader;

    ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                cancelAnimation();
                float cur = currentScale();
                float target = clamp(cur * d.getScaleFactor(), fitScale * 0.85f, fitScale * MAX_ZOOM);
                float f = target / cur;
                matrix.postScale(f, f, d.getFocusX(), d.getFocusY());
                clampTranslation();
                setImageMatrix(matrix);
                maybeLoadHighRes();
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector d) {
                if (currentScale() < fitScale) animateToFit();
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (isZoomed()) animateToFit();
                else animateZoomTo(fitScale * DOUBLE_TAP_ZOOM, e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (!isZoomed()) return false;
                RectF r = displayRect();
                // 已經拖到左右邊緣還往外拖：交給外面的 ViewPager2 換頁
                boolean atLeft = r != null && r.left >= -1f && dx < 0;
                boolean atRight = r != null && r.right <= getWidth() + 1f && dx > 0;
                if ((atLeft || atRight) && Math.abs(dx) > Math.abs(dy)) {
                    disallowParent(false);
                    return false;
                }
                matrix.postTranslate(-dx, -dy);
                clampTranslation();
                setImageMatrix(matrix);
                return true;
            }
        });
    }

    // ------------------------------------------------------------------ 內容

    /** 設定要顯示的圖（先用一般畫質），並還原成剛好塞滿畫面 */
    void setContent(Drawable d, HighResLoader loader) {
        cancelAnimation();
        lowRes = d;
        hasHighRes = false;
        highResRequested = false;
        highResLoader = loader;
        super.setImageDrawable(d);
        fit();
    }

    /** 換成清晰版，畫面上看到的位置與大小保持不變 */
    void setHighRes(Drawable hd) {
        Drawable old = getDrawable();
        if (old == null || hd == null || old.getIntrinsicWidth() <= 0 || hd.getIntrinsicWidth() <= 0) return;
        float ratio = (float) old.getIntrinsicWidth() / hd.getIntrinsicWidth();
        super.setImageDrawable(hd);
        matrix.preScale(ratio, ratio);
        fitScale *= ratio;
        hasHighRes = true;
        setImageMatrix(matrix);
    }

    /** 還原：塞滿畫面，並把清晰版換回一般畫質（省記憶體） */
    void resetZoom() {
        cancelAnimation();
        if (hasHighRes && lowRes != null) {
            super.setImageDrawable(lowRes);
            hasHighRes = false;
            highResRequested = false;
        }
        fit();
    }

    boolean isZoomed() {
        return currentScale() > fitScale * 1.02f;
    }

    // ------------------------------------------------------------------ 觸控

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getPointerCount() > 1 || isZoomed()) disallowParent(true);
        scaleDetector.onTouchEvent(ev);
        if (!scaleDetector.isInProgress()) gestureDetector.onTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            disallowParent(false);
        }
        return true;
    }

    private void disallowParent(boolean disallow) {
        ViewParent p = getParent();
        if (p != null) p.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimation();
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------------ 矩陣計算

    private void fit() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        if (d == null || vw == 0 || vh == 0 || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) return;
        matrix.set(fitMatrix());
        fitScale = currentScale();
        setImageMatrix(matrix);
    }

    private Matrix fitMatrix() {
        Drawable d = getDrawable();
        Matrix m = new Matrix();
        if (d == null) return m;
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        float vw = getWidth(), vh = getHeight();
        float s = Math.min(vw / dw, vh / dh);
        m.setScale(s, s);
        m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f);
        return m;
    }

    private float currentScale() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private RectF displayRect() {
        Drawable d = getDrawable();
        if (d == null) return null;
        RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        matrix.mapRect(r);
        return r;
    }

    /** 不讓圖片被拖出畫面；比畫面小時置中 */
    private void clampTranslation() {
        RectF r = displayRect();
        if (r == null) return;
        float vw = getWidth(), vh = getHeight();
        float dx = 0, dy = 0;
        if (r.width() <= vw) dx = (vw - r.width()) / 2f - r.left;
        else if (r.left > 0) dx = -r.left;
        else if (r.right < vw) dx = vw - r.right;
        if (r.height() <= vh) dy = (vh - r.height()) / 2f - r.top;
        else if (r.top > 0) dy = -r.top;
        else if (r.bottom < vh) dy = vh - r.bottom;
        matrix.postTranslate(dx, dy);
    }

    private void maybeLoadHighRes() {
        if (!highResRequested && !hasHighRes && highResLoader != null && currentScale() > fitScale * 1.3f) {
            highResRequested = true;
            highResLoader.load(this);
        }
    }

    // ------------------------------------------------------------------ 動畫

    private void animateZoomTo(float targetScale, float fx, float fy) {
        cancelAnimation();
        float start = currentScale();
        animator = ValueAnimator.ofFloat(start, targetScale);
        animator.setDuration(220);
        animator.addUpdateListener(a -> {
            float s = (float) a.getAnimatedValue();
            float f = s / currentScale();
            matrix.postScale(f, f, fx, fy);
            clampTranslation();
            setImageMatrix(matrix);
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                maybeLoadHighRes();
            }
        });
        animator.start();
    }

    private void animateToFit() {
        cancelAnimation();
        float[] from = new float[9];
        float[] to = new float[9];
        matrix.getValues(from);
        fitMatrix().getValues(to);
        float[] cur = new float[9];
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(220);
        animator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            for (int i = 0; i < 9; i++) cur[i] = from[i] + (to[i] - from[i]) * t;
            matrix.setValues(cur);
            setImageMatrix(matrix);
        });
        animator.start();
    }

    private void cancelAnimation() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    private static float clamp(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }
}
