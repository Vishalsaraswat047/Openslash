package app.slash.mobile.assistant;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Floating assistant surface (OpenSlash cream design): cream gradient,
 * worker face in a soft ring, greeting + headline, live transcript, and a
 * dongle bar (mini face + Live toggle + Stop/Close) — no chat box, voice
 * is the only input. The "OpenSlash Live" chip shows only while Live Mode
 * is on; the floating LiveDongle pill takes over over other apps.
 * Programmatic views so the same UI serves VoiceInteractionSession and the
 * standalone AssistantActivity (tile/shortcut entry points).
 */
public final class AssistantOverlay extends LinearLayout {

    public interface Listener {
        void onMicTap();
        void onStopTap();
        void onCloseTap();
        void onLiveToggle(boolean on);
    }

    private final TextView transcriptView;
    private final TextView statusView;
    private final TextView helloView;
    private final TextView liveChip;
    private final TextView liveLabel;
    private final View orb;
    private ValueAnimator pulse;

    public AssistantOverlay(Context ctx, Listener listener) {
        super(ctx);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(24);
        setPadding(pad, dp(48), pad, dp(28));

        // OpenSlash cream page gradient (cream #F7F5F2 family from the
        // app's paper tokens; ink #20212B text) — no more blue.
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFFFFFEFA, 0xFFF7F5F2, 0xFFF1EDE4});
        setBackground(bg);

        View spacerTop = new View(ctx);
        spacerTop.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        addView(spacerTop);

        // Live dongle chip: appears only while Live Mode is on so the user
        // can see at a glance that OpenSlash is listening/working.
        liveChip = text(ctx, "● OpenSlash Live", 12.5f, 0xFF20212B, true);
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(0xFFFFFFFF);
        chipBg.setCornerRadius(dp(999));
        chipBg.setStroke(dp(1), 0xFFE2E3EB);
        liveChip.setBackground(chipBg);
        liveChip.setPadding(dp(14), dp(6), dp(14), dp(6));
        liveChip.setVisibility(GONE);
        addView(liveChip, centeredWrap(0, 0, 0, 16));

        orb = buildOrb(ctx);
        addView(orb, centered(dp(124), dp(124), 0, 0, 0, 18));

        helloView = text(ctx, "Hello", 15, 0xFF777B8C, true);
        addView(helloView, centeredWrap(0, 0, 0, 6));

        TextView headline = text(ctx, "How can I help you today?", 27, 0xFF20212B, true);
        headline.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        addView(headline, centeredWrap(0, 0, 0, 14));

        transcriptView = text(ctx, "", 16, 0xFF3A3C49, true);
        transcriptView.setMinHeight(dp(52));
        transcriptView.setGravity(Gravity.CENTER_HORIZONTAL);
        addView(transcriptView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        statusView = text(ctx, "Listening…", 12.5f, 0xFF777B8C, true);
        addView(statusView, centeredWrap(0, 0, 0, 18));

        View spacerBottom = new View(ctx);
        spacerBottom.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 0.6f));
        addView(spacerBottom);

        // Dongle bar (replaces the chat box): mini worker face + live
        // toggle + Stop/Close in one floating cream pill. Voice is the
        // only input — Live Mode is already listening continuously.
        LinearLayout dongle = new LinearLayout(ctx);
        dongle.setOrientation(HORIZONTAL);
        dongle.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable dongleBg = new GradientDrawable();
        dongleBg.setColor(0xFFFFFFFF);
        dongleBg.setCornerRadius(dp(999));
        dongleBg.setStroke(dp(1), 0xFFE2E3EB);
        dongle.setBackground(dongleBg);
        dongle.setElevation(dp(6));
        dongle.setPadding(dp(10), dp(8), dp(10), dp(8));

        android.widget.ImageView miniFace = new android.widget.ImageView(ctx);
        miniFace.setImageResource(app.slash.mobile.R.drawable.worker_face);
        miniFace.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        miniFace.setClipToOutline(true);
        miniFace.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        dongle.addView(miniFace, new LayoutParams(dp(34), dp(34)));

        liveLabel = text(ctx, "○ Live", 13, 0xFF777B8C, true);
        liveLabel.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        liveLabel.setTag("OFF");
        liveLabel.setOnClickListener(v -> {
            boolean on = !"LIVE".equals(liveLabel.getTag());
            listener.onLiveToggle(on);
        });
        dongle.addView(liveLabel, wrapLp(10, 0, 10, 0));

        Button stop = pillButton(ctx, "■ Stop");
        GradientDrawable stopBg = new GradientDrawable();
        stopBg.setColor(0xFF20212B);
        stopBg.setCornerRadius(dp(999));
        stop.setBackground(stopBg);
        stop.setTextColor(0xFFFFFFFF);
        stop.setOnClickListener(v -> listener.onStopTap());
        dongle.addView(stop, wrapLp(0, 0, 8, 0));

        Button close = pillButton(ctx, "✕ Close");
        close.setOnClickListener(v -> listener.onCloseTap());
        dongle.addView(close, wrapLp(0, 0, 0, 0));

        LayoutParams dongleLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        dongleLp.gravity = Gravity.CENTER_HORIZONTAL;
        addView(dongle, dongleLp);

        startPulse();
    }

    private View buildOrb(Context ctx) {
        // Worker face in a glowing ring (replaces the plain gradient orb):
        // same pulsing frame the status animation already drives.
        android.widget.FrameLayout frame = new android.widget.FrameLayout(ctx);
        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.OVAL);
        glow.setColor(0x26F3C6D3);
        frame.setBackground(glow);

        android.widget.ImageView face = new android.widget.ImageView(ctx);
        face.setImageResource(app.slash.mobile.R.drawable.worker_face);
        face.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        face.setClipToOutline(true);
        face.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        face.setLayoutParams(new android.widget.FrameLayout.LayoutParams(dp(104), dp(104), Gravity.CENTER));
        frame.addView(face);
        return frame;
    }

    private void startPulse() {
        try {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                pulse = ValueAnimator.ofFloat(1f, 1.07f);
                pulse.setDuration(1400);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
                pulse.setRepeatMode(ValueAnimator.REVERSE);
                pulse.addUpdateListener(a -> {
                    float s = (float) a.getAnimatedValue();
                    orb.setScaleX(s);
                    orb.setScaleY(s);
                });
                pulse.start();
            }
        } catch (Exception ignored) { }
    }

    public void setHello(String name) {
        helloView.setText(name == null || name.trim().isEmpty() ? "Hello" : "Hello, " + name.trim());
    }

    public void setTranscript(String text) {
        transcriptView.setText(text == null ? "" : text);
    }

    public void setStatus(String status) {
        statusView.setText(status == null ? "" : status);
    }

    public void setListening(boolean listening) {
        statusView.setTextColor(listening ? 0xFF20212B : 0xFF777B8C);
    }

    /** Sync the LIVE dongle chip + dongle-bar live label with controller state. */
    public void setLive(boolean on) {
        liveChip.setVisibility(on ? VISIBLE : GONE);
        liveLabel.setTag(on ? "LIVE" : "OFF");
        styleLive(on);
    }

    private void styleLive(boolean on) {
        liveLabel.setText(on ? "● Live" : "○ Live");
        liveLabel.setTextColor(on ? 0xFF1F8A5F : 0xFF777B8C);
    }

    private Button pillButton(Context ctx, String label) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(0xFF20212B);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        bg.setColor(0xFFFFFFFF);
        bg.setStroke(dp(1), 0xFFE2E3EB);
        b.setBackground(bg);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        return b;
    }

    private TextView text(Context ctx, String value, float sp, int color, boolean center) {
        TextView t = new TextView(ctx);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (center) t.setGravity(Gravity.CENTER_HORIZONTAL);
        return t;
    }

    private LayoutParams centered(int w, int h, int l, int t, int r, int b) {
        LayoutParams lp = new LayoutParams(w, h);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private LayoutParams centeredWrap(int l, int t, int r, int b) {
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private LayoutParams wrapLp(int l, int t, int r, int b) {
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(l), dp(t), dp(r), dp(b));
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (pulse != null) pulse.cancel();
    }
}
