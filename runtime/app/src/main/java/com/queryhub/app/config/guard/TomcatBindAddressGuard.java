package com.queryhub.app.config.guard;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.catalina.Service;
import org.apache.catalina.connector.Connector;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.env.Environment;

/**
 * P103-1 의 두 번째 방어선 (사람의 결정 E4 「데스크톱만 (권장)」, 2026-12-11): desktop 프로파일이면 내장 Tomcat 의 모든 커넥터가 루프백
 * 주소에 묶이는지 포트를 열기 전에 확인한다. 첫 번째 방어선은 기동 설정 검사의 server.address 규칙({@link DesktopBindAddressRule})이고,
 * 이 검사는 그 밖의 길(TomcatConnectorCustomizer, 추가 커넥터 등)로 바뀐 주소를 잡는다. 주소가 없는 커넥터(모든 인터페이스)와 루프백이 아닌 주소의
 * 커넥터를 거부한다. desktop 인지는 첫 번째 방어선과 같은 판단({@link DesktopBindAddressRule#desktopInEffect})으로 본다.
 * server 프로파일은 검사하지 않는다.
 *
 * <p>실행 시점은 TomcatRemoteAddressGuard 와 같다: 웹 서버는 refresh 의 onRefresh 단계에서 만들어지고 포트는 phase {@code
 * Integer.MAX_VALUE - 2048} 의 WebServerStartStopLifecycle 이 연다. 이 검사는 가장 낮은 phase 의 {@link
 * SmartLifecycle} 이라 그보다 먼저 돈다. 예외를 던지면 refresh 가 실패하고 컨텍스트가 닫히므로 커넥터는 시작되지 않는다.
 *
 * <p>커넥터 찾기: Boot 4.1.2 의 TomcatWebServer 는 웹 서버를 만들 때 커넥터를 서비스에서 떼어 두었다가(포트가 미리 열리지 않게) start 에서
 * 다시 붙이고, 붙일 때 포트를 연다. 그래서 이 검사 시점에는 서비스에 커넥터가 없다. 떼어 둔 커넥터는 TomcatWebServer 의 패키지 전용 메서드 {@value
 * #DETACHED_CONNECTORS} 로만 볼 수 있어 리플렉션으로 읽고, 서비스에 붙어 있는 커넥터도 함께 본다. 읽지 못하거나(Boot 가 바뀌었을 때) 커넥터가 하나도
 * 없으면 검사할 수 없으므로 거부한다(fail closed). Tomcat 이 아닌 웹 서버도 거부한다.
 *
 * <p>spring.autoconfigure.exclude 로 뺄 수 없도록 자동 구성이 아니라 컴포넌트 스캔되는 {@link
 * BindAddressGuardConfiguration} 이 등록한다.
 */
public final class TomcatBindAddressGuard implements SmartLifecycle {

  /** TomcatWebServer 가 떼어 둔 커넥터를 돌려주는 패키지 전용 메서드 (Boot 4.1.2, javap 로 확인). */
  static final String DETACHED_CONNECTORS = "getServiceConnectors";

  private final Environment environment;
  private final Supplier<List<Connector>> connectors;
  private volatile boolean running;

  /**
   * @param environment 프로파일을 보는 환경
   * @param connectors 포트를 열 커넥터. desktop 프로파일일 때만 부른다.
   */
  TomcatBindAddressGuard(Environment environment, Supplier<List<Connector>> connectors) {
    this.environment = environment;
    this.connectors = connectors;
  }

  @Override
  public void start() {
    if (DesktopBindAddressRule.desktopInEffect(environment)) {
      verify(connectors.get());
    }
    running = true;
  }

  /**
   * 커넥터마다 주소가 루프백인지 본다.
   *
   * @throws IllegalStateException 주소가 없거나 루프백이 아닌 커넥터가 있을 때. 메시지는 프로토콜, 포트, 주소를 말한다.
   */
  static void verify(List<Connector> connectors) {
    List<String> refused = new ArrayList<>();
    for (Connector connector : connectors) {
      Object address = connector.getProperty("address");
      if (!(address instanceof InetAddress inet) || !inet.isLoopbackAddress()) {
        refused.add(describe(connector, address));
      }
    }
    if (!refused.isEmpty()) {
      throw new IllegalStateException(
          "desktop 프로파일인데 Tomcat 커넥터가 루프백이 아닌 주소에 포트를 열려고 해 런타임을 시작하지 않는다: "
              + String.join(", ", refused)
              + ". desktop 프로파일은 루프백 주소(127.0.0.0/8, ::1)에만 포트를 연다. server.address 와 커넥터를 바꾸는"
              + " 코드(TomcatConnectorCustomizer, 추가 커넥터)를 확인하라.");
    }
  }

  /**
   * 컨텍스트의 웹 서버가 포트를 열 커넥터. 웹 서버가 없으면(소켓을 열지 않는 컨텍스트) 빈 목록이다.
   *
   * @throws IllegalStateException Tomcat 이 아닌 웹 서버이거나 커넥터를 읽지 못할 때
   */
  static List<Connector> connectors(ApplicationContext context) {
    return connectorsOf(
        context instanceof WebServerApplicationContext webContext
            ? webContext.getWebServer()
            : null);
  }

