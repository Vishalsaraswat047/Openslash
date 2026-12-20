package app.slash.mobile;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Dismiss button on the custom system notification card. */
public class NotificationDismissReceiver extends BroadcastReceiver {
    static final String ACTION_DISMISS = "app.slash.mobile.DISMISS_ALERT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ACTION_DISMISS.equals(intent.getAction())) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        String tag = intent.getStringExtra("tag");
        int id = intent.getIntExtra("id", 0);
        if (tag != null && !tag.isEmpty()) manager.cancel(tag, id);
        else manager.cancel(id);
    }
}
