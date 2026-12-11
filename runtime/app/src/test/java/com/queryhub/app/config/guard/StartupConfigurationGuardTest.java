package com.queryhub.app.config.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.app.support.WithoutMetadataDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.boot.support.SystemEnvironmentPropertySourceEnvironmentPostProcessor;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.web.context.support.ServletContextPropertySource;
import org.springframework.web.context.support.StandardServletEnvironment;

/**
 * P1-12e AC9 (R14), AC11 (R15), AC13 (H1), AC14 (P103-1) 의 단위 부분: 기동 설정 검사({@link
 * StartupConfigurationGuard})의 규칙.
 *
 * <p>실제 OS 환경과 JVM 시스템 속성 대신 같은 이름의 속성 소스를 넣는다(MasterKeySourceTest 와 같은 방식). OS 환경변수는 Boot 처럼
 * SystemEnvironmentPropertySourceEnvironmentPostProcessor 로 출처를 아는 소스로 바꾸고, SPRING_APPLICATION_JSON
 * 은 SpringApplicationJsonEnvironmentPostProcessor 로, 설정 파일은 ConfigDataEnvironmentPostProcessor 로
 * 읽는다(Boot 가 기동할 때 쓰는 그 처리기들이다). 값은 메시지에 없어야 하므로 모든 값에 표지 {@value #MARKER} 를 넣고 메시지에 그 표지가 없는지 본다.
 * server.address 의 값만 예외다: 비밀이 아니고 바인딩 주소 문장이 그 값을 말한다(표지를 넣지 않는다).
 */
class StartupConfigurationGuardTest {

  /** 메시지에 나오면 안 되는 값의 표지. */
  private static final String MARKER = "marker7f3a";

  /** 자동 구성 클래스 이름처럼 생긴 표지 값. */
  private static final String EXCLUDED = "com.example." + MARKER + ".SomeAutoConfiguration";

  @TempDir private Path dir;

  // ---- 소스 구분과 등록 ----

  @Test
  void codeOnlySourceNamesAreBootsAndSpringTestsConstants() {
    assertThat(GuardedSource.INLINED_TEST_PROPERTIES)
        .isEqualTo(TestPropertySourceUtils.INLINED_PROPERTIES_PROPERTY_SOURCE_NAME);
    assertThat(DefaultPropertiesPropertySource.NAME).isEqualTo("defaultProperties");
  }

  @Test
  void runsAfterBootsConfigDataAndJsonProcessors() {
    assertThat(new StartupConfigurationGuard().getOrder())
        .isEqualTo(StartupConfigurationGuard.ORDER)
        .isGreaterThan(ConfigDataEnvironmentPostProcessor.ORDER)
        .isGreaterThan(SpringApplicationJsonEnvironmentPostProcessor.DEFAULT_ORDER)
        .isGreaterThan(SystemEnvironmentPropertySourceEnvironmentPostProcessor.DEFAULT_ORDER);
  }

  @Test
  void anEnvironmentWithoutRefusedSettingsPasses() {
    StandardEnvironment environment = env();
    commandLine(environment, "--queryhub.data-dir=/tmp/" + MARKER, "--server.port=0");

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  @Test
  void theShippedConfigurationFilesPassInBothProfiles() {
    for (String profile : List.of("desktop", "server")) {
      StandardEnvironment environment = env();
      environment.setActiveProfiles(profile);
      ConfigDataEnvironmentPostProcessor.applyTo(environment);
      assertThat(environment.getProperty("spring.datasource.hikari.pool-name"))
          .as("application.yml 을 읽었다")
          .isEqualTo("queryhub-metadata");

      assertThatNoException()
          .as(profile)
          .isThrownBy(() -> StartupConfigurationGuard.check(environment));
      assertThat(StartupConfigurationGuard.poolSettingsRefusal(environment))
          .as("풀을 쓰기 전의 두 번째 검사 (%s)", profile)
          .isEmpty();
    }
  }

  /** Boot 가 맨 앞에 붙이는 configurationProperties 묶음(뒤의 모든 소스를 다시 보여 준다)은 출처로 세지 않는다. */
  @Test
  void theAttachedConfigurationPropertiesViewIsNotCountedAsASource() {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.datasource.url=" + MARKER);
    ConfigurationPropertySources.attach(environment);

    assertThat(refusal(environment))
        .contains("spring.datasource.url (명령행 인자) 는")
        .doesNotContain("configurationProperties");
  }

  @Test
  void everyRuleReportsInOneMessageInRuleOrder() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--spring.datasource.hikari.catalog=" + MARKER,
        "--spring.datasource.url=" + MARKER,
        "--spring.autoconfigure.exclude=" + EXCLUDED);

    String message = refusal(environment);

