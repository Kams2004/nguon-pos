package com.nguonpos.synccore.qr;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * A gate's daily reprint code: 6 digits, new every day at midnight
 * (Africa/Douala). Derived from the gate's signing secret, so a till checks
 * it on its own — offline too — and the back office shows the same code to
 * the admin, who gives it to the supervisors. Spec and shared reference
 * values: docs/test-vectors/reprint-code.json (also run by the web till and
 * catalog-service).
 */
public final class ReprintCode {

    public static final ZoneId ZONE = ZoneId.of("Africa/Douala");
    /** Just after midnight, yesterday's code is still taken (a till's clock a little ahead). */
    static final Duration GRACE = Duration.ofMinutes(30);

    private ReprintCode() {
    }

    public static String of(String gateSecret, LocalDate day) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(gateSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("nguon-reprint-code|" + day).getBytes(StandardCharsets.UTF_8));
            int n = ((h[0] & 0xff) << 24 | (h[1] & 0xff) << 16 | (h[2] & 0xff) << 8 | (h[3] & 0xff)) & 0x7fffffff;
            return String.format("%06d", n % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static LocalDate day(Instant now) {
        return now.atZone(ZONE).toLocalDate();
    }

    /** Today's code — or, in the first half hour of the day, yesterday's. */
    public static boolean accepts(String gateSecret, String code, Instant now) {
        if (gateSecret == null || code == null) return false;
        String c = code.strip();
        if (!c.matches("[0-9]{6}")) return false;
        ZonedDateTime t = now.atZone(ZONE);
        if (equal(of(gateSecret, t.toLocalDate()), c)) return true;
        return t.toLocalTime().isBefore(java.time.LocalTime.MIDNIGHT.plus(GRACE)) && equal(of(gateSecret, t.toLocalDate().minusDays(1)), c);
    }

    /** When today's code stops (next midnight, Africa/Douala). */
    public static Instant validUntil(Instant now) {
        return day(now).plusDays(1).atStartOfDay(ZONE).toInstant();
    }

    private static boolean equal(String a, String b) {
        return java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }
}
