package com.queryhub.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.web.common.requestid.RequestIds;
import com.queryhub.adapter.web.common.response.ErrorEnvelope;
import com.queryhub.app.support.ErrorProbeTestConfiguration;
import com.queryhub.app.support.LocalHttp;
import com.queryhub.app.support.QueryHubWebTest;
import com.queryhub.domain.error.ErrorCode;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AC-10: 실제 HTTP 로 확인하는 공통 오류 형식.
 *
 * <p>Spring MVC 안의 오류(GlobalExceptionHandler)와 서블릿 컨테이너 수준의 오류(필터 예외 -> /error ->
 * QueryHubErrorController)가 같은 형식을 쓰는지, 그리고 내부 정보가 응답에 새지 않는지 본다.
 *
 * <p>오류 코드는 25개다(P1-09 F6, P2-05 가 SQL_REJECTED 를, P2-06a 가 STORED_SQL_DEFINITION_INVALID 를, P2-06b
 * 가 CONNECTION_IN_USE 를 더했다. 코드와 상태의 전체 표는 adapter-web 의 ErrorHttpStatusTest). 여기의 오류 응답은 모두
 * error.field 가 없는 형식이다: {@link LocalHttp#assertErrorEnvelope} 가 error 의 키를 정확히 code, message,
 * requestId 로 본다. field 가 붙는 응답은 연결 API 시험이 실제 HTTP 로 본다.
 */
@QueryHubWebTest
@ExtendWith(OutputCaptureExtension.class)
class ErrorFormatTest {

  @LocalServerPort private int port;

  @Autowired private JsonMapper jsonMapper;

  private LocalHttp http;

  @BeforeEach
  void setUp() {
    http = new LocalHttp(port);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"/does-not-exist", "/admin/api/v1/does-not-exist", "/api/v1/does-not-exist"})
  void unknownPathsReturnNotFound(String path) {
    // 유효한 관리자 토큰을 보내면(관리 경로가 아니어도 무해하다) P1-03 전과 같은 404 다.
    JsonNode error = LocalHttp.assertErrorEnvelope(http.adminGet(path), 404, ErrorCode.NOT_FOUND);

    assertThat(error.path("message").stringValue()).isEqualTo(ErrorCode.NOT_FOUND.defaultMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/does-not-exist", "/api/v1/does-not-exist"})
  void unknownPathsOutsideTheAdminChainReturnNotFoundWithoutToken(String path) {
    HttpResponse<String> response = http.get(path);

    LocalHttp.assertErrorEnvelope(response, 404, ErrorCode.NOT_FOUND);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
  }

  @Test
  void unknownAdminPathWithoutTokenIsUnauthorized() {
    // P1-03: 없는 관리 경로도 관리 체인이 맡는다. 토큰이 없으면 경로가 있는지 알려 주지 않고 401 이다.
    HttpResponse<String> response = http.get("/admin/api/v1/does-not-exist");

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 401, ErrorCode.UNAUTHORIZED);
    assertThat(error.path("message").stringValue())
        .isEqualTo(ErrorCode.UNAUTHORIZED.defaultMessage());
    assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer");
  }

  @Test
  void unsupportedMethodReturnsMethodNotAllowedWithAllowHeader() {
    HttpResponse<String> response =
        http.send(http.adminRequest("/admin/api/v1/runtime").DELETE().build());

    LocalHttp.assertErrorEnvelope(response, 405, ErrorCode.METHOD_NOT_ALLOWED);
    assertThat(response.headers().allValues("Allow"))
        .anySatisfy(v -> assertThat(v).contains("GET"));
  }

  @Test
  void unsupportedMethodWithoutTokenIsUnauthorized() {
    HttpResponse<String> response =
        http.send(http.request("/admin/api/v1/runtime").DELETE().build());

    LocalHttp.assertErrorEnvelope(response, 401, ErrorCode.UNAUTHORIZED);
    assertThat(response.headers().firstValue("Allow")).isEmpty();
  }

  @Test
  void validJsonReachesTheProbe() {
    // 대조군: 프로브 경로와 본문 처리가 동작한다. 아래 400/415 가 404 의 다른 모습이 아님을 보여 준다.
    HttpResponse<String> response =
        postJson(ErrorProbeTestConfiguration.ECHO_PATH, "{\"text\":\"안녕\"}");

    assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
    assertThat(LocalHttp.json(response).path("data").path("text").stringValue()).isEqualTo("안녕");
  }

  @Test
  void malformedJsonReturnsInvalidRequest() {
    HttpResponse<String> response = postJson(ErrorProbeTestConfiguration.ECHO_PATH, "{\"text\": ");

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 400, ErrorCode.INVALID_REQUEST);
    assertThat(error.path("message").stringValue())
        .isEqualTo(ErrorCode.INVALID_REQUEST.defaultMessage());
    assertNoInternals(response.body());
  }

  @Test
  void unsupportedContentTypeReturnsUnsupportedMediaType() {
    HttpRequest request =
        http.request(ErrorProbeTestConfiguration.ECHO_PATH)
            .header("Content-Type", "text/plain")
            .POST(HttpRequest.BodyPublishers.ofString("text"))
            .build();

    LocalHttp.assertErrorEnvelope(http.send(request), 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
  }

  @Test
  void queryHubExceptionUsesMappedStatusAndClientMessage() {
    HttpResponse<String> response = http.get(ErrorProbeTestConfiguration.DOMAIN_ERROR_PATH);

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 400, ErrorCode.INVALID_PARAMETER);
    assertThat(error.path("message").stringValue())
        .isEqualTo(ErrorProbeTestConfiguration.DOMAIN_ERROR_MESSAGE);
  }

  @Test
  void unexpectedExceptionReturnsFixedMessageAndLogsDetails(CapturedOutput output) {
    HttpResponse<String> response = http.get(ErrorProbeTestConfiguration.UNEXPECTED_PATH);

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 500, ErrorCode.INTERNAL_ERROR);
    assertThat(error.path("message").stringValue())
        .isEqualTo(ErrorCode.INTERNAL_ERROR.defaultMessage());
    assertNoInternals(response.body());
    // 상세 내용은 로그에만 있다: requestId 로 찾을 수 있고 원인 메시지와 스택 트레이스가 남는다.
    String requestId = error.path("requestId").stringValue();
    assertThat(output.getAll())
        .contains("requestId=" + requestId)
        .contains(ErrorProbeTestConfiguration.SECRET_MARKER);
  }

  @Test
  void exceptionThrownByServletFilterUsesSameEnvelopeThroughErrorDispatch() {
    // 유효한 요청 ID 를 보내 필터가 정한 ID 가 /error 디스패치 뒤에도 유지되는지 본다.
    HttpResponse<String> response =
        http.get(ErrorProbeTestConfiguration.FILTER_ERROR_PATH, "filter-error-1");

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 500, ErrorCode.INTERNAL_ERROR);
    assertThat(error.path("message").stringValue())
        .isEqualTo(ErrorCode.INTERNAL_ERROR.defaultMessage());
    assertThat(error.path("requestId").stringValue()).isEqualTo("filter-error-1");
    assertThat(LocalHttp.requestIdHeader(response)).isEqualTo("filter-error-1");
    assertNoInternals(response.body());
  }

  @Test
  void errorResponsesCarryIncomingRequestId() {
    HttpResponse<String> response = http.get("/does-not-exist", "trace-me-42");

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 404, ErrorCode.NOT_FOUND);
    assertThat(error.path("requestId").stringValue()).isEqualTo("trace-me-42");
    assertThat(response.headers().firstValue(RequestIds.HEADER)).hasValue("trace-me-42");
  }

  @Test
  void theApplicationJsonMapperOmitsANullFieldAndWritesAGivenField() {
    // 응답을 쓰는 것과 같은 JsonMapper 빈: field 가 없으면 키도 없어 기존 오류 응답은 그대로다 (P1-09 F7).
    JsonNode without =
        jsonMapper.readTree(
            jsonMapper.writeValueAsString(
                ErrorEnvelope.of(ErrorCode.STORE_BUSY, "잠시 후", "req-without")));
    assertThat(without.propertyNames()).containsExactlyInAnyOrder("success", "error");
    assertThat(without.path("error").propertyNames())
        .containsExactlyInAnyOrder("code", "message", "requestId");

    JsonNode with =
        jsonMapper.readTree(
            jsonMapper.writeValueAsString(
                ErrorEnvelope.of(ErrorCode.INVALID_PARAMETER, "틀림", "req-with", "port")));
    assertThat(with.path("error").propertyNames())
        .containsExactlyInAnyOrder("code", "message", "requestId", "field");
    assertThat(with.path("error").path("field").stringValue()).isEqualTo("port");
    assertThat(with.path("error").path("code").stringValue()).isEqualTo("INVALID_PARAMETER");
  }

  private HttpResponse<String> postJson(String path, String json) {
    return http.send(
        http.request(path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build());
  }

  /** 응답 본문에 예외 메시지, 예외 클래스 이름, 스택 트레이스가 없어야 한다. */
  private static void assertNoInternals(String body) {
    assertThat(body)
        .doesNotContain(ErrorProbeTestConfiguration.SECRET_MARKER)
        .doesNotContain("IllegalStateException")
        .doesNotContain("Exception")
        .doesNotContain("java.")
        .doesNotContain("at com.")
        .doesNotContain(".java:");
    assertThat(body.toLowerCase(Locale.ROOT)).doesNotContain("trace").doesNotContain("timestamp");
  }
}
