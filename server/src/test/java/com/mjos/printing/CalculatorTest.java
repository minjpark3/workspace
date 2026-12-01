package com.mjos.printing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CalculatorTest {

    private final LocalDate today = LocalDate.of(2026, 12, 1);

    @Test
    void emptyQueueShipsAfterBufferOnly() {
        assertThat(EtaCalculator.estimate(List.of(0, 0, 0), 0, 0, 16, 1, today)).isEqualTo(today.plusDays(1));
    }

    @Test
    void workFittingInOneDayStaysToday() {
        // 3대 × 16시간 = 48시간 용량, 일감 30시간
        assertThat(EtaCalculator.estimate(List.of(60, 0, 0), 1200, 540, 16, 1, today)).isEqualTo(today.plusDays(1));
    }

    @Test
    void largeQueueSpillsIntoLaterDays() {
        // 총 100시간 / 3대 = 33.3시간 → 16시간/일 기준 3일째
        assertThat(EtaCalculator.estimate(List.of(0, 0, 0), 5400, 600, 16, 1, today)).isEqualTo(today.plusDays(3));
    }

    @Test
    void costIncludesLossFactorOnlyForFilament() {
        var item = new CostCalculator.ItemSpec(10, 30, new BigDecimal("300"), new BigDecimal("1.10"), List.of(
                new CostCalculator.BomLine(new BigDecimal("20"), true, new BigDecimal("25")),   // 20g × 25원
                new CostCalculator.BomLine(new BigDecimal("1"), false, new BigDecimal("400")))); // 스위치 400원
        var r = CostCalculator.estimate(List.of(item), new BigDecimal("100000"), new BigDecimal("3000"), 0.055, 150, 150);
        assertThat(r.material()).isEqualByComparingTo("9500");   // 20*10*1.1*25 = 5500 + 4000
        assertThat(r.packaging()).isEqualByComparingTo("3000");
        assertThat(r.platformFee()).isEqualByComparingTo("5500");
        assertThat(r.printMinutes()).isEqualTo(300);
        assertThat(r.electricity()).isEqualByComparingTo("113"); // 5h × 0.15kW × 150원 = 112.5
        assertThat(r.net()).isEqualByComparingTo("78887");
    }
}
