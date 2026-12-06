package com.queryhub.adapter.web.admin.connection;

import com.queryhub.domain.connection.ConnectionTestResult;

/**
 * POST /admin/api/v1/connections/{id}/test 의 data (P1-09 F5). 접속 실패도 이 결과(200)이고 오류 응답이 아니다.
 *
 * <p>드라이버나 서버의 메시지는 없다: message 는 분류의 고정 문구다. null 인 필드도 JSON 에 null 로 나온다.
 *
 * @param succeeded 연결에 성공했으면 true
 * @param outcome SUCCESS 또는 FAILURE
 * @param failureKind 실패 분류 이름 (ConnectionFailureKind). 성공이면 null
 * @param message 사용자에게 보일 고정 문구
 * @param productName DB 제품 이름. 실패면 null
 * @param productVersion DB 제품 버전. 실패면 null
 * @param elapsedMillis 걸린 시간(밀리초)
 * @param rejectedOption 옵션 거부일 때 옵션 이름. 아니면 null
 */
public record ConnectionTestResponse(
    boolean succeeded,
    String outcome,
    String failureKind,
    String message,
    String productName,
    String productVersion,
    long elapsedMillis,
    String rejectedOption) {

  public static ConnectionTestResponse from(ConnectionTestResult result) {
    return new ConnectionTestResponse(
        result.succeeded(),
        result.outcome().name(),
        result.failureKind() == null ? null : result.failureKind().name(),
        result.message(),
        result.productName(),
        result.productVersion(),
        result.elapsed().toMillis(),
        result.rejectedOption());
  }
}
