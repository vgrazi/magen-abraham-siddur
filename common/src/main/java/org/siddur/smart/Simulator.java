package org.siddur.smart;

import com.codename1.components.SpanLabel;
import com.codename1.ui.Button;
import com.codename1.ui.CheckBox;
import com.codename1.ui.Command;
import com.codename1.ui.Container;
import com.codename1.ui.Display;
import com.codename1.ui.Form;
import com.codename1.ui.Label;
import com.codename1.ui.TextField;
import com.codename1.ui.layouts.BoxLayout;
import com.codename1.ui.layouts.GridLayout;
import com.codename1.ui.spinner.Picker;
import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;

/**
 * Testing aid: overrides the date, time and location the app uses to decide which content to show.
 * The settings are kept in memory only, so restarting the app always returns to real values.
 */
public final class Simulator {
    /** A named location with its IANA time zone. */
    static final class Place {
        final String name;
        final double latitude;
        final double longitude;
        final String timeZone;

        Place(String name, double latitude, double longitude, String timeZone) {
            this.name = name;
            this.latitude = latitude;
            this.longitude = longitude;
            this.timeZone = timeZone;
        }
    }

    private static final String CUSTOM = "Custom…";
    static final Place[] PLACES = {
            new Place("Brooklyn, NY", 40.61, -73.96, "America/New_York"),
            new Place("Deal, NJ", 40.25, -74.00, "America/New_York"),
            new Place("Jerusalem", 31.78, 35.22, "Asia/Jerusalem"),
            new Place("Tel Aviv", 32.08, 34.78, "Asia/Jerusalem"),
            new Place("Mexico City", 19.43, -99.13, "America/Mexico_City"),
            new Place("Panama City", 8.98, -79.52, "America/Panama"),
            new Place("São Paulo", -23.55, -46.63, "America/Sao_Paulo"),
            new Place("Buenos Aires", -34.60, -58.38, "America/Argentina/Buenos_Aires"),
            new Place("London", 51.51, -0.13, "Europe/London"),
            new Place("Los Angeles", 34.05, -118.24, "America/Los_Angeles"),
    };

    /** Conditions offered by "Jump to next…", with display names. */
    private static final String[][] JUMP_TARGETS = {
            {"Monday", DayConditions.MONDAY},
            {"Thursday", DayConditions.THURSDAY},
            {"Tzom Gedalia", DayConditions.TZOM_GEDALIA},
            {"Asara BeTevet", DayConditions.ASARA_BETEVET},
            {"Shiva Asar BeTammuz", DayConditions.SHIVA_ASAR_BETAMUZ},
            {"Tisha BeAv", DayConditions.TISHA_BEAV},
            {"Taanit Esther", DayConditions.TAANIT_ESTHER},
            {"Purim", DayConditions.PURIM},
            {"Shushan Purim", DayConditions.SHUSHAN_PURIM},
            {"Pesach Sheni", DayConditions.PESACH_SHENI},
            {"Hanukkah", DayConditions.HANUKKAH},
            {"Rosh Hodesh", DayConditions.ROSH_HODESH},
            {"Aseret Yeme Teshubah", DayConditions.ASERET_YEME_TESHUBAH},
            {"Hol HaMoed Pesah", DayConditions.HOL_HAMOED_PESAH},
            {"Hol HaMoed Succot", DayConditions.HOL_HAMOED_SUCCOT},
            {"Winter (Mashiv HaRuach)", DayConditions.WINTER},
            {"Summer (Morid HaTal)", DayConditions.SUMMER},
            {"Barech Alenu", DayConditions.BIRKAT_HASHANIM_WINTER},
            {"Barechenu", DayConditions.BIRKAT_HASHANIM_SUMMER},
    };

    private boolean enabled;
    private int year, month, day;   // civil date at the simulated location (month 1-12)
    private int minuteOfDay = 12 * 60;
    private Place place = PLACES[0];

    Simulator() {
        Calendar now = Calendar.getInstance();
        year = now.get(Calendar.YEAR);
        month = now.get(Calendar.MONTH) + 1;
        day = now.get(Calendar.DAY_OF_MONTH);
        minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
    }

