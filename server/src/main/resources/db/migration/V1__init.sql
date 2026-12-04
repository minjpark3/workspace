-- =========================================================================
-- MJ OS v2 스키마
--   공통: 감사 로그, 중복 방지, 설정값
--   3D:   필라멘트·부자재·상품(재료 목록), 재고 변동 기록, 주문·품목·품목 색상, 출력 작업
-- 홈의 "할 일·오늘 일정"은 저장하지 않고 각 기능이 현재 상태에서 계산한다.
-- =========================================================================

-- ---------------------------------------------------------------- 공통
create table audit_logs (
    id         bigserial primary key,
    source     varchar(100) not null,
    level      varchar(10)  not null,         -- INFO / WARN / ERROR / SECURITY
    message    text         not null,
    detail     text,
    created_at timestamptz  not null default now()
);

create table inbound_events (                 -- 같은 요청이 두 번 와도 한 번만 처리 (멱등성)
    idempotency_key varchar(200) primary key,
    source          varchar(100) not null,
    result_ref      varchar(100),
    received_at     timestamptz  not null default now()
);

create table kv_store (
    key        varchar(100) primary key,
    value      text,
    updated_at timestamptz not null default now()
);

-- ---------------------------------------------------------------- 3D: 재료와 상품
create table filaments (
    id          bigserial primary key,
    material    varchar(20)  not null,        -- PLA / PETG / TPU / ABS / 기타
    color_name  varchar(50)  not null,
    hex         char(7)      not null default '#cccccc',
    spool_g     int          not null default 1000,
    min_spools  int          not null default 1,   -- 새 스풀이 이보다 적으면 부족
    hidden      boolean      not null default false,
    created_at  timestamptz  not null default now()
);
create unique index ux_filament_name on filaments (material, color_name) where not hidden;

create table parts (
    id         bigserial primary key,
    name       varchar(100) not null,
    min_qty    int          not null default 0,
    hidden     boolean      not null default false,
    created_at timestamptz  not null default now()
);
create unique index ux_part_name on parts (name) where not hidden;

create table products (
    id         bigserial primary key,
    name       varchar(100)  not null,
    price      int           not null check (price >= 0),
    grams_est  int           not null default 0,   -- 1개당 예상 필라멘트 g (출력 때 실제 값으로 고침)
    hidden     boolean       not null default false,
    created_at timestamptz   not null default now()
);
create unique index ux_product_name on products (name) where not hidden;

create table product_parts (                  -- 상품 1개당 들어가는 부자재
    product_id bigint not null references products(id),
    part_id    bigint not null references parts(id),
    qty        int    not null check (qty > 0),
    primary key (product_id, part_id)
);

-- ---------------------------------------------------------------- 3D: 재고 변동 기록
-- 재고 숫자는 직접 고치지 않는다. 모든 증감을 기록하고 합계로 계산한다.
--   필라멘트 총량(g) = Σ(스풀 단위 기록 × spool_g) + Σ(g 단위 기록)
--   되돌린 기록(undone_at)은 합계에서 빠진다. 기록 자체는 지우지 않는다.
create table stock_moves (
    id          bigserial primary key,
    item_type   varchar(10)  not null check (item_type in ('FILAMENT','PART')),
    item_id     bigint       not null,
    unit        varchar(10)  not null check (unit in ('spool','g','ea')),
    delta       int          not null check (delta <> 0),
    reason      varchar(100) not null,
    auto        boolean      not null default false,  -- 출력·취소로 자동 생긴 기록 (되돌리기 불가)
    ref_type    varchar(20),                           -- PRINT_JOB / ORDER
    ref_id      bigint,
    undone_at   timestamptz,
    undo_reason varchar(100),
    created_at  timestamptz  not null default now()
);
create index ix_moves_item on stock_moves (item_type, item_id);

-- ---------------------------------------------------------------- 3D: 주문
create table orders (
    id            bigserial primary key,
    channel       varchar(20)  not null check (channel in ('dm','friend','smartstore','idus')),
    customer      varchar(100) not null,
    due_date      date,
    paid_at       timestamptz,                 -- null 이면 입금 대기
    ship_carrier  varchar(30),
    ship_no       varchar(50),
    shipped_at    timestamptz,
    cancelled_at  timestamptz,
    cancel_reason varchar(100),
    created_at    timestamptz  not null default now()
);
create index ix_orders_open on orders (created_at desc) where shipped_at is null and cancelled_at is null;

create table order_items (
    id         bigserial primary key,
    order_id   bigint       not null references orders(id),
    product_id bigint       not null references products(id),
    qty        int          not null check (qty > 0),
    unit_price int          not null,          -- 주문 시점 가격 (나중에 상품 가격이 바뀌어도 그대로)
    engraving  varchar(100),
    status     varchar(10)  not null default 'WAIT' check (status in ('WAIT','PRINTING','DONE'))
);
create index ix_items_order on order_items (order_id);

create table order_item_colors (               -- 품목 하나에 색 1~16개
    item_id     bigint not null references order_items(id),
    filament_id bigint not null references filaments(id),
    ord         int    not null,
    primary key (item_id, filament_id)
);

-- ---------------------------------------------------------------- 3D: 출력 작업
create table print_jobs (
    id          bigserial primary key,
    printer     varchar(10)  not null check (printer in ('P1S','X2D','A1')),
    status      varchar(10)  not null default 'RUNNING' check (status in ('RUNNING','DONE','FAILED','CANCELLED')),
    fail_reason varchar(100),
    fail_pct    int,
    started_at  timestamptz  not null default now(),
    ended_at    timestamptz
);
create unique index ux_printer_busy on print_jobs (printer) where status = 'RUNNING';   -- 프린터 하나에 진행 중 작업 하나

create table print_job_items (
    job_id  bigint not null references print_jobs(id),
    item_id bigint not null references order_items(id),
    primary key (job_id, item_id)
);

create table print_job_usage (                 -- 색별 사용량 (Bambu Studio 값)
    job_id      bigint not null references print_jobs(id),
    filament_id bigint not null references filaments(id),
    grams       int    not null check (grams >= 0),
    primary key (job_id, filament_id)
);
