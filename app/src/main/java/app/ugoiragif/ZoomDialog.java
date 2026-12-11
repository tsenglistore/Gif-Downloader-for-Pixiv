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

    ZoomDialog(Activity a) {
        super(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
    }

    void setSource(Source s) {
        source = s;
    }

    /** 顯示並播放展開動畫 */
    void open(FrameLayout content) {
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
            super.dismiss();
            return;
        }
        if (closing) return;
        closing = true;
        if (running != null) running.cancel();
        animateOut(() -> {
            closed = true;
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
        ImageView overlay = addOverlay(d, from);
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
        ImageView overlay = addOverlay(d, from);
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

    private ValueAnimator animateRect(ImageView v, RectF from, RectF to, long ms, Progress p, Runnable end) {
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(ms);
        va.setInterpolator(new DecelerateInterpolator(2f));
        va.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            place(v, lerp(from.left, to.left, f), lerp(from.top, to.top, f),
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

    private ImageView addOverlay(Drawable d, RectF r) {
        ImageView v = new ImageView(getContext());
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setImageDrawable(d);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(v, new FrameLayout.LayoutParams(1, 1));
        place(v, r.left, r.top, r.right, r.bottom);
        return v;
    }

    private static void place(View v, float l, float t, float r, float b) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        lp.width = Math.max(1, Math.round(r - l));
        lp.height = Math.max(1, Math.round(b - t));
        v.setLayoutParams(lp);
        v.setTranslationX(l);
        v.setTranslationY(t);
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

    /** View 在螢幕上的位置（考慮父層的縮放、平移） */
    private static RectF rectOnScreen(View v) {
        if (v.getWidth() == 0 || v.getHeight() == 0) return null;
        float[] pts = {0, 0, v.getWidth(), v.getHeight()};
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
