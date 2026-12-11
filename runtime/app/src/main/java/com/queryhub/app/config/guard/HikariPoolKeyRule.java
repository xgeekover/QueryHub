package com.queryhub.app.config.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName.Form;

/**
 * P0B-H1 (사람의 결정 E3 「허용 목록 (권장)」, 2026-12-11): {@code spring.datasource.hikari.*} 는 허용 목록의 풀 조정 설정만
 * 받는다. 다른 키는 어느 소스에서든 이름으로 거부한다: catalog, schema(sqlite-jdbc 3.53.4.0 에서 아무 일도 하지 않는다),
 * connection-init-sql, connection-test-query, jdbc-url, username, password, driver-class-name,
 * read-only, auto-commit, transaction-isolation, 클래스 이름 설정들, 앞으로 HikariCP 에 더해질 키.
 *
 * <p>키를 찾는 방법:
 *
 * <ul>
 *   <li>셀 수 있는 소스(명령행 인자, -D, OS 환경변수, 펼친 JSON, 설정 파일, 코드의 소스)는 Boot 가 그 소스에서 만드는 모든 설정 이름을 훑어
 *       {@code spring.datasource.hikari} 아래 이름을 모두 본다. 환경변수와 JSON 도 Boot 가 바꾼 이름으로 보인다. 첫 단계 키는
 *       Boot 의 비교 형식({@link Form#UNIFORM}: 소문자, 대시 없음)으로 허용 목록과 견준다. 그래서 {@code poolName}, {@code
 *       pool_name}, SPRING_DATASOURCE_HIKARI_POOLNAME 은 pool-name 이다. 대시 자리에 밑줄을 쓴 환경변수
 *       (SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE)는 Boot 가 이름을 {@code
 *       spring.datasource.hikari.maximum.pool.size} 로 읽으므로 첫 단계 키가 {@code maximum} 이 되어 거부된다(어느 키인지
 *       가를 수 없을 때는 거부한다).
 *   <li>셀 수 없는 소스(random, JNDI 처럼 키 목록을 내지 않는 소스)는 알려진 HikariCP 7.0.2 설정 가운데 허용 목록 밖의 이름({@link
 *       #KNOWN_REFUSED})만 하나씩 찾는다. 이런 소스의 모르는 키는 찾을 수 없다 (ADR-034).
 *   <li>서블릿 컨텍스트 매개변수는 기동 설정 검사가 돌 때 빈 자리표시라서 여기서는 보이지 않는다. 그래서 그 매개변수를 넘기는 {@code
 *       server.servlet.context-parameters.<키>} 의 키를 설정 이름으로 읽어 같은 규칙을
 *       적용하고(GuardedSource.contextParameters), 풀을 쓰기 전에 MetadataPoolCheck 가 실제 매개변수 소스까지 다시
 *       본다(StartupConfigurationGuard.checkPoolSettings).
 * </ul>
 *
 * <p>data-source-properties 아래 키는 여기서 보지 않는다. 런타임이 정하는 SQLite 설정은 기존 검사
 * (MetadataDatabaseStartupCheck.rejectManagedDataSourceProperties)가 거부한다.
 */
final class HikariPoolKeyRule implements GuardRule {

  static final ConfigurationPropertyName PREFIX =
      ConfigurationPropertyName.of("spring.datasource.hikari");

  /** 값 하나를 받는 허용 설정 (대시 표기). 메시지에 이 순서로 나온다. */
  static final List<String> ALLOWED_VALUES =
      List.of(
          "pool-name",
          "maximum-pool-size",
          "minimum-idle",
          "connection-timeout",
          "validation-timeout",
          "idle-timeout",
          "max-lifetime",
          "keepalive-time",
          "leak-detection-threshold",
          "initialization-fail-timeout");

  /** 아래에 키를 두는 허용 설정 (대시 표기). 그 아래 키는 기존 검사가 본다. */
  static final String DATA_SOURCE_PROPERTIES = "data-source-properties";

  /**
   * 셀 수 없는 소스에서 하나씩 찾는 이름: HikariCP 7.0.2 의 HikariConfig 와 HikariDataSource 의 setter 가운데 허용 목록 밖의 것
   * (대시 표기, javap 로 확인).
   */
  static final List<String> KNOWN_REFUSED =
      List.of(
          "allow-pool-suspension",
          "auto-commit",
          "catalog",
          "connection-init-sql",
          "connection-test-query",
          "credentials",
          "credentials-provider",
          "credentials-provider-class-name",
          "data-source",
          "data-source-class-name",
          "data-source-j-n-d-i",
          "driver-class-name",
          "exception-override",
          "exception-override-class-name",
          "health-check-properties",
          "health-check-registry",
          "isolate-internal-queries",
          "jdbc-url",
          "log-writer",
          "login-timeout",
          "metric-registry",
          "metrics-tracker-factory",
          "password",
          "read-only",
          "register-mbeans",
          "scheduled-executor",
          "schema",
          "thread-factory",
          "transaction-isolation",
          "username");

  private static final Set<String> ALLOWED_VALUES_UNIFORM =
      ALLOWED_VALUES.stream()
          .map(HikariPoolKeyRule::uniform)
          .collect(Collectors.toUnmodifiableSet());

  private static final String DATA_SOURCE_PROPERTIES_UNIFORM = uniform(DATA_SOURCE_PROPERTIES);

  private static final int KEY_INDEX = PREFIX.getNumberOfElements();

  @Override
  public List<Finding> findings(List<GuardedSource> sources) {
    List<Finding> findings = new ArrayList<>();
    for (GuardedSource source : sources) {
      source
          .iterable()
          .ifPresentOrElse(
              iterable ->
                  iterable.stream()
                      .filter(name -> PREFIX.equals(name) || PREFIX.isAncestorOf(name))
                      .filter(name -> !allowed(name))
                      .sorted()
                      .forEach(name -> findings.add(source.finding(name))),
              () -> {
                for (String key : KNOWN_REFUSED) {
                  ConfigurationPropertyName name = PREFIX.append(key);
                  if (source.get(name) != null) {
                    findings.add(source.finding(name));
                  }
                }
              });
    }
    return findings;
  }

  @Override
  public String refusal(String offending) {
    return offending
        + " 는 허용하지 않는 Metadata 풀 설정이다 (spring.datasource.hikari 아래에서 받는 설정: "
        + String.join(", ", ALLOWED_VALUES)
        + ", "
        + DATA_SOURCE_PROPERTIES
        + ".<이름>). 이 설정을 지워라. 환경변수는 SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE 처럼 대시를 빼고 쓴다.";
  }

  /**
   * 허용 목록의 설정인지. 값 하나를 받는 설정은 바로 그 이름만, data-source-properties 는 그 이름과 그 아래 이름을 받는다. {@code
   * spring.datasource.hikari} 자체에 놓인 값은 받지 않는다.
   */
  static boolean allowed(ConfigurationPropertyName name) {
    int elements = name.getNumberOfElements();
    if (elements <= KEY_INDEX) {
      return false;
    }
    String key = name.getElement(KEY_INDEX, Form.UNIFORM);
    if (ALLOWED_VALUES_UNIFORM.contains(key)) {
      return elements == KEY_INDEX + 1;
    }
    return DATA_SOURCE_PROPERTIES_UNIFORM.equals(key);
  }

  private static String uniform(String dashed) {
    return ConfigurationPropertyName.of(dashed).getElement(0, Form.UNIFORM);
  }
}
