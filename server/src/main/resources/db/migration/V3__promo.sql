-- 기능 3-B 인테리어 팁 홍보물. 팁 하나(post) → 핵심 내용 승인 → 카드뉴스·릴스·블로그·칼럼(output)
create table promo_ideas (               -- AI가 제안한 주제 후보 (고르면 post 가 된다)
    id         bigserial primary key,
    title      text not null,
    why        text,
    space      text,
    created_at timestamptz not null default now()
);

create table promo_posts (
    id          bigserial primary key,
    title       text not null,
    source      text not null default 'AI',   -- AI(제안 주제) / PROJECT(포트폴리오 현장) / MINE(직접)
    project_id  bigint,                        -- 홈페이지 포트폴리오 id
    memo        text,                          -- 현장에서 말하고 싶은 것
    points      text,                          -- 핵심 내용 JSON [{title, detail, needsCheck, checkWhat, ok}]
    approved_at timestamptz,                   -- 사실 확인 승인 (이전엔 형태별 초안을 만들 수 없다)
    created_at  timestamptz not null default now()
);

create table promo_outputs (
    post_id    bigint not null references promo_posts(id) on delete cascade,
    format     text not null,                  -- card / reel / blog / column
    content    text not null,                  -- 형식별 JSON (화면에서 고친 내용 포함)
    posted_at  timestamptz,
    url        text,
    updated_at timestamptz not null default now(),
    primary key (post_id, format)
);
