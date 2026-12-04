package com.mjos.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.core.BusinessException;
import com.mjos.promo.AnswerParser;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 영상 AI 답(붙여넣은 글)을 읽는다. JSON 찾기는 홍보물과 같은 AnswerParser.extract.
 * {"long":{titles,description,tags}, "short":{…}, "instagram":{caption,tags}, "pinned":"…", "clips":[{start,end,why,hook}]}
 */
@Component
public class ContentAnswer {

    public record Form(List<String> titles, String description, List<String> tags) {}

    public record Insta(String caption, List<String> tags) {}

    /** 쇼츠 후보 구간. start·end 는 초 */
    public record Clip(int start, int end, String why, String hook) {}

    public record Result(Form longForm, Form shortForm, Insta instagram, String pinned, List<Clip> clips) {}

    private static final Pattern TIME = Pattern.compile("^(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})(?:[.,]\\d+)?$");

    private final AnswerParser parser;

    public ContentAnswer(AnswerParser parser) {
        this.parser = parser;
    }

    public Result parse(String text) {
        JsonNode n = parser.extract(text);
        Form lf = form(n.path("long"), 100);
        Form sf = form(n.path("short"), 100);
        JsonNode ig = n.path("instagram");
        Insta insta = new Insta(cut(str(ig, "caption"), 2200), tagList(ig.path("tags"), 30));
        if (lf.titles().isEmpty() && sf.titles().isEmpty() && insta.caption().isBlank())
            throw new BusinessException("AI 답에 제목·설명이 없어요. 요청문을 다시 복사해서 물어봐 주세요");
        List<Clip> clips = new ArrayList<>();
        for (JsonNode c : n.path("clips")) {
            Integer a = seconds(c.path("start")), b = seconds(c.path("end"));
            if (a == null || b == null || b <= a) continue;   // 시각이 이상한 후보는 버린다
            clips.add(new Clip(a, b, cut(str(c, "why"), 200), cut(str(c, "hook"), 60)));
            if (clips.size() == 5) break;
        }
        return new Result(lf, sf, insta, cut(str(n, "pinned"), 500), clips);
    }

    private static Form form(JsonNode f, int titleMax) {
        List<String> titles = new ArrayList<>();
        for (JsonNode t : f.path("titles")) {
            String s = t.asText("").strip();
            if (!s.isBlank()) titles.add(cut(s, titleMax));
            if (titles.size() == 7) break;
        }
        return new Form(titles, cut(str(f, "description"), 5000), tagList(f.path("tags"), 15));
    }

    private static List<String> tagList(JsonNode arr, int max) {
        List<String> out = new ArrayList<>();
        for (JsonNode t : arr) {
            String s = t.asText("").strip().replaceFirst("^#+", "").replaceAll("\\s+", "");
            if (!s.isBlank() && !out.contains(s)) out.add(s);
            if (out.size() == max) break;
        }
        return out;
    }

    /** "04:51" · "1:04:51" · "04:51,200"(SRT) · 숫자(초) → 초 */
    static Integer seconds(JsonNode v) {
        if (v.isNumber()) return v.asInt() >= 0 ? v.asInt() : null;
        Matcher m = TIME.matcher(v.asText("").strip());
        if (!m.matches()) return null;
        int h = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
        int mm = Integer.parseInt(m.group(2)), ss = Integer.parseInt(m.group(3));
        if (ss >= 60) return null;
        return h * 3600 + mm * 60 + ss;
    }

    private static String str(JsonNode n, String f) {
        return n.path(f).asText("").strip();
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
