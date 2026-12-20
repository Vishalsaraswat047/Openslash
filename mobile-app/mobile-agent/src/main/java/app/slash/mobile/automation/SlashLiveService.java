package app.slash.mobile.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Live pill: a foreground-service notification that mirrors the running
 * phone task while the user is elsewhere (chat closed, another app open,
 * lock screen) — Android's equivalent of a Dynamic Island live activity.
 * Tap returns to the OpenSlash chat; the Stop action cancels the run.
 * Updates arrive per tool step from AgentRunner (throttled by call rate).
 */
public final class SlashLiveService extends Service {

    public static final String ACTION_UPDATE = "app.slash.mobile.LIVE_UPDATE";
    public static final String ACTION_STOP = "app.slash.mobile.LIVE_STOP";
    private static final String CHANNEL = "slash_live";
    private static final int NOTIF_ID = 4402;

    public static volatile boolean running;
    /** Set by the app runner: invoked when the user taps Stop on the pill. */
    public static volatile Runnable stopHandler;
    /** Last finished run's status text (set by AgentRunner before finish()). */
    public static volatile String lastFinishStatus = "";
    /** Invoked with ok=true/false whenever a run finishes (live assistant). */
    public static volatile java.util.function.Consumer<Boolean> finishHandler;
    private String lastText = "";

    public static void start(Context ctx, String title, String text) {
        running = true;
        Intent i = new Intent(ctx, SlashLiveService.class).setAction(ACTION_UPDATE);
        i.putExtra("title", title);
        i.putExtra("text", text);
        i.putExtra("progress", -1);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) { }
    }

    public static void update(Context ctx, String text) {
        if (!running) return;
        Intent i = new Intent(ctx, SlashLiveService.class).setAction(ACTION_UPDATE);
        i.putExtra("title", "OpenSlash is working");
        i.putExtra("text", text);
        i.putExtra("progress", -1);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) { }
    }

    public static void finish(Context ctx, boolean ok) {
        try {
            if (finishHandler != null) finishHandler.accept(ok);
        } catch (Exception ignored) { }
        if (!running) return;
        Intent i = new Intent(ctx, SlashLiveService.class).setAction(ACTION_UPDATE);
        i.putExtra("title", ok ? "OpenSlash finished" : "OpenSlash needs attention");
        i.putExtra("text", ok ? "Done — tap to view in chat." : "Tap to see what happened in chat.");
        i.putExtra("progress", 100);
        i.putExtra("final", true);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) { }
    }

    public static void stop(Context ctx) {
        running = false;
        try {
            ctx.stopService(new Intent(ctx, SlashLiveService.class));
        } catch (Exception ignored) { }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            running = false;
            try {
                if (stopHandler != null) stopHandler.run();
            } catch (Exception ignored) { }
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        String title = intent != null ? intent.getStringExtra("title") : null;
        String text = intent != null ? intent.getStringExtra("text") : null;
        int progress = intent != null ? intent.getIntExtra("progress", -1) : -1;
        boolean fin = intent != null && intent.getBooleanExtra("final", false);
        if (title == null || title.isEmpty()) title = "OpenSlash is working";
        if (text == null || text.isEmpty()) text = "Working on your phone…";
        lastText = text;

        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "OpenSlash live task", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Live status while OpenSlash works on the phone");
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }

        Intent openApp = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (openApp != null) {
            openApp.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        PendingIntent contentPi = openApp != null
                ? PendingIntent.getActivity(this, 0, openApp,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : null;

        Intent stopIntent = new Intent(this, SlashLiveService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(!fin)
                .setAutoCancel(fin)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        if (fin) {
            b.setProgress(100, 100, false);
        } else if (progress >= 0) {
            b.setProgress(100, progress, false);
        } else {
            b.setProgress(0, 0, true);
        }
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            try { startForeground(NOTIF_ID, n); } catch (Exception ignored) { }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
