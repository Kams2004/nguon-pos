-- Where each till is with the published version, as it reports it every
-- few seconds: UP_TO_DATE, DOWNLOADING, READY (waiting for nobody to be
-- signed in), INSTALLING, FAILED (with why), UNSUPPORTED.
ALTER TABLE device
    ADD COLUMN update_state  VARCHAR(20),
    ADD COLUMN update_target VARCHAR(40),
    ADD COLUMN update_error  VARCHAR(300),
    ADD COLUMN update_at     TIMESTAMPTZ;
