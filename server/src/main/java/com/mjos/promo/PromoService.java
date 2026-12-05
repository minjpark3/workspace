package com.mjos.promo;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.Json;
import com.mjos.interior.SiteClient;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 인테리어 팁 홍보물 (docs/features/03-interior.md B).
 * 주제 → 핵심 내용(AI) → 사실 확인 승인 → 형태별 초안(AI) → 다듬기 → 올림.
 * AI 는 지금 "구독 복사" 방식: 요청문을 주고, 붙여넣은 답을 받는다. 로컬 AI·API 를 붙이면 같은 answer() 로 들어온다.
 */
@Service
public class PromoService {

    public static final List<String> FORMATS = List.of("card", "reel", "blog", "column");
    private static final Pattern COLUMN_URL = Pattern.compile("/column/(\\d+)$");
    private static final Duration PROJECTS_CACHE = Duration.ofSeconds(60);

    public record Idea(long id, String title, String why, String space, OffsetDateTime createdAt) {}

    public record Output(JsonNode content, OffsetDateTime postedAt, String url, OffsetDateTime updatedAt) {}

    public record Post(long id, String title, String source, Long projectId, String memo, List<Point> points,
                       OffsetDateTime approvedAt, OffsetDateTime createdAt, Map<String, Output> outputs) {
        /** TOPIC(내용 정리 전) / CHECK(사실 확인 중) / MAKING(형태별 만들기) / POSTED(하나 이상 올림) */
        @JsonProperty
        public String stage() {
            if (outputs.values().stream().anyMatch(o -> o.postedAt() != null)) return "POSTED";
            if (approvedAt != null) return "MAKING";
            return points.isEmpty() ? "TOPIC" : "CHECK";
        }

        @JsonProperty
        public int postedCount() {
            return (int) outputs.values().stream().filter(o -> o.postedAt() != null).count();
        }

        OffsetDateTime lastPostedAt() {
            return outputs.values().stream().map(Output::postedAt).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
        }
    }

    public record NewPost(String title, String source, Long projectId, String memo, Long ideaId) {}

    /** 홍보물 화면 전체. projects 는 홈페이지 포트폴리오 (꺼져 있으면 빈 목록 + siteError) */
    public record State(List<Post> posts, List<Idea> ideas, List<SiteClient.Project> projects, String siteError,
                        boolean weekDone, String aiMode) {}

    private final JdbcClient jdbc;
    private final Json json;
    private final AnswerParser parser;
    private final PromptBuilder prompts;
    private final SiteClient site;
    private final MjosProperties props;
    private volatile List<SiteClient.Project> projectsCache;
    private volatile Instant projectsAt = Instant.EPOCH;

    public PromoService(JdbcClient jdbc, Json json, AnswerParser parser, PromptBuilder prompts, SiteClient site, MjosProperties props) {
        this.jdbc = jdbc;
        this.json = json;
        this.parser = parser;
        this.prompts = prompts;
        this.site = site;
        this.props = props;
    }

    // ------------------------------------------------------------ 조회
    public State state() {
        List<SiteClient.Project> projects = List.of();
        String err = null;
        try {
            projects = projects();
        } catch (SiteClient.SiteDown e) {
            err = e.getMessage();
        }
        List<Post> posts = posts();
        return new State(posts, ideas(), projects, err, weekDone(posts), "copy");
    }

    public List<Post> posts() {
        List<Post> base = jdbc.sql("select * from promo_posts order by id desc limit 40").query(this::post).list();
        if (base.isEmpty()) return base;
        Map<Long, Map<String, Output>> outs = new HashMap<>();
        jdbc.sql("select * from promo_outputs").query(rs -> {
            outs.computeIfAbsent(rs.getLong("post_id"), k -> new LinkedHashMap<>()).put(rs.getString("format"), output(rs));
        });
        return base.stream().map(p -> withOutputs(p, outs.getOrDefault(p.id(), Map.of()))).toList();
    }

    public Post get(long id) {
        Post p = jdbc.sql("select * from promo_posts where id = ?").param(id).query(this::post).optional()
                .orElseThrow(() -> new BusinessException("없는 홍보물이에요"));
        Map<String, Output> outs = new LinkedHashMap<>();
        jdbc.sql("select * from promo_outputs where post_id = ?").param(id)
                .query(rs -> { outs.put(rs.getString("format"), output(rs)); });
        return withOutputs(p, outs);
    }

    public List<Idea> ideas() {
        return jdbc.sql("select * from promo_ideas order by id desc limit 30")
                .query((rs, n) -> new Idea(rs.getLong("id"), rs.getString("title"), rs.getString("why"), rs.getString("space"),
                        rs.getObject("created_at", OffsetDateTime.class))).list();
    }

