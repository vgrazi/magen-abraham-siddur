package org.siddur.smart;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Works out which content conditions apply on a given Hebrew day.
 *
 * <p>Content in the JSON is tagged with {@code "conditional": "<id>"} (or a list of ids, meaning
 * "any of these"). Tagged content is shown only when one of its ids is active. Unrecognised ids
 * are never active, so mistyped or unimplemented tags are hidden (and logged once).
 */
public final class DayConditions {
    // Weekdays
    public static final String MONDAY = "monday";
    public static final String THURSDAY = "thursday";
    /**
     * The night that began the current Hebrew day, named the everyday way: "saturday_night" is the
     * night after Shabbat, which is the start of the Hebrew Sunday. Indexed by
     * {@link HebrewDate#dayOfWeek()} (0 = Sunday). Used for the sentence of Ana Bechoah said each night.
     */
    public static final String[] NIGHTS = {"saturday_night", "sunday_night", "monday_night",
            "tuesday_night", "wednesday_night", "thursday_night", "friday_night"};
    // Fasts
    public static final String TZOM_GEDALIA = "tzom_gedalia";
    public static final String ASARA_BETEVET = "asara_betevet";
    public static final String SHIVA_ASAR_BETAMUZ = "shiva_asar_betamuz";
    public static final String TISHA_BEAV = "tisha_beav";
    public static final String TAANIT_ESTHER = "taanit_esther";
    // Festive days
    public static final String PURIM = "purim";
    public static final String SHUSHAN_PURIM = "shushan_purim";
    public static final String PESACH_SHENI = "pesach_sheni";
    public static final String HANUKKAH = "hanukkah";
    public static final String ROSH_HODESH = "rosh_hodesh";
    public static final String HOL_HAMOED_PESAH = "hol_hamoed_pesah";
    public static final String HOL_HAMOED_SUCCOT = "hol_hamoed_succot";
    public static final String ASERET_YEME_TESHUBAH = "aseret_yeme_teshubah";
    // Seasons
    /** Morid HaTal: from Musaf of the first day of Pesach through Shaharit of Shemini Aseret. */
    public static final String SUMMER = "summer";
    /** Mashiv HaRuach: from Musaf of Shemini Aseret through Shaharit of the first day of Pesach. */
    public static final String WINTER = "winter";
    /** Barechenu: from Pesach until Barech Alenu begins. */
    public static final String BIRKAT_HASHANIM_SUMMER = "birkat_hashanim_summer";
    /** Barech Alenu: from Arbit of 4 December (5th before a Gregorian leap year); 7 Heshvan in Israel. */
    public static final String BIRKAT_HASHANIM_WINTER = "birkat_hashanim_winter";
    // Groups
    public static final String COMMUNAL_FAST = "communal_fast";
    /** Al HaNisim: Hanukkah, or Purim (Shushan Purim in Jerusalem). */
    public static final String HANUKKAH_PURIM = "hanukkah_purim";
    /** The Purim on which Al HaNisim is said here: Purim, or Shushan Purim in Jerusalem. */
    public static final String PURIM_AL_HANISIM = "purim_al_hanisim";
    public static final String ROSH_HODESH_HOL_HAMMOED = "rosh_hodesh_hol_hammoed";
    // Personal (not date-based): only active when switched on by the user.
    public static final String BAD_DREAM = "bad_dream";

