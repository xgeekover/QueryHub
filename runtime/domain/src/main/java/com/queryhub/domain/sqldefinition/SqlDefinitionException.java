package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Pattern;

/**
 * SQL 정의가 규칙에 맞지 않거나, 정의를 저장, 조회, 수정, 삭제하지 못했다 (P2-06a AC08, AC09, P2-06b).
 *
 * <p>메시지는 분류({@link Kind})의 고정 메시지이고, 필드가 있는 분류에만 필드 이름이 붙는다. 필드 이름은 이 패키지가 상수로 적은 것이라 입력 값이 끼어들 수
 * 없다. 파라미터의 이름은 메시지와 toString 이 아니라 {@link #parameterNames()} 와 {@link #mismatch()} 로만 나르고, 규칙에 맞지
 * 않는 이름은 나르지 않는다. SQL, 기본값, 패턴, 허용 값, 설명은 어디에도 없고, 원인 예외도 붙이지 않는다.
 *
 * <p>검증 규칙을 만들 수 없다는 {@link ValidationRuleException} 도 이 예외다. 그래서 {@link ValidationRule} 을 만드는 쪽이
 * 그것을 따로 바꾸지 않아도 500 이 되지 않고, 이 예외를 다루는 곳은 규칙의 실패도 함께 다룬다.
 */
