package com.queryhub.adapter.metadata.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.metadata.connection.JdbcConnectionRepository;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.support.TestSqlite;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P2-06b AC31: 지운 정의의 글과 지우거나 바꾼 비밀번호의 암호문은 저장소 파일에도, 그 뒤에 백업 API 로 만든 사본에도 남지
 * 않는다(secure_delete=ON). 파일의 바이트를 직접 본다. 같은 일을 SQLite 의 기본 설정으로 하면 남는다. 그 시험은 이 설정이 필요한 까닭이고, 남은 글을
 * 여기서 볼 수 있다는 확인이다.
 *
 * <p>정의가 많으면 SQLite 가 행을 다른 페이지로 옮기면서 옛 자리에 글을 남길 수 있고, 이 설정은 그것을 덮지 않는다(ADR-039 결정 6). 이 시험의 저장소는
 * 작아서 그런 자리가 없다.
 */
class DeletedTextTest {

  private static final List<String> DELETED =
      List.of(
          "MARK-sql-start",
          "MARK-sql-end",
          "MARK-description",
          "MARK-default",
          "MARK-(pattern",
          "MARK-parameter-text",
          "qh1.k1.MARKdeleted");

  /** 바꾼 비밀번호의 옛 암호문. 지우기 전에 이미 없어지므로 {@link #DELETED} 와 따로 본다. */
  private static final String REPLACED = "qh1.k1.MARKreplaced";

  private static final String KEPT = "MARK-kept";

  @TempDir private Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    TestSqlite.loadNativeOnce();
  }

  @Test
  void deletedTextIsNeitherInTheStoreNorInACopyMadeAfterwards() throws Exception {
    for (String file : writeAndDelete(null)) {
      assertThat(textsIn(file)).containsExactly(KEPT);
    }
  }

  @Test
  void withTheDefaultOfSqliteItStaysInBoth() throws Exception {
    for (String file : writeAndDelete("PRAGMA secure_delete = OFF")) {
      assertThat(textsIn(file)).contains(KEPT, REPLACED).containsAll(DELETED);
    }
  }

  /**
   * 정의와 연결을 저장하고 지운 다음 저장소를 닫는다.
   *
   * @param initSql 풀의 연결마다 먼저 돌릴 문장. null 이면 런타임의 설정 그대로다
   * @return DB 파일과 사본의 바이트를 한 바이트에 한 글자로 읽은 글
   */
  private List<String> writeAndDelete(String initSql) throws Exception {
    Path copy = tmp.resolve("copy.db");
    Path db;
    try (OpenedMetadataStore store =
            StoreBootstrap.open(StoreLayout.resolve(tmp.resolve("data").toString(), null));
        HikariDataSource pool = new HikariDataSource()) {
      db = store.layout().dbFile();
      pool.setJdbcUrl(store.jdbcUrl());
      pool.setConnectionInitSql(initSql);
      pool.setMaximumPoolSize(2);
      Flyway.configure().dataSource(pool).locations("classpath:db/migration").load().migrate();
      JdbcClient jdbc = JdbcClient.create(pool);
      TransactionTemplate transactions =
          new TransactionTemplate(JdbcConnectionRepository.transactionManager(pool));
      JdbcConnectionRepository connections =
          new JdbcConnectionRepository(jdbc, transactions, Clock.systemUTC());
      JdbcSqlDefinitionRepository definitions =
          new JdbcSqlDefinitionRepository(jdbc, transactions, Clock.systemUTC());

      ConnectionId kept = new ConnectionId("kept");
      ConnectionId gone = new ConnectionId("gone");
      // 새 값은 옛 값보다 훨씬 길고, 옛 행은 페이지에 마지막으로 쓴 행이 아니다. 그렇지 않으면 SQLite 가 새 행을 옛 행의 자리에 겹쳐 쓸 수 있고, 그러면
      // 이 설정이 없어도 옛 값이 안 보인다.
      connections.insert(gone, connection("gone", REPLACED));
      connections.insert(kept, connection("kept", "qh1.k1.kept"));
      connections.replaceEncryptedPassword(
          gone, 1, REPLACED, "qh1.k1.MARKdeleted" + "x".repeat(500));
      definitions.create(new SqlDefinitionId("kept"), DatabaseType.POSTGRESQL, kept(kept));
      SqlDefinitionId id = new SqlDefinitionId("gone");
      definitions.create(id, DatabaseType.POSTGRESQL, content(gone, 100_000));
      definitions.update(id, 1, DatabaseType.POSTGRESQL, content(gone, 200));
      definitions.update(id, 2, DatabaseType.POSTGRESQL, content(gone, 20_000));
      checkpoint(jdbc);
      assertThat(textsIn(read(db))).as("지우기 전에는 파일에 있다").containsAll(DELETED);

      definitions.delete(id, 3);
      connections.delete(gone);
      checkpoint(jdbc);
      // 드라이버가 백업 API 로 바꾸는 문장이다. PreparedStatement 로는 되지 않는다.
      try (Connection connection = pool.getConnection();
          Statement statement = connection.createStatement()) {
        statement.executeUpdate("backup to '" + copy + "'");
      }
    }
    assertThat(Path.of(db + "-wal")).as("닫으면 WAL 이 없다").doesNotExist();
    return List.of(read(db), read(copy));
  }

  /** WAL 을 DB 파일로 옮기고 비운다. 다른 연결이 막으면 첫 열이 1 이다. */
  private static void checkpoint(JdbcClient jdbc) {
    assertThat(
            jdbc.sql("PRAGMA wal_checkpoint(TRUNCATE)")
                .query((rs, rowNum) -> rs.getInt(1))
                .single())
        .isZero();
  }

  /** 파일의 글에 있는 표시. 파일의 글을 실패 메시지에 담지 않으려고 표시만 돌려준다. */
  private static List<String> textsIn(String file) {
    return Stream.concat(DELETED.stream(), Stream.of(REPLACED, KEPT))
        .filter(file::contains)
        .toList();
  }

  private static String read(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.ISO_8859_1);
  }

  /** 길이가 {@code length} 인 SQL. 긴 것은 SQLite 가 여러 페이지에 나누어 둔다. */
  private static SqlDefinitionContent content(ConnectionId connection, int length) {
    String start = "SELECT 'MARK-sql-start', :p, '";
    String end = "MARK-sql-end'";
    return new SqlDefinitionInput(
            "gone",
            "gone",
            "MARK-description",
            connection.value(),
            start + "x".repeat(length - start.length() - end.length()) + end,
            true,
            List.of(
                new Parameter(
                    "p",
                    "STRING",
                    true,
                    false,
                    "MARK-default",
                    "MARK-parameter-text",
                    new Rule(null, null, "MARK-(pattern|.*)", null, null, null))))
        .toContent();
  }

  private static SqlDefinitionContent kept(ConnectionId connection) {
    return new SqlDefinitionInput(
            "kept", "kept", KEPT, connection.value(), "SELECT 1", true, List.of())
        .toContent();
  }

  private static StoredConnectionRow.Values connection(String name, String encryptedPassword) {
    return new StoredConnectionRow.Values(
        name,
        name,
        "POSTGRESQL",
        "h",
        5432,
        "d",
        "u",
        5_000L,
        5,
        true,
        Map.of(),
        encryptedPassword);
  }
}
