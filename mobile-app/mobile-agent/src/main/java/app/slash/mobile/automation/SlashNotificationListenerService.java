package app.slash.mobile.automation;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Live notification capture + inline (RemoteInput) replies without opening
 * the chat app. Adapted from the DroidPod design (MIT):
 *
 *  - History capped at 200; replyable entries carry a reply_key bound to
 *    (notification key ~ conversation identity sha8(shortcut>room>title)).
 *  - Reply re-reads the LIVE notification first: gone → notification_gone,
 *    identity drift → notification_changed, sensitive app → blocked_app.
 *  - 60s duplicate guard (same message → same conversation) unless
 *    allow_duplicate; operation_id makes retries idempotent per caller
 *    (same id + different message → operation_id_conflict).
 *  - app_acknowledged = the app re-posted/removed its notification ≤2s.
 */
public class SlashNotificationListenerService extends NotificationListenerService {

    public static volatile SlashNotificationListenerService instance;

    private static final int HISTORY_CAP = 200;
    private static final long DUPLICATE_WINDOW_MS = 60_000;
    private static final long ACK_WAIT_MS = 2000;

    private static final class Entry {
        String key;
        String pkg = "";
        String title = "";
        String room = "";
        String text = "";
        long postedAt;
        boolean active;
        String replyKey;           // null when not replyable
        PendingIntent actionIntent;
        String remoteInputKey;
        String identity;           // sha8(pkg + conversation)
    }

    private final ArrayDeque<Entry> history = new ArrayDeque<>();
    private final Map<String, Entry> byKey = new ConcurrentHashMap<>();
    private final Map<String, Long> sentLog = new ConcurrentHashMap<>(); // identity+"\n"+message -> realtime ms
    private final Map<String, String> operationLog = new ConcurrentHashMap<>(); // callerScopedId -> fingerprint
    private final Map<String, String> operationResults = new ConcurrentHashMap<>();

    private volatile CountDownLatch ackLatch;
    private volatile String ackKey;
    private volatile String ackSignal;

