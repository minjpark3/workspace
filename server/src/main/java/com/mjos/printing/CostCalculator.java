package com.mjos.printing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** 주문 1건의 원가·순이익 추정. 순수 함수라 단위 테스트로 검증한다. */
public final class CostCalculator {
    private CostCalculator() {}

    public record BomLine(BigDecimal qtyPerUnit, boolean filament, BigDecimal unitCost) {}

    public record ItemSpec(int quantity, int printMinutesPerUnit, BigDecimal packagingCostPerUnit,
                           BigDecimal lossFactor, List<BomLine> bom) {}

    public record Result(BigDecimal sales, BigDecimal material, BigDecimal packaging, BigDecimal electricity,
                         BigDecimal platformFee, BigDecimal shipping, int printMinutes) {
        public BigDecimal net() {
            return sales.subtract(material).subtract(packaging).subtract(electricity).subtract(platformFee).subtract(shipping);
        }
    }

    public static Result estimate(List<ItemSpec> items, BigDecimal sales, BigDecimal shipping,
                                  double feeRate, double avgWatts, double krwPerKwh) {
        BigDecimal material = BigDecimal.ZERO;
        BigDecimal packaging = BigDecimal.ZERO;
        int minutes = 0;
        for (ItemSpec it : items) {
            BigDecimal q = BigDecimal.valueOf(it.quantity());
            for (BomLine l : it.bom()) {
                BigDecimal factor = l.filament() ? it.lossFactor() : BigDecimal.ONE;
                material = material.add(l.qtyPerUnit().multiply(q).multiply(factor).multiply(l.unitCost()));
            }
            packaging = packaging.add(it.packagingCostPerUnit().multiply(q));
            minutes += it.printMinutesPerUnit() * it.quantity();
        }
        BigDecimal electricity = BigDecimal.valueOf(minutes / 60.0 * avgWatts / 1000.0 * krwPerKwh);
        BigDecimal fee = sales.multiply(BigDecimal.valueOf(feeRate));
        return new Result(round(sales), round(material), round(packaging), round(electricity), round(fee), round(shipping), minutes);
    }

    private static BigDecimal round(BigDecimal v) {
        return v.setScale(0, RoundingMode.HALF_UP);
    }
}
