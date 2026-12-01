package com.mjos.printing;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.config.MjosProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

/**
 * Home Assistant REST API(/api/states/...)로 ha-bambulab 센서를 읽는다.
 * 엔티티 이름: sensor.<entity-prefix>_<suffix>. HA 개발자 도구 > 상태 에서 실제 이름을 확인해 .env에 넣는다.
 */
@Component
@ConditionalOnProperty(name = "mjos.printers.mode", havingValue = "homeassistant")
public class HomeAssistantPrinterGateway implements PrinterGateway {

    private final MjosProperties props;
    private final RestClient http;

    public HomeAssistantPrinterGateway(MjosProperties props) {
        this.props = props;
        this.http = RestClient.builder()
                .baseUrl(props.printers().haUrl())
                .defaultHeader("Authorization", "Bearer " + props.printers().haToken())
                .build();
    }

    @Override
    public List<Snapshot> fetch() {
        var cfg = props.printers();
        List<Snapshot> out = new ArrayList<>();
        for (var p : cfg.list()) {
            try {
                String prefix = "sensor." + p.entityPrefix() + "_";
                JsonNode status = state(prefix + cfg.suffixStatus());
                JsonNode progress = state(prefix + cfg.suffixProgress());
                JsonNode remaining = state(prefix + cfg.suffixRemaining());
                JsonNode task = state(prefix + cfg.suffixTask());
                out.add(new Snapshot(p.code(),
                        map(text(status)),
                        (int) num(progress),
                        remainingMinutes(remaining),
                        text(task)));
            } catch (Exception e) {
                out.add(new Snapshot(p.code(), State.OFFLINE, 0, 0, null));
            }
        }
        return out;
    }

    private JsonNode state(String entityId) {
        try {
            return http.get().uri("/api/states/{id}", entityId).retrieve().body(JsonNode.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode n) {
        if (n == null) return null;
        String s = n.path("state").asText(null);
        return (s == null || s.equals("unknown") || s.equals("unavailable")) ? null : s;
    }

    private static double num(JsonNode n) {
        String s = text(n);
        if (s == null) return 0;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 남은 시간 단위가 h면 분으로 변환. */
    private static int remainingMinutes(JsonNode n) {
        double v = num(n);
        String unit = n == null ? "" : n.path("attributes").path("unit_of_measurement").asText("");
        return (int) Math.round(unit.equals("h") ? v * 60 : v);
    }

    static State map(String s) {
        if (s == null) return State.OFFLINE;
        return switch (s.toLowerCase()) {
            case "running", "prepare", "slicing", "init" -> State.PRINTING;
            case "pause" -> State.PAUSED;
            case "finish" -> State.FINISHED;
            case "failed" -> State.FAILED;
            case "idle" -> State.IDLE;
            case "offline" -> State.OFFLINE;
            default -> State.UNKNOWN;
        };
    }
}
