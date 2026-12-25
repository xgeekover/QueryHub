package com.queryhub.domain.sqldefinition;

import static com.queryhub.domain.sqldefinition.ParameterDataType.BOOLEAN;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DATE;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DATETIME;
import static com.queryhub.domain.sqldefinition.ParameterDataType.DECIMAL;
import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static com.queryhub.domain.sqldefinition.ParameterDataType.LONG;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static com.queryhub.domain.sqldefinition.ParameterDataType.TIME;
import static com.queryhub.domain.sqldefinition.ParameterDataType.TIMESTAMP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** P2-06a AC05 (사람의 결정 R4): 데이터 형식 아홉이 받는 글과 받지 않는 글, 값의 순서와 같음. */
class ParameterDataTypeTest {

  private static final String DIGITS_64 = "1234567890".repeat(6) + "1234";

  private static Arguments valid(ParameterDataType type, String text, Object value) {
    return Arguments.of(type, text, value);
  }

  static List<Arguments> validTexts() {
    return List.of(
        valid(STRING, "", ""),
        valid(STRING, " a b ", " a b "),
        valid(STRING, "null", "null"),
        valid(STRING, "\t\r\n\u0001\u007F", "\t\r\n\u0001\u007F"),
        valid(STRING, "한글 \uD83D\uDE00 \u200B", "한글 \uD83D\uDE00 \u200B"),
        valid(STRING, "e\u0301", "e\u0301"),
        valid(INTEGER, "0", 0),
        valid(INTEGER, "-0", 0),
        valid(INTEGER, "7", 7),
        valid(INTEGER, "2147483647", Integer.MAX_VALUE),
        valid(INTEGER, "-2147483648", Integer.MIN_VALUE),
        valid(LONG, "0", 0L),
        valid(LONG, "2147483648", 2_147_483_648L),
        valid(LONG, "9223372036854775807", Long.MAX_VALUE),
        valid(LONG, "-9223372036854775808", Long.MIN_VALUE),
        valid(DECIMAL, "0", new BigDecimal("0")),
        valid(DECIMAL, "-0.00", new BigDecimal("0.00")),
        valid(DECIMAL, "1.50", new BigDecimal("1.50")),
        valid(DECIMAL, "-12.5", new BigDecimal("-12.5")),
        valid(DECIMAL, "1" + DIGITS_64, new BigDecimal("1" + DIGITS_64)),
        valid(DECIMAL, "-0." + DIGITS_64, new BigDecimal("-0." + DIGITS_64)),
        valid(DECIMAL, "0." + "0".repeat(63) + "1", BigDecimal.valueOf(1, 64)),
        valid(BOOLEAN, "true", true),
        valid(BOOLEAN, "false", false),
        valid(DATE, "2026-12-25", LocalDate.of(2026, 12, 25)),
        valid(DATE, "0001-01-01", LocalDate.of(1, 1, 1)),
        valid(DATE, "9999-12-31", LocalDate.of(9999, 12, 31)),
        valid(DATE, "2024-02-29", LocalDate.of(2024, 2, 29)),
        valid(DATE, "2000-02-29", LocalDate.of(2000, 2, 29)),
        valid(TIME, "00:00", LocalTime.MIDNIGHT),
        valid(TIME, "10:15", LocalTime.of(10, 15)),
        valid(TIME, "10:15:30", LocalTime.of(10, 15, 30)),
        valid(TIME, "10:15:30.5", LocalTime.of(10, 15, 30, 500_000_000)),
        valid(TIME, "10:15:30.000000001", LocalTime.of(10, 15, 30, 1)),
        valid(TIME, "23:59:59.999999999", LocalTime.MAX),
        valid(DATETIME, "2026-12-25T10:15", LocalDateTime.of(2026, 12, 25, 10, 15)),
        valid(DATETIME, "2026-12-25T10:15:30", LocalDateTime.of(2026, 12, 25, 10, 15, 30)),
        valid(DATETIME, "0001-01-01T00:00", LocalDateTime.of(1, 1, 1, 0, 0)),
        valid(
            DATETIME,
            "9999-12-31T23:59:59.999999999",
            LocalDateTime.of(LocalDate.of(9999, 12, 31), LocalTime.MAX)),
        valid(TIMESTAMP, "2026-12-25T10:15Z", timestamp(0)),
        valid(TIMESTAMP, "2026-12-25T10:15:00.000Z", timestamp(0)),
        valid(TIMESTAMP, "2026-12-25T10:15+00:00", timestamp(0)),
        valid(TIMESTAMP, "2026-12-25T10:15:00+09:00", timestamp(9 * 60)),
        valid(TIMESTAMP, "2026-12-25T10:15-03:30", timestamp(-(3 * 60 + 30))),
        valid(TIMESTAMP, "2026-12-25T10:15+13:59", timestamp(13 * 60 + 59)),
        valid(TIMESTAMP, "2026-12-25T10:15+14:00", timestamp(14 * 60)),
        valid(TIMESTAMP, "2026-12-25T10:15-14:00", timestamp(-14 * 60)));
  }

