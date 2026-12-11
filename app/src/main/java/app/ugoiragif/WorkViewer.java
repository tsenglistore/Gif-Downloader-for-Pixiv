package app.ugoiragif;

import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.MediaStore;
import android.text.TextUtils;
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
 * - 左右滑：換作品（同一位作者的作品，或我的最愛的順序）
 * - 上下滑：同一個作品的每一張連續捲動，可兩指縮放、點兩下放大
 * 左上 ♡ 收藏、右上 ⋮ 選單與 ✕ 關閉，下方顯示標題與張數。
 */
final class WorkViewer {

    private static final ExecutorService decoder = Executors.newFixedThreadPool(2);

    private final MainActivity a;
    private final List<GalleryPage.Work> works;
    private final Runnable onClose;
    private final ZoomDialog dialog;
    private final ThumbFinder finder;

    /** 鑑賞頁提供：某個作品在格狀裡的縮圖（關閉時縮回去）；reveal = 讓格狀捲到那個作品 */
    interface ThumbFinder {
        ImageView thumbFor(GalleryPage.Work w);

        void reveal(GalleryPage.Work w);
    }
    private final FrameLayout root;
    private final ViewPager2 pager;
    private final TextView info;
    private final ImageButton favButton;
    private final float dp;
    private final int screenW, screenH;
    private int currentWork;
    private final int[] currentPage;

    static void open(MainActivity a, List<GalleryPage.Work> works, int index, ThumbFinder finder, Runnable onClose) {
        new WorkViewer(a, new ArrayList<>(works), index, finder, onClose).show();
    }

