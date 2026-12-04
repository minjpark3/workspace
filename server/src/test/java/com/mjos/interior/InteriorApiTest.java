package com.mjos.interior;

import com.mjos.core.Notifier;
import com.sun.net.httpserver.HttpServer;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 홈페이지 대신 가짜 HTTP 서버를 띄워: 문의 읽기 · 키 전달 · 연락 완료 전달 · 확인 일정 → 홈 할 일 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class InteriorApiTest {

    static final HttpServer SITE;
    static final List<String> HITS = new CopyOnWriteArrayList<>();
    static volatile boolean contacted = false;

    static {
        try {
            SITE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        SITE.createContext("/api/mjos/quotes", ex -> {
            HITS.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " key=" + ex.getRequestHeaders().getFirst("X-MJOS-Key"));
            String body;
            if (ex.getRequestMethod().equals("POST")) {
                contacted = true;
                body = "{\"id\":7,\"contacted\":true}";
            } else {
                String received = LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusDays(2).withNano(0).toString();
                body = """
                        [{"id":7,"name":"김대표","company":"카페 온도","phone":"010-1111-2222","email":null,"spaceType":"카페","size":"66",
                          "source":"네이버 검색","message":"성수동 카페 리뉴얼 문의","receivedAt":"%s","contacted":%s,"contactedAt":null}]"""
                        .formatted(received, contacted);
            }
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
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

    @BeforeEach
    void reset() {
        contacted = false;
        HITS.clear();
    }

    private MockHttpServletRequestBuilder k(MockHttpServletRequestBuilder b) {
        return b.header("X-API-Key", "test-key").contentType(MediaType.APPLICATION_JSON);
    }

    @Test
    void 문의_읽기_일정_연락완료() throws Exception {
        mvc.perform(k(get("/api/interior/inquiries"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").value(true))
                .andExpect(jsonPath("$.open[0].company").value("카페 온도"))
                .andExpect(jsonPath("$.open[0].source").value("네이버 검색"));
        assertThat(HITS).contains("GET /api/mjos/quotes key=site-key");

        // 받은 지 이틀 → 주황
        mvc.perform(k(get("/api/home")))
                .andExpect(jsonPath("$.tasks[?(@.title == '카페 온도 문의')].urgency").value("ORANGE"))
                .andExpect(jsonPath("$.tasks[?(@.title == '카페 온도 문의')].actions[1].kind").value("inq.contacted"));

        // 오늘 확인 일정 → 빨강 + 오늘 일정
        String at = ZonedDateTime.now(ZoneId.of("Asia/Seoul")).withHour(23).withMinute(30).withSecond(0).withNano(0).toOffsetDateTime().toString();
        mvc.perform(k(put("/api/interior/inquiries/7/check")).content("{\"at\":\"" + at + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.open[0].checkAt").exists());
        mvc.perform(k(get("/api/home")))
                .andExpect(jsonPath("$.tasks[?(@.title == '카페 온도 확인 일정')].urgency").value("RED"))
                .andExpect(jsonPath("$.schedule[?(@.time == '23:30')].title").value("카페 온도 확인·연락"));

        // 연락 완료 → 홈페이지로 전달되고 일정은 지워짐
        mvc.perform(k(post("/api/interior/inquiries/7/contacted"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.open").isEmpty())
                .andExpect(jsonPath("$.recentDone[0].id").value(7))
                .andExpect(jsonPath("$.recentDone[0].checkAt").doesNotExist());
        assertThat(HITS).contains("POST /api/mjos/quotes/7/contacted key=site-key");
    }

    @Test
    void 일정_시간_없으면_400() throws Exception {
        mvc.perform(k(put("/api/interior/inquiries/7/check")).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("날짜와 시간을 골라주세요"));
    }
}
