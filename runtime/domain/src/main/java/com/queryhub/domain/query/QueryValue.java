package com.queryhub.domain.query;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.Arrays;
import java.util.Objects;

/**
 * 조회 결과의 칸 하나 (P1-12b F1, F7). JDK 형식만 담는다: 드라이버 객체(예: oracle.sql.BFILE)는 담지 않는다 (BACKLOG P112A-7).
 *
 * <p>SQL NULL 은 {@link #NULL} 이다. 바꾸지 않는 형식의 열은 값을 읽지 않고 모든 칸이 {@link Unsupported} 다: 그 열에서는 NULL 과
 * NULL 이 아닌 값을 구별하지 않는다 (사람의 결정 B1 「자리표시, LOB은 읽음 (권장)」, 2026-12-09). 문자열과 바이트열은 칸 한도({@link
 * ReadOnlyQuery#MAX_TEXT_CHARS}, {@link ReadOnlyQuery#MAX_BINARY_BYTES})에서 자르고 잘렸다고 표시한다 (사람의 결정 B2
 * 「1천/10만 행, 넘으면 잘림 (권장)」, 2026-12-09).
 *
 * <p>toString 은 값을 보이지 않는다 (종류와, 문자열·바이트열은 길이와 잘림 표시만): 값이 로그에 남지 않게 한다.
 */
public sealed interface QueryValue {

  /** SQL NULL. */
  Null NULL = new Null();

  /** SQL NULL. */
  record Null() implements QueryValue {
    @Override
    public String toString() {
      return "QueryValue.Null";
    }
  }

  /** 참과 거짓. */
  record Bool(boolean value) implements QueryValue {
    @Override
    public String toString() {
      return "QueryValue.Bool[***]";
    }
  }

  /** 64 비트 정수. */
  record Integer(long value) implements QueryValue {
    @Override
    public String toString() {
      return "QueryValue.Integer[***]";
    }
  }

  /** 십진수. */
  record Decimal(BigDecimal value) implements QueryValue {
    public Decimal {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
      return "QueryValue.Decimal[***]";
    }
  }

  /** 부동 소수점 수. */
  record Double(double value) implements QueryValue {
    @Override
    public String toString() {
      return "QueryValue.Double[***]";
    }
  }

  /**
   * 문자열.
   *
   * @param value 값 (잘렸으면 앞부분)
   * @param truncated 칸 한도에서 잘렸으면 true
   */
  record Text(String value, boolean truncated) implements QueryValue {
    public Text {
      Objects.requireNonNull(value, "value");
    }

    /**
     * 값을 한도(UTF-16 문자 수)에서 자른다. 자른 자리가 서로게이트 쌍의 가운데이면 한 자 앞에서 자른다 (반쪽 문자를 남기지 않는다).
     *
     * @throws IllegalArgumentException 한도가 1 보다 작으면
     */
    public static Text of(String value, int limit) {
      Objects.requireNonNull(value, "value");
      if (limit < 1) {
        throw new IllegalArgumentException(LIMIT_OUT_OF_RANGE);
      }
      if (value.length() <= limit) {
        return new Text(value, false);
      }
      int end = limit;
      if (Character.isHighSurrogate(value.charAt(end - 1))
          && Character.isLowSurrogate(value.charAt(end))) {
        end--;
      }
      return new Text(value.substring(0, end), true);
    }

    @Override
    public String toString() {
      return "QueryValue.Text[length=" + value.length() + ", truncated=" + truncated + "]";
    }
  }

  /**
   * 바이트열. 받은 배열과 돌려주는 배열은 사본이다.
   *
   * @param value 값 (잘렸으면 앞부분)
   * @param truncated 칸 한도에서 잘렸으면 true
   */
  record Binary(byte[] value, boolean truncated) implements QueryValue {
    public Binary {
      value = Objects.requireNonNull(value, "value").clone();
    }

    /**
     * 값을 한도(바이트 수)에서 자른다.
     *
     * @throws IllegalArgumentException 한도가 1 보다 작으면
     */
    public static Binary of(byte[] value, int limit) {
      Objects.requireNonNull(value, "value");
      if (limit < 1) {
        throw new IllegalArgumentException(LIMIT_OUT_OF_RANGE);
      }
      if (value.length <= limit) {
        return new Binary(value, false);
      }
      return new Binary(Arrays.copyOf(value, limit), true);
    }

    /** 값의 사본. */
    @Override
    public byte[] value() {
      return value.clone();
    }

    /** 바이트 수. 사본을 만들지 않는다. */
    public int length() {
      return value.length;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Binary that
          && truncated == that.truncated
          && Arrays.equals(value, that.value);
    }

    @Override
    public int hashCode() {
      return 31 * Arrays.hashCode(value) + Boolean.hashCode(truncated);
    }

    @Override
    public String toString() {
      return "QueryValue.Binary[length=" + value.length + ", truncated=" + truncated + "]";
    }
  }

  /** 날짜. */
  record Date(LocalDate value) implements QueryValue {
    public Date {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
      return "QueryValue.Date[***]";
    }
  }

  /** 시각. */
  record Time(LocalTime value) implements QueryValue {
    public Time {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
      return "QueryValue.Time[***]";
    }
  }

  /** 시간대가 있는 시각. */
  record TimeTz(OffsetTime value) implements QueryValue {
    public TimeTz {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
      return "QueryValue.TimeTz[***]";
    }
  }

  /** 날짜와 시각. */
  record Timestamp(LocalDateTime value) implements QueryValue {
    public Timestamp {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
      return "QueryValue.Timestamp[***]";
    }
  }

  /** 시간대가 있는 날짜와 시각. */
  record TimestampTz(OffsetDateTime value) implements QueryValue {
    public TimestampTz {
      Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
      return "QueryValue.TimestampTz[***]";
    }
  }

  /**
   * 바꾸지 않는 형식의 칸 자리 표시 (B1). 값을 읽지 않았다.
   *
   * @param typeName 드라이버가 알린 DB 형식 이름 ({@link ColumnInfo} 와 같이 다듬는다)
   */
  record Unsupported(String typeName) implements QueryValue {
    public Unsupported {
      typeName = QueryTexts.cleanName(typeName);
    }
  }

  /** {@link Text#of} 와 {@link Binary#of} 의 한도가 1 보다 작을 때의 메시지. */
  String LIMIT_OUT_OF_RANGE = "칸 한도는 1 이상이어야 한다.";
}
