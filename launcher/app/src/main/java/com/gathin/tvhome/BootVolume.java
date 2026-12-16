package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * 每次开机只把媒体音量设到 60/100 一次。
 *
 * <p>用 prefs 记录上次执行时的 elapsedRealtime：重启后 uptime 归零、小于记录值，说明是新一次开机，
 * 放行一次并更新记录；同一次开机内后续桌面启动（回桌面、进程重启）uptime 只会更大，直接跳过。
 * 所以不会覆盖用户在本次开机里手动调过的音量。
 */
final class BootVolume {
    private static final String TAG = "TvHome.BootVolume";
    private static final int TARGET = 60;
    private static final String PREFS = "boot_volume";
    private static final String KEY_LAST_ELAPSED = "last_elapsed";

    private BootVolume() {}

    static synchronized void oncePerBoot(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long now = SystemClock.elapsedRealtime();
            long last = sp.getLong(KEY_LAST_ELAPSED, -1L);
            if (last >= 0 && now >= last) return;
            sp.edit().putLong(KEY_LAST_ELAPSED, now).commit();
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                Log.w(TAG, "audio service not ready");
                return;
            }
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int target = Math.min(TARGET, max);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            Log.i(TAG, "boot volume set " + target + "/" + max + " uptime=" + now);
        } catch (Throwable t) {
            Log.w(TAG, "boot volume failed: " + t);
        }
    }
}
