package app.ugoiragif;

import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 「鑑賞」分頁：下載紀錄裡的作品依作者分類；點作者看作品格狀，點作品全螢幕觀賞。
 * 上方可切換到「我的最愛」。
 */
final class GalleryPage {

    /** 一個作品（同一作品下載過好幾次時合併成一個，頁面不重複） */
    static final class Work {
        long id;
        long time;
        String title = "";
        String userId = "";
        String userName = "";
        String avatarPath = "";
        boolean r18;
        String gifUri;                                   // 動圖
        final List<String> uris = new ArrayList<>();     // 插畫／漫畫，依頁碼排序
        final List<String> thumbs = new ArrayList<>();
        /** 這個作品的所有紀錄（移除／刪除時一起處理）與所有存過的檔案 */
        final List<Long> times = new ArrayList<>();
        final java.util.LinkedHashSet<String> allUris = new java.util.LinkedHashSet<>();

        boolean isGif() { return gifUri != null; }
        int pageCount() { return isGif() ? 1 : uris.size(); }
        String coverThumb() { return thumbs.isEmpty() ? "" : thumbs.get(0); }
        String firstUri() { return isGif() ? gifUri : (uris.isEmpty() ? "" : uris.get(0)); }
    }

    static final class Author {
        String key;
        String userId = "";
        String name = "";
        String avatarPath = "";
        long latest;
        final List<Work> works = new ArrayList<>();
    }

    private static final int MODE_AUTHORS = 0, MODE_AUTHOR = 1, MODE_FAVS = 2;

    private final MainActivity a;
    private final ListView authorList;
    private final GridView grid;
    private final View empty;
    private final TextView emptyText;
    private final ImageView emptyIcon;
    private final TextView tabAuthors, tabFavs;
    private final View authorBar;
    private final ImageView authorAvatar;
    private final TextView authorName, authorCount;

    private int mode = MODE_AUTHORS;
    private List<Author> authors = new ArrayList<>();
    private Author openAuthor;
    private List<Work> gridItems = new ArrayList<>();
    private final AuthorAdapter authorAdapter = new AuthorAdapter();
    private final WorkAdapter workAdapter = new WorkAdapter();
    private int authorListScroll;

