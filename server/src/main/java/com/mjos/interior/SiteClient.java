package com.mjos.interior;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mjos.config.MjosProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 회사 홈페이지(DESIGN MONSTER)의 /api/mjos 주소를 부른다. MJ OS 가 홈페이지로 묻는 방향이라 집 서버를 열 필요가 없다.
 * 홈페이지가 꺼져 있어도 MJ OS 는 멈추지 않게: 짧은 제한 시간 + SiteDown 예외로 "연결 안 됨"을 알린다.
 */
@Component
public class SiteClient {

    /** 홈페이지 견적 문의 한 건 (홈페이지 응답 그대로) */
    public record Quote(long id, String name, String company, String phone, String email, String spaceType, String size,
                        String source, String message, LocalDateTime receivedAt, boolean contacted, LocalDateTime contactedAt) {}

    public static class SiteDown extends RuntimeException {
        public SiteDown(String message) { super(message); }
    }

    private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule())
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).build();

    private final MjosProperties props;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public SiteClient(MjosProperties props) {
        this.props = props;
    }

    public boolean configured() {
        return props.site() != null && props.site().configured();
    }

    /** 최근 견적 문의 100건 (연락 완료 포함) */
    public List<Quote> quotes() {
        String body = send(req("/api/mjos/quotes").GET().build());
        try {
            return List.of(JSON.readValue(body, Quote[].class));
        } catch (IOException e) {
            throw new SiteDown("홈페이지 응답을 읽지 못했어요");
        }
    }

    public void setContacted(long quoteId, boolean contacted) {
        send(req("/api/mjos/quotes/" + quoteId + "/contacted")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json(Map.of("contacted", contacted)))).build());
    }

    // ------------------------------------------------------------ 내부
    private HttpRequest.Builder req(String path) {
        if (!configured()) throw new SiteDown("홈페이지 연결 설정이 없어요 (SITE_URL, SITE_MJOS_KEY)");
        String base = props.site().url().replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(4))
                .header("X-MJOS-Key", props.site().key());
    }

    private String send(HttpRequest r) {
        try {
            HttpResponse<String> res = http.send(r, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401) throw new SiteDown("홈페이지가 연결 키를 거절했어요 (SITE_MJOS_KEY 확인)");
            if (res.statusCode() == 404) throw new SiteDown("홈페이지에서 찾을 수 없어요");
            if (res.statusCode() >= 300) throw new SiteDown("홈페이지 오류 (" + res.statusCode() + ")");
            return res.body();
        } catch (IOException e) {
            throw new SiteDown("홈페이지에 연결하지 못했어요 (홈서버가 꺼져 있나요?)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SiteDown("중단됨");
        }
    }

    private static String json(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
