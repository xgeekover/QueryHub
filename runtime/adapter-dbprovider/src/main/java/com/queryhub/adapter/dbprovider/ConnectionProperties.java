package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * 드라이버에 줄 속성 (user, password 제외): 이름과 값의 허용 목록을 통과한 옵션 (Provider 가 스스로 해석하는 옵션은 빼고), 그 위에 고정 속성. 그
 * 전에 Provider 의 필드 규칙을 부른다 (P1-10). 접속 테스트와 풀 연결이 같은 속성으로 로그인한다 (P1-12a, BACKLOG P107-5): 풀 연결의 읽기
 * 제한은 로그인 뒤에 {@link DriverConnectDataSource} 가 {@code Connection.setNetworkTimeout} 으로 늘린다.
 *
 * <p>Provider 의 모양 검사 (P1-12a, BACKLOG P108A-R6): {@link #checkProvider} 는 {@link
 * JdbcDatabaseProvider} 와 {@link HikariConnectionPools} 의 생성자가 부른다. 같은 규칙을 {@link #build} 도 부를 때마다
 * 다시 본다 (생성자의 검사는 대표 설정으로만 고정 속성을 볼 수 있어서).
 */
final class ConnectionProperties {

  static final String USER = "user";
  static final String PASSWORD = "password";

  /** 생성자 검사의 대표 설정에 쓰는 값. 접속하지 않으므로 어디에도 닿지 않는다. */
  private static final String PROBE_HOST = "localhost";

  private static final String PROBE_NAME = "probe";

  private ConnectionProperties() {}

  /**
   * @throws InvalidConnectionSettingsException Provider 의 필드 규칙({@link
   *     JdbcProviderSpi#checkFields})이 필드를 거부하면 (옵션보다 먼저 검사한다. 필드 이름과 고정 메시지만 있고 {@code
   *     rejectedOption()} 은 null), 또는 허용 목록에 없는 옵션, 값이 그 옵션의 허용 값이 아닌(대소문자 구분) 옵션, 고정 속성, user,
   *     password 와 이름이 겹치는(대소문자 무시) 옵션이 있으면. 옵션은 이름 순으로 첫 옵션의 이름만 밝히고 값은 밝히지 않는다
   * @throws IllegalStateException Provider 가 잘못 만들어졌으면: 고정 속성에 user 나 password 가 있거나, 허용 옵션에 값 집합이
   *     없거나 비어 있거나, 스스로 해석하는 옵션이 허용 옵션에 없으면 (옵션을 주지 않은 설정에서도)
   */
  static Properties build(JdbcProviderSpi spi, ConnectionSettings settings) {
    Map<String, String> fixed = Objects.requireNonNull(spi.fixedProperties(settings), "fixed");
    Map<String, Set<String>> allowed =
        Objects.requireNonNull(spi.allowedOptions(), "allowedOptions");
    String withoutValues = optionWithoutValues(allowed);
    if (withoutValues != null) {
      throw new IllegalStateException(
          "허용 옵션 " + withoutValues + " 에 허용 값이 없다 (" + spi.type() + ").");
    }
    Set<String> interpreted =
        Objects.requireNonNull(spi.interpretedOptions(), "interpretedOptions");
    String notAllowed = interpretedNotAllowed(interpreted, allowed);
    if (notAllowed != null) {
      throw new IllegalStateException(
          "스스로 해석하는 옵션 " + notAllowed + " 이 허용 옵션에 없다 (" + spi.type() + ").");
    }
    if (hasCredentialName(fixed)) {
      throw new IllegalStateException("고정 속성에 user, password 를 넣을 수 없다 (" + spi.type() + ").");
    }
    Set<String> reserved = new HashSet<>();
    reserved.add(USER);
    reserved.add(PASSWORD);
    for (String name : fixed.keySet()) {
      reserved.add(name.toLowerCase(Locale.ROOT));
    }
    // Provider 의 필드 규칙이 옵션보다 먼저다 (P1-10 F4b). 거부는 고정 필드 이름과 메시지만 담는다.
    spi.checkFields(settings);
    // settings.options() 는 이름 순이다. 값은 정확히 같아야 한다 (대소문자 구분).
    for (Map.Entry<String, String> option : settings.options().entrySet()) {
      String name = option.getKey();
      Set<String> values = allowed.get(name);
      if (values == null
          || reserved.contains(name.toLowerCase(Locale.ROOT))
          || !values.contains(option.getValue())) {
        throw InvalidConnectionSettingsException.optionNotAllowed(name);
      }
    }
    Properties properties = new Properties();
    // Provider 가 스스로 해석하는 옵션은 검사만 하고 드라이버에 넘기지 않는다 (P1-10 F4a).
    settings
        .options()
        .forEach(
            (name, value) -> {
              if (!interpreted.contains(name)) {
                properties.setProperty(name, value);
              }
            });
    // 고정 속성이 이긴다 (겹치는 옵션은 위에서 이미 거부했다).
    fixed.forEach(properties::setProperty);
    return properties;
  }

  /**
   * Provider 의 모양 검사 (P1-12a, BACKLOG P108A-R6). 생성자가 부른다: 잘못 만든 Provider 는 첫 사용자 요청이 아니라 앱이 뜰 때
   * 멈춘다.
   *
   * <ul>
   *   <li>허용 옵션 목록이 있고, 모든 허용 옵션이 비어 있지 않은 값 집합을 가진다.
   *   <li>스스로 해석하는 옵션이 있고(빈 집합 가능), 모두 허용 옵션에 있다.
   *   <li>고정 속성에 user, password (대소문자 무시)가 없다. 고정 속성은 설정에 따라 달라질 수 있으므로 대표 설정들로 본다: 옵션이 없는 설정, 그리고
   *       허용 옵션 하나에 그 허용 값 하나를 준 설정 모두 (접속 설정의 옵션 형식 규칙을 통과하지 못하는 조합은 사용자도 줄 수 없으므로 건너뛴다). 실제 설정은
   *       {@link #build} 가 부를 때마다 다시 본다.
   * </ul>
   *
   * @throws IllegalStateException 규칙에 맞지 않으면. 메시지에는 DB 종류만 있다 (옵션 이름, 값, 속성 이름이 없다)
   */
  static void checkProvider(JdbcProviderSpi spi) {
    DatabaseType type = Objects.requireNonNull(spi.type(), "spi.type()");
    Map<String, Set<String>> allowed = spi.allowedOptions();
    if (allowed == null) {
      throw providerBug("Provider 가 허용 옵션 목록을 정하지 않았다", type);
    }
    if (optionWithoutValues(allowed) != null) {
      throw providerBug("Provider 의 허용 옵션 가운데 허용 값이 없는 것이 있다", type);
    }
    Set<String> interpreted = spi.interpretedOptions();
    if (interpreted == null) {
      throw providerBug("Provider 가 스스로 해석하는 옵션을 정하지 않았다", type);
    }
    if (interpretedNotAllowed(interpreted, allowed) != null) {
      throw providerBug("Provider 가 스스로 해석하는 옵션 가운데 허용 옵션에 없는 것이 있다", type);
    }
    for (ConnectionSettings probe : probes(type, allowed)) {
      Map<String, String> fixed;
      try {
        fixed = spi.fixedProperties(probe);
      } catch (RuntimeException failure) {
        throw new IllegalStateException("Provider 가 고정 속성을 만들지 못했다 (" + type + ").", failure);
      }
      if (fixed == null) {
        throw providerBug("Provider 가 고정 속성을 주지 않았다", type);
      }
      if (hasCredentialName(fixed)) {
        throw providerBug("Provider 의 고정 속성에 사용자 이름이나 비밀번호 속성이 있다", type);
      }
    }
  }

  private static IllegalStateException providerBug(String what, DatabaseType type) {
    return new IllegalStateException(what + " (" + type + ").");
  }

  /** 대표 설정: 옵션 없음, 그리고 허용 옵션 하나에 허용 값 하나씩. */
  private static List<ConnectionSettings> probes(
      DatabaseType type, Map<String, Set<String>> allowed) {
    List<ConnectionSettings> probes = new ArrayList<>();
    probes.add(probe(type, Map.of()));
    allowed.forEach(
        (name, values) -> {
          for (String value : values) {
            try {
              probes.add(probe(type, Map.of(name, value)));
            } catch (InvalidConnectionSettingsException | NullPointerException unusable) {
              // 접속 설정이 받지 않는 옵션 이름이나 값: 사용자도 줄 수 없으므로 볼 필요가 없다.
            }
          }
        });
    return probes;
  }

  private static ConnectionSettings probe(DatabaseType type, Map<String, String> options) {
    return new ConnectionSettings(
        type,
        PROBE_HOST,
        1,
        PROBE_NAME,
        PROBE_NAME,
        ConnectionSettings.MIN_CONNECT_TIMEOUT,
        1,
        options);
  }

  /** 값 집합이 없거나 빈 첫 허용 옵션의 이름. 없으면 null. */
  private static String optionWithoutValues(Map<String, Set<String>> allowed) {
    for (Map.Entry<String, Set<String>> option : allowed.entrySet()) {
      if (option.getValue() == null || option.getValue().isEmpty()) {
        return option.getKey();
      }
    }
    return null;
  }

  /** 허용 옵션에 없는 첫 스스로 해석하는 옵션의 이름. 없으면 null. */
  private static String interpretedNotAllowed(
      Set<String> interpreted, Map<String, Set<String>> allowed) {
    for (String name : interpreted) {
      if (!allowed.containsKey(name)) {
        return name;
      }
    }
    return null;
  }

  /** 이름이 user 나 password (대소문자 무시)인 속성이 있다. */
  private static boolean hasCredentialName(Map<String, String> properties) {
    for (String name : properties.keySet()) {
      String lower = name.toLowerCase(Locale.ROOT);
      if (lower.equals(USER) || lower.equals(PASSWORD)) {
        return true;
      }
    }
    return false;
  }
}
