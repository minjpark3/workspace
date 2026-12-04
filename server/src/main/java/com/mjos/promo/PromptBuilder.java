package com.mjos.promo;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * AI 요청문(프롬프트). 구독 복사 방식·로컬 AI·API 어디에 넣어도 같은 결과 모양(JSON)이 나오게 한다.
 * 회사 소개·말투·금지 표현은 항상 들어간다 (docs/features/03-interior.md).
 */
@Component
public class PromptBuilder {

    static final String BRIEF = """
            당신은 DESIGN MONSTER의 홍보 에디터입니다.
            - 회사: DESIGN MONSTER — 서울·경기 수도권의 상업공간 인테리어 회사 (오피스, 리테일·쇼룸, 요식업·F&B, 병원·클리닉)
            - 독자: 매장·사무실·병원을 열거나 옮기려는 사장님과 실무 담당자
            - 목적: 실제로 도움이 되는 인테리어 팁으로 "이 회사는 현장을 잘 안다"는 신뢰를 주는 것 (직접적인 영업 문구는 마지막에 한 번만)
            - 말투: 신뢰감 있는 전문가의 존댓말. 짧고 분명하게. 이모지와 느낌표는 쓰지 않습니다.
            - 금지: 과장("최고", "무조건", "100%", "완벽"), 근거 없는 수치·비용·기간, 다른 업체 비방, 고객사 상호 노출
            - 법규·인허가·수치(전기 용량, 소방, 배수 구배, 비용 등)는 일반적인 안내로만 쓰고, 현장·관할 기관 확인이 필요하다는 취지를 지킵니다.
            """;

    static final String JSON_ONLY = "\n답은 아래 JSON 형식 그대로, ```json 코드블록 하나로만 주세요. 앞뒤 설명은 쓰지 마세요.\n";

    record Context(String title, String source, String memo, String projectName, String projectMeta,
                   List<Point> points, String blogText) {}

    public String topics(List<String> recentTitles) {
        String recent = recentTitles.isEmpty() ? "(아직 없음)" : recentTitles.stream().map(t -> "- " + t).collect(Collectors.joining("\n"));
        return BRIEF + """

                [할 일]
                인스타 카드뉴스·릴스·블로그로 만들 인테리어 팁 주제 6개를 제안해 주세요.
                - 상업공간을 준비하는 사람이 실제로 검색하거나 궁금해할 것 (계약 전 점검, 공사비가 달라지는 지점, 동선·조명·마감재 선택, 공사 기간·민원, 업종별 주의점 등)
                - 오피스 / 리테일·쇼룸 / F&B / 병원·클리닉이 고르게 섞이게
                - 제목은 30자 이내, 숫자나 질문형으로 궁금하게
                - 최근에 다룬 주제와 겹치지 않게:
                """ + recent + JSON_ONLY + """
                {"topics":[{"title":"상가 계약 전 꼭 확인할 4가지","why":"계약 후 발견하면 공사비·기간이 늘어나는 항목","space":"공통"}]}
                """;
    }

    public String points(Context c) {
        return BRIEF + "\n[할 일]\n주제의 핵심 내용(요점) 3~5개를 정리해 주세요. 이 요점이 승인되면 카드뉴스·릴스·블로그·칼럼이 모두 이걸로 만들어집니다.\n"
                + "- 요점마다 제목(15자 이내)과 설명(두 문장 이내)\n"
                + "- 법규·인허가·수치·비용이 들어간 요점은 needsCheck 를 true 로, checkWhat 에 무엇을 확인해야 하는지 적어 주세요\n"
                + topicBlock(c) + JSON_ONLY + """
                {"points":[{"title":"전기 용량","detail":"주방기기와 냉난방을 감당할 수 있는지 계약 전력부터 확인합니다. 증설은 신청 기간과 비용이 듭니다.","needsCheck":true,"checkWhat":"증설 절차·기간은 한전 기준 확인"}]}
                """;
    }

    public String card(Context c) {
        return BRIEF + "\n[할 일]\n승인된 요점으로 인스타그램 카드뉴스 문구를 써 주세요. 이미지는 정해진 템플릿에 자동으로 들어갑니다.\n"
                + "- cover: 첫 장. title 은 스크롤을 멈추게 하는 문구(줄바꿈 \\n 한 번, 줄당 10자 안팎), sub 는 20자 이내\n"
                + "- slides: 요점마다 한 장 (3~6장). title 15자 이내, body 70자 이내 두 문장\n"
                + "- end: 마지막 장. title 은 상담으로 이어지는 한 문장(줄바꿈 \\n 가능), contact 는 \"서울·경기 상업공간 인테리어\\n상담 문의는 프로필 링크\" 같은 두 줄\n"
                + "- caption: 인스타 본문 3~5문장 (첫 문장이 미리보기에 보입니다), 마지막에 상담 안내 한 줄\n"
                + "- hashtags: 8~12개. 지역(서울·경기)·업종·공간 관련, #디자인몬스터 포함\n"
                + topicBlock(c) + pointsBlock(c) + JSON_ONLY + """
                {"cover":{"title":"상가 계약 전\\n꼭 확인할 4가지","sub":"공사비가 달라지는 체크리스트"},
                 "slides":[{"title":"전기 용량","body":"주방기기와 냉난방을 감당할 수 있는지 계약 전력부터 확인하세요."}],
                 "end":{"title":"계약 전 현장 점검,\\n함께 확인해 드립니다","contact":"서울·경기 상업공간 인테리어\\n상담 문의는 프로필 링크"},
                 "caption":"...","hashtags":["#상가인테리어","#디자인몬스터"]}
                """;
    }

