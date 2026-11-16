package org.siddur.smart;

import com.codename1.system.NativeInterface;

/**
 * Android's Do Not Disturb (the notification interruption filter). Implemented only on Android;
 * iOS does not let apps change Focus / Do Not Disturb, so there {@link #isSupported()} is false.
 * Use through {@link DoNotDisturb}.
 */
public interface DoNotDisturbNative extends NativeInterface {
    /** Whether the user has granted this app Do Not Disturb access in system settings. */
    boolean hasAccess();

    /** Opens the system screen where the user grants this app Do Not Disturb access. */
    void openAccessSettings();

    /** The current filter, one of Android's {@code NotificationManager.INTERRUPTION_FILTER_*}. */
    int getFilter();

    /** Sets the filter; ignored if access hasn't been granted. */
    void setFilter(int filter);
}
