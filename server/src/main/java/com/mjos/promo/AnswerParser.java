package com.mjos.promo;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.core.BusinessException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 답(붙여넣은 글 전체)에서 JSON 을 찾아 형식별로 검사·정리한다.
 * Claude·Gemini 가 코드블록 앞뒤에 설명을 붙이거나 끝 쉼표를 남겨도 읽는다. 빠진 칸은 안내 문구로 알려준다.
 */
@Component
public class AnswerParser {

    private static final ObjectMapper LENIENT = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA, JsonReadFeature.ALLOW_JAVA_COMMENTS,
                    JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS, JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .build();
    private static final Pattern FENCE = Pattern.compile("```(?:json|JSON)?\\s*\\n(.*?)```", Pattern.DOTALL);
    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    public record Idea(String title, String why, String space) {}

    /** 붙여넣은 글 → JSON (코드블록 우선, 없으면 첫 { 부터 마지막 } 까지) */
    public JsonNode extract(String text) {
        if (text == null || text.isBlank()) throw new BusinessException("AI 답을 붙여넣어 주세요");
        List<String> candidates = new ArrayList<>();
        Matcher m = FENCE.matcher(text);
        while (m.find()) candidates.add(m.group(1));
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        if (a >= 0 && b > a) candidates.add(text.substring(a, b + 1));
        for (String c : candidates) {
            try {
                JsonNode n = LENIENT.readTree(c.replace('“', '"').replace('”', '"'));
                if (n != null && n.isObject()) return n;
            } catch (IOException ignored) {
            }
        }
        throw new BusinessException("AI 답에서 정해진 형식(JSON)을 찾지 못했어요. 답변 전체를 복사해서 붙여넣어 주세요");
    }

    public List<Idea> topics(String text) {
        JsonNode arr = need(extract(text), "topics", "주제 목록");
        List<Idea> out = new ArrayList<>();
        for (JsonNode t : arr) {
            String title = str(t, "title");
            if (title.isBlank()) continue;
            out.add(new Idea(cut(title, 80), cut(str(t, "why"), 200), cut(str(t, "space"), 30)));
        }
        if (out.isEmpty()) throw new BusinessException("주제가 하나도 없어요");
        return out;
    }

    public List<Point> points(String text) {
        JsonNode arr = need(extract(text), "points", "핵심 내용");
        List<Point> out = new ArrayList<>();
        for (JsonNode p : arr) {
            String title = str(p, "title");
            if (title.isBlank()) continue;
            out.add(new Point(cut(title, 60), cut(str(p, "detail"), 400), p.path("needsCheck").asBoolean(false),
                    cut(str(p, "checkWhat"), 200), false));
        }
        if (out.size() < 2) throw new BusinessException("핵심 내용이 너무 적어요 (2개 이상)");
        return out;
    }

    /** 형식별 내용 검사 → 화면·이미지·영상이 쓰는 정리된 JSON */
    public ObjectNode output(String format, JsonNode n) {
        return switch (format) {
            case "card" -> card(n);
            case "reel" -> reel(n);
            case "blog" -> blog(n);
            case "column" -> column(n);
            default -> throw new BusinessException("모르는 형태: " + format);
        };
    }

    public ObjectNode output(String format, String text) {
        return output(format, extract(text));
    }

    // ------------------------------------------------------------ 형식별
    /** 그림 자리에 AI 로 만든 그림이 들어갔는지 — 사진이 있을 때만 true (카드·영상에 "AI 예시 이미지" 표시) */
    private static boolean ai(JsonNode n) {
        return n.path("ai").asBoolean(false) && !str(n, "photo").isBlank();
    }

