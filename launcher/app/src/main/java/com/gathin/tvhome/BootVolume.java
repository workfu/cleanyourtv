package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.FileInputStream;

/**
 * 每次开机把媒体音量设到 60/100 一次。
 *
 * <p>判据：prefs 记录上次执行时的内核 boot_id（/proc/sys/kernel/random/boot_id，每次开机变化）。
 * 只有 boot_id 不同才放行一次并更新记录；同一次开机内回桌面、桌面进程重启、重装 APK 都跳过，
 * 不会覆盖用户手动调过的音量。
 *
 * <p>开机早期 AudioService 路由可能还停在 speaker，真正出声/按键控制的 headphone 槽尚未切过来，
 * 首次 setStreamVolume 会设错槽位。所以放行后 0~45 秒内重试几次，路由切好后补设生效槽。
 */
final class BootVolume {
    private static final String TAG = "TvHome.BootVolume";
    private static final int TARGET = 60;
    private static final String PREFS = "boot_volume";
    private static final String KEY_BOOT_ID = "boot_id";
    private static final long[] CHECKS_MS = {0, 5_000, 15_000, 30_000, 45_000};
    private static final String BOOT_ID_FILE = "/proc/sys/kernel/random/boot_id";

    private BootVolume() {}

    static synchronized void oncePerBoot(Context ctx) {
        try {
            final Context app = ctx.getApplicationContext();
            String id = readBootId();
            if (id == null || id.length() == 0) return;
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (id.equals(sp.getString(KEY_BOOT_ID, ""))) return;
            sp.edit().putString(KEY_BOOT_ID, id).commit();
            Log.i(TAG, "new boot " + id);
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

    private static String readBootId() {
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(BOOT_ID_FILE);
            byte[] buf = new byte[128];
            int n = fis.read(buf);
            if (n <= 0) return null;
            return new String(buf, 0, n, "UTF-8").trim();
        } catch (Throwable t) {
            Log.w(TAG, "read boot id failed: " + t);
            return null;
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (Throwable ignored) {}
            }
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
