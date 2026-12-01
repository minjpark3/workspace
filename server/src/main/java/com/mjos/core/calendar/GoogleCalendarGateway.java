package com.mjos.core.calendar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.auth.oauth2.GoogleCredentials;
import com.mjos.config.MjosProperties;
import com.mjos.core.AuditLog;
import com.mjos.core.Json;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.FileInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 서비스 계정(JSON 키)으로 Google Calendar REST API를 호출한다.
 * 개인 캘린더를 서비스 계정 이메일에 "일정 변경" 권한으로 공유해야 한다.
 */
@Component
public class GoogleCalendarGateway implements CalendarGateway {

    private static final String BASE = "https://www.googleapis.com/calendar/v3/calendars/";
    private final MjosProperties props;
    private final AuditLog audit;
    private final Json json;
    private final RestClient http = RestClient.create();
    private GoogleCredentials credentials;

    public GoogleCalendarGateway(MjosProperties props, AuditLog audit, Json json) {
        this.props = props;
        this.audit = audit;
        this.json = json;
    }

    @Override
    public boolean enabled() {
        return props.calendar() != null && props.calendar().enabled();
    }

    private synchronized String token() throws IOException {
        if (credentials == null) {
            try (var in = new FileInputStream(props.calendar().credentialsFile())) {
                credentials = GoogleCredentials.fromStream(in)
                        .createScoped(List.of("https://www.googleapis.com/auth/calendar.events"));
            }
        }
        credentials.refreshIfExpired();
        return credentials.getAccessToken().getTokenValue();
    }

    private String eventsUrl() {
        return BASE + java.net.URLEncoder.encode(props.calendar().calendarId(), java.nio.charset.StandardCharsets.UTF_8) + "/events";
    }

    private ObjectNode body(Event e) {
        ObjectNode b = json.object();
        b.put("summary", e.title());
        if (e.description() != null) b.put("description", e.description());
        String zone = props.zoneId().getId();
        if (e.allDayDate() != null) {
            b.putObject("start").put("date", e.allDayDate().toString());
            b.putObject("end").put("date", e.allDayDate().plusDays(1).toString());
        } else {
            b.putObject("start").put("dateTime", e.start().toString()).put("timeZone", zone);
            b.putObject("end").put("dateTime", e.start().plus(Duration.ofHours(1)).toString()).put("timeZone", zone);
        }
        return b;
    }

    @Override
    public Optional<String> create(Event event) {
        if (!enabled()) return Optional.empty();
        try {
            JsonNode res = http.post().uri(eventsUrl())
                    .header("Authorization", "Bearer " + token())
                    .body(body(event))
                    .retrieve().body(JsonNode.class);
            return Optional.ofNullable(res).map(r -> r.path("id").asText(null));
        } catch (Exception e) {
            audit.error("calendar", "캘린더 생성 실패: " + event.title(), e);
            return Optional.empty();
        }
    }

    @Override
    public void update(String eventId, Event event) {
        if (!enabled() || eventId == null) return;
        try {
            http.patch().uri(eventsUrl() + "/" + eventId)
                    .header("Authorization", "Bearer " + token())
                    .body(body(event))
                    .retrieve().toBodilessEntity();
        } catch (Exception e) {
            audit.error("calendar", "캘린더 수정 실패: " + eventId, e);
        }
    }

    @Override
    public void delete(String eventId) {
        if (!enabled() || eventId == null) return;
        try {
            http.delete().uri(eventsUrl() + "/" + eventId)
                    .header("Authorization", "Bearer " + token())
                    .retrieve().toBodilessEntity();
        } catch (Exception e) {
            audit.error("calendar", "캘린더 삭제 실패: " + eventId, e);
        }
    }
}