    public boolean isEnabled() { return enabled; }
    public double latitude() { return place.latitude; }
    public double longitude() { return place.longitude; }
    public TimeZone timeZone() { return TimeZone.getTimeZone(place.timeZone); }

    /** Changes the simulated civil date ({@code month} 1-12), keeping the time and location. */
    public void setDate(int year, int month, int day) {
        this.year = year;
        this.month = month;
        this.day = day;
    }

    /** The simulated instant: the chosen wall-clock time in the chosen location's time zone. */
    public long millis() {
        Calendar cal = Calendar.getInstance(timeZone());
        cal.set(Calendar.YEAR, year);
        cal.set(Calendar.MONTH, month - 1);
        cal.set(Calendar.DAY_OF_MONTH, day);
        cal.set(Calendar.HOUR_OF_DAY, minuteOfDay / 60);
        cal.set(Calendar.MINUTE, minuteOfDay % 60);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTime().getTime();
    }

    public String describe() {
        return place.name + ", " + year + "-" + pad(month) + "-" + pad(day) + " "
                + pad(minuteOfDay / 60) + ":" + pad(minuteOfDay % 60) + " local time";
    }

    /** Opens the simulator screen; {@code onApply} runs after the user applies or turns it off. */
    public void show(final Form back, final Runnable onApply) {
        final Form form = new Form("Simulator", BoxLayout.y());
        form.setScrollableY(true);

        final CheckBox enable = new CheckBox("Use simulated date, time and location");
        enable.setSelected(true);

        final Picker date = new Picker();
        date.setType(Display.PICKER_TYPE_DATE);
        date.setDate(dateInDeviceZone(year, month, day));

        final Picker time = new Picker();
        time.setType(Display.PICKER_TYPE_TIME);
        time.setTime(minuteOfDay);

        String[] names = new String[PLACES.length + 1];
        for (int i = 0; i < PLACES.length; i++) names[i] = PLACES[i].name;
        names[PLACES.length] = CUSTOM;
        final Picker location = new Picker();
        location.setType(Display.PICKER_TYPE_STRINGS);
        location.setStrings(names);
        boolean preset = indexOf(place) >= 0;
        location.setSelectedString(preset ? place.name : CUSTOM);

        final TextField lat = new TextField(String.valueOf(place.latitude), "Latitude", 10, TextField.DECIMAL);
        final TextField lon = new TextField(String.valueOf(place.longitude), "Longitude", 10, TextField.DECIMAL);
        final TextField zone = new TextField(place.timeZone, "Time zone (e.g. Asia/Jerusalem)", 20, TextField.ANY);
        final Container custom = new Container(BoxLayout.y());
        custom.addAll(new Label("Latitude (north +)"), lat, new Label("Longitude (east +)"), lon,
                new Label("Time zone"), zone);
        custom.setHidden(preset);

        location.addActionListener(e -> {
            boolean isCustom = CUSTOM.equals(location.getSelectedString());
            Place p = placeNamed(location.getSelectedString());
            if (p != null) {
                lat.setText(String.valueOf(p.latitude));
                lon.setText(String.valueOf(p.longitude));
                zone.setText(p.timeZone);
            }
            custom.setHidden(!isCustom);
            form.revalidate();
        });

        final SpanLabel preview = new SpanLabel("");
        preview.setTextUIID("SmallLabel");

        String[] jumpNames = new String[JUMP_TARGETS.length];
        for (int i = 0; i < JUMP_TARGETS.length; i++) jumpNames[i] = JUMP_TARGETS[i][0];
        final Picker jump = new Picker();
        jump.setType(Display.PICKER_TYPE_STRINGS);
        jump.setStrings(jumpNames);
        jump.setText("Jump to next…");
        jump.addActionListener(e -> {
            String id = jumpId(jump.getSelectedString());
            if (id == null) return;
            Calendar c = Calendar.getInstance();
            c.setTime(date.getDate());
            long start = HebrewDate.fixedFromGregorian(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                    c.get(Calendar.DAY_OF_MONTH)) + 1;
            double la, lo;
            try {
                la = Double.parseDouble(lat.getText().trim());
                lo = Double.parseDouble(lon.getText().trim());
            } catch (RuntimeException ex) {
                la = place.latitude;
                lo = place.longitude;
            }
            boolean israel = DayConditions.isInIsrael(la, lo);
            boolean jerusalem = DayConditions.isInJerusalem(la, lo);
            // A Hebrew year never exceeds 385 days, so every condition recurs within this range.
            for (long f = start; f < start + 400; f++) {
                if (DayConditions.compute(HebrewDate.fromFixed(f), israel, jerusalem, false).isActive(id)) {
                    int[] g = gregorianFromFixed(f);
                    date.setDate(dateInDeviceZone(g[0], g[1], g[2]));
                    time.setTime(12 * 60); // midday, so the date isn't shifted by sunset
                    preview.setText(jump.getSelectedString() + ": " + HebrewDate.fromFixed(f)
                            + " (" + g[0] + "-" + pad(g[1]) + "-" + pad(g[2]) + ")");
                    break;
                }
            }
            jump.setText("Jump to next…");
            form.revalidate();
        });

        Button apply = new Button("Apply");
        apply.addActionListener(e -> {
            Place chosen = placeNamed(location.getSelectedString());
            if (chosen == null) {
                try {
                    String tz = zone.getText().trim();
                    chosen = new Place("Custom (" + lat.getText() + ", " + lon.getText() + ", " + tz + ")",
                            Double.parseDouble(lat.getText().trim()), Double.parseDouble(lon.getText().trim()), tz);
                } catch (RuntimeException ex) {
                    preview.setText("Latitude and longitude must be numbers.");
                    form.revalidate();
                    return;
                }
            }
            place = chosen;
            Calendar c = Calendar.getInstance();
            c.setTime(date.getDate());
            year = c.get(Calendar.YEAR);
            month = c.get(Calendar.MONTH) + 1;
            day = c.get(Calendar.DAY_OF_MONTH);
            minuteOfDay = time.getTime();
            enabled = enable.isSelected();
            back.showBack();
            onApply.run();
        });

        Button off = new Button("Use real date & location");
        off.addActionListener(e -> {
            enabled = false;
            back.showBack();
            onApply.run();
        });

        Container buttons = new Container(new GridLayout(1, 2));
        buttons.addAll(off, apply);

        form.addAll(enable,
                new Label("Date"), date,
                new Label("Time (at the simulated location)"), time,
                new Label("Location"), location, custom,
                jump, preview,
                buttons);

        form.getToolbar().setBackCommand(new Command("Back") {
            @Override
            public void actionPerformed(com.codename1.ui.events.ActionEvent evt) {
                back.showBack();
            }
        });
        form.show();
    }

