package com.mjos.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;
import java.util.List;

@ConfigurationProperties("mjos")
public record MjosProperties(String zone, Api api, Telegram telegram, Site site) {

    public ZoneId zoneId() {
        return ZoneId.of(zone == null ? "Asia/Seoul" : zone);
    }

    public record Api(String key) {}

    /** 회사 홈페이지(DESIGN MONSTER) 연동: 견적 문의·포트폴리오를 읽고 칼럼을 게시 */
    public record Site(String url, String key) {
        public boolean configured() {
            return url != null && !url.isBlank() && key != null && !key.isBlank();
        }
    }

    public record Telegram(String botToken, List<Long> allowedChatIds) {
        public boolean enabled() {
            return botToken != null && !botToken.isBlank();
        }

        public List<Long> allowed() {
            return allowedChatIds == null ? List.of() : allowedChatIds;
        }
    }
}
