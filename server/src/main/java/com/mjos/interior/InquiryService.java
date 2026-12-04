package com.mjos.interior;

import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * 인테리어 문의 확인. 문의 원본은 홈페이지 DB, MJ OS 는 "확인 일정"만 가진다.
 * 홈 화면이 자주 부르므로 홈페이지 응답을 잠깐(20초) 기억한다. 연락 완료·일정 변경 후에는 바로 다시 읽는다.
 */
@Service
public class InquiryService {

    /** 화면에 보낼 문의 한 건 = 홈페이지 문의 + MJ OS 확인 일정 */
    public record Inquiry(long id, String name, String company, String phone, String email, String spaceType, String size,
                          String source, String message, OffsetDateTime receivedAt, boolean contacted,
                          OffsetDateTime contactedAt, OffsetDateTime checkAt) {}

    /** connected=false 면 error 에 이유 (홈페이지 꺼짐·설정 없음) */
    public record Inbox(boolean connected, String error, List<Inquiry> open, List<Inquiry> recentDone) {}

    private static final Duration CACHE = Duration.ofSeconds(20);

    private final SiteClient site;
    private final JdbcClient jdbc;
    private final MjosProperties props;
    private volatile List<SiteClient.Quote> cached;
    private volatile Instant cachedAt = Instant.EPOCH;

    public InquiryService(SiteClient site, JdbcClient jdbc, MjosProperties props) {
        this.site = site;
        this.jdbc = jdbc;
        this.props = props;
    }

    public Inbox inbox() {
        List<SiteClient.Quote> quotes;
        try {
            quotes = quotes();
        } catch (SiteClient.SiteDown e) {
            return new Inbox(false, e.getMessage(), List.of(), List.of());
        }
        Map<Long, OffsetDateTime> checks = checks();
        List<Inquiry> all = quotes.stream().map(q -> of(q, checks.get(q.id()))).toList();
        List<Inquiry> open = all.stream().filter(i -> !i.contacted())
                .sorted(Comparator.comparing(Inquiry::receivedAt, Comparator.nullsLast(Comparator.reverseOrder()))).toList();
        List<Inquiry> done = all.stream().filter(Inquiry::contacted)
                .sorted(Comparator.comparing(Inquiry::contactedAt, Comparator.nullsLast(Comparator.reverseOrder()))).limit(10).toList();
        return new Inbox(true, null, open, done);
    }

    public void setContacted(long quoteId, boolean contacted) {
        try {
            site.setContacted(quoteId, contacted);
        } catch (SiteClient.SiteDown e) {
            throw new BusinessException(e.getMessage());
        }
        if (contacted) jdbc.sql("delete from interior_checks where quote_id = ?").param(quoteId).update();
        cachedAt = Instant.EPOCH;
    }

    /** 문의 번호 → 확인 일정 (MJ OS 에 저장된 것만, 홈페이지가 꺼져 있어도 읽힘) */
    public Map<Long, OffsetDateTime> checks() {
        Map<Long, OffsetDateTime> checks = new HashMap<>();
        jdbc.sql("select quote_id, check_at from interior_checks")
                .query((rs, n) -> Map.entry(rs.getLong(1), rs.getObject(2, OffsetDateTime.class))).list()
                .forEach(e -> checks.put(e.getKey(), e.getValue()));
        return checks;
    }

    /** 확인 일정 잡기·바꾸기 */
    public void schedule(long quoteId, OffsetDateTime at) {
        if (at == null) throw new BusinessException("날짜와 시간을 골라주세요");
        jdbc.sql("""
                insert into interior_checks(quote_id, check_at) values (?, ?)
                on conflict (quote_id) do update set check_at = excluded.check_at, updated_at = now()""")
                .params(quoteId, at).update();
    }

    public void clearSchedule(long quoteId) {
        jdbc.sql("delete from interior_checks where quote_id = ?").param(quoteId).update();
    }

    // ------------------------------------------------------------ 내부
    private List<SiteClient.Quote> quotes() {
        if (cached != null && Instant.now().isBefore(cachedAt.plus(CACHE))) return cached;
        List<SiteClient.Quote> q = site.quotes();
        cached = q;
        cachedAt = Instant.now();
        return q;
    }

    private Inquiry of(SiteClient.Quote q, OffsetDateTime checkAt) {
        return new Inquiry(q.id(), q.name(), q.company(), q.phone(), q.email(), q.spaceType(), q.size(), q.source(), q.message(),
                at(q.receivedAt()), q.contacted(), at(q.contactedAt()), checkAt);
    }

    /** 홈페이지는 서울 시각(LocalDateTime)으로 준다 */
    private OffsetDateTime at(java.time.LocalDateTime t) {
        return t == null ? null : t.atZone(props.zoneId()).toOffsetDateTime();
    }
}
