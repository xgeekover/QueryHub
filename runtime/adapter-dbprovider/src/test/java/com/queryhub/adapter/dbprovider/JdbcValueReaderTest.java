package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.dbprovider.FakeJdbc.BlobValue;
import com.queryhub.adapter.dbprovider.FakeJdbc.ClobValue;
import com.queryhub.adapter.dbprovider.FakeJdbc.Col;
import com.queryhub.adapter.dbprovider.FakeJdbc.FakeResultSet;
import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * P1-12b AC7 (F7, BACKLOG P112A-7): getObject(int) 와 getObject(String) 이 {@link AssertionError} 를
 * 던지는 가짜 결과 집합으로 공통 형식 표의 모든 줄, NULL, 바꾸지 않는 형식의 자리 표시(사람의 결정 B1 「자리표시, LOB은 읽음 (권장)」: 그 열에는 getter
 * 가 하나도 불리지 않는다), 칸 한도(사람의 결정 B2 「1천/10만 행, 넘으면 잘림 (권장)」: 1,048,576 자 / 1,048,576 바이트)와 LOB 의 길이를
 * 정한 읽기와 free 를 본다.
 */
class JdbcValueReaderTest {

  private static final int LIMIT = 1_048_576;

  private final FakeProviderSpi spi = new FakeProviderSpi(new FakeDriver());
  private final JdbcValueReader reader = new JdbcValueReader(spi);

  /** 형식 표의 한 줄: 열, 읽을 값, 기대하는 값 종류와 칸 값, 기대하는 getter. */
  private record Case(
      Col column, Object value, ValueKind kind, QueryValue expected, String getter) {}

  private static final byte[] BYTES = {1, 2, 3};
  private static final LocalDate DATE = LocalDate.of(2026, 12, 9);
  private static final LocalTime TIME = LocalTime.of(5, 10, 1);
  private static final OffsetTime TIME_TZ = OffsetTime.of(TIME, ZoneOffset.ofHours(9));
  private static final LocalDateTime TIMESTAMP = LocalDateTime.of(DATE, TIME);
  private static final OffsetDateTime TIMESTAMP_TZ = OffsetDateTime.of(TIMESTAMP, ZoneOffset.UTC);

