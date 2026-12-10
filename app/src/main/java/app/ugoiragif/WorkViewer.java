package app.ugoiragif;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 鑑賞頁的全螢幕觀賞：
 * - 左右滑動：一次一張翻頁，每張可縮放
 * - 上下滑動：一張接一張連續捲動（像看條漫），整條可縮放
 * 右上 ✕ 關閉、左上 ♡ 收藏、切換按鈕記住選擇。
 */
final class WorkViewer {

    private static final ExecutorService decoder = Executors.newFixedThreadPool(2);

    private final MainActivity a;
    private final GalleryPage.Work work;
    private final Runnable onClose;
    private final Dialog dialog;
    private final FrameLayout root;
    private final FrameLayout content;
    private final TextView counter;
    private final TextView modeButton;
    private final ImageButton favButton;
    private final float dp;
    private final int screenW, screenH;
    private int current;
    /** 從 ⋮ 選單移除紀錄或刪除檔案後關閉 */
    private boolean removedOrDeleted;
    private List<int[]> sizes;      // 每張的寬高（上下滑動模式先算好高度，捲動時不跳動）

    static void open(MainActivity a, GalleryPage.Work w, int start, Runnable onClose) {
        new WorkViewer(a, w, start, onClose).show();
    }

    private WorkViewer(MainActivity a, GalleryPage.Work w, int start, Runnable onClose) {
        this.a = a;
        this.work = w;
        this.onClose = onClose;
        this.current = start;
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        dp = dm.density;
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        dialog = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        root = new FrameLayout(a);
        root.setBackgroundColor(0xFF000000);
        content = new FrameLayout(a);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));

        counter = new TextView(a);
        counter.setTextColor(0xFFFFFFFF);
        counter.setTextSize(14);
        counter.setBackgroundResource(R.drawable.bg_counter);
        int pad = px(10);
        counter.setPadding(pad + pad / 2, pad / 3, pad + pad / 2, pad / 3);
        root.addView(counter, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        // 左上：收藏＋切換滑動方向
        LinearLayout tools = new LinearLayout(a);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        favButton = roundButton(R.drawable.ic_heart_outline, "加入我的最愛");
        favButton.setOnClickListener(v -> {
            boolean fav = FavoritesStore.toggle(a, work.id);
            updateFav();
            Toast.makeText(a, fav ? "已加入我的最愛" : "已從我的最愛移除", Toast.LENGTH_SHORT).show();
        });
        tools.addView(favButton, new LinearLayout.LayoutParams(px(44), px(44)));
        modeButton = new TextView(a);
        modeButton.setTextColor(0xFFFFFFFF);
        modeButton.setTextSize(13);
        modeButton.setGravity(Gravity.CENTER_VERTICAL);
        modeButton.setBackgroundResource(R.drawable.bg_counter);
        modeButton.setPadding(px(12), 0, px(14), 0);
        modeButton.setCompoundDrawablePadding(px(6));
        modeButton.setCompoundDrawableTintList(ColorStateList.valueOf(0xFFFFFFFF));
        modeButton.setOnClickListener(v -> {
            boolean vertical = !isVertical();
            a.prefs().edit().putBoolean("viewer_vertical", vertical).apply();
            Toast.makeText(a, vertical ? "已切換為上下滑動" : "已切換為左右滑動", Toast.LENGTH_SHORT).show();
            buildContent();
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, px(40));
        mlp.leftMargin = px(10);
        tools.addView(modeButton, mlp);
        root.addView(tools, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));

        // 右上：⋮ 選單＋關閉
        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.HORIZONTAL);
        ImageButton more = roundButton(R.drawable.ic_more, "更多");
        more.setOnClickListener(v -> GalleryPage.showMenu(a, v, work, false, () -> {
            removedOrDeleted = true;
            dialog.dismiss();
        }));
        right.addView(more, new LinearLayout.LayoutParams(px(44), px(44)));
        ImageButton close = roundButton(R.drawable.ic_close, "關閉");
        close.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(px(44), px(44));
        clp.leftMargin = px(10);
        right.addView(close, clp);
        root.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));

        // 全螢幕會畫到狀態列與導覽列下面：按鈕往下、頁碼往上避開
        int gap = px(12);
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
            FrameLayout.LayoutParams p1 = (FrameLayout.LayoutParams) right.getLayoutParams();
            p1.topMargin = top + gap;
            p1.rightMargin = gap;
            right.setLayoutParams(p1);
            FrameLayout.LayoutParams p2 = (FrameLayout.LayoutParams) tools.getLayoutParams();
            p2.topMargin = top + gap;
            p2.leftMargin = gap;
            tools.setLayoutParams(p2);
            FrameLayout.LayoutParams p3 = (FrameLayout.LayoutParams) counter.getLayoutParams();
            p3.bottomMargin = bottom + gap + gap / 2;
            counter.setLayoutParams(p3);
            return insets;
        });
    }

    private void show() {
        updateFav();
        dialog.setContentView(root);
        dialog.setCancelable(true); // 返回鍵關閉
        dialog.setOnDismissListener(d -> { if (onClose != null) onClose.run(); });
        dialog.show();
        if (work.isGif()) {
            modeButton.setVisibility(View.GONE);
            counter.setVisibility(View.GONE);
            showGif();
            return;
        }
        if (work.pageCount() < 2) modeButton.setVisibility(View.GONE);
        // 先取得每張的尺寸（從相簿資料庫讀，很快）
        decoder.execute(() -> {
            List<int[]> s = new ArrayList<>();
            for (int i = 0; i < work.pageCount(); i++) s.add(querySize(Uri.parse(work.uris.get(i))));
            root.post(() -> {
                sizes = s;
                buildContent();
            });
        });
    }

    private boolean isVertical() {
        return a.prefs().getBoolean("viewer_vertical", false);
    }

    private void updateFav() {
        boolean fav = FavoritesStore.isFavorite(a, work.id);
        favButton.setImageResource(fav ? R.drawable.ic_heart : R.drawable.ic_heart_outline);
        favButton.setImageTintList(ColorStateList.valueOf(fav ? 0xFFFF4060 : 0xFFFFFFFF));
        favButton.setContentDescription(fav ? "從我的最愛移除" : "加入我的最愛");
    }

    private void updateCounter() {
        int n = work.pageCount();
        counter.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        counter.setText((current + 1) + " / " + n);
    }

    private void buildContent() {
        content.removeAllViews();
        boolean vertical = isVertical();
        modeButton.setText(vertical ? "上下滑動" : "左右滑動");
        modeButton.setCompoundDrawablesRelativeWithIntrinsicBounds(
                vertical ? R.drawable.ic_swap_vert : R.drawable.ic_swap_horiz, 0, 0, 0);
        updateCounter();
        if (vertical) buildVertical();
        else buildHorizontal();
    }

    // ------------------------------------------------------------------ 動圖

    private void showGif() {
        Drawable d;
        try {
            d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(a.getContentResolver(), Uri.parse(work.gifUri)));
        } catch (Exception e) {
            Toast.makeText(a, "讀取失敗，檔案可能已從相簿刪除", Toast.LENGTH_LONG).show();
            dialog.dismiss();
            return;
        }
        ZoomImageView iv = new ZoomImageView(a);
        iv.setContentDescription("GIF，兩指縮放、點兩下放大");
        content.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        iv.setContent(d, null);
        if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
    }

    // ------------------------------------------------------------------ 左右滑動：一次一張

    private void buildHorizontal() {
        ViewPager2 pager = new ViewPager2(a);
        content.addView(pager, new FrameLayout.LayoutParams(-1, -1));
        int n = work.pageCount();
        int screenSize = Math.max(screenW, screenH);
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
                page.addView(spinner(), new FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER));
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
                Uri uri = Uri.parse(work.uris.get(pos));
                decoder.execute(() -> {
                    Bitmap bmp = decode(uri, screenSize, 0);
                    iv.post(() -> {
                        if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                        loading.setVisibility(View.GONE);
                        if (bmp == null) {
                            Toast.makeText(a, "第 " + (pos + 1) + " 張讀取失敗，可能已從相簿刪除", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // 放大時改載入清晰版
                        iv.setContent(new BitmapDrawable(a.getResources(), bmp), view -> {
                            loading.setVisibility(View.VISIBLE);
                            decoder.execute(() -> {
                                Bitmap hd = decode(uri, 6000, 16_000_000);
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
                current = position;
                updateCounter();
                for (ZoomImageView z : views) {
                    if (!Integer.valueOf(position).equals(z.getTag())) z.resetZoom();
                }
            }
        });
        pager.setCurrentItem(current, false);
    }

    // ------------------------------------------------------------------ 上下滑動：連續捲動

    private void buildVertical() {
        RecyclerView list = new RecyclerView(a);
        LinearLayoutManager lm = new LinearLayoutManager(a);
        list.setLayoutManager(lm);
        list.setItemViewCacheSize(2);
        ZoomLayout zoom = new ZoomLayout(a, list);
        content.addView(zoom, new FrameLayout.LayoutParams(-1, -1));
        int n = work.pageCount();
        // 解碼寬度：螢幕寬的 2 倍（放大後仍清楚），像素數也設上限避免記憶體不足
        int decodeW = screenW * 2;
        list.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                FrameLayout page = new FrameLayout(a);
                page.setLayoutParams(new RecyclerView.LayoutParams(-1, screenW));
                ImageView iv = new ImageView(a);
                iv.setScaleType(ImageView.ScaleType.FIT_XY);
                iv.setContentDescription("圖片");
                page.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                page.addView(spinner(), new FrameLayout.LayoutParams(px(36), px(36), Gravity.CENTER));
                return new RecyclerView.ViewHolder(page) { };
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
                FrameLayout page = (FrameLayout) h.itemView;
                int[] s = sizes.get(pos);
                int height = s[0] > 0 && s[1] > 0 ? Math.round((float) screenW * s[1] / s[0]) : screenW * 4 / 3;
                ViewGroup.LayoutParams lp = page.getLayoutParams();
                if (lp.height != height) {
                    lp.height = height;
                    page.setLayoutParams(lp);
                }
                ImageView iv = (ImageView) page.getChildAt(0);
                View loading = page.getChildAt(1);
                iv.setImageDrawable(null);
                iv.setTag(pos);
                loading.setVisibility(View.VISIBLE);
                Uri uri = Uri.parse(work.uris.get(pos));
                decoder.execute(() -> {
                    if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                    Bitmap bmp = decodeWidth(uri, decodeW, 10_000_000);
                    iv.post(() -> {
                        if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                        loading.setVisibility(View.GONE);
                        if (bmp == null) {
                            Toast.makeText(a, "第 " + (pos + 1) + " 張讀取失敗，可能已從相簿刪除", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // 尺寸一開始讀不到時，用實際圖片修正高度
                        if (s[0] <= 0 || s[1] <= 0) {
                            ViewGroup.LayoutParams p = page.getLayoutParams();
                            p.height = Math.round((float) screenW * bmp.getHeight() / bmp.getWidth());
                            page.setLayoutParams(p);
                        }
                        iv.setImageBitmap(bmp);
                    });
                });
            }

            @Override
            public void onViewRecycled(@NonNull RecyclerView.ViewHolder h) {
                ImageView iv = (ImageView) ((FrameLayout) h.itemView).getChildAt(0);
                iv.setTag(null);
                iv.setImageDrawable(null); // 釋放記憶體
            }

            @Override
            public int getItemCount() { return n; }
        });
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                // 畫面中間那一張算目前頁碼
                View mid = rv.findChildViewUnder(rv.getWidth() / 2f, rv.getHeight() / 2f);
                int p = mid == null ? RecyclerView.NO_POSITION : rv.getChildAdapterPosition(mid);
                if (p != RecyclerView.NO_POSITION && p != current) {
                    current = p;
                    updateCounter();
                }
            }
        });
        lm.scrollToPositionWithOffset(current, 0);
    }

    // ------------------------------------------------------------------ 小工具

    private ImageButton roundButton(int icon, String desc) {
        ImageButton b = new ImageButton(a);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
        b.setBackgroundResource(R.drawable.bg_round_dark);
        b.setContentDescription(desc);
        return b;
    }

    private ProgressBar spinner() {
        ProgressBar p = new ProgressBar(a);
        p.setIndeterminateTintList(ColorStateList.valueOf(a.getColor(R.color.accent)));
        return p;
    }

    private int px(int v) { return Math.round(v * dp); }

    private int[] querySize(Uri uri) {
        try (Cursor c = a.getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                        MediaStore.MediaColumns.ORIENTATION}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int w = c.getInt(0), h = c.getInt(1), o = c.getInt(2);
                return (o == 90 || o == 270) ? new int[]{h, w} : new int[]{w, h};
            }
        } catch (Exception ignored) {
        }
        return new int[]{0, 0};
    }

    /** 長邊不超過 maxSide；maxPixels > 0 時總像素也不超過它 */
    private Bitmap decode(Uri uri, int maxSide, int maxPixels) {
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

    /** 寬度不超過 maxW、總像素不超過 maxPixels（長條漫畫也不會吃光記憶體） */
    private Bitmap decodeWidth(Uri uri, int maxW, int maxPixels) {
        try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(a.getContentResolver(), uri),
                    (dec, info, src) -> {
                        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                        float s = w > maxW ? (float) maxW / w : 1f;
                        if ((long) w * h * s * s > maxPixels) s = (float) Math.sqrt((double) maxPixels / ((double) w * h));
                        if (s < 1f) dec.setTargetSize(Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)));
                    });
        } catch (Exception e) {
            return null;
        }
    }
}