    private static String jumpId(String name) {
        for (String[] t : JUMP_TARGETS) if (t[0].equals(name)) return t[1];
        return null;
    }

    private static Place placeNamed(String name) {
        for (Place p : PLACES) if (p.name.equals(name)) return p;
        return null;
    }

    private static int indexOf(Place place) {
        for (int i = 0; i < PLACES.length; i++) if (PLACES[i] == place) return i;
        return -1;
    }

    /** Midday on the given civil date in the device's time zone, as the date picker expects. */
    private static Date dateInDeviceZone(int y, int m, int d) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.YEAR, y);
        c.set(Calendar.MONTH, m - 1);
        c.set(Calendar.DAY_OF_MONTH, d);
        c.set(Calendar.HOUR_OF_DAY, 12);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTime();
    }

    private static int[] gregorianFromFixed(long fixed) {
        int y = (int) (fixed / 365.2425) + 1;
        while (HebrewDate.fixedFromGregorian(y, 1, 1) > fixed) y--;
        while (HebrewDate.fixedFromGregorian(y + 1, 1, 1) <= fixed) y++;
        int m = 1;
        while (m < 12 && HebrewDate.fixedFromGregorian(y, m + 1, 1) <= fixed) m++;
        int d = (int) (fixed - HebrewDate.fixedFromGregorian(y, m, 1)) + 1;
        return new int[]{y, m, d};
    }

    private static String pad(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }
}
