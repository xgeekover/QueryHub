package com.queryhub.domain.sqldefinition;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 파라미터의 데이터 형식 아홉 (REQUIREMENTS 의 「지원 타입」, P2-06a AC05). 순서와 이름은 고정이다.
 *
 * <p>형식마다 값의 글을 읽는 방법은 {@link #parse} 하나다. 기본값, 검증 규칙의 경계(min, max, allowedValues), 요청의 값(P2-07)이
 * 모두 이것으로 읽으므로 같은 글은 어디서나 같은 값이다. 글자 그대로 읽는다: 앞뒤 공백을 떼지 않고, 대소문자를 바꾸지 않고, 시스템의 언어와 시간대를 보지 않는다. 숫자는
 * ASCII {@code 0}–{@code 9} 뿐이다 (다른 유니코드 숫자는 거부한다).
 *
 * <table>
 *   <caption>형식마다 받는 글과 Java 값</caption>
 *   <tr><th>형식</th><th>글</th><th>값</th></tr>
 *   <tr><td>STRING</td><td>모든 글 (빈 글도). NUL 과 짝이 맞지 않는 서로게이트가 든 것만 거부</td><td>{@link String}</td></tr>
 *   <tr><td>INTEGER</td><td>{@code -?(0|[1-9][0-9]*)}, 32 비트</td><td>{@link Integer}</td></tr>
 *   <tr><td>LONG</td><td>INTEGER 와 같고 64 비트</td><td>{@link Long}</td></tr>
 *   <tr><td>DECIMAL</td><td>{@code -?(0|[1-9][0-9]*)(\.[0-9]+)?}, 숫자는 모두 합쳐 {@value #MAX_DECIMAL_DIGITS} 개까지</td><td>{@link BigDecimal}</td></tr>
 *   <tr><td>BOOLEAN</td><td>{@code true} 와 {@code false} 뿐 (소문자)</td><td>{@link Boolean}</td></tr>
 *   <tr><td>DATE</td><td>{@code YYYY-MM-DD}</td><td>{@link LocalDate}</td></tr>
 *   <tr><td>TIME</td><td>{@code HH:MM}, {@code HH:MM:SS}, {@code HH:MM:SS.f} (f 는 1–9 자리)</td><td>{@link LocalTime}</td></tr>
 *   <tr><td>DATETIME</td><td>DATE, {@code T}, TIME. 오프셋이 있으면 거부</td><td>{@link LocalDateTime}</td></tr>
 *   <tr><td>TIMESTAMP</td><td>DATETIME 뒤에 {@code Z} 나 {@code +HH:MM}·{@code -HH:MM}. 오프셋이 없으면 거부</td><td>{@link OffsetDateTime}</td></tr>
 * </table>
 *
 * <p>고른 것과 까닭:
 *
 * <ul>
 *   <li>수의 글은 JSON 의 수에서 지수를 뺀 것이다. 그래서 앞의 {@code +}, 앞자리 {@code 0}({@code 007}), {@code .5},
 *       {@code 5.} 은 거부하고 {@code -0} 은 0 이다. 앞자리 0 이 뜻을 가지는 값(우편 번호 등)은 STRING 이다.
 *   <li>DECIMAL 은 지수를 받지 않는다: {@code 1E999999999} 처럼 짧은 글이 펼치면 거대한 수가 되고, 지수가 있으면 자리수(scale)가 음수인
 *       값도 생긴다. 숫자의 수는 쓴 대로 센다 (소수점 앞의 {@code 0} 과 끝의 {@code 0} 도). 상한은 MariaDB 의 DECIMAL 의 가장 큰
 *       자리수다. Oracle 과 SQL Server 의 상한은 더 작고, 그것을 넘는 값은 부를 때 거부한다 ({@link DatabaseValueLimits}).
 *   <li>STRING 은 정규화하지 않는다. 짝이 맞지 않는 서로게이트는 UTF-8 로 바꿀 수 없어 드라이버와 저장소에서 다른 글자가 된다. NUL 은 PostgreSQL
 *       의 글이 담지 못하고, 글자 수를 NUL 앞까지만 세는 저장소(SQLite)가 있다. 줄 바꿈과 다른 제어 문자는 받는다.
 *   <li>날짜와 시각은 ISO-8601 의 넓은 형식 하나다. 해는 네 자리이고 0001–9999 다 (0000, 음수, 다섯 자리는 거부). 날짜는 그 달에 있는 날만
 *       받는다 (윤년의 2 월 29 일만). 시는 00–23 이고 (24:00 은 거부), 분과 초는 00–59 다 (윤초 60 은 거부). 초는 뺄 수 있고 빼면 0
 *       이다. 소수점은 {@code .} 뿐이고 앞에 초가 있어야 한다. {@code T} 와 {@code Z} 는 대문자이고 날짜와 시각 사이의 공백은 거부한다.
 *   <li>오프셋은 {@code -14:00}–{@code +14:00} 이고 시와 분을 모두 쓴다 ({@code +09}, {@code +0900} 은 거부).
 *       ISO-8601 이 쓰지 않는 {@code -00:00} 과 지역 이름({@code [Asia/Seoul]})은 거부한다. 해의 범위는 쓴 날짜로 보고 UTC 로
 *       바꾼 날짜로 보지 않는다.
 * </ul>
 *
 * <p>위에 적은 DB 와 SQLite 의 규칙은 일반 지식이고 서버로 확인하지 않았다.
 *
 * <p>맞지 않는 글은 예외가 아니라 빈 {@link Optional} 이다. 부르는 쪽이 자기 필드의 예외로 바꾼다. 이 클래스의 예외 메시지는 고정이고 값의 글을 담지
 * 않는다. {@link #parse} 가 돌려주는 JDK 의 값과 {@link Optional} 은 {@code toString} 에 내용을 보이므로 로그에 남기지 않는다.
 */
public enum ParameterDataType {
  STRING(String.class, ParameterDataType::string, null),
  INTEGER(Integer.class, ParameterDataType::int32, natural(Integer.class)),
  LONG(Long.class, ParameterDataType::int64, natural(Long.class)),
  DECIMAL(BigDecimal.class, ParameterDataType::decimal, natural(BigDecimal.class)),
  BOOLEAN(Boolean.class, ParameterDataType::bool, null),
  DATE(LocalDate.class, ParameterDataType::date, natural(LocalDate.class)),
  TIME(LocalTime.class, ParameterDataType::time, natural(LocalTime.class)),
  DATETIME(LocalDateTime.class, ParameterDataType::dateTime, natural(LocalDateTime.class)),
  TIMESTAMP(
      OffsetDateTime.class,
      ParameterDataType::timestamp,
      Comparator.comparing(value -> ((OffsetDateTime) value).toInstant()));

  /** DECIMAL 의 글에 쓸 수 있는 숫자의 수 (소수점 앞과 뒤를 합친 것). */
  public static final int MAX_DECIMAL_DIGITS = 65;

  static final String TEXT_REQUIRED = "값의 글은 null 이 아니어야 한다.";
  static final String VALUE_REQUIRED = "견줄 값은 null 이 아니어야 한다.";
  static final String WRONG_VALUE_TYPE = "견줄 값이 이 데이터 형식의 Java 값이 아니다.";
  static final String NOT_ORDERED = "이 데이터 형식의 값에는 순서가 없다.";

  private static final int MAX_OFFSET_MINUTES = 14 * 60;

  /** 64 비트 정수의 가장 긴 글이 숫자 19 개다. 넘치는지는 {@link BigInteger} 로 본다. */
  private static final Pattern WHOLE = Pattern.compile("-?(?:0|[1-9][0-9]{0,18})");

  private static final Pattern PLAIN_DECIMAL =
      Pattern.compile("-?(?:0|[1-9][0-9]*+)(?:\\.[0-9]++)?");

  private static final String DATE_PART = "([0-9]{4})-([0-9]{2})-([0-9]{2})";

  private static final String TIME_PART =
      "([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:\\.([0-9]{1,9}))?)?";

  private static final Pattern DATE_TEXT = Pattern.compile(DATE_PART);

  private static final Pattern TIME_TEXT = Pattern.compile(TIME_PART);

  private static final Pattern DATE_TIME_TEXT = Pattern.compile(DATE_PART + "T" + TIME_PART);

  private static final Pattern TIMESTAMP_TEXT =
      Pattern.compile(DATE_PART + "T" + TIME_PART + "(?:Z|([+-])([0-9]{2}):([0-9]{2}))");

  private final Class<?> valueType;
  private final Function<String, Object> parser;
  private final Comparator<Object> order;

  /**
   * @param parser 글을 값으로 바꾼다. 맞지 않으면 null
   * @param order 값의 순서. 순서가 없는 형식이면 null
   */
  ParameterDataType(Class<?> valueType, Function<String, Object> parser, Comparator<Object> order) {
    this.valueType = valueType;
    this.parser = parser;
    this.order = order;
  }

  /** {@link #parse} 가 돌려주는 값의 Java 형식. */
  public Class<?> valueType() {
    return valueType;
  }

  /**
   * 글을 이 형식의 값으로 읽는다. 받는 글은 클래스의 표에 있다.
   *
   * @return {@link #valueType()} 의 값. 글이 이 형식에 맞지 않으면 비어 있다
   * @throws NullPointerException text 가 null 이면 (메시지는 고정)
   */
  public Optional<Object> parse(String text) {
    Objects.requireNonNull(text, TEXT_REQUIRED);
    return Optional.ofNullable(parser.apply(text));
  }

  /**
   * 글이 이 형식에 맞으면 true. {@link #parse} 가 값을 돌려주는 글과 같다.
   *
   * @throws NullPointerException text 가 null 이면 (메시지는 고정)
   */
  public boolean accepts(String text) {
    return parse(text).isPresent();
  }

  /** 값에 순서가 있어 {@link #compare} 와 min·max 를 쓸 수 있으면 true. STRING 과 BOOLEAN 은 아니다. */
  public boolean isOrdered() {
    return order != null;
  }

  /**
   * 두 값의 순서. DECIMAL 은 수로 견주므로 {@code 1.0} 과 {@code 1.00} 은 같다. TIMESTAMP 는 순간으로 견주므로 {@code
   * 2026-12-25T09:00:00+09:00} 과 {@code 2026-12-25T00:00:00Z} 는 같다 ({@link
   * OffsetDateTime#compareTo} 는 같은 순간의 오프셋이 다르면 0 이 아니다).
   *
   * @param left {@link #parse} 가 돌려준 값
   * @param right {@link #parse} 가 돌려준 값
   * @return left 가 작으면 음수, 같으면 0, 크면 양수
   * @throws IllegalStateException 순서가 없는 형식이면 (메시지는 고정)
   * @throws NullPointerException 값이 null 이면 (메시지는 고정)
   * @throws IllegalArgumentException 값이 {@link #valueType()} 이 아니면 (메시지는 고정)
   */
  public int compare(Object left, Object right) {
    if (order == null) {
      throw new IllegalStateException(NOT_ORDERED);
    }
    return order.compare(checked(left), checked(right));
  }

  /**
   * 두 값이 같은 값이면 true (allowedValues). 순서가 있는 형식은 {@link #compare} 가 0 인 것이고, STRING 은 글자가 모두 같은 것이다
   * (대소문자와 유니코드 정규형이 다르면 다른 값이다).
   *
   * @throws NullPointerException 값이 null 이면 (메시지는 고정)
   * @throws IllegalArgumentException 값이 {@link #valueType()} 이 아니면 (메시지는 고정)
   */
  public boolean sameValue(Object left, Object right) {
    Object checkedLeft = checked(left);
    Object checkedRight = checked(right);
    return order == null
        ? checkedLeft.equals(checkedRight)
        : order.compare(checkedLeft, checkedRight) == 0;
  }

  private Object checked(Object value) {
    Objects.requireNonNull(value, VALUE_REQUIRED);
    if (!valueType.isInstance(value)) {
      throw new IllegalArgumentException(WRONG_VALUE_TYPE);
    }
    return value;
  }

  private static <T extends Comparable<? super T>> Comparator<Object> natural(Class<T> type) {
    return Comparator.comparing(type::cast);
  }

  private static Object string(String text) {
    // codePoints() 는 홀로 남은 서로게이트를 그 코드 단위 그대로 준다.
    boolean allowed =
        text.codePoints()
            .noneMatch(
                codePoint -> codePoint == 0 || Character.getType(codePoint) == Character.SURROGATE);
    return allowed ? text : null;
  }

  private static Object int32(String text) {
    BigInteger value = whole(text);
    return value == null || value.bitLength() >= Integer.SIZE ? null : value.intValue();
  }

  private static Object int64(String text) {
    BigInteger value = whole(text);
    return value == null || value.bitLength() >= Long.SIZE ? null : value.longValue();
  }

  private static BigInteger whole(String text) {
    return WHOLE.matcher(text).matches() ? new BigInteger(text) : null;
  }

  private static Object decimal(String text) {
    // 숫자 말고 있을 수 있는 글자는 부호와 소수점 하나씩이다.
    if (text.length() > MAX_DECIMAL_DIGITS + 2 || !PLAIN_DECIMAL.matcher(text).matches()) {
      return null;
    }
    long digits = text.chars().filter(c -> c != '-' && c != '.').count();
    return digits > MAX_DECIMAL_DIGITS ? null : new BigDecimal(text);
  }

  private static Object bool(String text) {
    return switch (text) {
      case "true" -> Boolean.TRUE;
      case "false" -> Boolean.FALSE;
      default -> null;
    };
  }

  private static Object date(String text) {
    Matcher parts = DATE_TEXT.matcher(text);
    return parts.matches() ? dateOf(parts) : null;
  }

  private static Object time(String text) {
    Matcher parts = TIME_TEXT.matcher(text);
    return parts.matches() ? timeOf(parts, 1) : null;
  }

  private static Object dateTime(String text) {
    Matcher parts = DATE_TIME_TEXT.matcher(text);
    return parts.matches() ? dateTimeOf(parts) : null;
  }

  private static Object timestamp(String text) {
    Matcher parts = TIMESTAMP_TEXT.matcher(text);
    if (!parts.matches()) {
      return null;
    }
    LocalDateTime local = dateTimeOf(parts);
    ZoneOffset offset = offsetOf(parts, 8);
    return local == null || offset == null ? null : OffsetDateTime.of(local, offset);
  }

  private static LocalDateTime dateTimeOf(Matcher parts) {
    LocalDate date = dateOf(parts);
    LocalTime time = timeOf(parts, 4);
    return date == null || time == null ? null : LocalDateTime.of(date, time);
  }

  /** 묶음 1–3 의 해, 달, 날. 없는 날짜면 null. */
  private static LocalDate dateOf(Matcher parts) {
    int year = Integer.parseInt(parts.group(1));
    int month = Integer.parseInt(parts.group(2));
    int day = Integer.parseInt(parts.group(3));
    if (year < 1 || month < 1 || month > 12 || day < 1) {
      return null;
    }
    return day > YearMonth.of(year, month).lengthOfMonth() ? null : LocalDate.of(year, month, day);
  }

  /** 묶음 {@code first} 부터 시, 분, 초, 소수. 초와 소수는 없을 수 있다. 없는 시각이면 null. */
  private static LocalTime timeOf(Matcher parts, int first) {
    int hour = Integer.parseInt(parts.group(first));
    int minute = Integer.parseInt(parts.group(first + 1));
    String secondText = parts.group(first + 2);
    int second = secondText == null ? 0 : Integer.parseInt(secondText);
    if (hour > 23 || minute > 59 || second > 59) {
      return null;
    }
    String fraction = parts.group(first + 3);
    int nano =
        fraction == null ? 0 : Integer.parseInt(fraction + "0".repeat(9 - fraction.length()));
    return LocalTime.of(hour, minute, second, nano);
  }

  /** 묶음 {@code first} 부터 부호, 시, 분. 부호가 없으면 {@code Z} 다. 받지 않는 오프셋이면 null. */
  private static ZoneOffset offsetOf(Matcher parts, int first) {
    String sign = parts.group(first);
    if (sign == null) {
      return ZoneOffset.UTC;
    }
    int minuteOfHour = Integer.parseInt(parts.group(first + 2));
    int minutes = Integer.parseInt(parts.group(first + 1)) * 60 + minuteOfHour;
    boolean negative = sign.equals("-");
    if (minuteOfHour > 59 || minutes > MAX_OFFSET_MINUTES || (negative && minutes == 0)) {
      return null;
    }
    return ZoneOffset.ofTotalSeconds((negative ? -minutes : minutes) * 60);
  }
}
