package com.queryhub.domain.sqldefinition;

import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P2-06a AC08, AC09: 거부의 분류와 메시지는 고정이고, 이 패키지의 toString 과 메시지에 사용자가 쓴 글이 없다. */
class SqlDefinitionExceptionTest {

  /** 어디에도 나오면 안 되는 표지 글. 코드와 파라미터 이름으로도 쓸 수 있는 글자로 만든다. */
  private static final String MARKER = "qhMarker7f3e";

  /** 수로 쓰는 표지 글. */
  private static final String NUMBER = "70331";

  private static final ParameterName NAME = new ParameterName(MARKER);

  @Test
  void kindsHaveFixedMessagesAndErrorCodes() {
    assertThat(Kind.values())
        .extracting(Kind::name, Kind::errorCode, Kind::message)
        .containsExactly(
            tuple("INVALID_DEFINITION", ErrorCode.INVALID_PARAMETER, "SQL 정의가 올바르지 않습니다."),
            tuple(
                "INVALID_PARAMETER_DEFINITION",
                ErrorCode.INVALID_PARAMETER,
                "SQL 파라미터의 정의가 올바르지 않습니다."),
            tuple(
                "PARAMETER_MISMATCH",
                ErrorCode.INVALID_PARAMETER,
                "SQL 의 파라미터와 파라미터 정의가 서로 맞지 않습니다."));
  }

  /** 규칙을 만드는 쪽이 아무것도 바꾸지 않아도 규칙의 실패는 이 예외다: 분류, 필드, 오류 코드가 있어서 500 (INTERNAL_ERROR) 이 될 수 없다. */
  @Test
  void aRuleThatCannotBeMadeIsThisExceptionWithoutAnyConversion() {
    Throwable thrown =
        catchThrowable(
            () -> new ValidationRule(STRING, null, null, "(" + MARKER, null, null, null));

    assertThat(thrown).isInstanceOf(SqlDefinitionException.class);
    SqlDefinitionException refusal = (SqlDefinitionException) thrown;
    assertThat(refusal.kind()).isEqualTo(Kind.INVALID_PARAMETER_DEFINITION);
    assertThat(refusal.field()).isEqualTo("validationRule");
    assertThat(refusal.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    assertThat(refusal.parameterNames()).isEmpty();
    assertThat(refusal.mismatch()).isNull();
    assertThat(refusal).hasMessage("SQL 파라미터의 정의가 올바르지 않습니다. 필드: validationRule");
    assertThat(((ValidationRuleException) refusal).problem())
        .isEqualTo(ValidationRuleProblem.PATTERN_SYNTAX_ERROR);
  }

  private static SqlParameterDefinition text(String defaultValue, String description) {
    ValidationRule rule =
        new ValidationRule(STRING, 1, 40, MARKER + "[0-9]?", null, null, List.of(MARKER));
    return new SqlParameterDefinition(NAME, STRING, true, false, defaultValue, description, rule);
  }

  private static SqlParameterDefinition number(String defaultValue) {
    ValidationRule rule =
        new ValidationRule(INTEGER, null, null, null, NUMBER, NUMBER, List.of(NUMBER));
    return new SqlParameterDefinition(
        new ParameterName("n"), INTEGER, false, false, defaultValue, null, rule);
  }

  private static SqlDefinitionContent content(
      String name, String description, String sql, SqlParameterDefinition... parameters) {
    return new SqlDefinitionContent(
        new SqlCode(MARKER),
        name,
        description,
        new ConnectionId("c1"),
        sql,
        true,
        List.of(parameters));
  }

  @Test
  void noToStringShowsWhatTheUserWrote() {
    String sql = "SELECT " + MARKER + " FROM t WHERE a = :" + MARKER + " AND n = :n";
    SqlDefinitionContent content =
        content(MARKER, MARKER, sql, text(MARKER, MARKER), number(NUMBER));
    SqlParameterMatch match =
        SqlParameterMatch.of(NamedParameterSql.parse(DatabaseType.ORACLE, sql), List.of());

    assertThat(match.missing()).contains(NAME);
    assertHidden(content.code());
    assertHidden(content);
    content.parameters().forEach(SqlDefinitionExceptionTest::assertHidden);
    content.parameters().forEach(parameter -> assertHidden(parameter.validationRule()));
    assertHidden(new BoundedPattern(MARKER));
    assertHidden(match);
    assertHidden(
        new SqlDefinition(new SqlDefinitionId("d1"), 1, content, Instant.EPOCH, Instant.EPOCH));
    assertHidden(new SqlDefinitionVersion(1, content, Instant.EPOCH));
    assertThat(content)
        .hasToString(
            "SqlDefinitionContent[connectionId=c1, sqlLength="
                + sql.length()
                + ", enabled=true, parameterCount=2]");
    assertThat(match)
        .hasToString(
            "SqlParameterMatch[missingCount=2, unusedCount=0, misplacedCollectionCount=0,"
                + " tooManyBinds=false]");
  }

  @Test
  void noExceptionShowsWhatTheUserWrote() {
    List<Runnable> refused =
        List.of(
            () -> new SqlDefinitionId(MARKER + " "),
            () -> new SqlCode(MARKER + " "),
            () -> content(MARKER + " ", null, "SELECT 1"),
            () -> content("n", MARKER.repeat(100), "SELECT 1"),
            () -> content("n", null, MARKER.repeat(10_000)),
            () -> content("n", null, "SELECT 1", text(null, null), text(null, null)),
            () -> text(MARKER + "x", null),
            () -> text(null, MARKER.repeat(100)),
            () -> number(MARKER),
            () -> number(NUMBER + "1"),
            () -> new ValidationRule(STRING, null, null, "(" + MARKER, null, null, null),
            () -> new ValidationRule(INTEGER, null, null, null, MARKER, null, null),
            () -> new ValidationRule(STRING, null, null, null, null, null, List.of(MARKER, MARKER)),
            () -> number(null).validationRule().check(MARKER),
            () ->
                SqlParameterMatch.of(
                        NamedParameterSql.parse(DatabaseType.ORACLE, "SELECT :" + MARKER),
                        List.of())
                    .requireMatch(),
            () ->
                SqlParameterMatch.of(
                    NamedParameterSql.parse(DatabaseType.ORACLE, "SELECT '" + MARKER), List.of()));
    for (Runnable make : refused) {
      Throwable thrown = catchThrowable(make::run);
      assertThat(thrown).isInstanceOf(RuntimeException.class).hasNoCause();
      assertHidden(thrown);
      if (thrown instanceof SqlDefinitionException refusal) {
        assertThat(refusal.clientMessage())
            .isEqualTo(refusal.kind().message() + " 필드: " + refusal.field());
      }
    }
  }

  private static void assertHidden(Object value) {
    assertThat(value.toString()).doesNotContainIgnoringCase(MARKER).doesNotContain(NUMBER);
  }
}
