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

    /**
     * 從網路載入圖片（例如 pixiv 的 1200px 預覽），先存到 cache 檔案，之後直接讀檔。
     * 長邊縮到 maxSize 以內，避免吃掉太多記憶體。done 在主執行緒呼叫，可為 null。
     */
    void loadRemote(ImageView view, String url, java.io.File cache, int maxSize, Runnable done) {
        String key = cache.getAbsolutePath();
        view.setTag(key);
        Bitmap cached = this.cache.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            if (done != null) done.run();
            return;
        }
        view.setImageDrawable(null);
        pool.execute(() -> {
            Bitmap b = null;
            try {
                if (!cache.exists()) UgoiraDownloader.downloadFile(url, cache, (m, p) -> { }, 0, 100);
                b = decodeSampled(key, maxSize);
                if (b != null) this.cache.put(key, b);
            } catch (Exception ignored) {
            }
            Bitmap result = b;
            view.post(() -> {
                if (key.equals(view.getTag())) view.setImageBitmap(result);
                if (done != null) done.run();
            });
        });
    }

    static Bitmap decodeSampled(String path, int maxSize) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int longSide = Math.max(o.outWidth, o.outHeight);
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (longSide / (o.inSampleSize * 2) >= maxSize) o.inSampleSize *= 2;
        return BitmapFactory.decodeFile(path, o);
    }

    void invalidate(String path) {
        if (path != null) cache.remove(path);
    }
}
