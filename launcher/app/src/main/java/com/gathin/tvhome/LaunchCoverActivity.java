package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ImageView;

/**
 * Opaque launch stage for a heavy player. It shows a frozen copy of what was on screen (so nothing appears
 * to move while the display is resized), shrinks the display behind it, then starts the player and leaves
 * once the player covers it. Home is never visible at the smaller size; the player's first surface is.
 */
public class LaunchCoverActivity extends Activity {
    static final String EXTRA_TARGET = "com.gathin.tvhome.extra.TARGET";
    private static final String TAG = "LaunchCover";
    /** Longest wait for the window-focus callback before the resize goes ahead anyway. */
    private static final long SETTLE_MS = 120;
    /** Time for the new display configuration to reach ActivityManager before the player is started. */
    private static final long APPLY_MS = 90;
    /** Never stay in front longer than this, whatever the player does. */
    private static final long GIVE_UP_MS = 6000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Bitmap frame;
    private Intent target;
    private boolean launched, shrunk;

    private final Runnable shrink = () -> {
        if (shrunk || isFinishing()) return;
        shrunk = true;
        LowRes.enter();
        handler.postDelayed(this::openTarget, APPLY_MS);
    };

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        frame = LowRes.takeFrame();
        Log.i(TAG, "cover frame=" + (frame == null ? "none" : frame.getWidth() + "x" + frame.getHeight()));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.FIT_XY);
        cover.setBackgroundColor(0xFF000000);
        if (frame != null) cover.setImageBitmap(frame);
        setContentView(cover);
        target = getIntent() == null ? null : (Intent) getIntent().getParcelableExtra(EXTRA_TARGET);
        if (target == null) {
            finish();
            return;
        }
        // Fallback if the focus callback does not come; normally the resize waits until this window is drawn.
        handler.postDelayed(shrink, SETTLE_MS * 2);
        // If the player was never started (back pressed first), do not stay in front. Once it is started the
        // cover leaves on onStop when the player covers it, so a slow start never lifts the small size early.
        handler.postDelayed(() -> { if (!launched) finish(); }, GIVE_UP_MS);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !shrunk) {
            // This window is drawn and in front now; give Home a moment to finish going away behind it.
            handler.removeCallbacks(shrink);
            handler.postDelayed(shrink, SETTLE_MS / 2);
        }
    }

    private void openTarget() {
        if (launched || isFinishing()) return;
        launched = true;
        String pkg = target.getPackage();
        if (pkg == null && target.getComponent() != null) pkg = target.getComponent().getPackageName();
        if (pkg != null && LowRes.isHeavy(pkg)) LaunchGuardService.start(this, pkg, target);
        try {
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "target launch failed: " + e);
            finish();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacksAndMessages(null);
        if (!isFinishing()) {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (frame != null && !frame.isRecycled()) frame.recycle();
        frame = null;
    }
}
