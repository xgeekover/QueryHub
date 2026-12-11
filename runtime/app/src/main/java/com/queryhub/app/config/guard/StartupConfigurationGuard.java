package com.queryhub.app.config.guard;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 기동 설정 검사 (P1-12e, ADR-034). 설정을 모두 읽은 뒤, 애플리케이션 컨텍스트를 만들기 전에 받지 않는 설정이 있으면 기동을 멈춘다.
 *
 * <p>META-INF/spring.factories 에 {@code org.springframework.boot.EnvironmentPostProcessor} 로 등록한다.
 * 자동 구성이 아니므로 spring.autoconfigure.exclude 로 뺄 수 없다. 순서는 {@link #ORDER}(가장 늦음)라서 Boot 의
 * ConfigDataEnvironmentPostProcessor({@value ConfigDataEnvironmentPostProcessor#ORDER}: 설정 파일, 프로파일
 * 파일, spring.config.import)와
 * SpringApplicationJsonEnvironmentPostProcessor(SPRING_APPLICATION_JSON)가 넣은 소스를 모두 본다. 컨텍스트가 없을 때
 * 돌므로 Metadata 저장소를 열거나 잠그기 전, 풀을 만들기 전, 웹 서버가 포트를 열기 전이다.
 *
 * <p>규칙:
 *
 * <ul>
 *   <li>{@link AutoConfigurationExcludeRule} (P0B-R14, E1): 운영 소스의 비어 있지 않은
 *       spring.autoconfigure.exclude.
 *   <li>{@link IgnoredConnectionKeyRule} (P0B-R15, E2): spring.datasource.url·username·password,
 *       spring.flyway.url·user·password.
 *   <li>{@link HikariPoolKeyRule} (P0B-H1, E3): spring.datasource.hikari.* 의 허용 목록.
 *   <li>{@link DesktopBindAddressRule} (P103-1, E4): desktop 프로파일의 server.address 는 루프백 주소여야 한다.
 * </ul>
 *
 * <p>앞의 세 규칙은 두 프로파일 모두에 적용하고 설정 이름과 출처만 모으므로 {@link GuardRule} 로 둔다. 바인딩 주소 규칙은 프로파일을 보고, 값을 Boot
 * 의 변환으로 바꾸어 판단하며, 이유(없음, 빈 값, 풀리지 않는 이름, 루프백 아님)와 값을 말하므로 GuardRule 에 넣지 않고 {@link
 * #refusal(ConfigurableEnvironment)} 에서 환경을 넘겨 마지막에 부른다.
 *
 * <p>앞의 세 규칙은 각 소스가 {@code server.servlet.context-parameters} 로 넘기는 서블릿 컨텍스트 매개변수의 키에도 적용한다. 그 키는 이
 * 검사 뒤에 환경에 들어와 Metadata 풀에 묶이기 때문이다 ({@link GuardedSource#contextParameters()}). 다른 매개변수는 보지 않는다.
 *
 * <p>어긴 설정이 있으면 IllegalStateException 하나로 모두 말한다. 메시지는 설정 이름(Boot 가 쓰는 이름), 출처, 고치는 방법을 담고 값은 담지
 * 않는다(server.address 의 값만 예외다, 비밀이 아니다). 기존의 빈 단계 검사는 뒤의 방어선으로 남는다(ADR-034 결정 4): R15·H1 은
 * MetadataPoolCheck 가 풀을 쓰기 전에 지금의 환경에 다시 적용하는 {@link #checkPoolSettings} 가 두 번째 방어선이고, 두 접속 정보 빈과
 * 풀 연결 검사(MetadataPoolCheck 의 PRAGMA·파일 검사, MetadataDatabaseStartupCheck)가 세 번째 방어선이다. 바인딩 주소의 두 번째
 * 방어선은 Tomcat 커넥터 검사(TomcatBindAddressGuard)다.
 *
 * <p>이 검사는 잘못된 설정을 막는다. 악의적인 운영자는 막지 않는다: QueryHub 의 명령행을 정할 수 있는 사람은 JVM 옵션, 자바 에이전트, 실행 JAR 도 바꿀
 * 수 있다 (ADR-034, 위협 모델).
 *
 * <p>SpringApplication 을 거치지 않는 컨텍스트(ApplicationContextRunner 를 쓰는 단위 테스트)에서는 돌지 않는다.
 */
public final class StartupConfigurationGuard implements EnvironmentPostProcessor, Ordered {

  /** 가장 늦은 순서. Boot 의 다른 EnvironmentPostProcessor 가 넣은 소스를 모두 본 뒤에 돈다. */
  public static final int ORDER = Ordered.LOWEST_PRECEDENCE;

  /** 거부 메시지의 첫 문장. */
  static final String HEADER = "기동 설정 검사가 받지 않는 설정이 있어 런타임을 시작하지 않는다.";

  /** 풀을 쓰기 전에 다시 볼 때({@link #checkPoolSettings}) 거부 메시지의 첫 문장. */
  static final String POOL_HEADER =
      "Metadata 풀을 쓰기 전에 기동 설정을 다시 보니 받지 않는 설정이 있어 런타임을 시작하지 않는다"
          + " (기동 설정 검사 뒤에 더해진 속성 소스까지 본다).";

  private static final GuardRule EXCLUDE_RULE = new AutoConfigurationExcludeRule();
  private static final GuardRule CONNECTION_RULE = new IgnoredConnectionKeyRule();
  private static final GuardRule HIKARI_RULE = new HikariPoolKeyRule();

  private static final List<GuardRule> RULES = List.of(EXCLUDE_RULE, CONNECTION_RULE, HIKARI_RULE);

  /** 풀을 쓰기 전에 다시 보는 규칙 (R15, H1). */
  private static final List<GuardRule> POOL_RULES = List.of(CONNECTION_RULE, HIKARI_RULE);

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    check(environment);
  }

  @Override
  public int getOrder() {
    return ORDER;
  }

  /** 규칙을 모두 적용한다. 어긴 설정이 있으면 IllegalStateException 을 던진다. */
  static void check(ConfigurableEnvironment environment) {
    Optional<String> refusal = refusal(environment);
    if (refusal.isPresent()) {
      throw new IllegalStateException(refusal.get());
    }
  }

  /**
   * 어긴 설정이 있으면 거부 메시지를 돌려준다. 규칙마다 한 문장이고(R14, R15, H1, 바인딩 주소 순), 문장 안의 설정은 이름 순이다. 세 규칙은 각 소스가 넘기는
   * 서블릿 컨텍스트 매개변수({@link GuardedSource#contextParameters()})에도 적용한다.
   */
  static Optional<String> refusal(ConfigurableEnvironment environment) {
    List<GuardedSource> sources = GuardedSource.of(environment);
    List<String> parts = sentences(RULES, GuardedSource.withContextParameters(sources));
    DesktopBindAddressRule.refusal(environment, sources).ifPresent(parts::add);
    return message(HEADER, parts);
  }

  /**
   * 두 번째 방어선 (P1-12e 리뷰 A-R1 (b)): Metadata 풀(dataSource 빈)을 묶은 뒤, 누구도 풀을 쓰기 전에 지금의 환경에 R15(쓰지 않는
   * 접속 설정)와 H1(Hikari 허용 목록)을 다시 적용한다. MetadataPoolCheck 가 부른다.
   *
   * <p>기동 설정 검사 뒤에 환경에 들어오거나 바뀐 속성 소스를 잡는다. Boot 4.1.2 에서 풀을 묶기 전에 바뀌는 소스는 servletContextInitParams
   * 하나다: 웹 서버를 만들 때 Spring 이 빈 자리표시를 서블릿 컨텍스트 매개변수를 읽는 소스로 바꾼다(관찰). 그 밖의 소스는 같은 소스이거나 풀을 묶은 뒤에 들어온다
   * (ADR-034). 첫 번째 검사가 받은 소스도 다시 보므로, 첫 번째 검사가 돌지 않은 컨텍스트(ApplicationContextRunner)에서도 같은 설정을
   * 거부한다. R14 는 다시 보지 않는다(자동 구성을 빼는 설정은 이때 이미 적용되었다). 바인딩 주소는 TomcatBindAddressGuard 가 본다.
   *
   * @throws IllegalStateException 어긴 설정이 있을 때. 메시지는 {@link #POOL_HEADER} 로 시작하고 설정 이름과 출처만 말한다.
   */
  public static void checkPoolSettings(ConfigurableEnvironment environment) {
    Optional<String> refusal = poolSettingsRefusal(environment);
    if (refusal.isPresent()) {
      throw new IllegalStateException(refusal.get());
    }
  }

  /** {@link #checkPoolSettings} 의 거부 메시지. 어긴 설정이 없으면 빈 값. */
  static Optional<String> poolSettingsRefusal(ConfigurableEnvironment environment) {
    List<GuardedSource> sources =
        GuardedSource.withContextParameters(GuardedSource.of(environment));
    return message(POOL_HEADER, sentences(POOL_RULES, sources));
  }

  private static List<String> sentences(List<GuardRule> rules, List<GuardedSource> sources) {
    List<String> parts = new ArrayList<>();
    for (GuardRule rule : rules) {
      List<GuardRule.Finding> findings = rule.findings(sources);
      if (!findings.isEmpty()) {
        parts.add(rule.refusal(offending(findings)));
      }
    }
    return parts;
  }

  private static Optional<String> message(String header, List<String> parts) {
    if (parts.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(header + " " + String.join(" ", parts));
  }

  /** {@code 키 (출처, 출처), 키 (출처)}: 키는 이름 순, 출처는 Boot 가 보는 순서. */
  private static String offending(List<GuardRule.Finding> findings) {
    Map<String, Set<String>> byKey = new TreeMap<>();
    for (GuardRule.Finding finding : findings) {
      byKey.computeIfAbsent(finding.key(), key -> new LinkedHashSet<>()).add(finding.source());
    }
    List<String> entries = new ArrayList<>();
    for (Map.Entry<String, Set<String>> entry : byKey.entrySet()) {
      entries.add(entry.getKey() + " (" + String.join(", ", entry.getValue()) + ")");
    }
    return String.join(", ", entries);
  }
}
