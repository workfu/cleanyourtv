package com.gathin.tvhome;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Turns Bluetooth off once after each boot.
 *
 * <p>The Konka M62 firmware switches Bluetooth back on by itself while starting up, even after the user
 * turned it off, so the setting does not survive a reboot. Nothing on this projector uses Bluetooth (the
 * remote is infrared, the voice helper is disabled and there are no Bluetooth speakers), so Home turns it
 * off again shortly after starting.
 *
 * <p>Handled once per boot: the first launch after boot retries a few times over the first minutes (the
 * firmware switches it on late in startup), then never again until the next boot, so turning Bluetooth on
 * by hand later in the session stays on.
 */
final class BluetoothOff {
    private static final String TAG = "BluetoothOff";
    private static final String PREFS = "bluetooth_off";
    private static final String KEY_BOOT = "boot";
    /** Delay after Home's first onCreate; spans the firmware's late switch-on during startup. */
    private static final long[] CHECKS_MS = {0, 15_000, 40_000, 70_000, 100_000, 130_000, 160_000};

    private BluetoothOff() {}

    static void oncePerBoot(Context ctx) {
        final Context app = ctx.getApplicationContext();
        final SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long boot = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        if (sp.getLong(KEY_BOOT, Long.MIN_VALUE) == boot) return;
        sp.edit().putLong(KEY_BOOT, boot).apply();
        Handler h = new Handler(Looper.getMainLooper());
        for (long delay : CHECKS_MS) {
            h.postDelayed(new Runnable() {
                @Override public void run() { disableIfOn(app); }
            }, delay);
        }
    }

    private static void disableIfOn(Context ctx) {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            Log.i(TAG, "turning bluetooth off after boot");
            adapter.disable();
        } catch (Throwable t) {
            Log.w(TAG, "bluetooth off failed: " + t);
        }
    }
}
