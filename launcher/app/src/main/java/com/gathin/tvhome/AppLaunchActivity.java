package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** Handles market://launch?id=<package> (Android TV Remote "launch app" by package name), which the
 *  stock launcher normally serves: opens the app's TV launch intent, then the phone launch intent. */
public class AppLaunchActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            Uri data = getIntent().getData();
            String pkg = data == null ? null : data.getQueryParameter("id");
            if (pkg != null) {
                Intent launch = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                if (launch == null) launch = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (LowRes.isHeavy(pkg)) {
                        // Same cover as a tile tap so the display is only shrunk out of sight. Home's window is
                        // not ours to capture here, so the cover is plain black.
                        startActivity(new Intent(this, LaunchCoverActivity.class)
                                .putExtra(LaunchCoverActivity.EXTRA_TARGET, launch)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } else {
                        startActivity(launch);
                    }
                }
            }
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
        finish();
    }
}