public sealed class SqlDefinitionException extends QueryHubException
    permits ValidationRuleException {

  private static final long serialVersionUID = 1L;

  /** 어느 파라미터의 실패도 아니다. 자리는 1 부터 센다. */
  static final int NO_PARAMETER = 0;

  static final String DETAIL_MISMATCH = "필드나 거부 이유가 있어야 하는 분류는 전용 메서드로만 만든다.";

  private static final Pattern FIELD_NAME = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");

  /** 실패 분류와 고정 메시지. */
  public enum Kind {
    /**
     * SQL 정의 자체의 값이 규칙에 맞지 않는다. 필드는 {@link SqlDefinitionContent} 의 것이다. 이름이 겹친 파라미터 때문이면 그 이름이 붙는다.
     * 없는 연결도 이 분류다 (필드 {@code connectionId}).
     */
    INVALID_DEFINITION(ErrorCode.INVALID_PARAMETER, "SQL 정의가 올바르지 않습니다.", true),
    /**
     * 파라미터 정의 하나의 값이 규칙에 맞지 않는다. 필드는 {@link SqlParameterDefinition} 의 것이고 그 파라미터의 이름이 붙는다. 이름 자체가
     * 맞지 않으면 이름은 없다.
     */
    INVALID_PARAMETER_DEFINITION(ErrorCode.INVALID_PARAMETER, "SQL 파라미터의 정의가 올바르지 않습니다.", true),
    /** SQL 의 파라미터와 파라미터 정의가 서로 맞지 않는다. 무엇이 어긋났는지는 {@link #mismatch()} 다. */
    PARAMETER_MISMATCH(ErrorCode.INVALID_PARAMETER, "SQL 의 파라미터와 파라미터 정의가 서로 맞지 않습니다.", true),
    /** SQL 검사기가 저장할 SQL 을 거부했다. 까닭은 {@link #rejectionReason()} 이다. */
    SQL_REJECTED(ErrorCode.SQL_REJECTED, "SQL 검사를 통과하지 못했습니다. SELECT 문장 하나만 저장할 수 있습니다.", false),
    /** 그 ID 의 SQL 정의나 그 번호의 버전이 없다. */
    NOT_FOUND(ErrorCode.NOT_FOUND, "SQL 정의를 찾을 수 없습니다.", false),
    /** 같은 코드(대소문자를 가리지 않는다)의 SQL 정의가 이미 있다. */
    CODE_TAKEN(ErrorCode.NAME_TAKEN, "같은 코드의 SQL 정의가 이미 있습니다 (대소문자는 가리지 않습니다).", false),
    /** 읽은 뒤에 다른 곳에서 먼저 고쳤다 (버전이 다르다). */
    VERSION_CONFLICT(
        ErrorCode.VERSION_CONFLICT, "다른 곳에서 SQL 정의를 먼저 고쳤습니다. 다시 읽은 뒤 고치거나 삭제하세요.", false),
    /** 저장된 정의가 규칙에 맞지 않는다 (저장소 밖에서 바뀌었다). 규칙을 어긴 필드가 붙는다. */
    STORED_DEFINITION_INVALID(
        ErrorCode.STORED_SQL_DEFINITION_INVALID, "저장된 SQL 정의가 규칙에 맞지 않습니다. 다시 저장하거나 삭제하세요.", true),
    /** 저장소 잠금이 대기 시간 안에 풀리지 않았거나, 검사하는 동안 연결의 DB 종류가 거듭 바뀌었다. 다시 하면 된다. */
    STORE_BUSY(ErrorCode.STORE_BUSY, "저장소가 사용 중입니다. 잠시 후 다시 시도하세요.", false),
    /** 그 밖의 저장소 실패. */
    STORE_FAILED(ErrorCode.STORE_FAILED, "저장소 작업이 실패했습니다. 다시 시도하고, 계속되면 관리자에게 알리세요.", false);

    private final ErrorCode errorCode;
    private final String message;
    private final boolean hasField;

    Kind(ErrorCode errorCode, String message, boolean hasField) {
      this.errorCode = errorCode;
      this.message = message;
      this.hasField = hasField;
    }

    /** 이 분류의 오류 코드. */
    public ErrorCode errorCode() {
      return errorCode;
    }

    /** 이 분류의 고정 메시지. 필드가 있는 분류의 예외는 이 뒤에 " 필드: name" 이 붙는다. */
    public String message() {
      return message;
    }
  }

  private final Kind kind;
  private final String field;
  private final int parameterPosition;
  private final List<ParameterName> parameterNames;
  private final SqlParameterMatch mismatch;
  private final SqlRejectionReason rejectionReason;

  /**
   * @throws IllegalArgumentException 필드가 있는 분류인데 없거나 그 반대면, 또는 거부 이유가 {@link Kind#SQL_REJECTED} 와
   *     어긋나면
   */
  SqlDefinitionException(
      Kind kind,
      String field,
      int parameterPosition,
      List<ParameterName> parameterNames,
      SqlParameterMatch mismatch,
      SqlRejectionReason rejectionReason) {
    super(
        Objects.requireNonNull(kind, "kind").errorCode,
        field == null ? kind.message : kind.message + " 필드: " + field);
    if (kind.hasField != (field != null)
        || (kind == Kind.SQL_REJECTED) != (rejectionReason != null)) {
      throw new IllegalArgumentException(DETAIL_MISMATCH);
    }
    this.kind = kind;
    this.field = field;
    this.parameterPosition = parameterPosition;
    this.parameterNames = List.copyOf(parameterNames);
    this.mismatch = mismatch;
    this.rejectionReason = rejectionReason;
  }

  /**
   * 덧붙는 것이 없는 분류의 실패: NOT_FOUND, CODE_TAKEN, VERSION_CONFLICT, STORE_BUSY, STORE_FAILED.
   *
   * @throws IllegalArgumentException 필드나 거부 이유가 있어야 하는 분류면
   */
  public static SqlDefinitionException of(Kind kind) {
    return new SqlDefinitionException(kind, null, NO_PARAMETER, List.of(), null, null);
  }

  /**
   * SQL 검사기의 거부 ({@link Kind#SQL_REJECTED}). SQL 은 받지도 담지도 않는다.
   *
   * @throws NullPointerException reason 이 null 이면
   */
  public static SqlDefinitionException sqlRejected(SqlRejectionReason reason) {
    Objects.requireNonNull(reason, "reason");
    return new SqlDefinitionException(
        Kind.SQL_REJECTED, null, NO_PARAMETER, List.of(), null, reason);
  }

  /** 정의가 가리키는 연결이 없다: 필드가 {@code connectionId} 인 {@link Kind#INVALID_DEFINITION} 이다. */
  public static SqlDefinitionException unknownConnection() {
    return definition("connectionId");
  }

  /**
   * 정의의 값으로 옮기지도 못한 저장된 값 ({@link Kind#STORED_DEFINITION_INVALID}): 읽을 수 없는 시각, 버전, 검증 규칙의 글. 값으로
   * 옮긴 뒤의 실패는 {@link #asStored()} 다.
   *
   * @param field 필드의 이름. 메시지에 들어가므로 {@code [a-z][A-Za-z0-9]{0,63}} 만 받는다
   * @param parameterPosition 파라미터의 값이면 그 자리(1 부터), 아니면 0
   * @throws IllegalArgumentException 필드 이름의 형식이 아니면. 메시지에 값은 없다
   */
  public static SqlDefinitionException storedInvalid(String field, int parameterPosition) {
    if (field == null || !FIELD_NAME.matcher(field).matches()) {
      throw new IllegalArgumentException("필드 이름 형식이 아니다.");
    }
    return invalid(Kind.STORED_DEFINITION_INVALID, field, parameterPosition, List.of());
  }

  static SqlDefinitionException definition(String field) {
    return invalid(Kind.INVALID_DEFINITION, field, NO_PARAMETER, List.of());
  }

  static SqlDefinitionException repeatedParameters(List<ParameterName> names) {
    return invalid(Kind.INVALID_DEFINITION, "parameters", NO_PARAMETER, names);
  }

  static SqlDefinitionException missingParameter(int position) {
    return invalid(Kind.INVALID_DEFINITION, "parameters", position, List.of());
  }

  static SqlDefinitionException invalidParameterName(int position) {
    return invalid(Kind.INVALID_PARAMETER_DEFINITION, "name", position, List.of());
  }

  static SqlDefinitionException parameter(ParameterName name, String field) {
    return invalid(Kind.INVALID_PARAMETER_DEFINITION, field, NO_PARAMETER, List.of(name));
  }

  static SqlDefinitionException parameterMismatch(SqlParameterMatch mismatch) {
    return new SqlDefinitionException(
        Kind.PARAMETER_MISMATCH, "parameters", NO_PARAMETER, List.of(), mismatch, null);
  }

  private static SqlDefinitionException invalid(
      Kind kind, String field, int position, List<ParameterName> names) {
    return new SqlDefinitionException(kind, field, position, names, null, null);
  }

  /** 파라미터 하나의 이 실패에 그 자리(1 부터)와 이름을 붙인 것. */
  SqlDefinitionException at(int position, ParameterName name) {
    return invalid(kind, field, position, List.of(name));
  }

  /**
   * 저장된 정의를 읽다가 난 이 실패를 {@link Kind#STORED_DEFINITION_INVALID} 로 바꾼다. 같은 규칙을 어겼어도 사용자가 보낸 값이 아니므로
   * 400 이 아니다. 필드와 파라미터의 자리만 옮기고, 저장된 글인 이름은 옮기지 않는다.
   *
   * @throws IllegalArgumentException 필드가 없는 분류면 (정의를 읽다가 나는 실패가 아니다)
   */
  public SqlDefinitionException asStored() {
    return invalid(Kind.STORED_DEFINITION_INVALID, field, parameterPosition, List.of());
  }

  /** 실패 분류. */
  public Kind kind() {
    return kind;
  }

  /** 규칙을 어긴 필드의 이름. 필드가 없는 분류에서는 null. */
  public String field() {
    return field;
  }

  /** 실패한 파라미터의 자리, 1 부터. {@link SqlDefinitionInput} 이 본 파라미터 하나의 실패에만 있다. */
  public OptionalInt parameterPosition() {
    return parameterPosition == NO_PARAMETER
        ? OptionalInt.empty()
        : OptionalInt.of(parameterPosition);
  }

  /** 실패한 파라미터의 이름. 정의 하나의 실패면 그 이름, 겹친 이름이면 겹친 이름들이고 그 밖에는 비어 있다. */
  public List<ParameterName> parameterNames() {
    return parameterNames;
  }

  /** 어긋난 것 모두 ({@link Kind#PARAMETER_MISMATCH}). 다른 분류에서는 null. */
  public SqlParameterMatch mismatch() {
    return mismatch;
  }

  /** SQL 검사기가 거부한 이유. 분류가 {@link Kind#SQL_REJECTED} 일 때 꼭 있고 그 밖에는 비어 있다. */
  public Optional<SqlRejectionReason> rejectionReason() {
    return Optional.ofNullable(rejectionReason);
  }
}
