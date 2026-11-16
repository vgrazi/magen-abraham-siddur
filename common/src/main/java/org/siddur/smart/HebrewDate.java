package org.siddur.smart;

/**
 * Hebrew (fixed arithmetic) calendar, after Dershowitz &amp; Reingold, "Calendrical Calculations".
 * Pure integer arithmetic with no platform dependencies.
 *
 * <p>Dates are converted through a "fixed" day number (R.D.: day 1 = Monday, 1 January 1 CE, Gregorian).
 * Months use the standard numbering: Nisan = 1 ... Elul = 6, Tishrei = 7 ... Adar = 12, Adar II = 13.
 * In a leap year month 12 is Adar I and month 13 is Adar II.
 */
public final class HebrewDate {
    public static final int NISAN = 1, IYAR = 2, SIVAN = 3, TAMMUZ = 4, AV = 5, ELUL = 6,
            TISHREI = 7, HESHVAN = 8, KISLEV = 9, TEVET = 10, SHEVAT = 11, ADAR = 12, ADAR_II = 13;

    private static final String[] MONTH_NAMES = {"", "Nisan", "Iyar", "Sivan", "Tammuz", "Av", "Elul",
            "Tishrei", "Heshvan", "Kislev", "Tevet", "Shevat", "Adar", "Adar II"};
    private static final String[] DAY_NAMES = {"Sunday", "Monday", "Tuesday", "Wednesday",
            "Thursday", "Friday", "Shabbat"};

    /** Fixed day of 1 Tishrei, year 1 (Julian 7 October 3761 BCE). */
    private static final long EPOCH = -1373427;

    public final int year;
    public final int month;
    public final int day;
    /** The fixed day number this date corresponds to. */
    public final long fixed;

    private HebrewDate(int year, int month, int day, long fixed) {
        this.year = year;
        this.month = month;
        this.day = day;
        this.fixed = fixed;
    }

    public static HebrewDate fromFixed(long fixed) {
        long approx = floorDiv((fixed - EPOCH) * 98496L, 35975351L) + 1;
        int year = (int) approx - 1;
        while (newYear(year + 1) <= fixed) year++;
        int month = fixed < toFixed(year, NISAN, 1) ? TISHREI : NISAN;
        while (fixed > toFixed(year, month, lastDayOfMonth(year, month))) month++;
        int day = (int) (fixed - toFixed(year, month, 1)) + 1;
        return new HebrewDate(year, month, day, fixed);
    }

    public static HebrewDate fromGregorian(int year, int month, int day) {
        return fromFixed(fixedFromGregorian(year, month, day));
    }

    /** 0 = Sunday ... 6 = Shabbat. */
    public int dayOfWeek() {
        return dayOfWeek(fixed);
    }

    public static int dayOfWeek(long fixed) {
        return (int) floorMod(fixed, 7);
    }

    public HebrewDate plusDays(int days) {
        return fromFixed(fixed + days);
    }

    public boolean isLeapYear() {
        return isLeapYear(year);
    }

    /** The month Purim falls in: Adar, or Adar II in a leap year. */
    public static int purimMonth(int year) {
        return isLeapYear(year) ? ADAR_II : ADAR;
    }

    public String monthName() {
        if (month == ADAR && isLeapYear()) return "Adar I";
        return MONTH_NAMES[month];
    }

    public String dayName() {
        return DAY_NAMES[dayOfWeek()];
    }

    @Override
    public String toString() {
        return day + " " + monthName() + " " + year;
    }

    // ---- calendar arithmetic ----

    public static boolean isLeapYear(int year) {
        return floorMod(7L * year + 1, 19) < 7;
    }

    public static int lastMonthOfYear(int year) {
        return isLeapYear(year) ? ADAR_II : ADAR;
    }

    public static long toFixed(int year, int month, int day) {
        long result = newYear(year) + day - 1;
        if (month < TISHREI) {
            for (int m = TISHREI; m <= lastMonthOfYear(year); m++) result += lastDayOfMonth(year, m);
            for (int m = NISAN; m < month; m++) result += lastDayOfMonth(year, m);
        } else {
            for (int m = TISHREI; m < month; m++) result += lastDayOfMonth(year, m);
        }
        return result;
    }

    public static int lastDayOfMonth(int year, int month) {
        switch (month) {
            case IYAR: case TAMMUZ: case ELUL: case TEVET: case ADAR_II:
                return 29;
            case ADAR:
                return isLeapYear(year) ? 30 : 29;
            case HESHVAN:
                return isLongHeshvan(year) ? 30 : 29;
            case KISLEV:
                return isShortKislev(year) ? 29 : 30;
            default:
                return 30;
        }
    }

    private static boolean isLongHeshvan(int year) {
        return daysInYear(year) % 10 == 5;
    }

    private static boolean isShortKislev(int year) {
        return daysInYear(year) % 10 == 3;
    }

    private static long daysInYear(int year) {
        return newYear(year + 1) - newYear(year);
    }

    private static long elapsedDays(int year) {
        long monthsElapsed = floorDiv(235L * year - 234, 19);
        long partsElapsed = 12084 + 13753 * monthsElapsed;
        long days = 29 * monthsElapsed + floorDiv(partsElapsed, 25920);
        return floorMod(3 * (days + 1), 7) < 3 ? days + 1 : days;
    }

    private static int yearLengthCorrection(int year) {
        long ny0 = elapsedDays(year - 1);
        long ny1 = elapsedDays(year);
        long ny2 = elapsedDays(year + 1);
        if (ny2 - ny1 == 356) return 2;
        if (ny1 - ny0 == 382) return 1;
        return 0;
    }

    private static long newYear(int year) {
        return EPOCH + elapsedDays(year) + yearLengthCorrection(year);
    }

    /** Fixed day number of a proleptic Gregorian date (month 1-12). */
    public static long fixedFromGregorian(int year, int month, int day) {
        long y = year - 1;
        long fixed = 365 * y + floorDiv(y, 4) - floorDiv(y, 100) + floorDiv(y, 400)
                + floorDiv(367L * month - 362, 12) + day;
        if (month > 2) {
            boolean leap = (year % 4 == 0) && (year % 100 != 0 || year % 400 == 0);
            fixed -= leap ? 1 : 2;
        }
        return fixed;
    }

    private static long floorDiv(long a, long b) {
        long q = a / b;
        return (a % b != 0 && ((a < 0) != (b < 0))) ? q - 1 : q;
    }

    private static long floorMod(long a, long b) {
        return a - floorDiv(a, b) * b;
    }
}
