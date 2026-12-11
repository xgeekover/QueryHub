package com.queryhub.adapter.web.admin.connection;

import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.ConnectionTestWarning;
import java.util.List;

/**
 * POST /admin/api/v1/connections/{id}/test 의 data (P1-09 F5). 접속 실패도 이 결과(200)이고 오류 응답이 아니다.
 *
 * <p>드라이버나 서버의 메시지는 없다: message 는 분류의 고정 문구다. null 인 필드도 JSON 에 null 로 나온다.
 *
 * <p>warnings (P1-12c F19, AR-8 Q6 「경고만 (권장)」): 언제나 있는 배열이다 (경고가 없거나 실패면 {@code []}). 항목은 {@code
 * {code, message}} 이고 code 는 {@link ConnectionTestWarning} 이름, message 는 그 고정 문구다. 앞의 여덟 키는 그대로이고 이
 * 키만 더했다.
 *
 * @param succeeded 연결에 성공했으면 true
 * @param outcome SUCCESS 또는 FAILURE
 * @param failureKind 실패 분류 이름 (ConnectionFailureKind). 성공이면 null
 * @param message 사용자에게 보일 고정 문구
 * @param productName DB 제품 이름. 실패면 null
 * @param productVersion DB 제품 버전. 실패면 null
 * @param elapsedMillis 걸린 시간(밀리초)
 * @param rejectedOption 옵션 거부일 때 옵션 이름. 아니면 null
 * @param warnings 경고 (P1-12c). 없으면 빈 목록
 */
public record ConnectionTestResponse(
    boolean succeeded,
    String outcome,
    String failureKind,
    String message,
    String productName,
    String productVersion,
    long elapsedMillis,
    String rejectedOption,
    List<Warning> warnings) {

  public ConnectionTestResponse {
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }

  /**
   * 접속 테스트의 경고 하나 (P1-12c F19).
   *
   * @param code {@link ConnectionTestWarning} 이름 (WRITE_PRIVILEGE, PRIVILEGE_CHECK_FAILED)
   * @param message 그 경고의 고정 문구
   */
  public record Warning(String code, String message) {

    static Warning from(ConnectionTestWarning warning) {
      return new Warning(warning.name(), warning.message());
    }
  }

  public static ConnectionTestResponse from(ConnectionTestResult result) {
    return new ConnectionTestResponse(
        result.succeeded(),
        result.outcome().name(),
        result.failureKind() == null ? null : result.failureKind().name(),
        result.message(),
        result.productName(),
        result.productVersion(),
        result.elapsed().toMillis(),
        result.rejectedOption(),
        result.warnings().stream().map(Warning::from).toList());
  }
}
