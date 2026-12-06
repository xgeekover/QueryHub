package com.queryhub.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.adapter.web.admin.cors.AdminCorsProperties;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.LocalHttp;
import com.queryhub.app.support.QueryHubWebTest;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.WithoutMetadataDatabase;
import com.queryhub.domain.error.ErrorCode;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

/**
 * AC-14: 관리 API 의 CORS. 실제 Tomcat(127.0.0.1, 임의 포트)에 HTTP 로 보낸다. Docker 없이 돈다.
 *
 * <p>desktop 프로파일은 Tauri WebView 의 출처 두 개만 허용한다. P1-09(사람의 결정 Q1)부터 메서드는 GET, POST, PUT, DELETE, 요청
 * 헤더는 Authorization 과 Content-Type 이다. 쓰기에도 토큰이 필요하다. 거부된 CORS 요청은 Spring 의 403 "Invalid CORS
 * request" 본문을 받는다(Q2). server 프로파일에는 CORS 매핑이 없다. 잘못된 출처 설정은 웹 서버가 포트를 열기 전에 기동을 멈춘다.
 */
class AdminCorsTest {

  private static final String RUNTIME_PATH = "/admin/api/v1/runtime";
  private static final String HEALTH_PATH = "/actuator/health";
  private static final String CONNECTIONS = "/admin/api/v1/connections";
  private static final String CONNECTION = CONNECTIONS + "/c-1";
  private static final String CONNECTION_TEST = CONNECTION + "/test";

  private static final String TAURI_ORIGIN = "tauri://localhost";
  private static final String WINDOWS_ORIGIN = "http://tauri.localhost";

  private static final String ACAO = "Access-Control-Allow-Origin";
  private static final String ACAC = "Access-Control-Allow-Credentials";
  private static final String ACAM = "Access-Control-Allow-Methods";
  private static final String ACEH = "Access-Control-Expose-Headers";
  private static final String ACAH = "Access-Control-Allow-Headers";

  /** P1-09 AC12: preflight 의 Access-Control-Allow-Methods 값 그대로. */
  private static final String ALLOWED_METHODS = "GET,POST,PUT,DELETE";

  /** P1-09 AC13 (사람의 결정 Q2): 거부된 CORS 요청의 본문. Spring DefaultCorsProcessor 의 것 그대로다. */
  private static final String INVALID_CORS_REQUEST = "Invalid CORS request";

  @Nested
  @QueryHubWebTest
  class DesktopProfile {

    @LocalServerPort private int port;

    @Autowired private AdminCorsProperties properties;

    private LocalHttp http;

    @BeforeEach
    void setUp() {
      http = new LocalHttp(port);
    }

    @Test
    void desktopProfileAllowsExactlyTheTwoWebViewOrigins() {
      assertThat(properties.allowedOrigins()).containsExactly(TAURI_ORIGIN, WINDOWS_ORIGIN);
    }

