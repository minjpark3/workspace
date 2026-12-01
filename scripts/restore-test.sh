#!/usr/bin/env bash
# 백업이 '진짜로' 복구되는지 확인하는 리허설. 운영 DB 는 건드리지 않는다.
# 가장 최근 mjos 덤프를 임시 컨테이너에 복원하고 주요 테이블 행 수를 출력한 뒤 컨테이너를 지운다.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a

LATEST=$(ls -t "${NAS_BACKUP_DIR}/POSTGRES_DUMPS"/mjos-*.sql.gz | head -1)
echo "복원 대상: $LATEST"
NAME=mjos-restore-test
docker rm -f $NAME >/dev/null 2>&1 || true
docker run -d --name $NAME -e POSTGRES_PASSWORD=test -e POSTGRES_DB=mjos postgres:16-alpine >/dev/null
trap 'docker rm -f $NAME >/dev/null' EXIT
until docker exec $NAME pg_isready -U postgres -d mjos >/dev/null 2>&1; do sleep 1; done
sleep 2
gzip -cd "$LATEST" | docker exec -i $NAME psql -q -U postgres -d mjos >/dev/null
docker exec $NAME psql -U postgres -d mjos -c "
  select 'orders' t, count(*) from orders union all
  select 'stock_movements', count(*) from stock_movements union all
  select 'inquiries', count(*) from inquiries union all
  select 'content_items', count(*) from content_items union all
  select 'review_items', count(*) from review_items;"
echo "✅ 복구 리허설 성공"
