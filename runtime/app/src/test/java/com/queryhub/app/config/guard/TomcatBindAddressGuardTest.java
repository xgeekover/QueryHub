package com.queryhub.app.config.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.WithoutMetadataDatabase;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.env.MockEnvironment;

/**
 * P1-12e AC15 (P103-1 두 번째 방어선): {@link TomcatBindAddressGuard}.
 *
 * <p>규칙은 시작하지 않은 Tomcat 커넥터(소켓을 열지 않는다)와 MockEnvironment 로 본다. 커넥터를 찾는 길(TomcatWebServer 가 떼어 둔
 * 커넥터)은 시작하지 않은 실제 TomcatWebServer 로 보고, 그 길이 실패하는 경우는 읽는 길을 바꿔 넣어 본다. 실제 기동은 127.0.0.1 에만 열거나,
 * 커넥터를 192.0.2.1(TEST-NET-1, 이 컴퓨터에 없는 주소)로 바꾸어 검사가 포트를 열기 전에 멈추는지 본다(일반 초기화와 lazy 초기화). 검사가 빠지면 그
 * 기동은 192.0.2.1 에 묶지 못해 다른 오류로 실패한다. 모든 인터페이스(0.0.0.0, ::)에 묶는 테스트는 없다.
 */
class TomcatBindAddressGuardTest {

  private static final String TEST_NET = "192.0.2.1";

  // ---- 규칙 (가짜 커넥터) ----

  @Test
  void desktopRefusesAConnectorWithoutAnAddress() {
    TomcatBindAddressGuard guard = guard(profile("desktop"), connector(null));

    assertThatThrownBy(guard::start)
        .isInstanceOf(IllegalStateException.class)
        .hasNoCause()
        .hasMessage(
            "desktop 프로파일인데 Tomcat 커넥터가 루프백이 아닌 주소에 포트를 열려고 해 런타임을 시작하지 않는다: HTTP/1.1 커넥터 (포트"
                + " 0, 주소 없음(모든 인터페이스)). desktop 프로파일은 루프백 주소(127.0.0.0/8, ::1)에만 포트를 연다."
                + " server.address 와 커넥터를 바꾸는 코드(TomcatConnectorCustomizer, 추가 커넥터)를 확인하라.");
    assertThat(guard.isRunning()).isFalse();
  }

  @Test
  void desktopRefusesAConnectorOnAnAddressThatIsNotLoopback() {
    TomcatBindAddressGuard guard = guard(profile("desktop"), connector(TEST_NET));

    assertThatThrownBy(guard::start)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("HTTP/1.1 커넥터 (포트 0, 주소 " + TEST_NET + ")");
  }

  @Test
  void desktopAcceptsLoopbackConnectors() {
    TomcatBindAddressGuard guard =
        guard(profile("desktop"), connector("127.0.0.1"), connector("::1"), connector("127.0.0.2"));

    assertThatCode(guard::start).doesNotThrowAnyException();
    assertThat(guard.isRunning()).isTrue();
    assertThat(guard.getPhase()).isEqualTo(Integer.MIN_VALUE);
    guard.stop();
    assertThat(guard.isRunning()).isFalse();
  }

  @Test
  void everyRefusedConnectorIsNamedInOneMessage() {
    Connector wide = connector(null);
    wide.setPort(18581);
    TomcatBindAddressGuard guard =
        guard(profile("desktop"), connector("127.0.0.1"), wide, connector(TEST_NET));

    assertThatThrownBy(guard::start)
        .hasMessageContaining(
            "HTTP/1.1 커넥터 (포트 18581, 주소 없음(모든 인터페이스)), HTTP/1.1 커넥터 (포트 0, 주소 " + TEST_NET + ")")
        .hasMessageNotContaining("127.0.0.1");
  }

  /** 활성 프로파일이 없으면 기본 프로파일(application.yml 의 desktop)을 본다. 첫 번째 방어선과 같은 판단이다. */
  @Test
  void theDefaultProfileDesktopIsChecked() {
    MockEnvironment environment = new MockEnvironment();
    environment.setDefaultProfiles("desktop");

    assertThatThrownBy(guard(environment, connector(null))::start)
        .isInstanceOf(IllegalStateException.class);
  }

