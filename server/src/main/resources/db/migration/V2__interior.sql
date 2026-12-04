-- 기능 3 인테리어: 문의 원본은 회사 홈페이지 DB. MJ OS 는 "확인 일정"만 문의 번호로 저장한다 (고객 정보는 저장하지 않음)
create table interior_checks (
    quote_id   bigint primary key,           -- 홈페이지 quote_request.id
    check_at   timestamptz not null,
    updated_at timestamptz not null default now()
);
