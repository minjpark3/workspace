package com.mjos.config;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 잘못 보낸 요청은 4xx + 화면에 보여줄 문구. 서버 오류(500)로 기록하지 않는다 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class ErrorResponseTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    private MockHttpServletRequestBuilder k(MockHttpServletRequestBuilder b) {
        return b.header("X-API-Key", "test-key").contentType(MediaType.APPLICATION_JSON);
    }

    private long errors() {
        return jdbc.sql("select count(*) from audit_logs where level = 'ERROR'").query(Long.class).single();
    }

    @Test
    void 깨진_입력_없는_방식_빠진_값은_400대() throws Exception {
        long before = errors();
        mvc.perform(k(post("/api/calendar/events")).content("{\"area\":\"FOO\",\"title\":\"x\",\"allDay\":true,\"date\":\"2026-12-20\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("입력 형식이 맞지 않아요"));
        mvc.perform(k(post("/api/content/videos")).content("{broken"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("입력 형식이 맞지 않아요"));
        mvc.perform(k(post("/api/content/videos")))   // 본문 없음
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/content/videos/abc").header("X-API-Key", "test-key"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("입력 형식이 맞지 않아요"));
        mvc.perform(k(delete("/api/content")))
                .andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.detail").value("지원하지 않는 요청 방식이에요"));
        mvc.perform(get("/api/promo/photo").header("X-API-Key", "test-key"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("요청이 올바르지 않아요"));
        assertThat(errors()).isEqualTo(before);
    }

    @Test
    void 칸보다_긴_글은_400으로_알려준다() throws Exception {
        mvc.perform(k(post("/api/3d/catalog/parts")).content("{\"name\":\"" + "가".repeat(150) + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("글이 너무 길어요. 줄여서 다시 저장해 주세요"));
    }
}
