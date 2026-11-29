#!/bin/bash
# Postgres backup (System Design p.1). Dumps the compose Postgres
# (epitomejob DB — users, jobs, tracker, approvals, billing, the token
# vault, RAG vectors) to a timestamped custom-format archive, verifies
# the archive is readable, and prunes dumps older than 7 days.
#
# There is NO other backup: the DB volume (pgdata) is the only copy of
# user data, and `docker compose down -v` deletes it. Run this before
# any destructive compose operation and on a schedule (daily cron is
# enough at this scale — a dump takes seconds).
#
# Usage (from the repo root):
#   ./scripts/backup-postgres.sh            # backup + verify + prune
#   ./scripts/backup-postgres.sh --dry-run  # show what would run, do nothing
#
# Restore (manual — read the command before running it):
#   docker compose stop backend agent-brain temporal-worker resume-builder
#   docker compose exec -T postgres dropdb -U epitomejob epitomejob
#   docker compose exec -T postgres createdb -U epitomejob epitomejob
#   docker compose exec -T postgres pg_restore -U epitomejob -d epitomejob \
#     < backups/epitomejob-<timestamp>.dump
#   docker compose start backend agent-brain temporal-worker resume-builder
# The dump is a pg_dump custom format (-Fc): pg_restore recreates the
# schemas, tables, indexes and rows. RAG vectors (pgvector) restore with
# the data — the extension lives in the image (pgvector/pgvector:pg16),
# not in the dump.
set -euo pipefail

RETAIN_DAYS=7
BACKUP_DIR="backups"
DRY_RUN=0
if [ "${1:-}" = "--dry-run" ]; then DRY_RUN=1; fi

cd "$(dirname "$0")/.."   # repo root, wherever the script is called from

mkdir -p "$BACKUP_DIR"
STAMP=$(date +%Y%m%d-%H%M%S)
FILE="$BACKUP_DIR/epitomejob-$STAMP.dump"

# The password comes from the CONTAINER's own environment
# (POSTGRES_PASSWORD is set in docker-compose.yml), so the host shell
# never sees it and it never lands in a log.
if [ "$DRY_RUN" -eq 1 ]; then
  echo "would run: docker compose exec -T postgres sh -c 'PGPASSWORD=\$POSTGRES_PASSWORD pg_dump -U epitomejob -d epitomejob -Fc' > $FILE"
  echo "would run: docker compose exec -T postgres pg_restore -l < $FILE"
  echo "would prune: dumps in $BACKUP_DIR older than $RETAIN_DAYS days"
  exit 0
fi

if ! docker compose exec -T postgres pg_isready -U epitomejob -d epitomejob > /dev/null 2>&1; then
  echo "backup-postgres: postgres is not accepting connections. Start the stack first: docker compose up -d postgres" >&2
  exit 1
fi

docker compose exec -T postgres sh -c 'PGPASSWORD=$POSTGRES_PASSWORD pg_dump -U epitomejob -d epitomejob -Fc' > "$FILE"
SIZE=$(stat -f%z "$FILE" 2>/dev/null || stat -c%s "$FILE")
if [ "$SIZE" -lt 1024 ]; then
  echo "backup-postgres: dump is suspiciously small ($SIZE bytes): $FILE" >&2
  exit 1
fi
# Verify the archive is readable: pg_restore -l lists its table of
# contents without restoring anything. A corrupt/truncated dump fails here.
docker compose exec -T postgres pg_restore -l < "$FILE" > /dev/null
echo "backup-postgres: wrote $FILE ($SIZE bytes, verified)"

# Prune: keep the last 7 days of dumps.
DELETED=$(find "$BACKUP_DIR" -name 'epitomejob-*.dump' -type f -mtime +"$RETAIN_DAYS" -print -delete | wc -l | tr -d ' ')
if [ "$DELETED" -gt 0 ]; then
  echo "backup-postgres: pruned $DELETED dump(s) older than $RETAIN_DAYS days"
fi
