#!/usr/bin/env bash
# Nightly Postgres backup (Phase P6, prod-readiness-plan.md): pg_dump | gzip straight to
# S3-compatible object storage with a versioned key, so a dead VM never takes the only copy.
#
# Runs from deploy/meridian-backup.timer on the durable VM; credentials come from the
# EnvironmentFile (or AWS_* defaults of awscli). Requires: docker (for pg_dump against the
# compose container), aws CLI configured for the target bucket.
set -euo pipefail

BUCKET="${BACKUP_S3_BUCKET:?export BACKUP_S3_BUCKET (s3://...)}"
CONTAINER="${BACKUP_PG_CONTAINER:-meridian-prod-postgres-1}"   # docker compose default name
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
KEY="meridian/${STAMP}.sql.gz"

docker exec "$CONTAINER" pg_dump -U "${MERIDIAN_DB_USER:-meridian}" meridian | gzip | \
  aws s3 cp - "$BUCKET/$KEY" --sse AES256
echo "uploaded $KEY"

# Retention is enforced by an object-lock or lifecycle rule on the bucket (one-time setup):
#   aws s3api put-bucket-lifecycle-configuration --bucket ... --lifecycle-configuration '...'
# Keep 30 days of daily dumps unless your RPO says otherwise.
