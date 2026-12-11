package app.ugoiragif;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 全螢幕觀賞用的視窗：打開時圖片從點的縮圖位置放大展開，關閉時縮回目前對應的縮圖。
 * 找不到縮圖（例如已經滑到別張、縮圖還沒載入）時改成淡入淡出＋輕微縮放。
 */
final class ZoomDialog extends Dialog {

    /** 提供「目前這張」對應的縮圖 View；找不到就回傳 null */
    interface Source {
        ImageView thumb();

        /** true = 內容貼齊上方、寬度填滿（上下連續捲動）；false = 置中完整顯示 */
        boolean topAligned();
    }

    private static final long OPEN_MS = 300, CLOSE_MS = 260, FADE_MS = 140;

    private final ColorDrawable background = new ColorDrawable(0xFF000000);
    private FrameLayout root;
    private Source source;
    private boolean closing, closed;
    private ValueAnimator running;

    /** 目前開著的全螢幕視窗數量；連點時用來避免重複開啟 */
    private static int openCount;

    /** 已經開著 level 個以上（例如：鑑賞頁要 0 個才開，單張預覽要剛好 1 個） */
    static boolean busy(int level) {
        return openCount > level;
    }

    ZoomDialog(Activity a) {
        super(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
    }

    void setSource(Source s) {
        source = s;
    }

    /** 顯示並播放展開動畫 */
    void open(FrameLayout content) {
        openCount++;
        root = content;
        root.setBackground(background);
        setContentView(root);
        Window w = getWindow();
        if (w != null) {
            w.setWindowAnimations(0); // 用自己的動畫，不要系統預設的
            w.setFormat(PixelFormat.TRANSLUCENT);
            w.setBackgroundDrawable(new ColorDrawable(0));
        }
        setCancelable(true); // 返回鍵關閉（會走 dismiss 的縮回動畫）
        background.setAlpha(0);
        setChildrenAlpha(0f);
        show();
        root.post(this::animateIn);
    }

    @Override
    public void dismiss() {
        if (closed || root == null) {
            if (!closed && root != null) openCount = Math.max(0, openCount - 1);
            super.dismiss();
            return;
        }
        if (closing) return;
        closing = true;
        if (running != null) running.cancel();
        animateOut(() -> {
            closed = true;
            openCount = Math.max(0, openCount - 1);
            super.dismiss();
        });
    }

    // ------------------------------------------------------------------ 動畫

    private void animateIn() {
        ImageView thumb = source == null ? null : source.thumb();
        Drawable d = copyOf(thumb);
        RectF from = thumb == null ? null : rectOnScreen(thumb);
        if (d == null || from == null) {
            fadeIn();
            return;
        }
        RectF to = targetRect(d);
        offsetToRoot(from);
        Overlay overlay = addOverlay(d, from);
        running = animateRect(overlay, from, to, OPEN_MS, f -> background.setAlpha(Math.round(255 * f)), () -> {
            background.setAlpha(255);
            // 內容淡入後移除浮動的縮圖
            for (int i = 0; i < root.getChildCount(); i++) {
                View c = root.getChildAt(i);
                if (c != overlay) c.animate().alpha(1f).setDuration(FADE_MS).start();
            }
            overlay.animate().alpha(0f).setStartDelay(FADE_MS).setDuration(FADE_MS)
                    .withEndAction(() -> root.removeView(overlay)).start();
        });
    }

    private void animateOut(Runnable end) {
        ImageView thumb = source == null ? null : source.thumb();
        Drawable d = copyOf(thumb);
        RectF to = thumb == null ? null : rectOnScreen(thumb);
        if (d == null || to == null) {
            fadeOut(end);
            return;
        }
        offsetToRoot(to);
        RectF from = targetRect(d);
        setChildrenAlpha(0f);
        Overlay overlay = addOverlay(d, from);
        int startAlpha = background.getAlpha();
        running = animateRect(overlay, from, to, CLOSE_MS,
                f -> background.setAlpha(Math.round(startAlpha * (1f - f))), end);
    }

    private void fadeIn() {
        background.setAlpha(255);
        root.setAlpha(0f);
        root.setScaleX(0.94f);
        root.setScaleY(0.94f);
        setChildrenAlpha(1f);
        root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    private void fadeOut(Runnable end) {
        root.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(180)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(end).start();
    }

    interface Progress { void on(float f); }

    private ValueAnimator animateRect(Overlay v, RectF from, RectF to, long ms, Progress p, Runnable end) {
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(ms);
        va.setInterpolator(new DecelerateInterpolator(2f));
        va.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            v.set(lerp(from.left, to.left, f), lerp(from.top, to.top, f),
                    lerp(from.right, to.right, f), lerp(from.bottom, to.bottom, f));
            p.on(f);
        });
        va.addListener(new AnimatorListenerAdapter() {
            boolean canceled;

            @Override
            public void onAnimationCancel(Animator animation) { canceled = true; }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!canceled) end.run();
            }
        });
        va.start();
        return va;
    }

    private Overlay addOverlay(Drawable d, RectF r) {
        Overlay v = new Overlay(getContext(), d);
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        v.set(r.left, r.top, r.right, r.bottom);
        return v;
    }

    /**
     * 動畫中的圖：整個畫面大小、只重畫不重新排版（避免全螢幕裡的大圖跟著重排而卡頓），
     * 圖片以「裁切填滿」畫在目前的框裡，從方形縮圖平順變成完整比例。
     */
    private static final class Overlay extends View {
        private final Drawable d;
        private final RectF r = new RectF();

        Overlay(android.content.Context c, Drawable d) {
            super(c);
            this.d = d;
            if (d instanceof BitmapDrawable) ((BitmapDrawable) d).setFilterBitmap(true);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            setLayerType(View.LAYER_TYPE_NONE, null);
        }

        void set(float l, float t, float rr, float b) {
            r.set(l, t, rr, b);
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
            if (iw <= 0 || ih <= 0 || r.width() <= 0 || r.height() <= 0) return;
            float s = Math.max(r.width() / iw, r.height() / ih);
            float dw = iw * s, dh = ih * s, cx = r.centerX(), cy = r.centerY();
            c.save();
            c.clipRect(r);
            d.setBounds(Math.round(cx - dw / 2f), Math.round(cy - dh / 2f),
                    Math.round(cx + dw / 2f), Math.round(cy + dh / 2f));
            d.draw(c);
            c.restore();
        }
    }

    private void setChildrenAlpha(float a) {
        for (int i = 0; i < root.getChildCount(); i++) root.getChildAt(i).setAlpha(a);
    }

    /** 圖片在全螢幕時的位置：置中完整顯示，或貼齊上方、寬度填滿 */
    private RectF targetRect(Drawable d) {
        float w = root.getWidth(), h = root.getHeight();
        float iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) return new RectF(0, 0, w, h);
        if (source != null && source.topAligned()) {
            float ch = w * ih / iw;
            return new RectF(0, 0, w, ch);
        }
        float s = Math.min(w / iw, h / ih);
        float cw = iw * s, ch = ih * s;
        return new RectF((w - cw) / 2f, (h - ch) / 2f, (w + cw) / 2f, (h + ch) / 2f);
    }

    private static float lerp(float a, float b, float f) {
        return a + (b - a) * f;
    }

    /** 複製一份縮圖的圖（同一個 Drawable 不能同時放在兩個 View 上） */
    private Drawable copyOf(ImageView thumb) {
        if (thumb == null || !thumb.isAttachedToWindow() || !thumb.isShown()) return null;
        Drawable d = thumb.getDrawable();
        if (d == null || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) return null;
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            return b == null || b.isRecycled() ? null : new BitmapDrawable(getContext().getResources(), b);
        }
        Drawable.ConstantState cs = d.getConstantState();
        return cs == null ? null : cs.newDrawable(getContext().getResources()).mutate();
    }

    /**
     * 圖片在 ImageView 裡實際畫出來的範圍：「完整顯示」的縮圖會留邊，要縮回圖本身而不是整個框，
     * 動畫結束時才不會從滿版突然跳成留邊的樣子；「裁切填滿」的就是整個框。
     */
    private static RectF drawnRect(ImageView v) {
        RectF box = new RectF(0, 0, v.getWidth(), v.getHeight());
        Drawable d = v.getDrawable();
        if (d == null || v.getScaleType() == ImageView.ScaleType.FIT_XY) return box;
        RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        v.getImageMatrix().mapRect(r);
        r.offset(v.getPaddingLeft(), v.getPaddingTop());
        return r.intersect(box) ? r : box;
    }

    /** 圖片在螢幕上的位置（考慮父層的縮放、平移） */
    private static RectF rectOnScreen(ImageView v) {
        if (v.getWidth() == 0 || v.getHeight() == 0) return null;
        RectF dr = drawnRect(v);
        float[] pts = {dr.left, dr.top, dr.right, dr.bottom};
        View cur = v;
        while (true) {
            cur.getMatrix().mapPoints(pts);
            ViewParent p = cur.getParent();
            float ox = cur.getLeft(), oy = cur.getTop();
            if (p instanceof View) {
                View pv = (View) p;
                ox -= pv.getScrollX();
                oy -= pv.getScrollY();
                for (int i = 0; i < 4; i += 2) {
                    pts[i] += ox;
                    pts[i + 1] += oy;
                }
                cur = pv;
            } else {
                for (int i = 0; i < 4; i += 2) {
                    pts[i] += ox;
                    pts[i + 1] += oy;
                }
                break;
            }
        }
        int[] win = new int[2];
        cur.getLocationOnScreen(win); // 最外層（視窗）在螢幕上的位置
        RectF r = new RectF(Math.min(pts[0], pts[2]), Math.min(pts[1], pts[3]),
                Math.max(pts[0], pts[2]), Math.max(pts[1], pts[3]));
        r.offset(win[0] - cur.getLeft(), win[1] - cur.getTop());
        return r;
    }

    private void offsetToRoot(RectF r) {
        int[] loc = new int[2];
        root.getLocationOnScreen(loc);
        r.offset(-loc[0], -loc[1]);
    }
}
