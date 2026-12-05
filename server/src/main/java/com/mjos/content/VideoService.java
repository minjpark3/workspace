package com.mjos.content;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.Json;
import com.mjos.core.KeyValueStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * 콘텐츠 영상 (docs/features/04-content.md).
 * 아이디어 → 촬영 → 편집 → 올림(나가는 곳별) → 7일 뒤 성과. AI 는 홍보물처럼 "요청문 복사 → 답 붙여넣기".
 */
@Service
public class VideoService {

    public static final List<String> CHANNELS = List.of("MOLD_MOLT", "YOUTUBE");
    public static final List<String> KINDS = List.of("LONG", "SHORTS", "REELS");
    public static final List<String> STAGES = List.of("IDEA", "SHOOT", "EDIT");
    static final int STATS_AFTER_DAYS = 7;

    public record Output(String kind, boolean enabled, String title, String description, String tags,
                         OffsetDateTime postedAt, String url, Integer views, Integer likes, Integer comments,
                         OffsetDateTime statsAt) {
        boolean posted() {
            return postedAt != null;
        }

        /** 올린 지 7일 지났고 아직 성과를 안 적음 */
        boolean statsDue(OffsetDateTime now) {
            return postedAt != null && statsAt == null && !postedAt.plusDays(STATS_AFTER_DAYS).isAfter(now);
        }
    }

    public record Video(long id, String channel, String title, String memo, String savedStage, LocalDate shootDate,
                        LocalDate targetDate, String subtitles, JsonNode ai, OffsetDateTime createdAt,
                        List<Output> outputs) {
        /** IDEA / SHOOT / EDIT / POSTED (나가는 곳 중 하나라도 올림) */
        @JsonProperty
        public String stage() {
            return outputs.stream().anyMatch(o -> o.enabled() && o.posted()) ? "POSTED" : savedStage;
        }

        @JsonProperty
        public OffsetDateTime lastPostedAt() {
            return outputs.stream().filter(Output::enabled).map(Output::postedAt).filter(Objects::nonNull)
                    .max(Comparator.naturalOrder()).orElse(null);
        }

        Output out(String kind) {
            return outputs.stream().filter(o -> o.kind().equals(kind)).findFirst().orElseThrow();
        }
    }

    public record Input(String channel, String title, String memo, LocalDate shootDate, LocalDate targetDate) {}

    public record OutputEdit(Boolean enabled, String title, String description, String tags) {}

    public record Stats(Integer views, Integer likes, Integer comments) {}

    /** 채널 설정: 주 목표, 채널 설명(AI 요청문 말투), 설명 끝 고정 문구 */
    public record Settings(int perWeek, Map<String, String> about, Map<String, String> footer) {}

    public record State(List<Video> videos, Settings settings, int weekPosted) {}

    private final JdbcClient jdbc;
    private final Json json;
    private final KeyValueStore kv;
    private final MjosProperties props;

    public VideoService(JdbcClient jdbc, Json json, KeyValueStore kv, MjosProperties props) {
        this.jdbc = jdbc;
        this.json = json;
        this.kv = kv;
        this.props = props;
    }

    // ------------------------------------------------------------ 조회
    public State state() {
        List<Video> v = videos();
        return new State(v, settings(), weekPosted(v));
    }

    public List<Video> videos() {
        Map<Long, List<Output>> outs = new HashMap<>();
        jdbc.sql("select * from video_outputs").query(rs -> {
            outs.computeIfAbsent(rs.getLong("video_id"), k -> new ArrayList<>()).add(output(rs));
        });
        return jdbc.sql("select * from videos order by id desc limit 200")
                .query((rs, n) -> video(rs, outs.getOrDefault(rs.getLong("id"), List.of()))).list();
    }

    public Video get(long id) {
        List<Output> outs = jdbc.sql("select * from video_outputs where video_id = ?").param(id).query((rs, n) -> output(rs)).list();
        return jdbc.sql("select * from videos where id = ?").param(id).query((rs, n) -> video(rs, outs)).optional()
                .orElseThrow(() -> new BusinessException("없는 영상이에요"));
    }

