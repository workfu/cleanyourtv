package com.gathin.tvhome;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;

/**
 * The handful of wallpaper calls that only exist from API 26. Kept in their own class so the fields are
 * never resolved on Android 5.0: a {@code BitmapFactory.Options.inPreferredColorSpace} reference in a method
 * that runs on 5.0 throws {@code NoSuchFieldError} even when a version check would have skipped it.
 */
final class Api26 {

    private Api26() {
    }

    static void preferredColorSpace(BitmapFactory.Options options) {
        options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
    }

    static Bitmap toHardware(Bitmap bitmap) {
        return bitmap.copy(Bitmap.Config.HARDWARE, false);
    }

    static void guardChannel(Context ctx, String id) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(id, "Launch guard", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    static Notification.Builder guardBuilder(Context ctx, String channel) {
        return new Notification.Builder(ctx, channel);
    }
}