    /** Caller identity injected by the transport (OAuth client id), per-process. */
    public volatile String callerId = "local";

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) record(sbn, false);
        } catch (Exception ignored) { }
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        super.onNotificationPosted(sbn);
        record(sbn, true);
        if (sbn != null && sbn.getKey() != null && sbn.getKey().equals(ackKey) && ackLatch != null) {
            ackSignal = "updated";
            ackLatch.countDown();
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        super.onNotificationRemoved(sbn);
        if (sbn == null) return;
        Entry e = byKey.get(sbn.getKey());
        if (e != null) e.active = false;
        if (sbn.getKey().equals(ackKey) && ackLatch != null) {
            ackSignal = "removed";
            ackLatch.countDown();
        }
    }

    private void record(StatusBarNotification sbn, boolean push) {
        if (sbn == null || sbn.getNotification() == null) return;
        Notification n = sbn.getNotification();
        Entry e = new Entry();
        e.key = sbn.getKey();
        e.pkg = sbn.getPackageName() != null ? sbn.getPackageName() : "";
        e.postedAt = sbn.getPostTime();
        e.active = true;

        Bundle extras = n.extras;
        e.title = safe(extras.getCharSequence(Notification.EXTRA_TITLE));
        e.text = safe(firstNonEmpty(
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
                extras.getCharSequence(Notification.EXTRA_TEXT)));
        e.room = safe(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        // MessagingStyle extras, parsed directly (the extract helper is not
        // in the public API surface on all levels): EXTRA_MESSAGES is a
        // Parcelable[] of Bundles {sender (Person), text, timestamp}.
        try {
            String shortcutId = null;
            try { shortcutId = n.getShortcutId(); } catch (Exception ignored) { }
            if (shortcutId != null && !shortcutId.isEmpty()) e.room = "s:" + shortcutId;
            Object rawMsgs = extras.get("android.messages");
            if (rawMsgs instanceof android.os.Parcelable[]) {
                android.os.Parcelable[] arr = (android.os.Parcelable[]) rawMsgs;
                if (arr.length > 0 && arr[arr.length - 1] instanceof Bundle) {
                    Bundle m = (Bundle) arr[arr.length - 1];
                    Object senderObj = m.get("sender");
                    String sender = "";
                    if (senderObj instanceof android.app.Person) {
                        CharSequence nm = ((android.app.Person) senderObj).getName();
                        sender = nm != null ? nm.toString().trim() : "";
                    } else if (senderObj != null) {
                        sender = senderObj.toString().trim();
                    }
                    String body = safe(m.getCharSequence("text"));
                    if (!sender.isEmpty()) e.title = sender;
                    if (!body.isEmpty()) e.text = body;
                }
            }
        } catch (Exception ignored) { }

        // First action with a RemoteInput + intent wins (chat inline reply).
        Entry reply = findReplyTarget(n);
        String conversation = !e.room.isEmpty() ? e.room : e.title;
        e.identity = sha8(e.pkg + "\n" + conversation);
        if (replyPkgGuard(e.pkg)) {
            // Sensitive apps: captured for guard text-matching elsewhere, but
            // never exposed/replyable through the agent surface.
            e.replyKey = null;
        } else if (reply != null) {
            e.actionIntent = reply.actionIntent;
            e.remoteInputKey = reply.remoteInputKey;
            e.replyKey = e.key + "~" + e.identity;
        }

        synchronized (history) {
            history.removeIf(h -> h.key.equals(e.key));
            history.addLast(e);
            while (history.size() > HISTORY_CAP) history.pollFirst();
        }
        byKey.put(e.key, e);
    }

    private static boolean replyPkgGuard(String pkg) {
        return SlashAccessibilityService.isSensitivePackage(pkg);
    }

    private Entry findReplyTarget(Notification n) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions) {
            if (a == null || a.actionIntent == null || a.getRemoteInputs() == null) continue;
            for (RemoteInput ri : a.getRemoteInputs()) {
                if (ri != null && ri.getResultKey() != null && !ri.getResultKey().isEmpty()) {
                    Entry e = new Entry();
                    e.actionIntent = a.actionIntent;
                    e.remoteInputKey = ri.getResultKey();
                    return e;
                }
            }
        }
        return null;
    }

    private static String firstNonEmpty(CharSequence... css) {
        for (CharSequence c : css) if (c != null && !c.toString().trim().isEmpty()) return c.toString();
        return "";
    }

    private static String safe(CharSequence cs) {
        if (cs == null) return "";
        String t = cs.toString().trim();
        return t.length() > 4000 ? t.substring(0, 4000) : t;
    }

    static String sha8(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) sb.append(String.format("%02x", d[i] & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "00000000";
        }
    }

    /** phone_notifications payload. Sensitive-app entries are excluded entirely. */
    public JSONObject listJson(String packageFilter, int limit, boolean onlyReplyable) {
        JSONObject out = new JSONObject();
        JSONArray arr = new JSONArray();
        List<Entry> snapshot;
        synchronized (history) { snapshot = new ArrayList<>(history); }
        // Re-read live state: prune reply targets whose notification is gone.
        Map<String, StatusBarNotification> live = new HashMap<>();
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) live.put(sbn.getKey(), sbn);
        } catch (Exception ignored) { }

        int count = 0;
        for (int i = snapshot.size() - 1; i >= 0 && count < limit; i--) {
            Entry e = snapshot.get(i);
            if (SlashAccessibilityService.isSensitivePackage(e.pkg)) continue;
            if (packageFilter != null && !packageFilter.isEmpty() && !e.pkg.contains(packageFilter)) continue;
            boolean isLive = live.containsKey(e.key);
            if (e.replyKey != null && !isLive) e.replyKey = null;
            // Only the latest entry per key offers a reply_key.
            if (e.replyKey != null) {
                for (int j = snapshot.size() - 1; j > i; j--) {
                    if (snapshot.get(j).key.equals(e.key)) { e.replyKey = null; break; }
                }
            }
            if (onlyReplyable && e.replyKey == null) continue;
            JSONObject o = new JSONObject();
            try {
                o.put("package", e.pkg);
                o.put("posted_at", e.postedAt);
                if (!e.title.isEmpty()) o.put("title", e.title);
                if (!e.room.isEmpty() && !e.room.startsWith("s:")) o.put("room", e.room);
                o.put("text", e.text);
                o.put("active", isLive);
                o.put("replyable", e.replyKey != null);
                if (e.replyKey != null) o.put("reply_key", e.replyKey);
            } catch (Exception ignored) { }
            arr.put(o);
            count++;
        }
        try {
            out.put("count", count);
            out.put("notifications", arr);
        } catch (Exception ignored) { }
        return out;
    }

    /**
     * phone_reply_notification. Returns the ActionOutcome verdict fields as
     * JSON (outcome/error_code/hint + app_acknowledged on success).
     */
    public synchronized JSONObject reply(String replyKey, String message, String operationId, boolean allowDuplicate) {
        JSONObject out = new JSONObject();
        try {
            if (replyKey == null || replyKey.isEmpty() || message == null || message.isEmpty()) {
                return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_INVALID_ARGS, "reply_key and message are required.");
            }
            int tilde = replyKey.lastIndexOf('~');
            if (tilde <= 0) {
                return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_INVALID_ARGS, "Malformed reply_key; re-read phone_notifications.");
            }
            String sbnKey = replyKey.substring(0, tilde);
            String identity = replyKey.substring(tilde + 1);

            // operation_id idempotency (scoped to caller, one message per id).
            String opKey = null;
            String fingerprint = sha8(replyKey) + sha8(message);
            if (operationId != null && !operationId.isEmpty()) {
                opKey = (callerId == null ? "" : callerId) + ":" + operationId;
                String seen = operationLog.get(opKey);
                if (seen != null) {
                    if (!seen.equals(fingerprint)) {
                        return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_OPERATION_CONFLICT,
                                "This operation_id was already used for a different message. Use a fresh id per message.");
                    }
                    String prior = operationResults.get(opKey);
                    if (prior != null) {
                        JSONObject replay = new JSONObject(prior);
                        replay.put("duplicate_operation", true);
                        return replay;
                    }
                    return verdict(out, ActionOutcome.UNKNOWN, "in_flight", "This operation is already in flight; inspect notifications before retrying.");
                }
                operationLog.put(opKey, fingerprint);
            }

            JSONObject result = doReply(sbnKey, identity, message, allowDuplicate);
            if (opKey != null) {
                String outcome = result.optString("outcome", "");
                if (ActionOutcome.NOT_SENT.equals(outcome)) {
                    operationLog.remove(opKey); // genuine retry allowed
                } else {
                    operationResults.put(opKey, result.toString());
                }
            }
            return result;
        } catch (Exception e) {
            return verdict(out, ActionOutcome.UNKNOWN, ActionOutcome.ERR_INTERNAL, "Reply failed ambiguously: " + e);
        }
    }

    private JSONObject doReply(String sbnKey, String identity, String message, boolean allowDuplicate) throws Exception {
        JSONObject out = new JSONObject();
        StatusBarNotification live = null;
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) {
                if (sbn.getKey().equals(sbnKey)) { live = sbn; break; }
            }
        } catch (Exception ignored) { }
        if (live == null) {
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_NOTIFICATION_GONE,
                    "That notification is gone. Re-read phone_notifications and verify the conversation.");
        }
        String pkg = live.getPackageName() != null ? live.getPackageName() : "";
        if (SlashAccessibilityService.isSensitivePackage(pkg)) {
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_BLOCKED_APP, "That app is protected; reply locally.");
        }
        Entry target = findReplyTarget(live.getNotification());
        if (target == null) {
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_NOT_REPLYABLE,
                    "That notification offers no inline reply (open the app instead).");
        }
        // Conversation identity drift check.
        Bundle extras = live.getNotification().extras;
        String room = safe(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        String title = safe(extras.getCharSequence(Notification.EXTRA_TITLE));
        String conversation = !room.isEmpty() ? room : title;
        String currentIdentity = sha8(pkg + "\n" + conversation);
        // Shortcut-based identities (s:…) intentionally skip the title drift
        // check: titles change as new messages arrive under a stable shortcut.
        boolean shortcutBound = false;
        Entry recorded = byKey.get(sbnKey);
        if (recorded != null && recorded.room != null && recorded.room.startsWith("s:")) shortcutBound = true;
        if (!shortcutBound && !currentIdentity.equals(identity)) {
            out.put("current_room", room);
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_NOTIFICATION_CHANGED,
                    "The conversation behind this notification changed. Verify with phone_notifications before replying.");
        }

        String dupKey = identity + "\n" + message;
        long nowMs = android.os.SystemClock.elapsedRealtime();
        Long lastSent = sentLog.get(dupKey);
        if (!allowDuplicate && lastSent != null && nowMs - lastSent < DUPLICATE_WINDOW_MS) {
            out.put("seconds_ago", (nowMs - lastSent) / 1000);
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_DUPLICATE,
                    "Same message sent to this conversation <60s ago. Pass allow_duplicate only if the user truly wants a repeat.");
        }

        // Rebuild from the LIVE action so a stale recorded intent is never used.
        Notification.Action act = findReplyAction(live.getNotification());
        if (act == null || act.getRemoteInputs() == null || act.getRemoteInputs().length == 0) {
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_NOT_REPLYABLE, "No reply action on the live notification.");
        }
        // Canonical RemoteInput reply: fill EVERY result key with the message
        // (some apps read a specific key), then send the action's PendingIntent.
        Intent fill = new Intent();
        Bundle results = new Bundle();
        for (RemoteInput ri : act.getRemoteInputs()) {
            if (ri.getResultKey() != null) results.putCharSequence(ri.getResultKey(), message);
        }
        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
        RemoteInput.addResultsToIntent(act.getRemoteInputs(), fill, results);

        ackLatch = new CountDownLatch(1);
        ackKey = sbnKey;
        ackSignal = null;
        try {
            act.actionIntent.send(this, 0, fill);
        } catch (PendingIntent.CanceledException e) {
            Entry dead = byKey.get(sbnKey);
            if (dead != null) dead.replyKey = null;
            return verdict(out, ActionOutcome.NOT_SENT, ActionOutcome.ERR_NOTIFICATION_GONE,
                    "The reply intent was cancelled; the notification changed underneath us.");
        }
        sentLog.put(dupKey, nowMs);
        boolean acked = ackLatch.await(ACK_WAIT_MS, TimeUnit.MILLISECONDS);
        out.put("package", pkg);
        if (!title.isEmpty()) out.put("title", title);
        if (!room.isEmpty()) out.put("room", room);
        out.put("outcome", ActionOutcome.SENT);
        out.put("app_acknowledged", acked);
        if (ackSignal != null) out.put("ack_signal", ackSignal);
        return out;
    }

    private Notification.Action findReplyAction(Notification n) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions) {
            if (a != null && a.actionIntent != null && a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) return a;
        }
        return null;
    }

    private JSONObject verdict(JSONObject out, String outcome, String code, String hint) {
        try {
            out.put("outcome", outcome);
            if (code != null) out.put("error_code", code);
            if (hint != null) out.put("hint", hint);
        } catch (Exception ignored) { }
        return out;
    }
}
