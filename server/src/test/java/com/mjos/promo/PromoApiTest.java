package com.mjos.promo;

import com.jayway.jsonpath.JsonPath;
import com.mjos.core.Notifier;
import com.sun.net.httpserver.HttpServer;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 홍보물 흐름: 주제 → 핵심 내용 → 사실 확인 승인 → 형태별 초안 → 칼럼 홈페이지 자동 게시 → 올림 기록 · 홈 할 일 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class PromoApiTest {

    static final HttpServer SITE;
    static final List<String> HITS = new CopyOnWriteArrayList<>();

    static {
        try {
            SITE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        SITE.createContext("/api/mjos/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = ex.getRequestURI().getPath();
            HITS.add(ex.getRequestMethod() + " " + path + " " + body);
            int code = 200;
            String res = "[]";
            if (path.equals("/api/mjos/projects")) {
                res = """
                        [{"id":3,"tag":"FNB","name":"연남동 베이커리 카페","meta":"마포 · 82㎡","company":null,"workDate":"2026-05-01",
                          "pageUrl":"/portfolio/3","photos":[{"url":"/media/local/a.jpg?w=1600","thumbUrl":"/media/local/a.jpg?w=800"}]}]""";
            } else if (path.equals("/api/mjos/columns") && ex.getRequestMethod().equals("POST")) {
                code = 201;
                res = "{\"id\":12,\"title\":\"t\",\"url\":\"/column/12\",\"publishedAt\":\"2026-12-04T10:00:00\"}";
            } else if (path.startsWith("/api/mjos/columns/")) {
                code = 204;
                res = "";
            }
            byte[] b = res.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, code == 204 ? -1 : b.length);
            if (code != 204) ex.getResponseBody().write(b);
            ex.close();
        });
        SITE.start();
    }

    @DynamicPropertySource
    static void site(DynamicPropertyRegistry r) {
        r.add("mjos.site.url", () -> "http://127.0.0.1:" + SITE.getAddress().getPort());
        r.add("mjos.site.key", () -> "site-key");
    }

    @AfterAll
    static void stop() {
        SITE.stop(0);
    }

    @Autowired MockMvc mvc;
    @MockitoBean Notifier notifier;

    private MockHttpServletRequestBuilder k(MockHttpServletRequestBuilder b) {
        return b.header("X-API-Key", "test-key").contentType(MediaType.APPLICATION_JSON);
    }

    private static String text(String s) {
        return "{\"text\":" + com.fasterxml.jackson.databind.node.TextNode.valueOf(s) + "}";
    }

    @Test
    void 주제부터_칼럼_게시까지() throws Exception {
        // 이번 주 아직 없음 → 홈 할 일
        mvc.perform(k(get("/api/home"))).andExpect(jsonPath("$.tasks[?(@.title == '이번 주 인테리어 팁 아직 없음')]").exists());
        mvc.perform(k(get("/api/promo"))).andExpect(jsonPath("$.projects[0].name").value("연남동 베이커리 카페"))
                .andExpect(jsonPath("$.weekDone").value(false));

        // 주제 제안: 요청문에는 회사 소개·말투, 답은 설명이 붙어 있어도 읽힌다
        mvc.perform(k(get("/api/promo/prompt/topics"))).andExpect(jsonPath("$.prompt", containsString("DESIGN MONSTER")))
                .andExpect(jsonPath("$.prompt", containsString("누구나")))
                .andExpect(jsonPath("$.prompt", containsString("집 꿀팁 5개")));
        String ideas = mvc.perform(k(post("/api/promo/topics/answer")).content(text("""
                주제 제안입니다.
                ```json
                {"topics":[{"title":"상가 계약 전 꼭 확인할 4가지","why":"공사비","space":"공통"},{"title":"카페 주방 위치","space":"F&B"}]}
                ```""")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2)).andReturn().getResponse().getContentAsString();
        int ideaId = JsonPath.read(ideas, "$[1].id");

        // 현장 + 주제로 시작 (고른 주제 후보는 목록에서 빠짐)
        String created = mvc.perform(k(post("/api/promo/posts")).content("""
                {"title":"상가 계약 전 꼭 확인할 4가지","projectId":3,"memo":"오픈 주방 배관","ideaId":%d}""".formatted(ideaId)))
                .andExpect(jsonPath("$.stage").value("TOPIC")).andExpect(jsonPath("$.source").value("PROJECT"))
                .andReturn().getResponse().getContentAsString();
        int id = JsonPath.read(created, "$.id");
        mvc.perform(k(get("/api/promo"))).andExpect(jsonPath("$.ideas.length()").value(1));

        // 요청문에 현장 정보가 들어감. 승인 전에는 카드뉴스 불가
        mvc.perform(k(get("/api/promo/posts/" + id + "/prompt/points"))).andExpect(jsonPath("$.prompt", containsString("연남동 베이커리 카페")))
                .andExpect(jsonPath("$.prompt", containsString("오픈 주방 배관")))
                .andExpect(jsonPath("$.prompt", containsString("예시로 한 번만")));
        mvc.perform(k(get("/api/promo/posts/" + id + "/prompt/card"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("승인")));

        // 핵심 내용 → 확인 필요 항목이 남아 있으면 승인 불가
        mvc.perform(k(post("/api/promo/posts/" + id + "/answer/points")).content(text("""
                {"points":[{"title":"전기 용량","detail":"계약 전력 확인","needsCheck":true,"checkWhat":"한전"},{"title":"동선","detail":"주방-홀","needsCheck":false}]}""")))
                .andExpect(jsonPath("$.stage").value("CHECK"));
        mvc.perform(k(post("/api/promo/posts/" + id + "/approve"))).andExpect(status().isBadRequest());
        mvc.perform(k(get("/api/home"))).andExpect(jsonPath("$.tasks[?(@.title == '홍보물 사실 확인: 상가 계약 전 꼭 확인할 4가지')].link").value("post/" + id));
        mvc.perform(k(put("/api/promo/posts/" + id + "/points")).content("""
                [{"title":"전기 용량","detail":"계약 전력 확인","needsCheck":true,"checkWhat":"한전","ok":true},{"title":"동선","detail":"주방-홀","needsCheck":false,"ok":false}]"""))
                .andExpect(status().isOk());
        mvc.perform(k(post("/api/promo/posts/" + id + "/approve"))).andExpect(jsonPath("$.stage").value("MAKING"));

        // 카드뉴스 요청문엔 승인된 요점만, 답 넣기 → 고치기(검사 다시) → 올림
        mvc.perform(k(get("/api/promo/posts/" + id + "/prompt/card"))).andExpect(jsonPath("$.prompt", containsString("- 전기 용량: 계약 전력 확인")));
        mvc.perform(k(post("/api/promo/posts/" + id + "/answer/card")).content(text("""
                {"cover":{"title":"상가 계약 전\\n4가지","sub":"체크리스트","imagePrompt":"empty retail space before renovation"},"slides":[{"title":"전기","body":"a"},{"title":"동선","body":"b","imagePrompt":"open kitchen layout"}],
                 "end":{"title":"문의","contact":"서울·경기"},"caption":"본문","hashtags":["상가인테리어"]}""")))
                .andExpect(jsonPath("$.outputs.card.content.hashtags[0]").value("#상가인테리어"));
        // 그림 설명을 모은 이미지 생성 요청문: 표지 → 2번째 장 순서
        mvc.perform(k(get("/api/promo/posts/" + id + "/prompt/images/card")))
                .andExpect(jsonPath("$.prompt", containsString("1) empty retail space before renovation")))
                .andExpect(jsonPath("$.prompt", containsString("2) open kitchen layout")))
                .andExpect(jsonPath("$.prompt", containsString("4:5")));
        mvc.perform(k(put("/api/promo/posts/" + id + "/outputs/card")).content("""
                {"cover":{"title":"새 제목","photo":"/media/local/a.jpg?w=1600"},"slides":[{"title":"x","body":"y"}],"end":{"title":"e"}}"""))
                .andExpect(status().isBadRequest());
        mvc.perform(k(post("/api/promo/posts/" + id + "/outputs/card/posted")).content("{\"url\":\"javascript:alert(1)\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(k(post("/api/promo/posts/" + id + "/outputs/card/posted")).content("{\"url\":\"https://instagram.com/p/abc\"}"))
                .andExpect(jsonPath("$.stage").value("POSTED")).andExpect(jsonPath("$.postedCount").value(1));
        mvc.perform(k(get("/api/promo"))).andExpect(jsonPath("$.weekDone").value(true));
        mvc.perform(k(get("/api/home"))).andExpect(jsonPath("$.tasks[?(@.title == '이번 주 인테리어 팁 아직 없음')]").doesNotExist());

        // 칼럼: 홈페이지에 자동 게시 → 게시 취소하면 홈페이지에서도 지움
        mvc.perform(k(post("/api/promo/posts/" + id + "/answer/column")).content(text("""
                {"title":"상가 계약 전, 인테리어 관점의 네 가지","summary":"요약","body":"첫 문단\\n\\n둘째 문단"}""")))
                .andExpect(status().isOk());
        mvc.perform(k(get("/api/home"))).andExpect(jsonPath("$.tasks[?(@.title == '안 올린 홍보물: 상가 계약 전 꼭 확인할 4가지')].detail").value("칼럼 만들어 둠"));
        mvc.perform(k(post("/api/promo/posts/" + id + "/publish-column")))
                .andExpect(jsonPath("$.outputs.column.url", containsString("/column/12")));
        assertThat(HITS).anyMatch(h -> h.startsWith("POST /api/mjos/columns ") && h.contains("\"projectId\":3") && h.contains("네 가지"));
        mvc.perform(k(post("/api/promo/posts/" + id + "/publish-column"))).andExpect(status().isBadRequest());
        mvc.perform(k(delete("/api/promo/posts/" + id))).andExpect(status().isBadRequest());
        mvc.perform(k(delete("/api/promo/posts/" + id + "/outputs/column/posted"))).andExpect(status().isOk());
        assertThat(HITS).anyMatch(h -> h.startsWith("DELETE /api/mjos/columns/12"));
    }

    @Test
    void 사진은_홈페이지_media_경로만() throws Exception {
        mvc.perform(k(get("/api/promo/photo").param("path", "http://evil.example/x.jpg"))).andExpect(status().isBadRequest());
        mvc.perform(k(get("/api/promo/photo").param("path", "/media/local/../../etc/passwd"))).andExpect(status().isBadRequest());
    }
}
