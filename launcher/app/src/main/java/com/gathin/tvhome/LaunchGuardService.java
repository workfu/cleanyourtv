package com.gathin.tvhome;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * Watches a freshly started heavy player for 20 s from its own process (so the low memory killer taking
 * Home's cached process does not take the watcher with it). The player's start occasionally runs away:
 * VmSize climbs about 100 MB/s from ~1.05 GB while LowFree drains from ~200 MB to ~9 MB and the system
 * kills it around the 15th second, at any resolution. When that is seen (or the process is killed under
 * pressure) the guard stops it and reopens it once; a restart after the runaway has been cleaned up is
 * an independent chance and usually holds steady. If the player is still fine at 20 s the guard stops
 * and leaves the device alone.
 *
 * <p>Stopping needs no root: apps run with no_new_privs here, so /sbin/su cannot raise them (am force-stop
 * from the app is denied). Instead the guard puts RecoveryCoverActivity up in front, which pushes the
 * player into the background, and then asks ActivityManager to kill background processes
 * (KILL_BACKGROUND_PROCESSES). The cover hides Home while Home is still at the small size, so the
 * relaunched player starts small and the user never sees Home resized between kill and restart.
 */
public class LaunchGuardService extends Service {
    private static final String TAG = "LaunchGuard";
    static final String ACTION_GUARD = "com.gathin.tvhome.action.GUARD";
    static final String EXTRA_TARGET = "com.gathin.tvhome.extra.TARGET";
    static final String EXTRA_PACKAGE = "com.gathin.tvhome.extra.PACKAGE";
    private static final String CHANNEL = "launch_guard";
    private static final int NOTIFICATION_ID = 0x4755;

    /** How long one launch is watched. */
    private static final long WINDOW_MS = 20_000;
    private static final long POLL_MS = 500;
    /** VmSize of the runaway: a healthy 800x432 start sits near 1.05 GB, the runaway is already past 1.3 GB. */
    private static final long VSIZE_LIMIT_KB = 1_330_000;
    /** LowFree below this, after a drop of at least LOW_FREE_DROP_KB from the launch baseline, is a drained Low zone. */
    private static final long LOW_FREE_FLOOR_KB = 35_000;
    private static final long LOW_FREE_DROP_KB = 80_000;
    /** Automatic restarts allowed for one launch. */
    private static final int MAX_RETRIES = 1;

    private enum Outcome { OK, BALLOON, PRESSURE, DIED, GONE_QUIET, GONE_AWAY }

    private volatile boolean cancelled;
    private Thread worker;

    /** Starts (or re-targets) the guard; called before a heavy player is started. */
    static void start(Context ctx, String pkg, Intent target) {
        try {
            Intent i = new Intent(ctx, LaunchGuardService.class)
                    .setAction(ACTION_GUARD)
                    .putExtra(EXTRA_PACKAGE, pkg)
                    .putExtra(EXTRA_TARGET, target);
            ctx.startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "start failed: " + t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_GUARD.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t);
        }
        String pkg = intent.getStringExtra(EXTRA_PACKAGE);
        Intent target = (Intent) intent.getParcelableExtra(EXTRA_TARGET);
        if (pkg == null || target == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // A newer launch replaces any earlier watch.
        if (worker != null) {
            cancelled = true;
            worker.interrupt();
        }
        cancelled = false;
        worker = new Thread(() -> run(pkg, target), "launch-guard");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        cancelled = true;
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            Api26.guardChannel(this, CHANNEL);
            b = Api26.guardBuilder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        return b.setSmallIcon(R.drawable.ic_home_settings)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.launch_guard_running))
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    private void run(String pkg, Intent target) {
        Thread me = Thread.currentThread();
        int retries = 0;
        // True while the player is expected to be in front (initially, or after our own restart).
        boolean playerInFront = true;
        Context ctx = getApplicationContext();
        try {
            long attemptStart = SystemClock.uptimeMillis();
            while (!cancelled && worker == me) {
                Outcome out = watch(pkg, attemptStart);
                if (out == Outcome.OK) Log.i(TAG, "watch ok: " + pkg + " held steady for " + WINDOW_MS + " ms");
                if (out == Outcome.OK || out == Outcome.GONE_QUIET || out == Outcome.GONE_AWAY) break;
                Log.i(TAG, "launch trouble: " + out + " after " + (SystemClock.uptimeMillis() - attemptStart) + " ms");
                if (retries < MAX_RETRIES) {
                    retries++;
                    LowRes.markRecovering(ctx);
                    playerInFront = false;
                    if (!stopPlayer(ctx, pkg)) {
                        Log.w(TAG, "could not stop " + pkg + "; not retrying");
                        break;
                    }
                    // Let the killed process and its service-restart attempts settle: reopening within a few
                    // hundred milliseconds made the packed shell throw a null-context crash on start.
                    sleep(1500);
                    // Home is in front at the small size now (the marker kept it from restoring); make sure,
                    // then bring the player back. A restarted runaway usually holds steady.
                    LowRes.enter();
                    sleep(120);
                    Log.i(TAG, "restarting " + pkg);
                    launch(target);
                    playerInFront = true;
                    attemptStart = SystemClock.uptimeMillis();
                    // Keep the marker until the restarted player has had time to put its window up.
                    sleep(1500);
                    LowRes.clearRecovering(ctx);
                } else {
                    playerInFront = false;
                    stopPlayer(ctx, pkg);
                    break;
                }
            }
        } catch (InterruptedException ignored) {
            // cancelled by a newer launch or the service going away
        } catch (Throwable t) {
            Log.w(TAG, "guard failed: " + t);
        } finally {
            if (worker == me) {
                // Whatever ended the watch: drop the markers. Unless a player we restarted is still alive in
                // front, the screen is going back to Home: restore the native size first, while the recovery
                // cover still hides Home, and only then dismiss the cover (covers a failed stop, a crashed
                // restart and the final give-up alike).
                boolean homeBound = !playerInFront || findPid(pkg, -1) < 0;
                LowRes.clearRecovering(ctx);
                LowRes.clearCoverFront(ctx);
                if (homeBound) {
                    LowRes.exit();
                    RecoveryCoverActivity.dismiss(ctx);
                }
                stopForeground(true);
                stopSelf();
                // Drop the guard process's pages instead of leaving an empty process cached.
                System.exit(0);
            }
        }
    }

    private Outcome watch(String pkg, long startedAt) throws InterruptedException {
        Thread me = Thread.currentThread();
        long baselineLow = -1, lastLow = -1, minLow = Long.MAX_VALUE;
        boolean seen = false, logged = false;
        long pid = -1;
        while (!cancelled && worker == me) {
            long t = SystemClock.uptimeMillis() - startedAt;
            if (t > WINDOW_MS) return Outcome.OK;
            long lowFree = lowFreeKb();
            if (lowFree >= 0) {
                if (baselineLow < 0) baselineLow = lowFree;
                lastLow = lowFree;
                if (lowFree < minLow) minLow = lowFree;
            }
            pid = findPid(pkg, pid);
            if (pid > 0) {
                seen = true;
                long vsize = vmSizeKb(pid);
                if (!logged && t > 3500) {
                    logged = true;
                    Log.i(TAG, "watch " + pkg + " pid=" + pid + " vsize=" + vsize + "kB lowFree=" + lowFree
                            + "kB baseline=" + baselineLow + "kB");
                }
                if (vsize > VSIZE_LIMIT_KB) return Outcome.BALLOON;
            } else {
                pid = -1;
                if (seen) {
                    // The process vanished before the window ended. Under a drained Low zone that is the low
                    // memory killer having taken it; with memory healthy the app (or user) simply left.
                    boolean pressure = minLow < LOW_FREE_FLOOR_KB || (baselineLow > 0 && lastLow >= 0
                            && baselineLow - lastLow > LOW_FREE_DROP_KB / 2);
                    return pressure ? Outcome.DIED : Outcome.GONE_QUIET;
                }
                if (t > 8000) return Outcome.GONE_QUIET;
            }
            if (baselineLow > LOW_FREE_FLOOR_KB * 2 && lowFree >= 0
                    && lowFree < LOW_FREE_FLOOR_KB && baselineLow - lowFree > LOW_FREE_DROP_KB) {
                return Outcome.PRESSURE;
            }
            sleep(POLL_MS);
        }
        return Outcome.GONE_AWAY;
    }

    /**
     * Puts the recovery cover up and kills the player's background process through ActivityManager. No root
     * involved. Waits for the cover's resume handshake first: before that the player is still foreground and
     * the kill would be a no-op. Returns true when the process is gone.
     */
    private boolean stopPlayer(Context ctx, String pkg) throws InterruptedException {
        long since = SystemClock.uptimeMillis();
        LowRes.clearCoverFront(ctx);
        try {
            startActivity(new Intent(this, RecoveryCoverActivity.class)
                    .putExtra(RecoveryCoverActivity.EXTRA_PACKAGE, pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (Throwable t) {
            Log.w(TAG, "cover start failed: " + t);
        }
        long until = since + 4000;
        while (SystemClock.uptimeMillis() < until && !LowRes.coverFrontSince(ctx, since)) {
            if (cancelled || findPid(pkg, -1) < 0) break;   // gone on its own / watch replaced
            sleep(100);
        }
        // The cover is up; give it a moment to finish and the player to settle as a background process.
        sleep(250);
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        boolean gone = findPid(pkg, -1) < 0;
        for (int attempt = 0; !gone && attempt < 10 && !cancelled; attempt++) {
            if (am != null) {
                try {
                    am.killBackgroundProcesses(pkg);
                } catch (Throwable t) {
                    Log.w(TAG, "killBackgroundProcesses failed: " + t);
                    break;
                }
            }
            gone = waitGone(pkg, 300);
        }
        Log.i(TAG, "stop " + pkg + " -> gone=" + gone);
        return gone;
    }

    private boolean waitGone(String pkg, long ms) throws InterruptedException {
        long until = SystemClock.uptimeMillis() + ms;
        while (SystemClock.uptimeMillis() < until) {
            if (findPid(pkg, -1) < 0) return true;
            sleep(100);
        }
        return findPid(pkg, -1) < 0;
    }

    private void launch(Intent target) {
        try {
            // Clear the dead player's task and start its launcher entry fresh. Reusing the task (the
            // RESET_TASK_IF_NEEDED launch from Home carries) restarts its inner activity directly without the
            // splash entry, and the packed shell then crashes on a null context (getSharedPreferences).
            Intent fresh = new Intent(target).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(fresh);
        } catch (Throwable t) {
            Log.w(TAG, "relaunch failed: " + t);
        }
    }

    private static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }

    private static long lowFreeKb() {
        return memKb("/proc/meminfo", "LowFree:");
    }

    private static long vmSizeKb(long pid) {
        return memKb("/proc/" + pid + "/status", "VmSize:");
    }

    private static long memKb(String path, String key) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(path)), 512)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.startsWith(key)) continue;
                String v = line.substring(key.length()).trim();
                int sp = v.indexOf(' ');
                if (sp > 0) v = v.substring(0, sp);
                return Long.parseLong(v);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static long findPid(String pkg, long hint) {
        if (hint > 0 && matches(hint, pkg)) return hint;
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return -1;
        for (File e : entries) {
            String name = e.getName();
            if (name.isEmpty() || !Character.isDigit(name.charAt(0))) continue;
            long pid;
            try {
                pid = Long.parseLong(name);
            } catch (NumberFormatException ex) {
                continue;
            }
            if (pid > 0 && matches(pid, pkg)) return pid;
        }
        return -1;
    }

    private static boolean matches(long pid, String pkg) {
        try (FileInputStream in = new FileInputStream("/proc/" + pid + "/cmdline")) {
            byte[] buf = new byte[256];
            int n = in.read(buf);
            if (n <= 0) return false;
            int end = 0;
            while (end < n && buf[end] != 0) end++;
            return new String(buf, 0, end, "UTF-8").equals(pkg);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
