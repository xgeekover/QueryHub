package com.queryhub.domain.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P1-12b AC1 (F1): 제한 시간(Q7), 최대 행 수와 fetchSize(사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」), SQL 검사, SQL 을
 * 보이지 않는 toString.
 */
class ReadOnlyQueryTest {

  /** toString 과 예외 메시지에 나오면 안 되는 SQL. */
  private static final String SENTINEL_SQL = "SELECT 'SENTINEL-sql-9b1c' FROM secret_table";

  @Test
  void defaultsAre30SecondsAThousandRowsAndFetchSize500() {
    ReadOnlyQuery query = ReadOnlyQuery.of("SELECT 1");

    assertThat(query.timeout()).isEqualTo(Duration.ofSeconds(30));
    assertThat(query.timeoutSeconds()).isEqualTo(30);
    assertThat(query.maxRows()).isEqualTo(1_000);
    assertThat(query.fetchSize()).isEqualTo(500);
    assertThat(ReadOnlyQuery.DEFAULT_TIMEOUT).isEqualTo(Duration.ofSeconds(30));
    assertThat(ReadOnlyQuery.MAX_TIMEOUT).isEqualTo(Duration.ofSeconds(300));
    assertThat(ReadOnlyQuery.MAX_TEXT_CHARS).isEqualTo(1_048_576);
    assertThat(ReadOnlyQuery.MAX_BINARY_BYTES).isEqualTo(1_048_576);
  }

  @Test
  void theTimeoutIsOneTo300SecondsAndSubSecondValuesRoundUp() {
    ReadOnlyQuery query = ReadOnlyQuery.of("SELECT 1");

    assertThat(query.withTimeout(Duration.ofSeconds(300)).timeoutSeconds()).isEqualTo(300);
    assertThat(query.withTimeout(Duration.ofSeconds(1)).timeoutSeconds()).isEqualTo(1);
    assertThat(query.withTimeout(Duration.ofMillis(1_200)).timeout())
        .isEqualTo(Duration.ofSeconds(2));
    assertThat(query.withTimeout(Duration.ofMillis(500)).timeoutSeconds()).isEqualTo(1);
    assertThat(query.withTimeout(Duration.ofNanos(299_999_999_999L)).timeoutSeconds())
        .isEqualTo(300);

    for (Duration refused :
        List.of(
            Duration.ofSeconds(301),
            Duration.ofMillis(300_001),
            Duration.ZERO,
            Duration.ofSeconds(-1),
            Duration.ofNanos(-1),
            Duration.ofSeconds(Long.MAX_VALUE))) {
      assertThatThrownBy(() -> query.withTimeout(refused))
          .as("%s", refused)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("조회 제한 시간은 1-300 초여야 한다.");
    }
    assertThatThrownBy(() -> new ReadOnlyQuery("SELECT 1", null, 1, 1))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ReadOnlyQuery.TIMEOUT_OUT_OF_RANGE);
  }

  @Test
  void maxRowsIsOneToAHundredThousand() {
    ReadOnlyQuery query = ReadOnlyQuery.of("SELECT 1");

    assertThat(query.withMaxRows(100_000).maxRows()).isEqualTo(100_000);
    assertThat(query.withMaxRows(1).maxRows()).isEqualTo(1);
    for (int refused : new int[] {100_001, 0, -1, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
      assertThatThrownBy(() -> query.withMaxRows(refused))
          .as("%d", refused)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("최대 행 수는 1-100000 이어야 한다.");
    }
  }

  @Test
  void fetchSizeIsOneToFiveThousand() {
    ReadOnlyQuery query = ReadOnlyQuery.of("SELECT 1");

    assertThat(query.withFetchSize(5_000).fetchSize()).isEqualTo(5_000);
    assertThat(query.withFetchSize(1).fetchSize()).isEqualTo(1);
    for (int refused : new int[] {5_001, 0, -1}) {
      assertThatThrownBy(() -> query.withFetchSize(refused))
          .as("%d", refused)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("fetchSize 는 1-5000 이어야 한다.");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\t\n", " "})
  void blankSqlIsRefused(String sql) {
    assertThatThrownBy(() -> ReadOnlyQuery.of(sql))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("조회 SQL 은 비어 있지 않아야 한다.");
  }

  @Test
  void nullSqlIsRefused() {
    assertThatThrownBy(() -> ReadOnlyQuery.of(null))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ReadOnlyQuery.SQL_REQUIRED);
  }

  /** P2-07a: 검사한 글로 바꾼 사본은 나머지 값을 지키고 같은 규칙을 다시 본다. */
  @Test
  void withSqlChangesOnlyTheSql() {
    ReadOnlyQuery query =
        ReadOnlyQuery.of("SELECT 1 -- c")
            .withTimeout(Duration.ofSeconds(9))
            .withMaxRows(7)
            .withFetchSize(3);

    assertThat(query.withSql("SELECT 1     "))
        .isEqualTo(new ReadOnlyQuery("SELECT 1     ", Duration.ofSeconds(9), 7, 3));
    assertThatThrownBy(() -> query.withSql(null))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ReadOnlyQuery.SQL_REQUIRED);
  }

  @Test
  void toStringShowsTheSqlLengthButNotTheSql() {
    ReadOnlyQuery query = ReadOnlyQuery.of(SENTINEL_SQL).withMaxRows(7);

    assertThat(query.toString())
        .doesNotContain("SENTINEL")
        .doesNotContain("secret_table")
        .contains("sqlLength=" + SENTINEL_SQL.length())
        .contains("maxRows=7");
    assertThat(String.valueOf(List.of(query))).doesNotContain("SENTINEL");
    assertThat(query.sql()).isEqualTo(SENTINEL_SQL);
  }

  @Test
  void refusalsNeverCarryTheSql() {
    ReadOnlyQuery query = ReadOnlyQuery.of(SENTINEL_SQL);
    for (Runnable refused :
        List.<Runnable>of(
            () -> query.withMaxRows(0),
            () -> query.withFetchSize(0),
            () -> query.withTimeout(Duration.ZERO))) {
      assertThatThrownBy(refused::run).message().doesNotContain("SENTINEL");
    }
  }
}
