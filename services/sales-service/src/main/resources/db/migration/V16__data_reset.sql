-- When the festival data was last erased (deploy/vps/reset-data.sh). A sale,
-- scan or print made before it — still waiting on a till or in a browser —
-- is not taken in afterwards: it belongs to the erased data.
CREATE TABLE data_reset (
    id       SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    reset_at TIMESTAMPTZ NOT NULL
);
