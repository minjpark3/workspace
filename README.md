# MJ OS — 1인 사업 운영 시스템

3D 프린터 사업의 주문·재고·생산, 인테리어 고객 관리, 콘텐츠 제작, 자격증 공부를
**텔레그램 버튼과 웹 대시보드 하나로** 운영하는 Spring Boot 업무 시스템입니다.

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-336791)
![Docker Compose](https://img.shields.io/badge/Docker-Compose-2496ED)
![Telegram Bot](https://img.shields.io/badge/Telegram-Bot-26A5E4)
![Claude API](https://img.shields.io/badge/Claude-API-D97757)

![대시보드 — 지금 할 일](screenshots/mjos-dashboard.png)

---

## 무엇을 하나요

| 영역 | 기능 |
|---|---|
| **3D 프린터 사업** | 주문 등록(텔레그램·대시보드·메일 자동 수집), 재료 목록(BOM) 기반 **예약 재고**, 납기 예측, 원가·순이익·출력 1시간당 수익, 프린터 3대 상태 수집과 출력 완료/실패 알림, 유지보수 주기 |
| **인테리어 마케팅** | 문의 관리(CRM)와 후속 연락 일정, 현장 메모 → AI 릴스 대본 초안 → **팩트체크 승인** |
| **콘텐츠** | 인테리어 릴스·MOLD MOLT·유튜브 제작 단계 관리, 영상 자막으로 제목·해시태그·편집 구간 생성 |
| **공부** | 단원 진도, 오답 노트, 간격 반복 복습(1·3·7·14·30일, **하루 상한**·미루기·건너뛰기), 시험 D-day |
| **공통** | 매일 07:30 통합 보고, 지금 할 일 목록, 승인 대기, Google Calendar 동기화, **말로 입력**(AI가 정리 → 확인 후 실행) |

## 화면

| 웹 대시보드 · 3D 탭 | 텔레그램 (버튼만으로 사용) |
|---|---|
| ![3D 프린터 탭](screenshots/mjos-dashboard-3d.png) | ![텔레그램 흐름](screenshots/mjos-telegram.png) |

- 대시보드: "지금 할 일"이 맨 위에 모이고, 주문·재고·문의 줄마다 처리 버튼이 있습니다. 휴대폰에서는 아래 탭으로 바뀝니다.
- 텔레그램: 화면 아래 고정 메뉴 → 목록 → 상세 → 동작 버튼으로 이어집니다. 화면 이동은 새 메시지를 보내지 않고 **같은 메시지를 수정**해서 대화창이 쌓이지 않습니다.

## 구조

```mermaid
flowchart LR
    TG[텔레그램<br/>버튼·명령·자연어] -- long polling --> APP
    WEB[웹 대시보드] -- REST + API Key --> APP
    N8N[n8n<br/>주문·문의 메일 파싱] -- /api/ingest --> APP
    subgraph APP[Spring Boot · 모듈러 모놀리스]
        CORE[core<br/>승인 큐 · 멱등성 · 감사 로그 · 일정]
        PRINT[printing] --- CORE
        INT[interior] --- CORE
        CON[content] --- CORE
        STU[study] --- CORE
        AI[ai<br/>제안 전용 도구 · 예산 상한]
    end
    APP --> DB[(PostgreSQL)]
    APP -- REST 폴링 --> HA[Home Assistant<br/>Bambu Lab 3대]
    APP -- 커밋 후 반영 --> CAL[Google Calendar]
    AI --> CLAUDE[Claude API]
```

- **업무 규칙은 전부 Spring에** 둡니다. n8n은 메일을 파싱해서 API를 부르는 어댑터 역할만 합니다.
- 프린터·캘린더·AI는 인터페이스 뒤에 있어서, 설정이 없으면 그 기능만 꺼지고 나머지는 동작합니다(프린터는 Mock 모드 제공).
- 텔레그램은 웹훅 대신 long polling을 써서 **집 서버를 인터넷에 노출하지 않습니다.** 외부 접속은 Tailscale로만 합니다.

---

## 설계에서 고민한 점

### 1. 재고를 "숫자"가 아니라 "이동 기록"으로
재고 수량 컬럼을 직접 고치는 대신, `stock_movements`에 **입고·예약·해제·차감·보정** 기록만 쌓고 현재고와 예약량은 합계로 계산합니다.

```
주문 접수 → RESERVE(예약 +220g)   출력 완료 → CONSUME(현재고 −220g, 예약 −220g)   취소 → RELEASE(예약 −220g)
```

- 실패·서포트·퍼지 손실은 상품별 보정 계수(기본 1.10)로 예약량에 반영합니다.
- "재고가 왜 이 숫자인가?"에 언제나 이력으로 답할 수 있고, 수동 보정은 승인을 거칩니다.
- 코드: [InventoryService](server/src/main/java/com/mjos/printing/InventoryService.java)

### 2. 되돌리기 어려운 작업은 사람 승인 + 한 번만 실행
주문 취소, 재고 보정, 콘텐츠 게시 전 팩트체크는 승인 대기열을 거칩니다.

- 상태 변경은 `update … where status in ('PENDING','ON_HOLD')` 한 문장으로만 합니다. **버튼을 동시에 두 번 눌러도 실행은 한 번**입니다.
- 승인, 작업 실행, 완료 기록을 **하나의 트랜잭션**으로 묶어서, 실패하면 작업이 바꾼 데이터까지 모두 되돌리고 '실패'로만 남깁니다.
- 새 작업은 `ApprovalHandler` 구현체를 추가하는 것만으로 붙습니다(전략 패턴).
- 같은 주문 메일이 두 번 와도 `insert … on conflict do nothing`으로 처리 키를 먼저 차지해서 한 번만 등록합니다(멱등성).
- 코드: [ApprovalService](server/src/main/java/com/mjos/core/approval/ApprovalService.java), [Idempotency](server/src/main/java/com/mjos/core/Idempotency.java)

### 3. AI는 "제안"만, 실행은 사람이
"스마트스토어 붕어빵 흰색 10개 금요일까지"라고 보내면 Claude가 `create_order` 도구 호출로 정리합니다. 이 호출은 **실행되지 않고 제안으로만** 저장됩니다.

| 안전장치 | 방법 |
|---|---|
| 실행 권한 없음 | 도구 호출 결과를 저장만 하고, 사용자가 [✅ 실행]을 눌러야 서비스 계층이 실행 |
| 지어낸 값 차단 | AI가 고른 SKU·자재 코드·주문 번호를 DB로 다시 검증, 하나라도 틀리면 실행 버튼 자체를 숨김 |
| 위험 작업 이중 확인 | 주문 취소·재고 보정은 AI 경유라도 다시 승인 대기열로 |
| 중복·방치 방지 | 제안은 한 번만 실행되고 30분 뒤 만료 |
| 비용 | 월 예산 상한을 넘으면 호출 자체를 막고, 모든 호출의 토큰·비용 기록 |

- 코드: [IntentService](server/src/main/java/com/mjos/ai/IntentService.java), [AiClient](server/src/main/java/com/mjos/ai/AiClient.java)

### 그 밖의 결정

| 결정 | 이유 |
|---|---|
| 마이크로서비스 대신 **모듈러 모놀리스** | 1인 운영에서 서비스 분리의 운영 비용이 이득보다 큼. 도메인 간에는 인터페이스(`Notifier`, 이벤트)로만 연결 |
| JPA 대신 **JdbcClient + 명시적 SQL** | 합계·원장·`on conflict` 같은 PostgreSQL 기능을 그대로 쓰고, 실행되는 쿼리를 숨기지 않기 위해 |
| 캘린더는 **DB → Calendar 단방향**, 커밋 후 반영 | DB가 원본. 롤백된 작업이 외부에 새지 않음 |
| 테스트는 **실제 PostgreSQL**(임베디드) | `on conflict`, `jsonb`, `generate_series`까지 검증. Docker 없이도 실행 가능 |

---

## 코드 리뷰 후 개선 이력

처음 버전을 리뷰해서 찾은 문제를 각각 테스트와 함께 고쳤습니다. 커밋 기록에서 변경 전후를 볼 수 있습니다.

| 문제 | 수정 | 검증 |
|---|---|---|
| DB 트랜잭션 안에서 Google Calendar 호출 → 롤백돼도 일정이 남고, 느린 외부 호출이 DB 연결을 점유 | 일정 변경을 이벤트로 발행하고 `@TransactionalEventListener(AFTER_COMMIT)`에서 반영 | 롤백 시 캘린더 미호출, 커밋 후 1회 생성 ([테스트](server/src/test/java/com/mjos/core/CalendarAfterCommitTest.java)) |
| 승인 → 실행 → 완료 기록이 각각 다른 트랜잭션 → 중간 실패 시 상태와 데이터 불일치 | `TransactionTemplate`으로 하나로 묶고, 실패하면 전부 롤백 후 '실패'만 기록 | 데이터를 쓰고 실패하는 작업의 변경이 되돌려지는지 확인 ([테스트](server/src/test/java/com/mjos/core/ApprovalTransactionTest.java)) |
| 텔레그램 명령어 파서와 버튼 흐름이 같은 기능을 중복 구현 | 봇은 전송 계층(594 → 172줄)으로 줄이고, 명령어는 버튼 화면의 바로가기로 통합 | 텔레그램 패키지 1,778 → 1,460줄. 정리 중 **복습 [완료] 중복 클릭 버그**를 테스트로 발견해 함께 수정 |

---

## 실행

```bash
# 1) 테스트 (Docker 불필요, 임베디드 PostgreSQL)
cd server && ./mvnw test

# 2) 로컬 실행 — 내장 DB + 가짜 프린터 + 텔레그램 흉내 콘솔
./mvnw spring-boot:test-run
#    → http://localhost:8080/board  (대시보드)
#    → http://localhost:8080/dev    (채팅 콘솔, '예시 데이터 넣기' 버튼)

# 3) 서버 배포 (PostgreSQL · n8n · Home Assistant · Uptime Kuma 포함)
cp .env.example .env && docker compose up -d --build
```

텔레그램 봇, Bambu Lab 프린터, Google Calendar, Claude API, NAS 백업 연결 방법은 [SETUP.md](SETUP.md)에 단계별로 있습니다.

## 프로젝트 구조

```
server/src/main/java/com/mjos/
├── core/       승인 큐, 멱등성, 감사 로그, 통합 일정, 캘린더 동기화
├── printing/   주문, 원장 재고(BOM·예약), 납기 예측, 원가·수익, 프린터 모니터, 유지보수
├── interior/   인테리어 문의 CRM
├── content/    콘텐츠 파이프라인 (AI 초안 + 팩트체크 승인)
├── study/      진도, 오답, 간격 반복 복습
├── ai/         Claude 클라이언트(예산 상한), 자연어 → 제안
├── telegram/   전송 계층(TelegramBot) + 화면·버튼 흐름(TelegramFlows)
└── report/     대시보드 API, 아침 보고, 정기 알림
server/src/main/resources/
├── db/migration/   Flyway 스키마
├── board/          웹 대시보드 (빌드 없는 단일 HTML)
└── dev/            로컬 전용 텔레그램 흉내 콘솔
n8n/workflows/      주문·문의 메일 수집, 에러 알림
scripts/            백업, 복구 리허설, 영상 전처리(ffmpeg), 예시 데이터
```

| 규모 | |
|---|---|
| Java | 약 5,500줄 · 패키지 9개 |
| 테스트 | 21개 (단위 4 + 통합 17) |
| DB | 테이블 22개 |

## 알려진 한계

- **납기 예측은 근사치입니다.** 프린터 기종별 베드 크기·AMS 색 제약을 반영하지 않습니다.
- **원가는 주문 시점 추정값입니다.** 출력 완료 시 주문 전체 재고를 한 번에 차감하므로 부분 출력은 표현하지 못합니다.
- **대화 상태가 메모리에만 있습니다.** 텔레그램 단계 입력과 AI 제안이 메모리에만 있어서 재시작하면 사라지고, 사용자 1명·서버 1대를 전제로 합니다.
- **텔레그램 메시지는 최대 1회 처리됩니다.** 처리 직전에 읽은 위치를 저장해서, 처리 중 서버가 죽으면 그 메시지는 유실됩니다. 같은 명령이 두 번 실행되는 것보다 낫다고 판단했습니다.
- **실제 외부 연동은 단계적으로 검증 중입니다.** Home Assistant 센서 이름과 메일 파싱 정규식은 실제 환경에 맞춰야 합니다.

---

Claude Code(AI)와 함께 개발했습니다.
