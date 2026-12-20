package app.slash.mobile.assistant;

import android.content.Context;
import android.service.voice.VoiceInteractionSession;
import android.view.View;

/** System assistant session surface shown over the current app. */
public final class AssistantSession extends VoiceInteractionSession {

    private AssistantController controller;

    public AssistantSession(Context context) {
        super(context);
    }

    @Override
    public View onCreateContentView() {
        AssistantOverlay overlay = new AssistantOverlay(getContext(), new AssistantOverlay.Listener() {
            @Override public void onMicTap() { if (controller != null) controller.startListening(); }
            @Override public void onStopTap() { if (controller != null) controller.handleStopTap(); }
            @Override public void onCloseTap() { hide(); }
            @Override public void onLiveToggle(boolean on) { if (controller != null) controller.setLiveMode(on); }
        });
        overlay.setHello(readHelloName());
        controller = new AssistantController(getContext(), overlay, this::hide, false);
        return overlay;
    }

    @Override
    public void onShow(android.os.Bundle args, int showFlags) {
        super.onShow(args, showFlags);
        LiveDongle.hide(getContext());
        if (controller != null) {
            // System assistant opens straight into Live Mode (until the
            // user says "cut it", taps Stop, or dismisses the surface).
            controller.setLiveMode(true);
            controller.startListening();
        }
    }

    @Override
    public void onHide() {
        super.onHide();
        if (controller != null) controller.endLive("Stopped");
    }

    @Override
    public void onDestroy() {
        if (controller != null) controller.destroy();
        super.onDestroy();
    }

    private String readHelloName() {
        try {
            String name = getContext().getSharedPreferences("slash_agent_config", Context.MODE_PRIVATE)
                    .getString("user_name", "");
            return name == null ? "" : name;
        } catch (Exception ignored) {
            return "";
        }
    }
}
