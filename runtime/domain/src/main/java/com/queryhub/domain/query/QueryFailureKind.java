package com.queryhub.domain.query;

import com.queryhub.domain.error.ErrorCode;

/**
 * 읽기 전용 조회의 실패 분류와 사용자에게 보일 고정 한국어 메시지 (P1-12b F1, F6).
 *
 * <p>드라이버나 서버의 메시지는 SQL, 값, 내부 이름을 담을 수 있어서 어떤 메시지에도 옮기지 않는다. 분류는 정리된 드라이버 실패의 분류, SQLState, 오류
 * 코드로만 정한다 (adapter-dbprovider 의 QueryFailureClassifier, BACKLOG P112A-8).
 *
 * <p>{@link ErrorCode} 대응: {@link #TIMEOUT} 은 {@link ErrorCode#QUERY_TIMEOUT}, {@link
 * #SQL_REJECTED} 는 {@link ErrorCode#SQL_REJECTED}, 나머지는 {@link ErrorCode#QUERY_FAILED}. Phase 1 의
 * 조회 경로는 내부 전용이라 HTTP 응답이 없다 (사람의 결정 Q1 「내부 전용 (권장)」).
 */
public enum QueryFailureKind {
  /** 조회가 제한 시간 안에 끝나지 않았다 (문장 제한 시간, 서버의 취소, 행 사이의 전체 기한). */
  TIMEOUT("조회가 제한 시간 안에 끝나지 않았습니다.", ErrorCode.QUERY_TIMEOUT),
  /** 읽기 전용 트랜잭션에서 쓰기를 시도해 서버가 거부했다. */
  READ_ONLY_VIOLATION("읽기 전용 조회에서는 데이터를 바꿀 수 없습니다.", ErrorCode.QUERY_FAILED),
  /** 문장이 결과 집합을 돌려주지 않았다 (조회가 아니다). 되돌렸다. */
  NOT_A_QUERY("결과 집합을 돌려주지 않는 문장입니다. 조회만 실행할 수 있습니다.", ErrorCode.QUERY_FAILED),
  /**
   * 한 번의 호출이 결과를 둘 이상 돌려주었다 (여러 문장, P1-12b F14, 사람의 결정 B5 「사후 감지+기록 (권장)」). 행을 주기 전에 알아채고 되돌렸지만, 뒤의
   * 문장들은 이미 실행되었다: 그 안의 COMMIT 이 확정한 쓰기는 되돌릴 수 없다 (남는 위험).
   */
  MULTIPLE_STATEMENTS("여러 결과를 돌려주는 호출입니다. 한 번에 조회 하나만 실행할 수 있습니다.", ErrorCode.QUERY_FAILED),
  /** 그 밖의 조회 실패 (구문 오류, 권한 없음, 값 읽기 실패 등). */
  QUERY_FAILED("조회를 실행하지 못했습니다.", ErrorCode.QUERY_FAILED),
  /** 풀에서 연결을 얻지 못했거나 조회 중에 연결이 끊겼다. */
  CONNECTION_FAILED("업무 DB 연결을 얻지 못했거나 조회 중에 연결이 끊겼습니다.", ErrorCode.QUERY_FAILED),
  /** 꺼진 접속 정보로는 조회하지 않는다. */
  CONNECTION_DISABLED("꺼진 접속 정보로는 조회할 수 없습니다.", ErrorCode.QUERY_FAILED),
  /**
   * 이 버전은 이 DB 종류에서 조회하지 않는다 (조회할 수 있는 종류 밖이거나 Provider 가 읽기 전용 실행을 하지 않는다. P1-12c 부터 네 종류 모두
   * 조회한다).
   */
  UNSUPPORTED_DATABASE_TYPE("이 버전은 아직 이 DB 종류에서 조회하지 못합니다.", ErrorCode.QUERY_FAILED),
  /**
   * SQL 검사기가 SQL 을 거부했다 (P2-05, ADR-036). 복호화, 풀, 드라이버보다 먼저 거부하므로 DB 에 닿지 않았다. 이유는 {@link
   * QueryFailedException#rejectionReason()} 이고, 이 분류의 예외는 {@link QueryFailedException#sqlRejected}
   * 로만 만든다.
   */
  SQL_REJECTED("SQL 검사를 통과하지 못했습니다. SELECT 문장 하나만 실행할 수 있습니다.", ErrorCode.SQL_REJECTED);

  private final String message;
  private final ErrorCode errorCode;

  QueryFailureKind(String message, ErrorCode errorCode) {
    this.message = message;
    this.errorCode = errorCode;
  }

  /** 사용자에게 보여도 되는 고정 메시지. */
  public String message() {
    return message;
  }

  /** 이 분류의 오류 코드. */
  public ErrorCode errorCode() {
    return errorCode;
  }
}
