package org.siddur.smart;

import com.codename1.io.Preferences;
import com.codename1.io.Storage;
import com.codename1.system.NativeLookup;
import com.codename1.ui.Command;
import com.codename1.ui.Dialog;
import com.codename1.ui.Display;

/**
 * Turns Do Not Disturb on while the siddur is in the foreground and puts it back when the app
 * leaves. Android only (see {@link DoNotDisturbNative}); elsewhere every method does nothing.
 *
 * <p>Android requires the user to grant "Do Not Disturb access" in system settings. Until they do,
 * each time the app comes to the foreground it explains this and offers to open the setting,
 * unless the user chose "Don't ask again". The setting can also be opened from the menu.
 */
final class DoNotDisturb {
    /** {@code NotificationManager.INTERRUPTION_FILTER_ALL}: Do Not Disturb is off. */
    private static final int FILTER_ALL = 1;
    /** {@code NotificationManager.INTERRUPTION_FILTER_PRIORITY}: what the system Do Not Disturb toggle uses. */
    private static final int FILTER_PRIORITY = 2;
    private static final String NEVER_ASK_KEY = "siddur.dndNeverAsk";
    /**
     * Saved copy of {@link #turnedOn}. If the app is killed while open (a reinstall, a crash, a
     * force-stop) it gets no chance to turn Do Not Disturb off, and without this note the next
     * start would take Do Not Disturb for the user's own and never turn it off.
     */
    private static final String TURNED_ON_KEY = "siddur.dndTurnedOn";

    private final DoNotDisturbNative dnd;
    /** True while Do Not Disturb is on because this app turned it on. */
    private boolean turnedOn;
    /** True while the permission prompt is showing, so it isn't stacked twice. */
    private boolean prompting;

    DoNotDisturb() {
        DoNotDisturbNative found = null;
        try {
            found = NativeLookup.create(DoNotDisturbNative.class);
        } catch (Throwable t) {
            com.codename1.io.Log.e(t);
        }
        dnd = found != null && found.isSupported() ? found : null;
    }

    /** Whether this device lets the app control Do Not Disturb at all. */
    boolean isSupported() {
        return dnd != null;
    }

    /** Called when the app comes to the foreground. */
    void turnOn() {
        if (dnd == null || turnedOn) return;
        if (!dnd.hasAccess()) {
            askForAccess();
            return;
        }
        int filter = dnd.getFilter();
        if (Preferences.get(TURNED_ON_KEY, false)) {
            // This app turned it on last time and was killed before it could turn it off. Still in
            // the mode the app sets: it is ours, so keep it on now and turn it off on leaving.
            if (filter == FILTER_PRIORITY) {
                turnedOn = true;
                return;
            }
            Preferences.delete(TURNED_ON_KEY); // changed by the user meanwhile: theirs now
        }
        // If Do Not Disturb is already on (set by the user or a schedule), leave it alone and
        // don't turn it off later either.
        if (filter != FILTER_ALL) return;
        dnd.setFilter(FILTER_PRIORITY);
        turnedOn = true;
        Preferences.set(TURNED_ON_KEY, true);
    }

    /** Called when the app leaves the foreground. */
    void restore() {
        if (dnd == null || !turnedOn) return;
        turnedOn = false;
        Preferences.delete(TURNED_ON_KEY);
        // Only undo our own change: if the user switched modes meanwhile, keep their choice.
        if (dnd.hasAccess() && dnd.getFilter() == FILTER_PRIORITY) dnd.setFilter(FILTER_ALL);
    }

    /**
     * Opens the system screen with this app's Do Not Disturb access switch. When the user comes
     * back, the app returns to the foreground and {@link #turnOn()} runs again.
     */
    void openSettings() {
        if (dnd != null) dnd.openAccessSettings();
    }

    private void askForAccess() {
        if (prompting || Storage.getInstance().readObject(NEVER_ASK_KEY) != null) return;
        prompting = true;
        // Shown after the current event so the main screen is up first.
        Display.getInstance().callSerially(() -> {
            Command open = new Command("Open settings");
            Command later = new Command("Not now");
            Command never = new Command("Don't ask again");
            Command chosen = Dialog.show("Do Not Disturb",
                    "The siddur can silence notifications while it is open. To allow this, turn on "
                            + "Do Not Disturb access for this app on the next screen.",
                    new Command[] {open, later, never}, Dialog.TYPE_INFO, null, 0);
            prompting = false;
            if (chosen == open) {
                openSettings();
            } else if (chosen == never) {
                Storage.getInstance().writeObject(NEVER_ASK_KEY, Boolean.TRUE);
            }
        });
    }
}
