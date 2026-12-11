package app.ugoiragif;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.viewpager2.widget.ViewPager2;

import java.io.FileNotFoundException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 「紀錄」分頁：下載過的作品，單欄大卡片；插畫／漫畫在卡片裡可以左右滑動。 */
final class HistoryPage {

    private final MainActivity a;
    private final ListView list;
    private final View empty;
    private final TextView accountLabel;
    private final Adapter adapter = new Adapter();
    private List<HistoryStore.Record> items = new ArrayList<>();
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.TAIWAN);
    private final ExecutorService decoder = Executors.newFixedThreadPool(2);

    HistoryPage(MainActivity activity) {
        a = activity;
        list = a.findViewById(R.id.history_list);
        empty = a.findViewById(R.id.history_empty);
        accountLabel = a.findViewById(R.id.history_account);
        list.setAdapter(adapter);
    }

    void refresh() {
        String profile = HistoryStore.profile(a);
        if (HistoryStore.LOCAL.equals(profile)) {
            accountLabel.setVisibility(View.GONE);
        } else {
            accountLabel.setVisibility(View.VISIBLE);
            accountLabel.setText(profile + " 的紀錄" + (CloudBackup.isEnabled(a) ? "" : "（雲端備份已停止）"));
        }
        items = HistoryStore.load(a);
        adapter.notifyDataSetChanged();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ 檢視

    /** 點卡片上的圖：動圖全螢幕播放；插畫全螢幕左右滑動，從第 page 張開始 */
    private void open(HistoryStore.Record r, int page) {
        open(r, page, null);
    }

    /** cardPager = 卡片上的圖片區（全螢幕從這裡放大展開、關閉時縮回去） */
    private void open(HistoryStore.Record r, int page, ViewPager2 cardPager) {
        if (ZoomDialog.busy(0)) return; // 已經開著（連點兩下），不要再開一個
        openingCard = cardPager;
        // 先確認讀得到檔案（重裝 App 後需要「讀取相片」權限）
        try {
            a.getContentResolver().openFileDescriptor(Uri.parse(r.uriAt(page)), "r").close();
        } catch (SecurityException e) {
            if (!hasPhotoPermission()) {
                pendingRecord = r;
                pendingPage = page;
                a.requestPermissions(new String[]{photoPermission()}, REQ_PHOTOS);
            } else {
                askRemoveMissing(r);
            }
            return;
        } catch (FileNotFoundException e) {
            askRemoveMissing(r);
            return;
        } catch (Exception ignored) {
            // 其他錯誤交給下面的解碼處理
        }
        if (r.isIllust()) showImagesViewer(r, page);
        else showGif(r);
    }

    private ViewPager2 openingCard;

    /** 卡片圖片區第 page 張的 ImageView（不在畫面上就回傳 null） */
    private static android.widget.ImageView cardImage(ViewPager2 card, int page) {
        if (card == null || !card.isAttachedToWindow()) return null;
        View inner = card.getChildAt(0);
        if (!(inner instanceof androidx.recyclerview.widget.RecyclerView)) return null;
        androidx.recyclerview.widget.RecyclerView.ViewHolder vh =
                ((androidx.recyclerview.widget.RecyclerView) inner).findViewHolderForAdapterPosition(page);
        return vh instanceof PagesAdapter.VH ? ((PagesAdapter.VH) vh).image : null;
    }

    private void showGif(HistoryStore.Record r) {
        Drawable drawable;
        try {
            drawable = ImageDecoder.decodeDrawable(
                    ImageDecoder.createSource(a.getContentResolver(), Uri.parse(r.uri)));
        } catch (Exception e) {
            askRemoveMissing(r);
            return;
        }
        Viewer v = new Viewer();
        ZoomImageView iv = new ZoomImageView(a);
        iv.setContentDescription("GIF 預覽，兩指縮放、點兩下放大");
        v.root.addView(iv, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        iv.setContent(drawable, null); // GIF 本身就是原始尺寸，不需要另外載入清晰版
        if (drawable instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) drawable).start();
        v.counter.setVisibility(View.GONE);
        v.show();
    }

    /** 全螢幕預覽的外框：黑底、右上角 ✕、底部頁碼；會避開狀態列與導覽列 */
    private final class Viewer {
        final ZoomDialog dialog = new ZoomDialog(a);
        /** 目前看到第幾張（關閉時縮回卡片上的同一張） */
        int page;
        final FrameLayout root = new FrameLayout(a);
        final TextView counter = new TextView(a);

        /** 打開這個全螢幕的卡片圖片區 */
        final ViewPager2 card = openingCard;

        Viewer() {
            dialog.setSource(new ZoomDialog.Source() {
                @Override
                public android.widget.ImageView thumb() { return cardImage(card, page); }

                @Override
                public boolean topAligned() { return false; }
            });
            float dp = a.getResources().getDisplayMetrics().density;
            root.setBackgroundColor(0xFF000000);

            counter.setTextColor(0xFFFFFFFF);
            counter.setTextSize(14);
            counter.setBackgroundResource(R.drawable.bg_counter);
            int pad = Math.round(10 * dp);
            counter.setPadding(pad + pad / 2, pad / 3, pad + pad / 2, pad / 3);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            root.addView(counter, clp);

            android.widget.ImageButton close = new android.widget.ImageButton(a);
            close.setImageResource(R.drawable.ic_close);
            close.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            close.setBackgroundResource(R.drawable.bg_round_dark);
            close.setContentDescription("關閉");
            close.setOnClickListener(x -> dialog.dismiss());
            int size = Math.round(44 * dp);
            FrameLayout.LayoutParams xlp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
            root.addView(close, xlp);

            // 全螢幕會畫到狀態列與導覽列下面：✕ 往下、頁碼往上避開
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
        }

        void show() {
            dialog.open(root);
        }
    }

    /** 全螢幕左右滑動看存好的圖片，每張都能縮放 */
    private void showImagesViewer(HistoryStore.Record r, int start) {
        Viewer v = new Viewer();
        ViewPager2 pager = new ViewPager2(a);
        v.root.addView(pager, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        int n = r.pageCount();
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        int screenSize = Math.max(dm.widthPixels, dm.heightPixels);
        List<ZoomImageView> views = new ArrayList<>();
        pager.setAdapter(new androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            @Override
            public androidx.recyclerview.widget.RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                FrameLayout page = new FrameLayout(a);
                page.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                ZoomImageView iv = new ZoomImageView(a);
                iv.setContentDescription("圖片，兩指縮放、點兩下放大");
                page.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                android.widget.ProgressBar loading = new android.widget.ProgressBar(a);
                loading.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(a.getColor(R.color.accent)));
                int s = Math.round(40 * dm.density);
                page.addView(loading, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
                views.add(iv);
                return new androidx.recyclerview.widget.RecyclerView.ViewHolder(page) { };
            }

            @Override
            public void onBindViewHolder(androidx.recyclerview.widget.RecyclerView.ViewHolder h, int pos) {
                FrameLayout page = (FrameLayout) h.itemView;
                ZoomImageView iv = (ZoomImageView) page.getChildAt(0);
                View loading = page.getChildAt(1);
                iv.setContent(null, null);
                iv.setTag(pos);
                loading.setVisibility(View.VISIBLE);
                Uri uri = Uri.parse(r.uriAt(pos));
                decoder.execute(() -> {
                    Bitmap bmp = decodeUri(uri, screenSize, 0);
                    iv.post(() -> {
                        if (!Integer.valueOf(pos).equals(iv.getTag())) return;
                        loading.setVisibility(View.GONE);
                        if (bmp == null) {
                            Toast.makeText(a, "第 " + (pos + 1) + " 張讀取失敗，可能已從相簿刪除", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // 放大時改載入清晰版（接近原圖，但限制像素數避免記憶體不足）
                        iv.setContent(new android.graphics.drawable.BitmapDrawable(a.getResources(), bmp), view -> {
                            loading.setVisibility(View.VISIBLE);
                            decoder.execute(() -> {
                                Bitmap hd = decodeUri(uri, 6000, 16_000_000);
                                view.post(() -> {
                                    loading.setVisibility(View.GONE);
                                    if (hd != null && Integer.valueOf(pos).equals(view.getTag())) {
                                        view.setHighRes(new android.graphics.drawable.BitmapDrawable(a.getResources(), hd));
                                    }
                                });
                            });
                        });
                    });
                });
            }

            @Override
            public int getItemCount() {
                return n;
            }
        });
        pager.setOffscreenPageLimit(1);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                v.counter.setText((position + 1) + " / " + n);
                v.page = position;
                // 卡片也翻到同一張，關閉時才縮得回去
                if (v.card != null) v.card.setCurrentItem(position, false);
                // 換頁時把其他頁還原，並釋放清晰版的記憶體
                for (ZoomImageView z : views) {
                    if (!Integer.valueOf(position).equals(z.getTag())) z.resetZoom();
                }
            }
        });
        v.counter.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        v.counter.setText((start + 1) + " / " + n);
        v.page = start;
        pager.setCurrentItem(start, false);
        v.show();
    }

    /**
     * 解碼相簿裡的圖片：長邊不超過 maxSide；maxPixels > 0 時總像素也不超過它。
     * 失敗回傳 null。
     */
    private Bitmap decodeUri(Uri uri, int maxSide, int maxPixels) {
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

    static final int REQ_PHOTOS = 4301;
    private HistoryStore.Record pendingRecord;
    private int pendingPage;

    private static String photoPermission() {
        return android.os.Build.VERSION.SDK_INT >= 33
                ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPhotoPermission() {
        return a.checkSelfPermission(photoPermission()) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    void onPhotoPermissionResult(boolean granted) {
        HistoryStore.Record r = pendingRecord;
        pendingRecord = null;
        if (r == null) return;
        if (granted) open(r, pendingPage);
        else Toast.makeText(a, "沒有讀取相片的權限，無法開啟之前存的檔案", Toast.LENGTH_LONG).show();
    }

    private void askRemoveMissing(HistoryStore.Record r) {
        new AlertDialog.Builder(a)
                .setTitle("找不到檔案")
                .setMessage("這個作品的檔案可能已經從相簿刪除了。要把它從下載紀錄移除嗎？")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (d, w) -> {
                    HistoryStore.remove(a, r.time);
                    CloudBackup.requestSync(a);
                    refresh();
                })
                .show();
    }

    // ------------------------------------------------------------------ ⋮ 選單

    private void showMenu(View anchor, HistoryStore.Record r) {
        PopupMenu menu = new PopupMenu(a, anchor);
        int n = r.pageCount();
        menu.getMenu().add(0, 2, 0, "在 pixiv 查看作品");
        menu.getMenu().add(0, 3, 1, "從紀錄移除");
        menu.getMenu().add(0, 4, 2, r.isIllust() ? (n > 1 ? "刪除圖片檔案（" + n + " 張）" : "刪除圖片檔案") : "刪除 GIF 檔案");
        List<Long> times = java.util.Collections.singletonList(r.time);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 2: WorkActions.openOnPixiv(a, r.id); break;
                case 3: WorkActions.confirmRemove(a, r.title, times, this::refresh); break;
                case 4: {
                    List<String> uris = new ArrayList<>();
                    for (int k = 0; k < n; k++) uris.add(r.uriAt(k));
                    WorkActions.confirmDelete(a, r.title, !r.isIllust(), uris, times, this::refresh);
                    break;
                }
                default: return false;
            }
            return true;
        });
        menu.show();
    }

    // ------------------------------------------------------------------ 清單

    private static final class Holder {
        ImageView avatar;
        TextView author;
        View more;
        ViewPager2 pager;
        View play;
        TextView counter;
        TextView hq;
        TextView title;
        TextView r18;
        TextView meta;
        ViewPager2.OnPageChangeCallback callback;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return items.get(position).time; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            Holder h;
            if (v == null) {
                v = LayoutInflater.from(a).inflate(R.layout.item_history, parent, false);
                h = new Holder();
                h.avatar = v.findViewById(R.id.item_avatar);
                h.author = v.findViewById(R.id.item_author);
                h.more = v.findViewById(R.id.item_more);
                h.pager = v.findViewById(R.id.item_pager);
                h.play = v.findViewById(R.id.item_play);
                h.counter = v.findViewById(R.id.item_counter);
                h.hq = v.findViewById(R.id.item_hq);
                h.title = v.findViewById(R.id.item_title);
                h.r18 = v.findViewById(R.id.item_r18);
                h.meta = v.findViewById(R.id.item_meta);
                MainActivity.makeCircle(h.avatar);
                v.setTag(h);
            } else {
                h = (Holder) v.getTag();
            }
            HistoryStore.Record r = items.get(position);
            int n = r.pageCount();

            h.author.setText(r.userName);
            a.images.load(h.avatar, r.avatarPath);
            h.avatar.setOnClickListener(x -> WorkActions.openAuthorOnPixiv(a, r.userId));
            h.avatar.setContentDescription("在 pixiv 打開 " + r.userName + " 的主頁");

            // 圖片區高度跟著第一張的比例（太長的圖最多 1.25 倍寬）
            int width = parent.getWidth() > 0 ? parent.getWidth() : a.getResources().getDisplayMetrics().widthPixels;
            int height = (r.width > 0 && r.height > 0) ? Math.min(width * r.height / r.width, width * 5 / 4) : width * 3 / 4;
            ViewGroup.LayoutParams lp = h.pager.getLayoutParams();
            if (lp.height != height) {
                lp.height = height;
                h.pager.setLayoutParams(lp);
            }

            if (h.callback != null) h.pager.unregisterOnPageChangeCallback(h.callback);
            h.pager.setAdapter(new PagesAdapter(n,
                    (image, loading, pos) -> a.images.load(image, r.thumbPathAt(pos)),
                    null, null, pos -> open(r, pos, h.pager)));
            h.pager.setCurrentItem(0, false);
            h.callback = new ViewPager2.OnPageChangeCallback() {
                @Override
                public void onPageSelected(int pos) {
                    h.counter.setText((pos + 1) + " / " + n);
                }
            };
            h.pager.registerOnPageChangeCallback(h.callback);
            h.counter.setText("1 / " + n);
            h.counter.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
            h.play.setVisibility(r.isIllust() ? View.GONE : View.VISIBLE);

            h.hq.setVisibility(r.hq ? View.VISIBLE : View.GONE);
            h.hq.setText(r.isIllust() ? "原圖" : "高畫質");
            h.title.setText(r.title.isEmpty() ? "（無標題）" : r.title);
            h.r18.setVisibility(r.r18 ? View.VISIBLE : View.GONE);
            String date = dateFormat.format(new Date(r.time));
            if (r.isIllust()) {
                h.meta.setText(date + "・" + ("manga".equals(r.type) ? "漫畫" : "插畫") + "・" + n + " 張・"
                        + UgoiraDownloader.formatSize(r.bytes));
            } else {
                h.meta.setText(date + "・" + r.width + "×" + r.height + "・" + r.frames + " 格・"
                        + UgoiraDownloader.formatSize(r.bytes));
            }

            h.more.setOnClickListener(x -> showMenu(x, r));
            return v;
        }
    }
}
