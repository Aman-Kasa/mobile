package com.burdew.app.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses structured customer SMS requests such as:
 *
 *   DAVE
 *   SERVICE: ELECTRICITY
 *   NAME: Customer Name
 *   ADDRESS: Mai Temenai, near the school
 *   ACCOUNT: 123456
 *   LOC: 15.32291,38.92513 ~12m
 *
 * The LOC line is written automatically by the Dave Customer app from the phone's GPS
 * (no internet needed). Customers typing by hand may omit it, or paste a Google Maps
 * link that contains coordinates; both are understood.
 *
 * Tolerant of how real phones deliver text: fields may be split by new lines or ';',
 * keys are case-insensitive, '=' works as well as ':', and PHONE defaults to the sender.
 * Pure Java so it can be unit-tested off-device and shared with the customer app.
 */
public final class SmsRequestParser {

    public static final class Result {
        public final boolean valid;
        public final ServiceType service;
        public final String name;
        public final String phone;
        public final String address;
        public final String account;
        public final String note;
        /** Customer position, or null when the message had none (or an unreadable one). */
        public final Double latitude;
        public final Double longitude;
        /** GPS accuracy in metres when the customer app reported it. */
        public final Float accuracy;
        public final List<String> errors;

        Result(ServiceType service, String name, String phone, String address, String account,
               String note, double[] location, Float accuracy, List<String> errors) {
            this.service = service;
            this.name = name;
            this.phone = phone;
            this.address = address;
            this.account = account;
            this.note = note;
            this.latitude = location == null ? null : location[0];
            this.longitude = location == null ? null : location[1];
            this.accuracy = location == null ? null : accuracy;
            this.errors = Collections.unmodifiableList(errors);
            this.valid = errors.isEmpty();
        }

        public boolean hasLocation() { return latitude != null && longitude != null; }
    }

    private static final Map<String, String> KEY_ALIASES = new LinkedHashMap<>();
    static {
        alias("SERVICE", "SERVICE", "TYPE", "SRV");
        alias("NAME", "NAME", "FULLNAME", "CUSTOMER");
        alias("PHONE", "PHONE", "TEL", "MOBILE");
        alias("ADDRESS", "ADDRESS", "ADDR", "AREA");
        alias("ACCOUNT", "ACCOUNT", "ACC", "ACCT", "METER", "REF");
        alias("NOTE", "NOTE", "NOTES", "INFO");
        alias("LOC", "LOC", "LOCATION", "GPS", "COORDS", "MAP");
    }

    private static void alias(String canonical, String... names) {
        for (String n : names) KEY_ALIASES.put(n, canonical);
    }

    /** Decimal coordinate pair, e.g. "15.32291,38.92513" or "15.32291, 38.92513" or "15.3229 38.9251". */
    private static final Pattern PAIR = Pattern.compile("(-?\\d{1,2}\\.\\d{2,})\\s*(?:,|%2C|\\s)\\s*(-?\\d{1,3}\\.\\d{2,})",
            Pattern.CASE_INSENSITIVE);
    /** Coordinates inside map links: geo:lat,lon  …?q=lat,lon  …&ll=lat,lon  …/@lat,lon,17z  …destination=lat,lon */
    private static final Pattern LINK = Pattern.compile(
            "(?:geo:|[?&](?:q|ll|query|daddr|destination|center)=|/@)(-?\\d{1,2}\\.\\d+)\\s*(?:,|%2C)\\s*(-?\\d{1,3}\\.\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACCURACY = Pattern.compile("(?:~|±|\\+/-|ACC(?:URACY)?[:=]?\\s*)(\\d{1,5})\\s*M?",
            Pattern.CASE_INSENSITIVE);

    private SmsRequestParser() {}

    /** Quick check used by the SMS receiver to ignore ordinary personal messages. */
    public static boolean looksLikeRequest(String body) {
        if (body == null) return false;
        String u = body.toUpperCase(Locale.ROOT);
        return u.contains("SERVICE") && (u.contains("ACCOUNT") || u.contains("ACC"));
    }

