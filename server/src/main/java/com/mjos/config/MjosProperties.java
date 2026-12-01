package com.mjos.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

@ConfigurationProperties("mjos")
public record MjosProperties(
        String zone,
        Api api,
        Telegram telegram,
        Ai ai,
        Printers printers,
        Printing printing,
        Calendar calendar,
        Study study) {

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

    public record Ai(String apiKey, String model, double monthlyBudgetUsd,
                     double inputUsdPerMtok, double outputUsdPerMtok) {
        public boolean enabled() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    public record Printers(String mode, String haUrl, String haToken, int pollSeconds,
                           String suffixStatus, String suffixProgress, String suffixRemaining, String suffixTask,
                           List<PrinterDef> list) {}

    public record PrinterDef(String code, String name, String entityPrefix, int powerWatts) {}

    public record Printing(double dailyPrintHours, int bufferDays, double electricityKrwPerKwh,
                           Map<String, Double> platformFeeRates) {
        public double feeRate(String channel) {
            if (platformFeeRates == null || channel == null) return 0.0;
            return platformFeeRates.getOrDefault(channel.toLowerCase(), 0.0);
        }
    }

    public record Calendar(String calendarId, String credentialsFile) {
        public boolean enabled() {
            return calendarId != null && !calendarId.isBlank()
                    && credentialsFile != null && !credentialsFile.isBlank();
        }
    }

    public record Study(int dailyReviewCap, List<Integer> intervals) {}
}