  private static OffsetDateTime timestamp(int offsetMinutes) {
    return OffsetDateTime.of(
        LocalDateTime.of(2026, 12, 25, 10, 15), ZoneOffset.ofTotalSeconds(offsetMinutes * 60));
  }

  static List<Arguments> invalidTexts() {
    List<Arguments> all = new ArrayList<>();
    // NUL 과 짝이 맞지 않는 서로게이트
    add(
        all,
        STRING,
        "\u0000",
        "a\u0000b",
        "\uD83D",
        "a\uDE00",
        "\uDE00\uD83D",
        "\uD83D\uD83D\uDE00");
    for (ParameterDataType type : List.of(INTEGER, LONG, DECIMAL)) {
      add(all, type, "", "-", "+1", "--1", " 1", "1 ", "1\n", "007", "-01", "00", "1_000", "1,000");
      add(
          all,
          type,
          "0x10",
          "1L",
          "1f",
          "NaN",
          "Infinity",
          "\u22121",
          "1e3",
          "1E0",
          "true",
          "null");
      // 다른 유니코드 숫자: 아랍, 데바나가리, 전각, 수학용 (보조 평면)
      add(all, type, "\u0661", "1\u0662", "\u0967", "\uFF11", "1\uFF10", "\uD835\uDFCF");
    }
    for (ParameterDataType type : List.of(INTEGER, LONG)) {
      add(all, type, "1.0", "1.", ".5", "9".repeat(5_000));
    }
    add(all, INTEGER, "2147483648", "-2147483649", "4294967296", "9223372036854775807");
    add(all, LONG, "9223372036854775808", "-9223372036854775809", "9999999999999999999");
    add(all, LONG, "18446744073709551616", "-18446744073709551615");
    add(all, DECIMAL, ".5", "5.", "-.5", "1.2.3", "1.-2", "01.5", "1,5", "1.\u0665");
    add(all, DECIMAL, "1E999999999", "1E-999999999", "1.5e2", "1e", "0E0");
    add(
        all,
        DECIMAL,
        "12" + DIGITS_64,
        "-12" + DIGITS_64,
        "0.1" + DIGITS_64,
        "0." + "0".repeat(65));
    add(all, DECIMAL, "1." + DIGITS_64 + "0", "9".repeat(100_000));
    add(
        all, BOOLEAN, "", "TRUE", "True", "tRue", "FALSE", "1", "0", "yes", "Y", "t", " true",
        "true ");
    add(all, BOOLEAN, "true\n", "truefalse", "null", "참");
    // 해: 네 자리, 0001-9999
    add(all, DATE, "0000-01-01", "-0001-01-01", "+2026-12-25", "+10000-01-01", "10000-01-01");
    add(all, DATE, "26-12-25", "226-12-25");
    // 없는 달과 날
    add(
        all,
        DATE,
        "2026-00-10",
        "2026-13-01",
        "2026-01-00",
        "2026-01-32",
        "2026-04-31",
        "2026-06-31");
    add(all, DATE, "2026-02-29", "2024-02-30", "1900-02-29", "2100-02-29", "2026-02-31");
    // 다른 모양
    add(all, DATE, "", "2026-1-5", "20261225", "2026/12/25", "2026-12", "2026-360", "2026-W52-5");
    add(all, DATE, " 2026-12-25", "2026-12-25 ", "2026-12-25\n", "2026-12-25Z", "2026-12-25+09:00");
    add(
        all,
        DATE,
        "2026-12-25T00:00",
        "202\u0666-12-25",
        "2026-12-2\uFF15",
        "2026\u201012\u201025");
    // 24:00, 60 분, 윤초, 소수의 자리
    add(all, TIME, "24:00", "24:00:00", "25:00", "10:60", "23:59:60", "10:15:61", "10:15:30.");
    add(
        all,
        TIME,
        "10:15:30.0000000001",
        "10:15:30,5",
        "10:15.5",
        "10:15:",
        "10:15:3",
        "9:15",
        "10");
    add(all, TIME, "", "1015", "101530", "T10:15", "10:15Z", "10:15+09:00", "10:15 ", "10:15\n");
    add(all, TIME, "10:15 PM", "-10:15", "1\u0660:15", "10:15:30.\u0665", "2026-12-25T10:15");
    // R4: 오프셋이 있는 DATETIME
    add(all, DATETIME, "2026-12-25T10:15:30Z", "2026-12-25T10:15Z", "2026-12-25T10:15:30+09:00");
    add(all, DATETIME, "2026-12-25T10:15-03:30", "2026-12-25T10:15:30+00:00");
    add(all, DATETIME, "2026-12-25T10:15:30[Asia/Seoul]", "2026-12-25T10:15:30+09:00[Asia/Seoul]");
    add(
        all,
        DATETIME,
        "2026-12-25",
        "2026-12-25T",
        "10:15",
        "2026-12-25 10:15",
        "2026-12-25t10:15");
    add(all, DATETIME, "2026-12-25T10", "2026-12-25T24:00", "2026-12-25T23:59:60", "20261225T1015");
    add(all, DATETIME, "2026-02-29T10:15", "0000-12-25T10:15", "10000-01-01T00:00", "");
    add(
        all,
        DATETIME,
        "2026-12-25T10:15:30.1234567890",
        " 2026-12-25T10:15",
        "2026-12-25T1\u0660:15");
    // R4: 오프셋이 없는 TIMESTAMP
    add(all, TIMESTAMP, "2026-12-25T10:15:30", "2026-12-25T10:15", "2026-12-25T10:15:30.5");
    add(
        all,
        TIMESTAMP,
        "2026-12-25",
        "2026-12-25Z",
        "10:15Z",
        "",
        "2026-12-25 10:15Z",
        "2026-12-25t10:15Z");
    add(all, TIMESTAMP, "2026-12-25T10:15z", "2026-12-25T10:15+09", "2026-12-25T10:15+0900");
    add(
        all,
        TIMESTAMP,
        "2026-12-25T10:15+9:00",
        "2026-12-25T10:15+09:00:00",
        "2026-12-25T10:15 +09:00");
    add(
        all,
        TIMESTAMP,
        "2026-12-25T10:15-00:00",
        "2026-12-25T10:15+14:01",
        "2026-12-25T10:15-14:01");
    add(
        all,
        TIMESTAMP,
        "2026-12-25T10:15+15:00",
        "2026-12-25T10:15+18:00",
        "2026-12-25T10:15+09:60");
    add(all, TIMESTAMP, "2026-12-25T10:15+99:99", "2026-12-25T10:15\u221203:00");
    add(all, TIMESTAMP, "2026-12-25T10:15+09:00[Asia/Seoul]", "2026-12-25T10:15[Asia/Seoul]");
    add(all, TIMESTAMP, "2026-12-25T10:15Z[UTC]", "2026-12-25T10:15UTC", "2026-12-25T10:15GMT");
    add(all, TIMESTAMP, "2026-12-25T24:00Z", "2026-12-25T23:59:60Z", "2026-02-29T10:15Z");
    add(
        all,
        TIMESTAMP,
        "0000-12-25T10:15Z",
        "10000-01-01T00:00Z",
        "2026-12-25T10:15Z ",
        "1798193700");
    add(all, TIMESTAMP, "2026-12-25T10:15:30.1234567890Z", "2026-12-25T10:15+0\u0669:00");
    return all;
  }

