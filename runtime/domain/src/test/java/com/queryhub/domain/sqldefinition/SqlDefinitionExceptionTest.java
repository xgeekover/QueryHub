package com.queryhub.domain.sqldefinition;

import static com.queryhub.domain.sqldefinition.ParameterDataType.INTEGER;
import static com.queryhub.domain.sqldefinition.ParameterDataType.STRING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P2-06a AC08, AC09, P2-06b AC20: 실패의 분류와 메시지는 고정이고, 이 패키지의 toString 과 메시지에 사용자가 쓴 글이 없다. */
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
                "SQL 의 파라미터와 파라미터 정의가 서로 맞지 않습니다."),
            tuple(
                "SQL_REJECTED",
                ErrorCode.SQL_REJECTED,
                "SQL 검사를 통과하지 못했습니다. SELECT 문장 하나만 저장할 수 있습니다."),
            tuple("NOT_FOUND", ErrorCode.NOT_FOUND, "SQL 정의를 찾을 수 없습니다."),
            tuple("CODE_TAKEN", ErrorCode.NAME_TAKEN, "같은 코드의 SQL 정의가 이미 있습니다 (대소문자는 가리지 않습니다)."),
            tuple(
                "VERSION_CONFLICT",
                ErrorCode.VERSION_CONFLICT,
                "다른 곳에서 SQL 정의를 먼저 고쳤습니다. 다시 읽은 뒤 고치거나 삭제하세요."),
            tuple(
                "STORED_DEFINITION_INVALID",
                ErrorCode.STORED_SQL_DEFINITION_INVALID,
                "저장된 SQL 정의가 규칙에 맞지 않습니다. 다시 저장하거나 삭제하세요."),
            tuple("STORE_BUSY", ErrorCode.STORE_BUSY, "저장소가 사용 중입니다. 잠시 후 다시 시도하세요."),
            tuple(
                "STORE_FAILED",
                ErrorCode.STORE_FAILED,
                "저장소 작업이 실패했습니다. 다시 시도하고, 계속되면 관리자에게 알리세요."));
  }

  /** 분류마다 예외 하나. 분류가 늘면 이 표도 늘어야 한다. */
  private static SqlDefinitionException example(Kind kind) {
    return switch (kind) {
      case INVALID_DEFINITION -> refusal(() -> new SqlCode(null));
      case INVALID_PARAMETER_DEFINITION -> refusal(() -> number("1"));
      case PARAMETER_MISMATCH -> refusal(() -> mismatch().requireMatch());
      case STORED_DEFINITION_INVALID -> refusal(() -> new SqlCode(null)).asStored();
      case SQL_REJECTED -> SqlDefinitionException.sqlRejected(SqlRejectionReason.NOT_SELECT);
      case NOT_FOUND, CODE_TAKEN, VERSION_CONFLICT, STORE_BUSY, STORE_FAILED ->
          SqlDefinitionException.of(kind);
    };
  }

  private static SqlDefinitionException refusal(Runnable make) {
    return (SqlDefinitionException) catchThrowable(make::run);
  }

  private static SqlParameterMatch mismatch() {
    return SqlParameterMatch.of(
        NamedParameterSql.parse(DatabaseType.ORACLE, "SELECT :" + MARKER), List.of());
  }

  /** 필드, 거부 이유, 어긋난 것은 그것이 있는 분류에만 있고, 필드가 없는 분류의 메시지는 고정 메시지 그대로다. */
  @ParameterizedTest
  @EnumSource(Kind.class)
  void everyKindCarriesExactlyItsDetails(Kind kind) {
    String field =
        switch (kind) {
          case INVALID_DEFINITION, STORED_DEFINITION_INVALID -> "code";
          case INVALID_PARAMETER_DEFINITION -> "defaultValue";
          case PARAMETER_MISMATCH -> "parameters";
          default -> null;
        };
    SqlDefinitionException failure = example(kind);

    assertThat(failure.kind()).isEqualTo(kind);
    assertThat(failure.errorCode()).isEqualTo(kind.errorCode());
    assertThat(failure.field()).isEqualTo(field);
    assertThat(failure)
        .hasMessage(field == null ? kind.message() : kind.message() + " 필드: " + field)
        .hasNoCause();
    assertThat(failure.clientMessage()).isEqualTo(failure.getMessage());
    assertThat(failure.rejectionReason().isPresent()).isEqualTo(kind == Kind.SQL_REJECTED);
    assertThat(failure.mismatch() != null).isEqualTo(kind == Kind.PARAMETER_MISMATCH);
    assertThat(failure.parameterPosition()).isEmpty();
  }

  @Test
  void aKindWithDetailsCannotBeMadeWithoutThem() {
    for (Kind kind :
        List.of(
            Kind.INVALID_DEFINITION,
            Kind.INVALID_PARAMETER_DEFINITION,
            Kind.PARAMETER_MISMATCH,
            Kind.SQL_REJECTED,
            Kind.STORED_DEFINITION_INVALID)) {
      assertThatThrownBy(() -> SqlDefinitionException.of(kind))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(SqlDefinitionException.DETAIL_MISMATCH);
    }
    assertThatThrownBy(() -> SqlDefinitionException.of(null))
        .isExactlyInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> SqlDefinitionException.sqlRejected(null))
        .isExactlyInstanceOf(NullPointerException.class);
  }

  @ParameterizedTest
  @EnumSource(SqlRejectionReason.class)
  void aRejectedSqlKeepsTheReasonOfTheInspector(SqlRejectionReason reason) {
    assertThat(SqlDefinitionException.sqlRejected(reason).rejectionReason()).contains(reason);
  }

  @Test
  void anUnknownConnectionIsAnInvalidDefinition() {
    SqlDefinitionException failure = SqlDefinitionException.unknownConnection();

    assertThat(failure.kind()).isEqualTo(Kind.INVALID_DEFINITION);
    assertThat(failure.field()).isEqualTo("connectionId");
  }

  /** 저장된 정의의 실패: 필드와 자리는 남고, 이름, 까닭의 형식, 어긋난 것은 남지 않는다. */
  @Test
  void aFailureOfAStoredDefinitionKeepsItsFieldAndPositionOnly() {
    SqlDefinitionInput.Rule brokenRule =
        new SqlDefinitionInput.Rule(null, null, "(" + MARKER, null, null, null);
    SqlDefinitionException read =
        refusal(() -> input(MARKER, parameter("a", null), parameter(MARKER, brokenRule)));
    assertThat(read).isInstanceOf(ValidationRuleException.class);
    assertThat(read.parameterNames()).containsExactly(NAME);

    SqlDefinitionException stored = read.asStored();

    assertThat(stored).isExactlyInstanceOf(SqlDefinitionException.class).hasNoCause();
    assertThat(stored.kind()).isEqualTo(Kind.STORED_DEFINITION_INVALID);
    assertThat(stored.errorCode()).isEqualTo(ErrorCode.STORED_SQL_DEFINITION_INVALID);
    assertThat(stored.field()).isEqualTo("validationRule");
    assertThat(stored.parameterPosition()).hasValue(2);
    assertThat(stored.parameterNames()).isEmpty();
    assertHidden(stored);
    assertThat(refusal(() -> mismatch().requireMatch()).asStored().mismatch()).isNull();
    assertThatThrownBy(() -> SqlDefinitionException.of(Kind.STORE_BUSY).asStored())
        .isExactlyInstanceOf(IllegalArgumentException.class);
  }

  /** 값으로 옮기지 못한 저장된 값: 부르는 쪽이 준 필드 이름이 메시지에 들어가므로 형식을 본다. */
  @Test
  void anUnreadableStoredValueNamesItsFieldAndPosition() {
    SqlDefinitionException stored = SqlDefinitionException.storedInvalid("validationRule", 3);

    assertThat(stored.kind()).isEqualTo(Kind.STORED_DEFINITION_INVALID);
    assertThat(stored.field()).isEqualTo("validationRule");
    assertThat(stored.parameterPosition()).hasValue(3);
    assertThat(stored.parameterNames()).isEmpty();
    assertThat(stored)
        .hasMessage(Kind.STORED_DEFINITION_INVALID.message() + " 필드: validationRule")
        .hasNoCause();
    assertThat(SqlDefinitionException.storedInvalid("version", 0).parameterPosition()).isEmpty();
    assertThat(SqlDefinitionException.storedInvalid("a".repeat(64), 0).field()).hasSize(64);
    for (String wrong :
        Arrays.asList(null, "", "Field", "1a", "a b", "a.b", "a\n", MARKER + "'", "a".repeat(65))) {
      assertThatThrownBy(() -> SqlDefinitionException.storedInvalid(wrong, 0))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage("필드 이름 형식이 아니다.");
    }
  }

  private static SqlDefinitionInput.Parameter parameter(String name, SqlDefinitionInput.Rule rule) {
    return new SqlDefinitionInput.Parameter(name, "STRING", true, false, null, MARKER, rule);
  }

  private static SqlDefinitionContent input(
      String code, SqlDefinitionInput.Parameter... parameters) {
    return new SqlDefinitionInput(
            code, MARKER, MARKER, MARKER, MARKER, true, Arrays.asList(parameters))
        .toContent();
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
    SqlDefinitionInput.Rule rule =
        new SqlDefinitionInput.Rule(1, 2, MARKER, MARKER, MARKER, List.of(MARKER));
    SqlDefinitionInput.Parameter parameter =
        new SqlDefinitionInput.Parameter(MARKER, MARKER, true, false, MARKER, MARKER, rule);
    assertHidden(rule);
    assertHidden(parameter);
    assertHidden(
        new SqlDefinitionInput(MARKER, MARKER, MARKER, MARKER, MARKER, true, List.of(parameter)));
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
            // 맞지 않는 이름, 데이터 형식, 연결 ID 를 그대로 되풀이하지 않는다.
            () -> input(MARKER + " "),
            () ->
                new SqlDefinitionInput(MARKER, "n", null, MARKER + " ", "x", true, List.of())
                    .toContent(),
            () -> input(MARKER, parameter(MARKER + " ", null)),
            () ->
                input(
                    MARKER,
                    new SqlDefinitionInput.Parameter(
                        MARKER, MARKER, true, false, MARKER, MARKER, null)),
            () -> input(MARKER, parameter("p", null), null),
            () ->
                input(
                    MARKER,
                    parameter(
                        "p", new SqlDefinitionInput.Rule(null, null, null, null, null, List.of()))),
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
        assertThat(refusal.parameterNames()).allMatch(name -> ParameterName.isValid(name.value()));
        assertThat(refusal.clientMessage())
            .isEqualTo(refusal.kind().message() + " 필드: " + refusal.field());
      }
    }
  }

  private static void assertHidden(Object value) {
    assertThat(value.toString()).doesNotContainIgnoringCase(MARKER).doesNotContain(NUMBER);
  }
}
