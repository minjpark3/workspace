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

    /** 홈페이지 포트폴리오 프로젝트 (사진 주소는 홈페이지 기준 경로: /media/...) */
    public record Project(long id, String tag, String name, String meta, String company, String workDate,
                          String pageUrl, List<Photo> photos) {}

    public record Photo(String url, String thumbUrl) {}

    /** 게시된 칼럼 (url 은 홈페이지 기준 경로 /column/{id}) */
    public record Column(long id, String title, String url) {}

    public record Image(byte[] bytes, String contentType) {}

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

    public List<Project> projects() {
        String body = send(req("/api/mjos/projects").GET().build());
        try {
            return List.of(JSON.readValue(body, Project[].class));
        } catch (IOException e) {
            throw new SiteDown("홈페이지 응답을 읽지 못했어요");
        }
    }

    /** 포트폴리오 사진 원본. path 는 홈페이지가 준 /media/... 경로만 허용 */
    public Image photo(String path) {
        if (path == null || !path.matches("/media/[A-Za-z0-9_-]+/[A-Za-z0-9._-]+(\\?w=\\d+)?"))
            throw new SiteDown("사진 주소가 올바르지 않아요");
        try {
            HttpResponse<byte[]> res = http.send(req(path).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) throw new SiteDown("사진을 불러오지 못했어요 (" + res.statusCode() + ")");
            return new Image(res.body(), res.headers().firstValue("Content-Type").orElse("image/jpeg"));
        } catch (IOException e) {
            throw new SiteDown("홈페이지에 연결하지 못했어요 (홈서버가 꺼져 있나요?)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SiteDown("중단됨");
        }
    }

    /** 홈페이지 칼럼 게시판에 글을 올린다 */
    public Column postColumn(String title, String summary, String body, Long projectId) {
        java.util.Map<String, Object> m = new java.util.HashMap<>();
        m.put("title", title);
        m.put("summary", summary);
        m.put("body", body);
        m.put("projectId", projectId);
        String res = send(req("/api/mjos/columns").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json(m))).build());
        try {
            return JSON.readValue(res, Column.class);
        } catch (IOException e) {
            throw new SiteDown("홈페이지 응답을 읽지 못했어요");
        }
    }

    public void deleteColumn(long id) {
        send(req("/api/mjos/columns/" + id).DELETE().build());
    }

    public String baseUrl() {
        return configured() ? props.site().url().replaceAll("/+$", "") : "";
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
            if (res.statusCode() == 400) {
                String detail = null;
                try {
                    detail = JSON.readTree(res.body()).path("detail").asText(null);
                } catch (IOException ignored) {
                }
                throw new SiteDown("홈페이지가 거절했어요: " + (detail == null ? "입력값 확인" : detail));
            }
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
