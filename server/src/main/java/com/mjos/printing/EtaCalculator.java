package com.mjos.printing;

import java.time.LocalDate;
import java.util.List;

/**
 * 생산 대기열 기반 예상 출고일.
 * (가동 중 프린터 남은 시간 + 대기 주문 출력 시간 + 신규 주문 출력 시간) / 프린터 수 를
 * 하루 가동 시간으로 나눠 일수를 구하고, 후가공·포장 버퍼일을 더한다.
 * 기종별 베드 크기·AMS 색 제약은 반영하지 않는 1차 근사치.
 */
public final class EtaCalculator {
    private EtaCalculator() {}

    public static LocalDate estimate(List<Integer> printerRemainingMin, long queuedMinutes, long newMinutes,
                                     double dailyPrintHours, int bufferDays, LocalDate today) {
        int printers = Math.max(1, printerRemainingMin.size());
        long running = printerRemainingMin.stream().mapToLong(Integer::longValue).sum();
        long total = running + queuedMinutes + newMinutes;
        double hoursPerPrinter = total / 60.0 / printers;
        long days = total == 0 ? 0 : (long) Math.ceil(hoursPerPrinter / Math.max(1.0, dailyPrintHours)) - 1;
        // 오늘 안에 끝나는 양이면 days = 0
        return today.plusDays(Math.max(0, days) + bufferDays);
    }

    /** 대기열 전체를 소화하는 데 걸리는 시간(시간 단위, 프린터 병렬 기준). */
    public static double queueHours(List<Integer> printerRemainingMin, long queuedMinutes) {
        int printers = Math.max(1, printerRemainingMin.size());
        long running = printerRemainingMin.stream().mapToLong(Integer::longValue).sum();
        return (running + queuedMinutes) / 60.0 / printers;
    }
}
