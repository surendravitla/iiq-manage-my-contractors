package org.managemycontractors.iiq;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Date;
import java.util.Locale;

/**
 * Reads and writes an end date in the format a customer stores it.
 * Supported formats:
 *   any java.time pattern (e.g. MM/dd/yyyy, M/d/yyyy, yyyy-MM-dd, dd.MM.yyyy),
 *   "date"        - a java.util.Date value,
 *   "epochMillis" - milliseconds since 1970 (as text),
 *   "iso8601"     - an ISO-8601 timestamp such as 2026-12-31T00:00:00Z.
 * Reading is tolerant: a stored Date or number is accepted whatever the format, and
 * single-digit months or days are accepted for two-digit patterns.
 */
public final class DateCodec {
    private final String format;
    private final ZoneId zone;

    public DateCodec(String format, String timeZone) {
        this.format = blank(format) ? "yyyy-MM-dd" : format.trim();
        ZoneId z;
        try { z = ZoneId.of(blank(timeZone) ? "UTC" : timeZone.trim()); } catch (Exception e) { z = ZoneId.of("UTC"); }
        this.zone = z;
    }

    public ZoneId zone() { return zone; }
    public String format() { return format; }
    public LocalDate today() { return LocalDate.now(zone); }

    /** Returns null when the value is empty; throws IllegalArgumentException when it cannot be read. */
    public LocalDate read(Object value) {
        if (value == null) return null;
        if (value instanceof Date) return Instant.ofEpochMilli(((Date) value).getTime()).atZone(zone).toLocalDate();
        if (value instanceof Number) return Instant.ofEpochMilli(((Number) value).longValue()).atZone(zone).toLocalDate();
        String text = value.toString().trim();
        if (text.isEmpty()) return null;
        if ("epochMillis".equalsIgnoreCase(format) || text.matches("-?\\d{11,}")) {
            try { return Instant.ofEpochMilli(Long.parseLong(text)).atZone(zone).toLocalDate(); } catch (NumberFormatException ignored) { /* try others */ }
        }
        if ("iso8601".equalsIgnoreCase(format) || "date".equalsIgnoreCase(format) || "epochMillis".equalsIgnoreCase(format)) {
            LocalDate iso = isoFallback(text);
            if (iso != null) return iso;
            throw new IllegalArgumentException("Cannot read end date '" + text + "'.");
        }
        try {
            return LocalDate.parse(text, formatter(format));
        } catch (DateTimeParseException first) {
            String relaxed = format.replace("MM", "M").replace("dd", "d");
            try { return LocalDate.parse(text, formatter(relaxed)); } catch (DateTimeParseException ignored) { /* fall through */ }
            LocalDate iso = isoFallback(text);
            if (iso != null) return iso;
            throw new IllegalArgumentException("Cannot read end date '" + text + "' with format " + format + ".");
        }
    }

    /** Value to store on an identity or account attribute. */
    public Object write(LocalDate date) { return write(date, format); }

    public Object write(LocalDate date, String fmt) {
        String f = blank(fmt) ? format : fmt.trim();
        ZonedDateTime start = date.atStartOfDay(zone);
        if ("date".equalsIgnoreCase(f)) return Date.from(start.toInstant());
        if ("epochMillis".equalsIgnoreCase(f)) return String.valueOf(start.toInstant().toEpochMilli());
        if ("iso8601".equalsIgnoreCase(f)) return DateTimeFormatter.ISO_INSTANT.format(start.toInstant());
        return date.format(formatter(f));
    }

    /** Throws IllegalArgumentException for an unusable pattern, so settings problems can be reported. */
    public static void validate(String fmt) {
        if (blank(fmt)) throw new IllegalArgumentException("is empty");
        String f = fmt.trim();
        if ("date".equalsIgnoreCase(f) || "epochMillis".equalsIgnoreCase(f) || "iso8601".equalsIgnoreCase(f)) return;
        formatter(f).format(LocalDate.of(2026, 12, 31));
    }

    private static DateTimeFormatter formatter(String pattern) {
        // 'yyyy' is year-of-era; SMART resolution keeps ordinary calendar dates working.
        return DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).withResolverStyle(ResolverStyle.SMART);
    }

    private LocalDate isoFallback(String text) {
        try { return LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text); } catch (DateTimeParseException ignored) { /* next */ }
        try { return Instant.parse(text).atZone(zone).toLocalDate(); } catch (DateTimeParseException ignored) { /* next */ }
        return null;
    }

    static boolean blank(String s) { return s == null || s.trim().isEmpty(); }
}
