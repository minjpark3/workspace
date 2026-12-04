-- 기능 7 캘린더: 직접 넣은 일정만 저장 (기능에서 오는 출고 마감·문의 확인 등은 매번 계산)
-- 구글 캘린더 Event 와 같은 모양: 종일이면 start_date~end_date(다음 날, 포함 안 함), 아니면 start_at~end_at
create table calendar_events (
    id         uuid primary key,                 -- 하이픈 뺀 32자 = 구글 일정 id 로 그대로 사용 가능
    area       text not null default 'PERSONAL',
    title      text not null,
    memo       text not null default '',
    all_day    boolean not null,
    start_date date,
    end_date   date,
    start_at   timestamptz,
    end_at     timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,                      -- 지운 일정도 남겨서 나중에 구글 쪽에서도 지울 수 있게
    check ((all_day and start_date is not null and end_date > start_date)
        or (not all_day and start_at is not null and end_at >= start_at))
);
create index calendar_events_date on calendar_events (start_date, end_date);
create index calendar_events_at on calendar_events (start_at, end_at);
