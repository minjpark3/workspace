#!/usr/bin/env bash
# PostgreSQL(MJ OS + n8n) 덤프를 NAS 로 백업하고 30일 지난 파일은 지운다.
# 크론 예시 (매일 새벽 3시):  0 3 * * * cd /opt/mj-os && ./scripts/backup.sh >> /var/log/mjos-backup.log 2>&1
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a

DEST="${NAS_BACKUP_DIR:?NAS_BACKUP_DIR 가 .env 에 없습니다}/POSTGRES_DUMPS"
mkdir -p "$DEST"
STAMP=$(date +%Y%m%d-%H%M)

for DB in mjos n8n; do
  OUT="$DEST/${DB}-${STAMP}.sql.gz"
  docker compose exec -T postgres pg_dump -U "${DB_USER:-mjos}" "$DB" | gzip > "$OUT"
  # 빈 덤프 방지
  if [ "$(gzip -cd "$OUT" | head -c 100 | wc -c)" -lt 50 ]; then
    echo "백업 파일이 비어 있습니다: $OUT" >&2
    exit 1
  fi
  echo "OK $OUT ($(du -h "$OUT" | cut -f1))"
done

find "$DEST" -name '*.sql.gz' -mtime +30 -delete
