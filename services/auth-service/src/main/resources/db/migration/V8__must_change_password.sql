-- Set on an account whose password was given to its owner by someone else
-- (the first admin after deploy/vps/reset-data.sh): at the next sign-in the
-- owner must choose a new one before anything else.
ALTER TABLE app_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
