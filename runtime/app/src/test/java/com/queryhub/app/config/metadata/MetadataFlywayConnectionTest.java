package com.queryhub.app.config.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.app.support.TestSqlite;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

/**
 * R10, P1-06 AC13 (단위): Flyway 는 spring.flyway.url·user·password 가 어느 속성 소스에 있든 주 DataSource(Hikari
 * 풀)로 마이그레이션한다(ADR-012). {@link MetadataFlywayConnectionDetails} 빈이 Boot 의
 * PropertiesFlywayConnectionDetails 를 이기기 때문이다.
 *
 * <p>P1-12e 부터 이 설정들은 앞의 두 방어선이 거부한다: 기동 설정 검사(P0B-R15, E2)와, 풀을 쓰기 전에 지금의 환경을 다시 보는 풀 검사(리뷰 A-R1
 * (b), MetadataPoolCheck). ApplicationContextRunner 는 기동 설정 검사를 돌리지 않지만 풀 검사는 돈다. 그래서 이 클래스는 두 가지를
 * 본다.
 *
 * <ul>
 *   <li>Metadata 저장소 자동 구성 전체(실제 SQLite 저장소, 임시 데이터 디렉터리): 다섯 종류의 소스 모두에서 풀 검사가 Flyway 가 풀을 쓰기 전에
 *       거부한다.
 *   <li>접속 정보 빈 둘만 둔 컨텍스트(풀 검사 없음): 세 번째 방어선인 Flyway 접속 정보 빈은 그 설정이 있어도 Flyway 를 주 풀로 마이그레이션하게 한다.
 * </ul>
 *
 * <p>마이그레이션 전략은 아무것도 하지 않는 것으로 바꾸고 Boot 가 만든 Flyway 의 DataSource 를 본다. spring.flyway.url 이 가리키는 다른
 * SQLite 파일은 생기지 않는다. 자동 구성은 일부러 Flyway 를 맨 앞에 적는다. 순서는 Boot 의 정렬(before/after)이 정한다.
 */
class MetadataFlywayConnectionTest {

  private static final String PASSWORD_MARKER = "secret-marker-flyway-3d8a51";

  private static final String FLYWAY_USER = "migrator";

