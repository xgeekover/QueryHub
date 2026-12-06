package com.queryhub.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.config.admin.TomcatRemoteAddressGuard;
import com.queryhub.app.support.QueryHubWebTest;
import com.queryhub.app.support.RawHttp;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.WithoutMetadataDatabase;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.catalina.Container;
import org.apache.catalina.Service;
import org.apache.catalina.Valve;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

/**
 * P1-03 AC7: 실제 포트에서 Host 허용 목록(DNS rebinding 방어). 유효한 토큰을 보내고 Host 만 바꾼다. 거부는 가드의 403 이거나 컨테이너의
 * 400 이다. 소켓 원격 주소 검사(AC6)는 루프백이 아닌 주소를 실제 소켓으로 만들 수 없으므로 AdminNetworkGuardFilterTest 가 맡는다.
 *
 * <p>P1-09 AC11: {@link ConnectionPaths} 가 연결 경로의 여섯 요청에서 허용 밖 Host(실제 포트)와 비루프백 원격 주소(이 런타임의 실제 보안
 * 필터 체인)를 403 으로 확인하고, SecurityFilterChain 빈이 하나인지 본다.
 */
class AdminHostAndLoopbackTest {

  private static final String AUTH = "Authorization: " + TestAdminToken.AUTHORIZATION;

  @Nested
  @QueryHubWebTest
  class Desktop {

    @LocalServerPort private int port;

    @Autowired private WebServerApplicationContext webServerContext;

    @ParameterizedTest
    @ValueSource(
        strings = {"localhost", "LOCALHOST:18580", "127.0.0.1:1420", "[::1]", "[::1]:18580"})
    void allowedHostsReachTheRuntimeInfo(String host) {
      RawHttp.Response response =
          send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: " + host, AUTH);

      assertThat(response.status()).as("%s %s", host, response.everything()).isEqualTo(200);
      assertThat(response.json().path("success").booleanValue()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "evil.example",
          "evil.example:18580",
          "localhost.evil.example",
          "localhost.",
          "127.0.0.2",
          "::1",
          "[::1%25lo0]",
          "user@localhost",
          "localhost:abc",
          "localhost:0",
          "localhost:65536"
        })
    void foreignOrMalformedHostsAreRejected(String host) {
      assertRejected(send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: " + host, AUTH), host);
    }

    @Test
    void missingHostOnHttp10IsForbidden() {
      RawHttp.Response response = send(port, "GET /admin/api/v1/runtime HTTP/1.0", AUTH);

      assertThat(response.status()).as(response.everything()).isEqualTo(403);
      RawHttp.assertErrorEnvelope(response, Set.of(403));
    }

    @Test
    void twoHostHeadersAreRejected() {
      assertRejected(
          send(
              port,
              "GET /admin/api/v1/runtime HTTP/1.1",
              "Host: localhost",
              "Host: localhost",
              AUTH),
          "two");
    }

    @Test
    void absoluteFormTargetNamingAForeignHostIsRejected() {
      assertRejected(
          send(
              port,
              "GET http://evil.example/admin/api/v1/runtime HTTP/1.1",
              "Host: 127.0.0.1",
              AUTH),
          "absolute-form");
    }

    /** R1: desktop 의 Tomcat 파이프라인에는 RemoteIpValve 도, 허용 목록 밖의 valve 도 없다. */
    @Test
    void desktopPipelineHasNoRemoteAddressRewritingValve() {
      Tomcat tomcat = ((TomcatWebServer) webServerContext.getWebServer()).getTomcat();
      List<String> valves = new ArrayList<>();
      for (Service service : tomcat.getServer().findServices()) {
        collectValves(service.getContainer(), valves);
      }

      assertThat(valves).isNotEmpty().noneMatch(v -> v.contains("RemoteIp"));
      assertThat(TomcatRemoteAddressGuard.disallowedValves(tomcat)).isEmpty();
    }

    /** R1: X-Forwarded-For 와 Forwarded 는 루프백 판정에 쓰이지 않는다 (RemoteIpValve 가 있으면 403 이 된다). */
    @Test
    void forwardedHeadersDoNotChangeTheLoopbackDecision() {
      RawHttp.Response response =
          send(
              port,
              "GET /admin/api/v1/runtime HTTP/1.1",
              "Host: localhost",
              "X-Forwarded-For: 192.0.2.10",
              "X-Forwarded-Proto: https",
              "Forwarded: for=192.0.2.10",
              AUTH);

      assertThat(response.status()).as(response.everything()).isEqualTo(200);
    }

    @Test
    void preflightIsAlsoGuarded() {
      RawHttp.Response response =
          send(
              port,
              "OPTIONS /admin/api/v1/runtime HTTP/1.1",
              "Host: evil.example",
              "Origin: tauri://localhost",
              "Access-Control-Request-Method: GET");

      assertThat(response.status()).isEqualTo(403);
      assertThat(response.header("Access-Control-Allow-Origin")).isEmpty();
    }
  }

