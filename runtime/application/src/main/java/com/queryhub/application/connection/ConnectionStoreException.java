package com.queryhub.application.connection;

import java.util.Objects;

/**
 * 접속 정보 저장소({@link ConnectionRepository})의 실패 (P1-08b F3). 어댑터는 저장소 라이브러리의 예외(예: Spring {@code
 * DataAccessException}, 드라이버 예외)를 밖으로 내보내지 않고 이 예외 하나로 바꾼다.
 *
 * <p>메시지는 {@link Kind} 마다 고정된 문장이고 입력 값, 이름, 암호문, SQL, 드라이버 문장을 담지 않는다. 원인 예외도 붙이지 않는다 (원인의 메시지나 원인
 * 사슬로 값이 새는 길을 만들지 않는다). 어댑터는 로그에 예외 클래스 이름과 SQLite 결과 코드만 남긴다.
 *
 * <p>실패한 쓰기는 아무것도 남기지 않는다 (트랜잭션 전체가 되돌려진다).
 */
public final class ConnectionStoreException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 실패 분류. */
  public enum Kind {
    /** 그 ID 의 행이 없다 (update, delete). */
    NOT_FOUND("저장소에 그 접속 정보가 없다."),
    /** 다른 행이 같은 이름 키(name_key)를 가진다 (insert, update). */
    NAME_TAKEN("저장소에 같은 이름 키의 접속 정보가 이미 있다."),
    /** 행의 버전이 기대한 버전과 다르다: 그 사이에 다른 곳에서 고쳤다 (update). */
    VERSION_CONFLICT("저장소의 접속 정보 버전이 기대한 버전과 다르다."),
    /** SQL 정의가 쓰는 행이라서 지우거나 DB 종류를 바꿀 수 없다 (update, delete). */
    IN_USE("SQL 정의가 저장소의 그 접속 정보를 쓴다."),
    /** 잠금 대기 시간(busy_timeout) 안에 저장소 잠금을 얻지 못했다 (SQLITE_BUSY, 트랜잭션 시작 포함). */
    BUSY("저장소가 잠겨 있어 대기 시간 안에 작업하지 못했다."),
    /** 위의 어느 것도 아닌 저장소 실패 (입출력 오류, 디스크 부족, 손상된 파일, 이름 키 밖의 제약 위반 같은 것). */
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

  public ConnectionStoreException(Kind kind) {
    super(Objects.requireNonNull(kind, "kind").message());
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
