package com.queryhub.app.it.sqldefinition;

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
import com.queryhub.application.connection.ConnectionCatalog.KeyReport;
import com.queryhub.application.setting.AppSettingRepository;
import com.queryhub.application.sqldefinition.SqlDefinitionCatalog;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.sqldefinition.SqlDefinition;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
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
 * P2-06b AC12: 접속 정보, 접속 옵션, 설정이 든 Phase 1 의 저장소(V1 과 V2)를 런타임이 V3 으로 올린다.
 *
 * <ul>
 *   <li>V2 까지의 저장소를 만든다: 같은 스크립트를 Flyway target 2 로 적용하고, 설정 행 하나를 저장소 어댑터로 쓰고, 다른 데이터 디렉터리의 런타임이
 *       만든 접속 정보와 옵션의 행을 그대로 옮긴다. 그래서 암호문이 진짜다(같은 마스터 키, 같은 접속 ID).
 *   <li>런타임이 뜨면 V3 만 적용된다: 이력은 [1, 2, 3], 앞의 이력 행과 세 테이블의 행은 그대로이고 외래 키가 맞는다. 다시 띄우면 아무것도 적용하지 않는다.
 *   <li>올린 저장소에 SQL 정의를 저장하고 읽고 지운다.
 *   <li>V3 뒤에도 접속 정보를 읽고 고치고 지울 수 있다. 아무 SQL 정의도 쓰지 않는 연결은 DB 종류도 바꿀 수 있다.
 *   <li>체크섬이 다른 V3 은 Flyway 검증이 웹 서버가 포트를 열기 전에 거부한다.
 * </ul>
 */
class MetadataV3UpgradeIntegrationTest {

  private static final List<String> OLD_TABLES =
      List.of("app_setting", "database_connection", "database_connection_option");

  private static final List<String> NEW_TABLES =
      List.of("sql_definition", "sql_definition_version", "sql_parameter");

  private static final String HISTORY =
      "SELECT * FROM flyway_schema_history ORDER BY installed_rank";

