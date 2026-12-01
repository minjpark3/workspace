package com.mjos.core;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class KeyValueStore {

    private final JdbcClient jdbc;

    public KeyValueStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> get(String key) {
        return jdbc.sql("select value from kv_store where key = ?").param(key).query(String.class).optional();
    }

    public void put(String key, String value) {
        jdbc.sql("""
                insert into kv_store(key, value, updated_at) values (?, ?, now())
                on conflict (key) do update set value = excluded.value, updated_at = now()
                """).params(key, value).update();
    }
}