    public List<SiteClient.Project> projects() {
        if (projectsCache != null && Instant.now().isBefore(projectsAt.plus(PROJECTS_CACHE))) return projectsCache;
        List<SiteClient.Project> p = site.projects();
        projectsCache = p;
        projectsAt = Instant.now();
        return p;
    }

    /** 이번 주(월~일, 서울)에 하나라도 올렸는지 — 주 1회 목표 */
    public boolean weekDone(List<Post> posts) {
        OffsetDateTime monday = LocalDate.now(props.zoneId()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(props.zoneId()).toOffsetDateTime();
        return posts.stream().map(Post::lastPostedAt).anyMatch(t -> t != null && !t.isBefore(monday));
    }

    // ------------------------------------------------------------ 주제
    public String topicsPrompt() {
        List<String> recent = new ArrayList<>(jdbc.sql("select title from promo_posts order by id desc limit 15").query(String.class).list());
        return prompts.topics(recent);
    }

    @Transactional
    public List<Idea> topicsAnswer(String text) {
        for (AnswerParser.Idea i : parser.topics(text)) {
            jdbc.sql("insert into promo_ideas(title, why, space) values (?, ?, ?)").params(i.title(), i.why(), i.space()).update();
        }
        return ideas();
    }

    public void dropIdea(long id) {
        jdbc.sql("delete from promo_ideas where id = ?").param(id).update();
    }

    @Transactional
    public Post create(NewPost n) {
        String title = n.title() == null ? "" : n.title().strip();
        String source = n.projectId() != null ? "PROJECT" : n.ideaId() != null ? "AI" : "MINE";
        if (title.isBlank()) throw new BusinessException("주제를 적어주세요");
        if (title.length() > 120) throw new BusinessException("주제가 너무 길어요 (120자까지)");
        long id = jdbc.sql("insert into promo_posts(title, source, project_id, memo) values (?, ?, ?, ?) returning id")
                .params(title, source, n.projectId(), blankToNull(n.memo())).query(Long.class).single();
        if (n.ideaId() != null) dropIdea(n.ideaId());
        return get(id);
    }

    public Post update(long id, NewPost n) {
        Post p = get(id);
        String title = n.title() == null || n.title().isBlank() ? p.title() : n.title().strip();
        if (title.length() > 120) throw new BusinessException("주제가 너무 길어요 (120자까지)");
        jdbc.sql("update promo_posts set title = ?, memo = ? where id = ?").params(title, blankToNull(n.memo()), id).update();
        return get(id);
    }

    public void delete(long id) {
        Post p = get(id);
        if (p.outputs().containsKey("column") && p.outputs().get("column").postedAt() != null)
            throw new BusinessException("홈페이지에 게시된 칼럼이 있어요. 칼럼 게시를 먼저 취소해 주세요");
        jdbc.sql("delete from promo_posts where id = ?").param(id).update();
    }

    // ------------------------------------------------------------ AI 요청문 · 답
    public String prompt(long id, String kind) {
        Post p = get(id);
        PromptBuilder.Context c = context(p);
        return switch (kind) {
            case "points" -> prompts.points(c);
            case "card", "reel", "blog", "column" -> {
                requireApproved(p);
                yield switch (kind) {
                    case "card" -> prompts.card(c);
                    case "reel" -> prompts.reel(c);
                    case "blog" -> prompts.blog(c);
                    default -> prompts.column(c);
                };
            }
            default -> throw new BusinessException("모르는 요청: " + kind);
        };
    }

    /** 붙여넣은(또는 AI가 바로 준) 답을 저장 */
    @Transactional
    public Post answer(long id, String kind, String text) {
        Post p = get(id);
        if (kind.equals("points")) {
            // 내용을 다시 받으면 승인도 다시 (틀린 정보 방지)
            jdbc.sql("update promo_posts set points = ?, approved_at = null where id = ?").params(json.write(parser.points(text)), id).update();
            return get(id);
        }
        requireFormat(kind);
        requireApproved(p);
        Output old = p.outputs().get(kind);
        if (old != null && old.postedAt() != null) throw new BusinessException("이미 올린 형태예요. '올림 취소' 후 다시 만들어 주세요");
        ObjectNode content = parser.output(kind, text);
        keepPhotos(kind, old, content);
        saveOutput(id, kind, content);
        return get(id);
    }

    // ------------------------------------------------------------ 사실 확인 · 승인
    public Post setPoints(long id, List<Point> points) {
        get(id);
        if (points == null || points.isEmpty()) throw new BusinessException("핵심 내용이 비어 있어요");
        List<Point> clean = points.stream().filter(x -> x.title() != null && !x.title().isBlank()).toList();
        jdbc.sql("update promo_posts set points = ?, approved_at = null where id = ?").params(json.write(clean), id).update();
        return get(id);
    }

    public Post approve(long id) {
        Post p = get(id);
        if (p.points().isEmpty()) throw new BusinessException("핵심 내용을 먼저 넣어주세요");
        if (p.points().stream().anyMatch(x -> x.needsCheck() && !x.ok()))
            throw new BusinessException("'확인 필요' 항목을 모두 확인해야 승인할 수 있어요");
        jdbc.sql("update promo_posts set approved_at = now() where id = ?").param(id).update();
        return get(id);
    }

    // ------------------------------------------------------------ 다듬기 · 올림
    /** 화면에서 고친 내용 (글 수정, 사진 고르기). 같은 검사를 다시 통과해야 저장된다 */
    public Post editOutput(long id, String format, JsonNode content) {
        requireFormat(format);
        Post p = get(id);
        requireApproved(p);
        Output old = p.outputs().get(format);
        if (old == null) throw new BusinessException("아직 만들지 않은 형태예요");
        if (old.postedAt() != null && format.equals("column")) throw new BusinessException("게시된 칼럼은 게시 취소 후 고칠 수 있어요");
        saveOutput(id, format, parser.output(format, content));
        return get(id);
    }

    public Post posted(long id, String format, String url) {
        requireFormat(format);
        if (format.equals("column")) throw new BusinessException("칼럼은 [홈페이지에 게시]로 올려요");
        Output o = get(id).outputs().get(format);
        if (o == null) throw new BusinessException("아직 만들지 않은 형태예요");
        String u = url == null || url.isBlank() ? null : url.strip();
        if (u != null && !u.matches("https?://\\S{3,500}")) throw new BusinessException("링크는 https:// 로 시작하는 주소로 넣어주세요");
        jdbc.sql("update promo_outputs set posted_at = now(), url = ? where post_id = ? and format = ?").params(u, id, format).update();
        return get(id);
    }

    @Transactional
    public Post unposted(long id, String format) {
        requireFormat(format);
        Output o = get(id).outputs().get(format);
        if (o == null || o.postedAt() == null) throw new BusinessException("올린 기록이 없어요");
        if (format.equals("column") && o.url() != null) {
            Matcher m = COLUMN_URL.matcher(o.url());
            if (m.find()) siteCall(() -> { site.deleteColumn(Long.parseLong(m.group(1))); return null; });
        }
        jdbc.sql("update promo_outputs set posted_at = null, url = null where post_id = ? and format = ?").params(id, format).update();
        return get(id);
    }

    /** 홈페이지 칼럼 게시판에 바로 올린다 (자동 업로드) */
    public Post publishColumn(long id) {
        Post p = get(id);
        Output o = p.outputs().get("column");
        if (o == null) throw new BusinessException("칼럼을 먼저 만들어 주세요");
        if (o.postedAt() != null) throw new BusinessException("이미 게시했어요");
        JsonNode c = o.content();
        SiteClient.Column col = siteCall(() -> site.postColumn(AnswerParser.str(c, "title"), AnswerParser.str(c, "summary"),
                AnswerParser.str(c, "body"), p.projectId()));
        jdbc.sql("update promo_outputs set posted_at = now(), url = ? where post_id = ? and format = 'column'")
                .params(site.baseUrl() + col.url(), id).update();
        return get(id);
    }

    /** 카드뉴스·쇼츠의 그림 설명(imagePrompt)을 모은 이미지 생성 요청문 */
    public String imagesPrompt(long id, String format) {
        Output o = get(id).outputs().get(format);
        if (o == null) throw new BusinessException("아직 만들지 않은 형태예요");
        String p = prompts.images(format, o.content());
        if (p == null) throw new BusinessException("그림이 필요한 장이 없어요 (모두 글자 디자인)");
        return p;
    }

    public SiteClient.Image photo(String path) {
        return siteCall(() -> site.photo(path));
    }

    // ------------------------------------------------------------ 내부
    private PromptBuilder.Context context(Post p) {
        String pname = null, pmeta = null;
        if (p.projectId() != null) {
            try {
                Optional<SiteClient.Project> pr = projects().stream().filter(x -> x.id() == p.projectId()).findFirst();
                if (pr.isPresent()) {
                    pname = pr.get().name();
                    pmeta = pr.get().meta();
                }
            } catch (SiteClient.SiteDown ignored) {
                pname = "포트폴리오 #" + p.projectId();
            }
        }
        Output blog = p.outputs().get("blog");
        return new PromptBuilder.Context(p.title(), p.source(), p.memo(), pname, pmeta, p.points(), blog == null ? null : blogText(blog.content()));
    }

    /** 블로그 JSON → 사람이 읽는 글 (칼럼 요청문·전체 복사에 쓰임) */
    static String blogText(JsonNode b) {
        StringBuilder s = new StringBuilder(AnswerParser.str(b, "title")).append("\n\n");
        if (!AnswerParser.str(b, "intro").isBlank()) s.append(AnswerParser.str(b, "intro")).append("\n\n");
        for (JsonNode sec : b.path("sections")) {
            if (!AnswerParser.str(sec, "heading").isBlank()) s.append(AnswerParser.str(sec, "heading")).append('\n');
            s.append(AnswerParser.str(sec, "body")).append("\n\n");
        }
        if (!AnswerParser.str(b, "outro").isBlank()) s.append(AnswerParser.str(b, "outro"));
        return s.toString().strip();
    }

    /** AI 답을 다시 받아도 이미 고른 사진(표지·장면)은 유지 */
    private static void keepPhotos(String kind, Output old, ObjectNode content) {
        if (old == null) return;
        if (kind.equals("card")) {
            if (!AnswerParser.str(old.content().path("cover"), "photo").isBlank())
                ((ObjectNode) content.path("cover")).put("photo", AnswerParser.str(old.content().path("cover"), "photo"))
                        .put("ai", old.content().path("cover").path("ai").asBoolean(false));
            JsonNode os = old.content().path("slides"), ns = content.path("slides");
            for (int i = 0; i < ns.size() && i < os.size(); i++) {
                String ph = AnswerParser.str(os.get(i), "photo");
                if (!ph.isBlank() && AnswerParser.str(ns.get(i), "photo").isBlank())
                    ((ObjectNode) ns.get(i)).put("photo", ph).put("ai", os.get(i).path("ai").asBoolean(false));
            }
        }
        if (kind.equals("reel")) {
            JsonNode oldScenes = old.content().path("scenes");
            JsonNode scenes = content.path("scenes");
            for (int i = 0; i < scenes.size() && i < oldScenes.size(); i++) {
                String ph = AnswerParser.str(oldScenes.get(i), "photo");
                if (!ph.isBlank() && AnswerParser.str(scenes.get(i), "photo").isBlank())
                    ((ObjectNode) scenes.get(i)).put("photo", ph).put("ai", oldScenes.get(i).path("ai").asBoolean(false));
            }
        }
    }

    private void saveOutput(long id, String format, ObjectNode content) {
        jdbc.sql("""
                insert into promo_outputs(post_id, format, content) values (?, ?, ?)
                on conflict (post_id, format) do update set content = excluded.content, updated_at = now()""")
                .params(id, format, json.write(content)).update();
    }

    private static void requireApproved(Post p) {
        if (p.approvedAt() == null) throw new BusinessException("핵심 내용을 사실 확인하고 승인한 뒤에 만들 수 있어요");
    }

    private static void requireFormat(String f) {
        if (!FORMATS.contains(f)) throw new BusinessException("모르는 형태: " + f);
    }

    private static <T> T siteCall(java.util.function.Supplier<T> s) {
        try {
            return s.get();
        } catch (SiteClient.SiteDown e) {
            throw new BusinessException(e.getMessage());
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private Post post(ResultSet rs, int n) throws SQLException {
        String pts = rs.getString("points");
        List<Point> points = pts == null ? List.of() : json.mapper().convertValue(json.read(pts), new TypeReference<List<Point>>() {});
        long pid = rs.getLong("project_id");
        return new Post(rs.getLong("id"), rs.getString("title"), rs.getString("source"), rs.wasNull() ? null : pid,
                rs.getString("memo"), points, rs.getObject("approved_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class), Map.of());
    }

    private Output output(ResultSet rs) throws SQLException {
        return new Output(json.read(rs.getString("content")), rs.getObject("posted_at", OffsetDateTime.class), rs.getString("url"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private static Post withOutputs(Post p, Map<String, Output> outs) {
        Map<String, Output> ordered = new LinkedHashMap<>();
        FORMATS.forEach(f -> { if (outs.containsKey(f)) ordered.put(f, outs.get(f)); });
        return new Post(p.id(), p.title(), p.source(), p.projectId(), p.memo(), p.points(), p.approvedAt(), p.createdAt(), ordered);
    }
}