    public static Result parse(String body, String senderPhone) {
        Map<String, String> fields = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        if (body == null || body.trim().isEmpty()) {
            errors.add("Empty message");
            return new Result(null, null, null, null, null, null, null, null, errors);
        }
        for (String rawLine : body.split("[\\r\\n;]+")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            int sep = indexOfSeparator(line);
            if (sep <= 0) continue;
            String key = line.substring(0, sep).trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
            String value = line.substring(sep + 1).trim();
            String canonical = KEY_ALIASES.get(key);
            if (canonical != null && !value.isEmpty() && !fields.containsKey(canonical)) {
                fields.put(canonical, value);
            }
        }

        ServiceType service = ServiceType.parse(fields.get("SERVICE"));
        if (fields.get("SERVICE") == null) errors.add("Missing SERVICE");
        else if (service == null) errors.add("Unknown SERVICE (use ELECTRICITY or WATER)");

        String name = fields.get("NAME");
        if (name == null) errors.add("Missing NAME");

        String account = fields.get("ACCOUNT");
        if (account == null) errors.add("Missing ACCOUNT");
        else if (account.length() > 40) errors.add("ACCOUNT is too long");

        String phone = PhoneNumbers.normalize(fields.containsKey("PHONE") ? fields.get("PHONE") : senderPhone);
        if (phone == null || !PhoneNumbers.isPlausible(phone)) errors.add("Missing or invalid PHONE");

        // Location never blocks a request: a bad or missing LOC just means "use the written address".
        String loc = fields.get("LOC");
        double[] location = loc != null ? coordinates(loc) : null;
        if (location == null) location = linkCoordinates(body); // a pasted Google Maps link anywhere in the SMS
        Float accuracy = loc != null ? accuracy(loc) : null;

        return new Result(service, name, phone, fields.get("ADDRESS"), account, fields.get("NOTE"),
                location, accuracy, errors);
    }

    /** Reads a coordinate pair from a LOC value: plain "lat,lon", a geo: URI or a map link. Null if none/invalid. */
    public static double[] coordinates(String text) {
        if (text == null) return null;
        double[] fromLink = linkCoordinates(text);
        if (fromLink != null) return fromLink;
        Matcher m = PAIR.matcher(text);
        return m.find() ? valid(m.group(1), m.group(2)) : null;
    }

    /** Only coordinates inside a recognisable map link, so account numbers are never mistaken for positions. */
    static double[] linkCoordinates(String text) {
        if (text == null) return null;
        Matcher m = LINK.matcher(text);
        while (m.find()) {
            double[] v = valid(m.group(1), m.group(2));
            if (v != null) return v;
        }
        return null;
    }

    private static double[] valid(String latS, String lonS) {
        try {
            double lat = Double.parseDouble(latS);
            double lon = Double.parseDouble(lonS);
            if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            if (lat == 0 && lon == 0) return null; // "no fix" placeholder some phones produce
            return new double[]{lat, lon};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Float accuracy(String loc) {
        // Look only after the coordinates so digits of the position aren't read as accuracy.
        Matcher pair = PAIR.matcher(loc);
        String tail = pair.find() ? loc.substring(pair.end()) : loc;
        Matcher m = ACCURACY.matcher(tail);
        return m.find() ? Float.valueOf(m.group(1)) : null;
    }

    private static int indexOfSeparator(String line) {
        int colon = line.indexOf(':');
        int eq = line.indexOf('=');
        if (colon < 0) return eq;
        if (eq < 0) return colon;
        return Math.min(colon, eq);
    }

    /**
     * Builds the request SMS the Dave Customer app sends. Round-trips through {@link #parse}.
     * Values are cleaned so they cannot break the line format.
     */
    public static String compose(ServiceType service, String name, String address, String account, String note,
                                 Double latitude, Double longitude, Float accuracy) {
        StringBuilder sb = new StringBuilder(Brand.NAME.toUpperCase(Locale.ROOT)).append('\n');
        sb.append("SERVICE: ").append(service == ServiceType.WATER ? "WATER" : "ELECTRICITY").append('\n');
        sb.append("NAME: ").append(clean(name)).append('\n');
        sb.append("ACCOUNT: ").append(clean(account)).append('\n');
        String a = clean(address);
        if (!a.isEmpty()) sb.append("ADDRESS: ").append(a).append('\n');
        String n = clean(note);
        if (!n.isEmpty()) sb.append("NOTE: ").append(n).append('\n');
        if (latitude != null && longitude != null) {
            sb.append(String.format(Locale.ROOT, "LOC: %.5f,%.5f", latitude, longitude));
            if (accuracy != null) sb.append(String.format(Locale.ROOT, " ~%dm", Math.round(accuracy)));
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n;]+", ", ").replaceAll("\\s+", " ").trim();
    }

    /**
     * Stable fingerprint for duplicate detection: same sender + same content (ignoring
     * case and whitespace) yields the same value, so re-delivered SMS are caught.
     */
    public static String fingerprint(String senderPhone, String body) {
        String normSender = PhoneNumbers.normalize(senderPhone);
        String normBody = body == null ? "" : body.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((normSender + "|" + normBody).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Short reply that fits in a single 160-character GSM-7 SMS. */
    public static String acknowledgement(String requestCode, ServiceType service) {
        String svc = service == ServiceType.WATER ? "water" : "electricity";
        return Brand.NAME + ": Your " + svc + " bill request was received. Ref " + requestCode
                + ". A provider will contact you soon.";
    }

    public static String rejection(List<String> errors) {
        String first = errors.isEmpty() ? "Invalid format" : errors.get(0);
        String msg = Brand.NAME + ": Request not accepted (" + first + "). Format: SERVICE: ELECTRICITY; NAME: ...; ADDRESS: ...; ACCOUNT: ...";
        return msg.length() > 160 ? msg.substring(0, 160) : msg;
    }
}