  /** server 프로파일은 검사하지 않는다(모든 인터페이스가 설계다). 커넥터를 찾지도 않는다. */
  @Test
  void serverModeDoesNotLookAtTheConnectors() {
    AtomicInteger lookups = new AtomicInteger();
    TomcatBindAddressGuard guard =
        new TomcatBindAddressGuard(
            profile("server"),
            () -> {
              lookups.incrementAndGet();
              return List.of(connector(null), connector(TEST_NET));
            });

    assertThatCode(guard::start).doesNotThrowAnyException();
    assertThat(guard.isRunning()).isTrue();
    assertThat(lookups).hasValue(0);
  }

  // ---- 커넥터 찾기 ----

  @Test
  void aContextWithoutAWebServerHasNothingToCheck() {
    try (StaticApplicationContext context = new StaticApplicationContext()) {
      assertThat(TomcatBindAddressGuard.connectors(context)).isEmpty();
    }
    assertThat(TomcatBindAddressGuard.connectorsOf(null)).isEmpty();
  }

  @Test
  void aWebServerThatIsNotTomcatIsRefused() {
    WebServer other =
        new WebServer() {
          @Override
          public void start() {}

          @Override
          public void stop() {}

          @Override
          public int getPort() {
            return -1;
          }
        };

    assertThatThrownBy(() -> TomcatBindAddressGuard.connectorsOf(other))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Tomcat 이 아니라 바인딩 주소를 확인할 수 없어");
  }

  /**
   * Boot 4.1.2 의 TomcatWebServer 는 만들 때 커넥터를 서비스에서 떼어 둔다(포트는 start 에서 연다). 그래서 이 검사가 도는 때에는 서비스에
   * 커넥터가 없고, 검사는 떼어 둔 커넥터를 읽는다. 웹 서버는 시작하지 않는다(포트를 열지 않는다). 주소는 루프백이다.
   */
  @Test
  void theConnectorsThatBootDetachedBeforeThePortOpensAreFound() throws Exception {
    TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
    factory.setAddress(InetAddress.getByName("127.0.0.1"));
    TomcatWebServer webServer = (TomcatWebServer) factory.getWebServer();
    try {
      assertThat(webServer.getTomcat().getService().findConnectors())
          .as("Boot 가 커넥터를 떼어 두었다")
          .isEmpty();

      List<Connector> connectors = TomcatBindAddressGuard.connectorsOf(webServer);

      assertThat(connectors)
          .singleElement()
          .extracting(Connector::getProtocol)
          .as("Boot 의 기본 프로토콜")
          .isEqualTo("org.apache.coyote.http11.Http11NioProtocol");
      assertThat(connectors.get(0).getProperty("address"))
          .isEqualTo(InetAddress.getByName("127.0.0.1"));
      assertThatCode(() -> TomcatBindAddressGuard.verify(connectors)).doesNotThrowAnyException();
    } finally {
      webServer.destroy();
    }
  }

  /** TomcatConnectorCustomizer 가 바꾼 주소와 추가 커넥터도 떼어 둔 커넥터 안에 있다. 웹 서버는 시작하지 않는다. */
  @Test
  void aCustomizedMainConnectorAndAnAdditionalConnectorAreFound() throws Exception {
    TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
    factory.setAddress(InetAddress.getByName("127.0.0.1"));
    factory.addConnectorCustomizers(connector -> connector.setProperty("address", TEST_NET));
    Connector additional = connector("192.0.2.2");
    factory.addAdditionalConnectors(additional);
    TomcatWebServer webServer = (TomcatWebServer) factory.getWebServer();
    try {
      List<Connector> connectors = TomcatBindAddressGuard.connectorsOf(webServer);

      assertThat(connectors).hasSize(2).contains(additional);
      assertThatThrownBy(() -> TomcatBindAddressGuard.verify(connectors))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("주소 " + TEST_NET + ")")
          .hasMessageContaining("주소 192.0.2.2)");
    } finally {
      webServer.destroy();
    }
  }

  // ---- 떼어 둔 커넥터를 읽지 못할 때 (리뷰 B-R3, A-R6) ----

  /** 읽지 못한 경우의 메시지: 이 검사의 이름과 Boot 판에 맞게 고치라는 말. */
  private static final String UNREADABLE =
      "desktop 프로파일인데 Tomcat 커넥터를 읽지 못해 바인딩 주소를 확인할 수 없으므로 런타임을 시작하지 않는다 (";

  private static final String FIX_FOR_THE_BOOT_VERSION =
      "). Spring Boot 를 올렸다면 이 검사(TomcatBindAddressGuard)를 그 판에 맞게 고쳐라.";

