package app.slash.mobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/** Approve / Reject actions from the system notification card. Every decision
 *  goes to OpenSlash Cloud; the card only updates from the real backend reply. */
public final class NotificationActionReceiver extends BroadcastReceiver {
    static final String ACTION_APPROVE = "app.slash.mobile.APPROVE_TASK";
    static final String ACTION_REJECT = "app.slash.mobile.REJECT_TASK";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (!ACTION_APPROVE.equals(action) && !ACTION_REJECT.equals(action)) return;
        final boolean allow = ACTION_APPROVE.equals(action);
        final String task = intent.getStringExtra("taskId");
        if (task == null || !task.matches("[A-Za-z0-9_-]{1,100}")) return;
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();
        TaskAlerts.NETWORK.execute(() -> {
            try {
                RingClient client = new RingClient(app);
                JSONObject taskResponse = client.request("/api/ring/tasks/" + task, "GET", null);
                JSONObject taskData = taskResponse.optJSONObject("data");
                JSONObject approval = taskData != null ? taskData.optJSONObject("approval") : null;
                String approvalId = approval != null ? approval.optString("id", "") : "";
                if (approvalId.isEmpty()) {
                    TaskAlerts.post(app, task, "Approval no longer pending",
                            "This request was already handled or expired.", "task_failed", "task_failed");
                    return;
                }
                JSONObject result = client.request("/api/ring/tasks/" + task + "/approval", "POST",
                        new JSONObject().put("approvalId", approvalId).put("allow", allow));
                int status = result.optInt("status", 0);
                JSONObject data = result.optJSONObject("data");
                if (status >= 200 && status < 300 && data != null) {
                    String state = data.optString("state", "");
                    String reply = data.optString("replyText", allow ? "Approved." : "Cancelled.");
                    JSONObject taskObj = data.optJSONObject("task");
                    String title = taskObj != null ? taskObj.optString("title", "OpenSlash") : "OpenSlash";
                    if ("cancelled".equals(state)) {
                        TaskAlerts.post(app, task, allow ? "Task cancelled" : "Rejected",
                                "Cancelled. Nothing was sent or changed.", "task_cancelled", "task_cancelled");
                    } else if ("waiting_for_approval".equals(state)) {
                        TaskAlerts.post(app, task, title, reply, "approval_required", "approval_required");
                    } else if ("failed".equals(state)) {
                        TaskAlerts.post(app, task, "Needs attention", reply, "task_failed", "task_failed");
                    } else {
                        TaskAlerts.post(app, task, allow ? "Approved" : "Done", reply,
                                "task_completed", "task_completed");
                    }
                } else {
                    String error = data != null ? data.optString("error", "Could not update the approval.") : "Could not update the approval.";
                    TaskAlerts.post(app, task, "Needs attention", error, "task_failed", "task_failed");
                }
            } catch (Exception e) {
                TaskAlerts.post(app, task, "Needs attention",
                        "Could not reach OpenSlash Cloud. Try again from the app.", "task_failed", "task_failed");
            } finally {
                pending.finish();
            }
        });
    }
}
