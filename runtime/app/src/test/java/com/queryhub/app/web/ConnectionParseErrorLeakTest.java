package com.queryhub.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.app.support.LocalHttp;
import com.queryhub.app.support.QueryHubWebTest;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.error.ErrorCode;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * P1-09 AC4·AC5 의 본문 해석 오류 부분: 연결 API 에 읽을 수 없거나 형식이 틀린 본문을 보내도 요청의 값(비밀번호를 넣은 값, 모르는 속성의 이름)이 어느
 * 로그 수준에도, 응답에도 나오지 않는다. org.springframework 와 com.queryhub 를 TRACE 로 켠다. Spring 은 처리한 예외마다 DEBUG 로
 * {@code Resolved [<예외의 toString>]} 을 남기고, Jackson 의 오류 메시지는 요청 문자열을 담는다(D2b 에서 확인). 그래서 연결 컨트롤러는
 * 본문을 요청의 InputStream 으로 받아 ConnectionRequestReader 로 직접 읽고(byte[] 를 받지 않는 까닭은 ADR-029 결정 6: TRACE
 * 의 {@code Read} 로그가 바이트 값을 찍는다), 해석 오류를 원인 없는 고정 메시지의 예외로 바꾼다.
 *
 * <p>이 문맥(@QueryHubWebTest)에는 Metadata 저장소가 없다. 본문은 카탈로그보다 먼저 읽으므로 해석 오류는 저장소 없이도 400 이다. 저장소를 둔 넓은
 * 누출 시험(SQLite 파일 바이트 포함)은 따로 있다.
 */
@QueryHubWebTest
@ExtendWith(OutputCaptureExtension.class)
class ConnectionParseErrorLeakTest {

  private static final String CONNECTIONS = "/admin/api/v1/connections";

  /** 모든 표지에 공통인 앞부분. 출력과 응답에 이 문자열이 한 번도 나오면 안 된다. */
  private static final String MARK = "QhLeakMark";

  @LocalServerPort private int port;

  @Autowired private LoggingSystem loggingSystem;

  @Test
  void requestValuesInBadBodiesNeverReachTheLogsOrTheResponse(CapturedOutput output) {
    List<Case> cases = cases();
    Map<Case, HttpResponse<String>> responses = new LinkedHashMap<>();
    LocalHttp http = new LocalHttp(port);
    Map<String, @Nullable LogLevel> previous = raiseToTrace("org.springframework", "com.queryhub");
    try {
      for (Case c : cases) {
        responses.put(c, http.adminJson(c.method(), c.path(), c.body()));
      }
    } finally {
      previous.forEach(loggingSystem::setLogLevel);
    }

    String all = output.getAll();
    assertThat(all).as("Spring 의 DEBUG Resolved 줄이 실제로 잡혔다").contains("Resolved [");
    assertThat(all).as("TRACE 가 켜져 있었다").contains("TRACE");
    // 값은 어디에도 없다. 실패하면 어느 경우의 값인지 보이도록 표지마다 따로 본다.
    for (Case c : cases) {
      for (String marker : c.markers()) {
        assertThat(all).as("출력에 %s 의 값", c.name()).doesNotContain(marker);
      }
    }
    assertThat(all).as("출력").doesNotContain(MARK);
    responses.forEach(
        (c, response) -> {
          assertThat(response.body()).as("응답 본문 (%s)", c.name()).doesNotContain(MARK);
          assertThat(response.headers().map().toString())
              .as("응답 헤더 (%s)", c.name())
              .doesNotContain(MARK);
        });
    // 응답은 공통 오류 형식과 고정 메시지다. field 는 고정된 API 필드 이름만.
    responses.forEach(
        (c, response) -> {
          var error = LocalHttp.assertErrorEnvelope(response, 400, c.code(), c.field());
          String expectedMessage =
              c.field() == null
                  ? ErrorCode.INVALID_REQUEST.defaultMessage()
                  : ConnectionCatalogException.invalidSettings(c.field()).clientMessage();
          assertThat(error.path("message").stringValue())
              .as("message (%s)", c.name())
              .isEqualTo(expectedMessage);
        });
  }