    /** 이번 주(월~일, 서울)에 올린 영상 수 */
    public int weekPosted(List<Video> videos) {
        OffsetDateTime monday = LocalDate.now(props.zoneId()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(props.zoneId()).toOffsetDateTime();
        return (int) videos.stream().map(Video::lastPostedAt).filter(t -> t != null && !t.isBefore(monday)).count();
    }

    // ------------------------------------------------------------ 만들기 · 고치기
    @Transactional
    public Video create(Input in) {
        Input c = clean(in);
        long id = jdbc.sql("insert into videos(channel, title, memo, shoot_date, target_date) values (?, ?, ?, ?, ?) returning id")
                .params(c.channel(), c.title(), c.memo(), c.shootDate(), c.targetDate()).query(Long.class).single();
        // 채널 기본: MOLD MOLT 는 짧은 영상 위주(긴 영상 끔), 유튜브는 긴 영상 + 쇼츠(릴스 끔)
        for (String k : KINDS) {
            boolean on = c.channel().equals("MOLD_MOLT") ? !k.equals("LONG") : !k.equals("REELS");
            jdbc.sql("insert into video_outputs(video_id, kind, enabled) values (?, ?, ?)").params(id, k, on).update();
        }
        return get(id);
    }

    public Video update(long id, Input in) {
        get(id);
        Input c = clean(in);
        jdbc.sql("update videos set channel = ?, title = ?, memo = ?, shoot_date = ?, target_date = ?, updated_at = now() where id = ?")
                .params(c.channel(), c.title(), c.memo(), c.shootDate(), c.targetDate(), id).update();
        return get(id);
    }

    public void delete(long id) {
        get(id);
        jdbc.sql("delete from videos where id = ?").param(id).update();
    }

    public Video stage(long id, String stage) {
        Video v = get(id);
        if (!STAGES.contains(stage)) throw new BusinessException("모르는 단계예요");
        // 하나라도 올리면 단계는 '올림'으로 계산된다 — 저장된 단계를 바꿔도 보이지 않으니 막는다
        if (v.stage().equals("POSTED")) throw new BusinessException("이미 올린 영상이에요. 단계를 바꾸려면 올림을 먼저 취소해 주세요");
        jdbc.sql("update videos set stage = ?, updated_at = now() where id = ?").params(stage, id).update();
        return get(id);
    }

    public Video editOutput(long id, String kind, OutputEdit e) {
        requireKind(kind);
        Output o = get(id).out(kind);
        boolean enabled = e.enabled() == null ? o.enabled() : e.enabled();
        if (!enabled && o.posted()) throw new BusinessException("이미 올린 곳이에요. 올림 취소 후 끌 수 있어요");
        jdbc.sql("update video_outputs set enabled = ?, title = ?, description = ?, tags = ? where video_id = ? and kind = ?")
                .params(enabled, e.title() == null ? o.title() : cut(e.title(), 150),
                        e.description() == null ? o.description() : cut(e.description(), 5000),
                        e.tags() == null ? o.tags() : tags(e.tags()), id, kind).update();
        return get(id);
    }

    public Video posted(long id, String kind, String url) {
        requireKind(kind);
        Output o = get(id).out(kind);
        if (!o.enabled()) throw new BusinessException("이 영상에서 쓰지 않는 곳이에요");
        String u = url == null || url.isBlank() ? null : url.strip();
        if (u != null && !u.matches("https?://\\S{3,500}")) throw new BusinessException("링크는 https:// 로 시작하는 주소로 넣어주세요");
        jdbc.sql("update video_outputs set posted_at = now(), url = ? where video_id = ? and kind = ?").params(u, id, kind).update();
        return get(id);
    }

    public Video unposted(long id, String kind) {
        requireKind(kind);
        get(id);
        jdbc.sql("update video_outputs set posted_at = null, url = null, views = null, likes = null, comments = null, stats_at = null where video_id = ? and kind = ?")
                .params(id, kind).update();
        return get(id);
    }

    public Video stats(long id, String kind, Stats s) {
        requireKind(kind);
        if (!get(id).out(kind).posted()) throw new BusinessException("올린 뒤에 성과를 적을 수 있어요");
        for (Integer n : new Integer[]{s.views(), s.likes(), s.comments()})
            if (n != null && n < 0) throw new BusinessException("숫자는 0 이상으로 적어주세요");
        if (s.views() == null) throw new BusinessException("조회수를 적어주세요");
        jdbc.sql("update video_outputs set views = ?, likes = ?, comments = ?, stats_at = now() where video_id = ? and kind = ?")
                .params(s.views(), s.likes(), s.comments(), id, kind).update();
        return get(id);
    }

    public Video subtitles(long id, String text) {
        get(id);
        String t = text == null || text.isBlank() ? null : text.strip();
        if (t != null && t.length() > 200_000) throw new BusinessException("자막이 너무 길어요 (20만 자까지)");
        jdbc.sql("update videos set subtitles = ?, updated_at = now() where id = ?").params(t, id).update();
        return get(id);
    }

    /** AI 답 저장 + 비어 있는 나가는 곳 글을 첫 후보로 채운다 (이미 고친 글은 그대로) */
    @Transactional
    public Video applyAi(long id, ContentAnswer.Result r) {
        Video v = get(id);
        jdbc.sql("update videos set ai = ?, updated_at = now() where id = ?").params(json.write(r), id).update();
        fill(v, "LONG", first(r.longForm().titles()), r.longForm().description(), r.longForm().tags());
        fill(v, "SHORTS", first(r.shortForm().titles()), r.shortForm().description(), r.shortForm().tags());
        fill(v, "REELS", null, r.instagram().caption(), r.instagram().tags());
        return get(id);
    }

    private void fill(Video v, String kind, String title, String desc, List<String> tags) {
        Output o = v.out(kind);
        String t = blank(o.title()) ? title : o.title();
        String d = blank(o.description()) ? desc : o.description();
        String g = blank(o.tags()) ? String.join(" ", tags) : o.tags();
        jdbc.sql("update video_outputs set title = ?, description = ?, tags = ? where video_id = ? and kind = ?")
                .params(t, d, g, v.id(), kind).update();
    }

    // ------------------------------------------------------------ 설정
    public Settings settings() {
        Map<String, String> about = new LinkedHashMap<>(), footer = new LinkedHashMap<>();
        for (String c : CHANNELS) {
            about.put(c, kv.get("content.about." + c).orElse(""));
            footer.put(c, kv.get("content.footer." + c).orElse(""));
        }
        int per = kv.get("content.perWeek").map(Integer::parseInt).orElse(2);
        return new Settings(per, about, footer);
    }

    public Settings saveSettings(Settings s) {
        if (s.perWeek() < 0 || s.perWeek() > 14) throw new BusinessException("주 목표는 0~14개로 정해주세요");
        kv.put("content.perWeek", String.valueOf(s.perWeek()));
        for (String c : CHANNELS) {
            if (s.about() != null && s.about().get(c) != null) kv.put("content.about." + c, cut(s.about().get(c), 500));
            if (s.footer() != null && s.footer().get(c) != null) kv.put("content.footer." + c, cut(s.footer().get(c), 1000));
        }
        return settings();
    }

    // ------------------------------------------------------------ 도움
    private Input clean(Input in) {
        String title = in.title() == null ? "" : in.title().strip();
        if (title.isBlank()) throw new BusinessException("영상 제목(가제)을 적어주세요");
        if (title.length() > 120) throw new BusinessException("제목이 너무 길어요 (120자까지)");
        String ch = in.channel() == null ? "" : in.channel();
        if (!CHANNELS.contains(ch)) throw new BusinessException("채널을 골라주세요");
        if (in.shootDate() != null && in.targetDate() != null && in.targetDate().isBefore(in.shootDate()))
            throw new BusinessException("올릴 날이 촬영일보다 빨라요");
        return new Input(ch, title, blank(in.memo()) ? null : cut(in.memo().strip(), 2000), in.shootDate(), in.targetDate());
    }

    private static void requireKind(String k) {
        if (!KINDS.contains(k)) throw new BusinessException("모르는 곳이에요: " + k);
    }

    /** "#a, b  #c" → "a b c" */
    static String tags(String s) {
        return Arrays.stream(s.split("[\\s,]+")).map(t -> t.replaceFirst("^#+", "")).filter(t -> !t.isBlank())
                .distinct().limit(30).reduce((a, b) -> a + " " + b).orElse("");
    }

    private static String first(List<String> l) {
        return l.isEmpty() ? null : l.get(0);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    private Output output(ResultSet rs) throws SQLException {
        return new Output(rs.getString("kind"), rs.getBoolean("enabled"), rs.getString("title"), rs.getString("description"),
                rs.getString("tags"), rs.getObject("posted_at", OffsetDateTime.class), rs.getString("url"),
                (Integer) rs.getObject("views"), (Integer) rs.getObject("likes"), (Integer) rs.getObject("comments"),
                rs.getObject("stats_at", OffsetDateTime.class));
    }

    private Video video(ResultSet rs, List<Output> outs) throws SQLException {
        List<Output> sorted = new ArrayList<>(outs);
        sorted.sort(Comparator.comparingInt(o -> KINDS.indexOf(o.kind())));
        String ai = rs.getString("ai");
        return new Video(rs.getLong("id"), rs.getString("channel"), rs.getString("title"), rs.getString("memo"),
                rs.getString("stage"), rs.getObject("shoot_date", LocalDate.class), rs.getObject("target_date", LocalDate.class),
                rs.getString("subtitles"), ai == null ? null : json.read(ai), rs.getObject("created_at", OffsetDateTime.class), sorted);
    }
}
