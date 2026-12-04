package com.mjos.content;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 영상 제목·설명·해시태그·쇼츠 후보 구간 요청문. 어느 AI 에 넣어도 같은 JSON 모양으로 답하게 한다.
 * 자막(SRT)은 "[04:51] 문장" 줄로 줄여서 넣는다 (토큰 절약, 시각은 쇼츠 구간 고르기에 필요).
 */
@Component
public class ContentPrompt {

    static final int SUB_MAX = 24_000;
    private static final Pattern SRT_TIME = Pattern.compile("(\\d{1,2}):(\\d{2}):(\\d{2})[,.]\\d+\\s*-->");
    private static final Pattern VTT_TIME = Pattern.compile("^(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.\\d+\\s*-->");

    public String build(VideoService.Video v, VideoService.Settings s) {
        String ch = v.channel().equals("MOLD_MOLT") ? "MOLD MOLT" : "유튜브 개인 채널";
        String about = s.about().getOrDefault(v.channel(), "");
        String footer = s.footer().getOrDefault(v.channel(), "");
        List<String> where = new ArrayList<>();
        for (VideoService.Output o : v.outputs())
            if (o.enabled()) where.add(switch (o.kind()) {
                case "LONG" -> "유튜브 긴 영상";
                case "SHORTS" -> "유튜브 쇼츠";
                default -> "인스타 릴스";
            });
        String subs = compact(v.subtitles());
        StringBuilder b = new StringBuilder();
        b.append("당신은 유튜브·인스타 영상 기획 편집자입니다.\n")
                .append("- 채널: ").append(ch).append(about.isBlank() ? "" : " — " + about).append('\n')
                .append("- 말투: 채널 주인이 직접 쓴 것처럼 자연스러운 존댓말. 과장·낚시(\"충격\", \"역대급\", \"무조건\")와 이모지 남발은 하지 않습니다.\n")
                .append("- 영상에 없는 내용(가격·효과·사실)을 지어내지 않습니다. 모르면 쓰지 않습니다.\n\n")
                .append("[영상]\n- 가제: ").append(v.title()).append('\n');
        if (v.memo() != null) b.append("- 메모: ").append(v.memo()).append('\n');
        b.append("- 올릴 곳: ").append(where.isEmpty() ? "유튜브 쇼츠" : String.join(", ", where)).append('\n');
        if (!footer.isBlank()) b.append("- 설명 끝에 항상 붙이는 문구(그대로 붙여 주세요):\n").append(footer).append('\n');
        if (subs.isBlank()) b.append("- 자막: 없음 (메모만 보고 써 주세요. clips 는 빈 배열)\n");
        else b.append("- 자막 ([분:초] 문장):\n").append(subs).append('\n');
        b.append("""

                [할 일]
                1. long: 유튜브 긴 영상 제목 후보 5개(40자 이내, 검색될 단어 앞쪽), 설명(첫 두 줄 요약 → 본문 → 자막이 있으면 00:00 형식 챕터), 태그 3개
                2. short: 쇼츠 제목 후보 5개(25자 이내, 첫 1초에 멈추게), 짧은 설명 2~3줄, 해시태그 3개
                3. instagram: 릴스 캡션(첫 줄이 후킹, 3~6줄), 해시태그 10~15개 (큰 태그와 작은 태그 섞어서)
                4. pinned: 유튜브 고정 댓글 한 개 (질문으로 끝나게)
                5. clips: 자막이 있으면 쇼츠로 잘라 쓸 구간 3개. 15~55초, 시작이 바로 흥미로운 곳, 앞뒤 맥락 없이도 이해되는 곳.
                   start·end 는 "분:초", why 는 고른 이유 한 줄, hook 은 첫 1초에 크게 띄울 문구(12자 이내)
                - 쓰지 않는 곳도 칸은 채워 주세요 (나중에 켤 수 있어요)
                답은 아래 JSON 형식 그대로, ```json 코드블록 하나로만 주세요. 앞뒤 설명은 쓰지 마세요.
                {"long":{"titles":["…"],"description":"…","tags":["…"]},
                 "short":{"titles":["…"],"description":"…","tags":["…"]},
                 "instagram":{"caption":"…","tags":["…"]},
                 "pinned":"…",
                 "clips":[{"start":"04:51","end":"05:33","why":"…","hook":"…"}]}
                """);
        return b.toString();
    }

    /** SRT/VTT → "[mm:ss] 문장" 한 줄씩. 시각이 없는 글이면 그대로. 너무 길면 자른다 */
    static String compact(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String[] lines = raw.replace("\r", "").split("\n");
        StringBuilder out = new StringBuilder();
        boolean timed = false;
        String stamp = null;
        StringBuilder text = new StringBuilder();
        for (String l : lines) {
            String t = l.strip();
            Matcher m = SRT_TIME.matcher(t), w = VTT_TIME.matcher(t);
            Integer sec = null;   // (삼항식으로 쓰면 null 이 int 로 풀려 NPE)
            if (m.find()) sec = Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Integer.parseInt(m.group(3));
            else if (w.find()) sec = (w.group(1) == null ? 0 : Integer.parseInt(w.group(1))) * 3600 + Integer.parseInt(w.group(2)) * 60 + Integer.parseInt(w.group(3));
            if (sec != null) {
                timed = true;
                flush(out, stamp, text);
                stamp = sec / 3600 > 0 ? "%d:%02d:%02d".formatted(sec / 3600, sec / 60 % 60, sec % 60) : "%02d:%02d".formatted(sec / 60, sec % 60);
                continue;
            }
            if (t.isEmpty() || t.matches("\\d+") || t.equals("WEBVTT")) continue;
            if (text.length() > 0) text.append(' ');
            text.append(t.replaceAll("<[^>]+>", ""));
        }
        flush(out, stamp, text);
        String s = timed ? out.toString().strip() : raw.strip();
        return s.length() > SUB_MAX ? s.substring(0, SUB_MAX) + "\n…(뒤는 길어서 생략)" : s;
    }

    private static void flush(StringBuilder out, String stamp, StringBuilder text) {
        if (stamp != null && text.length() > 0) out.append('[').append(stamp).append("] ").append(text).append('\n');
        text.setLength(0);
    }
}
