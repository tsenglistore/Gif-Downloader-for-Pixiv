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

    private void showGif(HistoryStore.Record r) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ImageView iv = new ImageView(a);
        iv.setBackgroundColor(0xFF000000);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("GIF 預覽，點一下關閉");
        iv.setOnClickListener(v -> d.dismiss());
        try {
            Drawable drawable = ImageDecoder.decodeDrawable(
                    ImageDecoder.createSource(a.getContentResolver(), Uri.parse(r.uri)));
            iv.setImageDrawable(drawable);
            if (drawable instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) drawable).start();
        } catch (Exception e) {
            askRemoveMissing(r);
            return;
        }
        d.setContentView(iv);
        d.show();
    }

    /** 全螢幕左右滑動看存好的圖片 */
    private void showImagesViewer(HistoryStore.Record r, int start) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(0xFF000000);
        ViewPager2 pager = new ViewPager2(a);
        root.addView(pager, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        TextView counter = new TextView(a);
        counter.setTextColor(0xFFFFFFFF);
        counter.setTextSize(14);
        counter.setBackgroundResource(R.drawable.bg_counter);
        int pad = Math.round(10 * a.getResources().getDisplayMetrics().density);
        counter.setPadding(pad + pad / 2, pad / 3, pad + pad / 2, pad / 3);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        clp.bottomMargin = pad * 4;
        root.addView(counter, clp);
        // 全螢幕會畫到手機底部導覽列下面：頁碼放在導覽列上方
        int gap = Math.round(16 * a.getResources().getDisplayMetrics().density);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                bottom = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout()).bottom;
            } else {
                bottom = insets.getSystemWindowInsetBottom();
            }
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) counter.getLayoutParams();
            p.bottomMargin = bottom + gap;
            counter.setLayoutParams(p);
            return insets;
        });

        int n = r.pageCount();
        int maxSize = Math.max(a.getResources().getDisplayMetrics().widthPixels,
                a.getResources().getDisplayMetrics().heightPixels);
        pager.setAdapter(new PagesAdapter(n, (image, loading, pos) -> {
            image.setImageDrawable(null);
            image.setTag(pos);
            loading.setVisibility(View.VISIBLE);
            Uri uri = Uri.parse(r.uriAt(pos));
            decoder.execute(() -> {
                Bitmap bmp = null;
                try {
                    bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(a.getContentResolver(), uri),
                            (dec, info, src) -> {
                                int longSide = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                                if (longSide > maxSize) {
                                    float s = (float) maxSize / longSide;
                                    dec.setTargetSize(Math.max(1, Math.round(info.getSize().getWidth() * s)),
                                            Math.max(1, Math.round(info.getSize().getHeight() * s)));
                                }
                            });
                } catch (Exception ignored) {
                }
                Bitmap result = bmp;
                image.post(() -> {
                    if (Integer.valueOf(pos).equals(image.getTag())) {
                        loading.setVisibility(View.GONE);
                        if (result != null) image.setImageBitmap(result);
                        else Toast.makeText(a, "第 " + (pos + 1) + " 張讀取失敗，可能已從相簿刪除", Toast.LENGTH_SHORT).show();
                    }
                });
            });
        }, null, null, pos -> d.dismiss()));
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                counter.setText((position + 1) + " / " + n);
            }
        });
        counter.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        counter.setText((start + 1) + " / " + n);
        pager.setCurrentItem(start, false);
        d.setContentView(root);
        d.show();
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

    private void showMenu(View anchor, HistoryStore.Record r, int page) {
        PopupMenu menu = new PopupMenu(a, anchor);
        int n = r.pageCount();
        menu.getMenu().add(0, 1, 0, n > 1 ? "用其他 App 開啟這一張" : "用其他 App 開啟");
        menu.getMenu().add(0, 2, 1, "在 pixiv 查看作品");
        menu.getMenu().add(0, 3, 2, "從紀錄移除");
        menu.getMenu().add(0, 4, 3, r.isIllust() ? (n > 1 ? "刪除圖片檔案（" + n + " 張）" : "刪除圖片檔案") : "刪除 GIF 檔案");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: openWith(r, page); break;
                case 2: openOnPixiv(r); break;
                case 3:
                    HistoryStore.remove(a, r.time);
                    CloudBackup.requestSync(a);
                    refresh();
                    break;
                case 4: confirmDeleteFile(r); break;
                default: return false;
            }
            return true;
        });
        menu.show();
    }

    private void openWith(HistoryStore.Record r, int page) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(r.uriAt(page)), r.mimeAt(page));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(i, "開啟檔案"));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, "找不到可以開啟的 App", Toast.LENGTH_SHORT).show();
        }
    }

    private void openOnPixiv(HistoryStore.Record r) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.pixiv.net/artworks/" + r.id)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, "找不到瀏覽器", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmDeleteFile(HistoryStore.Record r) {
        int n = r.pageCount();
        new AlertDialog.Builder(a)
                .setTitle(r.isIllust() ? "刪除圖片？" : "刪除 GIF？")
                .setMessage("會從相簿刪除「" + r.title + "」" + (n > 1 ? "的 " + n + " 張圖片" : "")
                        + "，而且無法復原。")
                .setNegativeButton("取消", null)
                .setPositiveButton("刪除", (d, w) -> {
                    int failed = 0;
                    for (int i = 0; i < n; i++) {
                        try {
                            a.getContentResolver().delete(Uri.parse(r.uriAt(i)), null, null);
                        } catch (SecurityException e) {
                            failed++;
                        } catch (Exception ignored) {
                            // 檔案本來就不在了
                        }
                    }
                    if (failed > 0) {
                        Toast.makeText(a, "有 " + failed + " 個檔案沒有權限刪除，請到相簿手動刪除。", Toast.LENGTH_LONG).show();
                        return;
                    }
                    HistoryStore.remove(a, r.time);
                    CloudBackup.requestSync(a);
                    refresh();
                })
                .show();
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
                    null, null, pos -> open(r, pos)));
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

            h.more.setOnClickListener(x -> showMenu(x, r, h.pager.getCurrentItem()));
            return v;
        }
    }
}
