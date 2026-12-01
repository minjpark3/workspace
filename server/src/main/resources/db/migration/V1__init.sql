-- =========================================================
-- 공통 코어
-- =========================================================
create table tasks_schedules (
    id                bigserial primary key,
    domain            varchar(20)  not null,          -- PRINTING / INTERIOR / CONTENT / STUDY / CORE
    title             varchar(300) not null,
    description       text,
    due_at            timestamptz,
    all_day           boolean      not null default false,
    calendar_event_id varchar(200),
    status            varchar(20)  not null default 'OPEN', -- OPEN / DONE / CANCELLED
    priority          int          not null default 3,
    ref_type          varchar(40),
    ref_id            bigint,
    created_at        timestamptz  not null default now(),
    updated_at        timestamptz  not null default now()
);
create index ix_tasks_status_due on tasks_schedules (status, due_at);
create unique index ux_tasks_ref on tasks_schedules (ref_type, ref_id) where ref_type is not null;

create table approval_queue (
    id                  bigserial primary key,
    domain              varchar(20) not null,
    action_type         varchar(50) not null,
    summary             text        not null,
    payload_json        jsonb       not null,
    status              varchar(20) not null default 'PENDING', -- PENDING / ON_HOLD / APPROVED / REJECTED / EXECUTED / FAILED / EXPIRED
    result_message      text,
    requested_at        timestamptz not null default now(),
    decided_at          timestamptz,
    executed_at         timestamptz,
    expires_at          timestamptz
);
create index ix_approval_status on approval_queue (status);

create table audit_error_logs (
    id              bigserial primary key,
    source          varchar(100) not null,
    level           varchar(10)  not null, -- INFO / WARN / ERROR / SECURITY
    message         text         not null,
    detail          text,
    idempotency_key varchar(200),
    created_at      timestamptz  not null default now()
);
create index ix_audit_created on audit_error_logs (created_at desc);

-- 중복 수집 방지: insert ... on conflict do nothing 으로 선점
create table inbound_events (
    idempotency_key varchar(200) primary key,
    source          varchar(100) not null,
    result_ref      varchar(100),
    received_at     timestamptz  not null default now()
);

create table ai_usage (
    id            bigserial primary key,
    purpose       varchar(50)   not null,
    model         varchar(60)   not null,
    input_tokens  bigint        not null,
    output_tokens bigint        not null,
    cost_usd      numeric(10,4) not null,
    created_at    timestamptz   not null default now()
);

create table kv_store (
    key        varchar(100) primary key,
    value      text,
    updated_at timestamptz not null default now()
);

-- =========================================================
-- 3D 프린터 사업
-- =========================================================
create table printers (
    code                varchar(20) primary key,
    name                varchar(100) not null,
    power_watts         int          not null default 150,
    status              varchar(20)  not null default 'UNKNOWN', -- IDLE / PRINTING / PAUSED / FINISHED / FAILED / OFFLINE / UNKNOWN
    progress            int          not null default 0,
    remaining_min       int          not null default 0,
    current_job         varchar(300),
    total_print_minutes bigint       not null default 0,
    last_seen_at        timestamptz,
    updated_at          timestamptz  not null default now()
);

create table print_jobs (
    id           bigserial primary key,
    printer_code varchar(20) not null references printers(code),
    job_name     varchar(300),
    started_at   timestamptz not null,
    ended_at     timestamptz,
    result       varchar(20) not null default 'RUNNING', -- RUNNING / FINISHED / FAILED
    duration_min int
);
create index ix_print_jobs_printer on print_jobs (printer_code, started_at desc);

create table maintenance_items (
    id                bigserial primary key,
    printer_code      varchar(20)  not null references printers(code),
    item              varchar(50)  not null,
    interval_hours    int          not null,
    last_done_minutes bigint       not null default 0, -- 점검 시점의 누적 출력 분
    last_done_at      timestamptz,
    unique (printer_code, item)
);

create table materials (
    id           bigserial primary key,
    code         varchar(50)   not null unique,   -- 예: PLA-BROWN, CLICKER-SW
    kind         varchar(20)   not null,          -- FILAMENT / PART / PACKAGING
    name         varchar(100)  not null,
    material     varchar(30),                     -- PLA / PETG ...
    color        varchar(30),
    unit         varchar(10)   not null,          -- g / ea
    unit_cost    numeric(12,4) not null default 0,-- 원/단위
    safety_stock numeric(12,2) not null default 0,
    active       boolean       not null default true
);

-- 재고는 이동 원장으로만 관리한다. 현재고 = sum(delta_on_hand), 예약 = sum(delta_reserved)
create table stock_movements (
    id             bigserial primary key,
    material_id    bigint        not null references materials(id),
    order_id       bigint,
    movement_type  varchar(20)   not null, -- RECEIVE / RESERVE / RELEASE / CONSUME / ADJUST
    delta_on_hand  numeric(12,2) not null default 0,
    delta_reserved numeric(12,2) not null default 0,
    note           text,
    created_at     timestamptz   not null default now()
);
create index ix_stock_material on stock_movements (material_id);
create index ix_stock_order on stock_movements (order_id);