  private static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    // 읽을 수 없는 JSON 과 객체가 아닌 본문: INVALID_REQUEST, field 없음
    cases.add(invalidRequest("malformed", "{\"password\":\"" + MARK + "Malformed\",", "Malformed"));
    cases.add(invalidRequest("unquoted", "{\"password\": " + MARK + "Unquoted}", "Unquoted"));
    cases.add(
        invalidRequest(
            "unquotedLater", "{\"name\":\"a\",\"password\":" + MARK + "Later}", "Later"));
    cases.add(invalidRequest("trailing", "{\"name\":\"a\"} " + MARK + "Trailing", "Trailing"));
    cases.add(
        invalidRequest(
            "duplicate",
            "{\"password\":\"" + MARK + "DupA\",\"password\":\"" + MARK + "DupB\"}",
            "DupA",
            "DupB"));
    cases.add(invalidRequest("empty", "", new String[0]));
    cases.add(invalidRequest("array", "[\"" + MARK + "Array\"]", "Array"));
    cases.add(invalidRequest("string", "\"" + MARK + "Root\"", "Root"));
    cases.add(invalidRequest("null", "null", new String[0]));
    // 모르는 속성: 이름도 값도 남지 않는다
    cases.add(
        invalidRequest(
            "unknown",
            "{\"" + MARK + "UnknownName\":\"" + MARK + "UnknownValue\"}",
            "UnknownName",
            "UnknownValue"));
    cases.add(
        invalidRequest("unknownObject", "{\"jdbcUrl\":{\"" + MARK + "Nested\":1}}", "Nested"));
    // 형식이 틀린 값: INVALID_PARAMETER, field 는 API 필드 이름
    cases.add(field("stringInPort", "{\"port\":\"" + MARK + "Port\"}", "port", "Port"));
    cases.add(
        field("stringInEnabled", "{\"enabled\":\"" + MARK + "Enabled\"}", "enabled", "Enabled"));
    cases.add(
        field(
            "stringInTimeout",
            "{\"connectTimeoutSeconds\":\"" + MARK + "Timeout\"}",
            "connectTimeoutSeconds",
            "Timeout"));
    cases.add(field("numberInName", "{\"name\":918273645501}", "name", "918273645501"));
    cases.add(field("booleanInHost", "{\"host\":true}", "host"));
    cases.add(field("objectInHost", "{\"host\":{\"v\":\"" + MARK + "Obj\"}}", "host", "Obj"));
    cases.add(field("numberInPassword", "{\"password\":736251409982}", "password", "736251409982"));
    cases.add(field("arrayInPassword", "{\"password\":[\"" + MARK + "Arr\"]}", "password", "Arr"));
    cases.add(
        field("fractionInPoolSize", "{\"maxPoolSize\":4.5519028377}", "maxPoolSize", "5519028377"));
    cases.add(field("overflowInPort", "{\"port\":99887766554433}", "port", "99887766554433"));
    cases.add(
        field(
            "optionValueNumber",
            "{\"options\":{\"sslmode\":6617283940}}",
            "options",
            "6617283940"));
    // PUT 도 같은 규칙이다. POST 의 version 은 모르는 속성이다
    cases.add(
        new Case(
            "versionOnPost",
            "POST",
            CONNECTIONS,
            "{\"version\":\"" + MARK + "PostVersion\"}",
            ErrorCode.INVALID_REQUEST,
            null,
            List.of(MARK + "PostVersion")));
    cases.add(
        new Case(
            "stringInVersion",
            "PUT",
            CONNECTIONS + "/c-1",
            "{\"version\":\"" + MARK + "Version\"}",
            ErrorCode.INVALID_PARAMETER,
            "version",
            List.of(MARK + "Version")));
    cases.add(
        new Case(
            "unquotedOnPut",
            "PUT",
            CONNECTIONS + "/c-1",
            "{\"version\":1,\"password\":" + MARK + "PutUnquoted}",
            ErrorCode.INVALID_REQUEST,
            null,
            List.of(MARK + "PutUnquoted")));
    return cases;
  }

  private static Case invalidRequest(String name, String body, String... markerSuffixes) {
    return new Case(
        name, "POST", CONNECTIONS, body, ErrorCode.INVALID_REQUEST, null, markers(markerSuffixes));
  }

  private static Case field(String name, String body, String field, String... markerSuffixes) {
    return new Case(
        name,
        "POST",
        CONNECTIONS,
        body,
        ErrorCode.INVALID_PARAMETER,
        field,
        markers(markerSuffixes));
  }

  /** 숫자 표지는 그대로, 나머지는 공통 앞부분을 붙인다. */
  private static List<String> markers(String... suffixes) {
    List<String> markers = new ArrayList<>();
    for (String suffix : suffixes) {
      markers.add(Character.isDigit(suffix.charAt(0)) ? suffix : MARK + suffix);
    }
    return markers;
  }

  private Map<String, @Nullable LogLevel> raiseToTrace(String... loggers) {
    Map<String, @Nullable LogLevel> previous = new LinkedHashMap<>();
    for (String logger : loggers) {
      var configuration = loggingSystem.getLoggerConfiguration(logger);
      previous.put(logger, configuration == null ? null : configuration.getConfiguredLevel());
      loggingSystem.setLogLevel(logger, LogLevel.TRACE);
    }
    return previous;
  }

  /**
   * @param markers 출력과 응답에 나오면 안 되는 요청 값
   * @param field 기대하는 error.field. null 이면 field 가 없어야 한다
   */
  private record Case(
      String name,
      String method,
      String path,
      String body,
      ErrorCode code,
      @Nullable String field,
      List<String> markers) {}
}
