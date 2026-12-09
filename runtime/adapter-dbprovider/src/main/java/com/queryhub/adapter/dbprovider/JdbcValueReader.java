package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 조회 결과의 값을 JDK 형식으로 읽는다 (P1-12b F7, BACKLOG P112A-7).
 *
 * <p>읽는 방법은 형식 있는 getter({@code getBoolean, getLong, getBigDecimal, getDouble, getString,
 * getBytes}), JDK 형식만 받는 {@code getObject(i, Class)}(java.time 형식), 그리고 길이를 정한 {@code
 * Clob.getSubString}·{@code Blob.getBytes} 다음의 {@code free()} 뿐이다. {@code getObject(int)} 와 {@code
 * getObject(String)} 은 부르지 않는다: 드라이버 객체(예: oracle.sql.BFILE)는 정리 감싸개({@link SanitizingJdbcProxy})
 * 밖에서 드라이버 연결에 닿는다.
 *
 * <p>열의 값 종류는 Provider 의 형식 훅({@link JdbcProviderSpi#valueKind})이 먼저, 없으면 아래 공통 표가 정한다 ({@code
 * java.sql.Types}):
 *
 * <ul>
 *   <li>BOOLEAN, BIT(정밀도 0 이나 1) → BOOL ({@code getBoolean}). BIT(정밀도 2 이상) → BINARY ({@code
 *       getBytes}).
 *   <li>TINYINT, SMALLINT, INTEGER, BIGINT → INTEGER ({@code getLong}).
 *   <li>DECIMAL, NUMERIC → DECIMAL ({@code getBigDecimal}). REAL, FLOAT, DOUBLE → DOUBLE ({@code
 *       getDouble}).
 *   <li>CHAR, VARCHAR, LONGVARCHAR, NCHAR, NVARCHAR, LONGNVARCHAR, ROWID → TEXT ({@code
 *       getString}). CLOB, NCLOB → TEXT ({@code getClob}, {@code length}, {@code getSubString(1, 한도
 *       + 1 이하)}, {@code free}).
 *   <li>BINARY, VARBINARY, LONGVARBINARY → BINARY ({@code getBytes}). BLOB → BINARY ({@code
 *       getBlob}, {@code length}, {@code getBytes(1, 한도 이하)}, {@code free}).
 *   <li>DATE → DATE ({@code LocalDate}), TIME → TIME ({@code LocalTime}), TIME_WITH_TIMEZONE →
 *       TIME_TZ ({@code OffsetTime}), TIMESTAMP → TIMESTAMP ({@code LocalDateTime}),
 *       TIMESTAMP_WITH_TIMEZONE → TIMESTAMP_TZ ({@code OffsetDateTime}).
 *   <li>그 밖(OTHER, JAVA_OBJECT, DISTINCT, STRUCT, ARRAY, REF, DATALINK, SQLXML, REF_CURSOR, 드라이버 고유
 *       번호) → UNSUPPORTED: 그 열은 값을 읽지 않고(getter 를 부르지 않는다) 모든 칸이 {@link QueryValue.Unsupported} 다
 *       (사람의 결정 B1 「자리표시, LOB은 읽음 (권장)」, 2026-12-09).
 * </ul>
 *
 * <p>SQL NULL 은 {@link QueryValue#NULL} 이다 (기본형 getter 는 {@code wasNull}, 나머지는 null). 문자열과 바이트열은 칸
 * 한도({@link ReadOnlyQuery#MAX_TEXT_CHARS} 자, {@link ReadOnlyQuery#MAX_BINARY_BYTES} 바이트)에서 자르고 잘렸다고
 * 표시한다 (사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」, 2026-12-09). {@code getString} 과 {@code getBytes} 는
 * 드라이버가 값 전체를 메모리에 올린 다음 자른다: 한도는 결과의 크기를 묶지 드라이버의 버퍼를 묶지 않는다.
 *
 * <p>정밀도와 소수 자리 수는 참고 값이라서 드라이버가 그 호출에 실패하면 0 으로 둔다. 다른 메타데이터 호출과 값 읽기의 실패는 그대로 던진다 (조회 실패).
 */
final class JdbcValueReader {

  /** 열 하나를 읽는 방법. */
  enum Read {
    BOOLEAN,
    LONG,
    BIG_DECIMAL,
    DOUBLE,
    STRING,
    CLOB,
    BYTES,
    BLOB,
    LOCAL_DATE,
    LOCAL_TIME,
    OFFSET_TIME,
    LOCAL_DATE_TIME,
    OFFSET_DATE_TIME,
    /** 읽지 않는다 (UNSUPPORTED). */
    NONE
  }

  /** 결과의 열들: 소비자에게 줄 열 정보와 열마다 읽는 방법. */
  static final class Columns {
    private final List<ColumnInfo> infos;
    private final List<Read> reads;

    private Columns(List<ColumnInfo> infos, List<Read> reads) {
      this.infos = Collections.unmodifiableList(infos);
      this.reads = List.copyOf(reads);
    }

    /** 바꿀 수 없는 열 정보 목록 (열 번호 순). */
    List<ColumnInfo> infos() {
      return infos;
    }

    /** 열마다 읽는 방법 (시험용). */
    List<Read> reads() {
      return reads;
    }
  }

  private final JdbcProviderSpi spi;
  private final int maxTextChars;
  private final int maxBinaryBytes;

  JdbcValueReader(JdbcProviderSpi spi) {
    this(spi, ReadOnlyQuery.MAX_TEXT_CHARS, ReadOnlyQuery.MAX_BINARY_BYTES);
  }

  /** 시험용: 칸 한도를 바꾼다. */
  JdbcValueReader(JdbcProviderSpi spi, int maxTextChars, int maxBinaryBytes) {
    this.spi = Objects.requireNonNull(spi, "spi");
    if (maxTextChars < 1 || maxBinaryBytes < 1) {
      throw new IllegalArgumentException("칸 한도는 1 이상이어야 한다.");
    }
    this.maxTextChars = maxTextChars;
    this.maxBinaryBytes = maxBinaryBytes;
  }

  /** 결과의 메타데이터로 열 정보와 읽는 방법을 정한다. */
  Columns columns(ResultSetMetaData metaData) throws SQLException {
    int count = metaData.getColumnCount();
    List<ColumnInfo> infos = new ArrayList<>(count);
    List<Read> reads = new ArrayList<>(count);
    for (int index = 1; index <= count; index++) {
      String label = metaData.getColumnLabel(index);
      int jdbcType = metaData.getColumnType(index);
      String typeName = metaData.getColumnTypeName(index);
      int precision = precision(metaData, index);
      int scale = scale(metaData, index);
      ValueKind kind = kindOf(jdbcType, typeName == null ? "" : typeName, precision, scale);
      infos.add(new ColumnInfo(index, label, jdbcType, typeName, kind, precision, scale));
      reads.add(readFor(kind, jdbcType));
    }
    return new Columns(infos, reads);
  }

  /** 지금 행의 값들. 바꿀 수 없는 목록이다. UNSUPPORTED 열은 드라이버를 부르지 않는다. */
  List<QueryValue> read(ResultSet results, Columns columns) throws SQLException {
    List<QueryValue> values = new ArrayList<>(columns.infos.size());
    for (int i = 0; i < columns.infos.size(); i++) {
      values.add(value(results, columns.infos.get(i), columns.reads.get(i)));
    }
    return Collections.unmodifiableList(values);
  }

  /** Provider 의 형식 훅이 먼저, 없으면 공통 표. 훅이 실패하면 읽지 않는다 (UNSUPPORTED). */
  ValueKind kindOf(int jdbcType, String typeName, int precision, int scale) {
    Optional<ValueKind> vendor;
    try {
      vendor = spi.valueKind(jdbcType, typeName, precision, scale);
    } catch (RuntimeException providerBug) {
      return ValueKind.UNSUPPORTED;
    }
    if (vendor != null && vendor.isPresent()) {
      return vendor.get();
    }
    return standardKind(jdbcType, precision);
  }

  /** 공통 형식 표 ({@code java.sql.Types}). */
  static ValueKind standardKind(int jdbcType, int precision) {
    return switch (jdbcType) {
      case Types.BOOLEAN -> ValueKind.BOOL;
      case Types.BIT -> precision <= 1 ? ValueKind.BOOL : ValueKind.BINARY;
      case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> ValueKind.INTEGER;
      case Types.DECIMAL, Types.NUMERIC -> ValueKind.DECIMAL;
      case Types.REAL, Types.FLOAT, Types.DOUBLE -> ValueKind.DOUBLE;
      case Types.CHAR,
          Types.VARCHAR,
          Types.LONGVARCHAR,
          Types.NCHAR,
          Types.NVARCHAR,
          Types.LONGNVARCHAR,
          Types.CLOB,
          Types.NCLOB,
          Types.ROWID ->
          ValueKind.TEXT;
      case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> ValueKind.BINARY;
      case Types.DATE -> ValueKind.DATE;
      case Types.TIME -> ValueKind.TIME;
      case Types.TIME_WITH_TIMEZONE -> ValueKind.TIME_TZ;
      case Types.TIMESTAMP -> ValueKind.TIMESTAMP;
      case Types.TIMESTAMP_WITH_TIMEZONE -> ValueKind.TIMESTAMP_TZ;
      default -> ValueKind.UNSUPPORTED;
    };
  }

  /** 값 종류와 JDBC 형식으로 읽는 방법을 고른다: TEXT 의 CLOB·NCLOB 과 BINARY 의 BLOB 만 LOB 으로 읽는다. */
  static Read readFor(ValueKind kind, int jdbcType) {
    return switch (kind) {
      case BOOL -> Read.BOOLEAN;
      case INTEGER -> Read.LONG;
      case DECIMAL -> Read.BIG_DECIMAL;
      case DOUBLE -> Read.DOUBLE;
      case TEXT -> jdbcType == Types.CLOB || jdbcType == Types.NCLOB ? Read.CLOB : Read.STRING;
      case BINARY -> jdbcType == Types.BLOB ? Read.BLOB : Read.BYTES;
      case DATE -> Read.LOCAL_DATE;
      case TIME -> Read.LOCAL_TIME;
      case TIME_TZ -> Read.OFFSET_TIME;
      case TIMESTAMP -> Read.LOCAL_DATE_TIME;
      case TIMESTAMP_TZ -> Read.OFFSET_DATE_TIME;
      case UNSUPPORTED -> Read.NONE;
    };
  }

  private QueryValue value(ResultSet results, ColumnInfo column, Read read) throws SQLException {
    int index = column.index();
    switch (read) {
      case NONE:
        return new QueryValue.Unsupported(column.typeName());
      case BOOLEAN:
        {
          boolean value = results.getBoolean(index);
          return results.wasNull() ? QueryValue.NULL : new QueryValue.Bool(value);
        }
      case LONG:
        {
          long value = results.getLong(index);
          return results.wasNull() ? QueryValue.NULL : new QueryValue.Integer(value);
        }
      case DOUBLE:
        {
          double value = results.getDouble(index);
          return results.wasNull() ? QueryValue.NULL : new QueryValue.Double(value);
        }
      case BIG_DECIMAL:
        {
          BigDecimal value = results.getBigDecimal(index);
          return value == null ? QueryValue.NULL : new QueryValue.Decimal(value);
        }
      case STRING:
        {
          String value = results.getString(index);
          return value == null ? QueryValue.NULL : QueryValue.Text.of(value, maxTextChars);
        }
      case BYTES:
        {
          byte[] value = results.getBytes(index);
          return value == null ? QueryValue.NULL : QueryValue.Binary.of(value, maxBinaryBytes);
        }
      case CLOB:
        return clob(results.getClob(index));
      case BLOB:
        return blob(results.getBlob(index));
      case LOCAL_DATE:
        {
          LocalDate value = results.getObject(index, LocalDate.class);
          return value == null ? QueryValue.NULL : new QueryValue.Date(value);
        }
      case LOCAL_TIME:
        {
          LocalTime value = results.getObject(index, LocalTime.class);
          return value == null ? QueryValue.NULL : new QueryValue.Time(value);
        }
      case OFFSET_TIME:
        {
          OffsetTime value = results.getObject(index, OffsetTime.class);
          return value == null ? QueryValue.NULL : new QueryValue.TimeTz(value);
        }
      case LOCAL_DATE_TIME:
        {
          LocalDateTime value = results.getObject(index, LocalDateTime.class);
          return value == null ? QueryValue.NULL : new QueryValue.Timestamp(value);
        }
      case OFFSET_DATE_TIME:
        {
          OffsetDateTime value = results.getObject(index, OffsetDateTime.class);
          return value == null ? QueryValue.NULL : new QueryValue.TimestampTz(value);
        }
      default:
        throw new IllegalStateException("읽는 방법이 빠졌다: " + read);
    }
  }

  /**
   * CLOB, NCLOB: 길이를 보고 한도 + 1 자까지만 읽어 자른다 (한 자 더 읽어야 서로게이트 쌍을 가르지 않고 자를 수 있다). 읽기가 끝나면 성공이든 실패든
   * {@code free()} 한다. 읽기가 실패하면 그 실패를 던지고 free 의 실패는 버린다.
   */
  private QueryValue clob(Clob clob) throws SQLException {
    if (clob == null) {
      return QueryValue.NULL;
    }
    QueryValue value;
    try {
      long length = clob.length();
      int wanted = (int) Math.min(length, maxTextChars + 1L);
      String text = wanted <= 0 ? "" : clob.getSubString(1, wanted);
      value = QueryValue.Text.of(text == null ? "" : text, maxTextChars);
    } catch (SQLException | RuntimeException failure) {
      freeQuietly(clob);
      throw failure;
    }
    clob.free();
    return value;
  }

  /** BLOB: 길이를 보고 한도까지만 읽는다. 길이가 한도보다 길면 잘렸다고 표시한다. {@code free()} 는 CLOB 과 같다. */
  private QueryValue blob(Blob blob) throws SQLException {
    if (blob == null) {
      return QueryValue.NULL;
    }
    QueryValue value;
    try {
      long length = blob.length();
      int wanted = (int) Math.min(length, maxBinaryBytes);
      byte[] bytes = wanted <= 0 ? new byte[0] : blob.getBytes(1, wanted);
      if (bytes == null) {
        bytes = new byte[0];
      }
      QueryValue.Binary cut = QueryValue.Binary.of(bytes, maxBinaryBytes);
      value =
          length > maxBinaryBytes && !cut.truncated() ? new QueryValue.Binary(bytes, true) : cut;
    } catch (SQLException | RuntimeException failure) {
      freeQuietly(blob);
      throw failure;
    }
    blob.free();
    return value;
  }

  private static void freeQuietly(Clob clob) {
    try {
      clob.free();
    } catch (SQLException | RuntimeException ignored) {
      // 읽기의 실패가 먼저다. free 의 실패 줄은 감싸개가 이미 남겼다.
    }
  }

  private static void freeQuietly(Blob blob) {
    try {
      blob.free();
    } catch (SQLException | RuntimeException ignored) {
      // 읽기의 실패가 먼저다. free 의 실패 줄은 감싸개가 이미 남겼다.
    }
  }

  private static int precision(ResultSetMetaData metaData, int index) {
    try {
      return metaData.getPrecision(index);
    } catch (SQLException | RuntimeException unknown) {
      return 0;
    }
  }

  private static int scale(ResultSetMetaData metaData, int index) {
    try {
      return metaData.getScale(index);
    } catch (SQLException | RuntimeException unknown) {
      return 0;
    }
  }
}