    assertThat(message).startsWith(StartupConfigurationGuard.HEADER + " ");
    int exclude = message.indexOf("spring.autoconfigure.exclude (명령행 인자) 는 자동 구성을 빼는 설정이다.");
    int url = message.indexOf("spring.datasource.url (명령행 인자) 는 런타임이 쓰지 않는 Metadata 저장소 접속 설정이다.");
    int hikari =
        message.indexOf("spring.datasource.hikari.catalog (명령행 인자) 는 허용하지 않는 Metadata 풀 설정이다");
    assertThat(exclude).isPositive();
    assertThat(url).isGreaterThan(exclude);
    assertThat(hikari).isGreaterThan(url);
    assertThat(message).containsOnlyOnce("이 설정을 지워라. spring.datasource.url");
  }

  // ---- R14: spring.autoconfigure.exclude (AC9) ----

  @Test
  void excludeFromTheCommandLineIsRefused() {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.autoconfigure.exclude=" + EXCLUDED);

    assertThat(refusal(environment))
        .contains("spring.autoconfigure.exclude (명령행 인자) 는 자동 구성을 빼는 설정이다.")
        .contains("이 설정을 지워라.");
  }

  @Test
  void excludeFromASystemPropertyIsRefused() {
    StandardEnvironment environment = env();
    systemProperties(environment, Map.of("spring.autoconfigure.exclude", EXCLUDED));

    assertThat(refusal(environment)).contains("spring.autoconfigure.exclude (JVM 시스템 속성(-D)) 는");
  }

  @Test
  void excludeFromTheOsEnvironmentIsRefusedNamingTheVariable() {
    StandardEnvironment environment = env();
    variables(environment, Map.of("SPRING_AUTOCONFIGURE_EXCLUDE", EXCLUDED));

    assertThat(refusal(environment))
        .contains("spring.autoconfigure.exclude (OS 환경변수 SPRING_AUTOCONFIGURE_EXCLUDE) 는");
  }

  @Test
  void theIndexedFormIsRefusedFromTheCommandLineAndTheEnvironment() {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.autoconfigure.exclude[0]=" + EXCLUDED);
    variables(environment, Map.of("SPRING_AUTOCONFIGURE_EXCLUDE_1", EXCLUDED));

    assertThat(refusal(environment))
        .contains("spring.autoconfigure.exclude[0] (명령행 인자)")
        .contains("spring.autoconfigure.exclude[1] (OS 환경변수 SPRING_AUTOCONFIGURE_EXCLUDE_1)");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"spring\":{\"autoconfigure\":{\"exclude\":[\"" + EXCLUDED + "\"]}}}",
        "{\"spring.autoconfigure.exclude\":\"" + EXCLUDED + "\"}"
      })
  void excludeFromSpringApplicationJsonIsRefused(String json) {
    StandardEnvironment environment = env();
    variables(environment, Map.of("SPRING_APPLICATION_JSON", json));
    new SpringApplicationJsonEnvironmentPostProcessor()
        .postProcessEnvironment(environment, new SpringApplication());

    assertThat(refusal(environment))
        .containsPattern("spring\\.autoconfigure\\.exclude(\\[0\\])? \\(SPRING_APPLICATION_JSON 또는")
        .doesNotContain("(OS 환경변수");
  }

  @Test
  void excludeFromSpringApplicationJsonOnTheCommandLineIsRefused() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--spring.application.json={\"spring\":{\"autoconfigure\":{\"exclude\":\""
            + EXCLUDED
            + "\"}}}");
    new SpringApplicationJsonEnvironmentPostProcessor()
        .postProcessEnvironment(environment, new SpringApplication());

    assertThat(refusal(environment))
        .contains(
            "spring.autoconfigure.exclude (SPRING_APPLICATION_JSON 또는 spring.application.json 으로 넘긴 JSON)");
  }

  static List<Arguments> excludeConfigFiles() {
    return List.of(
        Arguments.of(
            "application.yml",
            "spring:\n  autoconfigure:\n    exclude:\n      - " + EXCLUDED + "\n"),
        Arguments.of("application.yml", "spring.autoconfigure.exclude: " + EXCLUDED + "\n"),
        Arguments.of("application.properties", "spring.autoconfigure.exclude=" + EXCLUDED + "\n"),
        Arguments.of(
            "application-desktop.yml",
            "spring:\n  autoconfigure:\n    exclude: " + EXCLUDED + "\n"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("excludeConfigFiles")
  void excludeFromAConfigFileOrProfileFileIsRefusedNamingTheFile(String file, String content)
      throws IOException {
    StandardEnvironment environment = configFile(file, content);

    assertThat(
            environment.getProperty(
                "spring.autoconfigure.exclude[0]",
                environment.getProperty("spring.autoconfigure.exclude")))
        .as("Boot 가 %s 를 읽었다", file)
        .isEqualTo(EXCLUDED);
    assertThat(refusal(environment))
        .containsPattern(
            "spring\\.autoconfigure\\.exclude(\\[0\\])? \\(설정 파일 [^)]*" + file.replace(".", "\\."));
  }

  @Test
  void relaxedSpellingsAreFoundLikeBootFindsThem() {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.autoConfigure.EXCLUDE=" + EXCLUDED);
    systemProperties(environment, Map.of("spring.AUTOCONFIGURE.exclude", EXCLUDED));

    assertThat(refusal(environment))
        .contains("spring.autoconfigure.exclude (명령행 인자, JVM 시스템 속성(-D)) 는");
  }

  /** 코드만 만들 수 있는 두 소스: WithoutMetadataDatabase 의 값 그대로 받는다. */
  @Test
  void theSameExclusionFromDefaultPropertiesAndInlinedTestPropertiesIsAccepted() {
    StandardEnvironment fromDefaults = env();
    Map<String, Object> defaults =
        new HashMap<>(
            TestPropertySourceUtils.convertInlinedPropertiesToMap(
                WithoutMetadataDatabase.PROPERTY));
    fromDefaults.getPropertySources().addLast(new DefaultPropertiesPropertySource(defaults));
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(fromDefaults));

    StandardEnvironment fromInlined = env();
    TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
        fromInlined, WithoutMetadataDatabase.PROPERTY);
    assertThat(fromInlined.getPropertySources().contains(GuardedSource.INLINED_TEST_PROPERTIES))
        .isTrue();
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(fromInlined));
  }

  @Test
  void aCodeOnlySourceDoesNotExcuseTheSameKeyFromAnOperatorSource() {
    StandardEnvironment environment = env();
    TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
        environment, WithoutMetadataDatabase.PROPERTY);
    variables(environment, Map.of("SPRING_AUTOCONFIGURE_EXCLUDE", EXCLUDED));

    assertThat(refusal(environment))
        .contains("spring.autoconfigure.exclude (OS 환경변수 SPRING_AUTOCONFIGURE_EXCLUDE) 는")
        .doesNotContain("Inlined Test Properties");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", ",", " , "})
  void anEmptyExclusionIsAccepted(String value) {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.autoconfigure.exclude=" + value);
    variables(environment, Map.of("SPRING_AUTOCONFIGURE_EXCLUDE", value));

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  @Test
  void anEmptyListInAConfigFileIsAccepted() throws IOException {
    StandardEnvironment environment =
        configFile("application.yml", "spring:\n  autoconfigure:\n    exclude: []\n");

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  @Test
  void namesSomethingLooksAtEveryCommaSeparatedPart() {
    assertThat(AutoConfigurationExcludeRule.namesSomething(null)).isFalse();
    assertThat(AutoConfigurationExcludeRule.namesSomething(" ,, ")).isFalse();
    assertThat(AutoConfigurationExcludeRule.namesSomething(", a")).isTrue();
    assertThat(AutoConfigurationExcludeRule.namesSomething(new String[] {"", null})).isFalse();
    assertThat(AutoConfigurationExcludeRule.namesSomething(List.of("", "a"))).isTrue();
  }

  // ---- R15: 쓰지 않는 접속 설정 (AC11) ----

  static List<String> ignoredConnectionKeys() {
    return List.of(
        "spring.datasource.url",
        "spring.datasource.username",
        "spring.datasource.password",
        "spring.flyway.url",
        "spring.flyway.user",
        "spring.flyway.password");
  }

  @ParameterizedTest
  @MethodSource("ignoredConnectionKeys")
  void anIgnoredConnectionKeyIsRefusedFromEveryOperatorSource(String key) throws IOException {
    String variable = key.toUpperCase(Locale.ROOT).replace('.', '_');

    StandardEnvironment commandLine = env();
    commandLine(commandLine, "--" + key + "=" + MARKER);
    assertConnectionRefusal(refusal(commandLine), key, "명령행 인자");

    StandardEnvironment systemProperty = env();
    systemProperties(systemProperty, Map.of(key, MARKER));
    assertConnectionRefusal(refusal(systemProperty), key, "JVM 시스템 속성(-D)");

    StandardEnvironment variables = env();
    variables(variables, Map.of(variable, MARKER));
    assertConnectionRefusal(refusal(variables), key, "OS 환경변수 " + variable);

    StandardEnvironment file = configFile("application.properties", key + "=" + MARKER + "\n");
    String message = refusal(file);
    assertThat(message)
        .containsPattern(key.replace(".", "\\.") + " \\(설정 파일 [^)]*application\\.properties");
    assertThat(message).contains("Metadata 저장소 접속 설정이다").doesNotContain(MARKER);
  }

  @Test
  void ignoredConnectionKeysAreRefusedEvenEmptyEvenFromCodeAndInAnySpelling() {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.datasource.URL=", "--spring.Flyway.password=" + MARKER);
    Map<String, Object> defaults = new HashMap<>();
    defaults.put("spring.flyway.user", MARKER);
    environment.getPropertySources().addLast(new DefaultPropertiesPropertySource(defaults));

    String message = refusal(environment);

    assertThat(message)
        .contains(
            "spring.datasource.url (명령행 인자), spring.flyway.password (명령행 인자),"
                + " spring.flyway.user (코드의 기본 속성(defaultProperties)) 는")
        .doesNotContain(MARKER);
  }

  @Test
  void theSameKeyFromSeveralSourcesIsListedOnceWithEverySource() {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.flyway.url=" + MARKER);
    systemProperties(environment, Map.of("spring.flyway.url", MARKER));
    variables(environment, Map.of("SPRING_FLYWAY_URL", MARKER));

    assertThat(refusal(environment))
        .containsOnlyOnce("spring.flyway.url (")
        .contains("spring.flyway.url (명령행 인자, JVM 시스템 속성(-D), OS 환경변수 SPRING_FLYWAY_URL) 는");
  }

  // ---- H1: spring.datasource.hikari.* 허용 목록 (AC13) ----

  @Test
  void everyAllowListedKeyPasses() {
    List<String> args = new ArrayList<>();
    for (String key : HikariPoolKeyRule.ALLOWED_VALUES) {
      args.add("--spring.datasource.hikari." + key + "=1");
    }
    args.add("--spring.datasource.hikari.data-source-properties.cache_size=100");
    args.add("--spring.datasource.hikari.maximumPoolSize=4");
    args.add("--spring.datasource.hikari.pool_name=" + MARKER);
    StandardEnvironment environment = env();
    commandLine(environment, args.toArray(String[]::new));
    variables(
        environment,
        Map.of(
            "SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE", "4",
            "SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_CACHE_SIZE", "100"));

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  /** 런타임이 정하는 SQLite 설정은 이 검사가 아니라 기존 검사가 거부한다 (MetadataStartupFailureTest). */
  @Test
  void managedDataSourcePropertiesAreLeftToTheExistingCheck() {
    StandardEnvironment environment = env();
    commandLine(
        environment, "--spring.datasource.hikari.data-source-properties.journal_mode=DELETE");

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "catalog",
        "schema",
        "connection-init-sql",
        "connection-test-query",
        "jdbc-url",
        "username",
        "password",
        "driver-class-name",
        "data-source-class-name",
        "read-only",
        "auto-commit",
        "transaction-isolation",
        "exception-override-class-name",
        "credentials-provider-class-name",
        "health-check-properties.timeout",
        "login-timeout",
        "a-future-setting"
      })
  void aKeyOutsideTheAllowListIsRefusedByName(String key) {
    StandardEnvironment environment = env();
    commandLine(environment, "--spring.datasource.hikari." + key + "=" + MARKER);

    String message = refusal(environment);

    assertThat(message)
        .contains("spring.datasource.hikari." + key + " (명령행 인자) 는 허용하지 않는 Metadata 풀 설정이다")
        .contains("pool-name, maximum-pool-size,")
        .contains("data-source-properties.<이름>). 이 설정을 지워라.")
        .doesNotContain(MARKER);
  }

  @ParameterizedTest
  @CsvSource({
    "SPRING_DATASOURCE_HIKARI_CATALOG,             spring.datasource.hikari.catalog",
    "SPRING_DATASOURCE_HIKARI_SCHEMA,              spring.datasource.hikari.schema",
    "SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL,   spring.datasource.hikari.connectioninitsql",
    "SPRING_DATASOURCE_HIKARI_CONNECTION_INIT_SQL, spring.datasource.hikari.connection.init.sql",
    "SPRING_DATASOURCE_HIKARI_JDBCURL,             spring.datasource.hikari.jdbcurl",
    "SPRING_DATASOURCE_HIKARI_READONLY,            spring.datasource.hikari.readonly",
    "SPRING_DATASOURCE_HIKARI_AUTOCOMMIT,          spring.datasource.hikari.autocommit",
    "SPRING_DATASOURCE_HIKARI_EXCEPTIONOVERRIDECLASSNAME, spring.datasource.hikari.exceptionoverrideclassname",
    "SPRING_DATASOURCE_HIKARI_SOMETHINGNEW,        spring.datasource.hikari.somethingnew",
    "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE,   spring.datasource.hikari.maximum.pool.size",
    "SPRING_DATASOURCE_HIKARI_DATA_SOURCE_PROPERTIES_CACHE_SIZE, spring.datasource.hikari.data.source.properties.cache.size",
    "SPRING_DATASOURCE_HIKARI,                     spring.datasource.hikari"
  })
  void environmentVariableFormsAreRefusedUnlessTheyMapToAnAllowedKey(String variable, String name) {
    StandardEnvironment environment = env();
    variables(environment, Map.of(variable, MARKER));

    assertThat(refusal(environment))
        .contains(name + " (OS 환경변수 " + variable + ") 는 허용하지 않는 Metadata 풀 설정이다")
        .contains("SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE 처럼 대시를 빼고 쓴다")
        .doesNotContain(MARKER);
  }

  @Test
  void jsonAndConfigFileFormsAreRefused() throws IOException {
    StandardEnvironment environment =
        configFile(
            "application.yml",
            "spring:\n  datasource:\n    hikari:\n      connectionInitSql: " + MARKER + "\n");
    variables(
        environment,
        Map.of(
            "SPRING_APPLICATION_JSON",
            "{\"spring\":{\"datasource\":{\"hikari\":{\"schema\":\"" + MARKER + "\"}}}}"));
    new SpringApplicationJsonEnvironmentPostProcessor()
        .postProcessEnvironment(environment, new SpringApplication());

    String message = refusal(environment);

    assertThat(message)
        .containsPattern(
            "spring\\.datasource\\.hikari\\.connection-?[iI]nit-?[sS]ql \\(설정 파일 [^)]*application\\.yml")
        .contains(
            "spring.datasource.hikari.schema (SPRING_APPLICATION_JSON 또는 spring.application.json 으로 넘긴 JSON)")
        .doesNotContain(MARKER);
  }

  @Test
  void severalOffendingKeysAppearInOneSortedMessage() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--spring.datasource.hikari.read-only=true",
        "--spring.datasource.hikari.jdbc-url=" + MARKER,
        "--spring.datasource.hikari.maximum-pool-size=4");
    variables(environment, Map.of("SPRING_DATASOURCE_HIKARI_CATALOG", MARKER));
    systemProperties(environment, Map.of("spring.datasource.hikari.auto-commit", "false"));

    String message = refusal(environment);

    assertThat(message)
        .contains(
            "spring.datasource.hikari.auto-commit (JVM 시스템 속성(-D)),"
                + " spring.datasource.hikari.catalog (OS 환경변수 SPRING_DATASOURCE_HIKARI_CATALOG),"
                + " spring.datasource.hikari.jdbc-url (명령행 인자),"
                + " spring.datasource.hikari.read-only (명령행 인자) 는 허용하지 않는")
        .doesNotContain("maximum-pool-size (")
        .doesNotContain(MARKER);
  }

  /** 키 목록을 내지 않는 소스는 알려진 HikariCP 설정 이름으로 하나씩 찾는다. */
  @Test
  void aNonIterableSourceIsProbedForTheKnownRefusedKeys() {
    StandardEnvironment environment = env();
    environment
        .getPropertySources()
        .addFirst(
            new NonIterableSource(
                Map.of(
                    "spring.datasource.hikari.catalog", MARKER,
                    "spring.datasource.hikari.pool-name", MARKER)));

    assertThat(refusal(environment))
        .contains("spring.datasource.hikari.catalog (속성 소스 'non-iterable') 는 허용하지 않는")
        .doesNotContain("pool-name (")
        .doesNotContain(MARKER);
  }

  @Test
  void knownRefusedKeysAreExactlyTheHikariSettersOutsideTheAllowList() {
    assertThat(HikariPoolKeyRule.KNOWN_REFUSED)
        .doesNotContainAnyElementsOf(HikariPoolKeyRule.ALLOWED_VALUES)
        .doesNotContain(HikariPoolKeyRule.DATA_SOURCE_PROPERTIES)
        .doesNotHaveDuplicates()
        .hasSize(30);
  }

  // ---- 서블릿 컨텍스트 매개변수 (P1-12e 리뷰 A-R1 (a)) ----

  /** 매개변수의 키를 말하는 앞부분. */
  private static final String CONTEXT_PARAMETER = "server.servlet.context-parameters.";

  /**
   * server.servlet.context-parameters 로 넘긴 Hikari 키는 이 검사 뒤에 서블릿 컨텍스트 매개변수 소스로 환경에 들어와 풀에 묶인다(리뷰
   * A-R1 이 실행 JAR 로 재현). 그래서 그 키도 허용 목록으로 보고 매개변수 이름과 원래 출처로 거부한다.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "connection-init-sql",
        "catalog",
        "auto-commit",
        "read-only",
        "transaction-isolation",
        "exception-override-class-name"
      })
  void aHikariKeyPassedAsAServletContextParameterIsRefused(String key) {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--server.servlet.context-parameters.spring.datasource.hikari." + key + "=" + MARKER);

    assertThat(refusal(environment))
        .contains(
            CONTEXT_PARAMETER
                + "spring.datasource.hikari."
                + key
                + " (명령행 인자) 는 허용하지 않는 Metadata 풀 설정이다")
        .contains("data-source-properties.<이름>). 이 설정을 지워라.");
  }

  /**
   * 매개변수의 키는 Boot 의 바인더가 ServerProperties 의 맵을 묶는 그대로 읽는다: 대괄호 표기, 낙타 표기, 환경변수, JSON, 설정 파일의 키. 출처는
   * 그 매개변수를 넘긴 원래 소스다(환경변수 이름, 파일).
   */
  @Test
  void everyFormOfAServletContextParameterIsReadAsBootBindsIt() throws IOException {
    StandardEnvironment environment =
        configFile(
            "application.yml",
            "server:\n  servlet:\n    context-parameters:\n"
                + "      spring.datasource.hikari.schema: "
                + MARKER
                + "\n");
    commandLine(
        environment,
        "--server.servlet.context-parameters[spring.datasource.hikari.catalog]=" + MARKER,
        "--server.servlet.contextParameters.spring.datasource.hikari.readOnly=true");
    variables(
        environment,
        Map.of(
            "SERVER_SERVLET_CONTEXTPARAMETERS_SPRING_DATASOURCE_HIKARI_AUTOCOMMIT",
            "false",
            "SPRING_APPLICATION_JSON",
            "{\"server\":{\"servlet\":{\"context-parameters\":{\"spring.datasource.hikari.jdbc-url\":\""
                + MARKER
                + "\"}}}}"));
    new SpringApplicationJsonEnvironmentPostProcessor()
        .postProcessEnvironment(environment, new SpringApplication());

    String message = refusal(environment);

    assertThat(message)
        .contains(
            CONTEXT_PARAMETER
                + "spring.datasource.hikari.autocommit (OS 환경변수"
                + " SERVER_SERVLET_CONTEXTPARAMETERS_SPRING_DATASOURCE_HIKARI_AUTOCOMMIT)")
        .contains(CONTEXT_PARAMETER + "spring.datasource.hikari.catalog (명령행 인자)")
        .contains(
            CONTEXT_PARAMETER
                + "spring.datasource.hikari.jdbc-url (SPRING_APPLICATION_JSON 또는"
                + " spring.application.json 으로 넘긴 JSON)")
        .contains(CONTEXT_PARAMETER + "spring.datasource.hikari.readonly (명령행 인자)")
        .containsPattern(
            Pattern.quote(CONTEXT_PARAMETER + "spring.datasource.hikari.schema (설정 파일 ")
                + "[^)]*application\\.yml");
  }

  @Test
  void connectionKeysPassedAsServletContextParametersAreRefused() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--server.servlet.context-parameters.spring.flyway.url=" + MARKER,
        "--server.servlet.context-parameters.spring.datasource.password=" + MARKER);

    assertThat(refusal(environment))
        .contains(
            CONTEXT_PARAMETER
                + "spring.datasource.password (명령행 인자), "
                + CONTEXT_PARAMETER
                + "spring.flyway.url (명령행 인자) 는 런타임이 쓰지 않는 Metadata 저장소 접속 설정이다.");
  }

  /** R14 의 출처 구분은 매개변수를 넘긴 원래 소스로 한다: 운영 소스면 거부하고 코드만 만들 수 있는 소스면 받는다. */
  @Test
  void anExclusionPassedAsAServletContextParameterFollowsTheSourceRule() {
    StandardEnvironment operator = env();
    commandLine(
        operator, "--server.servlet.context-parameters.spring.autoconfigure.exclude=" + EXCLUDED);
    assertThat(refusal(operator))
        .contains(CONTEXT_PARAMETER + "spring.autoconfigure.exclude (명령행 인자) 는 자동 구성을 빼는 설정이다.");

    StandardEnvironment code = env();
    code.getPropertySources()
        .addLast(
            new DefaultPropertiesPropertySource(
                Map.of(
                    "server.servlet.context-parameters.spring.autoconfigure.exclude", EXCLUDED)));
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(code));
  }

  /** 세 규칙 밖의 매개변수는 보지 않는다: 허용 목록의 Hikari 키, 다른 spring.* 이름, 빈 제외, QueryHub 와 상관없는 이름. */
  @Test
  void otherServletContextParametersAreNotChecked() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--server.servlet.context-parameters.spring.datasource.hikari.pool-name=" + MARKER,
        "--server.servlet.context-parameters.spring.main.sources=" + MARKER,
        "--server.servlet.context-parameters.spring.profiles.active=" + MARKER,
        "--server.servlet.context-parameters.spring.autoconfigure.exclude=",
        "--server.servlet.context-parameters.qh-anything=" + MARKER);

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  /**
   * server.servlet.context-parameters 자체에 놓인 글은 매개변수가 아니다. Boot 의 바인더도 그 글을 맵으로 묶지 못한다(관찰): 실제 기동은
   * ServerProperties 를 묶다가 저장소를 열기 전에 멈춘다. 이 검사는 그 소스에서 매개변수를 찾지 않는다.
   */
  @Test
  void aPlainValueOnTheContextParametersKeyIsNotAParameter() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--server.servlet.context-parameters=spring.datasource.hikari.catalog=" + MARKER);

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
    assertThat(
            catchThrowable(
                () ->
                    Binder.get(environment)
                        .bind(
                            "server.servlet.context-parameters",
                            Bindable.mapOf(String.class, String.class))))
        .as("Boot 의 바인더")
        .isInstanceOf(BindException.class);
  }

  // ---- 풀을 쓰기 전의 두 번째 검사 (P1-12e 리뷰 A-R1 (b)) ----

  /**
   * MetadataPoolCheck 가 부르는 검사는 지금의 환경을 다시 보므로 첫 번째 검사 뒤에 생긴 서블릿 컨텍스트 매개변수 소스(Spring 이
   * servletContextInitParams 자리에 넣는 ServletContextPropertySource)의 R15·H1 키도 거부한다.
   */
  @Test
  void thePoolCheckRefusesKeysFromTheServletContextSource() {
    StandardEnvironment environment = env();
    MockServletContext servletContext = new MockServletContext();
    servletContext.addInitParameter("spring.datasource.hikari.connection-init-sql", MARKER);
    servletContext.addInitParameter("spring.flyway.url", MARKER);
    environment
        .getPropertySources()
        .addLast(
            new ServletContextPropertySource(
                StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME, servletContext));

    Throwable failure =
        catchThrowable(() -> StartupConfigurationGuard.checkPoolSettings(environment));

    assertThat(failure).isInstanceOf(IllegalStateException.class).hasNoCause();
    String message = failure.getMessage();
    assertThat(message)
        .startsWith(StartupConfigurationGuard.POOL_HEADER + " ")
        .doesNotContain(MARKER)
        .doesNotContain(StartupConfigurationGuard.HEADER);
    int url =
        message.indexOf("spring.flyway.url (서블릿 컨텍스트 매개변수(servletContextInitParams)) 는 런타임이 쓰지 않는");
    int hikari =
        message.indexOf(
            "spring.datasource.hikari.connection-init-sql (서블릿 컨텍스트 매개변수(servletContextInitParams))"
                + " 는 허용하지 않는 Metadata 풀 설정이다");
    assertThat(url).isPositive();
    assertThat(hikari).isGreaterThan(url);
  }

  @Test
  void thePoolCheckAlsoReadsServletContextParametersAndEveryOtherSource() {
    StandardEnvironment environment = env();
    commandLine(
        environment,
        "--server.servlet.context-parameters.spring.datasource.hikari.catalog=" + MARKER,
        "--spring.datasource.url=" + MARKER);

    assertThat(StartupConfigurationGuard.poolSettingsRefusal(environment))
        .hasValueSatisfying(
            message ->
                assertThat(message)
                    .contains("spring.datasource.url (명령행 인자) 는 런타임이 쓰지 않는")
                    .contains(
                        CONTEXT_PARAMETER + "spring.datasource.hikari.catalog (명령행 인자) 는 허용하지 않는")
                    .doesNotContain(MARKER));
  }

  /** 풀 검사는 자동 구성 제외(이때는 이미 적용되었다)와 바인딩 주소(TomcatBindAddressGuard 가 본다)를 다시 보지 않는다. */
  @Test
  void thePoolCheckDoesNotLookAtExclusionsOrTheBindAddress() {
    StandardEnvironment environment =
        desktop("--server.address=192.0.2.1", "--spring.autoconfigure.exclude=" + EXCLUDED);

    assertThat(StartupConfigurationGuard.poolSettingsRefusal(environment)).isEmpty();
    assertThat(refusal(environment))
        .as("첫 번째 검사는 둘 다 거부한다")
        .contains("spring.autoconfigure.exclude (명령행 인자)")
        .contains("server.address=192.0.2.1 (명령행 인자)");
  }

  // ---- P103-1: desktop 의 바인딩 주소 (AC14) ----

  /** 거부 문장에서 프로파일과 고치는 방법을 말하는 부분. */
  private static final String NOT_ACCEPTED_IN_DESKTOP = " 는 desktop 프로파일에서 받지 않는 바인딩 주소다 (";

  /** 주소로 풀리지 않는 이름 (RFC 6761 의 .invalid). */
  private static final String UNRESOLVABLE = "qh-no-such-host.invalid";

  @ParameterizedTest
  @ValueSource(strings = {"127.0.0.1", "127.0.0.2", "127.255.255.254", "::1", "::ffff:127.0.0.1"})
  void desktopAcceptsLoopbackAddresses(String address) {
    StandardEnvironment environment = desktop("--server.address=" + address);

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  /** localhost 는 Boot 의 변환(InetAddress.getByName)이 루프백으로 푼다. */
  @Test
  void desktopAcceptsLocalhost() {
    StandardEnvironment environment = desktop("--server.address=localhost");

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "0.0.0.0   | server.address=0.0.0.0 (명령행 인자)",
        "::        | server.address=:: (명령행 인자, 주소 0:0:0:0:0:0:0:0)",
        "192.0.2.1 | server.address=192.0.2.1 (명령행 인자)",
        "::2       | server.address=::2 (명령행 인자, 주소 0:0:0:0:0:0:0:2)",
        "::127.0.0.1 | server.address=::127.0.0.1 (명령행 인자, 주소 0:0:0:0:0:0:7f00:1)"
      })
  void desktopRefusesAnAddressThatIsNotLoopbackNamingTheValueSourceAndProfile(
      String address, String named) {
    StandardEnvironment environment = desktop("--server.address=" + address);

    assertThat(refusal(environment))
        .isEqualTo(
            StartupConfigurationGuard.HEADER
                + " "
                + named
                + NOT_ACCEPTED_IN_DESKTOP
                + "루프백 주소가 아니다). desktop 프로파일은 이 컴퓨터 안에서만 받도록 루프백 주소(127.0.0.0/8, ::1,"
                + " localhost)에만 포트를 연다. 이 설정을 지우거나 127.0.0.1 로 두라 (모든 인터페이스에 여는 것은 server 프로파일뿐이다).");
  }

  /**
   * 관찰해 고정한 동작: 빈 값과 공백만 있는 값은 Boot 의 변환이 null 로 묶는다(아래 Boot 의 ServerProperties 테스트). Tomcat 은 주소가
   * 없으면 모든 인터페이스에 열므로 거부한다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"", " "})
  void desktopRefusesAnEmptyAddress(String value) {
    StandardEnvironment environment = desktop("--server.address=" + value);

    assertThat(refusal(environment))
        .contains(
            "server.address="
                + value
                + " (명령행 인자)"
                + NOT_ACCEPTED_IN_DESKTOP
                + "값이 비어 있으면 모든 인터페이스에 연다).");
  }

  @Test
  void desktopRefusesAnEmptyAddressFromTheOsEnvironmentNamingTheVariable() {
    StandardEnvironment environment = env();
    environment.setActiveProfiles("desktop");
    variables(environment, Map.of("SERVER_ADDRESS", ""));

    assertThat(refusal(environment))
        .contains(
            "server.address= (OS 환경변수 SERVER_ADDRESS)" + NOT_ACCEPTED_IN_DESKTOP + "값이 비어 있으면");
  }

  /**
   * 빈 server.address 를 Boot 의 ServerProperties 가 null 로 묶는다는 전제(Tomcat 은 그때 모든 인터페이스에 연다)를 고정한다.
   */
  @ParameterizedTest
  @ValueSource(strings = {"", " "})
  void bootBindsAnEmptyServerAddressToNull(String value) {
    StandardEnvironment environment = env();
    commandLine(environment, "--server.address=" + value);

    ServerProperties server =
        Binder.get(environment).bindOrCreate("server", Bindable.of(ServerProperties.class));

    assertThat(environment.getProperty("server.address")).isEqualTo(value);
    assertThat(server.getAddress()).isNull();
  }

  /** 관찰해 고정한 동작: 풀리지 않는 이름은 Boot 의 변환이 실패(BindException)하고, 이 검사가 그 값을 말하며 거부한다. 원인 예외는 담지 않는다. */
  @Test
  void desktopRefusesANameThatDoesNotResolve() {
    StandardEnvironment environment = desktop("--server.address=" + UNRESOLVABLE);

    assertThat(refusal(environment))
        .contains(
            "server.address="
                + UNRESOLVABLE
                + " (명령행 인자)"
                + NOT_ACCEPTED_IN_DESKTOP
                + "주소로 풀리지 않는 이름이다).");
  }

  /** 설정 파일을 하나도 읽지 않아 server.address 가 어디에도 없으면 Tomcat 은 모든 인터페이스에 연다. */
  @Test
  void desktopRefusesAMissingAddress() {
    StandardEnvironment environment = desktop("--server.port=0");

    assertThat(refusal(environment))
        .contains("server.address (설정 없음)" + NOT_ACCEPTED_IN_DESKTOP + "설정이 없으면 모든 인터페이스에 연다).");
  }

  /** 활성 프로파일이 없으면 기본 프로파일을 본다 (application.yml 의 spring.profiles.default=desktop). */
  @Test
  void theDefaultProfileDesktopIsCheckedWhenNoProfileIsActive() {
    StandardEnvironment environment = env();
    environment.setDefaultProfiles("desktop");
    commandLine(environment, "--server.address=192.0.2.1");

    assertThat(refusal(environment)).contains("server.address=192.0.2.1 (명령행 인자)");
  }

  /** 활성 프로파일이 있으면 기본 프로파일(desktop)은 보지 않는다. 모드 프로파일이 없는 조합은 실행 모드 판단이 거부한다(전과 같다). */
  @Test
  void anActiveProfileListWithoutDesktopIsNotChecked() {
    StandardEnvironment environment = env();
    environment.setDefaultProfiles("desktop");
    environment.setActiveProfiles("dev");
    commandLine(environment, "--server.address=192.0.2.1");

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  /** server 프로파일은 그대로다: 0.0.0.0 (application-server.yml 과 같은 값)도, 주소가 없는 것도 받는다. */
  @Test
  void theServerProfileIsUnchanged() {
    StandardEnvironment wide = env();
    wide.setActiveProfiles("server");
    commandLine(wide, "--server.address=0.0.0.0");
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(wide));

    StandardEnvironment missing = env();
    missing.setActiveProfiles("server");
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(missing));
  }

  @Test
  void theShippedServerProfileFileWithItsWideAddressPasses() {
    StandardEnvironment environment = env();
    environment.setActiveProfiles("server");
    ConfigDataEnvironmentPostProcessor.applyTo(environment);
    assertThat(environment.getProperty("server.address")).isEqualTo("0.0.0.0");

    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(environment));
  }

  /** 프로파일 파일의 값은 파일과 줄로 말한다. 기본 프로파일 desktop 은 클래스패스의 application.yml 이 정한다. */
  @Test
  void anAddressFromADesktopProfileFileIsRefusedNamingTheFile() throws IOException {
    StandardEnvironment environment =
        configFile("application-desktop.yml", "server:\n  address: 192.0.2.1\n");
    assertThat(environment.getDefaultProfiles()).containsExactly("desktop");

    assertThat(refusal(environment))
        .containsPattern(
            "server\\.address=192\\.0\\.2\\.1 \\(설정 파일 [^)]*application-desktop\\.yml[^)]*\\)"
                + NOT_ACCEPTED_IN_DESKTOP.replace("(", "\\("));
  }

  /** 값과 출처는 Boot 가 쓰는 소스(앞이 우선)에서 가져온다. */
  @Test
  void theSourceThatWinsIsTheOneChecked() {
    StandardEnvironment loopbackWins = desktop("--server.address=127.0.0.1");
    variables(loopbackWins, Map.of("SERVER_ADDRESS", "192.0.2.1"));
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(loopbackWins));

    StandardEnvironment variableWins = env();
    variableWins.setActiveProfiles("desktop");
    variables(variableWins, Map.of("SERVER_ADDRESS", "192.0.2.1"));
    variableWins
        .getPropertySources()
        .addLast(new MapPropertySource("fallback", Map.of("server.address", "127.0.0.1")));
    assertThat(refusal(variableWins))
        .contains("server.address=192.0.2.1 (OS 환경변수 SERVER_ADDRESS)" + NOT_ACCEPTED_IN_DESKTOP);
  }

  /**
   * desktop 과 server 를 함께 켜면(잘못된 조합) desktop 이 켜져 있으므로 이 규칙이 본다. 뒤에 적은 프로파일 파일의 값이 이긴다: server 가 뒤면
   * 그 파일의 0.0.0.0 을 여기서 거부하고, desktop 이 뒤면 127.0.0.1 이라 통과하며 실행 모드 판단이 컨텍스트에서 거부한다(전과 같다).
   */
  @Test
  void desktopTogetherWithServerIsCheckedWithTheAddressThatWins() {
    StandardEnvironment serverLast = env();
    serverLast.setActiveProfiles("desktop", "server");
    ConfigDataEnvironmentPostProcessor.applyTo(serverLast);
    assertThat(refusal(serverLast))
        .containsPattern(
            "server\\.address=0\\.0\\.0\\.0 \\(설정 파일 [^)]*application-server\\.yml[^)]*\\)");

    StandardEnvironment desktopLast = env();
    desktopLast.setActiveProfiles("server", "desktop");
    ConfigDataEnvironmentPostProcessor.applyTo(desktopLast);
    assertThat(desktopLast.getProperty("server.address")).isEqualTo("127.0.0.1");
    assertThatNoException().isThrownBy(() -> StartupConfigurationGuard.check(desktopLast));
  }

  /** 바인딩 주소 문장은 다른 규칙의 문장 뒤에 한 번 온다. 다른 규칙의 값은 여전히 메시지에 없다. */
  @Test
  void theBindAddressSentenceComesAfterTheOtherRules() {
    StandardEnvironment environment =
        desktop("--server.address=192.0.2.1", "--spring.datasource.url=" + MARKER);

    String message = refusal(environment);

    int url = message.indexOf("spring.datasource.url (명령행 인자) 는");
    int address = message.indexOf("server.address=192.0.2.1 (명령행 인자)" + NOT_ACCEPTED_IN_DESKTOP);
    assertThat(url).isPositive();
    assertThat(address).isGreaterThan(url);
    assertThat(message).containsOnlyOnce("server.address").doesNotContain(MARKER);
  }

  @Test
  void desktopInEffectLooksAtActiveProfilesThenDefaultProfiles() {
    StandardEnvironment none = env();
    assertThat(DesktopBindAddressRule.desktopInEffect(none)).as("기본 프로파일 default").isFalse();

    StandardEnvironment byDefault = env();
    byDefault.setDefaultProfiles("desktop");
    assertThat(DesktopBindAddressRule.desktopInEffect(byDefault)).isTrue();

    StandardEnvironment active = env();
    active.setActiveProfiles("server", "desktop");
    assertThat(DesktopBindAddressRule.desktopInEffect(active)).isTrue();

    StandardEnvironment caseMatters = env();
    caseMatters.setActiveProfiles("Desktop");
    assertThat(DesktopBindAddressRule.desktopInEffect(caseMatters))
        .as("프로파일 이름은 대소문자를 구분한다 (RuntimeMode.findById 와 같다)")
        .isFalse();
  }

  // ---- 도우미 ----

  /** desktop 프로파일을 켜고 명령행 인자를 넣은 환경 (설정 파일은 읽지 않는다). */
  private static StandardEnvironment desktop(String... args) {
    StandardEnvironment environment = env();
    environment.setActiveProfiles("desktop");
    commandLine(environment, args);
    return environment;
  }

  private static void assertConnectionRefusal(String message, String key, String source) {
    assertThat(message)
        .contains(key + " (" + source + ") 는 런타임이 쓰지 않는 Metadata 저장소 접속 설정이다.")
        .contains("QUERYHUB_DATA_DIR 또는 queryhub.data-dir")
        .contains("이 설정을 지워라.")
        .doesNotContain(MARKER);
  }

  /** 거부 메시지. IllegalStateException 하나이고 원인이 없으며 값의 표지가 없다. */
  private static String refusal(StandardEnvironment environment) {
    Throwable failure = catchThrowable(() -> StartupConfigurationGuard.check(environment));
    assertThat(failure).isInstanceOf(IllegalStateException.class);
    assertThat(failure.getCause()).isNull();
    String message = failure.getMessage();
    assertThat(message)
        .startsWith(StartupConfigurationGuard.HEADER)
        .doesNotContain(MARKER)
        .doesNotContain(MARKER.toUpperCase(Locale.ROOT));
    return message;
  }

  /** OS 환경과 시스템 속성을 빈 것으로 바꾼 환경 (실제 OS 환경의 영향을 받지 않는다). */
  private static StandardEnvironment env() {
    StandardEnvironment environment = new StandardEnvironment();
    MutablePropertySources sources = environment.getPropertySources();
    sources.replace(
        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
        new SystemEnvironmentPropertySource(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new LinkedHashMap<>()));
    sources.replace(
        StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
        new MapPropertySource(
            StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, new HashMap<>()));
    return environment;
  }

  private static void commandLine(StandardEnvironment environment, String... args) {
    environment.getPropertySources().addFirst(new SimpleCommandLinePropertySource(args));
  }

  private static void systemProperties(
      StandardEnvironment environment, Map<String, Object> values) {
    environment
        .getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
            new MapPropertySource(
                StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, new HashMap<>(values)));
  }

  /** OS 환경변수를 바꾸고 Boot 처럼 출처(변수 이름)를 아는 소스로 바꾼다. */
  private static void variables(StandardEnvironment environment, Map<String, Object> values) {
    environment
        .getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new LinkedHashMap<>(values)));
    new SystemEnvironmentPropertySourceEnvironmentPostProcessor()
        .postProcessEnvironment(environment, new SpringApplication());
  }

  /**
   * 임시 디렉터리의 설정 파일 하나를 Boot 의 설정 파일 처리기로 읽은 환경. 위치(spring.config.additional-location)는 시스템 속성으로 준다.
   * 기본 프로파일은 application.yml 의 desktop 이다.
   */
  private StandardEnvironment configFile(String file, String content) throws IOException {
    Path config = Files.createDirectories(dir.resolve("config"));
    Files.writeString(config.resolve(file), content, StandardCharsets.UTF_8);
    StandardEnvironment environment = env();
    systemProperties(
        environment, Map.of("spring.config.additional-location", "file:" + config + "/"));
    ConfigDataEnvironmentPostProcessor.applyTo(environment);
    return environment;
  }

  /** 키 목록을 내지 않는 소스 (EnumerablePropertySource 가 아니다). */
  private static final class NonIterableSource extends PropertySource<Map<String, Object>> {

    NonIterableSource(Map<String, Object> values) {
      super("non-iterable", values);
    }

    @Override
    public @Nullable Object getProperty(String name) {
      return getSource().get(name);
    }
  }
}
