package com.nguonpos.edge.till;

import com.nguonpos.edge.core.Catalog;
import com.nguonpos.edge.core.DeviceIdentity;
import com.nguonpos.edge.core.EventLog;
import com.nguonpos.edge.core.LiveEvents;
import com.nguonpos.edge.core.LocalAuth.LocalUser;
import com.nguonpos.edge.core.Meta;
import com.nguonpos.synccore.qr.TicketPayload;
import com.nguonpos.synccore.qr.TicketSignatures;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Selling and scanning at this till, entirely against the local database.
 * Golden rule (docs/SYNC_PROTOCOL.md): a sale is only confirmed — and so only
 * printed — once its rows and its event-log record are committed together.
 */
@Service
public class TillService {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Catalog catalog;
    private final EventLog log;
    private final Meta meta;
    private final DeviceIdentity device;
    private final LiveEvents live;
    private final JsonMapper json;

    public TillService(JdbcTemplate jdbc, TransactionTemplate tx, Catalog catalog, EventLog log, Meta meta, DeviceIdentity device,
                       LiveEvents live, JsonMapper json) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.catalog = catalog;
        this.log = log;
        this.meta = meta;
        this.device = device;
        this.live = live;
        this.json = json;
    }

    // ── Sales ────────────────────────────────────────────────────────────

    public Sale sell(LocalUser cashier, SaleRequest req) {
        // Same request sent twice (double click, retry after a timeout): same sale.
        Optional<String> existing = jdbc.queryForList("SELECT id FROM sale WHERE client_request_id = ?", String.class,
                req.clientRequestId().toString()).stream().findFirst();
        if (existing.isPresent()) return sale(existing.get()).orElseThrow();

        Catalog.GateInfo gate = catalog.gate().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "NO_CATALOG"));
        String secret = catalog.signingSecret().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "NO_CATALOG"));

        // Prices come from the gate's catalog on this till, never from the screen.
        List<PricedLine> lines = new ArrayList<>();
        for (SaleRequest.Line l : req.lines()) {
            Catalog.TicketType type = catalog.ticketType(l.ticketTypeId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "UNKNOWN_TICKET_TYPE"));
            lines.add(new PricedLine(type, l.quantity()));
        }
        String currency = lines.getFirst().type().currency();
        BigDecimal total = lines.stream().map(p -> p.type().price().multiply(BigDecimal.valueOf(p.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        String saleId = UUID.randomUUID().toString();
        String createdAt = Instant.now().toString();
        String shortId = saleId.substring(0, saleId.indexOf('-'));

        List<Map<String, Object>> ticketEntries = new ArrayList<>();
        List<Ticket> tickets = new ArrayList<>();
        for (int li = 0; li < lines.size(); li++) {
            PricedLine pl = lines.get(li);
            for (int u = 0; u < pl.quantity(); u++) {
                String ticketId = UUID.randomUUID().toString();
                String number = gate.code() + "-" + shortId + "-" + li + "-" + u;
                String qr = TicketSignatures.sign(new TicketPayload(1, ticketId, gate.code(), pl.type().id(), saleId, number, createdAt), secret);
                tickets.add(new Ticket(ticketId, pl.type().id(), pl.type().name(), number, qr, "ISSUED", 0));
                ticketEntries.add(Map.of("id", ticketId, "ticketTypeId", pl.type().id(), "ticketNumber", number, "qrSignature", qr));
            }
        }

        tx.executeWithoutResult(s -> {
            long counter = meta.increment("sale_counter");
            String localRef = String.format("%s-%s-%06d", gate.code(), device.shortCode(), counter);
            jdbc.update("""
                    INSERT INTO sale (id, client_request_id, local_reference, cashier_user_id, payment_method, total, currency, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", saleId, req.clientRequestId().toString(), localRef, cashier.id(),
                    req.paymentMethod(), total.toPlainString(), currency, createdAt);
            for (int li = 0; li < lines.size(); li++) {
                PricedLine pl = lines.get(li);
                jdbc.update("INSERT INTO sale_line (sale_id, line_no, ticket_type_id, name, quantity, unit_price) VALUES (?, ?, ?, ?, ?, ?)",
                        saleId, li, pl.type().id(), pl.type().name(), pl.quantity(), pl.type().price().toPlainString());
            }
            for (Ticket t : tickets) {
                jdbc.update("INSERT INTO ticket (id, sale_id, ticket_type_id, ticket_number, qr, status) VALUES (?, ?, ?, ?, ?, 'ISSUED')",
                        t.id(), saleId, t.ticketTypeId(), t.ticketNumber(), t.qrContent());
            }
            // Same shape as central's SaleSyncRequest.SaleEntry, so the uplink sends it as is.
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("idempotencyKey", saleId);
            entry.put("paymentMethod", req.paymentMethod());
            entry.put("createdAtClient", createdAt);
            entry.put("lines", lines.stream().map(pl -> Map.of("ticketTypeId", pl.type().id(), "quantity", pl.quantity(),
                    "unitPrice", pl.type().price())).toList());
            entry.put("tickets", ticketEntries);
            log.append(EventLog.SALE, cashier.id(), json.writeValueAsString(entry));
        });
        live.publish("SALE_CREATED", Map.of("id", saleId));
        return sale(saleId).orElseThrow();
    }

    public List<SaleSummary> recentSales(int limit) {
        return recentSales(limit, null);
    }

    /** Latest sales on this till; with a cashier id, only that cashier's. */
    public List<SaleSummary> recentSales(int limit, String cashierUserId) {
        return jdbc.query("""
                SELECT s.id, s.local_reference, s.central_reference, s.payment_method, s.total, s.currency, s.created_at,
                       (SELECT COUNT(*) FROM ticket t WHERE t.sale_id = s.id),
                       (SELECT e.uplink_status FROM event_log e WHERE e.type = 'SALE' AND json_extract(e.payload, '$.idempotencyKey') = s.id),
                       (SELECT COALESCE(SUM(MAX(t.print_count - 1, 0)), 0) FROM ticket t WHERE t.sale_id = s.id)
                FROM sale s WHERE (? IS NULL OR s.cashier_user_id = ?) ORDER BY s.created_at DESC LIMIT ?""",
                (rs, i) -> new SaleSummary(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        new BigDecimal(rs.getString(5)), rs.getString(6), rs.getString(7), rs.getInt(8), "ACKED".equals(rs.getString(9)),
                        rs.getInt(10)),
                cashierUserId, cashierUserId, Math.min(Math.max(limit, 1), 500));
    }

    public Optional<Sale> sale(String id) {
        List<Sale> sales = jdbc.query("""
                SELECT id, local_reference, central_reference, cashier_user_id, payment_method, total, currency, created_at
                FROM sale WHERE id = ?""", (rs, i) -> new Sale(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), new BigDecimal(rs.getString(6)), rs.getString(7), rs.getString(8),
                jdbc.query("SELECT ticket_type_id, name, quantity, unit_price FROM sale_line WHERE sale_id = ? ORDER BY line_no",
                        (r, j) -> new Line(r.getString(1), r.getString(2), r.getInt(3), new BigDecimal(r.getString(4))), id),
                jdbc.query("""
                        SELECT t.id, t.ticket_type_id, l.name, t.ticket_number, t.qr, t.status, t.print_count FROM ticket t
                        JOIN sale_line l ON l.sale_id = t.sale_id AND l.ticket_type_id = t.ticket_type_id
                        WHERE t.sale_id = ? ORDER BY t.ticket_number""",
                        (r, j) -> new Ticket(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6),
                                r.getInt(7)), id)),
                id);
        return sales.stream().findFirst();
    }

    // ── Scans ────────────────────────────────────────────────────────────

    /**
     * Checks a presented QR code, in the order of docs/QR_TICKET_SPEC.md:
     * signature, gate, known ticket, then its status. Only an admission or a
     * refused re-use is recorded and forwarded — a forged or foreign code
     * never reached a ticket.
     */
    public ScanResult scan(LocalUser controller, String qrContent) {
        Catalog.GateInfo gate = catalog.gate().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "NO_CATALOG"));
        String secret = catalog.signingSecret().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "NO_CATALOG"));

        TicketSignatures.Verification v = TicketSignatures.verify(qrContent, secret);
        if (!v.ok()) return ScanResult.of("INVALID_SIGNATURE");
        if (!gate.code().equals(v.payload().gw())) return ScanResult.of("WRONG_GATE");

        String ticketId = v.payload().tid();
        return tx.execute(s -> {
            List<String[]> rows = jdbc.query("SELECT status, redeemed_at, ticket_number FROM ticket WHERE id = ?",
                    (rs, i) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}, ticketId);
            if (rows.isEmpty()) return ScanResult.of("NOT_RECOGNIZED");
            String status = rows.getFirst()[0];
            String number = rows.getFirst()[2];
            if (status.equals("VOIDED")) return new ScanResult("VOIDED", number, null);

            String scanId = UUID.randomUUID().toString();
            String now = Instant.now().toString();
            String decision = status.equals("ISSUED") ? "ACCEPTED" : "ALREADY_REDEEMED";
            if (decision.equals("ACCEPTED")) {
                jdbc.update("UPDATE ticket SET status = 'REDEEMED', redeemed_at = ? WHERE id = ?", now, ticketId);
            }
            Map<String, Object> entry = Map.of("clientScanId", scanId, "ticketId", ticketId, "scannedAt", now, "localDecision", decision);
            EventLog.Record rec = log.append(EventLog.SCAN, controller.id(), json.writeValueAsString(entry));
            jdbc.update("INSERT INTO scan (id, ticket_id, scanned_by, scanned_at, decision, origin, hlc) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    scanId, ticketId, controller.id(), now, decision, rec.origin(), rec.hlc());
            return new ScanResult(decision, number, decision.equals("ACCEPTED") ? now : rows.getFirst()[1]);
        });
    }

    // ── What the other tills of the gate did (from central's feed) ───────

    /** Another till's sale: its tickets become known here, so they can be admitted (or refused a second time). */
    public void applyForeignSale(tools.jackson.databind.JsonNode p) {
        String saleId = p.get("transactionId").asString();
        tx.executeWithoutResult(s -> {
            if (!jdbc.queryForList("SELECT id FROM sale WHERE id = ?", String.class, saleId).isEmpty()) return;
            String ref = p.path("referenceNumber").asString("EXT-" + saleId.substring(0, 8));
            BigDecimal total = BigDecimal.ZERO;
            for (tools.jackson.databind.JsonNode l : p.get("lines")) {
                total = total.add(l.get("unitPrice").decimalValue().multiply(BigDecimal.valueOf(l.get("quantity").asInt())));
            }
            jdbc.update("""
                    INSERT INTO sale (id, client_request_id, local_reference, central_reference, cashier_user_id, payment_method, total, currency, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'XAF', ?)""", saleId, saleId, ref, ref, p.path("cashierUserId").asString(""),
                    p.get("paymentMethod").asString(), total.toPlainString(), p.get("createdAtClient").asString());
            int li = 0;
            for (tools.jackson.databind.JsonNode l : p.get("lines")) {
                String typeId = l.get("ticketTypeId").asString();
                String name = catalog.ticketType(typeId).map(Catalog.TicketType::name).orElse("—");
                jdbc.update("INSERT INTO sale_line (sale_id, line_no, ticket_type_id, name, quantity, unit_price) VALUES (?, ?, ?, ?, ?, ?)",
                        saleId, li++, typeId, name, l.get("quantity").asInt(), l.get("unitPrice").decimalValue().toPlainString());
            }
            for (tools.jackson.databind.JsonNode t : p.get("tickets")) {
                jdbc.update("""
                        INSERT INTO ticket (id, sale_id, ticket_type_id, ticket_number, qr, status) VALUES (?, ?, ?, ?, ?, 'ISSUED')
                        ON CONFLICT (id) DO NOTHING""", t.get("id").asString(), saleId, t.get("ticketTypeId").asString(),
                        t.get("ticketNumber").asString(), t.get("qrSignature").asString());
            }
            // A scan of these tickets may have arrived first (from another till): they are used already.
            jdbc.update("""
                    UPDATE ticket SET status = 'REDEEMED',
                        redeemed_at = (SELECT MIN(scanned_at) FROM scan WHERE scan.ticket_id = ticket.id AND decision = 'ACCEPTED')
                    WHERE sale_id = ? AND status = 'ISSUED'
                      AND EXISTS (SELECT 1 FROM scan WHERE scan.ticket_id = ticket.id AND decision = 'ACCEPTED')""", saleId);
        });
    }

    // ── What the other tills of the gate did (over the local network) ────

    /** A sale signed by another till of this gate (record payload as that till logged it). */
    public void applyPeerSale(String cashierUserId, tools.jackson.databind.JsonNode entry) {
        var p = json.createObjectNode();
        String saleId = entry.get("idempotencyKey").asString();
        p.put("transactionId", saleId);
        p.put("referenceNumber", "LAN-" + saleId.substring(0, 8).toUpperCase());
        p.put("cashierUserId", cashierUserId);
        p.put("paymentMethod", entry.path("paymentMethod").asString("CASH"));
        p.put("createdAtClient", entry.path("createdAtClient").asString(Instant.now().toString()));
        p.set("lines", entry.get("lines"));
        p.set("tickets", entry.get("tickets"));
        applyForeignSale(p);
    }

    /**
     * A scan made at another till of this gate. When two tills let the same
     * ticket in while cut off from each other, every till keeps the same one
     * as the entry — the earliest by hybrid clock, then till, then scan id —
     * and flags the other as a second entry.
     */
    public void applyPeerScan(String origin, String hlc, String actor, tools.jackson.databind.JsonNode entry) {
        String scanId = entry.get("clientScanId").asString();
        String ticketId = entry.get("ticketId").asString();
        String at = entry.get("scannedAt").asString();
        String decision = entry.path("localDecision").asString("ACCEPTED");
        tx.executeWithoutResult(s -> {
            int inserted = jdbc.update("""
                    INSERT INTO scan (id, ticket_id, scanned_by, scanned_at, decision, origin, hlc) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO NOTHING""", scanId, ticketId, actor, at, decision, origin, hlc);
            if (inserted == 0 || !decision.equals("ACCEPTED")) return;
            jdbc.update("UPDATE ticket SET status = 'REDEEMED', redeemed_at = ? WHERE id = ? AND status = 'ISSUED'", at, ticketId);
            resolveDoubleEntry(ticketId);
        });
    }

    /** Several accepted scans of one ticket: the earliest stays the entry, the others become second entries. */
    private void resolveDoubleEntry(String ticketId) {
        List<String[]> accepted = jdbc.query("""
                SELECT id, scanned_at, duplicate FROM scan WHERE ticket_id = ? AND decision = 'ACCEPTED'
                ORDER BY COALESCE(hlc, scanned_at), COALESCE(origin, ''), id""",
                (rs, i) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}, ticketId);
        if (accepted.size() < 2) return;
        boolean newlyFound = false;
        for (int i = 0; i < accepted.size(); i++) {
            int dup = i == 0 ? 0 : 1;
            if (!String.valueOf(dup).equals(accepted.get(i)[2])) {
                jdbc.update("UPDATE scan SET duplicate = ? WHERE id = ?", dup, accepted.get(i)[0]);
                if (dup == 1) newlyFound = true;
            }
        }
        jdbc.update("UPDATE ticket SET redeemed_at = ? WHERE id = ?", accepted.getFirst()[1], ticketId);
        if (newlyFound) {
            String number = jdbc.queryForList("SELECT ticket_number FROM ticket WHERE id = ?", String.class, ticketId).stream().findFirst()
                    .orElse(ticketId);
            live.publish("DUPLICATE_ENTRY", Map.of("ticketId", ticketId, "ticketNumber", number, "entries", accepted.size()));
        }
    }

    /** Second entries found here (the same ticket admitted by two tills while they were cut off). */
    public int duplicateEntries() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM scan WHERE duplicate = 1", Integer.class);
        return n == null ? 0 : n;
    }

    /** Another till let this ticket in: it is used here too. */
    public void applyForeignScan(tools.jackson.databind.JsonNode p) {
        if (!"ACCEPTED".equals(p.path("result").asString(""))) return;
        jdbc.update("UPDATE ticket SET status = 'REDEEMED', redeemed_at = ? WHERE id = ? AND status = 'ISSUED'",
                p.get("scannedAt").asString(), p.get("ticketId").asString());
    }

    /** A sale voided at central: its unused tickets admit no one, even if this till goes offline. */
    public void applyVoid(tools.jackson.databind.JsonNode p) {
        for (tools.jackson.databind.JsonNode id : p.get("ticketIds")) {
            jdbc.update("UPDATE ticket SET status = 'VOIDED' WHERE id = ? AND status = 'ISSUED'", id.asString());
        }
    }

    // ── Shapes ───────────────────────────────────────────────────────────

    public record SaleRequest(
            @jakarta.validation.constraints.NotNull UUID clientRequestId,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Pattern(regexp = "CASH|MOBILE_MONEY|CARD|OTHER") String paymentMethod,
            @jakarta.validation.constraints.NotEmpty @jakarta.validation.constraints.Size(max = 50) @jakarta.validation.Valid List<Line> lines
    ) {
        public record Line(
                @jakarta.validation.constraints.NotBlank String ticketTypeId,
                @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(1000) int quantity
        ) {
        }
    }

    record PricedLine(Catalog.TicketType type, int quantity) {
    }

    public record Line(String ticketTypeId, String name, int quantity, BigDecimal unitPrice) {
    }

    /** printCount: how many times it was printed on paper so far (0: never). */
    public record Ticket(String id, String ticketTypeId, String ticketTypeName, String ticketNumber, String qrContent, String status,
                         int printCount) {
    }

    public record Sale(String id, String localReference, String centralReference, String cashierUserId, String paymentMethod,
                       BigDecimal total, String currency, String createdAt, List<Line> lines, List<Ticket> tickets) {
    }

    /** reprints: copies printed beyond the first, all tickets of the sale together. */
    public record SaleSummary(String id, String localReference, String centralReference, String paymentMethod, BigDecimal total,
                              String currency, String createdAt, int ticketCount, boolean synced, int reprints) {
    }

    /** One print: the tickets printed, and each one's number of copies so far (1 = the first). */
    public record PrintResult(String printId, boolean reprint, List<Map<String, Object>> tickets) {
    }

    /** Wrong reprint codes typed on this till lately: 5 within 15 minutes and it stops checking for a while. */
    private final java.util.Deque<Instant> wrongCodes = new java.util.ArrayDeque<>();
    static final int MAX_WRONG_CODES = 5;
    static final java.time.Duration WRONG_CODE_WINDOW = java.time.Duration.ofMinutes(15);

    /**
     * Records tickets just printed on paper. Each ticket's count goes up; a
     * ticket printed before makes this a reprint, which needs the gate's code
     * of the day — given by a supervisor (the admin sees it in "Portes &
     * caisses"). The record is signed and sent to central like a sale, so
     * every reprint is known there with who made it, on which till and when.
     */
    public PrintResult recordPrint(LocalUser cashier, String saleId, List<String> ticketIds, String code) {
        if (ticketIds == null || ticketIds.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "NO_TICKET");
        boolean again = ticketIds.stream().anyMatch(id -> {
            Integer n = jdbc.queryForList("SELECT print_count FROM ticket WHERE id = ? AND sale_id = ?", Integer.class, id, saleId)
                    .stream().findFirst().orElse(0);
            return n > 0;
        });
        if (again) checkReprintCode(code);
        String printId = UUID.randomUUID().toString();
        return tx.execute(s -> {
            List<Map<String, Object>> printed = new ArrayList<>();
            boolean reprint = false;
            for (String ticketId : new java.util.LinkedHashSet<>(ticketIds)) {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT ticket_number, print_count FROM ticket WHERE id = ? AND sale_id = ?", ticketId, saleId);
                if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "TICKET_NOT_IN_SALE");
                int printNo = ((Number) rows.getFirst().get("print_count")).intValue() + 1;
                reprint |= printNo > 1;
                jdbc.update("UPDATE ticket SET print_count = ? WHERE id = ?", printNo, ticketId);
                printed.add(Map.of("ticketId", ticketId, "ticketNumber", rows.getFirst().get("ticket_number"), "printNo", printNo));
            }
            if (reprint && !again) checkReprintCode(code); // printed meanwhile from elsewhere
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("printId", printId);
            payload.put("transactionId", saleId);
            payload.put("tickets", printed);
            payload.put("reprint", reprint);
            // "CODE": authorised with the supervisor's code of the day.
            payload.put("reason", reprint ? "CODE" : null);
            payload.put("printedAt", Instant.now().toString());
            log.append(EventLog.PRINT, cashier.id(), json.writeValueAsString(payload));
            if (reprint) live.publish("TICKET_REPRINTED", Map.of("saleId", saleId));
            return new PrintResult(printId, reprint, printed);
        });
    }

    private synchronized void checkReprintCode(String code) {
        Instant now = Instant.now();
        while (!wrongCodes.isEmpty() && wrongCodes.peekFirst().isBefore(now.minus(WRONG_CODE_WINDOW))) wrongCodes.pollFirst();
        if (wrongCodes.size() >= MAX_WRONG_CODES) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS");
        if (code == null || code.isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "REPRINT_CODE_REQUIRED");
        String secret = catalog.signingSecret().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "NO_CATALOG"));
        if (!com.nguonpos.synccore.qr.ReprintCode.accepts(secret, code, now)) {
            wrongCodes.addLast(now);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "WRONG_REPRINT_CODE");
        }
        wrongCodes.clear();
    }

    /** Tests: forget wrong codes typed so far. */
    public synchronized void clearWrongCodes() {
        wrongCodes.clear();
    }

    /** Another till of the gate printed these tickets: its counts, so a reprint here is known as one. */
    public void applyPeerPrint(tools.jackson.databind.JsonNode p) {
        for (tools.jackson.databind.JsonNode t : p.path("tickets")) {
            jdbc.update("UPDATE ticket SET print_count = MAX(print_count, ?) WHERE id = ?", t.path("printNo").asInt(0), t.path("ticketId").asString(""));
        }
    }

    /** decision: ACCEPTED | ALREADY_REDEEMED | VOIDED | INVALID_SIGNATURE | WRONG_GATE | NOT_RECOGNIZED */
    public record ScanResult(String result, String ticketNumber, String redeemedAt) {
        static ScanResult of(String result) {
            return new ScanResult(result, null, null);
        }
    }
}
