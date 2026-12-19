package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import org.junit.jupiter.api.Test;

/** P2-03 AC4 (F4, F5): SQL Server (QUOTED_IDENTIFIER on) 규칙. */
class SqlLexerSqlServerTest {

  private static NamedParameterSql parse(String sql) {
    return NamedParameterSql.parse(DatabaseType.MSSQL, sql);
  }

  @Test
  void bracketIdentifiersHideColons() {
    NamedParameterSql parsed = parse("SELECT [a:b], [a]]:b], [x;?] FROM t WHERE c = :c");

    assertThat(names(parsed)).containsExactly("c");
    assertThat(parsed.findings()).isEmpty();
    assertThat(parsed.separatorCount()).isZero();
  }

  @Test
  void blockCommentsAreNested() {
    NamedParameterSql parsed = parse("SELECT /* /* :x */ :y */ :z FROM t");

    assertThat(names(parsed)).containsExactly("z");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void aStaticMethodCallIsNotAParameter() {
    NamedParameterSql parsed = parse("SELECT geography::Point(47.65, -122.34, 4326)");

    assertThat(parsed.occurrences()).isEmpty();
    assertThat(parsed.findings()).isEmpty();
    assertThat(names(parse("SELECT geography::Point(:lat, :lon, 4326)")))
        .containsExactly("lat", "lon");
  }

  @Test
  void nationalStringsVariablesAndTempTablesArePlainText() {
    NamedParameterSql parsed =
        parse("SELECT N':x', @v, @@ROWCOUNT FROM #temp WHERE a = :y AND b = ##g");

    assertThat(names(parsed)).containsExactly("y");
    assertThat(parsed.findings()).isEmpty();
  }

  @Test
  void otherDialectsQuotingIsPlainText() {
    assertThat(names(parse("SELECT `a:b` FROM t"))).containsExactly("b");
    assertThat(parse("SELECT $1 FROM t").findings()).isEmpty();
  }
}