  @TempDir private Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    TestSqlite.loadNativeOnce();
  }

  /** 검사한 저장소와 다른 SQLite 파일. 생기면 안 된다. */
  private String flywayUrl() {
    return "jdbc:sqlite:" + tmp.resolve("other.db") + "?journal_mode=DELETE";
  }

  private Path dataDir() {
    return tmp.resolve("data");
  }

  /** Metadata 저장소 자동 구성 전체. Flyway 는 스스로 마이그레이션한다(마이그레이션 전략 없음). */
  private ApplicationContextRunner runner() {
    return new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                FlywayAutoConfiguration.class,
                JdbcClientAutoConfiguration.class,
                JdbcTemplateAutoConfiguration.class,
                DataSourceAutoConfiguration.class,
                MetadataDatabaseAutoConfiguration.class))
        .withBean(Clock.class, Clock::systemUTC)
        .withPropertyValues("queryhub.data-dir=" + dataDir());
  }

  /** 주 풀의 URL: 검사한 저장소와 런타임이 정하는 SQLite 설정 (StoreLayout). */
  private String storeUrl() {
    return "jdbc:sqlite:"
        + dataDir().resolve("queryhub.db")
        + "?journal_mode=WAL&synchronous=FULL&foreign_keys=true&secure_delete=true"
        + "&temp_store=MEMORY&busy_timeout=5000&transaction_mode=IMMEDIATE&open_mode=2";
  }

  /**
   * P1-12e (리뷰 A-R1 (b)): 기동 설정 검사가 돌지 않는 컨텍스트에서도 풀 검사가 풀을 쓰기 전에 지금의 환경을 다시 보아, 어느 소스의
   * spring.flyway.url·user·password 든 이름과 출처로 거부한다. 값은 메시지에 없다. Flyway 는 마이그레이션하지 않고 다른 파일도 생기지
   * 않는다. 저장소는 풀보다 먼저 열렸다가 닫힌다.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "commandLineArgs",
        "systemProperties",
        "commandLineJson",
        "systemEnvironment",
        "configFile"
      })
  void thePoolCheckRefusesTheFlywayKeysBeforeFlywayUsesThePool(String source) throws SQLException {
    String flywayUrl = flywayUrl();
    runner()
        .withInitializer(context -> addFlywayKeys(context, source, flywayUrl))
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(context.getStartupFailure())
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageStartingWith("Metadata 풀을 쓰기 전에 기동 설정을 다시 보니 받지 않는 설정이 있어")
                  .hasMessageContaining("spring.flyway.password (")
                  .hasMessageContaining("spring.flyway.url (")
                  .hasMessageContaining("spring.flyway.user (")
                  .hasMessageContaining("는 런타임이 쓰지 않는 Metadata 저장소 접속 설정이다.")
                  .hasMessageNotContaining(PASSWORD_MARKER)
                  .hasMessageNotContaining(flywayUrl);
            });
    assertThat(tmp.resolve("other.db")).as("Flyway 의 URL 이 가리키는 파일은 생기지 않는다").doesNotExist();
    // P1-12e 리뷰 B2-R5: tables() 의 연결은 없는 파일을 새로 만들므로, 저장소 파일이 있는지 먼저 본다(없으면 아래 단언이 헛되이 통과한다).
    assertThat(Files.isRegularFile(dataDir().resolve("queryhub.db")))
        .as("저장소는 풀보다 먼저 열렸다")
        .isTrue();
    assertThat(tables(dataDir().resolve("queryhub.db")))
        .as("Flyway 는 마이그레이션하지 않았다")
        .doesNotContain("flyway_schema_history", "app_setting");
  }

  /**
   * 세 번째 방어선 (ADR-012): 접속 정보 빈 둘(검사한 저장소 URL 의 주 풀, Flyway 접속 정보)만 두고 풀 검사는 두지 않는다. 그 설정이 어느 소스에
   * 있어도 Boot 의 PropertiesFlywayConnectionDetails 는 만들어지지 않고 Flyway 는 주 풀로 마이그레이션한다. 아래 대조 테스트와 짝이다.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "commandLineArgs",
        "systemProperties",
        "commandLineJson",
        "systemEnvironment",
        "configFile"
      })
  void withTheBeanFlywayMigratesThroughTheMainDataSourceWhateverTheFlywayKeysSay(String source) {
    String flywayUrl = flywayUrl();
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(FlywayAutoConfiguration.class, DataSourceAutoConfiguration.class))
        .withBean(
            "metadataJdbcConnectionDetails",
            JdbcConnectionDetails.class,
            () -> new MetadataJdbcConnectionDetails(storeUrl()))
        .withBean(
            "metadataFlywayConnectionDetails",
            FlywayConnectionDetails.class,
            MetadataFlywayConnectionDetails::new)
        .withBean(FlywayMigrationStrategy.class, () -> flyway -> {})
        .withInitializer(context -> addFlywayKeys(context, source, flywayUrl))
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getEnvironment().getProperty("spring.flyway.url"))
                  .as("Boot 는 %s 의 spring.flyway.url 을 본다", source)
                  .isEqualTo(flywayUrl);
              assertThat(context.getEnvironment().getProperty("spring.flyway.user"))
                  .isEqualTo(FLYWAY_USER);

              assertThat(context.getBeanNamesForType(FlywayConnectionDetails.class))
                  .as("Boot 의 PropertiesFlywayConnectionDetails 는 만들어지지 않는다")
                  .containsExactly("metadataFlywayConnectionDetails");
              FlywayConnectionDetails details = context.getBean(FlywayConnectionDetails.class);
              assertThat(details).isInstanceOf(MetadataFlywayConnectionDetails.class);
              assertThat(details.getJdbcUrl()).isNull();
              assertThat(details.getUsername()).isNull();
              assertThat(details.getPassword()).isNull();
              assertThat(details.getDriverClassName()).isNull();

              DataSource main = context.getBean(DataSource.class);
              assertThat(main.getClass().getName()).isEqualTo("com.zaxxer.hikari.HikariDataSource");
              assertThat((String) new BeanWrapperImpl(main).getPropertyValue("jdbcUrl"))
                  .as("주 풀은 저장소의 URL 로 만들어진다")
                  .isEqualTo(storeUrl());
              assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource())
                  .as("Flyway 는 주 풀로 마이그레이션한다")
                  .isSameAs(main);
            });
    assertThat(tmp.resolve("other.db")).as("Flyway 의 URL 이 가리키는 파일은 생기지 않는다").doesNotExist();
  }

  /**
   * 대조: 그 설정이 없으면 자동 구성 전체가 풀 검사를 지나 검사한 저장소의 주 풀로 마이그레이션한다. 자동 구성 전체는 세 번째 방어선인 ADR-012 의 Flyway
   * 접속 정보 빈도 등록한다(P1-12e 리뷰 A2-R1: 그 빈의 메서드를 지우면 이 시험이 실패한다).
   */
  @Test
  void withoutTheFlywayKeysTheFullAutoConfigurationMigratesTheCheckedStore() throws SQLException {
    runner()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBeanNamesForType(FlywayConnectionDetails.class))
                  .as("자동 구성의 ADR-012 고정 빈 하나뿐이다")
                  .containsExactly("metadataFlywayConnectionDetails");
              assertThat(context.getBean(FlywayConnectionDetails.class))
                  .isInstanceOf(MetadataFlywayConnectionDetails.class);
              DataSource main = context.getBean(DataSource.class);
              assertThat((String) new BeanWrapperImpl(main).getPropertyValue("jdbcUrl"))
                  .isEqualTo(storeUrl());
              assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource())
                  .isSameAs(main);
            });
    assertThat(Files.isRegularFile(dataDir().resolve("queryhub.db"))).isTrue();
    assertThat(tables(dataDir().resolve("queryhub.db"))).contains("flyway_schema_history");
  }

  private static List<String> tables(Path db) throws SQLException {
    List<String> tables = new ArrayList<>();
    try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + db);
        Statement statement = connection.createStatement();
        ResultSet rs =
            statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }
    return tables;
  }

  /** 대조: 이 빈이 없으면 Boot 는 spring.flyway.url 로 따로 DataSource 를 만든다. 위 테스트가 그 차이를 잡는다는 증거다. */
  @Test
  void withoutTheBeanBootMigratesThroughASeparateDataSource() {
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(FlywayAutoConfiguration.class, DataSourceAutoConfiguration.class))
        .withBean(FlywayMigrationStrategy.class, () -> flyway -> {})
        .withPropertyValues(
            "spring.datasource.url=jdbc:sqlite:" + tmp.resolve("main.db"),
            "spring.flyway.url=" + flywayUrl(),
            "spring.flyway.user=" + FLYWAY_USER)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(FlywayConnectionDetails.class))
                  .isNotInstanceOf(MetadataFlywayConnectionDetails.class);
              DataSource migration =
                  context.getBean(Flyway.class).getConfiguration().getDataSource();
              assertThat(migration)
                  .isNotSameAs(context.getBean(DataSource.class))
                  .isInstanceOf(SimpleDriverDataSource.class);
              assertThat(((SimpleDriverDataSource) migration).getUrl()).isEqualTo(flywayUrl());
            });
  }

  /**
   * spring.flyway.url·user·password 를 주어진 종류의 속성 소스에 넣는다. 실제 JVM 시스템 속성과 환경변수는 건드리지 않고 그 자리의 소스를
   * 바꾼다.
   */
  private static void addFlywayKeys(
      ConfigurableApplicationContext context, String source, String flywayUrl) {
    ConfigurableEnvironment environment = context.getEnvironment();
    MutablePropertySources sources = environment.getPropertySources();
    Map<String, Object> keys =
        Map.of(
            "spring.flyway.url", flywayUrl,
            "spring.flyway.user", FLYWAY_USER,
            "spring.flyway.password", PASSWORD_MARKER);
    switch (source) {
      case "commandLineArgs" ->
          sources.addFirst(
              new SimpleCommandLinePropertySource(
                  "--spring.flyway.url=" + flywayUrl,
                  "--spring.flyway.user=" + FLYWAY_USER,
                  "--spring.flyway.password=" + PASSWORD_MARKER));
      case "systemProperties" ->
          sources.replace(
              StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
              new MapPropertySource(
                  StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, keys));
      case "commandLineJson" -> {
        String json =
            "{\"spring\":{\"flyway\":{\"url\":\""
                + flywayUrl
                + "\",\"user\":\""
                + FLYWAY_USER
                + "\",\"password\":\""
                + PASSWORD_MARKER
                + "\"}}}";
        sources.addFirst(new SimpleCommandLinePropertySource("--spring.application.json=" + json));
        ConfigurationPropertySources.attach(environment);
        new SpringApplicationJsonEnvironmentPostProcessor()
            .postProcessEnvironment(environment, new SpringApplication());
        assertThat(sources.contains("spring.application.json")).isTrue();
      }
      case "systemEnvironment" ->
          sources.replace(
              StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
              new SystemEnvironmentPropertySource(
                  StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                  Map.of(
                      "SPRING_FLYWAY_URL", flywayUrl,
                      "SPRING_FLYWAY_USER", FLYWAY_USER,
                      "SPRING_FLYWAY_PASSWORD", PASSWORD_MARKER)));
      case "configFile" ->
          sources.addLast(
              new MapPropertySource(
                  "Config resource 'class path resource [application.yml]' via location"
                      + " 'optional:classpath:/'",
                  keys));
      default -> throw new IllegalArgumentException(source);
    }
  }
}
