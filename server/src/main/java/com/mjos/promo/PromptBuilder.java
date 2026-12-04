package com.mjos.promo;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * AI 요청문(프롬프트). 구독 복사 방식·로컬 AI·API 어디에 넣어도 같은 결과 모양(JSON)이 나오게 한다.
 * 콘텐츠는 "누구나 보는 인테리어 꿀팁"(집 + 상가·사무실). 회사(DESIGN MONSTER)는 채널 이름과 마지막 한 줄로만 드러난다.
 */
@Component
public class PromptBuilder {

    static final String BRIEF = """
            당신은 인테리어 꿀팁 채널의 에디터입니다. 채널은 DESIGN MONSTER(서울·경기 인테리어 회사)가 운영합니다.
            - 독자: 누구나 — 자취방·신혼집·구축 아파트를 꾸미거나 고치려는 사람, 가게·사무실을 준비하는 사장님
            - 목적: 저장하고 친구에게 보내고 싶은 실용적인 인테리어 꿀팁. 회사 홍보는 마지막 장·장면에 한 줄만.
            - 말투: 믿을 수 있는 전문가가 쉽게 알려주는 존댓말. 짧은 문장, 전문 용어는 쉬운 말로 풀어서. 이모지와 느낌표는 쓰지 않습니다.
            - 금지: 과장("무조건", "100%", "완벽"), 근거 없는 수치·가격, 특정 제품·브랜드 광고, 다른 업체 비방,
              위험한 셀프 시공 권유(전기·가스·구조·방수·소방은 전문가 확인을 권하는 쪽으로)
            - 법규·안전·수치는 일반적인 안내로만 쓰고, 확인이 필요하다는 취지를 지킵니다.
            """;

    static final String JSON_ONLY = "\n답은 아래 JSON 형식 그대로, ```json 코드블록 하나로만 주세요. 앞뒤 설명은 쓰지 마세요.\n";

    static final String IMAGE_RULE = "- imagePrompt: 그림이 있으면 훨씬 잘 전달되는 곳에만, AI 이미지 생성기에 넣을 영어 문장 "
            + "(사실적인 인테리어 사진 스타일, 사람 얼굴·글자·로고 없이, 무엇이 보이는지 구체적으로). 글자만으로 충분하면 빈 문자열 \"\"\n";

    record Context(String title, String source, String memo, String projectName, String projectMeta,
                   List<Point> points, String blogText) {}

    public String topics(List<String> recentTitles) {
        String recent = recentTitles.isEmpty() ? "(아직 없음)" : recentTitles.stream().map(t -> "- " + t).collect(Collectors.joining("\n"));
        return BRIEF + """

                [할 일]
                쇼츠·릴스·카드뉴스로 만들 인테리어 꿀팁 주제 8개를 제안해 주세요.
                - 집 꿀팁 5개 + 가게·사무실 꿀팁 3개
                - 예: 좁은 공간 넓어 보이게, 조명·색온도, 수납, 색·마감재 고르기, 리모델링 순서와 비용 아끼는 법,
                  셀프로 해도 되는 것과 맡겨야 하는 것, 이사·계약 전 확인할 것, 자주 하는 실수, 가게 창업 인테리어
                - 제목은 25자 이내. 첫 화면에서 멈추게 (숫자, "~하면 안 되는 이유", "~전에 꼭" 같은 형태)
                - space 는 "집" 또는 "가게·사무실"
                - 최근에 다룬 주제와 겹치지 않게:
                """ + recent + JSON_ONLY + """
                {"topics":[{"title":"좁은 방 넓어 보이는 조명 3가지","why":"천장등 하나만 쓰는 집이 많아서","space":"집"}]}
                """;
    }

    public String points(Context c) {
        return BRIEF + "\n[할 일]\n주제의 핵심 내용(요점) 3~5개를 정리해 주세요. 이 요점이 승인되면 카드뉴스·쇼츠·블로그·칼럼이 모두 이걸로 만들어집니다.\n"
                + "- 요점마다 제목(15자 이내)과 설명(두 문장 이내, 바로 따라 할 수 있게)\n"
                + "- 법규·안전·수치·비용이 들어간 요점은 needsCheck 를 true 로, checkWhat 에 무엇을 확인해야 하는지 적어 주세요\n"
                + topicBlock(c) + JSON_ONLY + """
                {"points":[{"title":"간접조명 더하기","detail":"천장등 하나 대신 벽·바닥 쪽 은은한 조명을 더하면 공간이 깊어 보입니다.","needsCheck":false,"checkWhat":""}]}
                """;
    }

