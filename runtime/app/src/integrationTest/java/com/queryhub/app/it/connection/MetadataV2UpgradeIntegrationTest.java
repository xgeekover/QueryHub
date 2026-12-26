package com.queryhub.app.it.connection;

import static com.queryhub.app.it.support.IntegrationSqlite.mode;
import static com.queryhub.app.it.support.IntegrationSqlite.rows;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.metadata.setting.JdbcAppSettingRepository;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.app.it.support.IntegrationRuntime;
import com.queryhub.app.it.support.IntegrationSqlite;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.application.setting.AppSettingRepository;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.StoredConnection;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * P1-08b AC2, AC1 (재시작), AC3: P1-06 의 저장소(V1 만 있다)를 런타임이 V2 와 그 뒤의 마이그레이션(P2-06b 의 V3)으로 올린다.
 *
 * <ul>
 *   <li>V1 만 있는 저장소를 만든다: 런타임의 저장소 검사({@link StoreBootstrap#open})로 열고, 같은 V1 스크립트를 Flyway target 1
 *       로 적용하고, app_setting 행 하나를 저장소 어댑터로 쓴다.
 *   <li>런타임이 뜨면 V2 와 V3 이 적용된다: 이력은 [1, 2, 3], V1 이력 행과 app_setting 행(created_at 포함)은 그대로다. 다시 띄우면
 *       아무것도 적용하지 않는다.
 *   <li>V2 와 접속 정보 쓰기 뒤에도 DB, WAL, 공유 메모리 파일은 0600, 데이터 디렉터리는 0700 이다 (AC3).
 *   <li>체크섬이 다른 V2 는 Flyway 검증이 웹 서버가 포트를 열기 전에 거부한다.
 * </ul>
 */
class MetadataV2UpgradeIntegrationTest {

  private static final List<Map<String, Object>> V1_TO_V3 =
      List.of(
          Map.of("version", "1", "success", 1L),
          Map.of("version", "2", "success", 1L),
          Map.of("version", "3", "success", 1L));

  private static final String SETTING_ROW = "SELECT * FROM app_setting WHERE setting_key = ?";

  private static final String V1_HISTORY =
      "SELECT * FROM flyway_schema_history WHERE version = '1'";

  @TempDir Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    IntegrationSqlite.loadNativeOnce();
  }

  @Test
  void aV1OnlyStoreGetsV2AndV3AndKeepsItsRowsAndARestartAppliesNothing() throws Exception {
    Path dataDir = tmp.resolve("data");
    Path db = dataDir.resolve("queryhub.db");
    Instant written = Instant.parse("2026-01-02T03:04:05.123456Z");
    writeV1OnlyStore(dataDir, written);

    assertThat(IntegrationSqlite.flywayHistory(db))
        .containsExactly(Map.of("version", "1", "success", 1L));
    assertThat(tables(db)).doesNotContain("database_connection", "database_connection_option");
    List<Map<String, Object>> settingBefore = rows(db, SETTING_ROW, "it.upgrade");
    List<Map<String, Object>> v1HistoryBefore = rows(db, V1_HISTORY);
    assertThat(settingBefore)
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.get("setting_value")).isEqualTo("written before V2");
              assertThat(row.get("created_at")).isEqualTo("2026-01-02T03:04:05.123456Z");
            });

    try (ConfigurableApplicationContext runtime = IntegrationRuntime.start(dataDir)) {
      assertThat(IntegrationSqlite.flywayHistory(db)).containsExactlyElementsOf(V1_TO_V3);
      assertThat(rows(db, V1_HISTORY)).as("V1 의 이력 행").isEqualTo(v1HistoryBefore);
      assertThat(rows(db, SETTING_ROW, "it.upgrade"))
          .as("V2 전에 쓴 app_setting 행 (created_at 포함)")
          .isEqualTo(settingBefore);
      assertThat(runtime.getBean(AppSettingRepository.class).findValue("it.upgrade"))
          .contains("written before V2");
      JdbcClient store = runtime.getBean(JdbcClient.class);
      for (String table : List.of("database_connection", "database_connection_option")) {
        assertThat(store.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single())
            .as("V2 는 씨앗 행을 넣지 않는다: %s", table)
            .isZero();
      }

      // AC3: V2 와 접속 정보 쓰기 뒤의 파일 권한.
      ConnectionCatalog catalog = runtime.getBean(ConnectionCatalog.class);
      StoredConnection created = catalog.create(input("upgrade-a"), password());
      catalog.update(created.id(), 1, input("upgrade-b"), password());
      catalog.create(input("upgrade-c"), password());
      assertThat(mode(dataDir)).isEqualTo("rwx------");
      for (String file : List.of("queryhub.db", "queryhub.db-wal", "queryhub.db-shm")) {
        assertThat(mode(dataDir.resolve(file))).as(file).isEqualTo("rw-------");
      }
    }

    List<Map<String, Object>> historyAfterUpgrade =
        rows(db, "SELECT * FROM flyway_schema_history ORDER BY installed_rank");
    try (ConfigurableApplicationContext restarted = IntegrationRuntime.start(dataDir)) {
      assertThat(restarted.getBean(ConnectionCatalog.class).list()).hasSize(2);
    }
    assertThat(rows(db, "SELECT * FROM flyway_schema_history ORDER BY installed_rank"))
        .as("다시 띄우면 아무것도 적용하지 않는다")
        .isEqualTo(historyAfterUpgrade);
    assertThat(rows(db, SETTING_ROW, "it.upgrade")).isEqualTo(settingBefore);
  }

  @Test
  void aChangedV2ChecksumIsRefusedByFlywayValidateBeforeThePortOpens() throws Exception {
    Path dataDir = tmp.resolve("data");
    Path db = dataDir.resolve("queryhub.db");
    try (ConfigurableApplicationContext first = IntegrationRuntime.start(dataDir)) {
      assertThat(first.isActive()).isTrue();
    }
    try (Connection connection = IntegrationSqlite.open(db);
        Statement statement = connection.createStatement()) {
      assertThat(
              statement.executeUpdate(
                  "UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '2'"))
          .isEqualTo(1);
    }
    List<Map<String, Object>> historyBefore =
        rows(db, "SELECT * FROM flyway_schema_history ORDER BY installed_rank");

    IntegrationRuntime.Attempt attempt = IntegrationRuntime.attempt(dataDir);

    assertThat(attempt.failure()).as("체크섬이 다른 V2 로는 기동할 수 없다").isNotNull();
    assertThat(attempt.causes())
        .anySatisfy(
            cause ->
                assertThat(cause.getClass().getName())
                    .isEqualTo("org.flywaydb.core.api.exception.FlywayValidateException"));
    assertThat(String.valueOf(attempt.failure()))
        .containsIgnoringCase("checksum")
        .contains("version 2");
    assertThat(attempt.webServerStarted()).as("포트를 열기 전에 멈춘다").isFalse();
    assertThat(rows(db, "SELECT * FROM flyway_schema_history ORDER BY installed_rank"))
        .as("거부한 기동은 이력을 고치지 않는다")
        .isEqualTo(historyBefore);
  }

  /**
   * P1-06 의 저장소를 만든다: 런타임의 검사로 열고(디렉터리 0700, 파일 0600, 잠금), 같은 V1 스크립트를 target 1 로 적용하고, app_setting
   * 행 하나를 쓴다. 잠금은 닫을 때 푼다.
   */
  private static void writeV1OnlyStore(Path dataDir, Instant written) throws Exception {
    try (OpenedMetadataStore store =
        StoreBootstrap.open(StoreLayout.resolve(dataDir.toString(), null))) {
      DriverManagerDataSource pool = new DriverManagerDataSource(store.jdbcUrl());
      Flyway.configure()
          .dataSource(pool)
          .locations("classpath:db/migration")
          .failOnMissingLocations(true)
          .target("1")
          .load()
          .migrate();
      new JdbcAppSettingRepository(JdbcClient.create(pool), Clock.fixed(written, ZoneOffset.UTC))
          .putValue("it.upgrade", "written before V2");
    }
  }

  private static List<String> tables(Path db) throws Exception {
    return rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").stream()
        .map(row -> (String) row.get("name"))
        .toList();
  }

  private static ConnectionPassword password() {
    return ConnectionPassword.of(("it-" + UUID.randomUUID()).toCharArray());
  }

  private static ConnectionInput input(String name) {
    return new ConnectionInput(
        name,
        DatabaseType.POSTGRESQL,
        "127.0.0.1",
        5432,
        "qh",
        "qh_user",
        Duration.ofSeconds(5),
        2,
        Map.of(),
        true);
  }
}
