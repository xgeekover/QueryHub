package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.connection.DatabaseType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * DB 종류마다 값을 그대로 담는 한계 (P2-07a AC12, ADR-040 결정 5). 데이터 형식에는 맞지만 DB 나 드라이버가 말없이 자르거나 반올림하거나 다른 값으로
 * 바꾸는 것을 찾는다. 정말로 잃는 것만 거부한다: 소수점 아래 끝의 0 은 세지 않는다.
 *
 * <p>누가 정했는가: 사람의 결정 Q8 「오류로 알리기 (권장)」은 DECIMAL 의 자릿수와 초의 소수에 대한 것이다. Oracle 의 TIME 과 TIMESTAMP 의
 * UTC 해의 범위는 묻지 않았고, 계획과 Queen 이 정했다.
 *
 * <table>
 *   <caption>한계</caption>
 *   <tr><th></th><th>MariaDB</th><th>PostgreSQL</th><th>Oracle</th><th>SQL Server</th></tr>
 *   <tr><td>DECIMAL</td><td>소수점 아래 38 자리</td><td>없음</td><td>모두 합쳐 38 자리</td><td>모두 합쳐 38 자리</td></tr>
 *   <tr><td>초의 소수</td><td>6 자리</td><td>6 자리</td><td>9 자리</td><td>7 자리</td></tr>
 *   <tr><td>TIME</td><td>있음</td><td>있음</td><td>형식이 없음</td><td>있음</td></tr>
 *   <tr><td>TIMESTAMP</td><td colspan="4">UTC 로 바꾼 해가 1–9999</td></tr>
 * </table>
 *
 * <p>「모두 합쳐」는 소수점 앞의 숫자(혼자 있는 0 은 빼고)와 끝의 0 을 뺀 소수점 아래의 숫자의 합이다. MariaDB, PostgreSQL, Oracle 의 한계는
 * 서버와 드라이버로 보았고 SQL Server 의 것은 일반 지식이다. Oracle 은 40 자리도 그대로 담았지만 보장하는 것은 38 자리다.
 *
 * <p>여기서 보지 않는 것: Oracle 은 빈 글을 NULL 로 읽는다. MariaDB 의 TIMESTAMP 열이 담는 순간의 범위는 더 좁고, 서버의 버전에 따라 다르다.
 */
public final class DatabaseValueLimits {

  private static final int MAX_EXACT_DECIMAL_DIGITS = 38;
  private static final int MAX_MARIADB_SCALE = 38;
  private static final int NANO_DIGITS = 9;
  private static final int MIN_YEAR = 1;
  private static final int MAX_YEAR = 9999;

  private DatabaseValueLimits() {}

  /** 이 종류의 DB 에 데이터 형식의 자리가 있으면 true. 없으면 NULL 도 묶을 형식이 없다. */
  public static boolean hasType(DatabaseType database, ParameterDataType type) {
    return database != DatabaseType.ORACLE || type != ParameterDataType.TIME;
  }

  /**
   * DB 가 잃지 않고 담는 값.
   *
   * @param value {@link ParameterDataType#parse} 가 돌려준 값
   * @return 묶을 값. DECIMAL 의 끝의 0 이 자리에 들어가지 않으면 필요한 만큼만 뺀 같은 수이고, 그 밖에는 받은 값 그대로다. 그대로 담지 못하면 비어 있다
   */
  public static Optional<Object> fit(DatabaseType database, ParameterDataType type, Object value) {
    if (!hasType(database, type)) {
      return Optional.empty();
    }
    return switch (type) {
      case STRING, INTEGER, LONG, BOOLEAN, DATE -> Optional.of(value);
      case DECIMAL -> decimal(database, (BigDecimal) value);
      case TIME -> only(keepsFraction(database, ((LocalTime) value).getNano()), value);
      case DATETIME -> only(keepsFraction(database, ((LocalDateTime) value).getNano()), value);
      case TIMESTAMP -> {
        OffsetDateTime moment = (OffsetDateTime) value;
        yield only(keepsFraction(database, moment.getNano()) && hasUtcYear(moment), value);
      }
    };
  }

  private static Optional<Object> only(boolean kept, Object value) {
    return kept ? Optional.of(value) : Optional.empty();
  }

  private static Optional<Object> decimal(DatabaseType database, BigDecimal value) {
    // 0.05 처럼 소수점 앞이 0 뿐이면 precision 이 scale 보다 크지 않다.
    int wholeDigits = Math.max(0, value.precision() - value.scale());
    int maxScale =
        switch (database) {
          case MARIADB -> MAX_MARIADB_SCALE;
          case POSTGRESQL -> ParameterDataType.MAX_DECIMAL_DIGITS;
          case ORACLE, MSSQL -> MAX_EXACT_DECIMAL_DIGITS - wholeDigits;
        };
    if (Math.max(0, value.stripTrailingZeros().scale()) > maxScale) {
      return Optional.empty();
    }
    return Optional.of(value.scale() > maxScale ? value.setScale(maxScale) : value);
  }

  private static boolean keepsFraction(DatabaseType database, int nano) {
    int digits =
        switch (database) {
          case MARIADB, POSTGRESQL -> 6;
          case MSSQL -> 7;
          case ORACLE -> NANO_DIGITS;
        };
    int unit = 1;
    for (int lost = digits; lost < NANO_DIGITS; lost++) {
      unit *= 10;
    }
    return nano % unit == 0;
  }

  private static boolean hasUtcYear(OffsetDateTime moment) {
    int year = moment.withOffsetSameInstant(ZoneOffset.UTC).getYear();
    return year >= MIN_YEAR && year <= MAX_YEAR;
  }
}
