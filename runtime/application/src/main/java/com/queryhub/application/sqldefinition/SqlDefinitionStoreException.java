package com.queryhub.application.sqldefinition;

import java.util.Objects;

/**
 * SQL 정의 저장소({@link SqlDefinitionRepository})의 실패 (P2-06b). 어댑터는 저장소 라이브러리의 예외를 밖으로 내보내지 않고 이 예외
 * 하나로 바꾼다.
 *
 * <p>메시지는 {@link Kind} 마다 고정된 문장이고 SQL, 코드, 값, 드라이버 문장을 담지 않는다. 원인 예외도 붙이지 않는다. 실패한 쓰기는 아무것도 남기지
 * 않는다.
 *
 * <p>읽다가 만난 읽지 못할 값은 이 예외가 아니다. 그 값은 {@link StoredSqlDefinitionRow} 와 {@link
 * StoredSqlDefinitionSummary} 가 표시해서 돌려준다.
 */
public final class SqlDefinitionStoreException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 실패 분류. */
  public enum Kind {
    /** 그 ID 의 정의가 없다 (update, delete). */
    NOT_FOUND("저장소에 그 SQL 정의가 없다."),
    /** 지금 버전이 기대한 버전과 다르다: 그 사이에 다른 곳에서 저장했다 (update, delete). */
    VERSION_CONFLICT("저장소의 SQL 정의 버전이 기대한 버전과 다르다."),
    /** 정의를 만든 시각을 읽지 못한다. 저장해도 고쳐지지 않으므로 지우는 길만 있다 (update). */
    CREATED_AT_UNREADABLE("저장된 SQL 정의를 만든 시각을 읽지 못한다."),
    /** 정의가 쓸 연결이 없다 (create, update). */
    CONNECTION_MISSING("SQL 정의가 쓸 연결이 저장소에 없다."),
    /** 연결의 DB 종류가 SQL 을 검사한 종류와 다르다: 그 사이에 바뀌었다 (create, update). */
    CONNECTION_TYPE_CHANGED("연결의 DB 종류가 SQL 을 검사한 종류와 다르다."),
    /** 다른 정의가 같은 코드를 가진다. 대소문자만 달라도 같은 코드다 (create, update). */
    CODE_TAKEN("저장소에 같은 코드의 SQL 정의가 이미 있다."),
    /** 잠금 대기 시간(busy_timeout) 안에 저장소 잠금을 얻지 못했다 (트랜잭션 시작 포함). */
    BUSY("저장소가 잠겨 있어 대기 시간 안에 작업하지 못했다."),
    /** 위의 어느 것도 아닌 저장소 실패. */
    FAILED("저장소 작업이 실패했다.");

    private final String message;

    Kind(String message) {
      this.message = message;
    }

    /** 이 분류의 고정 메시지. */
    public String message() {
      return message;
    }
  }

  private final Kind kind;

  public SqlDefinitionStoreException(Kind kind) {
    super(Objects.requireNonNull(kind, "kind").message());
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
