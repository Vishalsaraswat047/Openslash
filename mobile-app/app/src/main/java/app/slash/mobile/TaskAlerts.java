package app.slash.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.slash.mobile.connect.SupabaseSession;

/** One notification per task. FCM, background sync and local runs share the same tap route. */
public final class TaskAlerts {
    static final String OPEN_TASK = "app.slash.mobile.OPEN_TASK";
    static final ExecutorService NETWORK = Executors.newFixedThreadPool(3);
    private static final int JOB_ID = 13142;
    private static final String CHANNEL = "openslash_results_v2";
    private static final String PUSH = "/api/ring/devices/push-token";
    private static volatile WeakReference<MainActivity> visible = new WeakReference<>(null);

    private TaskAlerts() {}

    static void foreground(MainActivity activity, boolean active) {
        if (active || visible.get() == activity) visible = new WeakReference<>(active ? activity : null);
    }

    public static void refreshForeground() {
        MainActivity activity = visible.get();
        if (activity != null) activity.runOnUiThread(() ->
                activity.evaluateInWebView("window.dispatchEvent(new Event('openslash:sync'))"));
    }

    private static SharedPreferences state(Context ctx) {
        return ctx.getSharedPreferences("slash_task_alerts", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context ctx) {
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        return manager != null && manager.areNotificationsEnabled();
    }

    static synchronized void configure(Context ctx) {
        String user = new SupabaseSession(ctx).userId();
        JobScheduler scheduler = ctx.getSystemService(JobScheduler.class);
        if (user.isEmpty() || !enabled(ctx)) {
            scheduler.cancel(JOB_ID);
            return;
        }
        SharedPreferences prefs = state(ctx);
        if (!user.equals(prefs.getString("owner", ""))) {
            clear(ctx);
            prefs.edit().putString("owner", user).putLong("since", System.currentTimeMillis()).apply();
        }
        if (scheduler.getPendingJob(JOB_ID) == null) {
            // Best-effort catch-up for missed pushes and builds without Firebase.
            scheduler.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, NotificationSyncJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(15 * 60_000L).build());
        }
        // The framework-only APK deliberately has no Firebase classes.
        try {
            Class.forName("app.slash.mobile.OpenSlashMessagingService")
                    .getMethod("register", Context.class).invoke(null, ctx.getApplicationContext());
        } catch (ReflectiveOperationException ignored) { }
    }

    static synchronized void clear(Context ctx) {
        ctx.getSystemService(JobScheduler.class).cancel(JOB_ID);
        state(ctx).edit().clear().apply();
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        for (android.service.notification.StatusBarNotification alert : manager.getActiveNotifications()) {
            if (CHANNEL.equals(alert.getNotification().getChannelId())) manager.cancel(alert.getTag(), alert.getId());
        }
    }

    static void registerToken(Context ctx, String token) {
        Context app = ctx.getApplicationContext();
        String owner = new SupabaseSession(app).userId();
        if (owner.isEmpty() || !enabled(app) || token == null || token.isEmpty()) return;
        SharedPreferences prefs = state(app);
        if (token.equals(prefs.getString("registered", ""))
                && System.currentTimeMillis() - prefs.getLong("registeredAt", 0) < 86400000L) return;
        NETWORK.execute(() -> {
            try {
                if (!owner.equals(new SupabaseSession(app).userId())) return;
                JSONObject result = new RingClient(app).request(PUSH, "POST",
                        new JSONObject().put("token", token).put("platform", "android"));
                synchronized (TaskAlerts.class) {
                    if (result.optInt("status") == 200 && owner.equals(prefs.getString("owner", ""))) {
                        prefs.edit().putString("registered", token)
                                .putLong("registeredAt", System.currentTimeMillis()).apply();
                    }
                }
            } catch (Exception ignored) { /* retry on next resume */ }
        });
    }

    static void unregister(RingClient previous, String previousAccess) {
        if (previousAccess.isEmpty()) return;
        try {
            previous.requestWithToken(PUSH, "POST", new JSONObject().put("token", ""), previousAccess);
        } catch (Exception ignored) { /* owner validation still drops stray pushes */ }
    }

    static void postedFromCloud(Context ctx, String user, String target, JSONObject event) {
        if (user == null || !user.equals(new SupabaseSession(ctx).userId())
                || !RingClient.deviceId(ctx, user).equals(target)) return;
        accept(ctx, user, event);
    }

