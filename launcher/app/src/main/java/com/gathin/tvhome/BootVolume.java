package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * 每次开机把媒体音量设到 60/100 一次。
 *
 * <p>判据：prefs 记录上次执行时的 elapsedRealtime；重启后 uptime 归零、小于记录值，说明是新一次开机，
 * 放行一次并更新记录。同一次开机内后续桌面启动（回桌面、进程重启、重装）now 只会更大，直接跳过，
 * 因此不会覆盖用户手动调过的音量。
 *
 * <p>开机早期 AudioService 的路由可能还停在 speaker，真正出声/按键控制的 headphone 槽尚未切过来，
 * 此时首次 setStreamVolume 会设错槽位。所以放行后 0~45 秒内重试几次，路由切好后补设生效槽。
 */
final class BootVolume {
    private static final String TAG = "TvHome.BootVolume";
    private static final int TARGET = 60;
    private static final String PREFS = "boot_volume";
    private static final String KEY_LAST_ELAPSED = "last_elapsed";
    private static final long[] CHECKS_MS = {0, 5_000, 15_000, 30_000, 45_000};

    private BootVolume() {}

    static synchronized void oncePerBoot(Context ctx) {
        try {
            final Context app = ctx.getApplicationContext();
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long now = SystemClock.elapsedRealtime();
            long last = sp.getLong(KEY_LAST_ELAPSED, -1L);
            if (last >= 0 && now >= last) return;
            sp.edit().putLong(KEY_LAST_ELAPSED, now).commit();
            Handler h = new Handler(Looper.getMainLooper());
            for (long delay : CHECKS_MS) {
                h.postDelayed(new Runnable() {
                    @Override public void run() { raiseIfLow(app); }
                }, delay);
            }
        } catch (Throwable t) {
            Log.w(TAG, "boot volume start failed: " + t);
        }
    }

    private static void raiseIfLow(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int target = Math.min(TARGET, max);
            if (cur >= target) return;
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            Log.i(TAG, "boot volume " + cur + " -> " + target + "/" + max);
        } catch (Throwable t) {
            Log.w(TAG, "boot volume failed: " + t);
        }
    }
}
