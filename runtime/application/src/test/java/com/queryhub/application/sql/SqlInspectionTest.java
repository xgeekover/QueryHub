package com.queryhub.application.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P2-04 AC10 (F6, F7): 검사기 포트의 결과 값과 이유 코드. */
class SqlInspectionTest {

  private static final String MARKER = "qh_marker_p204";

  /** ADR-036 과 F7 의 이유 코드, 그 순서 그대로 (운영 코드와 따로 적은 사본). */
  private static final List<String> REASONS =
      List.of(
          "EMPTY_SQL",
          "SQL_TOO_LONG",
          "LEXICAL_ERROR",
          "EXECUTABLE_COMMENT",
          "MULTIPLE_STATEMENTS",
          "POSITIONAL_PARAMETER",
          "INVALID_PARAMETER_NAME",
          "PARSE_FAILED",
          "PARSE_TIMEOUT",
          "NOT_SELECT",
          "DATA_MODIFYING_CTE",
          "SELECT_INTO",
          "LOCKING_CLAUSE",
          "FORBIDDEN_FUNCTION");

  @Test
  void theReasonCodesAreExactlyTheFourteenOfAdr036InOrder() {
    assertThat(Arrays.stream(SqlRejectionReason.values()).map(Enum::name))
        .containsExactlyElementsOf(REASONS);
  }

  @Test
  void theLengthLimitIsOneHundredThousandCharacters() {
    assertThat(SqlInspector.MAX_SQL_LENGTH).isEqualTo(100_000);
    // 저장할 수 있는 SQL 을 검사기가 길이로 거부하지 않는다 (P2-06a).
    assertThat(SqlDefinitionContent.MAX_SQL_LENGTH).isEqualTo(SqlInspector.MAX_SQL_LENGTH);
  }

  /** 글을 담는 자리는 실행할 글 하나뿐이다 (P2-07a): 필드 하나와 그것을 돌려주는 메서드 하나. 원문을 담을 자리는 없다. */
  @Test
  void theOnlyTextOfAnInspectionIsTheExecutableSql() {
    List<Class<?>> textTypes = List.of(String.class, CharSequence.class, char[].class);

    assertThat(SqlInspection.class.getDeclaredFields())
        .filteredOn(field -> !Modifier.isStatic(field.getModifiers()))
        .filteredOn(field -> textTypes.contains(field.getType()))
        .extracting(Field::getName)
        .containsExactly("executableSql");
    assertThat(SqlInspection.class.getMethods())
        .filteredOn(method -> textTypes.contains(method.getReturnType()))
        .extracting(Method::getName)
        .containsExactlyInAnyOrder("toString", "executableSql");
  }

  @Test
  void anAcceptCarriesTheExecutableSqlAndARejectHasNone() {
    assertThat(SqlInspection.accept(List.of(), "SELECT 1").executableSql()).isEqualTo("SELECT 1");
    SqlInspection rejected = SqlInspection.reject(SqlRejectionReason.NOT_SELECT);
    assertThatThrownBy(rejected::executableSql)
        .isExactlyInstanceOf(IllegalStateException.class)
        .hasMessage(SqlInspection.REJECTED);
    assertThatThrownBy(() -> SqlInspection.accept(List.of(), null))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage(SqlInspection.EXECUTABLE_SQL_REQUIRED);
  }

  @Test
  void toStringShowsTheVerdictReasonAndCountButNoSqlOrNames() {
    String acceptedSql =
        "SELECT '" + MARKER + "' AS x FROM t WHERE a = :" + MARKER + " AND b = :id AND c = :id";
    NamedParameterSql accepted = NamedParameterSql.parse(DatabaseType.POSTGRESQL, acceptedSql);
    NamedParameterSql rejected =
        NamedParameterSql.parse(
            DatabaseType.POSTGRESQL, "SELECT " + MARKER + " FROM t WHERE a = ?");
    assertThat(accepted.hasFindings()).isFalse();
    assertThat(rejected.hasFindings()).isTrue();

    SqlInspection accept = SqlInspection.accept(accepted.parameterNames(), acceptedSql);
    SqlInspection reject = SqlInspection.reject(SqlRejectionReason.POSITIONAL_PARAMETER);

    assertThat(accept.toString())
        .isEqualTo("SqlInspection[verdict=ACCEPT, parameterCount=2]")
        .doesNotContain(MARKER);
    assertThat(reject.toString())
        .isEqualTo("SqlInspection[verdict=REJECT, reason=POSITIONAL_PARAMETER]")
        .doesNotContain(MARKER);
  }

  @Test
  void anAcceptHasTheNamesInFirstSeenOrderAndNoReason() {
    NamedParameterSql parsed =
        NamedParameterSql.parse(DatabaseType.MSSQL, "SELECT :b, :a, :b FROM t WHERE c IN (:ids)");

    SqlInspection inspection = SqlInspection.accept(parsed.parameterNames(), parsed.sql());

    assertThat(inspection.verdict()).isEqualTo(SqlInspection.Verdict.ACCEPT);
    assertThat(inspection.accepted()).isTrue();
    assertThat(inspection.reason()).isEmpty();
    assertThat(inspection.parameterNames())
        .extracting(ParameterName::value)
        .containsExactly("b", "a", "ids");
    assertThatThrownBy(() -> inspection.parameterNames().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(SqlInspection.accept(List.of(), "").parameterNames()).isEmpty();
  }

  @Test
  void aRejectHasOneReasonAndNoNames() {
    for (SqlRejectionReason reason : SqlRejectionReason.values()) {
      SqlInspection inspection = SqlInspection.reject(reason);

      assertThat(inspection.verdict()).isEqualTo(SqlInspection.Verdict.REJECT);
      assertThat(inspection.accepted()).isFalse();
      assertThat(inspection.reason()).contains(reason);
      assertThat(inspection.parameterNames()).isEmpty();
    }
  }

  @Test
  void theFactoriesRefuseMissingOrRepeatedValuesWithFixedMessages() {
    ParameterName name = new ParameterName(MARKER);

    assertThatThrownBy(() -> SqlInspection.reject(null))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("reason");
    assertThatThrownBy(() -> SqlInspection.accept(null, ""))
        .isExactlyInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> SqlInspection.accept(Arrays.asList(name, null), ""))
        .isExactlyInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> SqlInspection.accept(List.of(name, new ParameterName(MARKER)), ""))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(SqlInspection.DUPLICATE_PARAMETER_NAME)
        .message()
        .doesNotContain(MARKER);
  }

  @Test
  void inspectionsWithTheSameValuesAreEqual() {
    List<ParameterName> names = List.of(new ParameterName("a"), new ParameterName("b"));

    assertThat(SqlInspection.accept(names, "x"))
        .isEqualTo(
            SqlInspection.accept(List.of(new ParameterName("a"), new ParameterName("b")), "x"))
        .hasSameHashCodeAs(SqlInspection.accept(names, "x"))
        .isNotEqualTo(
            SqlInspection.accept(List.of(new ParameterName("b"), new ParameterName("a")), "x"))
        .isNotEqualTo(SqlInspection.accept(names, "y"))
        .isNotEqualTo(SqlInspection.reject(SqlRejectionReason.NOT_SELECT));
    assertThat(SqlInspection.reject(SqlRejectionReason.NOT_SELECT))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.NOT_SELECT))
        .isNotEqualTo(SqlInspection.reject(SqlRejectionReason.SELECT_INTO));
  }
}
