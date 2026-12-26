package com.queryhub.domain.error;

/**
 * 클라이언트와 공유하는 오류 코드 어휘.
 *
 * <p>코드 이름은 API 계약의 일부라서 바꾸지 않는다. 각 코드는 클라이언트에 그대로 보여도 되는 고정 한국어 기본 메시지를 가진다. HTTP 상태와의 대응은 웹
 * 어댑터(adapter-web)가 정한다. domain 은 HTTP 를 모른다.
 */
public enum ErrorCode {
  // 데이터 API 계약 코드 (design-brief 5.2)
  API_NOT_FOUND("요청한 API 를 찾을 수 없습니다."),
  UNAUTHORIZED("인증이 필요합니다."),
  FORBIDDEN("요청한 작업에 대한 권한이 없습니다."),
  INVALID_PARAMETER("요청 파라미터가 올바르지 않습니다."),
  QUERY_FAILED("쿼리 실행에 실패했습니다."),
  QUERY_TIMEOUT("쿼리 실행 시간이 초과되었습니다."),
  RATE_LIMITED("요청 한도를 초과했습니다. 잠시 후 다시 시도하세요."),
  ROW_LIMIT_EXCEEDED("결과 행 수가 허용 한도를 초과했습니다."),
  SERVICE_STOPPED("API 서비스가 중지되어 있습니다."),
  INTERNAL_ERROR("서버 내부 오류가 발생했습니다."),

  // 프로토콜 수준 코드 (없는 경로, 지원하지 않는 메서드, 깨진 요청)
  NOT_FOUND("요청한 리소스를 찾을 수 없습니다."),
  METHOD_NOT_ALLOWED("지원하지 않는 HTTP 메서드입니다."),
  INVALID_REQUEST("요청 형식이 올바르지 않습니다."),
  UNSUPPORTED_MEDIA_TYPE("지원하지 않는 Content-Type 입니다."),

  // 관리 API 리소스 코드 (P1-09, CONNECTION_IN_USE 는 P2-06b). 앞의 넷은 다른 리소스도 쓸 수 있는 일반 이름이다.
  NAME_TAKEN("같은 이름이 이미 있습니다."),
  VERSION_CONFLICT("다른 곳에서 먼저 고쳤습니다. 다시 읽은 뒤 고치세요."),
  STORE_BUSY("저장소가 사용 중입니다. 잠시 후 다시 시도하세요."),
  STORE_FAILED("저장소 작업이 실패했습니다."),
  PASSWORD_REQUIRED("비밀번호를 다시 입력해야 합니다."),
  CONNECTION_IN_USE("SQL 정의가 이 접속 정보를 쓰고 있습니다."),
  STORED_CONNECTION_INVALID("저장된 접속 정보가 규칙에 맞지 않습니다."),
  PASSWORD_KEY_UNKNOWN("저장된 비밀번호를 암호화한 마스터 키가 없습니다."),
  PASSWORD_DAMAGED("저장된 비밀번호를 복호화하지 못했습니다."),

  // SQL 검사 코드 (P2-05, ADR-036). SELECT 문장 하나가 아닌 SQL 을 실행 전에 거부했다. 사용자가 SQL 을 고치면 된다.
  SQL_REJECTED("SQL 이 조회 전용 검사를 통과하지 못했습니다."),

  // SQL 정의 코드 (P2-06a). 저장된 SQL 정의를 저장소 밖에서 고쳤을 때다. 다시 저장하거나 지워서 고친다.
  STORED_SQL_DEFINITION_INVALID("저장된 SQL 정의가 규칙에 맞지 않습니다.");

  private final String defaultMessage;

  ErrorCode(String defaultMessage) {
    this.defaultMessage = defaultMessage;
  }

  /** 클라이언트에 보여도 안전한 고정 기본 메시지. */
  public String defaultMessage() {
    return defaultMessage;
  }
}