    public static final Set<String> KNOWN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            MONDAY, THURSDAY, TZOM_GEDALIA, ASARA_BETEVET, SHIVA_ASAR_BETAMUZ, TISHA_BEAV, TAANIT_ESTHER,
            PURIM, SHUSHAN_PURIM, PESACH_SHENI, HANUKKAH, ROSH_HODESH, HOL_HAMOED_PESAH, HOL_HAMOED_SUCCOT,
            ASERET_YEME_TESHUBAH, SUMMER, WINTER, BIRKAT_HASHANIM_SUMMER, BIRKAT_HASHANIM_WINTER,
            COMMUNAL_FAST, HANUKKAH_PURIM, PURIM_AL_HANISIM, ROSH_HODESH_HOL_HAMMOED, BAD_DREAM,
            NIGHTS[0], NIGHTS[1], NIGHTS[2], NIGHTS[3], NIGHTS[4], NIGHTS[5], NIGHTS[6])));

    /**
     * Never drawn in red: these change every day as a matter of course, so under the "began within
     * the last {@link #HIGHLIGHT_DAYS} days" rule they would be red permanently.
     */
    private static final Set<String> NEVER_HIGHLIGHTED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(NIGHTS)));

    /** Shown in the status line, in this order (groups and seasons omitted). */
    private static final String[] DESCRIBED = {MONDAY, THURSDAY, ROSH_HODESH, ASERET_YEME_TESHUBAH,
            TZOM_GEDALIA, HOL_HAMOED_SUCCOT, HANUKKAH, ASARA_BETEVET, TAANIT_ESTHER, PURIM, SHUSHAN_PURIM,
            HOL_HAMOED_PESAH, PESACH_SHENI, SHIVA_ASAR_BETAMUZ, TISHA_BEAV};

    private static final Set<String> warnedUnknown = new HashSet<>();

    /** Content is highlighted for this many days, counting the day its condition starts. */
    public static final int HIGHLIGHT_DAYS = 30;

    private final Set<String> active;
    /** Active conditions that began within the last {@link #HIGHLIGHT_DAYS} days. */
    private final Set<String> recent;

    private DayConditions(Set<String> active, Set<String> recent) {
        this.active = active;
        this.recent = recent;
    }

    /** Conditions for a resolved day at its location. */
    public static DayConditions forDay(HalachicDay day) {
        return compute(day.date, isInIsrael(day.latitude, day.longitude),
                isInJerusalem(day.latitude, day.longitude), day.beforeMidday);
    }

    /** Conditions for a Hebrew date outside Israel, judged at midday. */
    public static DayConditions forDate(HebrewDate date) {
        return compute(date, false, false, false);
    }

    static DayConditions compute(HebrewDate date, boolean inIsrael, boolean inJerusalem, boolean beforeMidday) {
        Set<String> active = activeOn(date, inIsrael, inJerusalem, beforeMidday);
        // A condition is recent unless it was also active on each of the previous HIGHLIGHT_DAYS days.
        Set<String> recent = new HashSet<>();
        for (int back = 1; back <= HIGHLIGHT_DAYS; back++) {
            Set<String> earlier = activeOn(date.plusDays(-back), inIsrael, inJerusalem, false);
            for (String id : active) {
                if (!earlier.contains(id) && !NEVER_HIGHLIGHTED.contains(id)) recent.add(id);
            }
        }
        return new DayConditions(active, recent);
    }

    private static Set<String> activeOn(HebrewDate date, boolean inIsrael, boolean inJerusalem,
            boolean beforeMidday) {
        Set<String> active = new HashSet<>();
        int dow = date.dayOfWeek();
        int m = date.month;
        int d = date.day;
        int y = date.year;
        boolean shabbat = dow == 6;
        boolean sunday = dow == 0;

        if (dow == 1) active.add(MONDAY);
        if (dow == 4) active.add(THURSDAY);
        active.add(NIGHTS[dow]);

        // Fasts that fall on Shabbat are postponed to Sunday (Taanit Esther is moved earlier instead).
        if (m == HebrewDate.TISHREI && ((d == 3 && !shabbat) || (d == 4 && sunday))) active.add(TZOM_GEDALIA);
        if (m == HebrewDate.TEVET && d == 10) active.add(ASARA_BETEVET); // never falls on Shabbat
        if (m == HebrewDate.TAMMUZ && ((d == 17 && !shabbat) || (d == 18 && sunday))) active.add(SHIVA_ASAR_BETAMUZ);
        if (m == HebrewDate.AV && ((d == 9 && !shabbat) || (d == 10 && sunday))) active.add(TISHA_BEAV);

        int adar = HebrewDate.purimMonth(y);
        if (m == adar) {
            // When 13 Adar is Shabbat the fast is brought forward to Thursday the 11th.
            if ((d == 13 && !shabbat) || (d == 11 && dow == 4)) active.add(TAANIT_ESTHER);
            if (d == 14) active.add(PURIM);
            if (d == 15) active.add(SHUSHAN_PURIM);
        }

        if (m == HebrewDate.IYAR && d == 14) active.add(PESACH_SHENI);

        long hanukkahDay = date.fixed - HebrewDate.toFixed(y, HebrewDate.KISLEV, 25);
        if (hanukkahDay >= 0 && hanukkahDay < 8) active.add(HANUKKAH);

        // 1 Tishrei is Rosh Hashanah, not Rosh Hodesh.
        if (d == 30 || (d == 1 && m != HebrewDate.TISHREI)) active.add(ROSH_HODESH);

        // Hol HaMoed: Yom Tov is one day in Israel, two days elsewhere. Hoshana Rabbah (21 Tishrei) included.
        int firstHolHamoed = inIsrael ? 16 : 17;
        if (m == HebrewDate.NISAN && d >= firstHolHamoed && d <= 20) active.add(HOL_HAMOED_PESAH);
        if (m == HebrewDate.TISHREI && d >= firstHolHamoed && d <= 21) active.add(HOL_HAMOED_SUCCOT);

        if (m == HebrewDate.TISHREI && d <= 10) active.add(ASERET_YEME_TESHUBAH);

        addRainSeason(active, date, beforeMidday);
        addBirkatHashanimSeason(active, date, inIsrael);

        if (active.contains(TZOM_GEDALIA) || active.contains(ASARA_BETEVET) || active.contains(SHIVA_ASAR_BETAMUZ)
                || active.contains(TISHA_BEAV) || active.contains(TAANIT_ESTHER)) {
            active.add(COMMUNAL_FAST);
        }
        if (active.contains(inJerusalem ? SHUSHAN_PURIM : PURIM)) active.add(PURIM_AL_HANISIM);
        if (active.contains(HANUKKAH) || active.contains(PURIM_AL_HANISIM)) active.add(HANUKKAH_PURIM);
        if (active.contains(ROSH_HODESH) || active.contains(HOL_HAMOED_PESAH) || active.contains(HOL_HAMOED_SUCCOT)) {
            active.add(ROSH_HODESH_HOL_HAMMOED);
        }
        return active;
    }

    /**
     * Mashiv HaRuach (winter) / Morid HaTal (summer). The switch happens at Musaf on 15 Nisan and on
     * 22 Tishrei (Shemini Aseret). On those days the old wording is still said at Arbit and Shaharit,
     * so before midday both are active; from midday only the new one.
     */
    private static void addRainSeason(Set<String> active, HebrewDate date, boolean beforeMidday) {
        long pesach = HebrewDate.toFixed(date.year, HebrewDate.NISAN, 15);
        long sheminiAseret = HebrewDate.toFixed(date.year, HebrewDate.TISHREI, 22);
        long f = date.fixed;
        if (f == pesach) {
            active.add(SUMMER);
            if (beforeMidday) active.add(WINTER);
        } else if (f == sheminiAseret) {
            active.add(WINTER);
            if (beforeMidday) active.add(SUMMER);
        } else if (f > sheminiAseret && f < pesach) { // the Hebrew year runs Tishrei → Elul
            active.add(WINTER);
        } else {
            active.add(SUMMER);
        }
    }

    /**
     * Barech Alenu (winter) / Barechenu (summer). Winter starts at Arbit of 7 Heshvan in Israel; elsewhere
     * at Arbit of 4 December, or 5 December when the following February has 29 days (rule valid
     * 1900-2099). "Arbit of 4 December" begins the Hebrew day whose daytime is 5 December. Winter ends
     * at Pesach.
     */
    private static void addBirkatHashanimSeason(Set<String> active, HebrewDate date, boolean inIsrael) {
        long f = date.fixed;
        long pesach = HebrewDate.toFixed(date.year, HebrewDate.NISAN, 15);
        if (f >= pesach) {
            active.add(BIRKAT_HASHANIM_SUMMER);
            return;
        }
        long winterStart;
        if (inIsrael) {
            winterStart = HebrewDate.toFixed(date.year, HebrewDate.HESHVAN, 7);
        } else {
            int gYear = gregorianYear(HebrewDate.toFixed(date.year, HebrewDate.TISHREI, 1));
            int nextYear = gYear + 1;
            boolean nextFebHas29 = (nextYear % 4 == 0) && (nextYear % 100 != 0 || nextYear % 400 == 0);
            winterStart = HebrewDate.fixedFromGregorian(gYear, 12, nextFebHas29 ? 6 : 5);
        }
        active.add(f >= winterStart ? BIRKAT_HASHANIM_WINTER : BIRKAT_HASHANIM_SUMMER);
    }

    private static int gregorianYear(long fixed) {
        int year = (int) (fixed / 365.2425) + 1;
        while (HebrewDate.fixedFromGregorian(year, 1, 1) > fixed) year--;
        while (HebrewDate.fixedFromGregorian(year + 1, 1, 1) <= fixed) year++;
        return year;
    }

    /** Rough bounding box for the Land of Israel (used for one-day Yom Tov and Barech Alenu). */
    static boolean isInIsrael(double lat, double lon) {
        return lat >= 29.4 && lat <= 33.4 && lon >= 34.2 && lon <= 35.9;
    }

    /** Within about 10 km of the Old City (Purim on 15 Adar). */
    static boolean isInJerusalem(double lat, double lon) {
        double dLat = lat - 31.777;
        double dLon = (lon - 35.234) * 0.85; // cos(31.8°)
        return dLat * dLat + dLon * dLon < 0.09 * 0.09;
    }

    /** Returns a copy with a user-selected personal condition (e.g. {@link #BAD_DREAM}) switched on. */
    public DayConditions with(String id) {
        Set<String> copy = new HashSet<>(active);
        copy.add(id);
        return new DayConditions(copy, recent);
    }

    public boolean isActive(String id) {
        return active.contains(id);
    }

    /**
     * Decides whether content tagged with {@code conditional} should be shown.
     * {@code null} means untagged (always shown); a String or List of Strings means "any of".
     */
    public boolean shouldShow(Object conditional) {
        if (conditional == null) return true;
        List<String> ids = new ArrayList<>();
        if (conditional instanceof String) {
            ids.add((String) conditional);
        } else if (conditional instanceof List) {
            for (Object o : (List<?>) conditional) if (o instanceof String) ids.add((String) o);
        }
        for (String id : ids) {
            if (!KNOWN.contains(id) && warnedUnknown.add(id)) {
                com.codename1.io.Log.p("Unknown content condition '" + id + "' - content hidden");
            }
            if (active.contains(id)) return true;
        }
        return false;
    }

    /**
     * Whether content tagged with {@code conditional} should be highlighted: one of its tags is
     * active and started within the last {@link #HIGHLIGHT_DAYS} days. Untagged content and
     * personal conditions like {@link #BAD_DREAM} are never highlighted.
     */
    public boolean isRecent(Object conditional) {
        if (conditional instanceof String) return recent.contains(conditional);
        if (conditional instanceof List) {
            for (Object o : (List<?>) conditional) {
                if (recent.contains(o)) return true;
            }
        }
        return false;
    }

    /** Active day conditions, for display. */
    public List<String> describe() {
        List<String> out = new ArrayList<>();
        for (String id : DESCRIBED) if (active.contains(id)) out.add(id);
        return out;
    }
}