  static Stream<Arguments> unreadableDetachedConnectors() {
    Connector stray = connector("127.0.0.1");
    return Stream.of(
        Arguments.of(
            "메서드가 없다",
            (TomcatBindAddressGuard.DetachedConnectorReader)
                webServer -> {
                  throw new NoSuchMethodException(TomcatBindAddressGuard.DETACHED_CONNECTORS);
                },
            "TomcatWebServer.getServiceConnectors() 를 부르지 못했다"),
        Arguments.of(
            "부른 메서드가 예외를 던졌다",
            (TomcatBindAddressGuard.DetachedConnectorReader)
                webServer -> {
                  throw new InvocationTargetException(new IllegalStateException("inner"));
                },
            "TomcatWebServer.getServiceConnectors() 를 부르지 못했다"),
        Arguments.of(
            "런타임 예외",
            (TomcatBindAddressGuard.DetachedConnectorReader)
                webServer -> {
                  throw new IllegalArgumentException("access");
                },
            "TomcatWebServer.getServiceConnectors() 를 부르지 못했다"),
        Arguments.of(
            "Map 이 아니다",
            (TomcatBindAddressGuard.DetachedConnectorReader) webServer -> List.of(stray),
            "TomcatWebServer.getServiceConnectors() 의 결과가 Map 이 아니다"),
        Arguments.of(
            "null 결과",
            (TomcatBindAddressGuard.DetachedConnectorReader) webServer -> null,
            "TomcatWebServer.getServiceConnectors() 의 결과가 Map 이 아니다"),
        Arguments.of(
            "Connector[] 가 아닌 값",
            (TomcatBindAddressGuard.DetachedConnectorReader)
                webServer -> Map.of("service", List.of(stray)),
            "떼어 둔 커넥터의 형식이 다르다"),
        Arguments.of(
            "빈 결과",
            (TomcatBindAddressGuard.DetachedConnectorReader) webServer -> Map.of(),
            "커넥터를 하나도 찾지 못했다"),
        Arguments.of(
            "빈 배열",
            (TomcatBindAddressGuard.DetachedConnectorReader)
                webServer -> Map.of("service", new Connector[0]),
            "커넥터를 하나도 찾지 못했다"),
        Arguments.of(
            "null 커넥터",
            (TomcatBindAddressGuard.DetachedConnectorReader)
                webServer -> Map.of("service", new Connector[] {stray, null}),
            "떼어 둔 커넥터 가운데 null 이 있다"));
  }

  /**
   * 커넥터를 읽는 길이 Boot 판에 따라 달라지면(리플렉션 실패, 다른 형식, 빈 결과, null 커넥터) 빈 목록을 돌려주지 않고 이 검사의 이름으로 기동을 멈춘다
   * (fail closed). 웹 서버는 시작하지 않은 실제 TomcatWebServer 이고 서비스에는 커넥터가 없다(Boot 가 떼어 두었다).
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("unreadableDetachedConnectors")
  void aConnectorListThatCannotBeReadIsRefusedNamingTheGuard(
      String name, TomcatBindAddressGuard.DetachedConnectorReader reader, String detail)
      throws Exception {
    TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
    factory.setAddress(InetAddress.getByName("127.0.0.1"));
    TomcatWebServer webServer = (TomcatWebServer) factory.getWebServer();
    try {
      Throwable failure =
          catchThrowable(() -> TomcatBindAddressGuard.tomcatConnectors(webServer, reader));

      assertThat(failure)
          .as(name)
          .isInstanceOf(IllegalStateException.class)
          .hasMessage(UNREADABLE + detail + FIX_FOR_THE_BOOT_VERSION);
    } finally {
      webServer.destroy();
    }
  }

  /** 부른 메서드가 던진 예외는 InvocationTargetException 을 벗겨 원인으로 둔다. 다른 실패는 그 자체가 원인이다. */
  @Test
  void theCauseOfAFailedReadIsKept() throws Exception {
    TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
    factory.setAddress(InetAddress.getByName("127.0.0.1"));
    TomcatWebServer webServer = (TomcatWebServer) factory.getWebServer();
    IllegalStateException inner = new IllegalStateException("inner");
    NoSuchMethodException missing = new NoSuchMethodException("missing");
    try {
      assertThat(
              catchThrowable(
                  () ->
                      TomcatBindAddressGuard.tomcatConnectors(
                          webServer,
                          server -> {
                            throw new InvocationTargetException(inner);
                          })))
          .cause()
          .isSameAs(inner);
      assertThat(
              catchThrowable(
                  () ->
                      TomcatBindAddressGuard.tomcatConnectors(
                          webServer,
                          server -> {
                            throw missing;
                          })))
          .cause()
          .isSameAs(missing);
    } finally {
      webServer.destroy();
    }
  }

