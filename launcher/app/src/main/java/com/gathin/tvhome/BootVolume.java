package com.gathin.tvhome;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * 开机后把媒体音量提到 60/100，只在开机窗口内做一次。
 *
 * <p>M62 固件每次开机把 STREAM_MUSIC 放回低位；开机后前 {@link #BOOT_WINDOW_MS} 内桌面 onCreate
 * 才会设到 60。之后用户手动调的音量一直保留（回桌面、桌面进程重启都不会再改）。
 * 重启后 elapsedRealtime 归零重新进入窗口，所以每次开机生效。
 *
 * <p>只升不降：当前值已 ≥ 目标值时不动。开机前 20 秒重试几次，覆盖开机早期 AudioService 未就绪。
 */
final class BootVolume {
    private static final String TAG = "TvHome.BootVolume";
    private static final int TARGET = 60;
    /** 开机后多久内才允许设（10 分钟）；超过说明是正常使用中。 */
    private static final long BOOT_WINDOW_MS = 10 * 60_000L;
    private static final long[] CHECKS_MS = {0, 3_000, 8_000, 20_000};

    private static boolean started;

    private BootVolume() {}

    static synchronized void oncePerBoot(Context ctx) {
        if (started) return;
        if (SystemClock.elapsedRealtime() > BOOT_WINDOW_MS) return;
        started = true;
        final Context app = ctx.getApplicationContext();
        Handler h = new Handler(Looper.getMainLooper());
        for (long delay : CHECKS_MS) {
            h.postDelayed(new Runnable() {
                @Override public void run() { raiseIfLow(app); }
            }, delay);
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