    static void sync(Context ctx) throws Exception {
        String user = new SupabaseSession(ctx).userId();
        if (user.isEmpty() || !enabled(ctx)) return;
        JSONObject response = new RingClient(ctx).request("/api/ring/notifications?limit=100", "GET", null);
        JSONArray rows = response.getJSONObject("data").optJSONArray("notifications");
        if (rows == null) return;
        long since = state(ctx).getLong("since", System.currentTimeMillis());
        long newest = since;
        Set<String> tasks = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            long at = row.optLong("createdAt");
            newest = Math.max(newest, at);
            String task = row.optString("taskId", "");
            if (at < since || (!task.isEmpty() && !tasks.add(task)) || row.optBoolean("read")) continue;
            accept(ctx, user, row);
        }
        synchronized (TaskAlerts.class) {
            if (user.equals(state(ctx).getString("owner", ""))) state(ctx).edit().putLong("since", newest).apply();
        }
    }

    private static synchronized void accept(Context context, String user, JSONObject row) {
        SharedPreferences prefs = state(context);
        if (user == null || user.isEmpty() || !user.equals(prefs.getString("owner", ""))
                || !user.equals(new SupabaseSession(context).userId())) return;
        String id = row.optString("notificationId", row.optString("id", ""));
        if (id.isEmpty()) return;
        String recent = prefs.getString("seen", "|");
        if (recent.contains("|" + id + "|")) return;
        recent += id + "|";
        prefs.edit().putString("seen", recent.substring(Math.max(0, recent.length() - 16384))).apply();
        if (visible.get() != null) refreshForeground();
        try {
            JSONObject settings = new JSONObject(context.getSharedPreferences("slash_agent_config", Context.MODE_PRIVATE)
                    .getString("exec_prefs", "{}"));
            String kind = row.optString("kind", "");
            String type = row.optString("type", "");
            if (!settings.optBoolean("notifyEnabled", true) || AgentRunner.inQuietHours(settings)
                    || ("task_completed".equals(kind) && !settings.optBoolean("notifyCompleted", true))
                    || ("task_failed".equals(kind) && !settings.optBoolean("notifyFailed", true))
                    || ((kind.contains("approval") || type.endsWith("_approval")) && !settings.optBoolean("notifyApprovals", true))) return;
            post(context, row.optString("taskId", ""), row.optString("title", "OpenSlash"),
                    row.optString("body", "Open Notifications for details."), kind, type);
        } catch (Exception ignored) { /* the in-app record is authoritative */ }
    }

    static void post(Context ctx, String task, String title, String body) {
        post(ctx, task, title, body, "", "");
    }

    /** System notification styled as the in-app result card: icon tile, title,
     *  meta, status chip, body and action pills. Tap opens the task card. */
    static void post(Context ctx, String task, String title, String body, String kind, String type) {
        if (!enabled(ctx)) return;
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Ring results & approvals",
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("Approvals, replies and results from your OpenSlash ring");
        channel.enableVibration(true);
        manager.createNotificationChannel(channel);

        Intent open = new Intent(ctx, MainActivity.class).setAction(OPEN_TASK)
                .setData(new Uri.Builder().scheme("openslash").authority("notification").appendPath(task).build())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("taskId", task);
        PendingIntent tap = PendingIntent.getActivity(ctx, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String t = type == null ? "" : type.toLowerCase();
        String k = kind == null ? "" : kind.toLowerCase();
        boolean approval = t.endsWith("_approval") || "approval_required".equals(t) || k.contains("approval");
        boolean question = "clarification".equals(t) || k.contains("clarif");
        boolean failed = t.equals("task_failed") || k.contains("fail") || k.contains("error");
        boolean done = t.endsWith("_sent") || t.equals("calendar_event") || t.equals("meeting_created") || t.equals("meeting_scheduled") || t.equals("order_placed")
                || t.equals("travel_booked") || t.equals("document_ready") || t.equals("task_completed");

        int tile = R.drawable.notif_tile_purple;
        int icon = R.drawable.ic_notif_ring_purple;
        if (t.contains("calendar")) { tile = R.drawable.notif_tile_blue; icon = R.drawable.ic_notif_ring_blue; }
        else if (t.contains("message") || t.contains("document")) { tile = R.drawable.notif_tile_purple; icon = R.drawable.ic_notif_ring_purple; }
        else if (t.contains("payment") || t.contains("purchase") || t.contains("order")) { tile = R.drawable.notif_tile_amber; icon = R.drawable.ic_notif_ring_amber; }
        else if (t.contains("travel")) { tile = R.drawable.notif_tile_blue; icon = R.drawable.ic_notif_ring_blue; }
        if (failed) { tile = R.drawable.notif_tile_red; icon = R.drawable.ic_notif_ring_red; }

        String chip = "";
        int chipBg = R.drawable.notif_chip_gray;
        int chipInk = 0xFF6B6B73;
        String primary = "Open";
        String meta = "OpenSlash Ring";
        if (approval) {
            chip = "Action required"; chipBg = R.drawable.notif_chip_amber; chipInk = 0xFFB45309;
            primary = "Approve"; meta = "OpenSlash Ring · Needs your approval";
        } else if (question) {
            chip = "Reply needed"; chipBg = R.drawable.notif_chip_amber; chipInk = 0xFFB45309;
            primary = "Answer"; meta = "OpenSlash Ring · Needs your reply";
        } else if (failed) {
            chip = "Needs attention"; chipBg = R.drawable.notif_chip_red; chipInk = 0xFFB23A2C;
            primary = "Open"; meta = "OpenSlash Ring · Needs attention";
        } else if (done) {
            chip = "Completed"; chipBg = R.drawable.notif_chip_green; chipInk = 0xFF1F8A4C;
            meta = "OpenSlash Ring · Completed";
        } else if (k.contains("cancel") || t.equals("task_cancelled")) {
            chip = "Cancelled"; chipBg = R.drawable.notif_chip_gray; chipInk = 0xFF6B6B73;
            primary = "Open"; meta = "OpenSlash Ring · Cancelled";
        }

        String note = body == null || body.trim().isEmpty() ? "Open OpenSlash for details." : body.trim();
        String expanded = note.length() > 360 ? note.substring(0, 359) + "…" : note;

        RemoteViews small = new RemoteViews(ctx.getPackageName(), R.layout.notif_card_small);
        RemoteViews large = new RemoteViews(ctx.getPackageName(), R.layout.notif_card_large);
        RemoteViews[] both = { small, large };
        for (RemoteViews rv : both) {
            rv.setTextViewText(R.id.notif_title, title);
            rv.setTextViewText(R.id.notif_meta, meta);
            rv.setImageViewResource(R.id.notif_icon, icon);
            rv.setInt(R.id.notif_tile, "setBackgroundResource", tile);
            if (chip.isEmpty()) {
                rv.setViewVisibility(R.id.notif_chip, View.GONE);
            } else {
                rv.setViewVisibility(R.id.notif_chip, View.VISIBLE);
                rv.setTextViewText(R.id.notif_chip, chip);
                rv.setInt(R.id.notif_chip, "setBackgroundResource", chipBg);
                rv.setTextColor(R.id.notif_chip, chipInk);
            }
        }
        large.setTextViewText(R.id.notif_body, expanded);
        large.setTextViewText(R.id.notif_primary, primary);
        large.setTextViewText(R.id.notif_secondary, approval ? "Reject" : "Dismiss");
        PendingIntent primaryTap = tap;
        if (approval && !task.isEmpty()) {
            Intent approve = new Intent(ctx, NotificationActionReceiver.class)
                    .setAction(NotificationActionReceiver.ACTION_APPROVE)
                    .putExtra("taskId", task);
            primaryTap = PendingIntent.getBroadcast(ctx, (task + ":approve").hashCode(), approve,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Intent reject = new Intent(ctx, NotificationActionReceiver.class)
                    .setAction(NotificationActionReceiver.ACTION_REJECT)
                    .putExtra("taskId", task);
            PendingIntent rejectTap = PendingIntent.getBroadcast(ctx, (task + ":reject").hashCode(), reject,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            large.setOnClickPendingIntent(R.id.notif_secondary, rejectTap);
        } else {
            Intent dismiss = new Intent(ctx, NotificationDismissReceiver.class)
                    .setAction(NotificationDismissReceiver.ACTION_DISMISS)
                    .putExtra("tag", task)
                    .putExtra("id", 4401);
            PendingIntent dismissTap = PendingIntent.getBroadcast(ctx,
                    (task + ":dismiss").hashCode(), dismiss,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            large.setOnClickPendingIntent(R.id.notif_secondary, dismissTap);
        }
        large.setOnClickPendingIntent(R.id.notif_primary, primaryTap);

        Notification alert = new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_status_slash)
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentTitle(title)
                .setContentText(note)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomContentView(small)
                .setCustomBigContentView(large)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build();
        manager.notify(task, 4401, alert);
    }
}
