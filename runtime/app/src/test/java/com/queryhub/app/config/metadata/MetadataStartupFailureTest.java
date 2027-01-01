package com.queryhub.app.config.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.adapter.metadata.store.MetadataStoreException;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.store.StorePragmas;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

/**
 * P1-06 AC5, AC9, AC11, AC14 (단위, Docker 없이): Metadata 저장소(SQLite) 문제는 기동을 웹 서버가 포트를 열기 전에 멈춘다.
 *
 * <ul>
 *   <li>데이터 디렉터리가 없거나(빈 값, 상대 경로, '?') 잘못되면 desktop 과 server 프로파일 모두 실패하고 메시지가 QUERYHUB_DATA_DIR 와
 *       queryhub.data-dir 를 말한다. 일반 초기화와 lazy 초기화 모두 확인한다.
 *   <li>같은 데이터 디렉터리의 두 번째 런타임은 queryhub.lock 때문에 거부된다. 첫 런타임이 끝나면 다시 뜬다.
 *   <li>SQLite 설정을 data-source-properties 로 바꾸면 거부한다. connection-init-sql 과
 *       spring.datasource.hikari.jdbc-url 은 P1-12e 부터 기동 설정 검사가 저장소를 열기 전에 이름으로 거부한다. Flyway 를 꺼도
 *       나쁜 저장소는 거부된다.
 *   <li>기동 설정 검사 다음의 방어선 (P1-12e 리뷰 A-R1 (b), A-R2, ADR-034 결정 4): 기동 설정 검사 뒤에 들어온 서블릿 컨텍스트 매개변수의
 *       설정은 풀을 쓰기 전의 다시 보기(두 번째 방어선)가, 설정이 아닌 길(코드)로 약해진 풀 연결은 풀 연결 검사(MetadataPoolCheck 의 PRAGMA
 *       검사)가 Flyway 전에 거부한다.
 *   <li>{@code spring.datasource.connection-fetch=lazy} 로 Boot 가 감싼 풀에서도 데이터 소스 속성의 거부와 최대 풀 크기만큼의
 *       연결 검사가 그대로다 (P1-12e 리뷰 A2-R2).
 *   <li>V1 의 체크섬이 다른 저장소는 Flyway 검증이 거부한다.
 * </ul>
 *
 * <p>실제 QueryHubApplication 을 Metadata 저장소 제외 없이 띄운다(servlet, 127.0.0.1, 포트 0). 데이터 디렉터리는 테스트마다 새
 * 임시 디렉터리다(잠금 때문에 컨텍스트마다 따로 둔다). 데이터 디렉터리는 비밀이 아니므로 명령행 인자로 넘긴다. 출력에는 관리자 토큰과 마스터 키가 없어야 한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class MetadataStartupFailureTest {

  @TempDir private Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    TestSqlite.loadNativeOnce();
  }

  @ParameterizedTest(name = "lazy={0} profile={1}")
  @CsvSource({"false, desktop", "true, desktop", "false, server", "true, server"})
  void missingDataDirectoryFailsBeforeTheWebServerStarts(
      boolean lazy, String profile, CapturedOutput output) {
    StartupAttempt attempt = start(lazy, profile, List.of());

    assertThat(attempt.failure()).as("데이터 디렉터리 없이 기동하면 실패해야 한다").isNotNull();
    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(MetadataStoreException.class)
        .hasMessageContaining("QUERYHUB_DATA_DIR")
        .hasMessageContaining("queryhub.data-dir");
    assertThat(attempt.webServerStarted()).as("포트를 열기 전에 실패해야 한다").isFalse();
    assertNoSecretInOutput(output);
  }

  @ParameterizedTest(name = "{0} profile={1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "' '                       | desktop",
        "relative/data             | desktop",
        "relative/data             | server",
        "/tmp/queryhub?mode=ro     | desktop",
        "/tmp/queryhub?mode=ro     | server"
      })
  void invalidDataDirectoryValuesFailBeforeTheWebServerStarts(String value, String profile) {
    StartupAttempt attempt = start(false, profile, List.of("--queryhub.data-dir=" + value));

    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(MetadataStoreException.class)
        .hasMessageContaining("QUERYHUB_DATA_DIR")
        .hasMessageContaining("queryhub.data-dir");
    assertThat(attempt.webServerStarted()).isFalse();
  }

  @Test
  void secondRuntimeOnTheSameDataDirectoryIsRefusedUntilTheFirstStops(CapturedOutput output) {
    Path dataDir = tmp.resolve("data");

    try (ConfigurableApplicationContext first = run(dataDir)) {
      assertThat(first.isActive()).isTrue();

      StartupAttempt second = start(false, "desktop", dataDirArgs(dataDir));

      assertThat(second.failure())
          .rootCause()
          .isInstanceOf(MetadataStoreException.class)
          .hasMessageContaining(dataDir.toString())
          .hasMessageContaining("queryhub.lock");
      assertThat(second.webServerStarted()).isFalse();
      assertThat(first.isActive()).as("거부된 두 번째 런타임이 첫 런타임을 건드리지 않는다").isTrue();
    }

    try (ConfigurableApplicationContext third = run(dataDir)) {
      assertThat(third.isActive()).as("첫 런타임이 끝나면 같은 디렉터리로 다시 뜬다").isTrue();
    }
    assertNoSecretInOutput(output);
  }

  /** P1-07: 거부 메시지는 런타임이 정하는 설정을 모두(open_mode 포함) 이름으로만 든다. 넘긴 값은 메시지에 없다. */
  private static final String MANAGED_KEY_LIST =
      "(런타임이 정하는 설정: journal_mode, synchronous, foreign_keys, secure_delete, temp_store,"
          + " busy_timeout, transaction_mode, open_mode)";

  /** P1-12e 리뷰 A2-R2: Boot 가 dataSource 빈을 LazyConnectionDataSourceProxy 로 감싸게 하는 설정. */
  private static final String LAZY_CONNECTION_FETCH = "--spring.datasource.connection-fetch=lazy";

  @Test
  void managedKeyListInTheRefusalMessageIsTheManagedKeySet() {
    assertThat(MANAGED_KEY_LIST)
        .isEqualTo("(런타임이 정하는 설정: " + String.join(", ", StorePragmas.MANAGED_KEYS) + ")");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "journal_mode=DELETE",
        "synchronous=OFF",
        "secure_delete=false",
        "temp_store=FILE",
        // 드라이버는 이 표기를 모르지만, 이름 비교는 대소문자와 '-', '.' 를 가리지 않는다.
        "Temp-Store=DEFAULT",
        "busy_timeout=0"
      })
  void dataSourcePropertiesThatChangeTheStoreSettingsAreRefused(String setting) {
    String key = setting.substring(0, setting.indexOf('='));
    Path dataDir = tmp.resolve("data");

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            withDataDir(dataDir, "--spring.datasource.hikari.data-source-properties." + setting));

    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.datasource.hikari.data-source-properties." + key)
        .hasMessageContaining("런타임이 정하는 값")
        .hasMessageContaining(MANAGED_KEY_LIST)
        .hasMessageNotContaining(setting);
    assertThat(attempt.webServerStarted()).isFalse();
  }

  /**
   * P1-07 AC6 (리뷰 N5): 런타임 URL 의 open_mode=2 는 DB 파일을 만들지 않는다. sqlite-jdbc 는 연결 속성을 URL 의 같은 이름보다
   * 앞세우므로 data-source-properties 의 open_mode(예: 6 = 읽기·쓰기·만들기)는 이름만으로 거부한다.
   */
  @Test
  void dataSourcePropertyOpenModeIsRefusedBecauseTheRuntimeOpensWithoutCreate() {
    Path dataDir = tmp.resolve("data");

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            withDataDir(dataDir, "--spring.datasource.hikari.data-source-properties.open_mode=6"));

    assertThat(attempt.failure()).as("open_mode 를 바꾸면 기동할 수 없다").isNotNull();
    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.datasource.hikari.data-source-properties.open_mode")
        .hasMessageContaining("런타임이 정하는 값")
        .hasMessageContaining(MANAGED_KEY_LIST)
        .hasMessageNotContaining("open_mode=6");
    assertThat(attempt.webServerStarted()).isFalse();
  }

  /**
   * P1-12e (P0B-H1, 사람의 결정 E3 「허용 목록 (권장)」): connection-init-sql 은 허용 목록 밖의 Hikari 설정이라 기동 설정
   * 검사(StartupConfigurationGuard)가 이름으로 거부한다. 저장소를 열기 전이라 데이터 디렉터리도 생기지 않는다. Flyway 설정과 상관없다. 풀 연결의
   * PRAGMA 가 다른 길로 약해지는 경우는 풀 연결 검사(MetadataPoolCheck 의 PRAGMA 검사)가 잡는다
   * (MetadataPoolConnectionCheckTest).
   */
  @ParameterizedTest(name = "flyway.enabled={0}")
  @ValueSource(booleans = {true, false})
  void connectionInitSqlIsRefusedByNameBeforeTheStoreIsOpened(boolean flywayEnabled) {
    Path dataDir = tmp.resolve("data");

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            withDataDir(
                dataDir,
                "--spring.datasource.hikari.connection-init-sql=PRAGMA synchronous=OFF",
                "--spring.flyway.enabled=" + flywayEnabled));

    assertThat(attempt.failure())
        .isInstanceOf(IllegalStateException.class)
        .hasNoCause()
        .hasMessageContaining(
            "spring.datasource.hikari.connection-init-sql (명령행 인자) 는 허용하지 않는 Metadata 풀 설정이다")
        .hasMessageNotContaining("synchronous=OFF");
    assertThat(attempt.webServerStarted()).isFalse();
    assertThat(dataDir).as("저장소를 열기 전에 거부한다").doesNotExist();
  }

  /**
   * R3(a), P1-12e (P0B-H1): spring.datasource.hikari.jdbc-url 은 기동 설정 검사가 이름으로 거부한다. 그 URL 이 가리키는
   * 다른 SQLite 파일도, 검사할 저장소도 생기지 않는다. 다른 길로 풀이 다른 파일을 열게 되는 경우는 풀 연결 검사(MetadataPoolCheck 의 PRAGMA
   * database_list 검사)가 잡는다 (MetadataPoolConnectionCheckTest).
   */
  @Test
  void hikariJdbcUrlPointingAtAnotherSqliteFileIsRefusedByNameAndCreatesNoFile() {
    Path dataDir = tmp.resolve("data");
    Path other = tmp.resolve("other.db");
    String otherUrl = "jdbc:sqlite:" + other + "?" + StoreLayout.URL_OPTIONS;

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            withDataDir(dataDir, "--spring.datasource.hikari.jdbc-url=" + otherUrl));

    assertThat(attempt.failure())
        .isInstanceOf(IllegalStateException.class)
        .hasNoCause()
        .hasMessageContaining(
            "spring.datasource.hikari.jdbc-url (명령행 인자) 는 허용하지 않는 Metadata 풀 설정이다")
        .hasMessageNotContaining(otherUrl)
        .hasMessageNotContaining("other.db");
    assertThat(attempt.webServerStarted()).isFalse();
    assertThat(other).as("다른 파일을 만들지 않는다").doesNotExist();
    assertThat(dataDir).as("저장소를 열기 전에 거부한다").doesNotExist();
  }

  /**
   * P1-12e 리뷰 A-R2: 풀 연결 검사(MetadataPoolCheck 의 PRAGMA 검사)를 실제 기동으로 본다. 테스트 BeanPostProcessor 가 설정이
   * 아닌 길(코드)로 dataSource 빈의 connection-init-sql 을 PRAGMA synchronous=OFF 로 바꾼다. 환경에는 그 설정이 없으므로 기동
   * 설정 검사와 풀 검사의 설정 재검사는 지나가고, 풀 연결 검사가 Flyway 전에 약해진 연결을 거부한다. 마이그레이션은 하지 않는다.
   */
  @ParameterizedTest(name = "flyway.enabled={0}")
  @ValueSource(booleans = {true, false})
  void aPoolWeakenedOutsideTheSettingsIsRefusedOnItsConnectionsBeforeFlyway(boolean flywayEnabled)
      throws Exception {
    Path dataDir = tmp.resolve("data");
    BeanPostProcessor weakenThePool =
        new BeanPostProcessor() {
          @Override
          public Object postProcessBeforeInitialization(Object bean, String beanName) {
            if ("dataSource".equals(beanName) && bean instanceof HikariDataSource pool) {
              pool.setConnectionInitSql("PRAGMA synchronous=OFF");
            }
            return bean;
          }
        };

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            withDataDir(dataDir, "--spring.flyway.enabled=" + flywayEnabled),
            context -> context.getBeanFactory().addBeanPostProcessor(weakenThePool));

    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(MetadataStoreException.class)
        .hasMessageContaining("풀 연결 1/4 (Flyway 전)")
        .hasMessageContaining("synchronous=0");
    assertThat(attempt.webServerStarted()).isFalse();
    assertStoreFileExists(dataDir);
    assertThat(tables(dataDir)).as("약해진 연결로는 마이그레이션하지 않는다").doesNotContain("app_setting");
  }

  /**
   * P1-12e 리뷰 A2-R2: {@code spring.datasource.connection-fetch=lazy} 면 Boot 가 dataSource 빈을
   * LazyConnectionDataSourceProxy 로 감싸고, 풀 검사는 감싼 것을 받는다. 데이터 소스 속성으로 넘긴 SQLite 설정은 그래도 이름으로
   * 거부된다(고치기 전에는 이 거부를 건너뛰고 연결 하나의 PRAGMA 검사가 「풀 연결 1/1」로 잡았다).
   */
  @Test
  void withLazyConnectionFetchManagedDataSourcePropertiesAreStillRefusedByName() {
    Path dataDir = tmp.resolve("data");

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            withDataDir(
                dataDir,
                LAZY_CONNECTION_FETCH,
                "--spring.datasource.hikari.data-source-properties.journal_mode=OFF"));

    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("spring.datasource.hikari.data-source-properties.journal_mode")
        .hasMessageContaining("런타임이 정하는 값")
        .hasMessageContaining(MANAGED_KEY_LIST)
        .hasMessageNotContaining("journal_mode=OFF");
    assertThat(attempt.webServerStarted()).isFalse();
  }

  /**
   * P1-12e 리뷰 A2-R2: 감싼 풀에서도 풀 연결 검사는 최대 풀 크기(desktop 4)만큼 본다. 설정 밖의 길로 약해진 풀은 Flyway 전에 「풀 연결
   * 1/4」로 거부되고(고치기 전에는 1/1), 약해지지 않은 풀은 기동하며 Flyway 뒤의 검사가 연결 4 개를 확인했다고 남긴다.
   */
  @Test
  void withLazyConnectionFetchThePoolCheckStillBorrowsTheMaximumPoolSize(CapturedOutput output)
      throws Exception {
    Path weakDataDir = tmp.resolve("weak");
    BeanPostProcessor weakenThePool =
        new BeanPostProcessor() {
          @Override
          public Object postProcessBeforeInitialization(Object bean, String beanName) {
            if ("dataSource".equals(beanName) && bean instanceof HikariDataSource pool) {
              pool.setConnectionInitSql("PRAGMA synchronous=OFF");
            }
            return bean;
          }
        };

    StartupAttempt weak =
        start(
            false,
            "desktop",
            withDataDir(weakDataDir, LAZY_CONNECTION_FETCH),
            context -> context.getBeanFactory().addBeanPostProcessor(weakenThePool));

    assertThat(weak.failure())
        .rootCause()
        .isInstanceOf(MetadataStoreException.class)
        .hasMessageContaining("풀 연결 1/4 (Flyway 전)")
        .hasMessageContaining("synchronous=0");
    assertThat(weak.webServerStarted()).isFalse();

    Path dataDir = tmp.resolve("data");
    try (ConfigurableApplicationContext context =
        application(false, "desktop", new AtomicBoolean())
            .run(arguments(withDataDir(dataDir, LAZY_CONNECTION_FETCH)))) {
      assertThat(context.getBean("dataSource"))
          .as("Boot 가 dataSource 를 감쌌다")
          .isInstanceOf(LazyConnectionDataSourceProxy.class);
      assertThat(output.getAll())
          .contains("Metadata 저장소 풀 연결 4 개의 SQLite 설정(PRAGMA)을 확인했다")
          .doesNotContain("Metadata 저장소 풀 연결 1 개의 SQLite 설정(PRAGMA)을 확인했다");
    }
    assertNoSecretInOutput(output);
  }

  /**
   * P1-12e 리뷰 A-R1 (b): 기동 설정 검사 뒤에 환경에 들어오는 서블릿 컨텍스트 매개변수(servletContextInitParams)의 Hikari·접속 설정은
   * 풀 검사가 풀을 쓰기 전에 거부한다. 운영자의 길(server.servlet.context-parameters)은 기동 설정 검사가 먼저 막으므로, 여기서는 코드의
   * ServletContextInitializer 가 매개변수를 넣는다(Boot 가 그 매개변수로 풀을 묶는 길은 같다). 저장소는 풀보다 먼저 열리지만 마이그레이션은 하지
   * 않고 포트도 열지 않는다. 메시지에 값은 없다.
   */
  @Test
  void settingsThatArriveAsServletContextInitParametersAreRefusedBeforeThePoolIsUsed()
      throws Exception {
    Path dataDir = tmp.resolve("data");
    ServletContextInitializer initParameters =
        servletContext -> {
          servletContext.setInitParameter(
              "spring.datasource.hikari.connection-init-sql", "SELECT qh_marker_fn()");
          servletContext.setInitParameter("spring.flyway.url", "jdbc:sqlite:qh_marker.db");
        };

    StartupAttempt attempt =
        start(
            false,
            "desktop",
            dataDirArgs(dataDir),
            context ->
                context.getBeanFactory().registerSingleton("qhTestInitParameters", initParameters));

    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("Metadata 풀을 쓰기 전에 기동 설정을 다시 보니 받지 않는 설정이 있어")
        .hasMessageContaining(
            "spring.flyway.url (서블릿 컨텍스트 매개변수(servletContextInitParams)) 는 런타임이 쓰지 않는")
        .hasMessageContaining(
            "spring.datasource.hikari.connection-init-sql (서블릿 컨텍스트 매개변수(servletContextInitParams))"
                + " 는 허용하지 않는 Metadata 풀 설정이다")
        .hasMessageNotContaining("qh_marker");
    assertThat(attempt.webServerStarted()).isFalse();
    assertStoreFileExists(dataDir);
    assertThat(tables(dataDir)).as("마이그레이션하지 않았다").doesNotContain("app_setting");
  }

  /** R3(b): Flyway 를 꺼도 저장소 검사는 그대로 돌아 나쁜 저장소는 포트를 열기 전에 거부된다(DATABASE_SUPPORT). */
  @ParameterizedTest(name = "lazy={0}")
  @ValueSource(booleans = {false, true})
  void withFlywayDisabledABadStoreIsStillRefusedBeforeTheWebServerStarts(boolean lazy)
      throws Exception {
    Path dataDir = Files.createDirectory(tmp.resolve("data"));
    Files.setPosixFilePermissions(dataDir, PosixFilePermissions.fromString("rwx------"));
    Path db = dataDir.resolve("queryhub.db");
    Files.writeString(db, "this is a plain text file, not a database\n");
    Files.setPosixFilePermissions(db, PosixFilePermissions.fromString("rw-------"));
    byte[] before = Files.readAllBytes(db);

    StartupAttempt attempt =
        start(lazy, "desktop", withDataDir(dataDir, "--spring.flyway.enabled=false"));

    assertThat(attempt.failure())
        .rootCause()
        .isInstanceOf(MetadataStoreException.class)
        .hasMessageContaining("SQLite DB 파일이 아니다")
        .hasMessageContaining(db.toString());
    assertThat(attempt.webServerStarted()).as("포트를 열기 전에 실패해야 한다").isFalse();
    assertThat(Files.readAllBytes(db)).as("거부한 파일은 그대로다").isEqualTo(before);
  }

  @Test
  void storeWhoseV1ChecksumDiffersIsRefusedByFlywayValidation() throws Exception {
    Path dataDir = tmp.resolve("data");
    try (ConfigurableApplicationContext first = run(dataDir)) {
      assertThat(first.isActive()).isTrue();
    }
    try (Connection connection =
            DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("queryhub.db"));
        Statement statement = connection.createStatement()) {
      assertThat(
              statement.executeUpdate(
                  "UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '1'"))
          .isEqualTo(1);
    }

    StartupAttempt attempt = start(false, "desktop", dataDirArgs(dataDir));

    assertThat(attempt.failure()).as("체크섬이 다른 V1 로는 기동할 수 없다").isNotNull();
    assertThat(causes(attempt.failure()))
        .anySatisfy(
            cause ->
                assertThat(cause.getClass().getName())
                    .isEqualTo("org.flywaydb.core.api.exception.FlywayValidateException"));
    assertThat(String.valueOf(attempt.failure()))
        .as("Flyway 검증 실패")
        .containsIgnoringCase("checksum");
    assertThat(attempt.webServerStarted()).isFalse();
  }

  /**
   * P1-12e 리뷰 B2-R5: {@link #tables} 의 연결은 없는 DB 파일을 새로 만든다. 그 결과에 doesNotContain 을 단언하기 전에 저장소 파일이
   * 있었는지 본다(없으면 그 단언은 헛되이 통과한다).
   */
  private static void assertStoreFileExists(Path dataDir) {
    assertThat(Files.isRegularFile(dataDir.resolve("queryhub.db"))).as("저장소는 풀보다 먼저 열렸다").isTrue();
  }

  private static List<String> tables(Path dataDir) throws Exception {
    List<String> tables = new ArrayList<>();
    try (Connection connection =
            DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("queryhub.db"));
        Statement statement = connection.createStatement();
        var rs = statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }
    return tables;
  }

  private static void assertNoSecretInOutput(CapturedOutput output) {
    assertThat(output.getAll())
        .doesNotContain(TestAdminToken.VALUE)
        .doesNotContainIgnoringCase(TestMasterKey.VALUE);
  }

  private static List<String> dataDirArgs(Path dataDir) {
    return List.of("--queryhub.data-dir=" + dataDir);
  }

  private static List<String> withDataDir(Path dataDir, String... extra) {
    List<String> args = new ArrayList<>(dataDirArgs(dataDir));
    args.addAll(List.of(extra));
    return args;
  }

  private static ConfigurableApplicationContext run(Path dataDir) {
    assertThat(Files.exists(dataDir.getParent())).isTrue();
    return application(false, "desktop", new AtomicBoolean()).run(arguments(dataDirArgs(dataDir)));
  }

  private static List<Throwable> causes(@Nullable Throwable failure) {
    List<Throwable> causes = new ArrayList<>();
    for (Throwable cause = failure;
        cause != null && !causes.contains(cause);
        cause = cause.getCause()) {
      causes.add(cause);
    }
    return causes;
  }

  private static SpringApplication application(
      boolean lazy, String profile, AtomicBoolean webServerStarted) {
    ApplicationListener<ApplicationEvent> webServerListener =
        event -> {
          if (event instanceof WebServerInitializedEvent) {
            webServerStarted.set(true);
          }
        };
    return new SpringApplicationBuilder(QueryHubApplication.class)
        .web(WebApplicationType.SERVLET)
        .lazyInitialization(lazy)
        .profiles(profile)
        // 관리자 토큰 검사가 아니라 Metadata 저장소 검사가 기동을 멈추는지 본다.
        .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
        .initializers(TestComponentScanExclusion::register)
        .listeners(webServerListener)
        .build();
  }

  private static String[] arguments(List<String> extraArgs) {
    List<String> args = new ArrayList<>(List.of("--server.address=127.0.0.1", "--server.port=0"));
    args.addAll(extraArgs);
    return args.toArray(String[]::new);
  }

  private static StartupAttempt start(boolean lazy, String profile, List<String> extraArgs) {
    return start(lazy, profile, extraArgs, context -> {});
  }

  /** {@code initializer} 는 컨텍스트를 새로 고치기 전에(기동 설정 검사 뒤에) 돈다. */
  private static StartupAttempt start(
      boolean lazy,
      String profile,
      List<String> extraArgs,
      ApplicationContextInitializer<ConfigurableApplicationContext> initializer) {
    AtomicBoolean webServerStarted = new AtomicBoolean();
    SpringApplication application = application(lazy, profile, webServerStarted);
    application.addInitializers(initializer);
    Throwable failure =
        catchThrowable(
            () -> {
              try (ConfigurableApplicationContext context = application.run(arguments(extraArgs))) {
                assertThat(context.isActive()).isTrue();
              }
            });
    return new StartupAttempt(failure, webServerStarted.get());
  }

  private record StartupAttempt(@Nullable Throwable failure, boolean webServerStarted) {}
}