  @TempDir Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    IntegrationSqlite.loadNativeOnce();
  }

  @Test
  void aV2StoreGetsOnlyV3AndKeepsItsRowsAndARestartAppliesNothing() throws Exception {
    Path dataDir = tmp.resolve("data");
    Path db = dataDir.resolve("queryhub.db");
    StoredConnection stored = writeV2Store(dataDir);

    assertThat(IntegrationSqlite.flywayHistory(db)).containsExactlyElementsOf(applied("1", "2"));
    assertThat(tables(db)).containsAll(OLD_TABLES).doesNotContainAnyElementsOf(NEW_TABLES);
    List<Map<String, Object>> historyBefore = rows(db, HISTORY);
    List<List<Map<String, Object>>> before = oldRows(db);
    assertThat(before).as("테이블마다 행이 하나씩 있다").allSatisfy(rows -> assertThat(rows).hasSize(1));

    try (ConfigurableApplicationContext runtime = IntegrationRuntime.start(dataDir)) {
      assertThat(IntegrationSqlite.flywayHistory(db))
          .containsExactlyElementsOf(applied("1", "2", "3"));
      assertThat(rows(db, HISTORY).subList(0, 2)).as("V1 과 V2 의 이력 행").isEqualTo(historyBefore);
      assertThat(oldRows(db)).as("V3 전에 쓴 행 (시각과 암호문 포함)").isEqualTo(before);
      assertThat(rows(db, "PRAGMA foreign_key_check")).isEmpty();
      for (String table : NEW_TABLES) {
        assertThat(rows(db, "SELECT * FROM " + table)).as("V3 은 씨앗 행을 넣지 않는다: %s", table).isEmpty();
      }

      ConnectionCatalog catalog = runtime.getBean(ConnectionCatalog.class);
      assertThat(catalog.get(stored.id())).isEqualTo(stored);
      assertThat(catalog.keyReport())
          .as("옮긴 암호문은 현재 마스터 키의 것이다")
          .isEqualTo(new KeyReport(1, 1, Map.of(), 0));
      assertThat(runtime.getBean(AppSettingRepository.class).findValue("it.upgrade"))
          .contains("written before V3");
      assertThat(mode(dataDir)).isEqualTo("rwx------");
      for (String file : List.of("queryhub.db", "queryhub.db-wal", "queryhub.db-shm")) {
        assertThat(mode(dataDir.resolve(file))).as(file).isEqualTo("rw-------");
      }
    }

    List<Map<String, Object>> historyAfterUpgrade = rows(db, HISTORY);
    try (ConfigurableApplicationContext restarted = IntegrationRuntime.start(dataDir)) {
      assertThat(rows(db, HISTORY)).as("다시 띄우면 아무것도 적용하지 않는다").isEqualTo(historyAfterUpgrade);
      assertThat(oldRows(db)).isEqualTo(before);

      SqlDefinitionCatalog definitions = restarted.getBean(SqlDefinitionCatalog.class);
      SqlDefinition definition =
          definitions.create(
              new SqlDefinitionInput(
                  "upgraded",
                  "올린 저장소",
                  null,
                  stored.id().value(),
                  "SELECT id FROM users WHERE id = :id",
                  true,
                  List.of(
                      new SqlDefinitionInput.Parameter(
                          "id", "LONG", true, false, null, null, null))));
      assertThat(definition.version()).isEqualTo(1);
      assertThat(definitions.get(definition.id())).isEqualTo(definition);
      definitions.delete(definition.id(), 1);

      ConnectionCatalog catalog = restarted.getBean(ConnectionCatalog.class);
      catalog.update(
          stored.id(),
          stored.version(),
          input("upgrade", DatabaseType.MARIADB, Map.of()),
          password());
      assertThat(catalog.get(stored.id()).settings().type()).isEqualTo(DatabaseType.MARIADB);
      catalog.delete(stored.id());
      assertThat(catalog.list()).isEmpty();
    }
  }

  @Test
  void aChangedV3ChecksumIsRefusedByFlywayValidateBeforeThePortOpens() throws Exception {
    Path dataDir = tmp.resolve("data");
    Path db = dataDir.resolve("queryhub.db");
    try (ConfigurableApplicationContext first = IntegrationRuntime.start(dataDir)) {
      assertThat(first.isActive()).isTrue();
    }
    try (Connection connection = IntegrationSqlite.open(db);
        Statement statement = connection.createStatement()) {
      assertThat(
              statement.executeUpdate(
                  "UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '3'"))
          .isEqualTo(1);
    }
    List<Map<String, Object>> historyBefore = rows(db, HISTORY);

    IntegrationRuntime.Attempt attempt = IntegrationRuntime.attempt(dataDir);

    assertThat(attempt.failure()).as("체크섬이 다른 V3 으로는 기동할 수 없다").isNotNull();
    assertThat(attempt.causes())
        .anySatisfy(
            cause ->
                assertThat(cause.getClass().getName())
                    .isEqualTo("org.flywaydb.core.api.exception.FlywayValidateException"));
    assertThat(String.valueOf(attempt.failure()))
        .containsIgnoringCase("checksum")
        .contains("version 3");
    assertThat(attempt.webServerStarted()).as("포트를 열기 전에 멈춘다").isFalse();
    assertThat(rows(db, HISTORY)).as("거부한 기동은 이력을 고치지 않는다").isEqualTo(historyBefore);
  }

  /** V2 까지의 저장소를 만든다. 런타임의 검사로 열고(권한, 잠금), 잠금은 닫을 때 푼다. */
  private StoredConnection writeV2Store(Path dataDir) throws Exception {
    Path source = tmp.resolve("source");
    StoredConnection stored;
    try (ConfigurableApplicationContext runtime = IntegrationRuntime.start(source)) {
      stored =
          runtime
              .getBean(ConnectionCatalog.class)
              .create(
                  input("upgrade", DatabaseType.POSTGRESQL, Map.of("sslmode", "require")),
                  password());
    }
    try (OpenedMetadataStore store =
        StoreBootstrap.open(StoreLayout.resolve(dataDir.toString(), null))) {
      DriverManagerDataSource pool = new DriverManagerDataSource(store.jdbcUrl());
      Flyway.configure()
          .dataSource(pool)
          .locations("classpath:db/migration")
          .failOnMissingLocations(true)
          .target("2")
          .load()
          .migrate();
      Instant written = Instant.parse("2026-01-02T03:04:05.123456Z");
      new JdbcAppSettingRepository(JdbcClient.create(pool), Clock.fixed(written, ZoneOffset.UTC))
          .putValue("it.upgrade", "written before V3");
      try (Connection connection = pool.getConnection()) {
        for (String table : List.of("database_connection", "database_connection_option")) {
          copyRows(source.resolve("queryhub.db"), connection, table);
        }
      }
    }
    return stored;
  }

  private static void copyRows(Path from, Connection to, String table) throws Exception {
    for (Map<String, Object> row : rows(from, "SELECT * FROM " + table)) {
      String sql =
          "INSERT INTO %s (%s) VALUES (%s)"
              .formatted(
                  table,
                  String.join(", ", row.keySet()),
                  String.join(", ", Collections.nCopies(row.size(), "?")));
      try (PreparedStatement insert = to.prepareStatement(sql)) {
        int index = 1;
        for (Object value : row.values()) {
          insert.setObject(index++, value);
        }
        insert.executeUpdate();
      }
    }
  }

  private static List<List<Map<String, Object>>> oldRows(Path db) throws Exception {
    return List.of(
        rows(db, "SELECT * FROM " + OLD_TABLES.get(0) + " ORDER BY 1"),
        rows(db, "SELECT * FROM " + OLD_TABLES.get(1) + " ORDER BY 1"),
        rows(db, "SELECT * FROM " + OLD_TABLES.get(2) + " ORDER BY 1, 2"));
  }

  private static List<Map<String, Object>> applied(String... versions) {
    return List.of(versions).stream()
        .map(version -> Map.<String, Object>of("version", version, "success", 1L))
        .toList();
  }

  private static List<String> tables(Path db) throws Exception {
    return rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").stream()
        .map(row -> (String) row.get("name"))
        .toList();
  }

  private static ConnectionPassword password() {
    return ConnectionPassword.of(("it-" + UUID.randomUUID()).toCharArray());
  }

  private static ConnectionInput input(
      String name, DatabaseType type, Map<String, String> options) {
    return new ConnectionInput(
        name, type, "127.0.0.1", 5432, "qh", "qh_user", Duration.ofSeconds(5), 2, options, true);
  }
}
