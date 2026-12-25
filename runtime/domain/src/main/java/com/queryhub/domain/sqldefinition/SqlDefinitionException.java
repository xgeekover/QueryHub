package com.queryhub.domain.sqldefinition;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import com.queryhub.domain.sql.ParameterName;
import java.util.List;

/**
 * SQL 정의가 규칙에 맞지 않는다 (P2-06a AC08, AC09).
 *
 * <p>메시지는 분류({@link Kind})의 고정 메시지와 필드 이름뿐이다. 필드 이름은 이 패키지가 상수로 적은 것이라 입력 값이 끼어들 수 없다. 파라미터의 이름은
 * 메시지와 toString 이 아니라 {@link #parameterNames()} 와 {@link #mismatch()} 로만 나른다. SQL, 기본값, 패턴, 허용 값,
 * 설명은 어디에도 없고, 원인 예외도 붙이지 않는다.
 *
 * <p>검증 규칙을 만들 수 없다는 {@link ValidationRuleException} 도 이 예외다. 그래서 {@link ValidationRule} 을 만드는 쪽이
 * 그것을 따로 바꾸지 않아도 500 이 되지 않고, 이 예외를 다루는 곳은 규칙의 실패도 함께 다룬다.
 */
public sealed class SqlDefinitionException extends QueryHubException
    permits ValidationRuleException {

  private static final long serialVersionUID = 1L;

  /** 실패 분류와 고정 메시지. */
  public enum Kind {
    /**
     * SQL 정의 자체의 값이 규칙에 맞지 않는다. 필드는 {@link SqlDefinitionContent} 의 것이다. 이름이 겹친 파라미터 때문이면 그 이름이 붙는다.
     */
    INVALID_DEFINITION(ErrorCode.INVALID_PARAMETER, "SQL 정의가 올바르지 않습니다."),
    /**
     * 파라미터 정의 하나의 값이 규칙에 맞지 않는다. 필드는 {@link SqlParameterDefinition} 의 것이고 그 파라미터의 이름이 붙는다. {@link
     * ValidationRuleException} 에는 이름이 없다 (규칙은 자기 파라미터를 모른다).
     */
    INVALID_PARAMETER_DEFINITION(ErrorCode.INVALID_PARAMETER, "SQL 파라미터의 정의가 올바르지 않습니다."),
    /** SQL 의 파라미터와 파라미터 정의가 서로 맞지 않는다. 무엇이 어긋났는지는 {@link #mismatch()} 다. */
    PARAMETER_MISMATCH(ErrorCode.INVALID_PARAMETER, "SQL 의 파라미터와 파라미터 정의가 서로 맞지 않습니다.");

    private final ErrorCode errorCode;
    private final String message;

    Kind(ErrorCode errorCode, String message) {
      this.errorCode = errorCode;
      this.message = message;
    }

    /** 이 분류의 오류 코드. */
    public ErrorCode errorCode() {
      return errorCode;
    }

    /** 이 분류의 고정 메시지. 예외의 메시지는 이 뒤에 " 필드: name" 이 붙는다. */
    public String message() {
      return message;
    }
  }

  private final Kind kind;
  private final String field;
  private final List<ParameterName> parameterNames;
  private final SqlParameterMatch mismatch;

  SqlDefinitionException(
      Kind kind, String field, List<ParameterName> parameterNames, SqlParameterMatch mismatch) {
    super(kind.errorCode, kind.message + " 필드: " + field);
    this.kind = kind;
    this.field = field;
    this.parameterNames = List.copyOf(parameterNames);
    this.mismatch = mismatch;
  }

  static SqlDefinitionException definition(String field) {
    return new SqlDefinitionException(Kind.INVALID_DEFINITION, field, List.of(), null);
  }

  static SqlDefinitionException parameter(ParameterName name, String field) {
    return new SqlDefinitionException(
        Kind.INVALID_PARAMETER_DEFINITION, field, List.of(name), null);
  }

  /** 실패 분류. */
  public Kind kind() {
    return kind;
  }

  /** 규칙을 어긴 필드의 이름. */
  public String field() {
    return field;
  }

  /** 실패한 파라미터의 이름. 정의 하나의 실패면 그 이름, 겹친 이름이면 겹친 이름들이고 그 밖에는 비어 있다. */
  public List<ParameterName> parameterNames() {
    return parameterNames;
  }

  /** 어긋난 것 모두 ({@link Kind#PARAMETER_MISMATCH}). 다른 분류에서는 null. */
  public SqlParameterMatch mismatch() {
    return mismatch;
  }
}
