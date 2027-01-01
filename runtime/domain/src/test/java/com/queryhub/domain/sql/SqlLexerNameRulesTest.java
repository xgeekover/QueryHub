package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.findingStarts;
import static com.queryhub.domain.sql.SqlLexTestSupport.kinds;
import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** P2-03 AC5 (F2): 이름 규칙 {@code [A-Za-z_][A-Za-z0-9_]{0,63}} (사람의 결정 R2). */
class SqlLexerNameRulesTest {

  private static final String NAME_64 = "a" + "b".repeat(63);
  private static final String NAME_65 = "a" + "b".repeat(64);

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aSixtyFourCharacterNameIsAccepted(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "SELECT * FROM t WHERE a = :" + NAME_64 + " AND b = 1");

    assertThat(names(parsed)).containsExactly(NAME_64);
    assertThat(parsed.findings()).isEmpty();
    assertThat(NamedParameterSql.MAX_NAME_LENGTH).isEqualTo(64);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aSixtyFiveCharacterRunIsAnInvalidNameAndIsNotTruncated(DatabaseType type) {
    String sql = "SELECT * FROM t WHERE a = :" + NAME_65 + " AND b = :b";
    NamedParameterSql parsed = parse(type, sql);

    assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.INVALID_PARAMETER_NAME);
    assertThat(findingStarts(parsed)).containsExactly(sql.indexOf(':'));
    assertThat(names(parsed)).containsExactly("b");
    assertThat(parsed.parameterNames()).extracting(ParameterName::value).containsExactly("b");
    assertThat(parsed.hasLexicalErrors()).isFalse();
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void namesMayStartWithAnUnderscoreAndContainDigits(DatabaseType type) {
    assertThat(names(parse(type, "SELECT :_a1, :_, :A_9z FROM t")))
        .containsExactly("_a1", "_", "A_9z");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void nonAsciiLettersOrDigitsOrADollarAfterTheColonOrTheNameMakeAnInvalidName(DatabaseType type) {
    for (String bad : List.of(":é", ":이름", ":a이", ":ab$", ":$a", ":a\uD835\uDC9C", ":١")) {
      String sql = "SELECT 1 FROM t WHERE x = " + bad + " AND y = :ok";
      NamedParameterSql parsed = parse(type, sql);

      assertThat(kinds(parsed))
          .as("%s %s", type, bad)
          .containsExactly(SqlLexFindingKind.INVALID_PARAMETER_NAME);
      assertThat(findingStarts(parsed)).as("%s %s", type, bad).containsExactly(sql.indexOf(bad));
      assertThat(names(parsed)).as("%s %s", type, bad).containsExactly("ok");
    }
  }

  /**
   * 결합 문자, 기호, NBSP 처럼 공백이 아닌 ASCII 밖의 글자도 이름을 깬다 (리뷰 R4): {@code :a} 뒤의 U+0301 은 {@code :á} 로 보인다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void anyNonWhitespaceNonAsciiCharacterAfterTheColonOrTheNameMakesAnInvalidName(
      DatabaseType type) {
    for (String bad :
        List.of(":a\u0301", ":a\u20ac", ":a\u00b7b", ":\u20ac", ":a\u00a0", ":\u0301a")) {
      String sql = "SELECT 1 FROM t WHERE x = " + bad + " AND y = :ok";
      NamedParameterSql parsed = parse(type, sql);

      assertThat(kinds(parsed))
          .as("%s %s", type, bad)
          .containsExactly(SqlLexFindingKind.INVALID_PARAMETER_NAME);
      assertThat(findingStarts(parsed)).as("%s %s", type, bad).containsExactly(sql.indexOf(bad));
      assertThat(names(parsed)).as("%s %s", type, bad).containsExactly("ok");
    }
  }

  /** 공백인 ASCII 밖의 글자(U+2003)는 이름을 끝낸다. PostgreSQL 에서만 식별자 글자이므로 이름을 깬다. */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aNonAsciiSpaceAfterTheNameEndsItExceptInPostgreSql(DatabaseType type) {
    String sql = "SELECT 1 FROM t WHERE x = :a\u2003AND y = :ok";
    NamedParameterSql parsed = parse(type, sql);

    if (type == DatabaseType.POSTGRESQL) {
      assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.INVALID_PARAMETER_NAME);
      assertThat(findingStarts(parsed)).containsExactly(sql.indexOf(":a"));
      assertThat(names(parsed)).containsExactly("ok");
    } else {
      assertThat(parsed.findings()).isEmpty();
      assertThat(names(parsed)).containsExactly("a", "ok");
    }
  }