create table products (
    id             bigserial primary key,
    sku            varchar(50)   not null unique,
    name           varchar(200)  not null,
    price          numeric(12,0) not null,
    print_minutes  int           not null,        -- 1개당 표준 출력 시간
    packaging_cost numeric(12,0) not null default 0,
    loss_factor    numeric(5,3)  not null default 1.10, -- 실패·서포트·퍼지 보정
    active         boolean       not null default true
);

create table product_bom (
    id           bigserial primary key,
    product_id   bigint        not null references products(id) on delete cascade,
    material_id  bigint        not null references materials(id),
    qty_per_unit numeric(12,3) not null,
    is_filament  boolean       not null default false,
    unique (product_id, material_id)
);

create table orders (
    id                  bigserial primary key,
    channel             varchar(30)   not null,
    external_order_id   varchar(100),
    customer_name       varchar(100),
    status              varchar(20)   not null default 'RECEIVED', -- RECEIVED / PRINTED / SHIPPED / CANCELLED
    due_date            date,
    estimated_ship_date date,
    sales_amount        numeric(12,0) not null default 0,
    shipping_cost       numeric(12,0) not null default 0,
    platform_fee        numeric(12,0) not null default 0,
    material_cost       numeric(12,0) not null default 0,
    packaging_cost      numeric(12,0) not null default 0,
    electricity_cost    numeric(12,0) not null default 0,
    print_minutes       int           not null default 0,
    memo                text,
    idempotency_key     varchar(200) unique,
    created_at          timestamptz   not null default now(),
    updated_at          timestamptz   not null default now(),
    shipped_at          timestamptz
);
create index ix_orders_status on orders (status);

create table order_items (
    id                   bigserial primary key,
    order_id             bigint        not null references orders(id) on delete cascade,
    product_id           bigint        not null references products(id),
    quantity             int           not null,
    unit_price           numeric(12,0) not null,
    option_text          varchar(200),
    filament_material_id bigint references materials(id)
);

-- =========================================================
-- 인테리어 CRM
-- =========================================================
create table inquiries (
    id               bigserial primary key,
    received_at      timestamptz  not null default now(),
    channel          varchar(30)  not null,  -- talktalk / form / email / phone
    contact_name     varchar(100),
    contact          varchar(100),
    company          varchar(100),
    business_type    varchar(50),
    region           varchar(50),
    budget           varchar(50),
    message          text,
    status           varchar(20)  not null default 'NEW', -- NEW / CONTACTED / CONSULTING / QUOTED / WON / LOST
    last_contact_at  timestamptz,
    next_followup_at timestamptz,
    notes            text,
    idempotency_key  varchar(200) unique
);

-- =========================================================
-- 콘텐츠 (인테리어 릴스 / MOLD MOLT / 유튜브 공용)
-- =========================================================
create table content_items (
    id            bigserial primary key,
    domain        varchar(20)  not null,  -- INTERIOR / MOLDMOLT / YOUTUBE
    content_type  varchar(30)  not null,  -- TIP_REEL / CASE_STUDY / REEL / LONGFORM
    title         varchar(300),
    source_memo   text,
    draft         text,
    status        varchar(20)  not null default 'IDEA', -- IDEA / FACTCHECK / APPROVED / EDITING / PUBLISHED / ON_HOLD / DROPPED
    scheduled_at  timestamptz,
    published_url varchar(500),
    nas_path      varchar(500),
    created_at    timestamptz  not null default now(),
    updated_at    timestamptz  not null default now()
);

-- =========================================================
-- 공부
-- =========================================================
create table study_subjects (
    id                    bigserial primary key,
    name                  varchar(100) not null unique,
    exam_date             date,
    registration_deadline date,
    daily_goal_min        int not null default 60,
    active                boolean not null default true
);

create table study_units (
    id         bigserial primary key,
    subject_id bigint       not null references study_subjects(id) on delete cascade,
    name       varchar(200) not null,
    sort_order int          not null default 0,
    done       boolean      not null default false,
    done_at    timestamptz
);

create table study_logs (
    id         bigserial primary key,
    subject_id bigint not null references study_subjects(id) on delete cascade,
    log_date   date   not null,
    minutes    int    not null,
    note       text
);

create table wrong_answers (
    id         bigserial primary key,
    subject_id bigint not null references study_subjects(id) on delete cascade,
    question   text   not null,
    note       text,
    created_at timestamptz not null default now()
);

create table review_items (
    id              bigserial primary key,
    wrong_answer_id bigint      not null references wrong_answers(id) on delete cascade,
    stage           int         not null default 0,
    due_date        date        not null,
    status          varchar(20) not null default 'PENDING', -- PENDING / DONE / SKIPPED
    updated_at      timestamptz not null default now()
);
create index ix_review_due on review_items (status, due_date);
