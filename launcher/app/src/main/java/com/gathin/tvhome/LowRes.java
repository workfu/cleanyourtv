package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.util.Log;
import android.view.View;

import java.io.File;

/**
 * Android 5.0 has no per-app resolution, and this projector cannot afford the native one for every app:
 * its 32-bit kernel splits 987 MB into a 490 MB Low zone, and a player that maps six video engines plus
 * a packer shell asks for more graphics/ION buffers at 1280x720 than that zone has left, so the low
 * memory killer takes it within ten seconds. The same app at 800x432 keeps a steady ~91 MB and the zone
 * keeps 228 MB free.
 *
 * <p>So Home stays at the native 1280x720 and only shrinks while opening such an app, then clears the
 * override the moment it is back in front. This is the same binder call {@code wm size} makes; it needs
 * no root and no reboot, only WRITE_SECURE_SETTINGS, granted once over adb. Every failure is swallowed
 * and logged: without the permission, launching behaves exactly as it did before.
 *
 * <p>The resize itself is done behind {@link LaunchCoverActivity}, an opaque copy of the screen the user
 * tapped: resizing while Home is visible makes Home reflow at the smaller size for the whole app start,
 * which reads as a flash. The cover is in front before the display is touched, and the player is only
 * started after it, so the player's first surface is still the small one.
 */
final class LowRes {
    private static final String TAG = "LowRes";
    /** The surface a heavy player is given instead of the panel's native 1280x720. */
    private static final int SMALL_W = 800, SMALL_H = 432, SMALL_DPI = 120;
    /**
     * Apps that need the smaller surface, by package name. TV Cinema (com.dsyytv.app) is the only one
     * measured to die at 720p; every other player here ran at native size with 97 MB or more free.
     */
    private static final String[] HEAVY = {"com.dsyytv.app"};
    /** Frozen frame of Home for the launch cover; handed over to LaunchCoverActivity, which recycles it. */
    private static Bitmap frame;
    /** Set by the launch guard while it is restarting a heavy player, so Home does not restore the size in between. */
    private static final String RECOVERING_FILE = "lowres_recovery";
    /** Written by RecoveryCoverActivity once its window is up, so the guard knows the player is covered before killing it. */
    private static final String COVER_FRONT_FILE = "lowres_cover_front";
    private static final long RECOVERING_TTL_MS = 15_000;

    private LowRes() {
    }

    static boolean isHeavy(String pkg) {
        if (pkg == null) return false;
        for (String heavy : HEAVY) if (heavy.equals(pkg)) return true;
        return false;
    }

    /** Shrinks the display. Call only while something opaque covers Home (see {@link #launchHeavy}). */
    static void enter() {
        Object wm = service();
        if (wm == null) return;
        call(wm, "setForcedDisplaySize", new Class<?>[]{int.class, int.class, int.class},
                new Object[]{0, SMALL_W, SMALL_H});
        call(wm, "setForcedDisplayDensity", new Class<?>[]{int.class, int.class},
                new Object[]{0, SMALL_DPI});
    }

    /**
     * Drops the override. Called on every resume, so a heavy app that crashes or is killed cannot leave
     * Home small: the next time Home is in front it is already back at the panel's own size.
     */
    static void exit() {
        Object wm = service();
        if (wm == null) return;
        call(wm, "clearForcedDisplaySize", new Class<?>[]{int.class}, new Object[]{0});
        call(wm, "clearForcedDisplayDensity", new Class<?>[]{int.class}, new Object[]{0});
    }

    /**
     * Opens a heavy app through the launch cover. The screen Home currently shows is captured into a bitmap
     * first, then the cover activity (same pixels, opaque, no window animation) takes over. Only after that
     * does the cover shrink the display and start the app, so the resize is never seen on Home.
     */
    static void launchHeavy(Activity activity, Intent target) {
        frame = capture(activity);
        Intent cover = new Intent(activity, LaunchCoverActivity.class)
                .putExtra(LaunchCoverActivity.EXTRA_TARGET, target)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            activity.startActivity(cover);
            activity.overridePendingTransition(0, 0);
        } catch (RuntimeException e) {
            Bitmap b = frame;
            frame = null;
            if (b != null) b.recycle();
            throw e;
        }
    }

    /** Hands the frozen frame to the cover; null when the capture failed (the cover then shows plain black). */
    static Bitmap takeFrame() {
        Bitmap b = frame;
        frame = null;
        return b;
    }

    private static Bitmap capture(Activity activity) {
        try {
            View root = activity.getWindow().peekDecorView();
            if (root == null || root.getWidth() <= 0 || root.getHeight() <= 0) return null;
            Bitmap bmp = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            root.draw(new Canvas(bmp));
            return bmp;
        } catch (Throwable t) {
            Log.w(TAG, "capture failed: " + t);
            return null;
        }
    }

    // ---- recovery marker shared between Home and the :guard process ----

    /** Marks a watchdog-driven restart; Home keeps the small size while the marker is fresh. */
    static void markRecovering(Context ctx) {
        writeStamp(ctx, RECOVERING_FILE, System.currentTimeMillis());
    }

    static void clearRecovering(Context ctx) {
        delete(ctx, RECOVERING_FILE);
    }

    /** True while the launch guard is restarting the player; a stale marker (crash mid-recovery) is ignored. */
    static boolean isRecovering(Context ctx) {
        long at = readStamp(ctx, RECOVERING_FILE);
        if (at <= 0) return false;
        long age = System.currentTimeMillis() - at;
        if (age < 0 || age > RECOVERING_TTL_MS) {
            delete(ctx, RECOVERING_FILE);
            return false;
        }
        return true;
    }

    /** The recovery cover's resume, so the guard knows the player is covered before it kills it. */
    static void noteCoverFront(Context ctx) {
        writeStamp(ctx, COVER_FRONT_FILE, android.os.SystemClock.uptimeMillis());
    }

    static boolean coverFrontSince(Context ctx, long sinceUptime) {
        return readStamp(ctx, COVER_FRONT_FILE) >= sinceUptime;
    }

    static void clearCoverFront(Context ctx) {
        delete(ctx, COVER_FRONT_FILE);
    }

    private static void writeStamp(Context ctx, String name, long value) {
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(new File(ctx.getFilesDir(), name), false);
            try {
                out.write(Long.toString(value).getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "write " + name + " failed: " + t);
        }
    }

    private static long readStamp(Context ctx, String name) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(new File(ctx.getFilesDir(), name))))) {
            String line = r.readLine();
            return line == null ? -1 : Long.parseLong(line.trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void delete(Context ctx, String name) {
        try {
            new File(ctx.getFilesDir(), name).delete();
        } catch (Throwable ignored) {
        }
    }

    /** The IWindowManager binder behind WindowManagerGlobal, or null when the platform hides it. */
    private static Object service() {
        try {
            java.lang.reflect.Method m = Class.forName("android.view.WindowManagerGlobal")
                    .getMethod("getWindowManagerService");
            m.setAccessible(true);
            return m.invoke(null);
        } catch (Throwable t) {
            Log.w(TAG, "service unavailable: " + t);
            return null;
        }
    }

    private static void call(Object target, String name, Class<?>[] types, Object[] args) {
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(name, types);
            m.setAccessible(true);
            m.invoke(target, args);
            Log.i(TAG, name + " ok");
        } catch (Throwable t) {
            Log.w(TAG, name + " failed: " + t);
        }
    }
}
