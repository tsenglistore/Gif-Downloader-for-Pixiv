package app.ugoiragif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * 背景下載服務（前景服務）：依序處理 DownloadQueue 裡的工作。
 * 離開 App、關掉螢幕都會繼續下載；全部做完就自動結束，通知也跟著消失。
 */
public class DownloadService extends Service {

    private static final String CHANNEL = "downloads";
    private static final int NOTIFICATION_ID = 1001;

    private final Object lock = new Object();
    private boolean looping;
    private int lastStartId;
    private long lastNotify;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "背景下載", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("下載中顯示進度，完成後自動消失");
        ch.setSound(null, null);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = buildNotification();
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        synchronized (lock) {
            lastStartId = startId;
            if (!looping) {
                looping = true;
                new Thread(this::loop, "download-service").start();
            }
        }
        return START_NOT_STICKY;
    }

    private void loop() {
        PowerManager pm = getSystemService(PowerManager.class);
        PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UgoiraGif:download");
        wl.setReferenceCounted(false);
        try {
            while (true) {
                DownloadQueue.Job job;
                synchronized (lock) {
                    job = DownloadQueue.nextWaiting();
                    if (job == null) {
                        // 全部做完：結束服務（如果剛好又有新的下載進來，onStartCommand 會再啟動一輪）
                        looping = false;
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        stopSelf(lastStartId);
                        return;
                    }
                }
                wl.acquire(30 * 60 * 1000L); // 螢幕關閉時也不要讓 CPU 睡著（每個作品最多 30 分鐘）
                DownloadQueue.run(this, job, this::updateNotification);
                updateNotification();
            }
        } finally {
            if (wl.isHeld()) wl.release();
        }
    }

    /** 更新通知列的進度（太頻繁會被系統忽略，最多每 0.5 秒一次） */
    private void updateNotification() {
        long now = SystemClock.uptimeMillis();
        if (now - lastNotify < 500) return;
        lastNotify = now;
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification());
    }

    private Notification buildNotification() {
        DownloadQueue.Job job = DownloadQueue.running();
        int waiting = DownloadQueue.waitingCount();
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_download)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false);
        if (job == null) {
            b.setContentTitle("準備下載…").setProgress(0, 0, true);
        } else {
            String title = job.work.title.isEmpty() ? "pixiv 作品 " + job.work.id : job.work.title;
            b.setContentTitle("下載中：" + title)
                    .setContentText(job.message)
                    .setProgress(100, job.percent, false);
        }
        if (waiting > 0) b.setSubText("還有 " + waiting + " 個排隊中");
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
