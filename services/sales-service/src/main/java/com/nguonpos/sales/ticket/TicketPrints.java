package com.nguonpos.sales.ticket;

import com.nguonpos.sales.audit.AuditService;
import com.nguonpos.sales.live.EventHub;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tickets printed at the tills (PRINT records). A reprint — a ticket printed
 * again, with no new sale — is journaled under the cashier's name and
 * announced live to the back office, then counted in the reports.
 */
@Service
public class TicketPrints {

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final AuditService audit;
    private final EventHub hub;

    public TicketPrints(JdbcTemplate jdbc, NamedParameterJdbcTemplate named, AuditService audit, EventHub hub) {
        this.jdbc = jdbc;
        this.named = named;
        this.audit = audit;
        this.hub = hub;
    }

    /** Stores one PRINT record (idempotent); journals and announces it when it is a reprint. */
    public void record(JsonNode p, UUID establishmentId, UUID gateId, UUID terminalId, String deviceLabel, UUID userId, String userName) {
        UUID printId = UUID.fromString(p.get("printId").asString());
        UUID transactionId = UUID.fromString(p.get("transactionId").asString());
        boolean reprint = p.path("reprint").asBoolean(false);
        String reason = p.path("reason").isNull() ? null : truncate(p.path("reason").asString(""), 300);
        Instant at = Instant.parse(p.path("printedAt").asString(Instant.now().toString()));
        List<String> numbers = new ArrayList<>();
        int highest = 0;
        int inserted = 0;
        for (JsonNode t : p.path("tickets")) {
            int printNo = t.path("printNo").asInt(1);
            String number = truncate(t.path("ticketNumber").asString(""), 100);
            inserted += jdbc.update("""
                    INSERT INTO sales.ticket_print (print_id, ticket_id, ticket_number, transaction_id, establishment_id, gate_id,
                        terminal_id, device_label, user_id, user_name, print_no, reprint, reason, printed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (print_id, ticket_id) DO NOTHING""",
                    printId, UUID.fromString(t.get("ticketId").asString()), number, transactionId, establishmentId, gateId,
                    terminalId, deviceLabel, userId, userName, printNo, reprint, reason, Timestamp.from(at));
            numbers.add(number);
            highest = Math.max(highest, printNo);
        }
        if (inserted == 0 || !reprint) return;
        String what = numbers.size() == 1 ? "du billet " + numbers.getFirst() : "de " + numbers.size() + " billets (" + String.join(", ", numbers) + ")";
        audit.recordAs(userId, userName, "PRINT", "TICKET_REPRINTED", "TRANSACTION", transactionId,
                "Réimpression " + what + " — " + highest + "e impression, par " + userName + " à « " + deviceLabel + " »"
                        + ("CODE".equals(reason) ? " — autorisée par le code superviseur"
                        : reason != null && !reason.isBlank() ? " — motif : " + reason : ""));
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("transactionId", transactionId);
        event.put("tickets", numbers);
        event.put("printNo", highest);
        event.put("userName", userName);
        event.put("gateId", gateId);
        event.put("deviceLabel", deviceLabel);
        event.put("reason", reason);
        event.put("printedAt", at);
        hub.publish("TICKET_REPRINTED", event, true);
    }

    /** Every reprint in [from, to), newest first, with the sale's reference. */
    public List<Map<String, Object>> reprints(UUID establishmentId, Instant from, Instant to) {
        return jdbc.queryForList("""
                SELECT p.print_id AS "printId", p.ticket_id AS "ticketId", p.ticket_number AS "ticketNumber",
                       p.transaction_id AS "transactionId", tx.reference_number AS "reference", p.gate_id AS "gateId",
                       p.terminal_id AS "terminalId", p.device_label AS "deviceLabel", p.user_id AS "userId",
                       p.user_name AS "userName", p.print_no AS "printNo", p.reason, p.printed_at AS "printedAt"
                FROM sales.ticket_print p LEFT JOIN sales.transaction tx ON tx.id = p.transaction_id
                WHERE p.establishment_id = ? AND p.reprint AND p.printed_at >= ? AND p.printed_at < ?
                ORDER BY p.printed_at DESC LIMIT 5000""", establishmentId, Timestamp.from(from), Timestamp.from(to));
    }

    /** Copies printed beyond the first, per sale. */
    public Map<UUID, Integer> reprintsBySale(Collection<UUID> transactionIds) {
        Map<UUID, Integer> out = new HashMap<>();
        if (transactionIds.isEmpty()) return out;
        named.query("""
                SELECT transaction_id, COUNT(*) FROM sales.ticket_print
                WHERE reprint AND transaction_id IN (:ids) GROUP BY transaction_id""",
                new MapSqlParameterSource("ids", transactionIds),
                rs -> {
                    out.put(rs.getObject(1, UUID.class), rs.getInt(2));
                });
        return out;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
