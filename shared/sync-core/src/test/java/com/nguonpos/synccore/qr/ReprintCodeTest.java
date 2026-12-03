package com.nguonpos.synccore.qr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReprintCodeTest {

    private static final File VECTORS = new File("../../docs/test-vectors/reprint-code.json");
    private static final String SECRET = "ab".repeat(32);

    @Test
    void matchesTheSharedReferenceValues() throws Exception {
        JsonNode spec = new ObjectMapper().readTree(VECTORS);
        for (JsonNode v : spec.get("vectors")) {
            assertEquals(v.get("code").asText(), ReprintCode.of(v.get("secret").asText(), LocalDate.parse(v.get("day").asText())), v.toString());
        }
    }

    @Test
    void todaysCodeIsTakenAndItChangesAtMidnightInDouala() {
        // 4 Dec 2026, 15:00 in Douala (UTC+1).
        Instant afternoon = Instant.parse("2026-12-04T14:00:00Z");
        String today = ReprintCode.of(SECRET, LocalDate.parse("2026-12-04"));
        assertTrue(ReprintCode.accepts(SECRET, today, afternoon));
        assertTrue(ReprintCode.accepts(SECRET, " " + today + " ", afternoon));
        assertFalse(ReprintCode.accepts(SECRET, ReprintCode.of(SECRET, LocalDate.parse("2026-12-03")), afternoon)); // yesterday's
        assertFalse(ReprintCode.accepts(SECRET, "000000".equals(today) ? "111111" : "000000", afternoon));
        assertFalse(ReprintCode.accepts(SECRET, "12345", afternoon));
        assertFalse(ReprintCode.accepts("cd".repeat(32), today, afternoon)); // another gate's
        assertEquals(Instant.parse("2026-12-04T23:00:00Z"), ReprintCode.validUntil(afternoon)); // midnight in Douala

        // 00:10 on the 5th: the new code, and for half an hour still yesterday's.
        Instant justAfterMidnight = Instant.parse("2026-12-04T23:10:00Z");
        assertTrue(ReprintCode.accepts(SECRET, ReprintCode.of(SECRET, LocalDate.parse("2026-12-05")), justAfterMidnight));
        assertTrue(ReprintCode.accepts(SECRET, today, justAfterMidnight));
        assertFalse(ReprintCode.accepts(SECRET, today, Instant.parse("2026-12-04T23:45:00Z")));
    }
}
