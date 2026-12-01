package com.mjos.core;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** 같은 주문·문의·이벤트가 두 번 들어와도 한 번만 처리되도록 키를 선점한다. */
@Component
public class Idempotency {

    private final JdbcClient jdbc;

    public Idempotency(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 처음 보는 키면 true. 호출하는 트랜잭션 안에서 실행해야 처리 실패 시 함께 롤백된다. */
    public boolean claim(String key, String source) {
        int n = jdbc.sql("insert into inbound_events(idempotency_key, source) values (?, ?) on conflict do nothing")
                .params(key, source).update();
        return n == 1;
    }

    public void attachResult(String key, String ref) {
        jdbc.sql("update inbound_events set result_ref = ? where idempotency_key = ?").params(ref, key).update();
    }

    public Optional<String> resultOf(String key) {
        return jdbc.sql("select result_ref from inbound_events where idempotency_key = ?")
                .param(key).query(String.class).optional();
    }
}
