package com.burdew.app.core;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Every timestamp in BURDEW is shown in Asmara time (EAT, UTC+3, no daylight saving),
 * whatever time zone the phone is set to — an admin checking from Kigali sees the same
 * times as the provider in Asmara. Records are stored as UTC epoch milliseconds.
 *
 * Dates are shown in the Gregorian calendar (official) and the Ge'ez calendar
 * (used day to day), with Tigrinya month and weekday names.
 */
public final class EritreanTime {
    private EritreanTime() {}

    /** Fixed offset: Eritrea has used UTC+3 without daylight saving for decades. */
    private static final TimeZone EAT = TimeZone.getTimeZone("GMT+03:00");

    private static final String[] GREG_DAYS = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
    private static final String[] GREG_MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    /** Tigrinya weekday names, Sunday first (to match Calendar.DAY_OF_WEEK - 1). */
    private static final String[] TI_DAYS = {"ሰንበት", "ሰኑይ", "ሰሉስ", "ረቡዕ", "ሓሙስ", "ዓርቢ", "ቀዳም"};
    /** Ge'ez months in Tigrinya; the 13th month (Pagume) has 5 or 6 days. */
    private static final String[] GEEZ_MONTHS = {"መስከረም", "ጥቅምቲ", "ሕዳር", "ታሕሳስ", "ጥሪ", "ለካቲት",
            "መጋቢት", "ሚያዝያ", "ግንቦት", "ሰነ", "ሓምለ", "ነሓሰ", "ጳጉሜን"};

    /** Julian Day Number of 1 Meskerem 1 (Amete Mihret epoch). */
    private static final long GEEZ_EPOCH_JDN = 1723856L;

    private static Calendar asmara(long utcMillis) {
        Calendar c = Calendar.getInstance(EAT, Locale.ROOT);
        c.setTimeInMillis(utcMillis);
        return c;
    }

    /** "Wed 09 Dec 2026, 10:42" in Asmara time. */
    public static String gregorian(long utcMillis) {
        Calendar c = asmara(utcMillis);
        return String.format(Locale.ROOT, "%s %02d %s %d, %02d:%02d",
                GREG_DAYS[c.get(Calendar.DAY_OF_WEEK) - 1], c.get(Calendar.DAY_OF_MONTH),
                GREG_MONTHS[c.get(Calendar.MONTH)], c.get(Calendar.YEAR),
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    /** "09 Dec 2026" in Asmara time. */
    public static String gregorianDate(long utcMillis) {
        Calendar c = asmara(utcMillis);
        return String.format(Locale.ROOT, "%02d %s %d", c.get(Calendar.DAY_OF_MONTH),
                GREG_MONTHS[c.get(Calendar.MONTH)], c.get(Calendar.YEAR));
    }

    /** Ge'ez date {year, month (1-13), day} for the Asmara calendar day of this instant. */
    public static int[] geez(long utcMillis) {
        Calendar c = asmara(utcMillis);
        long jdn = julianDayNumber(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
        return geezFromJdn(jdn);
    }

    /** "ረቡዕ 30 ሕዳር 2019 ዓ.ም" */
    public static String geezText(long utcMillis) {
        Calendar c = asmara(utcMillis);
        int[] g = geez(utcMillis);
        return TI_DAYS[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + g[2] + " " + GEEZ_MONTHS[g[1] - 1] + " " + g[0] + " ዓ.ም";
    }

    /** Full stamp used across the app: "Wed 09 Dec 2026, 10:42 EAT · ረቡዕ 30 ሕዳር 2019 ዓ.ም" */
    public static String full(long utcMillis) {
        return gregorian(utcMillis) + " EAT · " + geezText(utcMillis);
    }

    /** Midnight in Asmara for the day containing this instant (for "today" reports). */
    public static long startOfDay(long utcMillis) {
        Calendar c = asmara(utcMillis);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** Midnight in Asmara on the 1st of this instant's (Gregorian) month. */
    public static long startOfMonth(long utcMillis) {
        Calendar c = asmara(startOfDay(utcMillis));
        c.set(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    // Proleptic Gregorian date -> Julian Day Number (Fliegel & Van Flandern).
    static long julianDayNumber(int y, int m, int d) {
        long a = (14 - m) / 12;
        long yy = y + 4800 - a;
        long mm = m + 12 * a - 3;
        return d + (153 * mm + 2) / 5 + 365 * yy + yy / 4 - yy / 100 + yy / 400 - 32045;
    }

    static int[] geezFromJdn(long jdn) {
        // floor division by hand: Math.floorMod/floorDiv only exist from Android 7 (API 24).
        long d = jdn - GEEZ_EPOCH_JDN;
        long q = d >= 0 ? d / 1461 : -((-d + 1460) / 1461);
        long r = d - q * 1461;
        long n = r % 365 + 365 * (r / 1460);
        long year = 4 * q + r / 365 - r / 1460;
        long month = n / 30 + 1;
        long day = n % 30 + 1;
        return new int[]{(int) year, (int) month, (int) day};
    }
}
