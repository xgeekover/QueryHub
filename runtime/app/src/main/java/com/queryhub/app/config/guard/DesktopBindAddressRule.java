package com.queryhub.app.config.guard;

import com.queryhub.app.config.RuntimeModeResolver;
import com.queryhub.domain.runtime.RuntimeMode;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.BindResult;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

/**
 * P103-1 (사람의 결정 E4 「데스크톱만 (권장)」, 2026-12-11): desktop 프로파일이 켜져 있으면 server.address 가 루프백 주소여야 한다.
 *
 * <p>값은 Boot 의 바인더와 변환({@link InetAddress}, Boot 의 InetAddressFormatter)으로 읽고 {@link
 * InetAddress#isLoopbackAddress()} 로 판단한다. 받는 값: 127.0.0.0/8, ::1, ::ffff:127.x (Java 가
 * Inet4Address 로 바꾼다), 루프백으로 풀리는 이름(localhost). 거부하는 값: 설정이 없거나 빈 값(Boot 가 null 로 묶고 Tomcat 은 모든
 * 인터페이스에 연다), 0.0.0.0, ::, 그 밖의 모든 주소, 주소로 풀리지 않는 이름. 이름 풀이는 Boot 의 변환이 하는 것뿐이다(웹 서버를 만들 때 Boot 가
 * 같은 변환을 한 번 더 한다).
 *
 * <p>desktop 이 켜져 있는지는 활성 프로파일(없으면 기본 프로파일)에 desktop 이 들어 있는지로 본다. 이 프로파일 목록은 실행 모드 판단과 같은
 * RuntimeModeResolver.profilesInEffect 가 정한다. 실행 모드 판단(RuntimeModeResolver.resolve)은 부르지 않으므로
 * desktop 이 없는 잘못된 프로파일 조합(server 와 다른 프로파일, 모드 프로파일 없음)의 실패 단계와 메시지는 전과 같다. desktop 과 server 를 함께
 * 켜면 이 규칙이 먼저 본다: 뒤에 적은 server 파일의 0.0.0.0 이 이기면 여기서 거부하고, 루프백이 이기면 전처럼 실행 모드 판단이 거부한다. server
 * 프로파일만 켜면 이 규칙은 아무것도 보지 않는다(모든 인터페이스, application-server.yml).
 *
 * <p>메시지는 server.address 의 값(비밀이 아니다), 출처, 프로파일을 말한다. 두 번째 방어선은 {@link TomcatBindAddressGuard} 다.
 */
final class DesktopBindAddressRule {

  static final ConfigurationPropertyName SERVER_ADDRESS =
      ConfigurationPropertyName.of("server.address");

  private static final String DESKTOP = RuntimeMode.DESKTOP.id();

  private DesktopBindAddressRule() {}

  /**
   * desktop 프로파일이 켜져 있는지: 활성 프로파일, 활성 프로파일이 없으면 기본 프로파일에 desktop 이 있는지. 두 방어선이 같은 판단을 쓰고, 프로파일 목록은
   * 실행 모드 판단과 같은 {@link RuntimeModeResolver#profilesInEffect} 다.
   */
  static boolean desktopInEffect(Environment environment) {
    return RuntimeModeResolver.profilesInEffect(environment).contains(DESKTOP);
  }

  /**
   * desktop 프로파일에서 server.address 가 루프백이 아니면 거부 문장을 돌려준다.
   *
   * @param sources 출처를 말하려고 보는 소스 (Boot 가 보는 순서). 값은 바인더가 같은 순서로 찾는다.
   */
  static Optional<String> refusal(
      ConfigurableEnvironment environment, List<GuardedSource> sources) {
    if (!desktopInEffect(environment)) {
      return Optional.empty();
    }
    GuardedSource origin = origin(sources);
    if (origin == null) {
      return Optional.of(sentence(" (설정 없음)", "설정이 없으면 모든 인터페이스에 연다"));
    }
    String written = written(origin);
    String where = origin.describe(SERVER_ADDRESS);
    BindResult<InetAddress> bound;
    try {
      bound = Binder.get(environment).bind(SERVER_ADDRESS, Bindable.of(InetAddress.class));
    } catch (BindException unresolvable) {
      return Optional.of(sentence("=" + written + " (" + where + ")", "주소로 풀리지 않는 이름이다"));
    }
    if (!bound.isBound()) {
      // Boot 의 변환은 빈 글(공백만 있는 글 포함)을 null 로 묶는다. Tomcat 은 주소가 없으면 모든 인터페이스에 연다.
      return Optional.of(sentence("=" + written + " (" + where + ")", "값이 비어 있으면 모든 인터페이스에 연다"));
    }
    InetAddress address = bound.get();
    if (address.isLoopbackAddress()) {
      return Optional.empty();
    }
    String resolved =
        address.getHostAddress().equals(written) ? "" : ", 주소 " + address.getHostAddress();
    return Optional.of(sentence("=" + written + " (" + where + resolved + ")", "루프백 주소가 아니다"));
  }

  private static String sentence(String shown, String reason) {
    return SERVER_ADDRESS
        + shown
        + " 는 "
        + DESKTOP
        + " 프로파일에서 받지 않는 바인딩 주소다 ("
        + reason
        + "). "
        + DESKTOP
        + " 프로파일은 이 컴퓨터 안에서만 받도록 루프백 주소(127.0.0.0/8, ::1, localhost)에만 포트를 연다. 이 설정을 지우거나"
        + " 127.0.0.1 로 두라 (모든 인터페이스에 여는 것은 server 프로파일뿐이다).";
  }

  /** server.address 를 담은 첫 소스. 바인더도 이 소스의 값을 쓴다. 없으면 null. */
  private static @Nullable GuardedSource origin(List<GuardedSource> sources) {
    for (GuardedSource source : sources) {
      if (source.get(SERVER_ADDRESS) != null) {
        return source;
      }
    }
    return null;
  }

  /** 소스에 적힌 그대로의 값 (자리표시는 풀지 않는다). */
  private static String written(GuardedSource source) {
    ConfigurationProperty property = source.get(SERVER_ADDRESS);
    return property == null ? "" : String.valueOf(property.getValue());
  }
}
