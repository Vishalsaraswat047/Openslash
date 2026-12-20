package app.slash.mobile;

import android.content.Context;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONObject;

import java.util.Map;

/** Data-only messages so foreground, background and cold-start taps use the same route. */
public final class OpenSlashMessagingService extends FirebaseMessagingService {
    public static void register(Context app) {
        FirebaseMessaging.getInstance().getToken()
                .addOnSuccessListener(token -> TaskAlerts.registerToken(app, token));
    }

    @Override public void onNewToken(String token) { TaskAlerts.registerToken(this, token); }

    @Override public void onMessageReceived(RemoteMessage message) {
        Map<String, String> data = message.getData();
        TaskAlerts.postedFromCloud(this, data.get("userId"), data.get("deviceId"), new JSONObject(data));
    }

    @Override public void onDeletedMessages() {
        TaskAlerts.refreshForeground();
        try { TaskAlerts.sync(this); } catch (Exception ignored) { /* periodic catch-up */ }
    }
}
