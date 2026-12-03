#!/bin/sh
# Starts the festival over with empty data, ON THE VPS (in ~/nguon-pos):
#
#   sh deploy/vps/reset-data.sh
#
# ERASED: users, gates, sales, tickets, entry scans, prints, enrolled tills
#   and their enrollment codes, till sessions, the live feed, the activity
#   journals. Sale numbers start again at NG-000001.
# KEPT: the festival settings (name, logo, ticket and receipt design and
#   texts), the ticket types (names, prices, texts, options — no longer tied
#   to a gate, since the gates are erased: sold at every gate until the admin
#   assigns them again), the media library, the subscription, the till
#   versions with their installers and which one is published.
#
# Then:
#   - one account, "admin" (Super administrateur), with a temporary password
#     shown ONCE here; at the first sign-in he must choose his own;
#   - every open session is signed out (new JWT signing secret);
#   - each till, at its next connection, is told it was removed and shows its
#     enrollment screen: the admin creates the gates and enrolls the tills
#     again (Portes & caisses → Enrôler une caisse). A sale or scan made
#     before the reset and still waiting on a till is not taken in.
#
# Before anything, a full backup: backups/before-reset/nguon-<date>.dump
# (restore with deploy/vps/restore.sh). Touches only this project's
# containers. Needs the code of 4 Dec 2026 or later deployed first
# (sh deploy/vps/update.sh auth-service sales-service catalog-service pos-pwa).
set -eu
cd "$(dirname "$0")/../.."
[ -f .env ] || { echo "Run it in ~/nguon-pos (no .env here)." >&2; exit 1; }
umask 077

psql_q() { docker compose exec -T postgres sh -c 'psql -X -q -tA -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'; }

# 1. The deployed code must know about the reset (sales.data_reset, auth.app_user.must_change_password).
ready=$(echo "SELECT (to_regclass('sales.data_reset') IS NOT NULL)::int + (SELECT count(*) FROM information_schema.columns
  WHERE table_schema = 'auth' AND table_name = 'app_user' AND column_name = 'must_change_password');" | psql_q)
if [ "$ready" != "2" ]; then
  echo "The server runs older code. First: sh deploy/vps/update.sh auth-service catalog-service sales-service pos-pwa" >&2
  exit 1
fi
est=$(echo "SELECT count(*) FROM catalog.establishment;" | psql_q)
[ "$est" = "1" ] || { echo "Expected exactly one festival (establishment), found $est: stopping." >&2; exit 1; }

# 2. What goes.
echo "This ERASES on $(hostname):"
echo "SELECT '  users: ' || (SELECT count(*) FROM auth.app_user) || ', gates: ' || (SELECT count(*) FROM catalog.gate)
  || ', sales: ' || (SELECT count(*) FROM sales.transaction) || ', tickets: ' || (SELECT count(*) FROM sales.ticket)
  || ', scans: ' || (SELECT count(*) FROM sales.entry_scan) || ', enrolled tills: ' || (SELECT count(*) FROM sales.device)
  || ', journal lines: ' || ((SELECT count(*) FROM auth.audit_log) + (SELECT count(*) FROM catalog.audit_log) + (SELECT count(*) FROM sales.audit_log));" | psql_q
echo "and keeps the festival settings, ticket design and texts, ticket types, media and till versions."
printf 'Type EFFACER to go on: '
read -r answer
[ "$answer" = "EFFACER" ] || { echo "Nothing done."; exit 1; }

# 3. Backup, checked readable, kept apart from the nightly rotation.
stamp=$(date +%Y%m%d-%H%M%S)
mkdir -p backups/before-reset
dump="backups/before-reset/nguon-$stamp.dump"
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' > "$dump.part"
docker compose exec -T postgres pg_restore --list < "$dump.part" > /dev/null
mv "$dump.part" "$dump"
cp .env "backups/before-reset/env-$stamp"
echo "Backup: $dump ($(du -h "$dump" | cut -f1))"

# 4. A temporary password: 16 characters, letters and digits (no look-alikes).
while :; do
  PW=$(LC_ALL=C tr -dc 'A-HJ-NP-Za-km-z2-9' < /dev/urandom | head -c 16)
  case "$PW" in *[0-9]*) case "$PW" in *[A-Za-z]*) break ;; esac ;; esac
done

# 5. Nothing may arrive while erasing: sales-service (where tills and browsers send) stops first.
docker compose stop sales-service

# One transaction: all erased and the admin created, or nothing. No CASCADE:
# a kept table (ticket types, versions…) can never go along.
psql_q <<SQL
BEGIN;
CREATE EXTENSION IF NOT EXISTS pgcrypto;
TRUNCATE auth.user_gate, auth.app_user, auth.audit_log,
         catalog.ticket_type_gate, catalog.gate, catalog.audit_log,
         sales.ticket, sales.transaction_line, sales.transaction, sales.entry_scan, sales.ticket_print,
         sales.till_session, sales.terminal, sales.device, sales.enrollment_code, sales.edge_feed, sales.audit_log;
ALTER SEQUENCE sales.transaction_reference_seq RESTART WITH 1;
INSERT INTO sales.data_reset (id, reset_at) VALUES (1, now())
  ON CONFLICT (id) DO UPDATE SET reset_at = excluded.reset_at;
INSERT INTO auth.app_user (establishment_id, username, password_hash, full_name, role, active, must_change_password, created_at, updated_at)
  SELECT id, 'admin', crypt('$PW', gen_salt('bf', 12)), 'Administrateur', 'SUPER_ADMIN', TRUE, TRUE, now(), now()
  FROM catalog.establishment;
COMMIT;
SQL
echo "Data erased; account admin created."

# 6. Every old session signed out: a new JWT signing secret, then the services restarted with it.
NEW=$(openssl rand -hex 48)
sed -i "s|^JWT_SIGNING_SECRET=.*|JWT_SIGNING_SECRET=$NEW|" .env
grep -q "^JWT_SIGNING_SECRET=$NEW\$" .env || { echo "Could not renew JWT_SIGNING_SECRET in .env — set it by hand, then restart." >&2; exit 1; }
docker compose up -d --no-deps --force-recreate auth-service catalog-service sales-service
echo "Waiting for the services to start…"
for i in $(seq 1 60); do
  sleep 2
  if docker compose logs --since 3m sales-service 2>/dev/null | grep -q "Started SalesServiceApplication"; then break; fi
done
docker compose restart nginx
sleep 2
code=$(curl -s -o /dev/null -w "%{http_code}" "http://127.0.0.1:${POS_HTTP_PORT:-8090}/")
echo "Site: HTTP $code"

cat <<EOF

Done. Sign in at https://pos.nguonevents.com with:

    username:            admin
    temporary password:  $PW

It is shown only here: note it now. At the first sign-in the admin must
choose his own password. Then, in the back office:
  1. Portes & caisses → Nouvelle porte, for each gate;
  2. Billetterie → check each ticket type (assign it to its gates if needed);
  3. Utilisateurs → the cashiers and coordinators;
  4. Portes & caisses → Enrôler une caisse, then the code on each till
     (each till shows its enrollment screen by itself).
Backup of the erased data: $dump
EOF