  private static void add(List<Arguments> all, ParameterDataType type, String... texts) {
    for (String text : texts) {
      all.add(Arguments.of(type, text));
    }
  }

  @Test
  void theNineTypesAndTheirOrderAreFixed() {
    assertThat(ParameterDataType.values())
        .containsExactly(STRING, INTEGER, LONG, DECIMAL, BOOLEAN, DATE, TIME, DATETIME, TIMESTAMP);
  }

  @ParameterizedTest
  @MethodSource("validTexts")
  void aValidTextIsReadAsOneJavaValue(ParameterDataType type, String text, Object value) {
    assertThat(type.parse(text)).contains(value);
    assertThat(type.parse(text).orElseThrow()).isExactlyInstanceOf(type.valueType());
    assertThat(type.accepts(text)).isTrue();
  }

  @ParameterizedTest
  @MethodSource("invalidTexts")
  void anInvalidTextIsAnEmptyResultAndNoException(ParameterDataType type, String text) {
    assertThat(type.parse(text)).isEmpty();
    assertThat(type.accepts(text)).isFalse();
  }

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void everyTypeHasValidAndInvalidTexts(ParameterDataType type) {
    assertThat(validTexts()).anyMatch(arguments -> arguments.get()[0] == type);
    assertThat(invalidTexts()).anyMatch(arguments -> arguments.get()[0] == type);
  }

