package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.pm.ChangedPackages;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.ColorSpace;
import android.graphics.Typeface;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Handler;
import java.util.Collections;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.UserManager;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shims for the API 23/24/26 calls this launcher makes, so a minSdk 21 build keeps working.
 *
 * <p>The launcher was written for Android 8.0 and calls these directly. On 5.0 they throw
 * NoSuchMethodError at the first screen. The version check lives here instead of at every call site,
 * and every shim falls back to the behaviour the older release has.
 */
final class ApiCompat {
    private ApiCompat() {}

    // ---- API 23 ----

    static ColorStateList compoundTint(TextView v) {
        return Build.VERSION.SDK_INT >= 23 ? v.getCompoundDrawableTintList() : null;
    }

    static void setCompoundTint(TextView v, ColorStateList tint) {
        if (Build.VERSION.SDK_INT >= 23) v.setCompoundDrawableTintList(tint);
    }

    /**
     * Tints a TextView's compound drawables one by one. android:drawableTint is API 23 and up, so on 5.x the pill
     * icons stay the white they were drawn in and disappear on the white focused pill; Drawable.setTint is API 21.
     */
    static void tintCompoundDrawables(TextView v, int color) {
        for (android.graphics.drawable.Drawable d : v.getCompoundDrawablesRelative()) {
            if (d != null) d.setTint(color);
        }
    }

    static Network activeNetwork(ConnectivityManager cm) {
        return Build.VERSION.SDK_INT >= 23 && cm != null ? cm.getActiveNetwork() : null;
    }

    // ---- API 24 ----

    /** True when the user is unlocked. 5.0/5.1 have no direct-boot split, so always true there. */
    static boolean isUserUnlocked(UserManager um) {
        return Build.VERSION.SDK_INT < 24 || um == null || um.isUserUnlocked();
    }

    static void disableSelf(AccessibilityService s) {
        if (Build.VERSION.SDK_INT >= 24) s.disableSelf();
    }

    static Locale firstLocale(Configuration c) {
        if (Build.VERSION.SDK_INT >= 24) {
            android.os.LocaleList list = c.getLocales();
            if (list != null && !list.isEmpty()) return list.get(0);
        }
        return c.locale != null ? c.locale : Locale.getDefault();
    }

    static void registerDefaultNetwork(ConnectivityManager cm, ConnectivityManager.NetworkCallback cb) {
        if (Build.VERSION.SDK_INT >= 24) {
            cm.registerDefaultNetworkCallback(cb);
            return;
        }
        // API 21-23 have no default-network callback, so the pill never followed Wi-Fi coming up after
        // Home was shown and only refreshed on resume. Watch internet-capable networks instead. Event
        // driven: the system calls back on connect/disconnect only, so there is no poll and no extra
        // wakeup, and the callback object itself is a few hundred bytes.
        try {
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), cb);
        } catch (RuntimeException ignored) {
        }
    }

    static void unregisterNetwork(ConnectivityManager cm, ConnectivityManager.NetworkCallback cb) {
        try {
            cm.unregisterNetworkCallback(cb);
        } catch (RuntimeException ignored) {
        }
    }

    static boolean tvInputHidden(TvInputInfo info, Context ctx) {
        return Build.VERSION.SDK_INT >= 24 && info.isHidden(ctx);
    }

    static CharSequence tvInputCustomLabel(TvInputInfo info, Context ctx) {
        return Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(ctx) : null;
    }

    // A projector has no TV inputs: TvInputManager exists but its binder is null, so every call
    // throws NullPointerException. Each one below answers "no inputs" instead of crashing Home.

    static List<TvInputInfo> tvInputs(TvInputManager tim) {
        if (tim == null) return Collections.emptyList();
        try {
            return tim.getTvInputList();
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
    }

    static void registerTvInput(TvInputManager tim, TvInputManager.TvInputCallback cb, Handler h) {
        if (tim == null) return;
        try {
            tim.registerCallback(cb, h);
        } catch (RuntimeException ignored) { }
    }

    static void unregisterTvInput(TvInputManager tim, TvInputManager.TvInputCallback cb) {
        if (tim == null) return;
        try {
            tim.unregisterCallback(cb);
        } catch (RuntimeException ignored) { }
    }

    static int tvInputState(TvInputManager tim, String id) {
        if (tim == null) return -1;
        try {
            return tim.getInputState(id);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // ---- API 26 ----

    static ColorSpace srgb() {
        return Build.VERSION.SDK_INT >= 26 ? ColorSpace.get(ColorSpace.Named.SRGB) : null;
    }

    static ChangedPackages changedPackages(PackageManager pm, int since) {
        return Build.VERSION.SDK_INT >= 26 ? pm.getChangedPackages(since) : null;
    }

    static Typeface font(Resources res, int id) {
        return Build.VERSION.SDK_INT >= 26 ? res.getFont(id) : null;
    }

    /** File.toPath() and Files.readAllLines are API 26; read the file by hand below that. */
    static List<String> readAllLines(File f) {
        List<String> out = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return java.nio.file.Files.readAllLines(f.toPath());
            } catch (Exception e) {
                return out;
            }
        }
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) out.add(line);
        } catch (Exception e) {
            return new ArrayList<>();
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignored) { }
        }
        return out;
    }
}
