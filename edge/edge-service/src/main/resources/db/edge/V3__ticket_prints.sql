-- How many times each ticket was printed on paper: the first print, then
-- every reprint (each one recorded in event_log as a signed PRINT record,
-- with who, when and why, and sent to central).
ALTER TABLE ticket ADD COLUMN print_count INTEGER NOT NULL DEFAULT 0;