  /**
   * P1-09 AC11: P1-03 의 층이 연결 경로(GET 목록·읽기, POST 만들기, PUT, DELETE, POST /test)에도 그대로다. 이 문맥에는
   * Metadata 저장소가 없으므로 두 층을 지난 요청은 컨트롤러의 오류(401·403 이 아닌 상태)가 된다. 그래서 403 은 층이 막은 것이다.
   */
  @Nested
  @QueryHubWebTest
  class ConnectionPaths {

    @LocalServerPort private int port;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    private Filter springSecurityFilterChain;

    @Autowired private ApplicationContext context;

    @ParameterizedTest(name = "{0} {1} Host: {2}")
    @MethodSource("com.queryhub.app.web.AdminHostAndLoopbackTest#connectionRoutesAndForeignHosts")
    void foreignHostIsForbiddenOnEveryConnectionRoute(String method, String path, String host) {
      RawHttp.Response response = sendRoute(port, method, path, host);

      assertThat(response.status()).as("%s %s", host, response.everything()).isEqualTo(403);
      assertRejected(response, host);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("com.queryhub.app.web.AdminHostAndLoopbackTest#connectionRoutes")
    void allowedHostPassesTheLayersOnEveryConnectionRoute(String method, String path) {
      // 대조군: 같은 요청이 허용된 Host 로 오면 두 층을 지나 컨트롤러에 닿는다.
      RawHttp.Response response = sendRoute(port, method, path, "localhost:" + port);

      assertThat(response.status()).as(response.everything()).isNotIn(401, 403);
    }

    /**
     * 소켓 원격 주소는 실제 소켓으로 바꿀 수 없으므로(AdminNetworkGuardFilterTest 와 같은 이유) 이 런타임의 실제 보안 필터 체인
     * (springSecurityFilterChain)에 원격 주소만 바꾼 요청을 넣는다. X-Forwarded-For 는 판정에 쓰이지 않는다.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("com.queryhub.app.web.AdminHostAndLoopbackTest#connectionRoutes")
    void nonLoopbackClientIsForbiddenOnEveryConnectionRoute(String method, String path)
        throws Exception {
      for (String remote : List.of("192.0.2.10", "10.0.0.1", "fe80::1", "::ffff:192.0.2.10")) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        springSecurityFilterChain.doFilter(mockRoute(method, path, remote), response, chain);

        assertThat(chain.getRequest()).as("%s 는 관리 체인을 지나지 못한다", remote).isNull();
        assertThat(response.getStatus()).as(remote).isEqualTo(403);
        assertThat(
                JSON.readTree(response.getContentAsString())
                    .path("error")
                    .path("code")
                    .stringValue())
            .as(remote)
            .isEqualTo("FORBIDDEN");
        assertThat(response.getHeader("WWW-Authenticate")).as(remote).isNull();
      }
      // 대조군: 같은 요청이 루프백에서 오면 관리 체인을 지난다(403 은 원격 주소 때문이다).
      for (String remote : List.of("127.0.0.1", "::1")) {
        MockFilterChain chain = new MockFilterChain();
        springSecurityFilterChain.doFilter(
            mockRoute(method, path, remote), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).as(remote).isNotNull();
      }
    }

    @Test
    void oneSecurityFilterChainServesTheConnectionPaths() {
      Map<String, SecurityFilterChain> chains = context.getBeansOfType(SecurityFilterChain.class);

      assertThat(chains).hasSize(1);
      SecurityFilterChain chain = chains.values().iterator().next();
      connectionRoutes()
          .forEach(
              route -> {
                Object[] args = route.get();
                assertThat(
                        chain.matches(mockRoute((String) args[0], (String) args[1], "127.0.0.1")))
                    .as("%s %s", args[0], args[1])
                    .isTrue();
              });
    }
  }

  @Nested
  class ConfiguredHosts {

    @Test
    void desktopAcceptsAConfiguredHostName() {
      try (ConfigurableApplicationContext context =
          start("desktop", "--queryhub.admin.allowed-hosts=admin.example")) {
        int port = port(context);
        assertThat(
                send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: admin.example", AUTH)
                    .status())
            .isEqualTo(200);
        assertThat(
                send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: localhost", AUTH).status())
            .isEqualTo(200);
        assertRejected(
            send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: evil.example", AUTH), "evil");
      }
    }

    @Test
    void serverWithoutAllowedHostsAcceptsAnyHostWithTheToken() {
      try (ConfigurableApplicationContext context = start("server")) {
        int port = port(context);
        RawHttp.Response response =
            send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: anything.example", AUTH);
        assertThat(response.status()).as(response.everything()).isEqualTo(200);
        assertThat(response.json().path("data").path("mode").stringValue()).isEqualTo("server");
        // 토큰은 그대로 필요하다.
        assertThat(
                send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: anything.example").status())
            .isEqualTo(401);
      }
    }

    @Test
    void serverWithAllowedHostsChecksTheHost() {
      try (ConfigurableApplicationContext context =
          start("server", "--queryhub.admin.allowed-hosts=admin.example")) {
        int port = port(context);
        assertThat(
                send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: admin.example", AUTH)
                    .status())
            .isEqualTo(200);
        assertRejected(
            send(port, "GET /admin/api/v1/runtime HTTP/1.1", "Host: anything.example", AUTH),
            "server");
      }
    }

    private ConfigurableApplicationContext start(String profile, String... extraArgs) {
      List<String> args = new ArrayList<>(List.of("--server.address=127.0.0.1", "--server.port=0"));
      args.addAll(List.of(extraArgs));
      return new SpringApplicationBuilder(QueryHubApplication.class)
          .web(WebApplicationType.SERVLET)
          .profiles(profile)
          .properties(
              WithoutMetadataDatabase.PROPERTY, TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
          .initializers(TestComponentScanExclusion::register)
          .run(args.toArray(String[]::new));
    }

    private int port(ConfigurableApplicationContext context) {
      return ((WebServerApplicationContext) context).getWebServer().getPort();
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String CONNECTION_BODY = "{\"name\":\"guard-probe\"}";

  /** P1-09 의 연결 경로 여섯 개: 메서드와 경로. */
  static Stream<Arguments> connectionRoutes() {
    return Stream.of(
        Arguments.of("GET", "/admin/api/v1/connections"),
        Arguments.of("POST", "/admin/api/v1/connections"),
        Arguments.of("GET", "/admin/api/v1/connections/c-1"),
        Arguments.of("PUT", "/admin/api/v1/connections/c-1"),
        Arguments.of("DELETE", "/admin/api/v1/connections/c-1"),
        Arguments.of("POST", "/admin/api/v1/connections/c-1/test"));
  }

  static Stream<Arguments> connectionRoutesAndForeignHosts() {
    return connectionRoutes()
        .flatMap(
            route ->
                Stream.of("evil.example", "127.0.0.2", "localhost.evil.example")
                    .map(host -> Arguments.of(route.get()[0], route.get()[1], host)));
  }

  private static boolean hasBody(String method, String path) {
    return (method.equals("POST") || method.equals("PUT")) && !path.endsWith("/test");
  }

  /** 유효한 토큰을 붙여 연결 경로로 보낸다. 만들기와 고치기는 JSON 본문이 있다. */
  private static RawHttp.Response sendRoute(int port, String method, String path, String host) {
    String requestLine = method + " " + path + " HTTP/1.1";
    if (!hasBody(method, path)) {
      return RawHttp.send(
          port, RawHttp.request(requestLine, "Host: " + host, AUTH, "Content-Length: 0"));
    }
    byte[] body = CONNECTION_BODY.getBytes(StandardCharsets.UTF_8);
    return RawHttp.send(
        port,
        RawHttp.request(
                requestLine,
                "Host: " + host,
                AUTH,
                "Content-Type: application/json",
                "Content-Length: " + body.length)
            + CONNECTION_BODY);
  }

  /** 실제 보안 필터 체인에 넣을 요청: 허용된 Host, 유효한 토큰, 루프백을 흉내 내는 전달 헤더, 주어진 소켓 원격 주소. */
  private static MockHttpServletRequest mockRoute(String method, String path, String remote) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    request.setServletPath(path);
    request.setRemoteAddr(remote);
    request.setServerName("localhost");
    request.setServerPort(18580);
    request.addHeader("Host", "localhost:18580");
    request.addHeader("Authorization", TestAdminToken.AUTHORIZATION);
    request.addHeader("X-Forwarded-For", "127.0.0.1");
    request.addHeader("Forwarded", "for=127.0.0.1");
    if (hasBody(method, path)) {
      request.setContentType("application/json");
      request.setContent(CONNECTION_BODY.getBytes(StandardCharsets.UTF_8));
    }
    return request;
  }

  private static void collectValves(Container container, List<String> valves) {
    for (Valve valve : container.getPipeline().getValves()) {
      valves.add(valve.getClass().getName());
    }
    for (Container child : container.findChildren()) {
      collectValves(child, valves);
    }
  }

  private static RawHttp.Response send(int port, String requestLine, String... headers) {
    return RawHttp.send(port, RawHttp.request(requestLine, headers));
  }

  private static void assertRejected(RawHttp.Response response, String label) {
    assertThat(response.status()).as("%s %s", label, response.everything()).isIn(400, 403);
    assertThat(response.body()).doesNotContain("queryhub-runtime");
    if (response.status() == 403) {
      RawHttp.assertErrorEnvelope(response, Set.of(403));
      assertThat(response.json().path("error").path("code").stringValue()).isEqualTo("FORBIDDEN");
    }
  }
}
