package app.slash.mobile.assistant;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Floating live dongle: a small cream pill (mini worker face + pulsing
 * live dot + status) drawn over any app while Live Mode runs in the
 * background, so the user can always see OpenSlash is working. Tap it to
 * bring the assistant surface back. Requires the draw-over-apps
 * permission; show() silently no-ops without it.
 */
public final class LiveDongle {

    private static View root;
    private static TextView statusView;
    private static ValueAnimator pulse;

    private LiveDongle() { }

    public static synchronized boolean canShow(Context ctx) {
        try { return Settings.canDrawOverlays(ctx); } catch (Exception e) { return false; }
    }

    public static synchronized void show(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        if (!canShow(appCtx)) return;
        if (root != null) return;
        try {
            WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;

            LinearLayout pill = new LinearLayout(appCtx);
            pill.setOrientation(LinearLayout.HORIZONTAL);
            pill.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF2FFFFFF);
            bg.setCornerRadius(dp(appCtx, 999));
            bg.setStroke(dp(appCtx, 1), 0xFFE2E3EB);
            pill.setBackground(bg);
            pill.setElevation(dp(appCtx, 8));
            pill.setPadding(dp(appCtx, 10), dp(appCtx, 7), dp(appCtx, 14), dp(appCtx, 7));

            ImageView face = new ImageView(appCtx);
            face.setImageResource(app.slash.mobile.R.drawable.worker_face);
            face.setScaleType(ImageView.ScaleType.CENTER_CROP);
            face.setClipToOutline(true);
            face.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v, android.graphics.Outline o) {
                    o.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            pill.addView(face, new LinearLayout.LayoutParams(dp(appCtx, 28), dp(appCtx, 28)));

            TextView dot = new TextView(appCtx);
            dot.setText("●");
            dot.setTextColor(0xFF1F8A5F);
            dot.setTextSize(11);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dotLp.setMargins(dp(appCtx, 8), 0, dp(appCtx, 6), 0);
            pill.addView(dot, dotLp);

            statusView = new TextView(appCtx);
            statusView.setText("OpenSlash Live");
            statusView.setTextColor(0xFF20212B);
            statusView.setTextSize(12.5f);
            statusView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            pill.addView(statusView);

            pill.setOnClickListener(v -> {
                try {
                    Intent i = new Intent(appCtx, AssistantActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    appCtx.startActivity(i);
                } catch (Exception ignored) { }
            });

            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(appCtx, 28);
            wm.addView(pill, lp);
            root = pill;

            try {
                if (ValueAnimator.areAnimatorsEnabled()) {
                    pulse = ValueAnimator.ofFloat(0.35f, 1f);
                    pulse.setDuration(900);
                    pulse.setRepeatCount(ValueAnimator.INFINITE);
                    pulse.setRepeatMode(ValueAnimator.REVERSE);
                    pulse.addUpdateListener(a -> dot.setAlpha((Float) a.getAnimatedValue()));
                    pulse.start();
                }
            } catch (Exception ignored) { }
        } catch (Exception ignored) {
            root = null;
        }
    }

    public static synchronized void setStatus(String text) {
        if (root != null && statusView != null && text != null && !text.trim().isEmpty()) {
            statusView.setText(text);
            statusView.setMaxLines(1);
            statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
    }

    public static synchronized void hide(Context ctx) {
        if (root == null) return;
        try {
            WindowManager wm = (WindowManager) ctx.getApplicationContext()
                    .getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) wm.removeView(root);
        } catch (Exception ignored) { }
        try { if (pulse != null) pulse.cancel(); } catch (Exception ignored) { }
        pulse = null;
        root = null;
        statusView = null;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