    public String reel(Context c) {
        return BRIEF + "\n[할 일]\n승인된 요점으로 15~25초 인스타 릴스·유튜브 쇼츠 장면 대본을 써 주세요. 영상은 실제 시공 사진에 자막을 얹어 자동으로 만들어집니다 (음성 없음).\n"
                + "- hook: 첫 2~3초 화면 문구. 줄바꿈 \\n 한 번, 줄당 12자 안팎. 끝까지 보게 만드는 질문·경고형\n"
                + "- scenes: 4~7개. text 는 자막 한 줄(22자 이내), sec 는 2~4초, photoHint 는 어울리는 현장 사진 설명(예: \"주방 배관이 보이는 공사 중 사진\")\n"
                + "- end: 마지막 장면 문구 (상담 안내 한 문장)\n"
                + "- caption: 릴스 본문 2~3문장, hashtags: 6~10개 (#디자인몬스터 포함)\n"
                + topicBlock(c) + pointsBlock(c) + JSON_ONLY + """
                {"hook":"계약서에 도장 찍기 전,\\n이것부터 보세요","scenes":[{"text":"1. 전기 용량 — 장비를 감당할 수 있나요?","sec":3,"photoHint":"분전반 또는 주방 설비 사진"}],
                 "end":"현장 점검은 DESIGN MONSTER와 함께","caption":"...","hashtags":["#상가인테리어","#디자인몬스터"]}
                """;
    }

    public String blog(Context c) {
        return BRIEF + "\n[할 일]\n승인된 요점으로 네이버 블로그 글을 써 주세요.\n"
                + "- title: 검색될 키워드(지역·업종·공간 + 인테리어)를 자연스럽게 넣은 제목 (40자 이내)\n"
                + "- intro: 도입 2~3문장 (독자의 상황 공감 → 이 글에서 알 수 있는 것)\n"
                + "- sections: 요점마다 하나. heading(소제목), body(3~5문장, 실무 예시 포함), photo(이 자리에 넣을 현장 사진 설명)\n"
                + "- outro: 정리 + 상담 안내 2~3문장 (과장 없이)\n"
                + "- tags: 네이버 태그 8~10개 (# 없이)\n"
                + topicBlock(c) + pointsBlock(c) + JSON_ONLY + """
                {"title":"...","intro":"...","sections":[{"heading":"...","body":"...","photo":"..."}],"outro":"...","tags":["상가인테리어"]}
                """;
    }

    public String column(Context c) {
        String src = c.blogText() == null ? pointsBlock(c) : "\n[다듬을 블로그 글]\n" + c.blogText() + "\n";
        return BRIEF + "\n[할 일]\n회사 홈페이지의 \"칼럼\"에 올릴 글을 써 주세요. 블로그보다 짧고 단정한, 전문가가 쓴 글의 느낌으로.\n"
                + "- title: 60자 이내 (검색 키워드보다 내용이 드러나게)\n"
                + "- summary: 목록에 보일 요약 한두 문장 (120자 이내)\n"
                + "- body: 4~7문단. 문단 사이는 빈 줄(\\n\\n). 소제목·목록 기호·마크다운 없이 문장으로. 마지막 문단에 상담 안내 한 문장\n"
                + topicBlock(c) + src + JSON_ONLY + """
                {"title":"...","summary":"...","body":"첫 문단...\\n\\n둘째 문단..."}
                """;
    }

    private String topicBlock(Context c) {
        StringBuilder b = new StringBuilder("\n[주제]\n").append(c.title()).append('\n');
        if (c.projectName() != null) {
            b.append("\n[우리 회사 실제 시공 사례에서 나온 주제]\n- 현장: ").append(c.projectName());
            if (c.projectMeta() != null && !c.projectMeta().isBlank()) b.append(" (").append(c.projectMeta()).append(')');
            b.append('\n');
            if (c.memo() != null && !c.memo().isBlank()) b.append("- 현장에서 말하고 싶은 것: ").append(c.memo()).append('\n');
            b.append("- 이 사례를 자연스럽게 언급해 주세요 (고객사 상호는 쓰지 않습니다)\n");
        } else if (c.memo() != null && !c.memo().isBlank()) {
            b.append("- 메모: ").append(c.memo()).append('\n');
        }
        return b.toString();
    }

    private String pointsBlock(Context c) {
        if (c.points() == null || c.points().isEmpty()) return "";
        return "\n[승인된 요점 — 이 내용 밖의 사실·수치는 새로 만들지 마세요]\n" + c.points().stream()
                .map(p -> "- " + p.title() + ": " + p.detail()).collect(Collectors.joining("\n")) + "\n";
    }
}