    public String card(Context c) {
        return BRIEF + "\n[할 일]\n승인된 요점으로 인스타그램 카드뉴스 문구를 써 주세요. 정해진 템플릿에 자동으로 들어갑니다 (글자 중심 디자인, 그림은 선택).\n"
                + "- cover: 첫 장. title 은 스크롤을 멈추게 하는 문구(줄바꿈 \\n 한 번, 줄당 10자 안팎), sub 는 20자 이내\n"
                + "- slides: 요점마다 한 장 (3~6장). title 15자 이내, body 70자 이내 두 문장\n"
                + "- end: 마지막 장. title 은 저장·공유를 부르는 한 문장(줄바꿈 \\n 가능), contact 는 \"서울·경기 인테리어 DESIGN MONSTER\\n상담은 프로필 링크\" 같은 두 줄\n"
                + "- caption: 인스타 본문 3~5문장 (첫 문장이 미리보기에 보입니다), 마지막에 저장 권유 한 줄\n"
                + "- hashtags: 8~12개 (인테리어꿀팁·주제 관련·집꾸미기 등, #디자인몬스터 포함)\n"
                + "- 각 장의 imagePrompt: 비율 4:5. 표지는 되도록 넣어 주세요\n" + IMAGE_RULE
                + topicBlock(c) + pointsBlock(c) + JSON_ONLY + """
                {"cover":{"title":"좁은 방이\\n넓어 보이는 조명","sub":"오늘 바로 바꿀 수 있는 3가지","imagePrompt":"cozy small bedroom at dusk with warm indirect wall lighting, realistic interior photo, no people, no text"},
                 "slides":[{"title":"간접조명 더하기","body":"천장등 하나 대신 벽·바닥 쪽 은은한 조명을 더하면 공간이 깊어 보입니다.","imagePrompt":""}],
                 "end":{"title":"저장해 두고\\n조명 바꿀 때 꺼내 보세요","contact":"서울·경기 인테리어 DESIGN MONSTER\\n상담은 프로필 링크"},
                 "caption":"...","hashtags":["#인테리어꿀팁","#디자인몬스터"]}
                """;
    }

    public String reel(Context c) {
        return BRIEF + "\n[할 일]\n승인된 요점으로 15~25초 쇼츠·릴스 장면 대본을 써 주세요. 영상은 글자 애니메이션 + (있으면) 그림·직접 찍은 영상으로 자동으로 만들어집니다 (음성 없음).\n"
                + "- hook: 첫 2~3초 화면 문구. 줄바꿈 \\n 한 번, 줄당 12자 안팎. 끝까지 보게 만드는 질문·경고형\n"
                + "- scenes: 4~7개. text 는 자막(22자 이내), keyword 는 화면에 크게 보일 핵심 단어(6자 이내), sec 는 2~4초,\n"
                + "  visual 은 휴대폰으로 직접 찍는다면 어떤 장면이 좋을지 (예: \"스탠드를 켜는 손\")\n"
                + "- end: 마지막 장면 문구 (저장·팔로우 권유 한 문장)\n"
                + "- caption: 본문 2~3문장, hashtags: 6~10개 (#디자인몬스터 포함)\n"
                + "- 각 장면의 imagePrompt: 비율 9:16\n" + IMAGE_RULE
                + topicBlock(c) + pointsBlock(c) + JSON_ONLY + """
                {"hook":"천장등만 켜고 계세요?\\n방이 좁아 보이는 이유","scenes":[{"text":"벽 쪽에 간접조명을 하나 더하세요","keyword":"간접조명","sec":3,"visual":"벽 아래 스탠드를 켜는 장면","imagePrompt":""}],
                 "end":"저장해 두고 조명 바꿀 때 보세요","caption":"...","hashtags":["#인테리어꿀팁","#디자인몬스터"]}
                """;
    }

    public String blog(Context c) {
        return BRIEF + "\n[할 일]\n승인된 요점으로 네이버 블로그 글을 써 주세요.\n"
                + "- title: 사람들이 검색할 말(예: 원룸 인테리어, 조명 추천, 상가 인테리어)을 자연스럽게 넣은 제목 (40자 이내)\n"
                + "- intro: 도입 2~3문장 (독자의 상황 공감 → 이 글에서 알 수 있는 것)\n"
                + "- sections: 요점마다 하나. heading(소제목), body(3~5문장, 따라 하기 쉬운 예시 포함), photo(이 자리에 넣으면 좋은 사진 설명)\n"
                + "- outro: 정리 + 마지막 한 줄 안내(서울·경기 인테리어 상담은 DESIGN MONSTER) 2~3문장\n"
                + "- tags: 네이버 태그 8~10개 (# 없이)\n"
                + topicBlock(c) + pointsBlock(c) + JSON_ONLY + """
                {"title":"...","intro":"...","sections":[{"heading":"...","body":"...","photo":"..."}],"outro":"...","tags":["인테리어꿀팁"]}
                """;
    }

