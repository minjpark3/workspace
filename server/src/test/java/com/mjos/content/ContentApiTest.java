package com.mjos.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 영상: 채널별 기본 나가는 곳, 단계, AI 답 채우기, 올림·성과, 홈 할 일·캘린더 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class ContentApiTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    @Autowired JdbcClient jdbc;

    final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    private MockHttpServletRequestBuilder k(MockHttpServletRequestBuilder b) {
        return b.header("X-API-Key", "test-key").contentType(MediaType.APPLICATION_JSON);
    }

    private long create(String body) throws Exception {
        String r = mvc.perform(k(post("/api/content/videos")).content(body)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return om.readTree(r).path("id").asLong();
    }

    @Test
    void 채널마다_기본_나가는_곳이_다르고_단계를_넘긴다() throws Exception {
        long mm = create("""
                {"channel":"MOLD_MOLT","title":"실리콘 몰드 타임랩스"}""");
        mvc.perform(get("/api/content/videos/" + mm).header("X-API-Key", "test-key"))
                .andExpect(jsonPath("$.stage").value("IDEA"))
                .andExpect(jsonPath("$.outputs[0].kind").value("LONG"))
                .andExpect(jsonPath("$.outputs[0].enabled").value(false))
                .andExpect(jsonPath("$.outputs[1].enabled").value(true))
                .andExpect(jsonPath("$.outputs[2].enabled").value(true));
        long yt = create("""
                {"channel":"YOUTUBE","title":"작업실 브이로그"}""");
        mvc.perform(k(post("/api/content/videos/" + yt + "/stage")).content("{\"stage\":\"EDIT\"}"))
                .andExpect(jsonPath("$.stage").value("EDIT"))
                .andExpect(jsonPath("$.outputs[0].enabled").value(true))
                .andExpect(jsonPath("$.outputs[2].enabled").value(false));

        mvc.perform(k(post("/api/content/videos")).content("{\"channel\":\"YOUTUBE\",\"title\":\" \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("영상 제목(가제)을 적어주세요"));
        mvc.perform(k(post("/api/content/videos")).content("{\"channel\":\"TIKTOK\",\"title\":\"x\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("채널을 골라주세요"));
    }

    @Test
    void AI_답으로_빈_글만_채우고_쇼츠_후보_구간을_초로_바꾼다() throws Exception {
        long id = create("""
                {"channel":"MOLD_MOLT","title":"왁스 커터"}""");
        mvc.perform(k(put("/api/content/videos/" + id + "/outputs/REELS")).content("{\"description\":\"내가 쓴 캡션\"}"))
                .andExpect(status().isOk());
        mvc.perform(k(put("/api/content/videos/" + id + "/subtitles")).content("""
                {"text":"1\\n00:04:51,200 --> 00:04:55,000\\n떼어내는 순간\\n\\n2\\n00:05:30,000 --> 00:05:33,000\\n완성"}"""))
                .andExpect(status().isOk());
        String prompt = mvc.perform(get("/api/content/videos/" + id + "/prompt").header("X-API-Key", "test-key"))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(om.readTree(prompt).path("prompt").asText())
                .contains("[04:51] 떼어내는 순간").contains("MOLD MOLT").contains("유튜브 쇼츠, 인스타 릴스");

        String answer = """
                좋아요! 아래처럼 만들어 봤어요.
                ```json
                {"long":{"titles":["긴 제목"],"description":"긴 설명","tags":["몰드"]},
                 "short":{"titles":["6시간을 30초로","두번째"],"description":"짧은 설명","tags":["#shorts","몰드"]},
                 "instagram":{"caption":"릴스 캡션","tags":["레진","#몰드", "레진"]},
                 "pinned":"어떤 색이 좋을까요?",
                 "clips":[{"start":"04:51","end":"05:33","why":"떼어내는 장면","hook":"6시간을 30초로"},
                          {"start":"05:00","end":"04:00","why":"거꾸로","hook":"x"}],}
                ```""";
        mvc.perform(k(post("/api/content/videos/" + id + "/answer")).content(om.writeValueAsString(java.util.Map.of("text", answer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ai.clips", hasSize(1)))
                .andExpect(jsonPath("$.ai.clips[0].start").value(291))
                .andExpect(jsonPath("$.ai.clips[0].end").value(333))
                .andExpect(jsonPath("$.outputs[1].title").value("6시간을 30초로"))
                .andExpect(jsonPath("$.outputs[1].tags").value("shorts 몰드"))
                .andExpect(jsonPath("$.outputs[2].description").value("내가 쓴 캡션"))
                .andExpect(jsonPath("$.outputs[2].tags").value("레진 몰드"));
        mvc.perform(k(post("/api/content/videos/" + id + "/answer")).content("{\"text\":\"모르겠어요\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 올리면_올림_단계가_되고_7일_뒤_성과를_묻고_적으면_사라진다() throws Exception {
        long id = create("""
                {"channel":"MOLD_MOLT","title":"성과 시험 영상"}""");
        mvc.perform(k(post("/api/content/videos/" + id + "/outputs/LONG/posted")).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("이 영상에서 쓰지 않는 곳이에요"));
        mvc.perform(k(put("/api/content/videos/" + id + "/outputs/SHORTS/stats")).content("{\"views\":10}"))
                .andExpect(status().isBadRequest());
        mvc.perform(k(post("/api/content/videos/" + id + "/outputs/SHORTS/posted")).content("{\"url\":\"https://youtube.com/shorts/abc\"}"))
                .andExpect(jsonPath("$.stage").value("POSTED"));
        mvc.perform(k(post("/api/content/videos/" + id + "/stage")).content("{\"stage\":\"EDIT\"}"))   // 올린 뒤엔 단계가 안 바뀐다
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("이미 올린 영상이에요. 단계를 바꾸려면 올림을 먼저 취소해 주세요"));
        mvc.perform(get("/api/content").header("X-API-Key", "test-key")).andExpect(jsonPath("$.weekPosted", greaterThanOrEqualTo(1)));

        jdbc.sql("update video_outputs set posted_at = now() - interval '8 days' where video_id = ? and kind = 'SHORTS'").param(id).update();
        mvc.perform(get("/api/home").header("X-API-Key", "test-key"))
                .andExpect(jsonPath("$.tasks[?(@.title == '성과 적기: 성과 시험 영상')]", hasSize(1)));
        mvc.perform(k(put("/api/content/videos/" + id + "/outputs/SHORTS/stats")).content("{\"views\":3420,\"likes\":118,\"comments\":9}"))
                .andExpect(jsonPath("$.outputs[1].views").value(3420));
        mvc.perform(get("/api/home").header("X-API-Key", "test-key"))
                .andExpect(jsonPath("$.tasks[?(@.title == '성과 적기: 성과 시험 영상')]", hasSize(0)));
    }

    @Test
    void 올릴_날이_지나면_빨강_할_일이고_촬영일과_올릴_날은_캘린더에_나온다() throws Exception {
        long late = create("""
                {"channel":"YOUTUBE","title":"늦은 영상","targetDate":"%s"}""".formatted(today.minusDays(2)));
        long soon = create("""
                {"channel":"YOUTUBE","title":"곧 올릴 영상","shootDate":"%s","targetDate":"%s"}""".formatted(today.plusDays(1), today.plusDays(3)));
        mvc.perform(get("/api/home").header("X-API-Key", "test-key"))
                .andExpect(jsonPath("$.tasks[?(@.title == '올릴 날 지남: 늦은 영상')].urgency").value(contains("RED")))
                .andExpect(jsonPath("$.tasks[?(@.title == '올릴 영상 D-3: 곧 올릴 영상')].urgency").value(contains("ORANGE")));
        mvc.perform(get("/api/calendar?from=" + today + "&to=" + today.plusDays(7)).header("X-API-Key", "test-key"))
                .andExpect(jsonPath("$[?(@.id == 'video-" + soon + "-shoot')].title").value(contains("촬영 · 곧 올릴 영상")))
                .andExpect(jsonPath("$[?(@.id == 'video-" + soon + "-target')].area").value(contains("CONTENT")));
        mvc.perform(k(put("/api/content/videos/" + late)).content("""
                {"channel":"YOUTUBE","title":"늦은 영상","shootDate":"%s","targetDate":"%s"}""".formatted(today, today.minusDays(1))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("올릴 날이 촬영일보다 빨라요"));
    }
}
