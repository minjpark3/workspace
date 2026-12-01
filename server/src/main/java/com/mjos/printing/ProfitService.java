package com.mjos.printing;

import com.mjos.config.MjosProperties;
import com.mjos.core.Fmt;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Service
public class ProfitService {

    public record Summary(long orders, BigDecimal sales, BigDecimal material, BigDecimal packaging, BigDecimal electricity,
                          BigDecimal shipping, BigDecimal platformFee, long printMinutes) {
        public BigDecimal net() {
            return sales.subtract(material).subtract(packaging).subtract(electricity).subtract(shipping).subtract(platformFee);
        }

        public BigDecimal perPrintHour() {
            if (printMinutes == 0) return BigDecimal.ZERO;
            return net().multiply(BigDecimal.valueOf(60)).divide(BigDecimal.valueOf(printMinutes), 0, java.math.RoundingMode.HALF_UP);
        }
    }

    private final JdbcClient jdbc;
    private final MjosProperties props;

    public ProfitService(JdbcClient jdbc, MjosProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public Summary between(OffsetDateTime from, OffsetDateTime to) {
        return jdbc.sql("""
                select count(*) as orders, coalesce(sum(sales_amount),0) as sales, coalesce(sum(material_cost),0) as material,
                       coalesce(sum(packaging_cost),0) as packaging, coalesce(sum(electricity_cost),0) as electricity,
                       coalesce(sum(shipping_cost),0) as shipping, coalesce(sum(platform_fee),0) as platform_fee,
                       coalesce(sum(print_minutes),0) as print_minutes
                from orders where status <> 'CANCELLED' and created_at >= ? and created_at < ?""")
                .params(from, to).query(Summary.class).single();
    }

    public Summary today() {
        LocalDate d = LocalDate.now(props.zoneId());
        return between(d.atStartOfDay(props.zoneId()).toOffsetDateTime(), d.plusDays(1).atStartOfDay(props.zoneId()).toOffsetDateTime());
    }

    public Summary thisMonth() {
        LocalDate first = LocalDate.now(props.zoneId()).withDayOfMonth(1);
        return between(first.atStartOfDay(props.zoneId()).toOffsetDateTime(), first.plusMonths(1).atStartOfDay(props.zoneId()).toOffsetDateTime());
    }

    public String text() {
        return "💰 수익 현황 (예상 원가 기준)\n\n" + block("오늘", today()) + "\n\n" + block("이번 달", thisMonth());
    }

    private static String block(String label, Summary s) {
        return "[" + label + "] 주문 " + s.orders() + "건\n"
                + "매출 " + Fmt.won(s.sales()) + "\n"
                + "- 필라멘트·부자재 " + Fmt.won(s.material()) + "\n"
                + "- 포장 " + Fmt.won(s.packaging()) + " · 전기 " + Fmt.won(s.electricity()) + "\n"
                + "- 배송 " + Fmt.won(s.shipping()) + " · 수수료 " + Fmt.won(s.platformFee()) + "\n"
                + "순이익 " + Fmt.won(s.net()) + " (출력 1시간당 " + Fmt.won(s.perPrintHour()) + ")";
    }
}
