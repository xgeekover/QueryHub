package com.queryhub.adapter.web.admin.cors;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * AC-14, P1-03 AC10, P1-09 AC12: 관리 체인의 CORS 설정이 Spring 기본값이 아니라 명시한 값인지 확인한다. 실제 HTTP 동작은 app 의
 * AdminCorsTest 가 본다.
 */
class AdminCorsConfigurationTest {

  @Test
  void noOriginsRegisterNoConfiguration() {
    UrlBasedCorsConfigurationSource source =
        new AdminCorsConfiguration(new AdminCorsProperties(null)).adminCorsConfigurationSource();

    assertThat(source.getCorsConfigurations()).isEmpty();
    assertThat(source.getCorsConfiguration(request("/admin/api/v1/runtime"))).isNull();
  }

  /**
   * P1-09 AC12 (사람의 결정 Q1): 메서드는 정확히 GET, POST, PUT, DELETE, 요청 헤더는 Authorization 과 Content-Type
   * 이다. P1-03 의 GET 만 허용하던 테스트(originsRegisterOneGetOnlyConfigurationForTheAdminApi)를 이 결정에 맞게 고쳤다.
   */
  @Test
  void originsRegisterOneConfigurationForTheAdminApiWithExactlyTheFourMethods() {
    UrlBasedCorsConfigurationSource source =
        new AdminCorsConfiguration(
                new AdminCorsProperties(List.of("tauri://localhost", "http://tauri.localhost")))
            .adminCorsConfigurationSource();

    Map<String, CorsConfiguration> configurations = source.getCorsConfigurations();
    assertThat(configurations).containsOnlyKeys("/admin/api/v1/**");
    CorsConfiguration config = configurations.get("/admin/api/v1/**");
    assertThat(config.getAllowedOrigins())
        .containsExactly("tauri://localhost", "http://tauri.localhost");
    assertThat(config.getAllowedOriginPatterns()).isNullOrEmpty();
    assertThat(config.getAllowedMethods()).containsExactly("GET", "POST", "PUT", "DELETE");
    assertThat(config.getAllowedHeaders()).containsExactly("Authorization", "Content-Type");
    assertThat(config.getExposedHeaders()).containsExactly("X-Request-Id");
    assertThat(config.getAllowCredentials()).isFalse();
    assertThat(config.getMaxAge()).isEqualTo(1800L);

    for (HttpMethod method :
        List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
      assertThat(config.checkHttpMethod(method))
          .as("%s", method)
          .containsExactly(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE);
    }
    for (HttpMethod method :
        List.of(HttpMethod.HEAD, HttpMethod.PATCH, HttpMethod.OPTIONS, HttpMethod.TRACE)) {
      assertThat(config.checkHttpMethod(method)).as("%s", method).isNull();
    }
    assertThat(config.checkOrigin("https://evil.example")).isNull();
    assertThat(config.checkOrigin("tauri://localhost")).isEqualTo("tauri://localhost");

    assertThat(source.getCorsConfiguration(request("/admin/api/v1/runtime"))).isSameAs(config);
    assertThat(source.getCorsConfiguration(request("/admin/api/v1/connections"))).isSameAs(config);
    assertThat(source.getCorsConfiguration(request("/admin/api/v1/connections/c-1/test")))
        .isSameAs(config);
    assertThat(source.getCorsConfiguration(request("/api/v1/x"))).isNull();
    assertThat(source.getCorsConfiguration(request("/actuator/health"))).isNull();
  }

  /** AllHeadersMustBeAllowed: 요청한 헤더가 모두 허용될 때만 통과한다. 하나라도 다르면 거부한다. */
  @Test
  void preflightHeadersPassOnlyWhenEveryRequestedHeaderIsAllowed() {
    CorsConfiguration config = tauriConfiguration();

    assertThat(config.checkHeaders(List.of("authorization"))).containsExactly("authorization");
    assertThat(config.checkHeaders(List.of("content-type"))).containsExactly("content-type");
    assertThat(config.checkHeaders(List.of("authorization", "content-type")))
        .containsExactly("authorization", "content-type");
    assertThat(config.checkHeaders(List.of("Authorization", "Content-Type")))
        .containsExactly("Authorization", "Content-Type");
    for (List<String> rejected :
        List.of(
            List.of("X-Custom"),
            List.of("x-foo"),
            List.of("if-match"),
            List.of("authorization", "X-Custom"),
            List.of("authorization", "if-match"),
            List.of("authorization", "content-type", "x-foo"))) {
      assertThat(config.checkHeaders(rejected)).as("%s", rejected).isNull();
    }
  }

  private static CorsConfiguration tauriConfiguration() {
    return new AdminCorsConfiguration(new AdminCorsProperties(List.of("tauri://localhost")))
        .adminCorsConfigurationSource()
        .getCorsConfigurations()
        .get("/admin/api/v1/**");
  }

  private static MockHttpServletRequest request(String path) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
    request.setServletPath(path);
    return request;
  }
}