    private ObjectNode card(JsonNode n) {
        ObjectNode o = F.objectNode();
        JsonNode cover = n.path("cover"), end = n.path("end");
        o.putObject("cover").put("title", req(cover, "title", "표지 제목(cover.title)")).put("sub", str(cover, "sub"))
                .put("photo", str(cover, "photo")).put("imagePrompt", str(cover, "imagePrompt")).put("ai", ai(cover));
        ArrayNode slides = o.putArray("slides");
        for (JsonNode s : need(n, "slides", "카드 장(slides)")) {
            if (str(s, "title").isBlank() && str(s, "body").isBlank()) continue;
            slides.addObject().put("title", str(s, "title")).put("body", str(s, "body"))
                    .put("photo", str(s, "photo")).put("imagePrompt", str(s, "imagePrompt")).put("ai", ai(s));
        }
        if (slides.size() < 2) throw new BusinessException("카드 내용 장(slides)이 2장 이상 있어야 해요");
        if (slides.size() > 8) throw new BusinessException("카드 내용 장은 8장까지예요 (인스타 최대 10장)");
        o.putObject("end").put("title", req(end, "title", "마지막 장 문구(end.title)")).put("contact", str(end, "contact"));
        o.put("caption", str(n, "caption"));
        o.set("hashtags", tags(n.path("hashtags"), true));
        return o;
    }

    private ObjectNode reel(JsonNode n) {
        ObjectNode o = F.objectNode();
        o.put("hook", req(n, "hook", "첫 장면 문구(hook)"));
        ArrayNode scenes = o.putArray("scenes");
        for (JsonNode s : need(n, "scenes", "장면(scenes)")) {
            String t = str(s, "text");
            if (t.isBlank()) continue;
            double sec = s.path("sec").asDouble(3);
            String visual = str(s, "visual").isBlank() ? str(s, "photoHint") : str(s, "visual");
            scenes.addObject().put("text", t).put("keyword", str(s, "keyword")).put("sec", Math.max(1.5, Math.min(6, sec)))
                    .put("visual", visual).put("imagePrompt", str(s, "imagePrompt")).put("photo", str(s, "photo")).put("ai", ai(s));
        }
        if (scenes.size() < 2) throw new BusinessException("장면(scenes)이 2개 이상 있어야 해요");
        if (scenes.size() > 10) throw new BusinessException("장면은 10개까지예요");
        o.put("end", str(n, "end"));
        o.put("caption", str(n, "caption"));
        o.set("hashtags", tags(n.path("hashtags"), true));
        return o;
    }

    private ObjectNode blog(JsonNode n) {
        ObjectNode o = F.objectNode();
        o.put("title", req(n, "title", "제목(title)"));
        o.put("intro", str(n, "intro"));
        ArrayNode sections = o.putArray("sections");
        for (JsonNode s : need(n, "sections", "본문 소제목(sections)")) {
            if (str(s, "body").isBlank()) continue;
            sections.addObject().put("heading", str(s, "heading")).put("body", str(s, "body")).put("photo", str(s, "photo"));
        }
        if (sections.isEmpty()) throw new BusinessException("본문(sections)이 비어 있어요");
        o.put("outro", str(n, "outro"));
        o.set("tags", tags(n.path("tags"), false));
        return o;
    }

    private ObjectNode column(JsonNode n) {
        ObjectNode o = F.objectNode();
        String title = req(n, "title", "제목(title)"), body = req(n, "body", "본문(body)");
        if (title.length() > 150) throw new BusinessException("칼럼 제목이 너무 길어요 (150자까지)");
        o.put("title", title);
        o.put("summary", cut(str(n, "summary"), 300));
        o.put("body", body);
        return o;
    }

    // ------------------------------------------------------------ 도우미
    private static JsonNode need(JsonNode n, String field, String label) {
        JsonNode a = n.path(field);
        if (!a.isArray() || a.isEmpty()) throw new BusinessException(label + "이(가) 없어요. 요청문을 다시 복사해 AI에게 물어봐 주세요");
        return a;
    }

    private static String req(JsonNode n, String field, String label) {
        String v = str(n, field);
        if (v.isBlank()) throw new BusinessException(label + "이(가) 비어 있어요");
        return v;
    }

    static String str(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? "" : v.asText("").strip();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** ["#a","b"] 또는 "#a #b" → 정리된 배열 (hash=true 면 # 붙임) */
    private static ArrayNode tags(JsonNode n, boolean hash) {
        List<String> raw = new ArrayList<>();
        if (n.isArray()) n.forEach(x -> raw.add(x.asText("")));
        else if (n.isTextual()) raw.addAll(List.of(n.asText().split("[\\s,]+")));
        ArrayNode out = F.arrayNode();
        raw.stream().map(t -> t.strip().replaceAll("^#+", "")).filter(t -> !t.isBlank()).distinct().limit(30)
                .forEach(t -> out.add(hash ? "#" + t : t));
        return out;
    }
}
