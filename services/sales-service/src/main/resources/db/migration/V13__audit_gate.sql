-- The gate an activity happened at (a till's sign-in, a sale, a scan, a
-- reprint…), so the journal can be read gate by gate. NULL: back-office or
-- platform activity. Filled at write time from what the entry is about.
ALTER TABLE audit_log ADD COLUMN gate_id UUID;

UPDATE audit_log a SET gate_id = CASE a.entity_type
    WHEN 'TERMINAL'    THEN (SELECT t.gate_id FROM terminal t WHERE t.id::text = a.entity_id)
    WHEN 'TRANSACTION' THEN (SELECT x.gate_id FROM transaction x WHERE x.id::text = a.entity_id)
    WHEN 'TICKET'      THEN (SELECT k.gate_id FROM ticket k WHERE k.id::text = a.entity_id)
    WHEN 'DEVICE'      THEN (SELECT d.gate_id FROM device d WHERE d.id::text = a.entity_id)
    WHEN 'GATE'        THEN CASE WHEN a.entity_id ~ '^[0-9a-f-]{36}$' THEN a.entity_id::uuid END
END;

-- Reprints have their own category in the journal.
UPDATE audit_log SET category = 'PRINT' WHERE action = 'TICKET_REPRINTED';

CREATE INDEX idx_audit_log_gate ON audit_log (gate_id, occurred_at DESC);