  private static List<Case> table() {
    return List.of(
        new Case(
            Col.of("b", Types.BOOLEAN, "boolean"),
            true,
            ValueKind.BOOL,
            new QueryValue.Bool(true),
            "getBoolean"),
        new Case(
            new Col("bit1", Types.BIT, "bit", 1, 0),
            false,
            ValueKind.BOOL,
            new QueryValue.Bool(false),
            "getBoolean"),
        new Case(
            new Col("bit8", Types.BIT, "bit", 8, 0),
            BYTES,
            ValueKind.BINARY,
            new QueryValue.Binary(BYTES, false),
            "getBytes"),
        new Case(
            Col.of("ti", Types.TINYINT, "tinyint"),
            7,
            ValueKind.INTEGER,
            new QueryValue.Integer(7),
            "getLong"),
        new Case(
            Col.of("si", Types.SMALLINT, "smallint"),
            300,
            ValueKind.INTEGER,
            new QueryValue.Integer(300),
            "getLong"),
        new Case(
            Col.of("i", Types.INTEGER, "int"),
            -5,
            ValueKind.INTEGER,
            new QueryValue.Integer(-5),
            "getLong"),
        new Case(
            Col.of("bi", Types.BIGINT, "bigint"),
            Long.MAX_VALUE,
            ValueKind.INTEGER,
            new QueryValue.Integer(Long.MAX_VALUE),
            "getLong"),
        new Case(
            Col.of("d", Types.DECIMAL, "decimal"),
            new BigDecimal("12.50"),
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("12.50")),
            "getBigDecimal"),
        new Case(
            Col.of("n", Types.NUMERIC, "NUMBER"),
            new BigDecimal("-1E+3"),
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("-1E+3")),
            "getBigDecimal"),
        new Case(
            Col.of("r", Types.REAL, "real"),
            1.5f,
            ValueKind.DOUBLE,
            new QueryValue.Double(1.5),
            "getDouble"),
        new Case(
            Col.of("f", Types.FLOAT, "float"),
            2.5,
            ValueKind.DOUBLE,
            new QueryValue.Double(2.5),
            "getDouble"),
        new Case(
            Col.of("db", Types.DOUBLE, "double"),
            3.25,
            ValueKind.DOUBLE,
            new QueryValue.Double(3.25),
            "getDouble"),
        new Case(
            Col.of("c", Types.CHAR, "char"),
            "c",
            ValueKind.TEXT,
            new QueryValue.Text("c", false),
            "getString"),
        new Case(
            Col.of("vc", Types.VARCHAR, "varchar"),
            "vc",
            ValueKind.TEXT,
            new QueryValue.Text("vc", false),
            "getString"),
        new Case(
            Col.of("lvc", Types.LONGVARCHAR, "text"),
            "lvc",
            ValueKind.TEXT,
            new QueryValue.Text("lvc", false),
            "getString"),
        new Case(
            Col.of("nc", Types.NCHAR, "nchar"),
            "nc",
            ValueKind.TEXT,
            new QueryValue.Text("nc", false),
            "getString"),
        new Case(
            Col.of("nvc", Types.NVARCHAR, "nvarchar"),
            "가나",
            ValueKind.TEXT,
            new QueryValue.Text("가나", false),
            "getString"),
        new Case(
            Col.of("lnvc", Types.LONGNVARCHAR, "ntext"),
            "lnvc",
            ValueKind.TEXT,
            new QueryValue.Text("lnvc", false),
            "getString"),
        new Case(
            Col.of("rid", Types.ROWID, "ROWID"),
            "AAAR3sAAEAAAACXAAA",
            ValueKind.TEXT,
            new QueryValue.Text("AAAR3sAAEAAAACXAAA", false),
            "getString"),
        new Case(
            Col.of("cl", Types.CLOB, "CLOB"),
            new ClobValue("clob text", false),
            ValueKind.TEXT,
            new QueryValue.Text("clob text", false),
            "getClob"),
        new Case(
            Col.of("ncl", Types.NCLOB, "NCLOB"),
            new ClobValue("nclob", true),
            ValueKind.TEXT,
            new QueryValue.Text("nclob", false),
            "getClob"),
        new Case(
            Col.of("bin", Types.BINARY, "binary"),
            BYTES,
            ValueKind.BINARY,
            new QueryValue.Binary(BYTES, false),
            "getBytes"),
        new Case(
            Col.of("vb", Types.VARBINARY, "RAW"),
            BYTES,
            ValueKind.BINARY,
            new QueryValue.Binary(BYTES, false),
            "getBytes"),
        new Case(
            Col.of("lvb", Types.LONGVARBINARY, "bytea"),
            BYTES,
            ValueKind.BINARY,
            new QueryValue.Binary(BYTES, false),
            "getBytes"),
        new Case(
            Col.of("bl", Types.BLOB, "BLOB"),
            new BlobValue(BYTES),
            ValueKind.BINARY,
            new QueryValue.Binary(BYTES, false),
            "getBlob"),
        new Case(
            Col.of("dt", Types.DATE, "date"),
            DATE,
            ValueKind.DATE,
            new QueryValue.Date(DATE),
            "getObject"),
        new Case(
            Col.of("tm", Types.TIME, "time"),
            TIME,
            ValueKind.TIME,
            new QueryValue.Time(TIME),
            "getObject"),
        new Case(
            Col.of("ttz", Types.TIME_WITH_TIMEZONE, "timetz"),
            TIME_TZ,
            ValueKind.TIME_TZ,
            new QueryValue.TimeTz(TIME_TZ),
            "getObject"),
        new Case(
            Col.of("ts", Types.TIMESTAMP, "timestamp"),
            TIMESTAMP,
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(TIMESTAMP),
            "getObject"),
        new Case(
            Col.of("tstz", Types.TIMESTAMP_WITH_TIMEZONE, "timestamptz"),
            TIMESTAMP_TZ,
            ValueKind.TIMESTAMP_TZ,
            new QueryValue.TimestampTz(TIMESTAMP_TZ),
            "getObject"));
  }

  /** 공통 표가 읽지 않는 JDBC 형식 (B1). -13 은 Oracle 의 BFILE 번호다. */
  private static final List<Col> UNSUPPORTED =
      List.of(
          Col.of("o", Types.OTHER, "xml"),
          Col.of("jo", Types.JAVA_OBJECT, "JAVA_OBJECT"),
          Col.of("di", Types.DISTINCT, "DISTINCT"),
          Col.of("st", Types.STRUCT, "STRUCT"),
          Col.of("ar", Types.ARRAY, "_int4"),
          Col.of("rf", Types.REF, "REF"),
          Col.of("dl", Types.DATALINK, "DATALINK"),
          Col.of("sx", Types.SQLXML, "XMLTYPE"),
          Col.of("rc", Types.REF_CURSOR, "REF CURSOR"),
          Col.of("bf", -13, "BFILE"),
          Col.of("nu", Types.NULL, "NULL"));

  private static List<Object> nulls(int count) {
    return Arrays.asList(new Object[count]);
  }

  @Test
  void everyRowOfTheMappingTableGivesItsKindAndValueAndNullGivesNull() throws SQLException {
    List<Case> table = table();
    List<Col> columns = table.stream().map(Case::column).toList();
    List<Object> values = table.stream().map(Case::value).toList();
    FakeResultSet results =
        new FakeResultSet(columns, List.of(new ArrayList<>(values), nulls(columns.size())));

    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());
    assertThat(read.infos()).hasSize(table.size());
    for (int i = 0; i < table.size(); i++) {
      ColumnInfo info = read.infos().get(i);
      assertThat(info.index()).isEqualTo(i + 1);
      assertThat(info.kind()).as("%s", table.get(i).column()).isEqualTo(table.get(i).kind());
      assertThat(info.label()).isEqualTo(table.get(i).column().label());
      assertThat(info.jdbcType()).isEqualTo(table.get(i).column().jdbcType());
    }

    assertThat(results.proxy.next()).isTrue();
    List<QueryValue> first = reader.read(results.proxy, read);
    for (int i = 0; i < table.size(); i++) {
      assertThat(first.get(i)).as("%s", table.get(i).column()).isEqualTo(table.get(i).expected());
      String getter = table.get(i).getter() + "(";
      assertThat(results.gettersFor(i + 1))
          .as("%s", table.get(i).column())
          .isNotEmpty()
          .allMatch(call -> call.startsWith(getter));
    }
    assertThat(results.calls)
        .contains(
            "getObject(26,LocalDate)",
            "getObject(27,LocalTime)",
            "getObject(28,OffsetTime)",
            "getObject(29,LocalDateTime)",
            "getObject(30,OffsetDateTime)",
            "Clob.free()",
            "Blob.free()");

    assertThat(results.proxy.next()).isTrue();
    List<QueryValue> second = reader.read(results.proxy, read);
    assertThat(second).hasSize(table.size()).containsOnly(QueryValue.NULL);
    assertThatThrownBy(() -> second.set(0, QueryValue.NULL))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void unsupportedTypesArePlaceholdersInEveryCellAndNoGetterIsCalled() throws SQLException {
    List<Col> columns = new ArrayList<>(UNSUPPORTED);
    columns.add(Col.of("id", Types.INTEGER, "int"));
    List<Object> row = new ArrayList<>();
    for (int i = 0; i < UNSUPPORTED.size(); i++) {
      row.add(
          new Object() {
            @Override
            public String toString() {
              return "driver object";
            }
          });
    }
    row.add(1);
    List<Object> nullRow = nulls(columns.size());
    FakeResultSet results = new FakeResultSet(columns, List.of(row, nullRow));

    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());
    List<List<QueryValue>> cells = new ArrayList<>();
    while (results.proxy.next()) {
      cells.add(reader.read(results.proxy, read));
    }

    for (int i = 0; i < UNSUPPORTED.size(); i++) {
      Col column = UNSUPPORTED.get(i);
      assertThat(read.infos().get(i).kind()).as("%s", column).isEqualTo(ValueKind.UNSUPPORTED);
      assertThat(read.infos().get(i).supported()).isFalse();
      for (List<QueryValue> cellsOfRow : cells) {
        assertThat(cellsOfRow.get(i))
            .as("%s", column)
            .isEqualTo(new QueryValue.Unsupported(column.typeName()));
      }
      assertThat(results.gettersFor(i + 1)).as("%s 에는 getter 가 불리지 않는다", column).isEmpty();
    }
    int id = UNSUPPORTED.size();
    assertThat(cells.get(0).get(id)).isEqualTo(new QueryValue.Integer(1));
    assertThat(cells.get(1).get(id)).isEqualTo(QueryValue.NULL);
  }

  @Test
  void textAndBinaryAreCutAtTheB2CellLimits() throws SQLException {
    String atLimit = "x".repeat(LIMIT);
    byte[] binaryAtLimit = new byte[LIMIT];
    FakeResultSet results =
        new FakeResultSet(
            List.of(
                Col.of("t", Types.VARCHAR, "varchar"), Col.of("b", Types.VARBINARY, "varbinary")),
            List.of(
                List.of(atLimit, binaryAtLimit),
                List.of(atLimit + "yz", Arrays.copyOf(binaryAtLimit, LIMIT + 1))));
    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());

    results.proxy.next();
    List<QueryValue> whole = reader.read(results.proxy, read);
    assertThat(((QueryValue.Text) whole.get(0)).truncated()).isFalse();
    assertThat(((QueryValue.Binary) whole.get(1)).truncated()).isFalse();
    assertThat(((QueryValue.Binary) whole.get(1)).length()).isEqualTo(LIMIT);

    results.proxy.next();
    List<QueryValue> cut = reader.read(results.proxy, read);
    QueryValue.Text text = (QueryValue.Text) cut.get(0);
    assertThat(text.truncated()).isTrue();
    assertThat(text.value()).hasSize(1_048_576).isEqualTo(atLimit);
    QueryValue.Binary binary = (QueryValue.Binary) cut.get(1);
    assertThat(binary.truncated()).isTrue();
    assertThat(binary.length()).isEqualTo(1_048_576);
    assertThat(ReadOnlyQuery.MAX_TEXT_CHARS).isEqualTo(LIMIT);
    assertThat(ReadOnlyQuery.MAX_BINARY_BYTES).isEqualTo(LIMIT);
  }

  @Test
  void lobsAreReadWithBoundedCallsCutAtTheLimitAndFreed() throws SQLException {
    String longText = "a".repeat(LIMIT + 10);
    byte[] longBytes = new byte[LIMIT + 10];
    FakeResultSet results =
        new FakeResultSet(
            List.of(Col.of("c", Types.CLOB, "CLOB"), Col.of("b", Types.BLOB, "BLOB")),
            List.of(
                List.of(new ClobValue(longText, false), new BlobValue(longBytes)),
                List.of(new ClobValue("", false), new BlobValue(new byte[0])),
                List.of(new ClobValue("a".repeat(LIMIT), false), new BlobValue(new byte[LIMIT]))));
    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());

    results.proxy.next();
    List<QueryValue> cut = reader.read(results.proxy, read);
    assertThat(((QueryValue.Text) cut.get(0)).truncated()).isTrue();
    assertThat(((QueryValue.Text) cut.get(0)).value()).hasSize(LIMIT);
    assertThat(((QueryValue.Binary) cut.get(1)).truncated()).isTrue();
    assertThat(((QueryValue.Binary) cut.get(1)).length()).isEqualTo(LIMIT);
    assertThat(results.calls)
        .containsSubsequence(
            "getClob(1)",
            "Clob.length()",
            "Clob.getSubString(1," + (LIMIT + 1) + ")",
            "Clob.free()")
        .containsSubsequence(
            "getBlob(2)", "Blob.length()", "Blob.getBytes(1," + LIMIT + ")", "Blob.free()");

    results.calls.clear();
    results.proxy.next();
    List<QueryValue> empty = reader.read(results.proxy, read);
    assertThat(empty)
        .containsExactly(new QueryValue.Text("", false), new QueryValue.Binary(new byte[0], false));
    assertThat(results.calls).noneMatch(call -> call.startsWith("Clob.getSubString"));
    assertThat(results.calls).contains("Clob.free()", "Blob.free()");

    results.calls.clear();
    results.proxy.next();
    List<QueryValue> atLimit = reader.read(results.proxy, read);
    assertThat(((QueryValue.Text) atLimit.get(0)).truncated()).isFalse();
    assertThat(((QueryValue.Binary) atLimit.get(1)).truncated()).isFalse();
    assertThat(results.calls)
        .contains("Clob.getSubString(1," + LIMIT + ")", "Blob.getBytes(1," + LIMIT + ")");
  }

  @Test
  void aFailingLobReadIsThrownAndTheLobIsStillFreed() throws SQLException {
    FakeResultSet results =
        new FakeResultSet(
            List.of(Col.of("c", Types.CLOB, "CLOB"), Col.of("b", Types.BLOB, "BLOB")),
            List.of(List.of(new ClobValue("text", false), new BlobValue(BYTES))));
    results.failure =
        call ->
            call.equals("Clob.getSubString") || call.equals("Blob.getBytes")
                ? new SQLException("lob", "HY000", 1)
                : null;
    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());
    results.proxy.next();

    assertThatThrownBy(() -> reader.read(results.proxy, read)).isInstanceOf(SQLException.class);
    assertThat(results.calls).containsSubsequence("Clob.getSubString(1,4)", "Clob.free()");

    results.failure = call -> call.equals("Blob.getBytes") ? new SQLException("lob") : null;
    results.calls.clear();
    assertThatThrownBy(() -> reader.read(results.proxy, read)).isInstanceOf(SQLException.class);
    assertThat(results.calls).containsSubsequence("Blob.getBytes(1,3)", "Blob.free()");
  }

  @Test
  void theProviderHookComesBeforeTheTableAndAFailingHookMeansUnsupported() throws SQLException {
    spi.valueKinds =
        Map.of(
            "DATE", ValueKind.TIMESTAMP,
            "uuid", ValueKind.TEXT,
            "GEOMETRY", ValueKind.UNSUPPORTED);
    FakeResultSet results =
        new FakeResultSet(
            List.of(
                Col.of("d", Types.DATE, "DATE"),
                Col.of("u", Types.OTHER, "uuid"),
                Col.of("g", Types.BINARY, "GEOMETRY")),
            List.of(List.of(TIMESTAMP, "123e4567-e89b-12d3-a456-426614174000", BYTES)));

    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());
    results.proxy.next();
    List<QueryValue> row = reader.read(results.proxy, read);

    assertThat(read.infos())
        .extracting(ColumnInfo::kind)
        .containsExactly(ValueKind.TIMESTAMP, ValueKind.TEXT, ValueKind.UNSUPPORTED);
    assertThat(row)
        .containsExactly(
            new QueryValue.Timestamp(TIMESTAMP),
            new QueryValue.Text("123e4567-e89b-12d3-a456-426614174000", false),
            new QueryValue.Unsupported("GEOMETRY"));
    assertThat(results.gettersFor(1)).containsExactly("getObject(1,LocalDateTime)");
    assertThat(results.gettersFor(3)).isEmpty();
  }

  /**
   * P1-12c AC9 (F11): SQL Server 의 열 (datetime -151, datetimeoffset -155, money -148,
   * uniqueidentifier -145, sql_variant -156). 형식 훅은 SqlServerJdbcProvider 의 표와 같은 값을 주는 가짜다 (실제 표는
   * SqlServerJdbcProviderTest 가 고정한다). getObject(i, LocalDateTime), getObject(i, OffsetDateTime),
   * getBigDecimal, getString 으로만 읽고 UNSUPPORTED 열에는 getter 가 하나도 불리지 않는다 (getObject(int) 도). 훅이 없으면
   * 공통 표는 이 번호들을 모두 UNSUPPORTED 로 둔다.
   */
  @Test
  void sqlServerColumnsAreReadOnlyThroughTypedGettersAndSqlVariantIsAPlaceholder()
      throws SQLException {
    spi.valueKinds =
        Map.of(
            "datetime", ValueKind.TIMESTAMP,
            "datetimeoffset", ValueKind.TIMESTAMP_TZ,
            "money", ValueKind.DECIMAL,
            "uniqueidentifier", ValueKind.TEXT,
            "sql_variant", ValueKind.UNSUPPORTED);
    List<Col> columns =
        List.of(
            Col.of("dt", -151, "datetime"),
            Col.of("dto", -155, "datetimeoffset"),
            Col.of("m", -148, "money"),
            Col.of("u", -145, "uniqueidentifier"),
            Col.of("v", -156, "sql_variant"));
    String guid = "6F9619FF-8B86-D011-B42D-00C04FC964FF";
    FakeResultSet results =
        new FakeResultSet(
            columns,
            List.of(
                List.of(TIMESTAMP, TIMESTAMP_TZ, new BigDecimal("12.3400"), guid, "variant"),
                nulls(columns.size())));

    JdbcValueReader.Columns read = reader.columns(results.proxy.getMetaData());
    results.proxy.next();
    List<QueryValue> first = reader.read(results.proxy, read);
    results.proxy.next();
    List<QueryValue> second = reader.read(results.proxy, read);

    assertThat(read.infos())
        .extracting(ColumnInfo::kind)
        .containsExactly(
            ValueKind.TIMESTAMP,
            ValueKind.TIMESTAMP_TZ,
            ValueKind.DECIMAL,
            ValueKind.TEXT,
            ValueKind.UNSUPPORTED);
    assertThat(first)
        .containsExactly(
            new QueryValue.Timestamp(TIMESTAMP),
            new QueryValue.TimestampTz(TIMESTAMP_TZ),
            new QueryValue.Decimal(new BigDecimal("12.3400")),
            new QueryValue.Text(guid, false),
            new QueryValue.Unsupported("sql_variant"));
    assertThat(second)
        .containsExactly(
            QueryValue.NULL,
            QueryValue.NULL,
            QueryValue.NULL,
            QueryValue.NULL,
            new QueryValue.Unsupported("sql_variant"));
    assertThat(results.gettersFor(1)).containsOnly("getObject(1,LocalDateTime)");
    assertThat(results.gettersFor(2)).containsOnly("getObject(2,OffsetDateTime)");
    assertThat(results.gettersFor(3)).containsOnly("getBigDecimal(3)");
    assertThat(results.gettersFor(4)).containsOnly("getString(4)");
    assertThat(results.gettersFor(5)).as("sql_variant 에는 getter 가 불리지 않는다").isEmpty();
    assertThat(results.calls).noneMatch(call -> call.matches("getObject\\(\\d+\\)"));

    for (Col column : columns) {
      assertThat(JdbcValueReader.standardKind(column.jdbcType(), 0))
          .as("공통 표만으로는 %s 를 읽지 않는다", column.typeName())
          .isEqualTo(ValueKind.UNSUPPORTED);
    }
  }

  @Test
  void aHookThatThrowsMakesTheColumnUnsupported() throws SQLException {
    spi.valueKindFailure = new IllegalStateException("provider bug");
    JdbcValueReader throwing = new JdbcValueReader(spi);
    FakeResultSet results =
        new FakeResultSet(List.of(Col.of("i", Types.INTEGER, "int")), List.of(List.of(1)));

    JdbcValueReader.Columns read = throwing.columns(results.proxy.getMetaData());
    results.proxy.next();

    assertThat(read.infos().get(0).kind()).isEqualTo(ValueKind.UNSUPPORTED);
    assertThat(throwing.read(results.proxy, read))
        .containsExactly(new QueryValue.Unsupported("int"));
    assertThat(results.gettersFor(1)).isEmpty();
  }

  @Test
  void metadataNamesAreCleanedAndAFailingPrecisionIsZero() throws SQLException {
    FakeResultSet results =
        new FakeResultSet(
            List.of(new Col("na\u0000me\n", Types.DECIMAL, "NUM\u001bBER", 10, 2)),
            List.of(Collections.singletonList(null)));
    results.failure =
        call -> call.equals("ResultSetMetaData.getPrecision") ? new SQLException("p") : null;

    ColumnInfo info = reader.columns(results.proxy.getMetaData()).infos().get(0);

    assertThat(info.label()).isEqualTo("name");
    assertThat(info.typeName()).isEqualTo("NUMBER");
    assertThat(info.precision()).isZero();
    assertThat(info.scale()).isEqualTo(2);
    assertThat(info.kind()).isEqualTo(ValueKind.DECIMAL);
  }

  /**
   * 대조: 가짜 결과 집합의 getObject(int), getObject(String) 은 정말 AssertionError 를 던진다 (위 시험들이 그것을 부르지 않았다는
   * 증거).
   */
  @Test
  void theFakeRefusesRawGetObject() throws SQLException {
    FakeResultSet results =
        new FakeResultSet(List.of(Col.of("o", Types.OTHER, "x")), List.of(List.of("v")));
    results.proxy.next();
    assertThatThrownBy(() -> results.proxy.getObject(1)).isInstanceOf(AssertionError.class);
    assertThatThrownBy(() -> results.proxy.getObject("o")).isInstanceOf(AssertionError.class);
  }
}
