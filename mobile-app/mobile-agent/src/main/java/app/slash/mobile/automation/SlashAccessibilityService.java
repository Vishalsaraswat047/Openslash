package app.slash.mobile.automation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Accessibility executor implementing the DroidPod phone_* semantics:
 * compact screen tree, generation-scoped node_ids (stale_node on reuse),
 * exactly-once input under a one-at-a-time lock, settled-tree returns,
 * ambiguous_selector instead of guessing, screenshot fallback (API 30+),
 * and a Sensitive App Guard for banking/auth/password apps.
 *
 * Adapted from the DroidPod design (MIT). See docs/OPENMES_MOBILE_DROIDPOD.md.
 */
public class SlashAccessibilityService extends AccessibilityService {

    public static volatile SlashAccessibilityService instance;

    private static final int MAX_VISIT = 800;
    private static final int MAX_DEPTH = 30;
    private static final long SLOW_ACTION_MS = 2000;

    private final ReentrantLock inputLock = new ReentrantLock();
    private volatile String busyWith;
    private volatile long lastEventMs;
    private volatile ScreenSnapshot latest;
    private final ArrayDeque<String> lastActions = new ArrayDeque<>();

    // Sensitive App Guard: exact packages + "stem." prefixes (com.venmo ≠ com.venmoney).
    private static final Set<String> SENSITIVE_PREFIXES = new HashSet<>(Arrays.asList(
            "com.chase", "com.bankofamerica", "com.wellsfargo", "com.citi", "com.coinbase",
            "com.binance", "com.paypal", "com.venmo", "com.cashapp", "com.revolut", "com.wise",
            "com.x8bitbitwarden", "com.bitwarden", "com.onepassword", "com.lastpass",
            "com.dashlane", "org.liberty.android.keepass", "com.google.android.apps.authenticator",
            "com.authy.storage.tokens", "com.duo", "com.aegis", "com.yubico", "com.kakao.toss",
            "com.kakaobank", "com.kakao.pay", "io.metamask"));
    private static final Set<String> SENSITIVE_EXACT = new HashSet<>(Arrays.asList(
            "com.google.android.apps.walletnfcrel", "com.samsung.android.spay",
            "com.kb.mobile", "org.android.payment"));

