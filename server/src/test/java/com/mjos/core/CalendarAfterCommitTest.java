package com.mjos.core;

import com.mjos.core.calendar.CalendarGateway;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** 캘린더(외부 API)는 DB 트랜잭션이 커밋된 뒤에만 호출되어야 한다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY,
        refresh = AutoConfigureEmbeddedDatabase.RefreshMode.AFTER_EACH_TEST_METHOD)
class CalendarAfterCommitTest {

    @MockitoBean CalendarGateway calendar;
    @Autowired TaskScheduleService tasks;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void enableCalendar() {
        when(calendar.enabled()).thenReturn(true);
        when(calendar.create(any())).thenReturn(Optional.of("evt-1"));
    }

    @Test
    void rolledBackTransactionNeverTouchesCalendar() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            tasks.upsertForRef(Domain.PRINTING, "ORDER", 1, "출고 마감", null, null, LocalDate.now().plusDays(2), 2);
            throw new IllegalStateException("주문 저장 중 오류");
        })).isInstanceOf(IllegalStateException.class);

        verify(calendar, never()).create(any());
        assertThat(jdbc.sql("select count(*) from tasks_schedules").query(Long.class).single()).isZero();
    }

    @Test
    void committedTransactionCreatesEventOnceAndStoresItsId() {
        tx.executeWithoutResult(s -> {
            tasks.upsertForRef(Domain.PRINTING, "ORDER", 1, "출고 마감", null, null, LocalDate.now().plusDays(2), 2);
            verify(calendar, never()).create(any());   // 커밋 전에는 아직 호출 안 됨
        });
        verify(calendar, times(1)).create(any());
        assertThat(jdbc.sql("select calendar_event_id from tasks_schedules").query(String.class).single()).isEqualTo("evt-1");

        // 취소하면 커밋 후 캘린더에서도 지운다
        tx.executeWithoutResult(s -> tasks.closeForRef("ORDER", 1, true));
        verify(calendar).delete(eq("evt-1"));
    }
}
