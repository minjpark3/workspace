package com.mjos.auth;

import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 로그인: 쿠키 발급·속성, 로그인으로 API 사용, X-MJOS 없는 변경 차단, 로그아웃, 5번 틀리면 잠금 (한꺼번에 보내도) */
@SpringBootTest(properties = {"mjos.api.key=test-key", "mjos.auth.password=test-only-passphrase-42"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class AuthApiTest {

    static final String PW = "test-only-passphrase-42";

    @Autowired MockMvc mvc;

    private MockHttpServletRequestBuilder app(MockHttpServletRequestBuilder b, String ip) {
        return b.header("X-MJOS", "1").contentType(MediaType.APPLICATION_JSON).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }).header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit Version/18.0 Mobile Safari/604.1");
    }

    private Cookie login(String ip) throws Exception {
        return mvc.perform(app(post("/api/auth/login"), ip).content("{\"password\":\"" + PW + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loggedIn").value(true))
                .andExpect(header().string("Set-Cookie", allOf(containsString("mjos_session="), containsString("HttpOnly"),
                        containsString("SameSite=Lax"), containsString("Max-Age=7776000"))))
                .andReturn().getResponse().getCookie("mjos_session");
    }

    @Test
    void 로그인하면_쿠키로_API를_쓰고_로그아웃하면_막힌다() throws Exception {
        mvc.perform(get("/api/home")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").value("로그인이 필요해요"));
        mvc.perform(get("/api/auth/me")).andExpect(jsonPath("$.loggedIn").value(false)).andExpect(jsonPath("$.passwordSet").value(true));

        Cookie c = login("10.0.0.1");
        mvc.perform(get("/api/home").cookie(c)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/sessions").cookie(c))
                .andExpect(jsonPath("$[?(@.current == true)].device").value("iPhone · Safari"));

        // 바꾸는 요청은 X-MJOS 헤더가 있어야 (다른 사이트에서 몰래 보낸 요청 차단)
        String ev = "{\"title\":\"t\",\"allDay\":true,\"date\":\"2026-12-20\"}";
        mvc.perform(post("/api/calendar/events").cookie(c).contentType(MediaType.APPLICATION_JSON).content(ev)).andExpect(status().isForbidden());
        mvc.perform(app(post("/api/calendar/events"), "10.0.0.1").cookie(c).content(ev)).andExpect(status().isOk());

        mvc.perform(app(post("/api/auth/logout"), "10.0.0.1").cookie(c)).andExpect(status().isNoContent())
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
        mvc.perform(get("/api/home").cookie(c)).andExpect(status().isUnauthorized());
    }

    @Test
    void 다른_기기_모두_로그아웃() throws Exception {
        Cookie a = login("10.0.0.2"), b = login("10.0.0.2");
        mvc.perform(app(post("/api/auth/logout-others"), "10.0.0.2").cookie(a)).andExpect(status().isOk());
        mvc.perform(get("/api/home").cookie(b)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/home").cookie(a)).andExpect(status().isOk());
    }

    @Test
    void 다섯번_틀리면_맞는_비밀번호도_잠김() throws Exception {
        for (int i = 1; i <= 5; i++)
            mvc.perform(app(post("/api/auth/login"), "10.0.0.9").content("{\"password\":\"wrong\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail", i < 5 ? containsString("남은 횟수 " + (5 - i)) : containsString("잠겼어요")));
        mvc.perform(app(post("/api/auth/login"), "10.0.0.9").content("{\"password\":\"" + PW + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail", containsString("잠겼어요")));
        login("10.0.0.10");   // 다른 곳은 그대로
    }

    @Test
    void 한꺼번에_보내도_비밀번호는_다섯번만_확인한다() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<String>> rs = new ArrayList<>();
            for (int i = 0; i < 20; i++)
                rs.add(pool.submit(() -> mvc.perform(app(post("/api/auth/login"), "10.0.0.11").content("{\"password\":\"wrong\"}"))
                        .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)));
            int locked = 0;
            for (Future<String> r : rs) if (r.get().contains("분 뒤에 다시")) locked++;
            assertThat(locked).isEqualTo(15);
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void API_키는_그대로_되고_틀린_키는_막힌다() throws Exception {
        mvc.perform(get("/api/home").header("X-API-Key", "test-key")).andExpect(status().isOk());
        mvc.perform(get("/api/home").header("X-API-Key", "nope")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + PW + "\"}"))
                .andExpect(status().isBadRequest());   // X-MJOS 없는 로그인
    }
}
