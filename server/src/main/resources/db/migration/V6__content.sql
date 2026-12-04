-- 기능 4 콘텐츠 영상 (MOLD MOLT · 유튜브). 영상 하나(videos) → 나가는 곳 3개(video_outputs: 긴 영상·쇼츠·릴스)
create table videos (
    id          bigserial primary key,
    channel     text not null,                      -- MOLD_MOLT / YOUTUBE
    title       text not null,
    memo        text,
    stage       text not null default 'IDEA',       -- IDEA(아이디어) / SHOOT(촬영할 것) / EDIT(편집 중). 하나라도 올리면 화면에선 POSTED
    shoot_date  date,
    target_date date,                               -- 올릴 날
    subtitles   text,                               -- 붙여넣은 자막 (SRT 등) — AI 요청문·쇼츠 자막에 사용
    ai          text,                               -- AI 답 JSON (제목 후보·설명·태그·쇼츠 후보 구간)
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);

create table video_outputs (
    video_id    bigint not null references videos(id) on delete cascade,
    kind        text not null,                      -- LONG / SHORTS / REELS
    enabled     boolean not null default true,      -- 이 영상에서 쓰는 곳인지
    title       text,
    description text,
    tags        text,                               -- 공백으로 구분한 해시태그 (#없이)
    posted_at   timestamptz,
    url         text,
    views       integer,
    likes       integer,
    comments    integer,
    stats_at    timestamptz,                        -- 성과 적은 시각
    primary key (video_id, kind)
);

create index videos_target on videos(target_date);
