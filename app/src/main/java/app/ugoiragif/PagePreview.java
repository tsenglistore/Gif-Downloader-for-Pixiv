package app.ugoiragif;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 單張預覽：在作品裡點某一張時打開。左右滑看同一個作品的其他張（到最後一張就停），
 * 每張可兩指縮放、點兩下放大，放大後會換成原圖解析度。✕ 或返回鍵回到作品。
 */
final class PagePreview {

    private static final ExecutorService decoder = Executors.newFixedThreadPool(2);

    private PagePreview() {}

    /** 觀賞畫面提供：某一張的 View（開啟／關閉動畫用）；reveal = 讓觀賞畫面捲到那一張 */
    interface PageFinder {
        android.widget.ImageView viewFor(int page);

        void reveal(int page);
    }

    static void open(MainActivity a, GalleryPage.Work w, int start, PageFinder finder) {
        if (ZoomDialog.busy(1)) return; // 預覽已經開著，不要再開一個
        int[] current = {start};
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        float dp = dm.density;
        int screenSize = Math.max(dm.widthPixels, dm.heightPixels);
        int n = w.uris.size();

        ZoomDialog dialog = new ZoomDialog(a);
        dialog.setSource(new ZoomDialog.Source() {
            @Override
            public android.widget.ImageView thumb() {
                return finder == null ? null : finder.viewFor(current[0]);
            }

            @Override
            public boolean topAligned() { return false; }
        });
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(0xFF000000);
        ViewPager2 pager = new ViewPager2(a);
        root.addView(pager, new FrameLayout.LayoutParams(-1, -1));

        TextView counter = new TextView(a);
        counter.setTextColor(0xFFFFFFFF);
        counter.setTextSize(14);
        counter.setBackgroundResource(R.drawable.bg_counter);
        int pad = Math.round(10 * dp);
        counter.setPadding(pad + pad / 2, pad / 3, pad + pad / 2, pad / 3);
        counter.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        root.addView(counter, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        ImageButton close = new ImageButton(a);
        close.setImageResource(R.drawable.ic_close);
        close.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
        close.setBackgroundResource(R.drawable.bg_round_dark);
        close.setContentDescription("關閉預覽");
        close.setOnClickListener(v -> dialog.dismiss());
        int btn = Math.round(44 * dp);
        root.addView(close, new FrameLayout.LayoutParams(btn, btn, Gravity.TOP | Gravity.END));

        int gap = Math.round(12 * dp);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets b = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                top = b.top;
                bottom = b.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            FrameLayout.LayoutParams p1 = (FrameLayout.LayoutParams) close.getLayoutParams();
            p1.topMargin = top + gap;
            p1.rightMargin = gap;
            close.setLayoutParams(p1);
            FrameLayout.LayoutParams p2 = (FrameLayout.LayoutParams) counter.getLayoutParams();
            p2.bottomMargin = bottom + gap + gap / 2;
            counter.setLayoutParams(p2);
            return insets;
        });

        List<ZoomImageView> views = new ArrayList<>();
        pager.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                FrameLayout page = new FrameLayout(a);
                page.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));
                ZoomImageView iv = new ZoomImageView(a);
                iv.setContentDescription("圖片，兩指縮放、點兩下放大");
                page.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                ProgressBar loading = new ProgressBar(a);
                loading.setIndeterminateTintList(ColorStateList.valueOf(a.getColor(R.color.accent)));
                int s = Math.round(40 * dp);
                page.addView(loading, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
                views.add(iv);
                return new RecyclerView.ViewHolder(page) { };
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
                FrameLayout page = (FrameLayout) h.itemView;
                ZoomImageView iv = (ZoomImageView) page.getChildAt(0);
                View loading = page.getChildAt(1);
                iv.setContent(null, null);
                iv.setTag(pos);
                loading.setVisibility(View.VISIBLE);
                Uri uri = Uri.parse(w.uris.get(pos));
                decoder.execute(() -> {
                    Bitmap bmp = decode(a, uri, screenSize, 0);
                    iv.post(() -> {
                        if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                        loading.setVisibility(View.GONE);
                        if (bmp == null) {
                            Toast.makeText(a, "第 " + (pos + 1) + " 張讀取失敗，可能已從相簿刪除", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // 放大時改載入原圖解析度
                        iv.setContent(new BitmapDrawable(a.getResources(), bmp), view -> {
                            loading.setVisibility(View.VISIBLE);
                            decoder.execute(() -> {
                                Bitmap hd = decode(a, uri, 6000, 16_000_000);
                                view.post(() -> {
                                    loading.setVisibility(View.GONE);
                                    if (hd != null && Integer.valueOf(pos).equals(view.getTag())) {
                                        view.setHighRes(new BitmapDrawable(a.getResources(), hd));
                                    }
                                });
                            });
                        });
                    });
                });
            }

            @Override
            public int getItemCount() { return n; }
        });
        pager.setOffscreenPageLimit(1);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                counter.setText((position + 1) + " / " + n);
                current[0] = position;
                if (finder != null) finder.reveal(position); // 關閉時縮回對應的那一張
                for (ZoomImageView z : views) {
                    if (!Integer.valueOf(position).equals(z.getTag())) z.resetZoom();
                }
            }
        });
        pager.setCurrentItem(start, false);
        counter.setText((start + 1) + " / " + n);

        dialog.open(root);
    }

    /** 長邊不超過 maxSide；maxPixels > 0 時總像素也不超過它 */
    private static Bitmap decode(MainActivity a, Uri uri, int maxSide, int maxPixels) {
        try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(a.getContentResolver(), uri),
                    (dec, info, src) -> {
                        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                        float s = 1f;
                        int longSide = Math.max(w, h);
                        if (longSide > maxSide) s = (float) maxSide / longSide;
                        if (maxPixels > 0 && (long) w * h * s * s > maxPixels) {
                            s = (float) Math.sqrt((double) maxPixels / ((double) w * h));
                        }
                        if (s < 1f) dec.setTargetSize(Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)));
                    });
        } catch (Exception e) {
            return null;
        }
    }
}