  /**
   * {@code #} (ORACLE·MSSQL)와 {@code @} (MSSQL)는 그 방언의 식별자 글자이므로 이름을 깬다 (리뷰 R3). 다른 방언에서는 이름 뒤의
   * 연산자나 주석이다.
   */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aDialectIdentifierCharacterAfterTheNameMakesAnInvalidName(DatabaseType type) {
    String hash = "SELECT 1 FROM t WHERE x = :a#b AND y = :ok";
    String at = "SELECT 1 FROM t WHERE x = :a@b AND y = :ok";
    String hashFirst = "SELECT 1 FROM t WHERE x = :#a AND y = :ok";
    NamedParameterSql parsedHash = parse(type, hash);
    NamedParameterSql parsedAt = parse(type, at);
    NamedParameterSql parsedHashFirst = parse(type, hashFirst);

    switch (type) {
      case MARIADB -> {
        // # 는 줄 주석이다.
        assertThat(names(parsedHash)).containsExactly("a");
        assertThat(parsedHash.findings()).isEmpty();
        assertThat(names(parsedAt)).containsExactly("a", "ok");
        assertThat(parsedAt.findings()).isEmpty();
      }
      case POSTGRESQL -> {
        assertThat(names(parsedHash)).containsExactly("a", "ok");
        assertThat(parsedHash.findings()).isEmpty();
        assertThat(names(parsedAt)).containsExactly("a", "ok");
        assertThat(parsedAt.findings()).isEmpty();
        assertThat(names(parsedHashFirst)).containsExactly("ok");
        assertThat(parsedHashFirst.findings()).isEmpty();
      }
      case ORACLE -> {
        assertInvalidAt(parsedHash, hash.indexOf(":a#b"));
        assertThat(names(parsedAt)).containsExactly("a", "ok");
        assertThat(parsedAt.findings()).isEmpty();
        assertInvalidAt(parsedHashFirst, hashFirst.indexOf(":#a"));
      }
      case MSSQL -> {
        assertInvalidAt(parsedHash, hash.indexOf(":a#b"));
        assertInvalidAt(parsedAt, at.indexOf(":a@b"));
        assertInvalidAt(parsedHashFirst, hashFirst.indexOf(":#a"));
      }
      default -> throw new AssertionError(type);
    }
  }

  private static void assertInvalidAt(NamedParameterSql parsed, int start) {
    assertThat(kinds(parsed)).containsExactly(SqlLexFindingKind.INVALID_PARAMETER_NAME);
    assertThat(findingStarts(parsed)).containsExactly(start);
    assertThat(names(parsed)).containsExactly("ok");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aColonFollowedByWhitespaceEqualsOrAParenthesisIsNotAParameter(DatabaseType type) {
    for (String sql :
        List.of(
            "SET @a := 1",
            "SELECT a : x FROM t",
            "SELECT f(a:) FROM t",
            "SELECT 1 FROM t WHERE a = :",
            "SELECT a:\tb FROM t")) {
      NamedParameterSql parsed = parse(type, sql);

      assertThat(parsed.occurrences()).as("%s %s", type, sql).isEmpty();
      // P2-07a: ojdbc 는 := 밖의 홀로 선 콜론을 이름 붙은 자리표의 시작으로 읽을 수 있다 (SqlLexerDriverTextTest).
      boolean ambiguous = type == DatabaseType.ORACLE && !sql.contains(":=");
      assertThat(kinds(parsed))
          .as("%s %s", type, sql)
          .isEqualTo(ambiguous ? List.of(SqlLexFindingKind.AMBIGUOUS_QUOTE) : List.of());
    }
  }

  @Test
  void parameterNameAcceptsOnlyTheRule() {
    assertThat(new ParameterName(NAME_64).value()).isEqualTo(NAME_64);
    assertThat(new ParameterName("_a1").toString()).isEqualTo("_a1");
    assertThat(ParameterName.isValid(null)).isFalse();
    assertThat(ParameterName.isValid("ok")).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "1a", "a-b", "a b", "é", "a$", "$a", ":a"})
  void parameterNameRefusesOtherValuesWithAFixedMessage(String value) {
    assertThatThrownBy(() -> new ParameterName(value))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ParameterName.INVALID_MESSAGE);
  }

  @Test
  void parameterNameRefusesNullAndSixtyFiveCharacters() {
    assertThatThrownBy(() -> new ParameterName(null))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("value");
    assertThatThrownBy(() -> new ParameterName(NAME_65))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(ParameterName.INVALID_MESSAGE);
  }
}
