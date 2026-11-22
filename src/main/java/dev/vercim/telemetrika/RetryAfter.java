package dev.vercim.telemetrika;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

final class RetryAfter {
    private static final DateTimeFormatter IMF_FIXDATE = DateTimeFormatter
            .ofPattern("EEE, dd MMM uuuu HH:mm:ss 'GMT'", Locale.US)
            .withResolverStyle(ResolverStyle.STRICT)
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ASCTIME = DateTimeFormatter
            .ofPattern("EEE MMM [ ]d HH:mm:ss uuuu", Locale.US)
            .withResolverStyle(ResolverStyle.STRICT)
            .withZone(ZoneOffset.UTC);

    private RetryAfter() {
    }

    static Instant parse(String header, Instant now) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String value = header.trim();
        if (value.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
            try {
                return now.plusSeconds(Long.parseLong(value));
            } catch (DateTimeException | ArithmeticException | NumberFormatException ex) {
                return Instant.MAX;
            }
        }

        Instant date = parseDate(value, IMF_FIXDATE);
        if (date != null) {
            return date;
        }
        date = parseDate(value, ASCTIME);
        return date == null ? parseRfc850(value, now) : date;
    }

    private static Instant parseDate(String value, DateTimeFormatter formatter) {
        try {
            return formatter.parse(value, Instant::from);
        } catch (DateTimeException ex) {
            return null;
        }
    }

    private static Instant parseRfc850(String value, Instant now) {
        SimpleDateFormat formatter = new SimpleDateFormat("EEEE, dd-MMM-yy HH:mm:ss 'GMT'", Locale.US);
        formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
        formatter.setLenient(false);
        // HTTP's two-digit year can be at most 50 years in the future.
        formatter.set2DigitYearStart(Date.from(now.atOffset(ZoneOffset.UTC).minusYears(50).toInstant().plusMillis(1)));
        ParsePosition position = new ParsePosition(0);
        Date parsed = formatter.parse(value, position);
        return parsed != null && position.getIndex() == value.length() ? parsed.toInstant() : null;
    }
}
