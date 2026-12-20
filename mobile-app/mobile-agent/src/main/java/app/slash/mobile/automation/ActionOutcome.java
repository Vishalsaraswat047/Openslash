package app.slash.mobile.automation;

import org.json.JSONObject;

/**
 * Exactly-once outcome contract for every mutating phone action.
 * Adopted from DroidPod (MIT) — see docs/OPENMES_MOBILE_DROIDPOD.md.
 *
 *  sent     delivered exactly once; continue with the attached settled tree
 *  not_sent rejected BEFORE anything reached the phone; carries error_code +
 *           hint; fix the cause and retry safely
 *  unknown  may have been delivered (cancelled gesture, slow app, lost
 *           reply); inspect the newest screen / last_actions FIRST.
 *           NEVER blind-resend.
 */
public final class ActionOutcome {
    public static final String SENT = "sent";
    public static final String NOT_SENT = "not_sent";
    public static final String UNKNOWN = "unknown";

    // Error codes (stable strings; agent guidance keys off these).
    public static final String ERR_BUSY = "busy";
    public static final String ERR_STALE_NODE = "stale_node";
    public static final String ERR_AMBIGUOUS = "ambiguous_selector";
    public static final String ERR_NO_MATCH = "no_match";
    public static final String ERR_NO_FOCUSED = "no_focused_field";
    public static final String ERR_DEVICE_LOCKED = "device_locked";
    public static final String ERR_BLOCKED_APP = "blocked_app";
    public static final String ERR_BLOCKED_NOTIFICATION = "blocked_notification";
    public static final String ERR_OBSCURED = "obscured";
    public static final String ERR_NOT_VISIBLE = "not_visible";
    public static final String ERR_NOT_EDITABLE = "not_editable";
    public static final String ERR_NOT_SCROLLABLE = "not_scrollable";
    public static final String ERR_INVALID_ARGS = "invalid_args";
    public static final String ERR_GESTURE_REJECTED = "gesture_rejected";
    public static final String ERR_GESTURE_CANCELLED = "gesture_cancelled";
    public static final String ERR_ACTION_TIMEOUT = "action_timeout";
    public static final String ERR_NOTIFICATION_GONE = "notification_gone";
    public static final String ERR_NOTIFICATION_CHANGED = "notification_changed";
    public static final String ERR_NOT_REPLYABLE = "not_replyable";
    public static final String ERR_DUPLICATE = "duplicate_suspected";
    public static final String ERR_OPERATION_CONFLICT = "operation_id_conflict";
    public static final String ERR_INTERNAL = "internal_error";

    public final String outcome;
    public final String errorCode; // null when sent
    public final String hint;      // null when sent
    public final JSONObject fields = new JSONObject(); // extra verdict fields
    public String screenText;                          // settled tree, when attached

    private ActionOutcome(String outcome, String errorCode, String hint) {
        this.outcome = outcome;
        this.errorCode = errorCode;
        this.hint = hint;
    }

    public static ActionOutcome sent() { return new ActionOutcome(SENT, null, null); }

    public static ActionOutcome notSent(String code, String hint) {
        return new ActionOutcome(NOT_SENT, code, hint);
    }

    public static ActionOutcome unknown(String code, String hint) {
        return new ActionOutcome(UNKNOWN, code, hint);
    }

    public ActionOutcome with(String key, Object value) {
        try { fields.put(key, value); } catch (Exception ignored) { }
        return this;
    }

    public ActionOutcome withScreen(String screen) {
        this.screenText = screen;
        return this;
    }

    public boolean isSent() { return SENT.equals(outcome); }

    /** Verdict JSON (first line). Screen text is appended by the caller. */
    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("outcome", outcome);
            if (errorCode != null) o.put("error_code", errorCode);
            if (hint != null) o.put("hint", hint);
            java.util.Iterator<String> keys = fields.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                o.put(k, fields.opt(k));
            }
        } catch (Exception ignored) { }
        return o;
    }

    /** Full transport text: verdict line, then the settled screen tree. */
    public String toText() {
        StringBuilder sb = new StringBuilder(toJson().toString());
        if (screenText != null && !screenText.isEmpty()) sb.append("\n").append(screenText);
        return sb.toString();
    }
}
