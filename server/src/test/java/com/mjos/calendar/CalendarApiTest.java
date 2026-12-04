package com.mjos.calendar;

import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 직접 넣은 일정: 구글 모양(start/end), 범위 조회, 홈 오늘 일정, 고치기·지우기, 입력 검사 */
@SpringBootTest(properties = "mjos.api.key=test-key")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY)
class CalendarApiTest {

    @Autowired MockMvc mvc;

    final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    private MockHttpServletRequestBuilder k(MockHttpServletRequestBuilder b) {
        return b.header("X-API-Key", "test-key").contentType(MediaType.APPLICATION_JSON);
    }

    private String range(LocalDate from, LocalDate to) {
        return "/api/calendar?from=" + from + "&to=" + to;
    }

    @Test
    void 종일_일정은_구글처럼_끝날짜가_다음날이고_여러날에_걸쳐_보인다() throws Exception {
        String d = today.plusDays(10).toString();
        mvc.perform(k(post("/api/calendar/events")).content("""
                        {"title":"현장 실측 주간","area":"INTERIOR","allDay":true,"date":"%s","endDate":"%s"}""".formatted(d, today.plusDays(12))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", matchesPattern("[0-9a-f]{32}")))
                .andExpect(jsonPath("$.start.date").value(d))
                .andExpect(jsonPath("$.start.dateTime").doesNotExist())
                .andExpect(jsonPath("$.end.date").value(today.plusDays(13).toString()))
                .andExpect(jsonPath("$.editable").value(true));
        // 마지막 날만 보는 범위에도 나온다
        mvc.perform(k(get(range(today.plusDays(12), today.plusDays(13)))))
                .andExpect(jsonPath("$[?(@.title == '현장 실측 주간')]", hasSize(1)));
        mvc.perform(k(get(range(today.plusDays(13), today.plusDays(14)))))
                .andExpect(jsonPath("$[?(@.title == '현장 실측 주간')]", hasSize(0)));
    }

    @Test
    void 시간_일정은_서울시각으로_저장되고_오늘이면_홈_오늘_일정에_나온다() throws Exception {
        String r = mvc.perform(k(post("/api/calendar/events")).content("""
                        {"title":"세무사 통화","allDay":false,"date":"%s","startTime":"23:40"}""".formatted(today)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.area").value("PERSONAL"))
                .andExpect(jsonPath("$.start.dateTime", endsWith("+09:00")))
                .andExpect(jsonPath("$.end.dateTime", containsString("T00:40")))   // 끝 없으면 1시간
                .andReturn().getResponse().getContentAsString();
        String id = r.replaceAll(".*\"id\":\"([0-9a-f]{32})\".*", "$1");
        mvc.perform(k(get("/api/home")))
                .andExpect(jsonPath("$.schedule[?(@.title == '세무사 통화')].time").value("23:40"))
                .andExpect(jsonPath("$.schedule[?(@.title == '세무사 통화')].link").value("calendar/" + today));

        mvc.perform(k(put("/api/calendar/events/" + id)).content("""
                        {"title":"세무사 통화 (변경)","area":"PERSONAL","allDay":true,"date":"%s"}""".formatted(today.plusDays(1))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allDay").value(true));
        mvc.perform(k(get(range(today, today.plusDays(1))))).andExpect(jsonPath("$[?(@.id == '" + id + "')]", hasSize(0)));

        mvc.perform(k(delete("/api/calendar/events/" + id))).andExpect(status().isNoContent());
        mvc.perform(k(get(range(today, today.plusDays(5))))).andExpect(jsonPath("$[?(@.id == '" + id + "')]", hasSize(0)));
        mvc.perform(k(delete("/api/calendar/events/" + id))).andExpect(status().isBadRequest());
    }

    @Test
    void 잘못된_입력은_안내문구() throws Exception {
        mvc.perform(k(post("/api/calendar/events")).content("{\"title\":\" \",\"allDay\":true,\"date\":\"" + today + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("일정 제목을 적어주세요"));
        mvc.perform(k(post("/api/calendar/events")).content("""
                        {"title":"a","allDay":false,"date":"%s","startTime":"15:00","endTime":"14:00"}""".formatted(today)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("끝 시각이 시작보다 빨라요"));
        mvc.perform(k(get(range(today, today)))).andExpect(status().isBadRequest());
        mvc.perform(k(put("/api/calendar/events/3d-due-1")).content("{\"title\":\"a\",\"allDay\":true,\"date\":\"" + today + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("직접 넣은 일정만 여기서 고칠 수 있어요"));
    }
}