    private WorkViewer(MainActivity a, List<GalleryPage.Work> works, int index, ThumbFinder finder, Runnable onClose) {
        this.a = a;
        this.finder = finder;
        this.works = works;
        this.onClose = onClose;
        this.currentWork = index;
        this.currentPage = new int[works.size()];
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        dp = dm.density;
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        dialog = new ZoomDialog(a);
        dialog.setSource(new ZoomDialog.Source() {
            @Override
            public ImageView thumb() {
                return finder == null ? null : finder.thumbFor(works.get(currentWork));
            }

            @Override
            public boolean topAligned() {
                // 多張圖從第一張貼齊上方開始；捲到其他張時改成置中縮回
                GalleryPage.Work w = works.get(currentWork);
                return !w.isGif() && currentPage[currentWork] == 0;
            }
        });
        root = new FrameLayout(a);
        root.setBackgroundColor(0xFF000000);
        pager = new ViewPager2(a);
        root.addView(pager, new FrameLayout.LayoutParams(-1, -1));

        // 下方：標題＋第幾個作品／第幾張
        info = new TextView(a);
        info.setTextColor(0xFFFFFFFF);
        info.setTextSize(13);
        info.setGravity(Gravity.CENTER);
        info.setMaxLines(2);
        info.setEllipsize(TextUtils.TruncateAt.END);
        info.setBackgroundResource(R.drawable.bg_counter);
        info.setPadding(px(14), px(4), px(14), px(4));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ilp.leftMargin = px(24);
        ilp.rightMargin = px(24);
        root.addView(info, ilp);

        // 左上：收藏
        favButton = roundButton(R.drawable.ic_heart_outline, "加入我的最愛");
        favButton.setOnClickListener(v -> {
            GalleryPage.Work w = works.get(currentWork);
            boolean fav = FavoritesStore.toggle(a, w.id);
            updateFav();
            Toast.makeText(a, fav ? "已加入我的最愛" : "已從我的最愛移除", Toast.LENGTH_SHORT).show();
        });
        root.addView(favButton, new FrameLayout.LayoutParams(px(44), px(44), Gravity.TOP | Gravity.START));

        // 右上：⋮ 選單＋關閉
        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.HORIZONTAL);
        ImageButton more = roundButton(R.drawable.ic_more, "更多");
        more.setOnClickListener(v -> GalleryPage.showMenu(a, v, works.get(currentWork), false, dialog::dismiss));
        right.addView(more, new LinearLayout.LayoutParams(px(44), px(44)));
        ImageButton close = roundButton(R.drawable.ic_close, "關閉");
        close.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(px(44), px(44));
        clp.leftMargin = px(10);
        right.addView(close, clp);
        root.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));

        // 全螢幕會畫到狀態列與導覽列下面：按鈕往下、資訊往上避開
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
            FrameLayout.LayoutParams p2 = (FrameLayout.LayoutParams) favButton.getLayoutParams();
            p2.topMargin = top + gap;
            p2.leftMargin = gap;
            favButton.setLayoutParams(p2);
            FrameLayout.LayoutParams p3 = (FrameLayout.LayoutParams) info.getLayoutParams();
            p3.bottomMargin = bottom + gap + gap / 2;
            info.setLayoutParams(p3);
            return insets;
        });
    }

    private void show() {
        dialog.setOnDismissListener(d -> { if (onClose != null) onClose.run(); });
        dialog.open(root);

        pager.setAdapter(new WorksAdapter());
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                currentWork = position;
                updateFav();
                updateInfo();
                if (finder != null) finder.reveal(works.get(position)); // 關閉時縮回這個作品的縮圖
            }
        });
        pager.setCurrentItem(currentWork, false);
        updateFav();
        updateInfo();
    }

    private void updateFav() {
        boolean fav = FavoritesStore.isFavorite(a, works.get(currentWork).id);
        favButton.setImageResource(fav ? R.drawable.ic_heart : R.drawable.ic_heart_outline);
        favButton.setImageTintList(ColorStateList.valueOf(fav ? 0xFFFF4060 : 0xFFFFFFFF));
        favButton.setContentDescription(fav ? "從我的最愛移除" : "加入我的最愛");
    }

    private void updateInfo() {
        GalleryPage.Work w = works.get(currentWork);
        StringBuilder sb = new StringBuilder();
        sb.append(w.title.isEmpty() ? "（無標題）" : w.title).append('\n');
        if (works.size() > 1) sb.append("作品 ").append(currentWork + 1).append(" / ").append(works.size());
        if (w.pageCount() > 1) {
            if (works.size() > 1) sb.append("・");
            sb.append("第 ").append(currentPage[currentWork] + 1).append(" / ").append(w.pageCount()).append(" 張");
        }
        if (sb.charAt(sb.length() - 1) == '\n') sb.setLength(sb.length() - 1);
        info.setText(sb.toString());
    }

    // ------------------------------------------------------------------ 左右：作品

    private final class WorksAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            FrameLayout page = new FrameLayout(a);
            page.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));
            return new RecyclerView.ViewHolder(page) { };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
            FrameLayout page = (FrameLayout) h.itemView;
            page.removeAllViews();
            page.setTag(pos);
            GalleryPage.Work w = works.get(pos);
            if (w.isGif()) bindGif(page, w);
            else bindPages(page, w, pos);
        }

        @Override
        public void onViewRecycled(@NonNull RecyclerView.ViewHolder h) {
            FrameLayout page = (FrameLayout) h.itemView;
            page.setTag(null);
            page.removeAllViews(); // 釋放圖片記憶體
        }

        @Override
        public int getItemCount() { return works.size(); }
    }

    // ------------------------------------------------------------------ 動圖

    private void bindGif(FrameLayout page, GalleryPage.Work w) {
        ZoomImageView iv = new ZoomImageView(a);
        iv.setContentDescription("GIF，兩指縮放、點兩下放大");
        page.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        View loading = spinner();
        page.addView(loading, new FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER));
        Object tag = page.getTag();
        decoder.execute(() -> {
            Drawable d;
            try {
                d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(a.getContentResolver(), Uri.parse(w.gifUri)));
            } catch (Exception e) {
                d = null;
            }
            Drawable fd = d;
            page.post(() -> {
                if (page.getTag() != tag) return;
                loading.setVisibility(View.GONE);
                if (fd == null) {
                    showError(page, "讀取失敗，檔案可能已從相簿刪除");
                    return;
                }
                iv.setContent(fd, null);
                if (fd instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) fd).start();
            });
        });
    }

    // ------------------------------------------------------------------ 上下：同一作品的每一張

    private void bindPages(FrameLayout page, GalleryPage.Work w, int workPos) {
        RecyclerView list = new RecyclerView(a);
        LinearLayoutManager lm = new LinearLayoutManager(a);
        list.setLayoutManager(lm);
        list.setItemViewCacheSize(1);
        ZoomLayout zoom = new ZoomLayout(a, list);
        page.addView(zoom, new FrameLayout.LayoutParams(-1, -1));
        View loading = spinner();
        page.addView(loading, new FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER));
        Object tag = page.getTag();
        // 先取得每張的尺寸（從相簿資料庫讀，很快），捲動時高度才不會跳
        decoder.execute(() -> {
            List<int[]> sizes = new ArrayList<>();
            for (String u : w.uris) sizes.add(querySize(Uri.parse(u)));
            page.post(() -> {
                if (page.getTag() != tag) return;
                loading.setVisibility(View.GONE);
                list.setAdapter(new PagesAdapter(w, sizes));
                lm.scrollToPositionWithOffset(currentPage[workPos], 0);
            });
        });
        // 點一下某一張：單獨預覽，左右滑看這個作品的其他張
        zoom.setOnTapListener((x, y) -> {
            View child = list.findChildViewUnder(x, y);
            int p = child == null ? RecyclerView.NO_POSITION : list.getChildAdapterPosition(child);
            if (p == RecyclerView.NO_POSITION) return;
            PagePreview.open(a, w, p, new PagePreview.PageFinder() {
                @Override
                public ImageView viewFor(int page) {
                    RecyclerView.ViewHolder vh = list.findViewHolderForAdapterPosition(page);
                    return vh == null ? null : (ImageView) ((FrameLayout) vh.itemView).getChildAt(0);
                }

                @Override
                public void reveal(int page) {
                    lm.scrollToPositionWithOffset(page, 0);
                }
            });
        });
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                // 畫面中間那一張算目前張數
                View mid = rv.findChildViewUnder(rv.getWidth() / 2f, rv.getHeight() / 2f);
                int p = mid == null ? RecyclerView.NO_POSITION : rv.getChildAdapterPosition(mid);
                if (p != RecyclerView.NO_POSITION && p != currentPage[workPos]) {
                    currentPage[workPos] = p;
                    if (workPos == currentWork) updateInfo();
                }
            }
        });
    }

    private final class PagesAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final GalleryPage.Work w;
        private final List<int[]> sizes;
        // 解碼寬度：螢幕寬的 2 倍（放大後仍清楚），總像素設上限避免記憶體不足
        private final int decodeW = screenW * 2;

        PagesAdapter(GalleryPage.Work w, List<int[]> sizes) {
            this.w = w;
            this.sizes = sizes;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            FrameLayout item = new FrameLayout(a);
            item.setLayoutParams(new RecyclerView.LayoutParams(-1, screenW));
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setContentDescription("圖片");
            item.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            item.addView(spinner(), new FrameLayout.LayoutParams(px(36), px(36), Gravity.CENTER));
            return new RecyclerView.ViewHolder(item) { };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
            FrameLayout item = (FrameLayout) h.itemView;
            int[] s = sizes.get(pos);
            int height = s[0] > 0 && s[1] > 0 ? Math.round((float) screenW * s[1] / s[0]) : screenW * 4 / 3;
            ViewGroup.LayoutParams lp = item.getLayoutParams();
            if (lp.height != height) {
                lp.height = height;
                item.setLayoutParams(lp);
            }
            ImageView iv = (ImageView) item.getChildAt(0);
            View loading = item.getChildAt(1);
            iv.setImageDrawable(null);
            iv.setTag(pos);
            loading.setVisibility(View.VISIBLE);
            Uri uri = Uri.parse(w.uris.get(pos));
            decoder.execute(() -> {
                if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                Bitmap bmp = decodeWidth(uri, decodeW, 6_000_000);
                iv.post(() -> {
                    if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                    loading.setVisibility(View.GONE);
                    if (bmp == null) {
                        Toast.makeText(a, "第 " + (pos + 1) + " 張讀取失敗，可能已從相簿刪除", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (s[0] <= 0 || s[1] <= 0) {
                        ViewGroup.LayoutParams p = item.getLayoutParams();
                        p.height = Math.round((float) screenW * bmp.getHeight() / bmp.getWidth());
                        item.setLayoutParams(p);
                    }
                    iv.setImageBitmap(bmp);
                });
            });
        }

        @Override
        public void onViewRecycled(@NonNull RecyclerView.ViewHolder h) {
            ImageView iv = (ImageView) ((FrameLayout) h.itemView).getChildAt(0);
            iv.setTag(null);
            iv.setImageDrawable(null);
        }

        @Override
        public int getItemCount() { return w.uris.size(); }
    }

    // ------------------------------------------------------------------ 小工具

    private void showError(FrameLayout page, String msg) {
        TextView t = new TextView(a);
        t.setText(msg);
        t.setTextColor(0xFFBBBBBB);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        page.addView(t, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
    }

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
