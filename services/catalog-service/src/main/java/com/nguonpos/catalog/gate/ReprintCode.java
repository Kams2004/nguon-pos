package com.nguonpos.catalog.gate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * A gate's daily reprint code, as the tills check it (shared/sync-core
 * ReprintCode, same spec: docs/test-vectors/reprint-code.json). Kept here
 * because catalog-service builds on its own.
 */
public final class ReprintCode {

    public static final ZoneId ZONE = ZoneId.of("Africa/Douala");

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

    public static Instant validUntil(Instant now) {
        return day(now).plusDays(1).atStartOfDay(ZONE).toInstant();
    }
}
