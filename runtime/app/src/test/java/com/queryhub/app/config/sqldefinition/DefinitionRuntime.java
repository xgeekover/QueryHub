package com.queryhub.app.config.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.application.sqldefinition.SqlDefinitionCatalog;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** P2-06b 시험이 함께 쓰는 실제 앱 하나: 앱의 빈, 임시 데이터 디렉터리의 SQLite 저장소, 그 파일을 밖에서 고치는 도구. 업무 DB 에 접속하지 않는다. */
final class DefinitionRuntime implements AutoCloseable {

  final ConfigurableApplicationContext context;
  final SqlDefinitionCatalog definitions;
  final ConnectionCatalog connections;

  DefinitionRuntime(Path dataDir, String... properties) throws SQLException {
    TestSqlite.loadNativeOnce();
    context =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
            .properties(properties)
            .initializers(TestComponentScanExclusion::register)
            .run("--server.address=127.0.0.1", "--server.port=0", "--queryhub.data-dir=" + dataDir);
    definitions = context.getBean(SqlDefinitionCatalog.class);
    connections = context.getBean(ConnectionCatalog.class);
  }

  @Override
  public void close() {
    context.close();
  }

  /** 새 연결을 버전 1 로 저장한다. 비밀번호는 실행마다 새로 만든다. */
  ConnectionId connection(DatabaseType type) {
    return connections.create(input("c-" + UUID.randomUUID(), type), password()).id();
  }

  /** 버전 {@code version} 인 연결의 DB 종류를 바꾼다. */
  void changeType(ConnectionId id, long version, DatabaseType type) {
    connections.update(id, version, input("c-" + UUID.randomUUID(), type), password());
  }

  private static ConnectionInput input(String name, DatabaseType type) {
    return new ConnectionInput(
        name, type, "127.0.0.1", 5432, "app", "qh_user", Duration.ofSeconds(1), 1, Map.of(), true);
  }

  private static ConnectionPassword password() {
    return ConnectionPassword.of(UUID.randomUUID().toString().toCharArray());
  }

  /** 다른 도구가 저장소 파일을 여는 연결. 외래 키는 꺼져 있다. */
  Connection tool() throws SQLException {
    return DriverManager.getConnection(
        context.getBean(OpenedMetadataStore.class).layout().plainJdbcUrl());
  }

  /**
   * 트리거를 떼고 CHECK 와 외래 키를 끈 도구로 행을 망가뜨린 다음 트리거를 되돌린다.
   *
   * @param values {@code sql} 의 {@code ?} 에 묶는 값. SQLite 드라이버는 TRACE 로 문장의 글을 남기므로 로그를 보는 시험은 값을 따로
   *     준다
   */
  void damage(String sql, String... values) throws SQLException {
    try (Connection tool = tool();
        Statement statement = tool.createStatement()) {
      Map<String, String> triggers = new LinkedHashMap<>();
      try (ResultSet rs =
          statement.executeQuery("SELECT name, sql FROM sqlite_master WHERE type = 'trigger'")) {
        while (rs.next()) {
          triggers.put(rs.getString(1), rs.getString(2));
        }
      }
      assertThat(triggers).hasSize(12);
      statement.execute("PRAGMA ignore_check_constraints = ON");
      for (String name : triggers.keySet()) {
        statement.execute("DROP TRIGGER " + name);
      }
      try (PreparedStatement update = tool.prepareStatement(sql)) {
        for (int i = 0; i < values.length; i++) {
          update.setString(i + 1, values[i]);
        }
        assertThat(update.executeUpdate()).as(sql).isPositive();
      }
      for (String create : triggers.values()) {
        statement.execute(create);
      }
    }
  }

  /** 외래 키를 끈 도구로 공개하지 않은 정의(버전 0)를 남긴다. 트리거는 그대로 있다. */
  void unpublished(SqlDefinitionId id, String code, ConnectionId connection, boolean withVersion)
      throws SQLException {
    String time = "'2026-01-02T03:04:05.123456Z'";
    try (Connection tool = tool();
        Statement statement = tool.createStatement()) {
      statement.execute(
          "INSERT INTO sql_definition (definition_id, sql_code, connection_id, current_version,"
              + " created_at) VALUES ('%s', '%s', '%s', 0, %s)"
                  .formatted(id, code, connection.value(), time));
      if (withVersion) {
        statement.execute(
            "INSERT INTO sql_definition_version (definition_id, version, sql_code, sql_name,"
                + " connection_id, database_type, enabled, parameter_count, saved_at, sql_content)"
                + " VALUES ('%s', 1, '%s', 'name', '%s', 'POSTGRESQL', 1, 0, %s, 'SELECT 1')"
                    .formatted(id, code, connection.value(), time));
      }
    }
  }

  /** 외래 키를 끈 도구로 쓰이는 연결을 없앤다: 다른 행이 OR REPLACE 로 그 이름을 차지했다가 돌려놓는다. 트리거는 그대로 있다. */
  void loseConnection(ConnectionId lost) throws SQLException {
    String taker = connection(DatabaseType.ORACLE).value();
    String key = "(SELECT name_key FROM database_connection WHERE connection_id = '%s')";
    try (Connection tool = tool();
        Statement statement = tool.createStatement()) {
      statement.execute(
          "CREATE TEMP TABLE kept AS SELECT %s AS name_key".formatted(key.formatted(taker)));
      statement.execute(
          "UPDATE OR REPLACE database_connection SET name_key = "
              + key.formatted(lost.value())
              + " WHERE connection_id = '"
              + taker
              + "'");
      statement.execute(
          "UPDATE database_connection SET name_key = (SELECT name_key FROM kept)"
              + " WHERE connection_id = '"
              + taker
              + "'");
    }
    assertThat(
            jdbc()
                .sql("SELECT COUNT(*) FROM database_connection WHERE connection_id = :id")
                .param("id", lost.value())
                .query(Long.class)
                .single())
        .isZero();
  }

  /** 정의의 세 테이블의 모든 행. */
  List<List<Map<String, Object>>> rows() {
    return Stream.of("sql_definition", "sql_definition_version", "sql_parameter")
        .map(
            table ->
                jdbc().sql("SELECT * FROM " + table + " ORDER BY 1, 2, 3").query().listOfRows())
        .toList();
  }

  /** 끊어진 외래 키가 없고, 지금 버전을 검사한 DB 종류는 연결의 종류와 같다. */
  void assertConsistent() {
    assertThat(jdbc().sql("PRAGMA foreign_key_check").query().listOfRows()).isEmpty();
    assertThat(
            jdbc()
                .sql(
                    "SELECT d.definition_id FROM sql_definition d"
                        + " JOIN sql_definition_version v"
                        + " ON v.definition_id = d.definition_id AND v.version = d.current_version"
                        + " JOIN database_connection c ON c.connection_id = d.connection_id"
                        + " WHERE c.database_type <> v.database_type")
                .query(String.class)
                .list())
        .isEmpty();
  }

  JdbcClient jdbc() {
    return context.getBean(JdbcClient.class);
  }
}
