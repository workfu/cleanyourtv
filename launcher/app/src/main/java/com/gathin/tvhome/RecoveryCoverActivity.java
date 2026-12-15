package com.gathin.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Opaque stage shown while the launch guard stops a runaway player and reopens it. Without it the guard
 * would have to show Home at the small 800x432 size for the couple of seconds between kill and restart.
 * The cover sits in its own task above both Home and the player, stays up while the player is killed and
 * Home is behind it at the small size, and leaves on its own in onStop once the restarted player's window
 * covers it. When the guard gives up it puts Home back at the native size first and then dismisses the
 * cover, so what is revealed is Home at 1280x720.
 */
public class RecoveryCoverActivity extends Activity {
    static final String EXTRA_PACKAGE = "com.gathin.tvhome.extra.PACKAGE";
    private static final String ACTION_DISMISS = "com.gathin.tvhome.action.DISMISS_RECOVER";
    private static final String TAG = "RecoveryCover";
    /** Safety net: never hide the screen longer than this even if both the guard and the player stall. */
    private static final long GIVE_UP_MS = 15_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver dismiss = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            finish();
        }
    };
    private boolean registered;

    /** Lets the guard close the cover when Home is native again (failed stop or final give-up). */
    static void dismiss(Context ctx) {
        try {
            ctx.sendBroadcast(new Intent(ACTION_DISMISS).setPackage(ctx.getPackageName()));
        } catch (Throwable t) {
            Log.w(TAG, "dismiss failed: " + t);
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String pkg = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_PACKAGE);
        Log.i(TAG, "recovery cover for " + pkg);
        setContentView(buildView(pkg));
        IntentFilter filter = new IntentFilter(ACTION_DISMISS);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(dismiss, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(dismiss, filter);
            }
            registered = true;
        } catch (Throwable t) {
            Log.w(TAG, "receiver failed: " + t);
        }
        handler.postDelayed(() -> finish(), GIVE_UP_MS);
    }

    private View buildView(String pkg) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.BLACK);

        Drawable icon = null;
        String label = null;
        if (pkg != null) {
            try {
                PackageManager pm = getPackageManager();
                ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                icon = pm.getApplicationIcon(info);
                label = pm.getApplicationLabel(info).toString();
            } catch (Throwable ignored) {
            }
        }
        if (icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(88), dp(88));
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.bottomMargin = dp(24);
            root.addView(iv, lp);
        }
        if (label != null && !label.isEmpty()) {
            TextView title = new TextView(this);
            title.setText(label);
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
            title.setGravity(Gravity.CENTER);
            root.addView(title);
        }
        TextView hint = new TextView(this);
        hint.setText(R.string.recovery_reopening);
        hint.setTextColor(0xB3FFFFFF);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(10);
        root.addView(hint, hp);
        return root;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onResume() {
        super.onResume();
        LowRes.noteCoverFront(this);
    }

    @Override
    public void onBackPressed() {
        // Stay up for the brief recovery; leaving early would expose Home at the small size.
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
        if (registered) {
            try {
                unregisterReceiver(dismiss);
            } catch (Throwable ignored) {
            }
            registered = false;
        }
    }
}
