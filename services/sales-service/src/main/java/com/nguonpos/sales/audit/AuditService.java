package com.nguonpos.sales.audit;

import io.jsonwebtoken.Claims;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.util.UUID;

/**
 * Writes one line to the activity journal and announces it on Postgres
 * channel `nguon_admin` in the same statement, so the admin live stream
 * (see live/PgEventRelay) shows it the moment it commits. Inside a
 * surrounding transaction both the row and the notification roll back
 * together — the journal never shows an action that didn't happen.
 * Same class in every service; only SERVICE and the schema differ.
 */
@Service
public class AuditService {

    private static final String SERVICE = "sales";

    private final JdbcTemplate jdbc;

    public AuditService(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public static String actorName(Claims claims) {
        if (claims == null) return null;
        String fullName = claims.get("fullName", String.class);
        return fullName != null ? fullName : claims.getSubject();
    }

    public static UUID actorId(Claims claims) {
        if (claims == null) return null;
        String raw = claims.get("userId", String.class);
        return raw != null ? UUID.fromString(raw) : null;
    }

    public void record(Claims actor, String category, String action, String entityType, Object entityId, String summary) {
        // A till's own token names its gate: the fallback when the entry's subject doesn't.
        String gate = actor != null ? actor.get("assignedGateId", String.class) : null;
        write(actorId(actor), actorName(actor), category, action, entityType, entityId, summary, gate);
    }

    public void recordAs(UUID actorId, String actorName, String category, String action, String entityType, Object entityId, String summary) {
        write(actorId, actorName, category, action, entityType, entityId, summary, null);
    }

    /**
     * The entry's gate (for the journal's gate tabs) comes from what it is
     * about: a till, a sale, a ticket, a device, a gate — else the till's
     * gate from the actor's token, else none (back-office activity).
     */
    private void write(UUID actorId, String actorName, String category, String action, String entityType, Object entityId,
                       String summary, String fallbackGate) {
        String id = entityId != null ? entityId.toString() : null;
        jdbc.query("""
                WITH entry AS (
                    INSERT INTO sales.audit_log (service, category, action, actor_user_id, actor_name, entity_type, entity_id, summary, gate_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, COALESCE(
                        CASE ?
                            WHEN 'TERMINAL'    THEN (SELECT gate_id FROM sales.terminal WHERE id::text = ?)
                            WHEN 'TRANSACTION' THEN (SELECT gate_id FROM sales.transaction WHERE id::text = ?)
                            WHEN 'TICKET'      THEN (SELECT gate_id FROM sales.ticket WHERE id::text = ?)
                            WHEN 'DEVICE'      THEN (SELECT gate_id FROM sales.device WHERE id::text = ?)
                            WHEN 'GATE'        THEN (SELECT CASE WHEN ? ~ '^[0-9a-f-]{36}$' THEN ?::uuid END)
                        END,
                        (SELECT CASE WHEN ? ~ '^[0-9a-f-]{36}$' THEN ?::uuid END)))
                    RETURNING *
                )
                SELECT pg_notify('nguon_admin', json_build_object(
                    'type', 'AUDIT',
                    'data', json_build_object(
                        'id', id, 'occurredAt', occurred_at, 'service', service, 'category', category,
                        'action', action, 'actorUserId', actor_user_id, 'actorName', actor_name,
                        'entityType', entity_type, 'entityId', entity_id, 'summary', summary, 'gateId', gate_id)
                )::text) FROM entry
                """,
                rs -> {
                },
                SERVICE, category, action, actorId, actorName, entityType, id, summary,
                entityType, id, id, id, id, id, id,
                fallbackGate == null ? "" : fallbackGate, fallbackGate);
    }
}
