# MJ OS 설치 가이드: 직접 해야 할 일

코드, Docker 구성, n8n 워크플로우, 스크립트는 모두 준비되어 있습니다.
아래는 **계정, 기기, 비밀 값**이 필요해서 직접 하셔야 하는 일만 모았습니다.
위에서부터 순서대로 하면 되고, 단계마다 끝나면 텔레그램에서 바로 확인할 수 있습니다.

> 외부 연동(텔레그램 외)은 값을 비워두면 그 기능만 꺼집니다. 나머지는 정상 동작합니다.
> 예: 프린터는 `PRINTER_MODE=mock`이면 가짜 데이터로, AI 키가 없으면 AI 기능 없이 동작합니다.

---

## 0-앞. 아무것도 없이 화면부터 보기 (2분)

IntelliJ·Docker·봇 토큰 없이 터미널 하나로 됩니다.
```bash
cd ~/Downloads/mj-os/server && ./mvnw spring-boot:test-run
```
- **http://localhost:8080/board**: 웹 대시보드 (프린터·매출 차트·주문·재고·일정·문의·콘텐츠·공부·승인을 한 화면에)
- **http://localhost:8080/dev**: 텔레그램 흉내 채팅 콘솔 → '예시 데이터 넣기' → `/menu`
텔레그램 대화 화면을 흉내 낸 로컬 콘솔이라 명령어·버튼·승인 흐름을 그대로 써볼 수 있어요.
(이 콘솔은 로컬 실행에서만 켜지고, 홈서버 Docker 배포에는 포함되지 않습니다. 종료: 터미널에서 Ctrl+C)

## 0-A단계. Docker 없이 IntelliJ에서 바로 실행 (10분)

PostgreSQL도 Docker도 설치하지 않아도 됩니다. 서버 안에서 내장 PostgreSQL이 같이 뜹니다.

1. IntelliJ → Open → `mj-os/server` 폴더 선택 (Maven 프로젝트로 인식됨). Project SDK는 Java 21 이상
2. 프로젝트 루트(`mj-os/`)에 `.env` 만들기 — 로컬에서는 아래 2~3개만 있으면 됩니다
   ```
   TELEGRAM_BOT_TOKEN=BotFather에서_받은_토큰
   TELEGRAM_ALLOWED_CHAT_IDS=
   MJOS_API_KEY=아무_문자열
   ANTHROPIC_API_KEY=
   ```
   (`ANTHROPIC_API_KEY`는 선택. `.env` 줄 끝에 `# 주석`을 붙이면 값에 포함되니 주석은 줄 맨 앞에만 쓰세요)
3. `server/src/test/java/com/mjos/LocalDevApplication.java` 열고 `main` 옆 ▶ 클릭
   (터미널이라면 `cd server && ./mvnw spring-boot:test-run`)
4. 봇에게 아무 말 → 봇이 알려준 chat_id를 `.env`의 `TELEGRAM_ALLOWED_CHAT_IDS`에 넣고 ▶ 다시 실행
5. 예시 데이터: `./scripts/seed-example.sh` → 텔레그램에서 `/menu`

| 확인 | 주소 |
|---|---|
| API 문서 | http://localhost:8080/swagger-ui.html |
| DB (IntelliJ Database 도구) | `jdbc:postgresql://localhost:15432/postgres`, user `postgres`, 비밀번호 없음 |

- 데이터는 `~/.mjos-local/pgdata`에 남습니다. 처음부터 다시: 서버 끄고 `rm -rf ~/.mjos-local`
- 프린터는 가짜 데이터(mock)로 동작하고, n8n·Home Assistant 없이 Spring 기능 전체를 확인할 수 있습니다
- ⚠️ 나중에 홈서버에서 **같은 봇 토큰**으로 띄우면 로컬 실행은 꺼두세요 (봇 하나를 두 곳에서 동시에 수신하면 충돌)

## 0단계. 맥북에서 Docker로 전체 구성 돌려보기 (30분)

실제 서버로 옮기기 전에, 맥에서 전체 흐름이 도는지 먼저 확인합니다.

