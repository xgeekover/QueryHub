package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.repeatTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.queryhub.domain.connection.DatabaseType;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-03 AC11: 한 번 읽기는 입력 길이에 비례한다 (정규식과 재귀가 없다). 20 만 자의 나쁜 입력도 짧게 끝나고, 1 만 겹 중첩 주석도 스택을 쓰지 않는다.
 * 입력은 언제나 같다 (무작위 없음). 10 초는 게이트 부하를 생각한 넉넉한 한도다.
 */
class SqlLexerRobustnessTest {

  private static final int LENGTH = 200_000;
  private static final Duration LIMIT = Duration.ofSeconds(10);

  /** 반복해서 20 만 자로 만드는 조각: 따옴표, 주석, 달러 인용, 콜론, 물음표, 괄호, 접두사, 긴 이름. */
  private static final List<String> UNITS =
      List.of(
          "'", "''", "\"", "`", "[", "]", "\\'", "\\", "/*", "*/", "/*/", "--", "-", "#", "$", "$$",
          "$a$", "$a", "$1", ":", "::", ":a", ":1", ":é", "?", ";", "(", "IN (:a", "IN (:a)", "q'[",
          "nq'", "E'\\", "a", "é", " ");

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void adversarialInputsOfTwoHundredThousandCharactersAreLexedQuickly(DatabaseType type) {
    for (String unit : UNITS) {
      String sql = repeatTo(unit, LENGTH);

      NamedParameterSql parsed =
          assertTimeoutPreemptively(LIMIT, () -> NamedParameterSql.parse(type, sql), unit);

      assertThat(parsed.sql()).as(unit).hasSize(LENGTH);
    }
    String longName = ":" + "a".repeat(LENGTH - 1);
    NamedParameterSql parsed =
        assertTimeoutPreemptively(LIMIT, () -> NamedParameterSql.parse(type, longName));
    assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.INVALID_PARAMETER_NAME);

    String quoteThenText = "'" + "a".repeat(LENGTH - 1);
    NamedParameterSql open =
        assertTimeoutPreemptively(LIMIT, () -> NamedParameterSql.parse(type, quoteThenText));
    assertThat(open.hasLexicalErrors()).isTrue();
  }

  @ParameterizedTest
  @EnumSource(
      value = DatabaseType.class,
      names = {"POSTGRESQL", "MSSQL"})
  void commentsNestedTenThousandDeepNeedNoStack(DatabaseType type) {
    // 여는 /* 뒤에 공백을 둔다: PostgreSQL 에서 /*/ 는 AMBIGUOUS_QUOTE 다 (PgJDBC 는 바로 닫는다).
    String nested = "SELECT " + "/* ".repeat(10_000) + " :x ; " + "*/".repeat(10_000) + " :y";

    NamedParameterSql parsed =
        assertTimeoutPreemptively(LIMIT, () -> NamedParameterSql.parse(type, nested));

    assertThat(names(parsed)).containsExactly("y");
    assertThat(parsed.findings()).isEmpty();
    assertThat(parsed.separatorCount()).isZero();

    String oneShort = "SELECT " + "/* ".repeat(10_000) + "*/".repeat(9_999) + " :x";
    NamedParameterSql open =
        assertTimeoutPreemptively(LIMIT, () -> NamedParameterSql.parse(type, oneShort));
    assertThat(open.occurrences()).isEmpty();
    assertThat(kinds(open)).containsExactly(SqlLexFindingKind.UNTERMINATED_COMMENT);
    assertThat(open.findings().get(0).start()).isEqualTo("SELECT ".length());
  }
}
