package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.application.sql.SqlRejectionReason;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * AC17: SQL 의 글은 검사기의 어떤 출력(결과의 toString, 예외와 그 원인, JSqlParser 의 java.util.logging 기록)에도 나가지 않는다.
 *
 * <p>모든 말뭉치를 표시 문자열 {@value #MARKER} 를 넣어 다시 돌린다: 주석으로 앞에 붙인 것과, 표 이름 {@code t} 를 표시로 바꾼 것.
 */
class SqlInspectorNoSqlTextTest {

  private static final String MARKER = "qh_marker_p204";

  /** 로거를 강하게 잡아 둔다 (약한 참조라 설정이 사라질 수 있다). */
  private static final Logger JSQLPARSER_LOGGER = Logger.getLogger("net.sf.jsqlparser");

  /**
   * JSqlParser 5.4 의 {@code CCJSqlParserUtil} 은 자기 로거의 수준을 OFF 로 정해 둔다. 그래서 부모 로거만 열면 그 기록은 처리기에 닿지
   * 않는다. 시험 동안 이 로거도 연다.
   */
  private static final Logger PARSER_UTIL_LOGGER = CCJSqlParserUtil.LOGGER;

  private static final Pattern TABLE_T = Pattern.compile("\\bt\\b");

  private final List<LogRecord> records = Collections.synchronizedList(new ArrayList<>());
  private final Handler handler =
      new Handler() {
        @Override
        public void publish(LogRecord logRecord) {
          records.add(logRecord);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };
  private Level previousLevel;
  private Level previousParserUtilLevel;

  @BeforeEach
  void attachHandler() {
    previousLevel = JSQLPARSER_LOGGER.getLevel();
    previousParserUtilLevel = PARSER_UTIL_LOGGER.getLevel();
    handler.setLevel(Level.ALL);
    JSQLPARSER_LOGGER.setLevel(Level.ALL);
    PARSER_UTIL_LOGGER.setLevel(Level.ALL);
    JSQLPARSER_LOGGER.addHandler(handler);
  }

  @AfterEach
  void detachHandler() {
    JSQLPARSER_LOGGER.removeHandler(handler);
    JSQLPARSER_LOGGER.setLevel(previousLevel);
    PARSER_UTIL_LOGGER.setLevel(previousParserUtilLevel);
  }

  @Test
  void theCorporaWithAMarkerKeepTheirVerdictsAndLeakNoSqlText() {
    List<Case> cases = InspectorCorpus.allCases().toList();
    int withMarkerInSql = 0;
    for (Case c : cases) {
      Case commented = c.withSql("/* " + MARKER + " */ " + c.sql());
      assertNoLeak(commented);
      Matcher table = TABLE_T.matcher(c.sql());
      if (table.find()) {
        assertNoLeak(c.withSql(table.replaceAll(MARKER)));
        withMarkerInSql++;
      }
    }
    assertThat(cases).hasSizeGreaterThan(200);
    assertThat(withMarkerInSql).isGreaterThan(100);
    // 기록의 수를 남긴다. 처리기가 JSqlParser 의 기록을 정말 받는다는 것은
    // aJSqlParserLogRecordReachesTheHandlerSoTheLogCheckIsNotVacuous 가 보인다 (review B R7).
    System.out.println(
        "corpus inspections: "
            + (cases.size() + withMarkerInSql)
            + ", JSqlParser log records: "
            + records.size());
    assertNoLoggedMarker();
  }

  /**
   * review B R7 의 대조: 처리기는 JSqlParser 가 남기는 기록을 정말 받는다. 그래서 위 시험의 "기록에 표시가 없다" 는 비어 있는 주장이 아니다.
   * 검사기가 쓰지 않는 진입점 {@code CCJSqlParserUtil.parse(String, ...)} 는 INFO 기록을 남기고, {@code
   * CastExpression.DataType.from} 은 받은 글을 담은 FINE 기록을 남긴다.
   */
  @Test
  void aJSqlParserLogRecordReachesTheHandlerSoTheLogCheckIsNotVacuous() throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      CCJSqlParserUtil.parse("SELECT a FROM t", executor, null);
    } finally {
      executor.shutdownNow();
    }
    assertThat(records)
        .as("records from CCJSqlParserUtil.parse")
        .isNotEmpty()
        .allSatisfy(r -> assertThat(r.getLoggerName()).startsWith("net.sf.jsqlparser."));

    records.clear();
    CastExpression.DataType.from(MARKER);
    assertThat(records)
        .as("a JSqlParser record that carries its input")
        .anySatisfy(r -> assertThat(String.valueOf(r.getMessage())).contains(MARKER));
    assertThatThrownBy(this::assertNoLoggedMarker).isInstanceOf(AssertionError.class);
    records.clear();
  }

  @Test
  void parseFailuresAndTimeoutsAroundTheMarkerLeakNothing() throws Exception {
    List<String> failing =
        List.of(
            "SELEC " + MARKER,
            "SELECT a FROM t " + MARKER + " " + MARKER,
            "SELECT " + MARKER + " FROM WHERE",
            "SELECT '" + MARKER + "' FROM",
            "SELECT a FROM t WHERE " + MARKER + " ===",
            "INSERT INTO " + MARKER + " VALUES (1)",
            "SELECT a AS " + MARKER + " FROM t FOR UPDATE");
    for (DatabaseType type : DatabaseType.values()) {
      for (String sql : failing) {
        SqlInspection result = inspectWithoutThrowing(InspectorCorpus.INSPECTOR, type, sql);
        assertThat(result.accepted()).isFalse();
        assertThat(result.toString()).doesNotContain(MARKER);
      }
    }
    SqlInspector oneMillisecond =
        new JSqlParserSqlInspector(
            1, NamedParameterSql::parse, CCJSqlParserUtil::newParser, () -> {});
    String large = "SELECT " + MARKER + ("+" + MARKER).repeat(5_000) + " FROM t";
    SqlInspection timedOut = inspectWithoutThrowing(oneMillisecond, DatabaseType.MARIADB, large);
    assertThat(timedOut).isEqualTo(SqlInspection.reject(SqlRejectionReason.PARSE_TIMEOUT));
    assertThat(timedOut.toString()).doesNotContain(MARKER);
    assertNoLoggedMarker();

    // 대조: JSqlParser 자신의 예외는 표시를 담는다. 검사기가 그것을 밖으로 내지 않는다는 것이 이 시험의 요점이다.
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Throwable raw =
          catchThrowable(
              () ->
                  CCJSqlParserUtil.parseStatements(
                      CCJSqlParserUtil.newParser("SELECT a FROM t " + MARKER + " " + MARKER),
                      executor));
      assertThat(chainText(raw)).contains(MARKER);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void nullArgumentsThrowAFixedMessageWithoutTheSql() {
    String sql = "SELECT a FROM " + MARKER;
    Throwable nullType = catchThrowable(() -> InspectorCorpus.INSPECTOR.inspect(null, sql));
    assertThat(nullType)
        .isInstanceOf(NullPointerException.class)
        .hasMessage(JSqlParserSqlInspector.TYPE_REQUIRED);
    assertThat(chainText(nullType)).doesNotContain(MARKER);

    assertThatThrownBy(() -> InspectorCorpus.INSPECTOR.inspect(DatabaseType.POSTGRESQL, null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage(JSqlParserSqlInspector.SQL_REQUIRED)
        .hasNoCause();
  }

  private void assertNoLeak(Case c) {
    SqlInspection result = inspectWithoutThrowing(InspectorCorpus.INSPECTOR, c.type(), c.sql());
    assertThat(result).as(c.toString()).isEqualTo(c.expected());
    assertThat(result.toString()).doesNotContain(MARKER);
  }

  private static SqlInspection inspectWithoutThrowing(
      SqlInspector inspector, DatabaseType type, String sql) {
    SqlInspection[] result = new SqlInspection[1];
    Throwable thrown = catchThrowable(() -> result[0] = inspector.inspect(type, sql));
    assertThat(thrown).as("inspect throws nothing").isNull();
    return result[0];
  }

  private void assertNoLoggedMarker() {
    synchronized (records) {
      for (LogRecord logRecord : records) {
        assertThat(String.valueOf(logRecord.getMessage())).doesNotContain(MARKER);
        if (logRecord.getParameters() != null) {
          for (Object parameter : logRecord.getParameters()) {
            assertThat(String.valueOf(parameter)).doesNotContain(MARKER);
          }
        }
        assertThat(chainText(logRecord.getThrown())).doesNotContain(MARKER);
      }
    }
  }

  /** 예외와 그 원인들의 메시지와 toString. */
  private static String chainText(Throwable throwable) {
    StringBuilder text = new StringBuilder();
    int depth = 0;
    for (Throwable t = throwable; t != null && depth < 32; t = t.getCause(), depth++) {
      text.append(t).append('\n').append(t.getMessage()).append('\n');
    }
    return text.toString();
  }
}
