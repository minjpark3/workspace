package com.mjos.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.core.approval.ApprovalHandler;
import com.mjos.core.approval.ApprovalService;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 승인 실행이 실패하면 작업이 바꾼 데이터까지 모두 되돌리고 상태는 '실패'로 남아야 한다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY,
        refresh = AutoConfigureEmbeddedDatabase.RefreshMode.AFTER_EACH_TEST_METHOD)
class ApprovalTransactionTest {

    @TestConfiguration
    static class Handlers {
        /** 데이터를 먼저 바꾼 뒤 실패하는 작업 */
        @Bean
        ApprovalHandler halfDoneThenFails(JdbcClient jdbc) {
            return new ApprovalHandler() {
                public String actionType() { return "TEST_FAILS"; }
                public String execute(JsonNode p) {
                    jdbc.sql("insert into kv_store(key, value) values ('side-effect', 'written')").update();
                    throw new IllegalStateException("외부 오류");
                }
            };
        }

        @Bean
        ApprovalHandler succeeds(JdbcClient jdbc) {
            return new ApprovalHandler() {
                public String actionType() { return "TEST_OK"; }
                public String execute(JsonNode p) {
                    jdbc.sql("insert into kv_store(key, value) values ('ok', 'written')").update();
                    return "완료";
                }
            };
        }
    }

    @Autowired ApprovalService approvals;
    @Autowired KeyValueStore kv;

    private String status(long id) {
        return approvals.get(id).status();
    }

    @Test
    void failedExecutionRollsBackItsChangesAndIsMarkedFailed() {
        long id = approvals.request(Domain.CORE, "TEST_FAILS", "실패하는 작업", Map.of(), Duration.ofHours(1));

        String msg = approvals.decide(id, ApprovalService.Decision.APPROVE);

        assertThat(msg).contains("실행 실패");
        assertThat(kv.get("side-effect")).isEmpty();       // 작업이 쓴 데이터도 되돌려짐
        assertThat(status(id)).isEqualTo("FAILED");         // '승인됨'으로 남지 않음
        // 실패한 요청은 다시 눌러도 실행되지 않는다
        assertThat(approvals.decide(id, ApprovalService.Decision.APPROVE)).contains("이미 처리됨");
    }

    @Test
    void successfulExecutionCommitsChangeAndStatusTogether() {
        long id = approvals.request(Domain.CORE, "TEST_OK", "성공하는 작업", Map.of(), Duration.ofHours(1));
        assertThat(approvals.decide(id, ApprovalService.Decision.APPROVE)).contains("실행 완료");
        assertThat(kv.get("ok")).contains("written");
        assertThat(status(id)).isEqualTo("EXECUTED");
        assertThat(approvals.decide(id, ApprovalService.Decision.APPROVE)).contains("이미 처리됨");
    }
}
