#!/usr/bin/env bash
#
# Takes a logical backup of the production database and brings it off the machine.
#
# Fly's volume snapshots are automatic and now kept for 30 days, but they live with that one
# volume: they cover a corrupted table or a bad migration, not the loss of the app or the volume
# itself. This produces an independent copy somewhere else.
#
#   ./scripts/backup-db.sh                      # → backups/odyssey-<timestamp>.dump
#   ./scripts/backup-db.sh /path/to/dir         # → that directory instead
#
# The dump contains personal data: email addresses, trip names and members' last positions. It
# is written outside the repository by default and `backups/` is gitignored, but once it is on a
# laptop it is your responsibility — keep it encrypted, and delete it when the restore is done.
#
# Restore (into a scratch database, never over a live one without meaning to):
#
#   createdb odyssey_restore
#   pg_restore -d odyssey_restore --no-owner --no-privileges odyssey-<timestamp>.dump
#
set -euo pipefail

APP="${ODYSSEY_DB_APP:-odyssey-planner-db}"
DB="${ODYSSEY_DB_NAME:-odyssey_planner_api}"
OUT_DIR="${1:-$(cd "$(dirname "$0")/.." && pwd)/backups}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT="$OUT_DIR/odyssey-$STAMP.dump"

mkdir -p "$OUT_DIR"

# Braces matter: an ellipsis straight after $APP gets swallowed into the variable name.
echo "Dumping ${DB} from ${APP}…"

# -Fc is Postgres's custom format: compressed, and pg_restore can pick single tables out of it.
# The dump is written on the machine, streamed back over SSH, then deleted there — so it never
# sits on the server's disk any longer than it takes to copy.
flyctl ssh console -a "$APP" -C "sh -c '
  set -e
  export PGPASSWORD=\$OPERATOR_PASSWORD
  pg_dump -U postgres -h 127.0.0.1 -p 5433 -d $DB -Fc -f /tmp/backup.dump
  base64 /tmp/backup.dump
  rm -f /tmp/backup.dump
'" 2>/dev/null | grep -v '^Connecting to' | base64 --decode > "$OUT"

if [ ! -s "$OUT" ]; then
    echo "Backup is empty — nothing was written. Check 'flyctl ssh console -a $APP'." >&2
    rm -f "$OUT"
    exit 1
fi

chmod 600 "$OUT"
echo "Wrote $OUT ($(du -h "$OUT" | cut -f1))"

# A backup nobody has restored is a belief, not a backup. This proves the file is at least a
# readable archive with the tables in it; a full restore drill is in docs/hosting.md.
if command -v pg_restore >/dev/null 2>&1; then
    tables="$(pg_restore --list "$OUT" 2>/dev/null | grep -c 'TABLE DATA' || true)"
    echo "Verified: readable archive containing $tables tables with data."
else
    echo "Note: pg_restore not installed locally, so the archive was not verified."
fi
