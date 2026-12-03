package com.nguonpos.catalog.gate;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The same codes as the tills (docs/test-vectors/reprint-code.json). */
class ReprintCodeTest {

    @Test
    void theAdminSeesTheCodesTheTillsAccept() {
        assertEquals("225896", ReprintCode.of("ab".repeat(32), LocalDate.parse("2026-12-04")));
        assertEquals("663478", ReprintCode.of("ab".repeat(32), LocalDate.parse("2026-12-05")));
        assertEquals("491669", ReprintCode.of("0123456789abcdef".repeat(4), LocalDate.parse("2027-01-01")));
        assertEquals(Instant.parse("2026-12-04T23:00:00Z"), ReprintCode.validUntil(Instant.parse("2026-12-04T14:00:00Z")));
    }
}
