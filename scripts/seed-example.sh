#!/usr/bin/env bash
# 예시 자재·상품·공부 과목 등록. 숫자(단가·사용량·출력시간)를 실제 값으로 고친 뒤 실행하세요.
# 같은 코드/SKU 로 다시 실행하면 덮어씁니다(upsert).
# 사용: MJOS_URL=http://127.0.0.1:8080 ./scripts/seed-example.sh
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a
URL="${MJOS_URL:-http://127.0.0.1:8080}"
post() { curl -sf -X POST "$URL$1" -H "X-API-Key: $MJOS_API_KEY" -H "Content-Type: application/json" -d "$2"; echo; }

# ---- 자재 (kind: FILAMENT / PART / PACKAGING, unitCost: 원/단위, safetyStock: 발주 알림 기준) ----
post /api/materials '{"code":"PLA-BROWN","kind":"FILAMENT","name":"PLA 갈색","material":"PLA","color":"갈색","unit":"g","unitCost":22,"safetyStock":300}'
post /api/materials '{"code":"PLA-WHITE","kind":"FILAMENT","name":"PLA 흰색","material":"PLA","color":"흰색","unit":"g","unitCost":22,"safetyStock":300}'
post /api/materials '{"code":"CLICKER-SW","kind":"PART","name":"클리커 스위치","unit":"ea","unitCost":350,"safetyStock":20}'
post /api/materials '{"code":"KEYRING","kind":"PART","name":"키링 고리","unit":"ea","unitCost":120,"safetyStock":30}'
post /api/materials '{"code":"BOX-S","kind":"PACKAGING","name":"포장 박스 S","unit":"ea","unitCost":250,"safetyStock":20}'

# ---- 상품 (printMinutes: 1개 출력 시간, lossFactor: 실패·서포트·퍼지 보정, bom: 1개당 소요량) ----
post /api/products '{
  "sku":"FISH-CLICKER","name":"붕어빵 클리커","price":12000,"printMinutes":40,"packagingCost":200,"lossFactor":1.10,
  "bom":[{"materialCode":"PLA-BROWN","qtyPerUnit":18},{"materialCode":"CLICKER-SW","qtyPerUnit":1},
         {"materialCode":"KEYRING","qtyPerUnit":1},{"materialCode":"BOX-S","qtyPerUnit":1}]}'

# ---- 초기 재고 입고 (code, qty, unitCost 선택) ----
post /api/stock/receive '{"code":"PLA-BROWN","qty":1000}'
post /api/stock/receive '{"code":"PLA-WHITE","qty":1000}'
post /api/stock/receive '{"code":"CLICKER-SW","qty":50}'
post /api/stock/receive '{"code":"KEYRING","qty":50}'
post /api/stock/receive '{"code":"BOX-S","qty":40}'

# ---- 공부 과목 — 시험일·접수마감을 "YYYY-MM-DD" 로 넣으면 캘린더에도 등록됨 (큐넷에서 실제 일정 확인) ----
post /api/study/subjects '{"name":"정보처리기사","examDate":null,"registrationDeadline":null,"dailyGoalMin":60,
  "units":["소프트웨어 설계","소프트웨어 개발","데이터베이스 구축","프로그래밍 언어 활용","정보시스템 구축 관리"]}'
post /api/study/subjects '{"name":"정보보안기사","dailyGoalMin":60,
  "units":["시스템 보안","네트워크 보안","애플리케이션 보안","정보보안 일반","정보보안 관리 및 법규"]}'

echo "✅ 예시 데이터 등록 완료 — 텔레그램에서 /products /stock /study 로 확인"
