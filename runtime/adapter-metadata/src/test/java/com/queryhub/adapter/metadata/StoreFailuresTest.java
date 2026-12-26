package com.queryhub.adapter.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

/** 저장소 구현이 함께 쓰는 실패의 분류. 실제 저장소에서의 BUSY 와 FAILED 는 저장소마다의 시험이 본다. */
class StoreFailuresTest {

  @Test
  void busyIsFoundAnywhereInTheCauseChainByThePrimaryResultCode() {
    SQLException busy = new SQLException("[SQLITE_BUSY] The database file is locked", null, 5);
    SQLException busySnapshot = new SQLException("[SQLITE_BUSY_SNAPSHOT]", null, 517);
    SQLException locked = new SQLException("[SQLITE_LOCKED]", null, 6);
    SQLException constraint = new SQLException("[SQLITE_CONSTRAINT]", null, 19);

    assertThat(StoreFailures.isBusy(new UncategorizedSQLException("x", "sql", busy))).isTrue();
    assertThat(
            StoreFailures.isBusy(
                new CannotCreateTransactionException("Could not open JDBC Connection", busy)))
        .isTrue();
    assertThat(
            StoreFailures.isBusy(
                new TransactionSystemException(
                    "commit", new IllegalStateException("wrapped", busySnapshot))))
        .isTrue();
    assertThat(StoreFailures.isBusy(new UncategorizedSQLException("x", "sql", locked))).isFalse();
    assertThat(StoreFailures.isBusy(new DataIntegrityViolationException("unique", constraint)))
        .isFalse();
    assertThat(
            StoreFailures.isBusy(
                new CannotCreateTransactionException("pool timeout", new SQLException("timeout"))))
        .isFalse();

    IllegalStateException first = new IllegalStateException("a");
    IllegalStateException second = new IllegalStateException("b", first);
    first.initCause(second);
    assertThat(StoreFailures.isBusy(first)).as("순환하는 원인 사슬도 끝난다").isFalse();
  }
}