    public static boolean isSensitivePackage(String pkg) {
        if (pkg == null) return false;
        if (SENSITIVE_EXACT.contains(pkg)) return true;
        for (String p : SENSITIVE_PREFIXES) {
            if (pkg.equals(p) || pkg.startsWith(p + ".")) return true;
        }
        return false;
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        lastEventMs = SystemClock.uptimeMillis();
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    // ── generation-scoped node ids (persisted blocks of 500, wrap at 100k) ──
    private synchronized int nextGeneration() {
        SharedPreferences p = getSharedPreferences("slash_phone_agent", MODE_PRIVATE);
        int base = p.getInt("gen_base", 1);
        int used = p.getInt("gen_used", 0);
        if (used >= 500) { base += 500; used = 0; if (base >= 100000) base = 1; }
        p.edit().putInt("gen_base", base).putInt("gen_used", used + 1).apply();
        return base;
    }

    // ── capture ──────────────────────────────────────────────────────────────
    public synchronized ScreenSnapshot capture() {
        ScreenSnapshot snap = new ScreenSnapshot();
        snap.generation = nextGeneration();
        snap.screenOn = isScreenOn();
        snap.locked = isLocked();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) { latest = snap; return snap; }
        snap.foregroundPackage = root.getPackageName() != null ? root.getPackageName().toString() : "";

        // Windows line (active app window + system windows).
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                Rect b = new Rect();
                w.getBoundsInScreen(b);
                String type = w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION ? "app"
                        : w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM ? "system" : "other";
                StringBuilder line = new StringBuilder();
                line.append(type).append(' ');
                if (w.getTitle() != null) line.append('"').append(w.getTitle()).append("\" ");
                line.append('[').append(b.left).append(',').append(b.top).append(',')
                    .append(b.right).append(',').append(b.bottom).append(']');
                if (w.isActive()) line.append(" active");
                snap.windows.add(line.toString());
            }
        } catch (Exception ignored) { }

        if (isSensitivePackage(snap.foregroundPackage)) {
            snap.nodes.clear();
            latest = snap;
            return snap; // caller renders error=blocked_app
        }

        Queue<AccessibilityNodeInfo> q = new ArrayDeque<>();
        Queue<Integer> depths = new ArrayDeque<>();
        q.add(root);
        depths.add(0);
        int visited = 0;
        int index = 0;
        while (!q.isEmpty() && visited < MAX_VISIT && index < 999) {
            AccessibilityNodeInfo node = q.poll();
            int depth = depths.poll();
            visited++;
            ScreenSnapshot.NodeSnap s = describe(node);
            if (s != null) {
                index++;
                s.id = snap.generation * 1000 + index;
                snap.nodes.add(s);
            }
            if (depth < MAX_DEPTH) {
                for (int i = 0; i < node.getChildCount(); i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) { q.add(child); depths.add(depth + 1); }
                }
            }
        }
        snap.truncated = visited >= MAX_VISIT;
        latest = snap;
        return snap;
    }

    private ScreenSnapshot.NodeSnap describe(AccessibilityNodeInfo node) {
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        if (b.width() <= 0 || b.height() <= 0) return null;
        ScreenSnapshot.NodeSnap s = new ScreenSnapshot.NodeSnap();
        s.node = node;
        s.bounds.set(b);
        s.cls = node.getClassName() != null ? ScreenSnapshot.shortClass(node.getClassName().toString()) : "";
        boolean password = node.isPassword();
        s.password = password;
        s.text = password ? "" : safe(node.getText());
        s.desc = safe(node.getContentDescription());
        try { s.hint = safe(node.getHintText()); } catch (Exception ignored) { }
        String rid = null;
        try { rid = node.getViewIdResourceName(); } catch (Exception ignored) { }
        s.resId = rid != null ? rid : "";
        s.flags.clear();
        if (node.isClickable()) s.flags.add("click");
        if (node.isLongClickable()) s.flags.add("long");
        if (node.isScrollable()) s.flags.add("scroll");
        if (node.isEditable()) s.flags.add("edit");
        if (node.isFocused()) s.flags.add("focus");
        if (node.isChecked()) s.flags.add("checked");
        if (!node.isEnabled()) s.flags.add("disabled");
        if (node.isSelected()) s.flags.add("selected");
        // Keep only nodes worth an agent's tokens: labeled or interactive.
        boolean keep = !s.text.isEmpty() || !s.desc.isEmpty() || node.isClickable()
                || node.isScrollable() || node.isEditable() || node.isFocused();
        if (!keep) return null;
        s.fingerprint = s.cls + "|" + s.resId + "|" + b.left + "," + b.top + "," + b.right + "," + b.bottom;
        return s;
    }

    private static String safe(CharSequence cs) {
        if (cs == null) return "";
        String t = cs.toString().trim().replaceAll("\\s+", " ");
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    private boolean isScreenOn() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isInteractive();
    }

    private boolean isLocked() {
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    /** Revalidate a cached node against the live tree; null ⇒ stale. */
    private AccessibilityNodeInfo resolveLive(ScreenSnapshot.NodeSnap s) {
        if (s == null || s.node == null) return null;
        try {
            AccessibilityNodeInfo n = s.node;
            if (!n.refresh()) return null;
            if (!n.isVisibleToUser()) return null;
            String cls = n.getClassName() != null ? ScreenSnapshot.shortClass(n.getClassName().toString()) : "";
            if (!cls.equals(s.cls)) return null;
            return n;
        } catch (Exception e) {
            return null;
        }
    }

    // ── settle + finish ──────────────────────────────────────────────────────
    private void settle() {
        long deadline = SystemClock.uptimeMillis() + 1400;
        while (SystemClock.uptimeMillis() < deadline) {
            long quiet = SystemClock.uptimeMillis() - lastEventMs;
            if (quiet >= 280) break;
            try { Thread.sleep(60); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
    }

    private ActionOutcome finish(String beforePkg, ActionOutcome out) {
        if (ActionOutcome.SENT.equals(out.outcome)) {
            settle();
            ScreenSnapshot snap = capture();
            if (isSensitivePackage(snap.foregroundPackage)) {
                out.with("error", "blocked_app");
                out.screenText = "screen: package=" + snap.foregroundPackage + " error=blocked_app nodes=0";
            } else {
                out.screenText = snap.render();
            }
            if (beforePkg != null && !beforePkg.equals(snap.foregroundPackage)) {
                out.with("app_changed", true);
            }
        } else if (out.screenText == null) {
            ScreenSnapshot snap = capture();
            if (!isSensitivePackage(snap.foregroundPackage)) out.screenText = snap.render();
        }
        return out;
    }

    private void journal(String tool, ActionOutcome out) {
        synchronized (lastActions) {
            String entry = tool + ":" + out.outcome + (out.errorCode != null ? "/" + out.errorCode : "");
            lastActions.addLast(entry);
            while (lastActions.size() > 5) lastActions.pollFirst();
        }
    }

    public JSONArray lastActionsJson() {
        JSONArray a = new JSONArray();
        synchronized (lastActions) {
            for (String s : lastActions) a.put(s);
        }
        return a;
    }

    private interface InputTask { ActionOutcome run(); }

    /** One input at a time; concurrent input is refused immediately (busy). */
    private ActionOutcome runInput(String tool, InputTask task) {
        if (!inputLock.tryLock()) {
            ActionOutcome o = ActionOutcome.notSent(ActionOutcome.ERR_BUSY,
                    "Another input (" + busyWith + ") is still running. Wait for it, then re-observe.");
            journal(tool, o);
            return o;
        }
        busyWith = tool;
        try {
            if (isLocked()) {
                ActionOutcome o = ActionOutcome.notSent(ActionOutcome.ERR_DEVICE_LOCKED,
                        "The phone is locked. Ask the user to unlock it locally.");
                journal(tool, o);
                return o;
            }
            String before = latest != null ? latest.foregroundPackage : "";
            ActionOutcome out = task.run();
            out = finish(before, out);
            journal(tool, out);
            return out;
        } catch (Exception e) {
            ActionOutcome o = ActionOutcome.unknown(ActionOutcome.ERR_INTERNAL, "Internal error: " + e);
            journal(tool, o);
            return o;
        } finally {
            busyWith = null;
            inputLock.unlock();
        }
    }

    // ── selectors ────────────────────────────────────────────────────────────
    private static final class Pick {
        ScreenSnapshot.NodeSnap node;
        ActionOutcome error;
    }

    private Pick pickByText(String text, boolean exact) {
        Pick p = new Pick();
        ScreenSnapshot snap = capture();
        List<ScreenSnapshot.NodeSnap> hits = new ArrayList<>();
        for (ScreenSnapshot.NodeSnap n : snap.nodes) {
            // Match visible text, content-description OR hint: icon buttons
            // (e.g. WhatsApp "Send") carry their label only in desc, and
            // search fields (Amazon home) often carry it only as a hint.
            String needle = text.toLowerCase();
            boolean m = exact
                    ? (n.text.equals(text) || n.desc.equals(text) || n.hint.equals(text))
                    : (n.text.toLowerCase().contains(needle)
                       || n.desc.toLowerCase().contains(needle)
                       || n.hint.toLowerCase().contains(needle));
            if (m) hits.add(n);
        }
        if (hits.isEmpty()) {
            p.error = ActionOutcome.notSent(ActionOutcome.ERR_NO_MATCH, "No visible element matches \"" + text + "\". Re-read the tree.");
            return p;
        }
        if (hits.size() > 1) {
            // Rank instead of blindly refusing: an editable field beats a
            // clickable bar, which beats a small non-clickable label; a wide
            // search bar beats its mic/lens icon siblings. Only a true tie
            // stays ambiguous (protects e.g. two identical "Send" buttons).
            ScreenSnapshot.NodeSnap best = null;
            int bestScore = -1, secondScore = -1;
            String needle = text.toLowerCase();
            for (ScreenSnapshot.NodeSnap h : hits) {
                int score = 0;
                if (h.flags.contains("edit")) score += 100;
                if (h.flags.contains("click")) score += 10;
                String[] fields = {h.text, h.desc, h.hint};
                for (String f : fields) {
                    String low = f.toLowerCase();
                    if (low.equals(needle)) score += 50;
                    else if (low.startsWith(needle)) score += 20;
                    else if (low.contains(needle)) score += 5;
                }
                score += Math.min(30, h.bounds.width() / 40);
                if (score > bestScore) { secondScore = bestScore; bestScore = score; best = h; }
                else if (score > secondScore) { secondScore = score; }
            }
            if (best != null && bestScore > secondScore) { p.node = best; return p; }
            p.error = ActionOutcome.notSent(ActionOutcome.ERR_AMBIGUOUS,
                    hits.size() + " elements match \"" + text + "\". Disambiguate with node_id/res_id from candidates:");
            JSONArray cands = new JSONArray();
            for (ScreenSnapshot.NodeSnap h : hits) {
                JSONObject c = new JSONObject();
                try {
                    c.put("node_id", h.id); c.put("text", h.text); c.put("cls", h.cls);
                    c.put("bounds", new JSONArray(Arrays.asList(h.bounds.left, h.bounds.top, h.bounds.right, h.bounds.bottom)));
                } catch (Exception ignored) { }
                cands.put(c);
            }
            p.error.with("candidates", cands);
            return p;
        }
        p.node = hits.get(0);
        return p;
    }

    private Pick pickByResId(String resId) {
        Pick p = new Pick();
        ScreenSnapshot snap = capture();
        List<ScreenSnapshot.NodeSnap> hits = new ArrayList<>();
        for (ScreenSnapshot.NodeSnap n : snap.nodes) {
            if (n.resId.equals(resId) || n.resId.endsWith("/" + resId) || n.resId.endsWith(":id/" + resId)) hits.add(n);
        }
        if (hits.isEmpty()) {
            p.error = ActionOutcome.notSent(ActionOutcome.ERR_NO_MATCH, "No element with res_id #" + resId + " on screen.");
            return p;
        }
        if (hits.size() > 1) {
            p.error = ActionOutcome.notSent(ActionOutcome.ERR_AMBIGUOUS, hits.size() + " elements share #" + resId + "; use node_id.");
            return p;
        }
        p.node = hits.get(0);
        return p;
    }

    private ActionOutcome staleError() {
        return ActionOutcome.notSent(ActionOutcome.ERR_STALE_NODE,
                "That node_id is from an older screen. Use the fresh tree attached to this result.");
    }

    // ── actions ──────────────────────────────────────────────────────────────
    public ActionOutcome click(Integer nodeId, String text, String resId, Integer x, Integer y, boolean longClick) {
        return runInput("phone_click", () -> {
            ScreenSnapshot snap = capture();
            ScreenSnapshot.NodeSnap target;
            if (nodeId != null) {
                target = snap.byId(nodeId);
                // Fresh capture: an id from any older generation simply is not
                // in this snapshot (ids embed gen*1000+idx) ⇒ stale.
                if (target == null) return staleError();
            } else if (text != null) {
                Pick p = pickByText(text, false);
                if (p.error != null) return p.error;
                target = p.node;
            } else if (resId != null) {
                Pick p = pickByResId(resId);
                if (p.error != null) return p.error;
                target = p.node;
            } else if (x != null && y != null) {
                return tapGesture(x, y, longClick);
            } else {
                return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS, "phone_click needs node_id, text, res_id, or x+y.");
            }
            AccessibilityNodeInfo live = resolveLive(target);
            if (live == null) return staleError();
            if (!live.isEnabled()) return ActionOutcome.notSent("node_disabled", "That element is disabled.");
            return clickNode(live, target, longClick);
        });
    }

    private ActionOutcome clickNode(AccessibilityNodeInfo node, ScreenSnapshot.NodeSnap snap, boolean longClick) {
        AccessibilityNodeInfo cur = node;
        int climbs = 0;
        while (cur != null && !cur.isClickable() && climbs++ < 6) cur = cur.getParent();
        long t0 = SystemClock.uptimeMillis();
        boolean acted;
        if (cur != null) {
            acted = cur.performAction(longClick ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK);
        } else {
            acted = false;
        }
        long dt = SystemClock.uptimeMillis() - t0;
        if (acted) return ActionOutcome.sent().with("method", "accessibility_action");
        if (dt > SLOW_ACTION_MS) {
            return ActionOutcome.unknown(ActionOutcome.ERR_ACTION_TIMEOUT,
                    "The click action was refused slowly (>2s); it may still have landed. Inspect the screen before retrying.");
        }
        // Gesture fallback at the node center.
        Rect b = new Rect(); node.getBoundsInScreen(b);
        ActionOutcome g = tapGesture((b.left + b.right) / 2, (b.top + b.bottom) / 2, longClick);
        if (ActionOutcome.SENT.equals(g.outcome)) g.with("method", "gesture_bounds_fallback");
        return g;
    }

    private ActionOutcome tapGesture(int x, int y, boolean longClick) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, longClick ? 600 : 80);
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> result = new AtomicReference<>("cancelled");
        boolean dispatched = dispatchGesture(gd, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { result.set("completed"); latch.countDown(); }
            @Override public void onCancelled(GestureDescription d) { result.set("cancelled"); latch.countDown(); }
        }, null);
        if (!dispatched) return ActionOutcome.notSent(ActionOutcome.ERR_GESTURE_REJECTED, "The gesture was not dispatched.");
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) {
                return ActionOutcome.unknown(ActionOutcome.ERR_ACTION_TIMEOUT, "Gesture outcome unknown (no callback in 3s). Inspect the screen; do not resend.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ActionOutcome.unknown(ActionOutcome.ERR_GESTURE_CANCELLED, "Interrupted awaiting gesture.");
        }
        if ("completed".equals(result.get())) return ActionOutcome.sent().with("method", "gesture_xy");
        return ActionOutcome.unknown(ActionOutcome.ERR_GESTURE_CANCELLED, "Gesture was cancelled; it may have partially landed. Inspect the screen.");
    }

    public ActionOutcome typeText(Integer nodeId, String text, boolean append, boolean submit) {
        return runInput("phone_type", () -> {
            ScreenSnapshot snap = capture();
            ScreenSnapshot.NodeSnap target = null;
            if (nodeId != null) {
                target = snap.byId(nodeId);
                if (target == null) return staleError();
            } else {
                for (ScreenSnapshot.NodeSnap n : snap.nodes) if (n.flags.contains("edit") && n.flags.contains("focus")) { target = n; break; }
                if (target == null) {
                    return ActionOutcome.notSent(ActionOutcome.ERR_NO_FOCUSED,
                            "Type needs a focused field or an explicit node_id. Tap the field first.");
                }
            }
            AccessibilityNodeInfo live = resolveLive(target);
            if (live == null) return staleError();
            if (!live.isEditable()) return ActionOutcome.notSent(ActionOutcome.ERR_NOT_EDITABLE, "That element does not accept text.");
            String before = live.getText() != null ? live.getText().toString() : "";
            boolean typed = false;
            boolean submitOnly = text == null || text.isEmpty();
            if (!submitOnly) {
                String value = append ? before + text : text;
                Bundle args = new Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
                typed = live.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                if (!typed) {
                    return ActionOutcome.notSent("set_text_failed", "Could not set text on that field (some fields need IME input). Value unchanged.");
                }
            }
            ActionOutcome out = submitOnly
                    ? ActionOutcome.sent()
                    : ActionOutcome.sent().with("value_before", before.length() > 2000 ? before.substring(0, 2000) : before);
            if (submit) {
                boolean ok = false;
                // No public ACTION_IME_ENTER on AccessibilityNodeInfo in the
                // framework API (it lives in AndroidX compat). Resolve it
                // reflectively where present; otherwise soft-fail honestly.
                try {
                    java.lang.reflect.Field f = AccessibilityNodeInfo.class.getField("ACTION_IME_ENTER");
                    ok = live.performAction(f.getInt(null));
                } catch (Exception ignored) { }
                if (ok) {
                    out.with("submit_sent", true).with("submit_method", "ime_action");
                } else if (submitOnly) {
                    return ActionOutcome.notSent("no_ime_action", "That field has no IME enter action; tap the app's button instead.");
                } else {
                    out.with("submit_sent", false).with("submit_reason", "no_ime_action");
                }
            }
            return out;
        });
    }

    public ActionOutcome scroll(String direction, Integer nodeId, String untilText, boolean exact, int maxScrolls) {
        return runInput("phone_scroll", () -> {
            int dirAction;
            switch (direction == null ? "down" : direction.toLowerCase()) {
                case "up": dirAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD; break;
                // Framework exposes only FORWARD/BACKWARD (layout-direction
                // aware); horizontal containers map right→FORWARD, left→BACKWARD.
                case "left": dirAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD; break;
                case "right": dirAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD; break;
                default: dirAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD; break;
            }
            int done = 0;
            boolean found = untilText == null;
            long deadline = SystemClock.uptimeMillis() + 12000;
            while (true) {
                ScreenSnapshot snap = capture();
                if (untilText != null) {
                    for (ScreenSnapshot.NodeSnap n : snap.nodes) {
                        if (exact ? n.text.equals(untilText) : n.text.toLowerCase().contains(untilText.toLowerCase())) { found = true; break; }
                    }
                    if (found) break;
                }
                if (done >= maxScrolls || SystemClock.uptimeMillis() > deadline) break;
                AccessibilityNodeInfo scrollable = null;
                if (nodeId != null) {
                    ScreenSnapshot.NodeSnap s = snap.byId(nodeId);
                    if (s == null) return staleError();
                    scrollable = resolveLive(s);
                    if (scrollable == null) return staleError();
                } else {
                    for (ScreenSnapshot.NodeSnap n : snap.nodes) {
                        if (n.flags.contains("scroll")) { scrollable = resolveLive(n); if (scrollable != null) break; }
                    }
                }
                if (scrollable == null) {
                    return done == 0
                            ? ActionOutcome.notSent(ActionOutcome.ERR_NOT_SCROLLABLE, "No scrollable area on this screen.")
                            : ActionOutcome.sent().with("scrolls", done);
                }
                boolean moved = scrollable.performAction(dirAction);
                if (!moved) break;
                done++;
                settle();
            }
            ActionOutcome out = ActionOutcome.sent()
                    .with("scrolls", done)
                    .with("found", found);
            if (untilText != null) out.with("matched", untilText);
            if (done == 0 && !found) {
                return ActionOutcome.notSent("reached_end", "Nothing scrolled and the target text was not found.")
                        .with("scrolls", 0).with("found", false);
            }
            if (done >= maxScrolls) out.with("max_scrolls_reached", true);
            return out;
        });
    }

    public ActionOutcome globalAction(String action) {
        return runInput("phone_global_action", () -> {
            int code;
            switch (action == null ? "" : action) {
                case "back": code = GLOBAL_ACTION_BACK; break;
                case "home": code = GLOBAL_ACTION_HOME; break;
                case "recents": code = GLOBAL_ACTION_RECENTS; break;
                case "notifications": code = GLOBAL_ACTION_NOTIFICATIONS; break;
                case "wake": {
                    try {
                        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                        if (pm != null) {
                            @SuppressWarnings("deprecation")
                            PowerManager.WakeLock wl = pm.newWakeLock(
                                    PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                                    "slash:phone-wake");
                            wl.acquire(1500);
                            wl.release();
                        }
                    } catch (Exception ignored) { }
                    return ActionOutcome.sent()
                            .with("screen_on", isScreenOn())
                            .with("is_locked", isLocked());
                }
                default:
                    return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS, "action must be back|home|recents|notifications|wake");
            }
            boolean ok = performGlobalAction(code);
            return ok ? ActionOutcome.sent() : ActionOutcome.unknown("global_action_failed", "Global action '" + action + "' was refused; inspect the screen.");
        });
    }

    public ActionOutcome waitFor(String text, String textGone, boolean exact, String pkg, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + Math.min(Math.max(timeoutMs, 0), 10000);
        long t0 = SystemClock.uptimeMillis();
        boolean matched = false;
        while (true) {
            ScreenSnapshot snap = capture();
            boolean textOk = text == null;
            boolean goneOk = textGone == null;
            boolean pkgOk = pkg == null;
            for (ScreenSnapshot.NodeSnap n : snap.nodes) {
                if (!textOk && (exact ? n.text.equals(text) : n.text.toLowerCase().contains(text.toLowerCase()))) textOk = true;
                if (!goneOk && (exact ? n.text.equals(textGone) : n.text.toLowerCase().contains(textGone.toLowerCase()))) goneOk = false;
            }
            if (pkg != null) pkgOk = pkg.equals(snap.foregroundPackage);
            matched = textOk && goneOk && pkgOk;
            if (matched) break;
            if (SystemClock.uptimeMillis() >= deadline) break;
            try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        ActionOutcome out = ActionOutcome.sent()
                .with("matched", matched)
                .with("waited_ms", SystemClock.uptimeMillis() - t0);
        if (!matched) out.with("budget_exhausted", true);
        ScreenSnapshot snap = capture();
        out.screenText = isSensitivePackage(snap.foregroundPackage)
                ? "screen: package=" + snap.foregroundPackage + " error=blocked_app nodes=0"
                : snap.render();
        return out;
    }

    /** Screenshot JPEG bytes (API 30+); null + error outcome otherwise. */
    public byte[] takeScreenshotJpeg(int quality, AtomicReference<ActionOutcome> errorOut) {
        if (Build.VERSION.SDK_INT < 30) {
            errorOut.set(ActionOutcome.notSent("unsupported", "Screenshots need Android 11 (API 30)+."));
            return null;
        }
        ScreenSnapshot snap = capture();
        if (isSensitivePackage(snap.foregroundPackage)) {
            errorOut.set(ActionOutcome.notSent(ActionOutcome.ERR_BLOCKED_APP, "Sensitive app on screen; screenshot refused."));
            return null;
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<byte[]> bytes = new AtomicReference<>();
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, Executors.newSingleThreadExecutor(), new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult result) {
                    HardwareBuffer hb = result.getHardwareBuffer();
                    try {
                        Bitmap bmp = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                        if (bmp != null) {
                            Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            copy.compress(Bitmap.CompressFormat.JPEG, Math.min(Math.max(quality, 30), 95), bos);
                            bytes.set(bos.toByteArray());
                        }
                    } catch (Exception e) {
                        errorOut.set(ActionOutcome.notSent("screenshot_failed", e.toString()));
                    } finally {
                        try { hb.close(); } catch (Exception ignored) { }
                        latch.countDown();
                    }
                }
                @Override public void onFailure(int errorCode) {
                    errorOut.set(ActionOutcome.notSent("screenshot_failed", "takeScreenshot failed: " + errorCode));
                    latch.countDown();
                }
            });
        } catch (Exception e) {
            errorOut.set(ActionOutcome.notSent("screenshot_failed", e.toString()));
            return null;
        }
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                errorOut.set(ActionOutcome.notSent("screenshot_timeout", "Screenshot timed out."));
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return bytes.get();
    }

    // ── status / apps ────────────────────────────────────────────────────────
    public JSONObject statusJson() {
        ScreenSnapshot snap = latest != null ? latest : capture();
        JSONObject o = new JSONObject();
        try {
            o.put("screen_on", isScreenOn());
            o.put("is_locked", isLocked());
            o.put("foreground_package", snap.foregroundPackage);
            o.put("accessibility_enabled", true);
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            o.put("battery_optimization_ignored", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()));
            o.put("sensitive_guard", true);
            o.put("microphone_granted",
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED);
            try {
                String vis = android.provider.Settings.Secure.getString(getContentResolver(),
                        "voice_interaction_service");
                o.put("assistant_is_default", vis != null && vis.contains(getPackageName()));
                o.put("assistant_service", vis == null ? "" : vis);
            } catch (Exception ignored) {
                o.put("assistant_is_default", false);
            }
            o.put("speech_provider", "android");
            try {
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                o.put("post_notifications_granted", nm != null && nm.areNotificationsEnabled());
            } catch (Exception ignored) { }
            o.put("device_model", android.os.Build.MODEL);
            o.put("android_version", android.os.Build.VERSION.RELEASE);
            o.put("sdk", android.os.Build.VERSION.SDK_INT);
            // Battery level from the sticky ACTION_BATTERY_CHANGED broadcast.
            try {
                android.content.Intent batt = registerReceiver(null,
                        new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                if (batt != null) {
                    int level = batt.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                    int scale = batt.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                    if (level >= 0 && scale > 0) o.put("battery_level_pct", (int) Math.round(level * 100.0 / scale));
                    o.put("battery_charging", batt.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0);
                }
            } catch (Exception ignored) { }
            try {
                android.os.StatFs stat = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
                o.put("storage_free_mb", stat.getAvailableBytes() / (1024 * 1024));
            } catch (Exception ignored) { }
            o.put("sensitive_app_active", isSensitivePackage(snap.foregroundPackage));
            o.put("busy_with", busyWith == null ? JSONObject.NULL : busyWith);
            o.put("last_actions", lastActionsJson());
            JSONArray issues = new JSONArray();
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                JSONObject i = new JSONObject();
                i.put("code", "battery_optimization");
                i.put("user_action", "Exempt this app from battery optimization so the service survives.");
                issues.put(i);
            }
            o.put("issues", issues);
        } catch (Exception ignored) { }
        return o;
    }

    public List<String[]> launchableApps() {
        PackageManager pm = getPackageManager();
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<String[]> out = new ArrayList<>();
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(intent, 0)) {
            String label = ri.loadLabel(pm).toString();
            String pkg = ri.activityInfo.packageName;
            out.add(new String[]{label, pkg});
        }
        out.sort((a, b) -> a[0].compareToIgnoreCase(b[0]));
        return out;
    }

    /** Brand token → known package prefixes (Amazon's package is
     *  com.amazon.mShop.android.shopping — no label ever equals "Amazon"). */
    private static String[] aliasPackagesFor(String token) {
        switch (token) {
            case "amazon": return new String[]{"com.amazon.mShop.android.shopping", "com.amazon"};
            case "flipkart": return new String[]{"com.flipkart.android"};
            case "myntra": return new String[]{"com.myntra.android"};
            case "meesho": return new String[]{"com.meesho.supply"};
            case "zomato": return new String[]{"com.application.zomato"};
            case "swiggy": return new String[]{"in.swiggy.android", "com.swiggy"};
            case "blinkit": return new String[]{"com.blinkit.inventoryapp", "com.grofers.customerapp"};
            case "zepto": return new String[]{"com.zepto.android"};
            case "uber": return new String[]{"com.ubercab"};
            case "ola": return new String[]{"com.olacabs.customer", "com.olacabs"};
            case "rapido": return new String[]{"com.rapido.passenger"};
            case "whatsapp": return new String[]{"com.whatsapp"};
            case "telegram": return new String[]{"org.telegram.messenger"};
            case "youtube": return new String[]{"com.google.android.youtube"};
            case "spotify": return new String[]{"com.spotify.music"};
            case "canva": return new String[]{"com.canva.editor"};
            case "capcut": return new String[]{"com.lemon.lvoverseas"};
            case "zoom": return new String[]{"us.zoom.videomeetings"};
            case "teams": return new String[]{"com.microsoft.teams"};
            case "meet": return new String[]{"com.google.android.apps.meetings"};
            case "gmail": return new String[]{"com.google.android.gm"};
            case "chrome": return new String[]{"com.android.chrome"};
            case "makemytrip": return new String[]{"com.makemytrip.android"};
            case "irctc": return new String[]{"cris.org.in.prs"};
            case "linkedin": return new String[]{"com.linkedin.android"};
            case "naukri": return new String[]{"com.naukri.search"};
            case "paytm": return new String[]{"net.one97.paytm"};
            case "phonepe": return new String[]{"com.phonepe.app"};
            case "gpay": return new String[]{"com.google.android.apps.nbu.paisa.user"};
            case "settings": return new String[]{"com.android.settings"};
            case "calculator": return new String[]{"com.google.android.calculator", "com.android.calculator2", "com.miui.calculator"};
            case "camera": return new String[]{"com.android.camera"};
            case "gallery": return new String[]{"com.google.android.apps.photos"};
            case "photos": return new String[]{"com.google.android.apps.photos"};
            case "maps": return new String[]{"com.google.android.apps.maps"};
            case "instagram": return new String[]{"com.instagram.android"};
            case "facebook": return new String[]{"com.facebook.katana"};
            case "twitter":
            case "x": return new String[]{"com.twitter.android"};
            default: return null;
        }
    }

    private static java.util.List<String> tokensOf(String s) {
        java.util.List<String> out = new ArrayList<>();
        for (String t : s.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (t.length() >= 3) out.add(t);
        }
        if (out.isEmpty() && !s.isEmpty()) out.add(s.toLowerCase(Locale.ROOT));
        return out;
    }

    private static boolean matchesAllTokens(java.util.List<String> tokens, String label, String pkg) {
        // Bare "Amazon" must mean Shopping, never Amazon Music (com.amazon.mp3).
        if (tokens.contains("amazon") && !tokens.contains("music") && !tokens.contains("mp3")) {
            String lp = label.toLowerCase(Locale.ROOT);
            String pp = pkg.toLowerCase(Locale.ROOT);
            if (pp.contains(".mp3") || pp.contains("amazonmusic") || lp.contains("music")) return false;
        }
        String hay = (label + " " + pkg.replace('.', ' ') + " " + pkg).toLowerCase(Locale.ROOT);
        for (String t : tokens) if (!hay.contains(t)) return false;
        return true;
    }

    private String resolveAppPackage(PackageManager pm, String app, String[] matchedBy) {
        // 1) Exact package id (contains a dot and is installed).
        if (app.contains(".")) {
            try { pm.getPackageInfo(app, 0); matchedBy[0] = "package"; return app; } catch (Exception ignored) { }
        }
        java.util.List<String> tokens = tokensOf(app);
        // 2) Known brand aliases — direct launch intent, even if the
        //    launcher query missed the app (vivo/OEM visibility quirks).
        for (String t : tokens) {
            String[] aliases = aliasPackagesFor(t);
            if (aliases == null) continue;
            for (String cand : aliases) {
                try { pm.getPackageInfo(cand, 0); matchedBy[0] = "alias:" + cand; return cand; }
                catch (Exception ignored) { }
                // Prefix alias (com.amazon.*): prefer mShop/shopping packages.
                try {
                    String prefixHit = null;
                    for (android.content.pm.PackageInfo pi : pm.getInstalledPackages(0)) {
                        if (!pi.packageName.startsWith(cand)) continue;
                        if (!matchesAllTokens(tokens, pi.packageName, pi.packageName)) continue;
                        String lowPkg = pi.packageName.toLowerCase(Locale.ROOT);
                        if (lowPkg.contains("mshop") || lowPkg.contains("shopping")) {
                            matchedBy[0] = "alias-prefix:" + pi.packageName;
                            return pi.packageName;
                        }
                        if (prefixHit == null) prefixHit = pi.packageName;
                    }
                    boolean genericPrefix = cand.equals("com.amazon") || cand.equals("com.swiggy");
                    if (prefixHit != null && !genericPrefix) {
                        matchedBy[0] = "alias-prefix:" + prefixHit;
                        return prefixHit;
                    }
                } catch (Exception ignored) { }
            }
        }
        // 3) Launchable apps: exact label/package → all-token match.
        List<String[]> apps = launchableApps();
        for (String[] a : apps) {
            if (a[0].equalsIgnoreCase(app) || a[1].equalsIgnoreCase(app)) { matchedBy[0] = "exact"; return a[1]; }
        }
        for (String[] a : apps) {
            if (matchesAllTokens(tokens, a[0], a[1])) { matchedBy[0] = "tokens"; return a[1]; }
        }
        // 4) Any installed package (no launcher entry found above): label or
        //    package token match, then its launch intent is used directly.
        try {
            for (android.content.pm.PackageInfo pi : pm.getInstalledPackages(0)) {
                String label = pi.applicationInfo != null
                        ? pi.applicationInfo.loadLabel(pm).toString() : pi.packageName;
                if (matchesAllTokens(tokens, label, pi.packageName)) { matchedBy[0] = "installed"; return pi.packageName; }
            }
        } catch (Exception ignored) { }
        // 5) Legacy single-needle substring fallback (plausibility-guarded).
        String needle = app.toLowerCase(Locale.ROOT);
        for (String[] a : apps) {
            if (matchesAllTokens(tokens, a[0], a[1])
                    && (a[0].toLowerCase(Locale.ROOT).contains(needle) || a[1].toLowerCase(Locale.ROOT).contains(needle))) {
                matchedBy[0] = "substring"; return a[1];
            }
        }
        return null;
    }

    public ActionOutcome openApp(String app) {
        return runInput("phone_open_app", () -> {
            PackageManager pm = getPackageManager();
            String[] matchedBy = {""};
            String pkg = resolveAppPackage(pm, app, matchedBy);
            if (pkg == null) return ActionOutcome.notSent("app_not_found",
                    "No installed launchable app matches \"" + app + "\". Checked launchable apps, known packages and all installed apps. Use phone_list_apps to see what is available.");
            if (isSensitivePackage(pkg)) return ActionOutcome.notSent(ActionOutcome.ERR_BLOCKED_APP, "That is a protected app; open it locally.");
            Intent intent = pm.getLaunchIntentForPackage(pkg);
            if (intent == null) return ActionOutcome.notSent("launch_failed", "App " + pkg + " has no launch intent.");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(intent); } catch (Exception e) {
                return ActionOutcome.notSent("launch_failed", e.toString());
            }
            // Poll foreground up to 8s: splash screens (Amazon/Flipkart) and
            // OEM launchers take longer than 4s, and the foreground package
            // can briefly be the launcher or a wrapper activity. Accept the
            // package, a prefix relationship, or a foreground package that
            // contains any of the requested tokens (e.g. com.amazon.*).
            boolean launched = false;
            long deadline = SystemClock.uptimeMillis() + 8000;
            java.util.List<String> tokens = tokensOf(app);
            while (SystemClock.uptimeMillis() < deadline) {
                ScreenSnapshot s = capture();
                String fg = s.foregroundPackage;
                if (fg != null && !fg.isEmpty()
                        && (pkg.equals(fg) || fg.startsWith(pkg) || pkg.startsWith(fg)
                            || matchesAllTokens(tokens, "", fg))) { launched = true; break; }
                try { Thread.sleep(150); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            return ActionOutcome.sent().with("package", pkg).with("launched", launched)
                    .with("matched_by", matchedBy[0]);
        });
    }

    static void recycleQuietly(AccessibilityNodeInfo n) {
        try { if (n != null) n.recycle(); } catch (Exception ignored) { }
    }

    // keep imports referenced for lint parity with the Go-side contract tests
    @SuppressWarnings("unused")
    private final Class<?>[] contractRefs = { LinkedList.class, Queue.class };
}