    GalleryPage(MainActivity activity) {
        a = activity;
        authorList = a.findViewById(R.id.gallery_authors);
        grid = a.findViewById(R.id.gallery_grid);
        empty = a.findViewById(R.id.gallery_empty);
        emptyText = a.findViewById(R.id.gallery_empty_text);
        emptyIcon = a.findViewById(R.id.gallery_empty_icon);
        tabAuthors = a.findViewById(R.id.gallery_tab_authors);
        tabFavs = a.findViewById(R.id.gallery_tab_favs);
        authorBar = a.findViewById(R.id.gallery_author_bar);
        authorAvatar = a.findViewById(R.id.gallery_author_avatar);
        authorName = a.findViewById(R.id.gallery_author_name);
        authorCount = a.findViewById(R.id.gallery_author_count);
        MainActivity.makeCircle(authorAvatar);

        authorList.setAdapter(authorAdapter);
        grid.setAdapter(workAdapter);
        authorList.setOnItemClickListener((p, v, pos, id) -> {
            authorListScroll = authorList.getFirstVisiblePosition();
            openAuthor = authors.get(pos);
            mode = MODE_AUTHOR;
            render();
            grid.setSelection(0);
        });
        grid.setOnItemClickListener((p, v, pos, id) -> openWork(pos));
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            showMenu(v, gridItems.get(pos), true, this::refresh);
            return true;
        });
        tabAuthors.setOnClickListener(v -> {
            if (mode == MODE_FAVS) {
                mode = openAuthor != null ? MODE_AUTHOR : MODE_AUTHORS;
                render();
            } else if (mode == MODE_AUTHOR) {
                onBack();
            }
        });
        tabFavs.setOnClickListener(v -> {
            if (mode == MODE_FAVS) return;
            mode = MODE_FAVS;
            render();
            grid.setSelection(0);
        });
        authorBar.setOnClickListener(v -> onBack());
        authorAvatar.setOnClickListener(v -> { if (openAuthor != null) WorkActions.openAuthorOnPixiv(a, openAuthor.userId); });
    }

    /** 重新讀取下載紀錄與收藏 */
    void refresh() {
        authors = buildAuthors(HistoryStore.load(a));
        if (openAuthor != null) {
            Author same = null;
            for (Author au : authors) if (au.key.equals(openAuthor.key)) same = au;
            openAuthor = same;
            if (same == null && mode == MODE_AUTHOR) mode = MODE_AUTHORS;
        }
        render();
    }

    /** 返回鍵：在作者裡面就回到作者列表；回傳 true 代表已處理 */
    boolean onBack() {
        if (mode != MODE_AUTHOR) return false;
        mode = MODE_AUTHORS;
        openAuthor = null;
        render();
        authorList.setSelection(authorListScroll);
        return true;
    }

    private void render() {
        boolean favs = mode == MODE_FAVS;
        styleTab(tabAuthors, !favs);
        styleTab(tabFavs, favs);
        tabFavs.setCompoundDrawablesRelativeWithIntrinsicBounds(favs ? R.drawable.ic_heart : R.drawable.ic_heart_outline, 0, 0, 0);
        tabFavs.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(
                favs ? 0xFFFFFFFF : a.getColor(R.color.r18)));

        authorBar.setVisibility(mode == MODE_AUTHOR ? View.VISIBLE : View.GONE);
        if (mode == MODE_AUTHORS) {
            authorAdapter.notifyDataSetChanged();
            showList(true, authors.isEmpty(), "還沒有作品\n下載的作品會依作者整理在這裡", R.drawable.ic_gallery);
            return;
        }
        if (mode == MODE_AUTHOR) {
            gridItems = openAuthor.works;
            authorName.setText(openAuthor.name);
            authorCount.setText(openAuthor.works.size() + " 個作品");
            a.images.load(authorAvatar, openAuthor.avatarPath);
            workAdapter.notifyDataSetChanged();
            showList(false, gridItems.isEmpty(), "", R.drawable.ic_gallery);
            return;
        }
        // 我的最愛：依收藏時間排序
        Map<Long, Work> byId = new HashMap<>();
        for (Author au : authors) for (Work w : au.works) byId.put(w.id, w);
        List<Work> list = new ArrayList<>();
        for (long id : FavoritesStore.favoriteIds(a)) {
            Work w = byId.get(id);
            if (w != null) list.add(w);
        }
        gridItems = list;
        workAdapter.notifyDataSetChanged();
        showList(false, list.isEmpty(),
                "還沒有我的最愛\n觀賞作品時點左上角的 ♡，或在作品上長按，就能加入",
                R.drawable.ic_heart_outline);
    }

    private void showList(boolean authorsVisible, boolean isEmpty, String emptyMsg, int icon) {
        empty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        emptyText.setText(emptyMsg);
        emptyIcon.setImageResource(icon);
        authorList.setVisibility(!isEmpty && authorsVisible ? View.VISIBLE : View.GONE);
        grid.setVisibility(!isEmpty && !authorsVisible ? View.VISIBLE : View.GONE);
    }

    private void styleTab(TextView t, boolean selected) {
        t.setBackgroundResource(selected ? R.drawable.bg_tab_selected : R.drawable.bg_chip);
        t.setTextColor(selected ? 0xFFFFFFFF : a.getColor(R.color.text_primary));
    }

    private void openWork(int pos) {
        if (ZoomDialog.busy(0)) return; // 已經開著（連點兩下），不要再開一個
        Work w = gridItems.get(pos);
        // 先確認讀得到檔案（重裝 App 後需要「讀取相片」權限）
        try {
            a.getContentResolver().openFileDescriptor(Uri.parse(w.firstUri()), "r").close();
        } catch (SecurityException e) {
            if (!SavedFiles.canSeeAllPhotos(a)) {
                pendingWork = w;
                a.requestPermissions(new String[]{SavedFiles.photoPermission()}, REQ_PHOTOS);
            } else {
                Toast.makeText(a, "沒有權限讀取這個檔案", Toast.LENGTH_LONG).show();
            }
            return;
        } catch (FileNotFoundException e) {
            Toast.makeText(a, "找不到檔案，可能已從相簿刪除", Toast.LENGTH_LONG).show();
            return;
        } catch (Exception ignored) {
        }
        WorkViewer.open(a, gridItems, pos, new WorkViewer.ThumbFinder() {
            @Override
            public ImageView thumbFor(Work target) {
                int p = gridItems.indexOf(target);
                if (p < 0) return null;
                View cell = grid.getChildAt(p - grid.getFirstVisiblePosition());
                return cell == null ? null : cell.findViewById(R.id.work_thumb);
            }

            @Override
            public void reveal(Work target) {
                int p = gridItems.indexOf(target);
                if (p < 0) return;
                if (p < grid.getFirstVisiblePosition() || p > grid.getLastVisiblePosition()) grid.setSelection(p);
            }
        }, this::refresh);
    }

    /** 作品選單：收藏（長按時）、在 pixiv 查看、從紀錄移除、刪除檔案。changed = 移除／刪除後要做的事 */
    static void showMenu(MainActivity a, View anchor, Work w, boolean withFav, Runnable changed) {
        android.widget.PopupMenu menu = new android.widget.PopupMenu(a, anchor);
        if (withFav) {
            menu.getMenu().add(0, 1, 0, FavoritesStore.isFavorite(a, w.id) ? "從我的最愛移除" : "加入我的最愛");
        }
        menu.getMenu().add(0, 2, 1, "在 pixiv 查看作品");
        menu.getMenu().add(0, 3, 2, "從紀錄移除");
        int n = w.allUris.size();
        menu.getMenu().add(0, 4, 3, w.isGif() ? "刪除 GIF 檔案" : (n > 1 ? "刪除圖片檔案（" + n + " 張）" : "刪除圖片檔案"));
        String title = w.title.isEmpty() ? "（無標題）" : w.title;
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: {
                    boolean fav = FavoritesStore.toggle(a, w.id);
                    Toast.makeText(a, fav ? "已加入我的最愛" : "已從我的最愛移除", Toast.LENGTH_SHORT).show();
                    changed.run();
                    break;
                }
                case 2: WorkActions.openOnPixiv(a, w.id); break;
                case 3: WorkActions.confirmRemove(a, title, w.times, changed); break;
                case 4: WorkActions.confirmDelete(a, title, w.isGif(), new ArrayList<>(w.allUris), w.times, changed);
                    break;
                default: return false;
            }
            return true;
        });
        menu.show();
    }

    private void showMenu(View anchor, Work w, boolean withFav, Runnable changed) {
        showMenu(a, anchor, w, withFav, changed);
    }

    static final int REQ_PHOTOS = 4303;
    private Work pendingWork;

    void onPhotoPermissionResult(boolean granted) {
        Work w = pendingWork;
        pendingWork = null;
        if (w == null) return;
        int pos = gridItems.indexOf(w);
        if (granted && pos >= 0) openWork(pos);
        else Toast.makeText(a, "沒有讀取相片的權限，無法開啟之前存的檔案", Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------------ 整理資料

    /** 紀錄 → 依作者分組（最近下載的作者在前），同一作品合併 */
    static List<Author> buildAuthors(List<HistoryStore.Record> records) {
        Map<Long, Work> works = new LinkedHashMap<>();
        Map<Long, TreeMap<Integer, String[]>> pagesById = new HashMap<>();
        // 紀錄是新的在前：同一頁以最新那次為準
        for (HistoryStore.Record r : records) {
            Work w = works.get(r.id);
            if (w == null) {
                w = new Work();
                w.id = r.id;
                w.time = r.time;
                w.title = r.title;
                w.userId = r.userId;
                w.userName = r.userName;
                w.avatarPath = r.avatarPath;
                w.r18 = r.r18;
                works.put(r.id, w);
            }
            if (w.avatarPath.isEmpty()) w.avatarPath = r.avatarPath;
            w.times.add(r.time);
            for (int i = 0; i < r.pageCount(); i++) {
                String u = r.uriAt(i);
                if (u != null && !u.isEmpty()) w.allUris.add(u);
            }
            if (!r.isIllust()) {
                if (w.gifUri == null && !r.uri.isEmpty()) {
                    w.gifUri = r.uri;
                    w.thumbs.clear();
                    w.thumbs.add(r.thumbPath);
                }
                continue;
            }
            TreeMap<Integer, String[]> pages = pagesById.get(r.id);
            if (pages == null) pagesById.put(r.id, pages = new TreeMap<>());
            for (int i = 0; i < r.uris.size(); i++) {
                int num = i < r.pageNums.size() ? r.pageNums.get(i) : i;
                if (!pages.containsKey(num)) pages.put(num, new String[]{r.uris.get(i), r.thumbPathAt(i)});
            }
        }
        for (Map.Entry<Long, TreeMap<Integer, String[]>> e : pagesById.entrySet()) {
            Work w = works.get(e.getKey());
            if (w.isGif()) continue;
            for (String[] p : e.getValue().values()) {
                w.uris.add(p[0]);
                w.thumbs.add(p[1]);
            }
        }

        Map<String, Author> byAuthor = new LinkedHashMap<>();
        for (Work w : works.values()) {
            if (w.pageCount() == 0) continue;
            String key = !w.userId.isEmpty() ? w.userId : w.userName;
            Author au = byAuthor.get(key);
            if (au == null) {
                au = new Author();
                au.key = key;
                au.userId = w.userId;
                au.name = w.userName.isEmpty() ? "未知作者" : w.userName;
                au.avatarPath = w.avatarPath;
                au.latest = w.time;
                byAuthor.put(key, au);
            }
            if (au.avatarPath.isEmpty()) au.avatarPath = w.avatarPath;
            au.works.add(w);
        }
        List<Author> list = new ArrayList<>(byAuthor.values());
        list.sort((x, y) -> Long.compare(y.latest, x.latest));
        return list;
    }

    // ------------------------------------------------------------------ 清單

    private final class AuthorAdapter extends BaseAdapter {
        @Override public int getCount() { return authors.size(); }
        @Override public Object getItem(int p) { return authors.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int position, View v, ViewGroup parent) {
            if (v == null) {
                v = LayoutInflater.from(a).inflate(R.layout.item_author, parent, false);
                MainActivity.makeCircle(v.findViewById(R.id.author_avatar));
            }
            Author au = authors.get(position);
            ImageView avatar = v.findViewById(R.id.author_avatar);
            a.images.load(avatar, au.avatarPath);
            avatar.setOnClickListener(x -> WorkActions.openAuthorOnPixiv(a, au.userId));
            avatar.setContentDescription("在 pixiv 打開 " + au.name + " 的主頁");
            ((TextView) v.findViewById(R.id.author_name)).setText(au.name);
            int pics = 0;
            for (Work w : au.works) pics += w.pageCount();
            ((TextView) v.findViewById(R.id.author_count)).setText(au.works.size() + " 個作品・" + pics + " 張");

            // 最新 4 個作品的縮圖
            LinearLayout strip = v.findViewById(R.id.author_thumbs);
            int width = parent.getWidth() > 0 ? parent.getWidth() : a.getResources().getDisplayMetrics().widthPixels;
            float dp = a.getResources().getDisplayMetrics().density;
            int gap = Math.round(4 * dp);
            int size = (width - Math.round(32 * dp) - gap * 3) / 4;
            if (strip.getChildCount() != 4) {
                strip.removeAllViews();
                for (int i = 0; i < 4; i++) {
                    ImageView iv = new ImageView(a);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(a.getColor(R.color.media_bg));
                    iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                    if (i > 0) lp.leftMargin = gap;
                    strip.addView(iv, lp);
                }
            }
            for (int i = 0; i < 4; i++) {
                ImageView iv = (ImageView) strip.getChildAt(i);
                ViewGroup.LayoutParams lp = iv.getLayoutParams();
                if (lp.width != size) {
                    lp.width = size;
                    lp.height = size;
                    iv.setLayoutParams(lp);
                }
                if (i < au.works.size()) {
                    iv.setVisibility(View.VISIBLE);
                    a.images.load(iv, au.works.get(i).coverThumb());
                } else {
                    iv.setVisibility(View.INVISIBLE);
                    iv.setImageDrawable(null);
                }
            }
            return v;
        }
    }

    private final class WorkAdapter extends BaseAdapter {
        @Override public int getCount() { return gridItems.size(); }
        @Override public Object getItem(int p) { return gridItems.get(p); }
        @Override public long getItemId(int p) { return gridItems.get(p).id; }

        @Override
        public View getView(int position, View v, ViewGroup parent) {
            if (v == null) v = LayoutInflater.from(a).inflate(R.layout.item_work, parent, false);
            int col = grid.getColumnWidth() > 0 ? grid.getColumnWidth()
                    : a.getResources().getDisplayMetrics().widthPixels / 3;
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp == null || lp.height != col) {
                v.setLayoutParams(new GridView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, col));
            }
            Work w = gridItems.get(position);
            a.images.load(v.findViewById(R.id.work_thumb), w.coverThumb());
            v.findViewById(R.id.work_fav).setVisibility(FavoritesStore.isFavorite(a, w.id) ? View.VISIBLE : View.GONE);
            v.findViewById(R.id.work_r18).setVisibility(w.r18 ? View.VISIBLE : View.GONE);
            TextView badge = v.findViewById(R.id.work_badge);
            if (w.isGif()) {
                badge.setText("GIF");
                badge.setVisibility(View.VISIBLE);
            } else if (w.pageCount() > 1) {
                badge.setText(String.valueOf(w.pageCount()));
                badge.setVisibility(View.VISIBLE);
            } else {
                badge.setVisibility(View.GONE);
            }
            return v;
        }
    }
}