    @ParameterizedTest
    @ValueSource(strings = {TAURI_ORIGIN, WINDOWS_ORIGIN})
    void webViewOriginReadsTheRuntimeInfo(String origin) {
      HttpResponse<String> response = adminGet(http, RUNTIME_PATH, origin);

      assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
      assertThat(response.headers().firstValue(ACAO)).hasValue(origin);
      assertThat(headerValues(response, "Vary")).contains("Origin");
      assertThat(headerValues(response, ACEH)).contains("X-Request-Id");
      assertThat(response.headers().firstValue(ACAC)).isEmpty();
      assertThat(LocalHttp.json(response).path("success").booleanValue()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:1420", "https://evil.example"})
    void otherOriginsAreRejected(String origin) {
      // 유효한 토큰이 있어도 CORS 가 거부한다 (P1-03 전과 같은 의미).
      HttpResponse<String> response = adminGet(http, RUNTIME_PATH, origin);

      assertInvalidCorsRequest(response);
      assertThat(response.body()).doesNotContain("queryhub-runtime");
    }

    /**
     * P1-09 AC12: Access-Control-Allow-Methods 는 정확히 GET,POST,PUT,DELETE 다. P1-03 의
     * preflightForGetIsAllowedAndListsOnlyGet(GET 만 나열)을 사람의 결정 Q1 에 맞게 고쳤다.
     */
    @Test
    void preflightForGetIsAllowedAndListsExactlyTheFourMethods() {
      HttpResponse<String> response = preflight(http, TAURI_ORIGIN, "GET", null);

      assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
      assertThat(response.headers().firstValue(ACAO)).hasValue(TAURI_ORIGIN);
      assertThat(response.headers().allValues(ACAM)).containsExactly(ALLOWED_METHODS);
      assertThat(response.headers().firstValue(ACAC)).isEmpty();
      assertThat(response.headers().firstValue(ACAH)).isEmpty();
    }

    /**
     * P1-09 AC12: 두 출처의 쓰기 preflight(요청 헤더 authorization, content-type)는 토큰 없이 통과한다. P1-03 의
     * preflightForPostWithAuthorizationIsRejected 와 preflightForOtherMethodsIsRejected 의
     * POST·PUT·DELETE 는 거부를 고정했는데, 사람의 결정 Q1 로 뜻이 바뀌어 이 테스트가 되었다.
     */
    @ParameterizedTest(name = "{0} {1} {2}")
    @CsvSource({
      "tauri://localhost, POST, /admin/api/v1/connections",
      "tauri://localhost, PUT, /admin/api/v1/connections/c-1",
      "tauri://localhost, DELETE, /admin/api/v1/connections/c-1",
      "tauri://localhost, POST, /admin/api/v1/connections/c-1/test",
      "http://tauri.localhost, POST, /admin/api/v1/connections",
      "http://tauri.localhost, PUT, /admin/api/v1/connections/c-1",
      "http://tauri.localhost, DELETE, /admin/api/v1/connections/c-1",
      "http://tauri.localhost, POST, /admin/api/v1/connections/c-1/test"
    })
    void writePreflightFromTheWebViewIsAllowedWithoutAToken(
        String origin, String method, String path) {
      HttpResponse<String> response =
          preflight(http, path, origin, method, "authorization, content-type");

      assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
      assertThat(response.body()).isEmpty();
      assertThat(response.headers().allValues(ACAO)).containsExactly(origin);
      assertThat(response.headers().allValues(ACAM)).containsExactly(ALLOWED_METHODS);
      assertThat(headerValues(response, ACAH))
          .extracting(value -> value.toLowerCase(Locale.ROOT))
          .containsExactly("authorization", "content-type");
      assertThat(response.headers().allValues("Access-Control-Max-Age")).containsExactly("1800");
      assertThat(headerValues(response, "Vary")).contains("Origin");
      assertThat(response.headers().firstValue(ACAC)).isEmpty();
      assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    }

    /** P1-09 AC12: PATCH 와 HEAD 는 허용 메서드가 아니다 (P1-03 의 같은 이름 테스트는 POST·PUT·PATCH·DELETE 였다). */
    @ParameterizedTest
    @ValueSource(strings = {"PATCH", "HEAD"})
    void preflightForOtherMethodsIsRejected(String method) {
      assertInvalidCorsRequest(
          preflight(http, CONNECTION, TAURI_ORIGIN, method, "authorization, content-type"));
      assertInvalidCorsRequest(preflight(http, WINDOWS_ORIGIN, method, null));
    }

    @Test
    void preflightWithARequestHeaderIsRejected() {
      HttpResponse<String> response = preflight(http, TAURI_ORIGIN, "GET", "X-Custom");

      assertInvalidCorsRequest(response);
    }

    @Test
    void preflightFromAnotherOriginIsRejected() {
      HttpResponse<String> response = preflight(http, "http://localhost:1420", "GET", null);

      assertInvalidCorsRequest(response);
    }

    /** P1-09 AC12: 다른 출처의 쓰기 preflight 는 허용 메서드·헤더여도 거부한다. */
    @ParameterizedTest
    @ValueSource(
        strings = {
          "http://localhost:1420",
          "https://evil.example",
          "null",
          "tauri://localhost.evil.example",
          "https://tauri.localhost"
        })
    void writePreflightFromAnotherOriginIsRejected(String origin) {
      assertInvalidCorsRequest(
          preflight(http, CONNECTIONS, origin, "POST", "authorization, content-type"));
    }

    @ParameterizedTest
    @ValueSource(strings = {TAURI_ORIGIN, WINDOWS_ORIGIN})
    void preflightAllowingTheAuthorizationHeaderNeedsNoToken(String origin) {
      // P1-03 AC10: preflight 는 토큰 없이 답한다. P1-09 AC12: 메서드 목록은 GET,POST,PUT,DELETE 다(전에는 GET 만).
      HttpResponse<String> response = preflight(http, origin, "GET", "authorization");

      assertThat(response.statusCode()).as("body=%s", response.body()).isBetween(200, 299);
      assertThat(response.headers().allValues(ACAO)).containsExactly(origin);
      assertThat(headerValues(response, ACAH))
          .extracting(value -> value.toLowerCase(Locale.ROOT))
          .containsExactly("authorization");
      assertThat(headerValues(response, ACAM)).containsExactly("GET", "POST", "PUT", "DELETE");
      assertThat(response.headers().firstValue(ACAC)).isEmpty();
      assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    }

    /** P1-09 AC12: 허용 헤더는 Authorization 과 Content-Type 뿐이다. 다른 헤더가 하나라도 있으면 거부한다. */
    @ParameterizedTest(name = "{0} [{1}]")
    @CsvSource({
      "GET, x-foo",
      "GET, 'authorization, x-foo'",
      "POST, if-match",
      "POST, 'authorization, content-type, if-match'",
      "PUT, 'authorization, content-type, x-foo'",
      "PUT, if-match",
      "DELETE, 'authorization, if-match'"
    })
    void preflightAskingForOtherHeadersIsRejected(String method, String requestHeaders) {
      assertInvalidCorsRequest(preflight(http, CONNECTION, TAURI_ORIGIN, method, requestHeaders));
    }

    /**
     * P1-09 AC12: 허용 출처의 토큰 없는 쓰기는 401 이고 Access-Control-Allow-Origin 이 한 번 붙는다(UI 가 네트워크 오류가 아닌
     * 401 을 읽는다). CORS 는 인증이 아니다.
     */
    @ParameterizedTest(name = "{0} {1} {2}")
    @CsvSource({
      "tauri://localhost, POST, /admin/api/v1/connections",
      "http://tauri.localhost, POST, /admin/api/v1/connections",
      "tauri://localhost, PUT, /admin/api/v1/connections/c-1",
      "http://tauri.localhost, DELETE, /admin/api/v1/connections/c-1",
      "tauri://localhost, POST, /admin/api/v1/connections/c-1/test"
    })
    void tokenlessWriteFromTheWebViewGetsUnauthorizedWithCorsHeadersOnce(
        String origin, String method, String path) {
      HttpResponse<String> response =
          http.send(write(http.request(path), method, path).header("Origin", origin).build());

      LocalHttp.assertErrorEnvelope(response, 401, ErrorCode.UNAUTHORIZED);
      assertThat(response.headers().allValues(ACAO)).containsExactly(origin);
      assertThat(headerValues(response, ACEH)).contains("X-Request-Id");
      assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer");
      assertThat(response.headers().firstValue(ACAC)).isEmpty();
    }

    /**
     * P1-09 AC12: Origin 이 없는 text/plain 단순 POST(브라우저가 preflight 없이 보내는 형태)는 토큰이 없으면 401 이다. CORS
     * 헤더는 없다.
     */
    @ParameterizedTest
    @ValueSource(strings = {CONNECTIONS, CONNECTION_TEST})
    void originlessTextPlainSimplePostWithoutATokenIsUnauthorized(String path) {
      HttpResponse<String> response = http.send(textPlainPost(http.request(path)).build());

      LocalHttp.assertErrorEnvelope(response, 401, ErrorCode.UNAUTHORIZED);
      assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer");
      assertNoCorsHeaders(response);
    }

    /**
     * P1-09 AC13 (사람의 결정 Q2): 거부된 CORS 요청은 Spring 의 403 본문 "Invalid CORS request" 그대로다(공통 오류 형식이
     * 아니다). X-Request-Id 는 붙는다. 다른 출처의 요청은 토큰 검사보다 먼저 CORS 가 거부한다.
     */
    @Test
    void rejectedCorsRequestsKeepSpringsInvalidCorsRequestBody() {
      String evil = "https://evil.example";
      Map<String, HttpResponse<String>> rejected = new LinkedHashMap<>();
      rejected.put(
          "다른 출처의 preflight",
          preflight(http, CONNECTIONS, evil, "POST", "authorization, content-type"));
      rejected.put(
          "PATCH preflight",
          preflight(http, CONNECTION, TAURI_ORIGIN, "PATCH", "authorization, content-type"));
      rejected.put(
          "허용 밖 요청 헤더", preflight(http, CONNECTIONS, TAURI_ORIGIN, "POST", "authorization, x-foo"));
      rejected.put("토큰 있는 다른 출처 GET", adminGet(http, CONNECTIONS, evil));
      rejected.put(
          "토큰 있는 다른 출처 POST",
          http.send(
              write(http.adminRequest(CONNECTIONS), "POST", CONNECTIONS)
                  .header("Origin", evil)
                  .build()));
      rejected.put(
          "토큰 없는 다른 출처 text/plain POST",
          http.send(textPlainPost(http.request(CONNECTIONS)).header("Origin", evil).build()));

      rejected.forEach(
          (label, response) -> {
            assertThat(response.statusCode())
                .as("%s, body=%s", label, response.body())
                .isEqualTo(403);
            assertInvalidCorsRequest(response);
            assertThat(response.headers().firstValue("WWW-Authenticate")).as(label).isEmpty();
          });
    }

    @Test
    void tokenlessGetFromTheWebViewGetsUnauthorizedWithCorsHeadersOnce() {
      // 401 에도 CORS 헤더가 붙어야 UI 가 네트워크 오류가 아닌 401 을 본다. MVC 매핑이 없으므로 한 번만 붙는다.
      HttpResponse<String> response = get(http, RUNTIME_PATH, TAURI_ORIGIN);

      LocalHttp.assertErrorEnvelope(response, 401, ErrorCode.UNAUTHORIZED);
      assertThat(response.headers().allValues(ACAO)).containsExactly(TAURI_ORIGIN);
      assertThat(response.headers().allValues("WWW-Authenticate")).containsExactly("Bearer");
    }

    @Test
    void requestWithoutOriginIsUnchanged() {
      HttpResponse<String> response = http.adminGet(RUNTIME_PATH);

      assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
      assertThat(response.headers().firstValue(ACAO)).isEmpty();
      JsonNode body = LocalHttp.json(response);
      assertThat(body.propertyNames()).containsExactlyInAnyOrder("success", "data", "meta");
      assertThat(body.path("data").path("name").stringValue()).isEqualTo("queryhub-runtime");
      assertThat(body.path("data").path("mode").stringValue()).isEqualTo("desktop");
    }

    @Test
    void actuatorHasNoCors() {
      HttpResponse<String> response = get(http, HEALTH_PATH, TAURI_ORIGIN);

      assertThat(response.headers().firstValue(ACAO)).isEmpty();
    }
  }

  @Nested
  class ServerProfile {

    @Test
    void serverProfileRegistersNoCorsMapping() {
      try (ConfigurableApplicationContext context = startServerProfile()) {
        assertThat(context.getBean(AdminCorsProperties.class).enabled()).isFalse();
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        LocalHttp http = new LocalHttp(port);

        HttpResponse<String> get = adminGet(http, RUNTIME_PATH, TAURI_ORIGIN);
        assertThat(get.statusCode()).as("body=%s", get.body()).isEqualTo(200);
        assertThat(get.headers().firstValue(ACAO)).isEmpty();
        assertThat(LocalHttp.json(get).path("data").path("mode").stringValue()).isEqualTo("server");

        HttpResponse<String> preflight = preflight(http, TAURI_ORIGIN, "GET", null);
        assertThat(preflight.headers().firstValue(ACAO)).isEmpty();
        assertThat(preflight.headers().firstValue(ACAM)).isEmpty();
        assertNoCorsHeaders(get);
        assertNoCorsHeaders(preflight);
        HttpResponse<String> tokenless = get(http, RUNTIME_PATH, TAURI_ORIGIN);
        assertThat(tokenless.statusCode()).isEqualTo(401);
        assertNoCorsHeaders(tokenless);
        // P1-09 AC12: 쓰기 메서드와 연결 경로에도 CORS 가 없다.
        assertNoCorsHeaders(
            preflight(http, CONNECTIONS, TAURI_ORIGIN, "POST", "authorization, content-type"));
        assertNoCorsHeaders(preflight(http, CONNECTION, WINDOWS_ORIGIN, "DELETE", "authorization"));
        HttpResponse<String> tokenlessPost =
            http.send(
                write(http.request(CONNECTIONS), "POST", CONNECTIONS)
                    .header("Origin", TAURI_ORIGIN)
                    .build());
        LocalHttp.assertErrorEnvelope(tokenlessPost, 401, ErrorCode.UNAUTHORIZED);
        assertNoCorsHeaders(tokenlessPost);
      }
    }

    @Test
    void sharedAndServerConfigurationHaveNoCorsKey() throws IOException {
      for (String file : List.of("application.yml", "application-server.yml")) {
        assertThat(new ClassPathResource(file).getContentAsString(StandardCharsets.UTF_8))
            .as(file)
            .doesNotContainIgnoringCase("cors");
      }
    }

    private ConfigurableApplicationContext startServerProfile() {
      return new SpringApplicationBuilder(QueryHubApplication.class)
          .web(WebApplicationType.SERVLET)
          .profiles("server")
          .properties(
              WithoutMetadataDatabase.PROPERTY, TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
          .initializers(TestComponentScanExclusion::register)
          .run("--server.address=127.0.0.1", "--server.port=0");
    }
  }

  @Nested
  class Validation {

    @ParameterizedTest
    @ValueSource(strings = {"*", "null", "tauri://localhost/path", "ftp://x", "http://*.example"})
    void invalidOriginStopsStartupBeforeTheWebServer(String origin) {
      assertRejected(start(false, origin), origin);
    }

    @Test
    void invalidOriginStopsStartupAlsoWithLazyInitialization() {
      assertRejected(start(true, "*"), "*");
    }

    private void assertRejected(StartupAttempt attempt, String origin) {
      assertThat(attempt.failure()).as("잘못된 출처 '%s' 로는 기동할 수 없어야 한다", origin).isNotNull();
      assertThat(attempt.failure())
          .rootCause()
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(AdminCorsProperties.ALLOWED_ORIGINS)
          .hasMessageContaining("'" + origin + "'");
      assertThat(attempt.webServerStarted()).as("포트를 열기 전에 실패해야 한다").isFalse();
    }

    private StartupAttempt start(boolean lazy, String origin) {
      AtomicBoolean webServerStarted = new AtomicBoolean();
      ApplicationListener<ApplicationEvent> webServerListener =
          event -> {
            if (event instanceof WebServerInitializedEvent) {
              webServerStarted.set(true);
            }
          };
      SpringApplication application =
          new SpringApplicationBuilder(QueryHubApplication.class)
              .web(WebApplicationType.SERVLET)
              .lazyInitialization(lazy)
              .profiles("desktop")
              .properties(
                  WithoutMetadataDatabase.PROPERTY, TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
              .initializers(TestComponentScanExclusion::register)
              .listeners(webServerListener)
              .build();
      List<String> args =
          new ArrayList<>(
              List.of(
                  "--server.address=127.0.0.1",
                  "--server.port=0",
                  "--" + AdminCorsProperties.ALLOWED_ORIGINS + "=" + origin));
      Throwable failure =
          catchThrowable(
              () -> {
                try (ConfigurableApplicationContext context =
                    application.run(args.toArray(String[]::new))) {
                  assertThat(context.isActive()).isTrue();
                }
              });
      return new StartupAttempt(failure, webServerStarted.get());
    }
  }

  private static HttpResponse<String> get(LocalHttp http, String path, String origin) {
    return http.send(http.request(path).header("Origin", origin).GET().build());
  }

  private static HttpResponse<String> adminGet(LocalHttp http, String path, String origin) {
    return http.send(http.adminRequest(path).header("Origin", origin).GET().build());
  }

  private static void assertNoCorsHeaders(HttpResponse<String> response) {
    assertThat(response.headers().map().keySet())
        .noneMatch(name -> name.toLowerCase(Locale.ROOT).startsWith("access-control-"));
  }

  /**
   * 거부된 CORS 요청(P1-09 AC13): 403, 본문 "Invalid CORS request" 그대로(JSON 이 아니다), CORS 허용 헤더 없음,
   * X-Request-Id 있음.
   */
  private static void assertInvalidCorsRequest(HttpResponse<String> response) {
    assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(403);
    assertThat(response.body()).isEqualTo(INVALID_CORS_REQUEST);
    assertThat(response.headers().firstValue(ACAO)).isEmpty();
    assertThat(response.headers().firstValue(ACAM)).isEmpty();
    assertThat(LocalHttp.requestIdHeader(response)).as("X-Request-Id").isNotBlank();
  }

  /** 토큰 없이 JSON 본문을 보내는 쓰기 요청. DELETE 와 POST .../test 는 본문이 없다. */
  private static HttpRequest.Builder write(
      HttpRequest.Builder builder, String method, String path) {
    if (method.equals("DELETE") || path.endsWith("/test")) {
      return builder.method(method, HttpRequest.BodyPublishers.noBody());
    }
    return builder
        .header("Content-Type", "application/json")
        .method(method, HttpRequest.BodyPublishers.ofString("{\"name\":\"cors-probe\"}"));
  }

  /** 브라우저가 preflight 없이 보내는 단순 POST (Content-Type: text/plain). */
  private static HttpRequest.Builder textPlainPost(HttpRequest.Builder builder) {
    return builder
        .header("Content-Type", "text/plain")
        .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"simple-post\"}"));
  }

  private static HttpResponse<String> preflight(
      LocalHttp http, String origin, String method, @Nullable String requestHeaders) {
    return preflight(http, RUNTIME_PATH, origin, method, requestHeaders);
  }

  private static HttpResponse<String> preflight(
      LocalHttp http, String path, String origin, String method, @Nullable String requestHeaders) {
    HttpRequest.Builder builder =
        http.request(path)
            .header("Origin", origin)
            .header("Access-Control-Request-Method", method)
            .method("OPTIONS", HttpRequest.BodyPublishers.noBody());
    if (requestHeaders != null) {
      builder.header("Access-Control-Request-Headers", requestHeaders);
    }
    return http.send(builder.build());
  }

  /** 같은 이름의 모든 헤더 값을 쉼표로 나눠 모은다. */
  private static List<String> headerValues(HttpResponse<String> response, String name) {
    List<String> values = new ArrayList<>();
    for (String value : response.headers().allValues(name)) {
      for (String part : value.split(",")) {
        values.add(part.trim());
      }
    }
    return values;
  }

  private record StartupAttempt(@Nullable Throwable failure, boolean webServerStarted) {}
}
