package com.queryhub.domain.sqldefinition;

import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** P2-06a AC09 (명세 7절, 사람의 결정 R3): SQL 의 파라미터와 파라미터 정의의 일치. */
class SqlParameterMatchTest {

  private static final ValidationRule NO_RULE =
      new ValidationRule(INTEGER, null, null, null, null, null, null);

  private static SqlParameterDefinition scalar(String name) {
    return new SqlParameterDefinition(
        new ParameterName(name), INTEGER, true, false, null, null, NO_RULE);
  }

  private static SqlParameterDefinition collection(String name) {
    return new SqlParameterDefinition(
        new ParameterName(name), INTEGER, true, true, null, null, NO_RULE);
  }

  private static SqlParameterMatch match(
      DatabaseType type, String sql, SqlParameterDefinition... parameters) {
    return SqlParameterMatch.of(NamedParameterSql.parse(type, sql), List.of(parameters));
  }

  private static SqlParameterMatch match(String sql, SqlParameterDefinition... parameters) {
    return match(DatabaseType.POSTGRESQL, sql, parameters);
  }

  private static List<ParameterName> names(String... names) {
    return List.of(names).stream().map(ParameterName::new).toList();
  }

  private static void assertMatches(SqlParameterMatch match) {
    assertThat(match).isEqualTo(new SqlParameterMatch(List.of(), List.of(), List.of(), false));
    assertThatCode(match::requireMatch).doesNotThrowAnyException();
  }

  private static void assertRefused(SqlParameterMatch match) {
    SqlDefinitionException refusal =
        catchThrowableOfType(SqlDefinitionException.class, match::requireMatch);
    assertThat(refusal.kind()).isEqualTo(Kind.PARAMETER_MISMATCH);
    assertThat(refusal.field()).isEqualTo("parameters");
    assertThat(refusal.mismatch()).isSameAs(match);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void theSameNamesInAnyOrderMatch(DatabaseType type) {
    assertMatches(
        match(
            type,
            "SELECT a FROM t WHERE a = :a AND b = :b AND c = :a AND d = ':x' -- :y",
            scalar("b"),
            scalar("a")));
    assertMatches(match(type, "SELECT 1 FROM t"));
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void allMissingAndAllUnusedNamesAreReportedAtOnceInAStableOrder(DatabaseType type) {
    SqlParameterMatch match =
        match(
            type,
            "SELECT a FROM t WHERE a = :m2 AND b = :ok AND c = :m1 AND d = :m2 AND e = :m3",
            scalar("u3"),
            scalar("ok"),
            collection("u1"),
            scalar("u2"));

    assertThat(match.missing()).isEqualTo(names("m2", "m1", "m3"));
    assertThat(match.unused()).isEqualTo(names("u3", "u1", "u2"));
    assertThat(match.misplacedCollections()).isEmpty();
    assertThat(match.tooManyBinds()).isFalse();
    assertRefused(match);
  }

  @Test
  void aMissingOrAnUnusedNameAloneIsRefused() {
    assertRefused(match("SELECT a FROM t WHERE a = :a"));
    assertRefused(match("SELECT a FROM t", scalar("a")));
  }

  @Test
  void namesThatDifferOnlyInCaseDoNotMatch() {
    SqlParameterMatch match = match("SELECT a FROM t WHERE a = :id", scalar("ID"));

    assertThat(match.missing()).isEqualTo(names("id"));
    assertThat(match.unused()).isEqualTo(names("ID"));
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionIsAcceptedAsTheSoleItemOfInAndNotIn(DatabaseType type) {
    for (String condition :
        List.of(
            "a IN (:ids)",
            "a NOT IN (:ids)",
            "a not in\n( /* ids */ :ids )",
            "a IN (:ids) AND b NOT IN (:ids)")) {
      assertMatches(match(type, "SELECT a FROM t WHERE " + condition, collection("ids")));
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionIsRefusedAnywhereElse(DatabaseType type) {
    for (String condition :
        List.of(
            "a = :ids",
            "a IN (:ids, 1)",
            "a IN (1, :ids)",
            "a IN (:ids, :ids)",
            "a IN ((:ids))",
            "a IN (abs(:ids))",
            "a = abs(:ids)",
            // 한 자리라도 어긋나면 거부한다.
            "a IN (:ids) AND b = :ids",
            "a = :ids AND b IN (:ids)")) {
      SqlParameterMatch match =
          match(type, "SELECT a FROM t WHERE " + condition, collection("ids"));
      assertThat(match.misplacedCollections()).as(condition).isEqualTo(names("ids"));
      assertThat(match.missing()).isEmpty();
      assertThat(match.unused()).isEmpty();
      assertRefused(match);
    }
  }

  @Test
  void aScalarMayStandAnywhere() {
    assertMatches(match("SELECT a FROM t WHERE a IN (:a) AND b IN (:a, 1)", scalar("a")));
  }

  @Test
  void everyKindOfDifferenceIsReportedAtOnce() {
    SqlParameterMatch match =
        match(
            "SELECT a FROM t WHERE a = :c2 AND b = :m AND c = :c1 AND d IN (:c3) AND e = :c2",
            collection("c1"),
            collection("c2"),
            collection("c3"),
            scalar("u"));

    assertThat(match.missing()).isEqualTo(names("m"));
    assertThat(match.unused()).isEqualTo(names("u"));
    assertThat(match.misplacedCollections()).isEqualTo(names("c2", "c1"));
  }

  /** 목록의 원소가 하나뿐이어도 쓰인 자리마다 값을 하나 묶는다. */
  @Test
  void moreThan2000PlacesCanNeverRun() {
    String most = "SELECT a FROM t WHERE a IN (:ids)" + " AND b = :b".repeat(1_999);

    assertMatches(match(most, scalar("b"), collection("ids")));

    SqlParameterMatch tooMany =
        match(most + " AND c NOT IN (:ids)", scalar("b"), collection("ids"));
    assertThat(tooMany).isEqualTo(new SqlParameterMatch(List.of(), List.of(), List.of(), true));
    assertRefused(tooMany);
  }

  /** 부르는 쪽이 SQL 검사기로 먼저 거부해야 한다. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT a FROM qh_marker WHERE a = :a AND b = ?",
        "SELECT a FROM qh_marker WHERE a = :a AND b = :1",
        "SELECT a FROM t WHERE a = :a AND b = 'qh_marker"
      })
  void sqlWithFindingsIsNotCompared(String sql) {
    assertThat(catchThrowable(() -> match(sql, scalar("a"))))
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(SqlParameterMatch.HAS_FINDINGS)
        .hasNoCause();
  }

  @Test
  void theResultCannotBeChanged() {
    List<ParameterName> given = new ArrayList<>(names("a"));
    SqlParameterMatch match = new SqlParameterMatch(given, given, given, false);
    given.clear();

    assertThat(match.missing()).hasSize(1).isUnmodifiable();
    assertThat(match.unused()).hasSize(1).isUnmodifiable();
    assertThat(match.misplacedCollections()).hasSize(1).isUnmodifiable();
  }
}
