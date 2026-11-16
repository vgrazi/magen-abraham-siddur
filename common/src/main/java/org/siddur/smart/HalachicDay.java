package org.siddur.smart;

import com.codename1.util.MathUtil;
import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;

/**
 * Resolves "now" + location to the current Hebrew day. The Hebrew day begins at sunset, so after
 * local sunset the date advances to the next day.
 */
public final class HalachicDay {
    private static final long HOUR = 3600000L;
    private static final long DAY = 24 * HOUR;
    /** Geometric sunset: sun's upper limb on the horizon, with standard refraction. */
    private static final double SUNSET_ZENITH = 90.833;
    private static final long UNIX_EPOCH_FIXED = HebrewDate.fixedFromGregorian(1970, 1, 1);

    /** The Hebrew day in effect. */
    public final HebrewDate date;
    /** Today's local sunset in epoch millis, or -1 if the sun doesn't set (polar regions). */
    public final long sunsetMillis;
    public final boolean afterSunset;
    /**
     * True during the first half of the Hebrew day: from sunset through the night and morning until
     * solar noon (chatzot). Used where wording changes partway through a day (e.g. at Musaf).
     */
    public final boolean beforeMidday;
    public final double latitude;
    public final double longitude;

    private HalachicDay(HebrewDate date, long sunsetMillis, boolean afterSunset, boolean beforeMidday,
                        double latitude, double longitude) {
        this.date = date;
        this.sunsetMillis = sunsetMillis;
        this.afterSunset = afterSunset;
        this.beforeMidday = beforeMidday;
        this.latitude = latitude;
        this.longitude = longitude;
    }

    public static HalachicDay resolve(long nowMillis, double latitude, double longitude) {
        return resolve(nowMillis, latitude, longitude, TimeZone.getDefault());
    }

    /** {@code zone} is the time zone at the location, used to find the local civil date. */
    public static HalachicDay resolve(long nowMillis, double latitude, double longitude, TimeZone zone) {
        Calendar cal = Calendar.getInstance(zone);
        cal.setTime(new Date(nowMillis));
        int y = cal.get(Calendar.YEAR);
        int m = cal.get(Calendar.MONTH) + 1;
        int d = cal.get(Calendar.DAY_OF_MONTH);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long localMidnight = cal.getTime().getTime();

        long fixed = HebrewDate.fixedFromGregorian(y, m, d);
        long sunset = sunsetMillis(fixed, localMidnight, latitude, longitude);
        boolean after = sunset > 0 && nowMillis >= sunset;
        boolean beforeMidday = after || nowMillis < solarNoonMillis(fixed, localMidnight, longitude);
        return new HalachicDay(HebrewDate.fromFixed(after ? fixed + 1 : fixed), sunset, after, beforeMidday,
                latitude, longitude);
    }

    /** Approximate solar noon (within ~16 minutes; ignores the equation of time). */
    static long solarNoonMillis(long fixedDay, long localMidnight, double longitude) {
        long noon = (fixedDay - UNIX_EPOCH_FIXED) * DAY + (long) ((12 - longitude / 15.0) * HOUR);
        long expected = localMidnight + 12 * HOUR;
        while (noon < expected - 12 * HOUR) noon += DAY;
        while (noon > expected + 12 * HOUR) noon -= DAY;
        return noon;
    }

    /**
     * Sunset for a civil date (NOAA / "Almanac for Computers" algorithm, accurate to about a minute).
     * Returns -1 when the sun does not set that day.
     */
    static long sunsetMillis(long fixedDay, long localMidnight, double latitude, double longitude) {
        return sunEventMillis(fixedDay, localMidnight, latitude, longitude, SUNSET_ZENITH, false);
    }

    /** Sunrise for a civil date; -1 when the sun does not rise that day. */
    static long sunriseMillis(long fixedDay, long localMidnight, double latitude, double longitude) {
        return sunEventMillis(fixedDay, localMidnight, latitude, longitude, SUNSET_ZENITH, true);
    }

    /**
     * When the sun's centre crosses {@code zenith} degrees from straight overhead, in the morning
     * ({@code rising}) or the evening, on a civil date. 90.833 is sunrise/sunset; larger values are
     * below the horizon (e.g. 106.1 for dawn at 16.1°). Returns -1 if the sun never gets there.
     */
    static long sunEventMillis(long fixedDay, long localMidnight, double latitude, double longitude,
                               double zenith, boolean rising) {
        long jan1 = HebrewDate.fixedFromGregorian(gregorianYear(fixedDay), 1, 1);
        int dayOfYear = (int) (fixedDay - jan1) + 1;
        double lngHour = longitude / 15.0;
        double t = dayOfYear + (((rising ? 6 : 18) - lngHour) / 24.0);

        double meanAnomaly = 0.9856 * t - 3.289;
        double trueLong = normalize(meanAnomaly + 1.916 * sinDeg(meanAnomaly)
                + 0.020 * sinDeg(2 * meanAnomaly) + 282.634, 360);
        double ra = normalize(Math.toDegrees(MathUtil.atan(0.91764 * Math.tan(Math.toRadians(trueLong)))), 360);
        ra += Math.floor(trueLong / 90) * 90 - Math.floor(ra / 90) * 90;
        ra /= 15.0;

        double sinDec = 0.39782 * sinDeg(trueLong);
        double cosDec = Math.cos(MathUtil.asin(sinDec));
        double cosH = (Math.cos(Math.toRadians(zenith)) - sinDec * sinDeg(latitude))
                / (cosDec * Math.cos(Math.toRadians(latitude)));
        if (cosH > 1 || cosH < -1) return -1;

        double angle = Math.toDegrees(MathUtil.acos(cosH));
        double hourAngle = (rising ? 360 - angle : angle) / 15.0;
        double localMeanTime = hourAngle + ra - 0.06571 * t - 6.622;
        double ut = normalize(localMeanTime - lngHour, 24);

        long utcMidnight = (fixedDay - UNIX_EPOCH_FIXED) * DAY;
        long event = utcMidnight + (long) (ut * HOUR);
        // ut is only known modulo 24h; pick the instant that falls in the local morning or evening.
        long expected = localMidnight + (rising ? 6 : 18) * HOUR;
        while (event < expected - 12 * HOUR) event += DAY;
        while (event > expected + 12 * HOUR) event -= DAY;
        return event;
    }

    private static int gregorianYear(long fixedDay) {
        int year = (int) (fixedDay / 365.2425) + 1;
        while (HebrewDate.fixedFromGregorian(year, 1, 1) > fixedDay) year--;
        while (HebrewDate.fixedFromGregorian(year + 1, 1, 1) <= fixedDay) year++;
        return year;
    }

    private static double sinDeg(double degrees) {
        return Math.sin(Math.toRadians(degrees));
    }

    private static double normalize(double value, double range) {
        double r = value % range;
        return r < 0 ? r + range : r;
    }
}
