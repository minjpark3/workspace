package com.mjos.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;
import java.util.List;

@ConfigurationProperties("mjos")
public record MjosProperties(String zone, Api api, Telegram telegram) {

    public ZoneId zoneId() {
        return ZoneId.of(zone == null ? "Asia/Seoul" : zone);
    }

    public record Api(String key) {}

    public record Telegram(String botToken, List<Long> allowedChatIds) {
        public boolean enabled() {
            return botToken != null && !botToken.isBlank();
        }

        public List<Long> allowed() {
            return allowedChatIds == null ? List.of() : allowedChatIds;
        }
    }
}
