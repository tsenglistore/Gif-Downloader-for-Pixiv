package app.ugoiragif;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 「紀錄」分頁：下載過的 GIF，單欄大卡片。 */
final class HistoryPage {

    private final MainActivity a;
    private final ListView list;
    private final View empty;
    private final TextView accountLabel;
    private final Adapter adapter = new Adapter();
    private List<HistoryStore.Record> items = new ArrayList<>();
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.TAIWAN);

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

    // ------------------------------------------------------------------ 動作

    private void preview(HistoryStore.Record r) {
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
            // 重裝 App 後，之前存的 GIF 不再屬於這個 App，需要「讀取相片」權限才能播放
            if (!hasPhotoPermission()) {
                pendingPreview = r;
                a.requestPermissions(new String[]{photoPermission()}, REQ_PHOTOS);
            } else {
                askRemoveMissing(r);
            }
            return;
        }
        d.setContentView(iv);
        d.show();
    }

    static final int REQ_PHOTOS = 4301;
    private HistoryStore.Record pendingPreview;

    private static String photoPermission() {
        return android.os.Build.VERSION.SDK_INT >= 33
                ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPhotoPermission() {
        return a.checkSelfPermission(photoPermission()) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    void onPhotoPermissionResult(boolean granted) {
        HistoryStore.Record r = pendingPreview;
        pendingPreview = null;
        if (r == null) return;
        if (granted) preview(r);
        else Toast.makeText(a, "沒有讀取相片的權限，無法播放之前存的 GIF", Toast.LENGTH_LONG).show();
    }

    private void askRemoveMissing(HistoryStore.Record r) {
        new AlertDialog.Builder(a)
                .setTitle("找不到檔案")
                .setMessage("這個 GIF 可能已經從相簿刪除了。要把它從下載紀錄移除嗎？")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (d, w) -> {
                    HistoryStore.remove(a, r.time);
                    CloudBackup.requestSync(a);
                    refresh();
                })
                .show();
    }

    private void showMenu(View anchor, HistoryStore.Record r) {
        PopupMenu menu = new PopupMenu(a, anchor);
        menu.getMenu().add(0, 1, 0, "用其他 App 開啟");
        menu.getMenu().add(0, 2, 1, "在 pixiv 查看作品");
        menu.getMenu().add(0, 3, 2, "從紀錄移除");
        menu.getMenu().add(0, 4, 3, "刪除 GIF 檔案");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: openWith(r); break;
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

    private void openWith(HistoryStore.Record r) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(r.uri), "image/gif");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(i, "開啟 GIF"));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, "找不到可以開啟 GIF 的 App", Toast.LENGTH_SHORT).show();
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
        new AlertDialog.Builder(a)
                .setTitle("刪除 GIF？")
                .setMessage("會從相簿刪除「" + r.title + "」，而且無法復原。")
                .setNegativeButton("取消", null)
                .setPositiveButton("刪除", (d, w) -> {
                    try {
                        a.getContentResolver().delete(Uri.parse(r.uri), null, null);
                    } catch (SecurityException e) {
                        Toast.makeText(a, "沒有權限刪除這個檔案，請到相簿手動刪除。", Toast.LENGTH_LONG).show();
                        return;
                    } catch (Exception ignored) {
                        // 檔案本來就不在了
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
        ImageView thumb;
        TextView hq;
        TextView title;
        TextView r18;
        TextView meta;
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
                h.thumb = v.findViewById(R.id.item_thumb);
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

            h.author.setText(r.userName);
            a.images.load(h.avatar, r.avatarPath);

            int width = parent.getWidth() > 0 ? parent.getWidth() : a.getResources().getDisplayMetrics().widthPixels;
            int height = (r.width > 0 && r.height > 0) ? Math.min(width * r.height / r.width, width * 5 / 4) : width * 3 / 4;
            ViewGroup.LayoutParams lp = h.thumb.getLayoutParams();
            if (lp.height != height) {
                lp.height = height;
                h.thumb.setLayoutParams(lp);
            }
            a.images.load(h.thumb, r.thumbPath);

            h.hq.setVisibility(r.hq ? View.VISIBLE : View.GONE);
            h.title.setText(r.title.isEmpty() ? "（無標題）" : r.title);
            h.r18.setVisibility(r.r18 ? View.VISIBLE : View.GONE);
            h.meta.setText(dateFormat.format(new Date(r.time)) + "・" + r.width + "×" + r.height + "・"
                    + r.frames + " 格・" + UgoiraDownloader.formatSize(r.bytes));

            h.thumb.setOnClickListener(x -> preview(r));
            h.more.setOnClickListener(x -> showMenu(x, r));
            return v;
        }
    }
}