  /** 숫자의 상한은 쓴 숫자를 모두 센다. 그래서 값을 펼친 글은 받은 글보다 길지 않다. */
  @Test
  void aDecimalNeverExpandsBeyondItsText() {
    validTexts().stream()
        .filter(arguments -> arguments.get()[0] == DECIMAL)
        .map(arguments -> (String) arguments.get()[1])
        .forEach(
            text -> {
              BigDecimal value = (BigDecimal) DECIMAL.parse(text).orElseThrow();
              assertThat(value.toPlainString().length())
                  .as(text)
                  .isLessThanOrEqualTo(text.length());
              assertThat(value.scale()).as(text).isBetween(0, ParameterDataType.MAX_DECIMAL_DIGITS);
            });
  }

  /** 아랍 숫자와 다른 달력을 쓰는 언어, 다른 시간대에서도 답이 같다. */
  @Test
  void theDefaultLocaleAndTimeZoneDoNotMatter() {
    Locale savedLocale = Locale.getDefault();
    TimeZone savedZone = TimeZone.getDefault();
    try {
      for (String tag : List.of("ar-EG-u-nu-arab", "th-TH-u-ca-buddhist-nu-thai", "tr-TR")) {
        Locale.setDefault(Locale.forLanguageTag(tag));
        TimeZone.setDefault(TimeZone.getTimeZone("America/St_Johns"));
        for (Arguments arguments : validTexts()) {
          ParameterDataType type = (ParameterDataType) arguments.get()[0];
          String text = (String) arguments.get()[1];
          assertThat(type.parse(text)).as("%s %s", tag, text).contains(arguments.get()[2]);
        }
        for (Arguments arguments : invalidTexts()) {
          ParameterDataType type = (ParameterDataType) arguments.get()[0];
          String text = (String) arguments.get()[1];
          assertThat(type.accepts(text)).as("%s %s %s", tag, type, text).isFalse();
        }
      }
    } finally {
      Locale.setDefault(savedLocale);
      TimeZone.setDefault(savedZone);
    }
  }

  // ---- 순서와 같음 ----

  private static int compare(ParameterDataType type, String left, String right) {
    return type.compare(type.parse(left).orElseThrow(), type.parse(right).orElseThrow());
  }

  private static boolean same(ParameterDataType type, String left, String right) {
    return type.sameValue(type.parse(left).orElseThrow(), type.parse(right).orElseThrow());
  }

  @Test
  void onlyStringAndBooleanHaveNoOrder() {
    for (ParameterDataType type : ParameterDataType.values()) {
      assertThat(type.isOrdered()).as("%s", type).isEqualTo(type != STRING && type != BOOLEAN);
    }
  }

  static List<Arguments> ascendingTexts() {
    return List.of(
        Arguments.of(INTEGER, "-2147483648", "2147483647"),
        Arguments.of(INTEGER, "9", "10"),
        Arguments.of(LONG, "-9223372036854775808", "9223372036854775807"),
        Arguments.of(DECIMAL, "9.99", "10"),
        Arguments.of(DECIMAL, "-1.01", "-1.001"),
        Arguments.of(DATE, "2026-12-25", "2027-01-01"),
        Arguments.of(TIME, "09:59:59.999999999", "10:00"),
        Arguments.of(DATETIME, "2026-12-25T23:59:59", "2026-12-26T00:00"),
        // 쓴 시각은 늦지만 순간은 이르다.
        Arguments.of(TIMESTAMP, "2026-12-25T10:00+09:00", "2026-12-25T02:00Z"));
  }

