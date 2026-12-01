-- Sessions left open by tills that went silent (switched off, connection lost)
-- end when the till was last heard from; from now on PresenceService does it
-- as soon as a till is marked offline.
UPDATE till_session s SET ended_at = s.last_seen_at
FROM terminal t
WHERE t.id = s.terminal_id AND s.ended_at IS NULL AND NOT t.online;
