package org.siddur.smart;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import com.codename1.impl.android.AndroidNativeUtil;

/** Android implementation of {@link DoNotDisturbNative}. */
public class DoNotDisturbNativeImpl {
    private NotificationManager manager() {
        return (NotificationManager) AndroidNativeUtil.getContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
    }

    public boolean hasAccess() {
        return manager().isNotificationPolicyAccessGranted();
    }

    /**
     * Opens this app's own Do Not Disturb access switch where the system has that screen, and
     * otherwise the list of apps with the switch next to each one.
     */
    public void openAccessSettings() {
        Context context = AndroidNativeUtil.getContext();
        Intent detail = new Intent("android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS",
                Uri.parse("package:" + context.getPackageName()));
        detail.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(detail);
            return;
        } catch (RuntimeException notAvailable) {
            // Not every Android version or vendor has the per-app screen; fall back to the list.
        }
        Intent list = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
        list.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(list);
    }

    public int getFilter() {
        return manager().getCurrentInterruptionFilter();
    }

    public void setFilter(int filter) {
        NotificationManager m = manager();
        if (m.isNotificationPolicyAccessGranted()) m.setInterruptionFilter(filter);
    }

    public boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
    }
}
