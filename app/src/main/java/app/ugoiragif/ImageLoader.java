package app.ugoiragif;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 在背景讀取本機圖片檔，附記憶體快取。給清單捲動時用。 */
final class ImageLoader {

    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    void load(ImageView view, String path) {
        view.setTag(path);
        if (path == null || path.isEmpty()) {
            view.setImageDrawable(null);
            return;
        }
        Bitmap cached = cache.get(path);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageDrawable(null);
        pool.execute(() -> {
            Bitmap b = BitmapFactory.decodeFile(path);
            if (b != null) cache.put(path, b);
            view.post(() -> {
                if (path.equals(view.getTag())) view.setImageBitmap(b);
            });
        });
    }

    void invalidate(String path) {
        if (path != null) cache.remove(path);
    }
}
