package app.ugoiragif;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.widget.ImageView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 在 ImageView 裡直接播放 zip 裡的動圖影格（背景執行緒逐格解碼，不會一次吃掉大量記憶體）。 */
final class UgoiraPlayer {

    private final ImageView view;
    private final File zipFile;
    private final JSONArray frames;
    private final Object lock = new Object();
    private volatile boolean running;
    private volatile boolean paused;
    private Thread thread;

    UgoiraPlayer(ImageView view, File zipFile, JSONArray frames) {
        this.view = view;
        this.zipFile = zipFile;
        this.frames = frames;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "ugoira-player");
        thread.start();
    }

    void pause() {
        paused = true;
    }

    void resume() {
        synchronized (lock) {
            paused = false;
            lock.notifyAll();
        }
    }

    void stop() {
        running = false;
        resume();
        if (thread != null) thread.interrupt();
    }

    private void loop() {
        try (ZipFile zip = new ZipFile(zipFile)) {
            // 三個輪流使用的畫布，避免畫面還在顯示時就被下一格覆寫
            Bitmap[] buffers = new Bitmap[3];
            int k = 0;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            int n = frames.length();
            while (running) {
                for (int i = 0; i < n && running; i++) {
                    synchronized (lock) {
                        while (paused && running) lock.wait();
                    }
                    long t0 = SystemClock.uptimeMillis();
                    JSONObject f = frames.getJSONObject(i);
                    ZipEntry e = zip.getEntry(f.getString("file"));
                    if (e == null) continue;
                    Bitmap b = decode(zip, e, opts, buffers[k]);
                    if (b == null) continue;
                    buffers[k] = b;
                    k = (k + 1) % buffers.length;
                    final Bitmap show = b;
                    view.post(() -> {
                        if (running) view.setImageBitmap(show);
                    });
                    long sleep = f.optInt("delay", 100) - (SystemClock.uptimeMillis() - t0);
                    if (sleep > 0) Thread.sleep(sleep);
                }
            }
        } catch (InterruptedException ignored) {
            // 停止播放
        } catch (Exception ignored) {
            // 預覽失敗不影響下載
        }
    }

    private static Bitmap decode(ZipFile zip, ZipEntry e, BitmapFactory.Options opts, Bitmap reuse) {
        opts.inBitmap = reuse;
        try (InputStream in = zip.getInputStream(e)) {
            return BitmapFactory.decodeStream(in, null, opts);
        } catch (IllegalArgumentException mismatch) {
            opts.inBitmap = null;
            try (InputStream in = zip.getInputStream(e)) {
                return BitmapFactory.decodeStream(in, null, opts);
            } catch (Exception ex) {
                return null;
            }
        } catch (Exception ex) {
            return null;
        }
    }
}
