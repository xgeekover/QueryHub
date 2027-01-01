package com.queryhub.app.config.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.metadata.store.MetadataStoreException;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.app.support.TestSqlite;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.ServletContextPropertySource;
import org.springframework.web.context.support.StandardServletEnvironment;

/**
 * P1-06 리뷰 R3(a): 풀 연결 검사({@link MetadataDatabaseStartupCheck#verifyPoolConnections})는 PRAGMA 값만이
 * 아니라 각 연결이 연 파일({@code PRAGMA database_list} 의 main)이 검사한 DB 파일인지 본다. 같은 PRAGMA 를 단 URL 로 다른 파일을
 * 열면 PRAGMA 검사로는 잡을 수 없다.
 *
 * <p>P1-12e 리뷰 A-R1 (b): 그 검사를 부르는 빈({@link MetadataPoolCheck})은 먼저 지금의 환경을 기동 설정 검사의 R15·H1 로 다시
 * 본다(풀을 쓰기 전의 다시 보기, ADR-034 결정 4 의 두 번째 방어선). 그 다시 보기와 풀 연결 검사를 실제 기동으로 보는 테스트는
 * MetadataStartupFailureTest 에 있다.
 */
class MetadataPoolConnectionCheckTest {

  @TempDir private Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    TestSqlite.loadNativeOnce();
  }

  @Test
  void poolOnAnotherSqliteFileWithTheRuntimePragmasIsRefused() throws Exception {
    Path checked = checkedDatabase();
    Path other = tmp.resolve("other.db");

    try (HikariDataSource pool = pool("jdbc:sqlite:" + other + "?" + StoreLayout.URL_OPTIONS)) {
      assertThatThrownBy(
              () -> MetadataDatabaseStartupCheck.verifyPoolConnections(pool, checked, "Flyway 전"))
          .isInstanceOf(MetadataStoreException.class)
          .hasMessageContaining("풀 연결 1/2 (Flyway 전)")
          .hasMessageContaining(checked.toRealPath().toString())
          .hasMessageContaining(other.toRealPath().toString())
          .hasMessageContaining("spring.datasource.hikari.jdbc-url");
    }
  }

  @Test
  void inMemoryPoolIsRefused() {
    Path checked = tmp.resolve("data/queryhub.db");

    try (HikariDataSource pool = pool("jdbc:sqlite::memory:?" + StoreLayout.URL_OPTIONS)) {
      assertThatThrownBy(
              () -> MetadataDatabaseStartupCheck.verifyPoolConnections(pool, checked, "Flyway 후"))
          .isInstanceOf(MetadataStoreException.class)
          .hasMessageContaining("풀 연결 1/2 (Flyway 후)")
          .hasMessageContaining("메모리·임시 DB");
    }
  }

  @Test
  void poolOnTheCheckedFileIsAcceptedEvenThroughAnotherSpellingOfItsPath() throws Exception {
    Path checked = checkedDatabase();
    Path alias = Files.createSymbolicLink(tmp.resolve("alias"), checked.getParent());

    try (HikariDataSource direct = pool("jdbc:sqlite:" + checked + "?" + StoreLayout.URL_OPTIONS);
        HikariDataSource viaLink =
            pool("jdbc:sqlite:" + alias.resolve("queryhub.db") + "?" + StoreLayout.URL_OPTIONS)) {
      assertThat(MetadataDatabaseStartupCheck.verifyPoolConnections(direct, checked, "Flyway 전"))
          .isEqualTo(2);
      assertThat(MetadataDatabaseStartupCheck.verifyPoolConnections(viaLink, checked, "Flyway 전"))
          .as("상위 디렉터리의 링크로 쓴 같은 파일은 같은 파일이다")
          .isEqualTo(2);
    }
  }

  /**
   * P1-12e: connection-init-sql 은 기동 설정 검사(StartupConfigurationGuard)가 이름으로 먼저 거부하고, 풀을 쓰기 전의 다시
   * 보기도 거부한다. 다른 길로 풀 연결의 PRAGMA 가 약해져도 풀 연결 검사(MetadataPoolCheck 의 PRAGMA 검사)가 잡는다. 실제 기동으로는
   * MetadataStartupFailureTest 가 본다(리뷰 A-R2).
   */
  @ParameterizedTest
  @CsvSource({
    "synchronous=OFF, synchronous=0",
    "secure_delete=OFF, secure_delete=0",
    // FAST 는 비운 페이지를 덮지 않는다.
    "secure_delete=FAST, secure_delete=2",
    "temp_store=DEFAULT, temp_store=0",
    "temp_store=FILE, temp_store=1"
  })
  void poolConnectionsWhosePragmasWereWeakenedAreRefused(String setting, String reported)
      throws Exception {
    Path checked = checkedDatabase();

    try (HikariDataSource pool = pool("jdbc:sqlite:" + checked + "?" + StoreLayout.URL_OPTIONS)) {
      pool.setConnectionInitSql("PRAGMA " + setting);
      assertThatThrownBy(
              () -> MetadataDatabaseStartupCheck.verifyPoolConnections(pool, checked, "Flyway 전"))
          .isInstanceOf(MetadataStoreException.class)
          .hasMessageContaining("풀 연결 1/2 (Flyway 전)")
          .hasMessageContaining(reported + " (기대 ");
    }
  }

  /**
   * P1-12e 리뷰 A-R1 (b): 풀 검사(MetadataPoolCheck)는 풀을 쓰기 전에 지금의 환경에 기동 설정 검사의 R15·H1 을 다시 적용한다. 기동 설정
   * 검사 뒤에 생긴 서블릿 컨텍스트 매개변수 소스의 키를 이름과 출처로 거부하고, 저장소를 꺼내거나 풀 연결을 빌리기 전에 멈춘다. 이름이 dataSource 가 아닌 빈은
   * 보지 않는다.
   */
  @Test
  void thePoolCheckRefusesSettingsThatArrivedAfterTheStartupGuardBeforeTouchingThePool() {
    StandardEnvironment environment = new StandardEnvironment();
    MockServletContext servletContext = new MockServletContext();
    servletContext.addInitParameter("spring.datasource.hikari.catalog", "marker-c7d2");
    servletContext.addInitParameter("spring.datasource.username", "marker-c7d2");
    environment
        .getPropertySources()
        .addLast(
            new ServletContextPropertySource(
                StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME, servletContext));
    // 저장소 빈이 없는 공급자: 검사가 저장소를 꺼내면 NoSuchBeanDefinitionException 으로 실패한다.
    MetadataPoolCheck check =
        new MetadataPoolCheck(
            new DefaultListableBeanFactory().getBeanProvider(OpenedMetadataStore.class),
            environment);
    Path never = tmp.resolve("never.db");

    try (HikariDataSource pool = pool("jdbc:sqlite:" + never + "?" + StoreLayout.URL_OPTIONS)) {
      assertThatThrownBy(() -> check.postProcessAfterInitialization(pool, "dataSource"))
          .isInstanceOf(IllegalStateException.class)
          .hasNoCause()
          .hasMessageStartingWith("Metadata 풀을 쓰기 전에 기동 설정을 다시 보니 받지 않는 설정이 있어")
          .hasMessageContaining(
              "spring.datasource.username (서블릿 컨텍스트 매개변수(servletContextInitParams)) 는 런타임이 쓰지 않는")
          .hasMessageContaining(
              "spring.datasource.hikari.catalog (서블릿 컨텍스트 매개변수(servletContextInitParams)) 는 허용하지 않는")
          .hasMessageNotContaining("marker-c7d2");
      assertThat(pool.isRunning()).as("풀 연결을 빌리지 않았다").isFalse();
      assertThat(never).as("풀이 DB 파일을 열지 않았다").doesNotExist();

      assertThat(check.postProcessAfterInitialization(pool, "otherDataSource")).isSameAs(pool);
    }
  }

  /**
   * P1-12e 리뷰 A2-R2: {@code spring.datasource.connection-fetch=lazy} 면 Boot 가 dataSource 를
   * LazyConnectionDataSourceProxy 로 감싼 뒤에 두 검사가 그것을 받는다. 두 검사는 감싼 풀을 벗겨서 데이터 소스 속성을 거부하고 최대 풀
   * 크기만큼(여기서는 2) 연결을 본다. 고치기 전에는 거부를 건너뛰고 연결 하나만 보았다. 실제 기동은 MetadataStartupFailureTest 가 본다.
   */
  @Test
  void aWrappedPoolIsUnwrappedForTheManagedPropertyRefusalAndThePoolSize() throws Exception {
    Path checked = checkedDatabase();

    try (HikariDataSource pool = pool("jdbc:sqlite:" + checked + "?" + StoreLayout.URL_OPTIONS)) {
      DataSource wrapped = new LazyConnectionDataSourceProxy(pool);
      assertThat(MetadataDatabaseStartupCheck.hikariPool(wrapped)).isSameAs(pool);
      assertThat(MetadataDatabaseStartupCheck.verifyPoolConnections(wrapped, checked, "Flyway 전"))
          .as("감싼 풀에서도 최대 풀 크기만큼 본다")
          .isEqualTo(2);
    }

    try (HikariDataSource pool = pool("jdbc:sqlite:" + checked + "?" + StoreLayout.URL_OPTIONS)) {
      pool.setConnectionInitSql("PRAGMA synchronous=OFF");
      DataSource wrapped = new LazyConnectionDataSourceProxy(pool);
      assertThatThrownBy(
              () ->
                  MetadataDatabaseStartupCheck.verifyPoolConnections(wrapped, checked, "Flyway 후"))
          .isInstanceOf(MetadataStoreException.class)
          .hasMessageContaining("풀 연결 1/2 (Flyway 후)")
          .hasMessageContaining("synchronous=0");
    }

    try (HikariDataSource pool = pool("jdbc:sqlite:" + checked + "?" + StoreLayout.URL_OPTIONS)) {
      pool.addDataSourceProperty("journal_mode", "DELETE");
      DataSource wrapped = new LazyConnectionDataSourceProxy(pool);
      assertThatThrownBy(
              () -> MetadataDatabaseStartupCheck.rejectManagedDataSourceProperties(wrapped))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("spring.datasource.hikari.data-source-properties.journal_mode")
          .hasMessageContaining("런타임이 정하는 값")
          .hasMessageNotContaining("DELETE");
      assertThat(pool.isRunning()).as("거부는 풀 연결을 빌리지 않는다").isFalse();
    }
  }

  /** 대조 (A2-R2): Hikari 풀이 아니고 Hikari 풀을 감싸지도 않은 DataSource 는 거부 검사를 건너뛰고 연결 하나만 본다(고치기 전과 같다). */
  @Test
  void aDataSourceThatIsNotAHikariPoolIsCheckedOnOneConnection() throws Exception {
    Path checked = checkedDatabase();
    DataSource plain =
        new DriverManagerDataSource("jdbc:sqlite:" + checked + "?" + StoreLayout.URL_OPTIONS);

    assertThat(MetadataDatabaseStartupCheck.hikariPool(plain)).isNull();
    MetadataDatabaseStartupCheck.rejectManagedDataSourceProperties(plain);
    assertThat(MetadataDatabaseStartupCheck.verifyPoolConnections(plain, checked, "Flyway 전"))
        .isEqualTo(1);
  }

  private Path checkedDatabase() throws Exception {
    Path dataDir = Files.createDirectory(tmp.resolve("data"));
    return Files.createFile(dataDir.resolve("queryhub.db"));
  }

  private static HikariDataSource pool(String url) {
    HikariDataSource pool = new HikariDataSource();
    pool.setJdbcUrl(url);
    pool.setMaximumPoolSize(2);
    pool.setMinimumIdle(0);
    pool.setInitializationFailTimeout(-1);
    return pool;
  }
}
