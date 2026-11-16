package org.siddur.smart;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

/**
 * The day's halachic times for a civil date and location, as this siddur calculates them:
 * <ul>
 *   <li>Netz / Shkia: sunrise / sunset.</li>
 *   <li>Zman hour: the clock time from netz to shkia divided by 10.</li>
 *   <li>Alot: one zman hour before netz. Tzet: 40 clock minutes after shkia.</li>
 *   <li>M"A times count from alot to tzet; Gra times from netz to shkia. Kriat Shema is 1/4 of
 *       the way through, Tefila 1/3, Hatzot 1/2, Mincha Ketana 9.5/12, and Plag halfway from
 *       Mincha Ketana to the end (tzet for M"A, shkia for Gra).</li>
 *   <li>Mincha Gedola: 30 clock minutes after Hatzot (Gra).</li>
 * </ul>
 * Sunrise and sunset are accurate to about a minute.
 */
public final class Zmanim {
    private static final long MINUTE = 60000L;
    private static final long TZET_AFTER_SHKIA = 40 * MINUTE;
    private static final long MINCHA_GEDOLA_AFTER_HATZOT = 30 * MINUTE;

    /** One named time; {@code millis} is -1 when it doesn't occur that day (polar regions). */
    public static final class Zman {
        public final String name;
        public final long millis;

        Zman(String name, long millis) {
            this.name = name;
            this.millis = millis;
        }
    }

    /** The Hebrew date of the civil day's daytime. */
    public final HebrewDate date;
    // Every time is -1 when the sun doesn't both rise and set that day.
    public final long alot, netz, shkia, tzet;
    public final long shemaMA, shemaGra, tefilaMA, tefilaGra, hatzotMA, hatzotGra;
    public final long minchaGedola, minchaKetanaMA, minchaKetanaGra, plagMA, plagGra;
    /** The times shown on the Zmanim screen, in order. */
    public final List<Zman> times;

    private Zmanim(HebrewDate date, long netz, long shkia) {
        this.date = date;
        boolean haveDay = netz > 0 && shkia > netz;
        this.netz = haveDay ? netz : -1;
        this.shkia = haveDay ? shkia : -1;
        alot = haveDay ? netz - (shkia - netz) / 10 : -1;
        tzet = haveDay ? shkia + TZET_AFTER_SHKIA : -1;

        shemaMA = fraction(alot, tzet, 1, 4);
        shemaGra = fraction(this.netz, this.shkia, 1, 4);
        tefilaMA = fraction(alot, tzet, 1, 3);
        tefilaGra = fraction(this.netz, this.shkia, 1, 3);
        hatzotMA = fraction(alot, tzet, 1, 2);
        hatzotGra = fraction(this.netz, this.shkia, 1, 2);
        minchaGedola = haveDay ? hatzotGra + MINCHA_GEDOLA_AFTER_HATZOT : -1;
        minchaKetanaMA = fraction(alot, tzet, 19, 24);       // 9.5 of 12 hours
        minchaKetanaGra = fraction(this.netz, this.shkia, 19, 24);
        plagMA = fraction(minchaKetanaMA, tzet, 1, 2);
        plagGra = fraction(minchaKetanaGra, this.shkia, 1, 2);

        List<Zman> list = new ArrayList<>();
        list.add(new Zman("Alot", alot));
        list.add(new Zman("Zman Kriat Shema M\"A", shemaMA));
        list.add(new Zman("Zman Kriat Shema Gra", shemaGra));
        list.add(new Zman("Zman Tefila M\"A", tefilaMA));
        list.add(new Zman("Zman Tefila Gra", tefilaGra));
        list.add(new Zman("Hatzot", hatzotGra));
        list.add(new Zman("Mincha Gedola", minchaGedola));
        list.add(new Zman("Plag", plagGra));
        list.add(new Zman("Shkia", this.shkia));
        list.add(new Zman("Tzet", tzet));
        times = Collections.unmodifiableList(list);
    }

    /** Zmanim for the civil date containing {@code nowMillis} in {@code zone}. */
    public static Zmanim compute(long nowMillis, double latitude, double longitude, TimeZone zone) {
        Calendar cal = Calendar.getInstance(zone);
        cal.setTime(new Date(nowMillis));
        return compute(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
                latitude, longitude, zone);
    }

    /** Zmanim for the civil date {@code year}-{@code month}-{@code day} (month 1-12) in {@code zone}. */
    public static Zmanim compute(int year, int month, int day, double latitude, double longitude, TimeZone zone) {
        long fixed = HebrewDate.fixedFromGregorian(year, month, day);
        Calendar cal = Calendar.getInstance(zone);
        cal.set(Calendar.YEAR, year);
        cal.set(Calendar.MONTH, month - 1);
        cal.set(Calendar.DAY_OF_MONTH, day);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long midnight = cal.getTime().getTime();

        return new Zmanim(HebrewDate.fromFixed(fixed),
                HalachicDay.sunriseMillis(fixed, midnight, latitude, longitude),
                HalachicDay.sunsetMillis(fixed, midnight, latitude, longitude));
    }

    /** {@code num/den} of the way from {@code start} to {@code end}; -1 if either is missing. */
    private static long fraction(long start, long end, int num, int den) {
        if (start < 0 || end < 0) return -1;
        return start + (end - start) * num / den;
    }

    /** "6:42 AM" in {@code zone}, or "—" for a time that doesn't occur. */
    public static String formatTime(long millis, TimeZone zone) {
        if (millis < 0) return "—";
        Calendar cal = Calendar.getInstance(zone);
        cal.setTime(new Date(millis + 30000)); // round to the nearest minute
        int h = cal.get(Calendar.HOUR_OF_DAY);
        int m = cal.get(Calendar.MINUTE);
        int h12 = h % 12 == 0 ? 12 : h % 12;
        return h12 + ":" + (m < 10 ? "0" : "") + m + (h < 12 ? " AM" : " PM");
    }
}
