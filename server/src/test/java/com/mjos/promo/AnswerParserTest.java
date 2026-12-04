package com.mjos.promo;

import com.mjos.core.BusinessException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Claude·Gemini 가 실제로 주는 모양 (설명 + 코드블록, 끝 쉼표, 해시태그 문자열)을 읽는지 */
class AnswerParserTest {

    final AnswerParser p = new AnswerParser();

    @Test
    void 설명이_붙은_코드블록과_끝쉼표() {
        String text = """
                네, 요청하신 형식으로 정리했습니다.

                ```json
                {"points":[
                  {"title":"전기 용량","detail":"계약 전력 확인","needsCheck":true,"checkWhat":"한전 기준"},
                  {"title":"동선","detail":"주방과 홀 동선","needsCheck":false},
                ]}
                ```
                도움이 되었길 바랍니다!""";
        var pts = p.points(text);
        assertThat(pts).hasSize(2);
        assertThat(pts.get(0).needsCheck()).isTrue();
        assertThat(pts.get(0).ok()).isFalse();
    }

    @Test
    void 코드블록_없이_JSON만() {
        var c = p.output("card", """
                {"cover":{"title":"상가 계약 전\\n4가지"},"slides":[{"title":"a","body":"b"},{"title":"c","body":"d"}],
                 "end":{"title":"문의"},"caption":"본문","hashtags":"#상가인테리어 디자인몬스터, #상가인테리어"}""");
        assertThat(c.path("hashtags").toString()).isEqualTo("[\"#상가인테리어\",\"#디자인몬스터\"]");
        assertThat(c.path("cover").path("photo").asText()).isEmpty();
    }

    @Test
    void 형식이_없거나_빠진_칸은_안내문구() {
        assertThatThrownBy(() -> p.points("그냥 설명만 있는 답")).isInstanceOf(BusinessException.class)
                .hasMessageContaining("JSON");
        assertThatThrownBy(() -> p.output("card", "{\"cover\":{\"title\":\"t\"},\"slides\":[]}"))
                .hasMessageContaining("slides");
        assertThatThrownBy(() -> p.output("reel", "{\"hook\":\"\",\"scenes\":[{\"text\":\"a\"},{\"text\":\"b\"}]}"))
                .hasMessageContaining("hook");
    }

    @Test
    void 쇼츠_장면은_keyword_visual_imagePrompt_를_받고_예전_photoHint_도_읽는다() {
        var r = p.output("reel", """
                {"hook":"h","scenes":[{"text":"a","keyword":"간접조명","visual":"스탠드 켜는 손","imagePrompt":"warm lamp"},{"text":"b","photoHint":"주방"}]}""");
        assertThat(r.path("scenes").get(0).path("keyword").asText()).isEqualTo("간접조명");
        assertThat(r.path("scenes").get(0).path("imagePrompt").asText()).isEqualTo("warm lamp");
        assertThat(r.path("scenes").get(1).path("visual").asText()).isEqualTo("주방");
        assertThat(r.path("scenes").get(1).path("photo").asText()).isEmpty();
    }

    @Test
    void 릴스_장면_길이는_1_5초에서_6초() {
        var r = p.output("reel", "{\"hook\":\"h\",\"scenes\":[{\"text\":\"a\",\"sec\":30},{\"text\":\"b\",\"sec\":0.2}]}");
        assertThat(r.path("scenes").get(0).path("sec").asDouble()).isEqualTo(6);
        assertThat(r.path("scenes").get(1).path("sec").asDouble()).isEqualTo(1.5);
    }

    @Test
    void AI_그림_표시는_그림이_있을_때만_남는다() {
        var r = p.output("card", """
                {"cover":{"title":"t","photo":"media:a.png","ai":true},
                 "slides":[{"title":"1","photo":"media:b.png","ai":true},{"title":"2","ai":true}],
                 "end":{"title":"e"}}""");
        assertThat(r.path("cover").path("ai").asBoolean()).isTrue();
        assertThat(r.path("slides").get(0).path("ai").asBoolean()).isTrue();
        assertThat(r.path("slides").get(1).path("ai").asBoolean()).isFalse();
    }
}
