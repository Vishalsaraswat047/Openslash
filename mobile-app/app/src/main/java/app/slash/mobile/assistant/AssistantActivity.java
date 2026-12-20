package app.slash.mobile.assistant;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Transparent host for the floating assistant UI, launched from the Quick
 * Settings tile and the home-screen shortcut. Same overlay + controller as
 * the system VoiceInteractionSession.
 */
public final class AssistantActivity extends Activity {

    private AssistantController controller;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AssistantOverlay overlay = new AssistantOverlay(this, new AssistantOverlay.Listener() {
            @Override public void onMicTap() { if (controller != null) controller.startListening(); }
            @Override public void onStopTap() { if (controller != null) controller.handleStopTap(); }
            @Override public void onCloseTap() { finish(); }
            @Override public void onLiveToggle(boolean on) { if (controller != null) controller.setLiveMode(on); }
        });
        overlay.setHello(readHelloName());
        controller = new AssistantController(this, overlay, this::finish, true);
        setContentView(overlay);
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) controller.setLiveMode(true);
        else requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 42);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 42 && controller != null) {
            if (grants.length > 0 && grants[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                controller.setLiveMode(true);
            } else controller.endLive("Allow microphone access to speak to OpenSlash.");
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Don't let a hidden overlay or delayed callback start the mic.
        if (controller != null && controller.isLiveMode()) controller.endLive("Stopped");
    }

    @Override
    protected void onResume() {
        super.onResume();
        LiveDongle.hide(this);
    }

    @Override
    protected void onDestroy() {
        if (controller != null) controller.destroy();
        super.onDestroy();
    }

    private String readHelloName() {
        try {
            String name = getSharedPreferences("slash_agent_config", MODE_PRIVATE).getString("user_name", "");
            return name == null ? "" : name;
        } catch (Exception ignored) {
            return "";
        }
    }
}