    public String column(Context c) {
        String src = c.blogText() == null ? pointsBlock(c) : "\n[다듬을 블로그 글]\n" + c.blogText() + "\n";
        return BRIEF + "\n[할 일]\n회사 홈페이지의 \"칼럼\"에 올릴 글을 써 주세요. 블로그보다 짧고 단정한, 전문가가 쓴 글의 느낌으로.\n"
                + "- title: 60자 이내 (내용이 드러나게)\n"
                + "- summary: 목록에 보일 요약 한두 문장 (120자 이내)\n"
                + "- body: 4~7문단. 문단 사이는 빈 줄(\\n\\n). 소제목·목록 기호·마크다운 없이 문장으로. 마지막 문단에 상담 안내 한 문장\n"
                + topicBlock(c) + src + JSON_ONLY + """
                {"title":"...","summary":"...","body":"첫 문단...\\n\\n둘째 문단..."}
                """;
    }

    /**
     * 카드뉴스·쇼츠의 imagePrompt 를 모아 이미지 생성 AI(Gemini 등)에 한 번에 넣을 요청문.
     * 받은 그림을 순서대로 올리면 같은 순서의 자리에 들어간다.
     */
    public String images(String format, JsonNode content) {
        List<String> slots = imageSlots(format, content).stream().map(s -> s[1]).toList();
        if (slots.isEmpty()) return null;
        String ratio = format.equals("card") ? "4:5 세로" : "9:16 세로";
        StringBuilder b = new StringBuilder("인테리어 꿀팁 콘텐츠에 넣을 그림 ").append(slots.size()).append("장을 순서대로 하나씩 만들어 주세요.\n")
                .append("- 공통: 사실적인 인테리어 사진 스타일, 비율 ").append(ratio).append(", 자연스러운 빛\n")
                .append("- 그림 안에 글자·로고·워터마크·사람 얼굴은 넣지 마세요\n")
                .append("- 실제 시공 사진이 아니라 설명을 돕는 예시 그림입니다\n\n");
        for (int i = 0; i < slots.size(); i++) b.append(i + 1).append(") ").append(slots.get(i)).append('\n');
        return b.toString();
    }

    /** [자리 이름, 이미지 설명] — 자리 이름: cover, s0, s1 … (카드) / 0, 1 … (쇼츠 장면) */
    static List<String[]> imageSlots(String format, JsonNode c) {
        List<String[]> out = new ArrayList<>();
        if (format.equals("card")) {
            add(out, "cover", c.path("cover"));
            for (int i = 0; i < c.path("slides").size(); i++) add(out, "s" + i, c.path("slides").get(i));
        } else if (format.equals("reel")) {
            for (int i = 0; i < c.path("scenes").size(); i++) add(out, String.valueOf(i), c.path("scenes").get(i));
        }
        return out;
    }

    private static void add(List<String[]> out, String slot, JsonNode n) {
        String p = AnswerParser.str(n, "imagePrompt");
        if (!p.isBlank()) out.add(new String[]{slot, p});
    }

    private String topicBlock(Context c) {
        StringBuilder b = new StringBuilder("\n[주제]\n").append(c.title()).append('\n');
        if (c.memo() != null && !c.memo().isBlank()) b.append("- 메모: ").append(c.memo()).append('\n');
        if (c.projectName() != null) {
            b.append("- 참고로 우리 회사가 시공한 현장: ").append(c.projectName());
            if (c.projectMeta() != null && !c.projectMeta().isBlank()) b.append(" (").append(c.projectMeta()).append(')');
            b.append(" — 꿀팁의 예시로 한 번만 가볍게 언급해도 좋습니다 (고객사 상호는 쓰지 않습니다)\n");
        }
        return b.toString();
    }

    private String pointsBlock(Context c) {
        if (c.points() == null || c.points().isEmpty()) return "";
        return "\n[승인된 요점 — 이 내용 밖의 사실·수치는 새로 만들지 마세요]\n" + c.points().stream()
                .map(p -> "- " + p.title() + ": " + p.detail()).collect(Collectors.joining("\n")) + "\n";
    }
}
