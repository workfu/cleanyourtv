package com.gathin.tvhome;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * adbd 看门狗：常驻在默认桌面进程内，不依赖外部脚本或 Mac。
 *
 * 判据与设备端 tvguard.sh v10 一致：adbd 进程真的存在、且 5555 在 LISTEN 才算健康
 * （init 在 adbd 死后仍保留 listen socket，所以"端口在听"不能当作活着）。
 * 连续 2 个 tick(共 10 秒) 异常、且距上次动作 ≥90 秒才恢复：
 *   进程不存在 → ctl.start（SVC_DISABLED 只有 start 有效）
 *   进程存在   → ctl.restart（重建 socket）
 * 开机 150 秒内或 init.svc.adbd=starting 时只观察不动作。
 */
final class AdbdGuard {
    private static final String TAG = "TvHome.AdbdGuard";
    private static final int POLL_MS = 5000;
    private static final int FAIL_TICKS = 2;
    private static final int COOLDOWN_MS = 90_000;
    private static final int BOOT_GRACE_S = 150;

    private static boolean started;

    private AdbdGuard() {}

    /** Idempotent: starts one daemon thread per launcher process. */
    static synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "adbd-guard");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        int fail = 0;
        long lastTry = android.os.SystemClock.elapsedRealtime() - COOLDOWN_MS;
        while (true) {
            try {
                boolean proc = adbdPresent();
                int listen = listenCount(); // -1 = /proc/net/tcp 不可读
                boolean healthy = proc && (listen < 0 || listen > 0);
                boolean guard = uptimeSec() < BOOT_GRACE_S || "starting".equals(prop("init.svc.adbd"));
                if (healthy || guard) {
                    fail = 0;
                } else {
                    fail++;
                    if (fail >= FAIL_TICKS && android.os.SystemClock.elapsedRealtime() - lastTry >= COOLDOWN_MS) {
                        lastTry = android.os.SystemClock.elapsedRealtime();
                        fail = 0;
                        String act = proc ? "restart" : "start";
                        Log.i(TAG, "adbd abnormal (proc=" + (proc ? 1 : 0) + " listen=" + listen + ") -> ctl." + act);
                        ctl(act);
                        sleep(6000);
                        boolean p1 = adbdPresent();
                        int l1 = listenCount();
                        if (p1 && (l1 < 0 || l1 > 0)) {
                            Log.i(TAG, "recovered by ctl." + act + " (listen=" + l1 + ")");
                        } else {
                            String act2 = "start".equals(act) ? "restart" : "start";
                            Log.i(TAG, "ctl." + act + " ineffective (proc=" + (p1 ? 1 : 0) + " listen=" + l1 + ") -> ctl." + act2);
                            ctl(act2);
                            sleep(6000);
                            boolean p2 = adbdPresent();
                            int l2 = listenCount();
                            boolean ok = p2 && (l2 < 0 || l2 > 0);
                            Log.i(TAG, "ctl." + act2 + (ok ? " recovered" : " still failed") + " (proc=" + (p2 ? 1 : 0) + " listen=" + l2 + ")");
                        }
                    }
                }
                sleep(POLL_MS);
            } catch (Throwable t) {
                Log.w(TAG, "tick error: " + t);
                sleep(POLL_MS);
            }
        }
    }

    /** True when some /proc/<pid>/stat has comm == adbd. */
    private static boolean adbdPresent() {
        File[] procs = new File("/proc").listFiles();
        if (procs == null) return false;
        byte[] buf = new byte[128];
        for (File p : procs) {
            String name = p.getName();
            if (name.isEmpty() || name.charAt(0) < '0' || name.charAt(0) > '9') continue;
            FileInputStream in = null;
            try {
                in = new FileInputStream(new File(p, "stat"));
                int n = in.read(buf);
                if (n <= 0) continue;
                int open = -1;
                for (int i = 0; i < n; i++) {
                    if (buf[i] == '(') { open = i; break; }
                }
                if (open < 0 || open + 6 > n) continue;
                if (buf[open + 1] == 'a' && buf[open + 2] == 'd' && buf[open + 3] == 'b'
                        && buf[open + 4] == 'd' && buf[open + 5] == ')') return true;
            } catch (Throwable ignored) {
                // process vanished between list and open
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    /** LISTEN sockets on 5555; -1 when /proc/net/tcp cannot be read (then rely on process only). */
    private static int listenCount() {
        FileInputStream in = null;
        BufferedReader br = null;
        try {
            in = new FileInputStream("/proc/net/tcp");
            br = new BufferedReader(new InputStreamReader(in, "US-ASCII"));
            int count = 0;
            br.readLine(); // header
            String line;
            while ((line = br.readLine()) != null) {
                // sl local_address rem_address st ...   local_address ends with :15B3 (5555), st 0A = LISTEN
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 4) continue;
                if (!parts[1].endsWith(":15B3")) continue;
                if ("0A".equals(parts[3])) count++;
            }
            return count;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) {}
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static long uptimeSec() {
        FileInputStream in = null;
        try {
            in = new FileInputStream("/proc/uptime");
            byte[] b = new byte[32];
            int n = in.read(b);
            if (n <= 0) return 99999;
            long v = 0;
            for (int i = 0; i < n; i++) {
                char c = (char) b[i];
                if (c == '.') break;
                if (c < '0' || c > '9') break;
                v = v * 10 + (c - '0');
            }
            return v;
        } catch (Throwable t) {
            return 99999;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return v == null ? null : v.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** setprop ctl.<act> adbd: /system/bin/setprop first (exit code checked), SystemProperties as fallback. */
    private static void ctl(String act) {
        String k = "ctl." + act;
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/setprop", k, "adbd"});
            int rc = p.waitFor();
            if (rc == 0) return;
            Log.w(TAG, "setprop exit=" + rc);
        } catch (Throwable t) {
            Log.w(TAG, "setprop exec failed: " + t);
        }
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("set", String.class, String.class);
            m.invoke(null, k, "adbd");
        } catch (Throwable t) {
            Log.w(TAG, "SystemProperties.set failed: " + t);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {}
    }
}