  // ---- 실제 기동 ----

  /** 컴포넌트 스캔이 검사를 등록하고, 127.0.0.1 의 desktop 기동은 그대로 뜬다. */
  @Test
  void aRealDesktopStartOnLoopbackRunsTheGuardFromTheComponentScan() {
    try (ConfigurableApplicationContext context = application(null).run(args())) {
      assertThat(context.getBeanNamesForType(BindAddressGuardConfiguration.class)).hasSize(1);
      assertThat(context.getBean(TomcatBindAddressGuard.class).isRunning()).isTrue();
      assertThat(TomcatBindAddressGuard.connectors(context))
          .singleElement()
          .satisfies(
              connector ->
                  assertThat(connector.getProperty("address"))
                      .isEqualTo(InetAddress.getLoopbackAddress()));
    }
  }

  /**
   * 첫 번째 방어선(server.address=127.0.0.1)을 지난 뒤 TomcatConnectorCustomizer 가 커넥터 주소를 192.0.2.1 로 바꾸면, 이
   * 검사가 포트를 열기 전에 기동을 멈춘다. 웹 서버는 시작하지 않는다. lazy 초기화(spring.main.lazy-initialization)에서도 같다(리뷰 A-R3,
   * BindAddressGuardConfiguration 의 {@code @Lazy(false)}, AdminSecurityStartupTest 와 같은 방식).
   */
  @ParameterizedTest(name = "lazy={0}")
  @ValueSource(booleans = {false, true})
  void aRealDesktopStartWhoseConnectorWasMovedOffLoopbackStopsBeforeThePortOpens(boolean lazy) {
    AtomicBoolean webServerStarted = new AtomicBoolean();
    TomcatConnectorCustomizer moveOffLoopback =
        connector -> connector.setProperty("address", TEST_NET);
    SpringApplicationBuilder application =
        application(moveOffLoopback)
            .lazyInitialization(lazy)
            .listeners(
                (ApplicationListener<ApplicationEvent>)
                    event -> {
                      if (event instanceof WebServerInitializedEvent) {
                        webServerStarted.set(true);
                      }
                    });

    Throwable failure =
        catchThrowable(
            () -> {
              try (ConfigurableApplicationContext context = application.run(args())) {
                assertThat(context.isActive()).isTrue();
              }
            });

    assertThat(failure).isNotNull();
    assertThat(failure)
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("desktop 프로파일인데 Tomcat 커넥터가 루프백이 아닌 주소에 포트를 열려고 해")
        .hasMessageContaining("주소 " + TEST_NET + ")");
    assertThat(webServerStarted).as("포트를 열기 전에 멈춘다").isFalse();
  }

  private static SpringApplicationBuilder application(
      @Nullable TomcatConnectorCustomizer customizer) {
    SpringApplicationBuilder builder =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(
                TestAdminToken.PROPERTY, TestMasterKey.PROPERTY, WithoutMetadataDatabase.PROPERTY)
            .initializers(TestComponentScanExclusion::register);
    if (customizer != null) {
      builder.initializers(
          context ->
              context.getBeanFactory().registerSingleton("qhTestConnectorAddress", customizer));
    }
    return builder;
  }

  private static String[] args() {
    return new String[] {"--server.address=127.0.0.1", "--server.port=0"};
  }

  private static MockEnvironment profile(String profile) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profile);
    return environment;
  }

  private static TomcatBindAddressGuard guard(
      MockEnvironment environment, Connector... connectors) {
    List<Connector> list = List.of(connectors);
    return new TomcatBindAddressGuard(environment, () -> list);
  }

  /** 시작하지 않은 HTTP/1.1 커넥터 (소켓을 열지 않는다). 주소가 null 이면 주소를 두지 않는다. */
  private static Connector connector(@Nullable String address) {
    Connector connector = new Connector("HTTP/1.1");
    connector.setPort(0);
    if (address != null) {
      assertThat(connector.setProperty("address", address)).isTrue();
    }
    return connector;
  }
}