1. **Docker 설치:** [Docker Desktop](https://www.docker.com/products/docker-desktop/) 또는 OrbStack (지금 맥에는 Docker가 없습니다)
2. **텔레그램 봇 만들기**
   - 텔레그램에서 `@BotFather` → `/newbot` → 이름과 아이디를 정하면 **토큰**이 나옵니다
3. **.env 만들기**
   ```bash
   cd ~/Downloads/mj-os
   cp .env.example .env
   ```
   - 아래 값은 랜덤으로 채웁니다. 각각 터미널에서 실행한 결과를 붙여넣으세요.
     ```bash
     openssl rand -hex 24
     ```
     → `DB_PASSWORD`
     ```bash
     openssl rand -hex 32
     ```
     → `MJOS_API_KEY`, `N8N_ENCRYPTION_KEY` (각각 따로 실행)
   - `TELEGRAM_BOT_TOKEN`: 2번에서 받은 토큰
   - `TELEGRAM_ALLOWED_CHAT_IDS`: **일단 비워둡니다**
4. **실행**
   ```bash
   docker compose up -d --build
   ```
5. **내 chat_id 확인:** 봇에게 아무 말이나 보내면 봇이 `chat_id`를 알려줍니다
   (허용 목록이 비어 있을 때만 이렇게 응답합니다)
   - 받은 값을 `.env`의 `TELEGRAM_ALLOWED_CHAT_IDS=`에 넣고 아래를 실행합니다.
   ```bash
   docker compose up -d --force-recreate server
   ```
6. **예시 데이터 넣고 확인**
   ```bash
   ./scripts/seed-example.sh
   ```
   텔레그램에서 `/menu` → `/printer` (가짜 프린터) → `/order new FISH-CLICKER 3` → `/stock` → `/profit` 순서로 눌러봅니다.

✅ 여기까지 되면 서버 코드는 정상입니다. 이제 실제 연동을 하나씩 켭니다.

---

## 1단계. MSI 노트북을 24시간 서버로

| 할 일 | 방법 |
|---|---|
| 배터리 충전 상한 60~80% | **Windows를 지우기 전에** MSI Center의 Battery Master에서 설정. Linux에서는 [msi-ec](https://github.com/BeardOverflow/msi-ec) 드라이버가 지원하는 모델이면 `charge_control_end_threshold`로 설정 가능 (모델별로 확인 필요) |
| 정전 후 자동 부팅 | BIOS에서 'AC Power Loss / Restore on AC' 옵션을 찾아 켭니다. 노트북은 이 옵션이 없는 모델이 많은데, 배터리가 있으니 짧은 정전에는 꺼지지 않습니다 |
| OS | Ubuntu Server 24.04 LTS 설치 |
| 덮개를 닫아도 계속 동작 | `/etc/systemd/logind.conf`에서 `HandleLidSwitch=ignore`, `HandleLidSwitchExternalPower=ignore`로 바꾼 뒤 `sudo systemctl restart systemd-logind` |
| Docker 설치 | `curl -fsSL https://get.docker.com \| sh` 실행 후 `sudo usermod -aG docker $USER` (다시 로그인) |
| Tailscale 설치 | `curl -fsSL https://tailscale.com/install.sh \| sh` 실행 후 `sudo tailscale up`. 맥북과 휴대폰에도 Tailscale 앱 설치 |

**프로젝트 옮기기:** 맥에서 `mj-os` 폴더를 서버의 `/opt/mj-os`로 복사합니다 (`scp -r` 또는 git).
복사한 다음 `.env`에서 `BIND_ADDR=`를 `tailscale ip -4` 결과로 바꿉니다.

**⚠️ 부팅 순서 문제 (꼭 하세요):** 포트를 Tailscale IP에 묶었기 때문에, 재부팅 때 Docker가 Tailscale보다 먼저 뜨면 컨테이너가 시작되지 않습니다.
```bash
sudo mkdir -p /etc/systemd/system/docker.service.d
sudo tee /etc/systemd/system/docker.service.d/wait-tailscale.conf <<'EOF'
[Unit]
After=tailscaled.service
Wants=tailscaled.service
[Service]
ExecStartPre=/bin/sh -c 'until tailscale ip -4 >/dev/null 2>&1; do sleep 2; done'
EOF
sudo systemctl daemon-reload
```

```bash
cd /opt/mj-os && docker compose up -d --build
```
그다음 `sudo reboot`으로 재부팅해보고, 텔레그램 `/today`가 응답하는지 확인합니다.

> `BIND_ADDR=0.0.0.0` + 방화벽(ufw) 조합은 쓰지 마세요. Docker가 ufw 규칙을 우회해서 포트가 그대로 열립니다.

---

## 2단계. Bambu Lab 프린터 3대 연동

1. 맥/휴대폰 브라우저에서 `http://<서버 Tailscale IP>:8123` 접속 → Home Assistant 초기 계정 생성
2. [HACS 설치](https://hacs.xyz/docs/use/) → HACS에서 **Bambu Lab** (`ha-bambulab`) 설치 → HA 재시작
3. 설정 → 기기 및 서비스 → 통합 추가 → Bambu Lab → **Bambu Cloud 계정으로 로그인**해서 3대 추가
   (설계서 1단계 '클라우드 모드 읽기 전용'. Bambu Handy 앱도 계속 사용 가능)
4. 개발자 도구 → 상태에서 `print_status`를 검색합니다
   - 예: `sensor.p1s_01p00a123456789_print_status`라면 앞부분 `p1s_01p00a123456789`가 prefix입니다
   - `print_progress`, `remaining_time`, `task_name` 센서도 같은 prefix로 있는지 확인합니다
     (이름이 다르면 `server/src/main/resources/application.yml`의 `suffix-*` 값을 수정)
5. 프로필(왼쪽 아래 이름) → 보안 → **장기 액세스 토큰** 생성
6. `.env` 수정
   ```
   PRINTER_MODE=homeassistant
   HA_TOKEN=발급받은토큰
   PRINTER_P1S_PREFIX=...
   PRINTER_X2D_PREFIX=...
   PRINTER_A1_PREFIX=...
   ```
7. 서버 재생성
   ```bash
   docker compose up -d --force-recreate server
   ```
   `/printer`에서 실제 상태가 나오는지 확인합니다. 출력이 끝나면 "✅ 출력 완료 + 주문 선택 버튼"이 오는지도 확인하세요.

---

## 3단계. Google Calendar

1. [Google Cloud Console](https://console.cloud.google.com/)에서 새 프로젝트 → API 및 서비스 → **Google Calendar API 사용 설정**
2. IAM 및 관리자 → 서비스 계정 → 만들기 → 키 탭 → 키 추가 → **JSON** 다운로드
3. 다운로드한 파일을 `mj-os/secrets/google-calendar.json`으로 저장
4. Google Calendar(웹) → 사용할 캘린더 설정
   - **특정 사용자와 공유**: 서비스 계정 이메일(`...@...iam.gserviceaccount.com`)을 추가하고 **일정 변경** 권한을 줍니다
   - **캘린더 통합** 항목의 '캘린더 ID'를 복사합니다
5. `.env` 수정
   ```
   GOOGLE_CALENDAR_ID=복사한ID
   GOOGLE_CREDENTIALS_FILE=/secrets/google-calendar.json
   ```
   그다음 서버를 재생성합니다.
6. `/order new ... 2026-12-20`으로 주문을 넣어보고, 캘린더에 "[3D 프린터] 출고 마감"이 생기는지 확인합니다

---

## 4단계. Claude API (AI 기능)

1. [console.anthropic.com](https://console.anthropic.com/) → API Keys에서 키 발급 → `.env`의 `ANTHROPIC_API_KEY`
2. **콘솔에서도 월 사용 한도(Limits)를 설정하세요.** 서버의 `AI_MONTHLY_BUDGET_USD` 상한과 이중 안전장치가 됩니다
3. 모델은 기본값이 `claude-opus-5-5`입니다 ($4 / $20 per 1M tokens)
   - 비용을 줄이려면 `AI_MODEL=claude-sonnet-5-5` ($2/$10) 또는 `claude-haiku-5-5` ($0.10/$0.50)로 바꿀 수 있습니다. 이때 `AI_INPUT_USD_PER_MTOK`, `AI_OUTPUT_USD_PER_MTOK` 단가도 같이 바꿔야 예산 계산이 맞습니다
   - 릴스 대본 품질을 직접 비교해보고 고르시면 됩니다
4. 확인: `/memo 오늘 상가 배수 구배 문제 해결` → 초안과 `[승인/수정/보류/거절]` 버튼이 오면 성공
   - 명령어 없이 "이번 달 순이익 얼마야?"를 보내서 자연어 조회도 확인합니다
   - "스마트스토어 붕어빵 흰색 3개 금요일까지"를 보내면 주문 확인 카드가 와야 합니다. [✅ 실행]을 누르기 전에는 아무것도 바뀌지 않아요
   - 자연어 입력은 메시지마다 AI를 한 번 호출하고, 현황 데이터를 같이 보내기 때문에 비용이 듭니다. `/ai`로 사용액을 확인하세요
   - `/ai`로 이번 달 사용액을 확인할 수 있습니다

---

## 5단계. n8n (주문 메일, 문의 메일 자동 수집)

1. `http://<서버 IP>:5678` 접속 → 관리자 계정 생성
2. 워크플로우 → Import from File로 `n8n/workflows/`의 파일 3개를 가져옵니다
3. **01-error-alert:** 그대로 활성화합니다. 그리고 각 워크플로우의 Settings → Error Workflow에서 이 워크플로우를 지정합니다
4. **메일 자격 증명 (Gmail 기준)**
   - Google 계정에서 2단계 인증을 켜고 **앱 비밀번호**를 발급합니다
   - n8n에서 IMAP Credential을 만듭니다: `imap.gmail.com`, 포트 993, SSL
   - 주문·문의 워크플로우의 IMAP 노드에 이 자격 증명을 연결합니다
5. **02-order-email (가장 중요):** '주문 파싱' 노드를 엽니다
   - `PRODUCT_MAP`에 **판매 페이지 상품명 → SKU**를 적습니다
   - 실제 주문 알림 메일 1통으로 Test step을 실행합니다
   - 주문번호, 수량 정규식이 안 맞으면 수정합니다. 스마트스토어, 쿠팡, 아이디어스 메일 형식은 실제 메일을 봐야 맞출 수 있습니다
   - 파싱에 실패하면 텔레그램으로 "수동 등록 필요" 알림이 오니, 처음에는 그 알림을 보며 정규식을 다듬으세요
6. **03-inquiry-email:** 홈페이지 문의 폼이 관리자 메일로 발송되도록 설정한 뒤, 실제 메일에 맞춰 `FIELD` 정규식을 조정합니다
7. 활성화(Active)
8. **네이버 톡톡:** 공개 HTTPS 웹훅이 필요해서 지금 구조(외부 노출 없음)로는 자동 수집이 어렵습니다. 처음에는 `/lead new`로 수동 등록하고, 필요해지면 Tailscale Funnel로 n8n 웹훅 하나만 공개하는 방식을 검토하세요

---

## 6단계. 내 실제 데이터 넣기

`scripts/seed-example.sh`는 예시 값입니다. **실제 단가, 필라멘트 사용량(g), 출력 시간, 판매가로 고친 뒤** 실행하세요.

- **필라멘트 사용량, 출력 시간:** Bambu Studio 슬라이싱 결과값을 그대로 넣으면 됩니다
- **단가:** 스풀 가격 ÷ 무게(g). 예: 1kg 22,000원이면 22
- **`safetyStock`:** 이 값보다 가용 재고가 적으면 아침 보고에 ⚠️가 붙습니다
- **수수료율:** `application.yml`의 `platform-fee-rates`에 대략치가 들어 있습니다. **실제 계약 수수료로 바꾸세요**
- **공부 과목:** 시험일과 접수 마감일을 넣으면 캘린더에도 등록됩니다

상품을 하나씩 추가할 때는 `http://<서버 IP>:8080/swagger-ui.html`이 편합니다 (Authorize에 `MJOS_API_KEY` 입력).

---

## 7단계. NAS와 백업

1. NAS 공유 폴더를 서버에 마운트합니다 (CIFS 예시)
   ```bash
   sudo apt install cifs-utils
   ```
   `/etc/fstab`에 아래 줄을 추가합니다.
   ```
   //NAS_IP/공유이름 /mnt/nas cifs credentials=/root/.nascred,uid=1000,gid=1000,_netdev,nofail 0 0
   ```
2. 설계서의 폴더 구조를 만듭니다
   ```bash
   mkdir -p /mnt/nas/{3D_BUSINESS,INTERIOR/VIDEOS,MOLD_MOLT,YOUTUBE,STUDY,BACKUPS/POSTGRES_DUMPS}
   ```
3. 매일 백업을 크론에 등록합니다 (`crontab -e`)
   ```
   0 3 * * * cd /opt/mj-os && ./scripts/backup.sh >> /var/log/mjos-backup.log 2>&1
   ```
4. **복구 리허설 (한 달에 한 번):**
   ```bash
   ./scripts/restore-test.sh
   ```
   행 수가 나오면 백업이 제대로 되고 있는 것입니다
5. NAS 백업 폴더를 외부 클라우드에도 한 번 더 동기화합니다 (NAS 자체 기능 사용)

---

## 웹 대시보드 (휴대폰·맥북)

`http://<서버 Tailscale IP>:8080/board` → 처음 한 번 `MJOS_API_KEY` 입력 (그 브라우저에만 저장).
휴대폰은 Tailscale 앱을 켠 상태에서 열고, 홈 화면에 추가해두면 앱처럼 쓸 수 있어요.

## 8단계. 서비스 감시

`http://<서버 IP>:3001`의 Uptime Kuma에서 계정을 만들고 아래 모니터를 추가합니다.
- HTTP: `http://server:8080/actuator/health`
- n8n: `http://n8n:5678`
- HA: `http://home-assistant:8123`

알림 채널은 Telegram을 선택하고 같은 봇 토큰과 chat_id를 넣으면 됩니다.

---

## 영상 전처리 (데스크톱에서)

```bash
brew install ffmpeg jq
```
```bash
pip install openai-whisper
```
텔레그램에서 `/content new MOLDMOLT REEL 붕어빵 클리커 타임랩스`로 등록하고 번호를 확인한 뒤 실행합니다.
```bash
MJOS_URL=http://<서버IP>:8080 MJOS_API_KEY=... ./scripts/preprocess-video.sh 원본.mp4 <번호>
```
→ 제목 후보, 설명, 해시태그, 편집 구간을 돌려줍니다

---

## 아직 검증하지 못한 것

이 맥에서 테스트 12개(재고 예약→차감, 중복 주문 차단, 승인 중복 실행 방지, 복습 상한, 텔레그램 명령 15종, 아침 보고 생성)는 통과했습니다.
아래는 실제 계정이나 기기가 있어야 해서 **실제로 돌려보지 못한 부분**입니다. 연동할 때 문제가 생기면 로그와 함께 알려주세요.

| 항목 | 확인 방법 |
|---|---|
| `docker compose` 전체 실행 (이 맥에 Docker가 없음) | 0단계 |
| 실제 텔레그램 봇 송수신 | 0단계 5번 |
| ha-bambulab 센서 이름과 상태값 (`running` / `finish` / `failed` 등) | 2단계 4번. 다르면 `HomeAssistantPrinterGateway.map()` 수정 |
| Google Calendar 생성, 삭제 | 3단계 6번 |
| Claude 호출 (거절 시 서버 측 자동 폴백 옵션 포함) | 4단계 4번. 오류가 나면 `AiClient`의 `fallbacks` 두 줄을 지우면 됩니다 |
| n8n 워크플로우 JSON 가져오기, 메일 파싱 정규식 | 5단계. 정규식은 실제 메일 형식에 맞춰 수정해야 합니다 |

문제가 생기면 먼저 아래 명령으로 로그를 확인하세요.
```bash
docker compose logs --tail=100 server
```
감사 로그는 아래 명령으로 볼 수 있습니다.
```bash
docker compose exec postgres psql -U mjos mjos -c "select * from audit_error_logs order by id desc limit 20"
```