  @ParameterizedTest
  @MethodSource("ascendingTexts")
  void valuesAreOrderedByTheirMeaning(ParameterDataType type, String smaller, String larger) {
    assertThat(compare(type, smaller, larger)).isNegative();
    assertThat(compare(type, larger, smaller)).isPositive();
    assertThat(compare(type, larger, larger)).isZero();
    assertThat(same(type, smaller, larger)).isFalse();
    assertThat(same(type, larger, larger)).isTrue();
  }

  @Test
  void decimalsAreComparedAsNumbersAndKeepTheirScale() {
    assertThat(compare(DECIMAL, "1.0", "1.00")).isZero();
    assertThat(same(DECIMAL, "1.0", "1.00")).isTrue();
    assertThat(same(DECIMAL, "-0", "0.000")).isTrue();
    assertThat(DECIMAL.parse("1.00")).contains(new BigDecimal("1.00"));
    assertThat(DECIMAL.parse("1.00")).isNotEqualTo(DECIMAL.parse("1.0"));
  }

  @Test
  void timestampsAreComparedAsInstantsAndKeepTheirOffset() {
    String seoul = "2026-12-25T09:00:00+09:00";
    String utc = "2026-12-25T00:00:00Z";
    assertThat(compare(TIMESTAMP, seoul, utc)).isZero();
    assertThat(same(TIMESTAMP, seoul, utc)).isTrue();
    assertThat(((OffsetDateTime) TIMESTAMP.parse(seoul).orElseThrow()).getOffset())
        .isEqualTo(ZoneOffset.ofHours(9));
    assertThat(TIMESTAMP.parse(seoul)).isNotEqualTo(TIMESTAMP.parse(utc));
  }

  @Test
  void stringsAndBooleansAreTheSameOnlyWhenEqual() {
    assertThat(same(STRING, "a", "a")).isTrue();
    assertThat(same(STRING, "a", "A")).isFalse();
    assertThat(same(STRING, "\u00E9", "e\u0301")).isFalse();
    assertThat(same(BOOLEAN, "true", "true")).isTrue();
    assertThat(same(BOOLEAN, "true", "false")).isFalse();
  }

  // ---- 잘못 부른 것: 고정 메시지이고 값이 없다 ----

  @ParameterizedTest
  @EnumSource(ParameterDataType.class)
  void wrongArgumentsFailWithFixedMessages(ParameterDataType type) {
    String marker = "qh_marker_value";
    // 어느 형식의 값도 아닌 것
    StringBuilder wrong = new StringBuilder(marker);
    Object right =
        validTexts().stream()
            .filter(arguments -> arguments.get()[0] == type)
            .map(arguments -> arguments.get()[2])
            .findFirst()
            .orElseThrow();

    assertFails(() -> type.parse(null), NullPointerException.class, "값의 글은 null 이 아니어야 한다.");
    assertFails(() -> type.accepts(null), NullPointerException.class, "값의 글은 null 이 아니어야 한다.");
    assertFails(
        () -> type.sameValue(right, null), NullPointerException.class, "견줄 값은 null 이 아니어야 한다.");
    assertFails(
        () -> type.sameValue(wrong, right),
        IllegalArgumentException.class,
        "견줄 값이 이 데이터 형식의 Java 값이 아니다.");
    if (type.isOrdered()) {
      assertFails(
          () -> type.compare(null, right), NullPointerException.class, "견줄 값은 null 이 아니어야 한다.");
      assertFails(
          () -> type.compare(right, wrong),
          IllegalArgumentException.class,
          "견줄 값이 이 데이터 형식의 Java 값이 아니다.");
    } else {
      assertFails(
          () -> type.compare(right, right), IllegalStateException.class, "이 데이터 형식의 값에는 순서가 없다.");
    }
    type.parse(marker);
    assertThat(type.toString()).isEqualTo(type.name());
  }

  private static void assertFails(
      ThrowingCallable call, Class<? extends Throwable> kind, String message) {
    assertThat(catchThrowable(call))
        .isExactlyInstanceOf(kind)
        .hasMessage(message)
        .hasNoCause()
        .hasNoSuppressedExceptions();
  }
}
