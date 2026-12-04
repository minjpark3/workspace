-- 기능 8 로그인: 로그인한 기기. 쿠키 값은 저장하지 않고 SHA-256 해시만 저장한다
create table auth_sessions (
    id           bigserial primary key,
    token_hash   text not null unique,
    device       text not null default '',
    ip           text not null default '',
    created_at   timestamptz not null default now(),
    last_seen_at timestamptz not null default now(),
    expires_at   timestamptz not null
);
