package com.queryhub.domain.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P1-12b AC1 (F1): 칸 값의 사본, 자르기, 고정 메시지, 값을 보이지 않는 toString. 열 정보의 이름 다듬기와 결과 요약의 검사. */
class QueryValueTest {

  private static final String SENTINEL = "SENTINEL-value-41d2";

  @Test
  void binaryKeepsADefensiveCopyInAndOut() {
    byte[] input = {1, 2, 3};
    QueryValue.Binary binary = new QueryValue.Binary(input, false);

    input[0] = 9;
    assertThat(binary.value()).containsExactly(1, 2, 3);
    byte[] out = binary.value();
    out[1] = 9;
    assertThat(binary.value()).containsExactly(1, 2, 3);
    assertThat(binary.value()).isNotSameAs(binary.value());
    assertThat(binary.length()).isEqualTo(3);
    assertThat(binary).isEqualTo(new QueryValue.Binary(new byte[] {1, 2, 3}, false));
    assertThat(binary).hasSameHashCodeAs(new QueryValue.Binary(new byte[] {1, 2, 3}, false));
    assertThat(binary).isNotEqualTo(new QueryValue.Binary(new byte[] {1, 2, 3}, true));
  }

  @Test
  void binaryOfCutsAtTheLimitAndCopies() {
    byte[] input = {1, 2, 3, 4};

    QueryValue.Binary cut = QueryValue.Binary.of(input, 3);
    assertThat(cut.value()).containsExactly(1, 2, 3);
    assertThat(cut.truncated()).isTrue();
    QueryValue.Binary whole = QueryValue.Binary.of(input, 4);
    assertThat(whole.truncated()).isFalse();
    input[0] = 9;
    assertThat(whole.value()).containsExactly(1, 2, 3, 4);
    assertThatThrownBy(() -> QueryValue.Binary.of(input, 0))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("칸 한도는 1 이상이어야 한다.");
  }

  @Test
  void textOfCutsAtTheLimitWithoutSplittingASurrogatePair() {
    assertThat(QueryValue.Text.of("abc", 3)).isEqualTo(new QueryValue.Text("abc", false));
    assertThat(QueryValue.Text.of("abcd", 3)).isEqualTo(new QueryValue.Text("abc", true));
    String emoji = "ab😀c";
    assertThat(QueryValue.Text.of(emoji, 3)).isEqualTo(new QueryValue.Text("ab", true));
    assertThat(QueryValue.Text.of(emoji, 4)).isEqualTo(new QueryValue.Text("ab😀", true));
    assertThatThrownBy(() -> QueryValue.Text.of("a", 0))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(QueryValue.LIMIT_OUT_OF_RANGE);
  }

  @Test
  void textAtTheRealCellLimit() {
    String atLimit = "x".repeat(ReadOnlyQuery.MAX_TEXT_CHARS);

    assertThat(QueryValue.Text.of(atLimit, ReadOnlyQuery.MAX_TEXT_CHARS).truncated()).isFalse();
    QueryValue.Text over = QueryValue.Text.of(atLimit + "y", ReadOnlyQuery.MAX_TEXT_CHARS);
    assertThat(over.truncated()).isTrue();
    assertThat(over.value()).hasSize(1_048_576);
  }

  @Test
  void noToStringShowsTheValue() {
    List<QueryValue> values =
        List.of(
            QueryValue.NULL,
            new QueryValue.Bool(true),
            new QueryValue.Integer(424242),
            new QueryValue.Decimal(new BigDecimal("424242.5")),
            new QueryValue.Double(424242.25),
            new QueryValue.Text(SENTINEL, false),
            new QueryValue.Binary(SENTINEL.getBytes(java.nio.charset.StandardCharsets.UTF_8), true),
            new QueryValue.Date(LocalDate.of(2026, 12, 9)),
            new QueryValue.Time(LocalTime.of(4, 24, 42)),
            new QueryValue.TimeTz(OffsetTime.of(4, 24, 42, 0, ZoneOffset.ofHours(9))),
            new QueryValue.Timestamp(LocalDateTime.of(2026, 12, 9, 4, 24, 42)),
            new QueryValue.TimestampTz(
                OffsetDateTime.of(2026, 12, 9, 4, 24, 42, 0, ZoneOffset.UTC)));

    assertThat(values)
        .allSatisfy(
            value ->
                assertThat(value.toString())
                    .startsWith("QueryValue.")
                    .doesNotContain(SENTINEL)
                    .doesNotContain("4242")
                    .doesNotContain("2026"));
    assertThat(new QueryValue.Text(SENTINEL, true).toString())
        .isEqualTo("QueryValue.Text[length=" + SENTINEL.length() + ", truncated=true]");
  }

  @Test
  void nullIsOneValueAndValuesRefuseNull() {
    assertThat(QueryValue.NULL).isEqualTo(new QueryValue.Null());
    assertThatThrownBy(() -> new QueryValue.Text(null, false))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("value");
    assertThatThrownBy(() -> new QueryValue.Binary(null, false))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new QueryValue.Decimal(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new QueryValue.Date(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new QueryValue.TimestampTz(null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void unsupportedAndColumnInfoCleanDriverNames() {
    String dirty = "XML\u0000TYPE\n" + "y".repeat(200);

    assertThat(new QueryValue.Unsupported(dirty).typeName())
        .startsWith("XMLTYPE")
        .hasSize(ColumnInfo.MAX_NAME_LENGTH)
        .doesNotContain("\u0000", "\n");
    assertThat(new QueryValue.Unsupported(null).typeName()).isEmpty();

    ColumnInfo column = new ColumnInfo(1, "na\u001bme", 12, dirty, ValueKind.TEXT, 10, 0);
    assertThat(column.label()).isEqualTo("name");
    assertThat(column.typeName()).hasSize(128).startsWith("XMLTYPE");
    assertThat(column.supported()).isTrue();
    assertThat(new ColumnInfo(2, null, 1111, null, ValueKind.UNSUPPORTED, 0, 0).supported())
        .isFalse();
    String emoji = "😀".repeat(130);
    assertThat(new ColumnInfo(1, emoji, 12, "t", ValueKind.TEXT, 0, 0).label())
        .hasSize(256)
        .isEqualTo("😀".repeat(128));
    assertThatThrownBy(() -> new ColumnInfo(0, "a", 12, "t", ValueKind.TEXT, 0, 0))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("열 번호는 1 이상이어야 한다.");
    assertThatThrownBy(() -> new ColumnInfo(1, "a", 12, "t", null, 0, 0))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void summaryRefusesNegativeValues() {
    QueryResultSummary summary = new QueryResultSummary(3, true, java.time.Duration.ofMillis(5));
    assertThat(summary.rowCount()).isEqualTo(3);
    assertThat(summary.truncated()).isTrue();
    assertThatThrownBy(() -> new QueryResultSummary(-1, false, java.time.Duration.ZERO))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("행 수는 음수가 아니어야 한다.");
    assertThatThrownBy(() -> new QueryResultSummary(0, false, java.time.Duration.ofNanos(-1)))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage("걸린 시간은 음수가 아니어야 한다.");
    assertThatThrownBy(() -> new QueryResultSummary(0, false, null))
        .isInstanceOf(NullPointerException.class);
  }
}