  /**
   * 웹 서버가 포트를 열 커넥터. 웹 서버가 없으면 빈 목록이다.
   *
   * @throws IllegalStateException Tomcat 이 아닌 웹 서버이거나 커넥터를 읽지 못할 때
   */
  static List<Connector> connectorsOf(@Nullable WebServer webServer) {
    if (webServer == null) {
      return List.of();
    }
    if (!(webServer instanceof TomcatWebServer tomcatWebServer)) {
      throw new IllegalStateException(
          "desktop 프로파일인데 내장 웹 서버가 Tomcat 이 아니라 바인딩 주소를 확인할 수 없어 런타임을 시작하지 않는다: "
              + webServer.getClass().getName());
    }
    return tomcatConnectors(tomcatWebServer);
  }

  /**
   * Tomcat 웹 서버가 포트를 열 커넥터: 서비스에 붙어 있는 것과 TomcatWebServer 가 떼어 둔 것. 같은 커넥터는 한 번만 넣는다.
   *
   * @throws IllegalStateException 떼어 둔 커넥터를 읽지 못하거나 커넥터가 하나도 없을 때
   */
  static List<Connector> tomcatConnectors(TomcatWebServer webServer) {
    return tomcatConnectors(webServer, TomcatBindAddressGuard::readDetachedConnectors);
  }

  /**
   * {@link #tomcatConnectors(TomcatWebServer)} 의 본체. 떼어 둔 커넥터를 읽는 길을 받는다(단위 테스트가 실패하는 읽기를 넣는다).
   *
   * @throws IllegalStateException 읽기가 실패하거나, 결과가 Map 이 아니거나, 값이 Connector[] 가 아니거나 null 커넥터를 담았거나,
   *     커넥터가 하나도 없을 때. 메시지는 이 검사를 Boot 판에 맞게 고치라고 말한다.
   */
  static List<Connector> tomcatConnectors(
      TomcatWebServer webServer, DetachedConnectorReader reader) {
    Set<Connector> found = Collections.newSetFromMap(new IdentityHashMap<>());
    List<Connector> ordered = new ArrayList<>();
    for (Service service : webServer.getTomcat().getServer().findServices()) {
      for (Connector connector : service.findConnectors()) {
        if (found.add(connector)) {
          ordered.add(connector);
        }
      }
    }
    for (Object detached : detachedConnectors(webServer, reader).values()) {
      if (!(detached instanceof Connector[] array)) {
        throw unreadable("떼어 둔 커넥터의 형식이 다르다", null);
      }
      for (Connector connector : array) {
        if (connector == null) {
          throw unreadable("떼어 둔 커넥터 가운데 null 이 있다", null);
        }
        if (found.add(connector)) {
          ordered.add(connector);
        }
      }
    }
    if (ordered.isEmpty()) {
      throw unreadable("커넥터를 하나도 찾지 못했다", null);
    }
    return List.copyOf(ordered);
  }

  /** TomcatWebServer 가 떼어 둔 커넥터를 읽는 길. 결과는 Boot 4.1.2 에서 서비스마다 Connector[] 를 담은 Map 이다. */
  @FunctionalInterface
  interface DetachedConnectorReader {

    /**
     * @return 읽은 값 (형식은 부르는 쪽이 확인한다)
     * @throws ReflectiveOperationException 메서드를 찾거나 부르지 못할 때
     */
    @Nullable Object read(TomcatWebServer webServer) throws ReflectiveOperationException;
  }

  /** 패키지 전용 메서드 {@value #DETACHED_CONNECTORS} 를 리플렉션으로 부른다. */
  private static @Nullable Object readDetachedConnectors(TomcatWebServer webServer)
      throws ReflectiveOperationException {
    Method method = TomcatWebServer.class.getDeclaredMethod(DETACHED_CONNECTORS);
    method.setAccessible(true);
    return method.invoke(webServer);
  }

  private static Map<?, ?> detachedConnectors(
      TomcatWebServer webServer, DetachedConnectorReader reader) {
    Object value;
    try {
      value = reader.read(webServer);
    } catch (ReflectiveOperationException | RuntimeException failure) {
      Throwable cause =
          failure instanceof InvocationTargetException invocation && invocation.getCause() != null
              ? invocation.getCause()
              : failure;
      throw unreadable("TomcatWebServer." + DETACHED_CONNECTORS + "() 를 부르지 못했다", cause);
    }
    if (!(value instanceof Map<?, ?> map)) {
      throw unreadable("TomcatWebServer." + DETACHED_CONNECTORS + "() 의 결과가 Map 이 아니다", null);
    }
    return map;
  }

  private static IllegalStateException unreadable(String detail, @Nullable Throwable cause) {
    return new IllegalStateException(
        "desktop 프로파일인데 Tomcat 커넥터를 읽지 못해 바인딩 주소를 확인할 수 없으므로 런타임을 시작하지 않는다 ("
            + detail
            + "). Spring Boot 를 올렸다면 이 검사(TomcatBindAddressGuard)를 그 판에 맞게 고쳐라.",
        cause);
  }

  private static String describe(Connector connector, @Nullable Object address) {
    String shown;
    if (address == null) {
      shown = "주소 없음(모든 인터페이스)";
    } else if (address instanceof InetAddress inet) {
      shown = "주소 " + inet.getHostAddress();
    } else {
      shown = "주소를 알 수 없음(" + address.getClass().getName() + ")";
    }
    return connector.getProtocol() + " 커넥터 (포트 " + connector.getPort() + ", " + shown + ")";
  }

  @Override
  public void stop() {
    running = false;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  /** WebServerStartStopLifecycle(포트를 연다)보다 먼저 돈다. */
  @Override
  public int getPhase() {
    return Integer.MIN_VALUE;
  }
}
