package com.queryhub.adapter.metadata.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.adapter.metadata.store.StoreBootstrap;
import com.queryhub.adapter.metadata.store.StoreLayout;
import com.queryhub.adapter.metadata.support.TestSqlite;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.ConnectionStoreException.Kind;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.connection.StoredConnectionRow.Values;
import com.queryhub.domain.connection.ConnectionId;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P1-08b AC4, AC7(어댑터), F1: 실제 SQLite 저장소(임시 데이터 디렉터리, V1–V3 마이그레이션, 연결 4 개 Hikari 풀)에서
 * JdbcConnectionRepository 의 의미와 V2 의 CHECK·외래 키.
 *
 * <p>JVM 기본 시간대와 시계의 시간대는 Asia/Seoul 이다. 저장 값이 UTC 가 아니면 9 시간 차이로 드러난다. 트랜잭션은 Boot 가 기본으로 만드는 것과 같은
 * JdbcTransactionManager 위의 TransactionTemplate 이다.
 */
class SqliteConnectionRepositoryTest {

  static final Instant T0 = Instant.parse("2026-01-02T03:04:05.123456789Z");
  static final String T0_TEXT = "2026-01-02T03:04:05.123456Z";

  static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  static final int POOL_SIZE = 4;

  /** CHECK 를 통과하는 암호문 모양 값 (실제 암호문이 아니다). */
  static final String CIPHERTEXT = "qh1.k1.c2VjcmV0LXZhbHVl";

  private static TimeZone originalZone;

  @TempDir private Path tmp;

  private OpenedMetadataStore store;
  private HikariDataSource dataSource;
  private JdbcClient jdbcClient;
  private TestClock clock;
  private JdbcConnectionRepository repository;

  @BeforeAll
  static void seoulDefaultZone() throws Exception {
    TestSqlite.loadNativeOnce();
    originalZone = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone(SEOUL));
  }

  @AfterAll
  static void restoreZone() {
    TimeZone.setDefault(originalZone);
  }

  @BeforeEach
  void openStore() {
    store = StoreBootstrap.open(StoreLayout.resolve(tmp.resolve("data").toString(), null));
    dataSource = pool(store, "sqlite-connection-repository-test", POOL_SIZE);
    Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    jdbcClient = JdbcClient.create(dataSource);
    clock = new TestClock(T0);
    repository = new JdbcConnectionRepository(jdbcClient, transactions(dataSource), clock);
  }

  @AfterEach
  void closeStore() throws Exception {
    dataSource.close();
    store.close();
  }

  // --- AC4: 왕복, 시각, 순서 ---

  @Test
  void insertFindAndFindAllRoundTripEveryFieldAsStored() {
    Map<String, String> options = new LinkedHashMap<>();
    options.put("sslMode", "verify-full");
    options.put("applicationName", "qh 앱");
    options.put("sslmode", "require");
    Values values =
        new Values(
            "운영 DB (Seoul)",
            "운영 db (seoul)",
            "MARIADB",
            "2001:db8::7",
            3306,
            "앱_db",
            "사용자 a",
            1_234L,
            7,
            false,
            options,
            CIPHERTEXT);
    ConnectionId id = new ConnectionId("conn-01_A");

    StoredConnectionRow inserted = repository.insert(id, values);

    Instant stored = Instant.parse(T0_TEXT);
    assertThat(inserted).isEqualTo(new StoredConnectionRow(id, values, 1, stored, stored));
    assertThat(repository.find(id)).contains(inserted);
    assertThat(repository.findAll()).containsExactly(inserted);
    StoredConnectionRow found = repository.find(id).orElseThrow();
    assertThat(found.values().host()).as("IPv6 는 괄호 없이 그대로").isEqualTo("2001:db8::7");
    assertThat(found.values().connectTimeoutMillis()).as("밀리초까지").isEqualTo(1_234L);
    assertThat(found.values().options())
        .containsExactly(
            Map.entry("applicationName", "qh 앱"),
            Map.entry("sslMode", "verify-full"),
            Map.entry("sslmode", "require"));

    assertThat(rawRow(jdbcClient, id))
        .containsEntry("connection_name", "운영 DB (Seoul)")
        .containsEntry("name_key", "운영 db (seoul)")
        .containsEntry("database_type", "MARIADB")
        .containsEntry("port", 3306)
        .containsEntry("connect_timeout_millis", 1234)
        .containsEntry("max_pool_size", 7)
        .containsEntry("enabled", 0)
        .containsEntry("encrypted_password", CIPHERTEXT)
        .containsEntry("row_version", 1)
        .containsEntry("created_at", T0_TEXT)
        .containsEntry("updated_at", T0_TEXT);
    assertThat(optionRows(jdbcClient, id))
        .containsExactly(
            List.of("applicationName", "qh 앱"),
            List.of("sslMode", "verify-full"),
            List.of("sslmode", "require"));
  }

  @Test
  void timestampsAreUtcFixedWidthTextEvenInSeoul() {
    clock.set(Instant.parse("2026-11-23T00:00:00Z"));
    ConnectionId id = new ConnectionId("utc");
    repository.insert(id, values("utc", "utc", Map.of()));

    // 서울 시각(09:00)도, 밀리초 정수(sqlite-jdbc 기본 날짜 변환)도 아니다. 마이크로초까지 고정 폭이다.
    assertThat(
            jdbcClient
                .sql(
                    "SELECT created_at, updated_at, typeof(created_at), typeof(updated_at)"
                        + " FROM database_connection WHERE connection_id = 'utc'")
                .query(
                    (rs, n) ->
                        List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                .single())
        .containsExactly(
            "2026-11-23T00:00:00.000000Z", "2026-11-23T00:00:00.000000Z", "text", "text");
  }

  @Test
  void findAllOrdersByNameKeyInByteOrderAndKeepsEachConnectionsOptions() {
    repository.insert(new ConnectionId("id-hangul"), values("가", "가", Map.of("x", "1", "y", "2")));
    repository.insert(new ConnectionId("id-b"), values("b", "b", Map.of()));
    repository.insert(new ConnectionId("id-upper"), values("Z", "Z", Map.of("z", "3")));
    repository.insert(new ConnectionId("id-a"), values("a", "a", Map.of("a", "4", "b", "5")));

    List<StoredConnectionRow> all = repository.findAll();

    assertThat(all).extracting(row -> row.values().nameKey()).containsExactly("Z", "a", "b", "가");
    assertThat(all)
        .extracting(row -> row.values().options())
        .containsExactly(
            Map.of("z", "3"), Map.of("a", "4", "b", "5"), Map.of(), Map.of("x", "1", "y", "2"));
    assertThatThrownBy(() -> all.add(all.get(0))).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void findOfAMissingIdIsEmptyAndAnEmptyStoreHasNoRows() {
    assertThat(repository.find(new ConnectionId("missing"))).isEmpty();
    assertThat(repository.findAll()).isEmpty();
  }

  // --- AC4: update ---

  @Test
  void updateReplacesEveryValueAndTheOptionsIncrementsTheVersionAndKeepsCreatedAt() {
    ConnectionId id = new ConnectionId("upd");
    repository.insert(id, values("old", "old", Map.of("keep", "1", "drop", "2")));
    Instant later = T0.plus(Duration.ofHours(1));
    clock.set(later);
    Values changed =
        new Values(
            "new",
            "new",
            "MARIADB",
            "fe80::1",
            3307,
            "other_db",
            "other",
            120_000L,
            20,
            false,
            Map.of("keep", "changed", "added", "3"),
            "qh1.k2.bmV3");

    StoredConnectionRow updated = repository.update(id, 1, changed);

    Instant created = Instant.parse(T0_TEXT);
    Instant updatedAt = Instant.parse("2026-01-02T04:04:05.123456Z");
    assertThat(updated).isEqualTo(new StoredConnectionRow(id, changed, 2, created, updatedAt));
    assertThat(repository.find(id)).contains(updated);
    assertThat(optionRows(jdbcClient, id))
        .containsExactly(List.of("added", "3"), List.of("keep", "changed"));

    StoredConnectionRow third = repository.update(id, 2, changed);
    assertThat(third.version()).isEqualTo(3);
    assertThat(third.createdAt()).isEqualTo(created);
  }

  @Test
  void renamingToTheOwnNameInAnotherCaseIsAllowedButAnotherRowsKeyIsTaken() {
    ConnectionId first = new ConnectionId("first");
    ConnectionId second = new ConnectionId("second");
    repository.insert(first, values("Prod", "prod", Map.of()));
    repository.insert(second, values("Test", "test", Map.of("o", "1")));

    StoredConnectionRow renamed = repository.update(first, 1, values("PROD", "prod", Map.of()));
    assertThat(renamed.values().name()).isEqualTo("PROD");
    assertThat(renamed.version()).isEqualTo(2);

    StoredConnectionRow before = repository.find(second).orElseThrow();
    assertStoreFailure(() -> repository.update(second, 1, values("prod", "prod", Map.of())))
        .isEqualTo(Kind.NAME_TAKEN);
    assertThat(repository.find(second)).as("아무것도 바뀌지 않는다").contains(before);
  }

  @Test
  void aStaleVersionIsAConflictAndAMissingIdIsNotFoundAndNothingChanges() {
    ConnectionId id = new ConnectionId("ver");
    repository.insert(id, values("v", "v", Map.of("o", "1")));
    repository.update(id, 1, values("v2", "v2", Map.of("o", "2")));
    StoredConnectionRow current = repository.find(id).orElseThrow();

    for (long stale : new long[] {1, 3, 0, -1}) {
      assertStoreFailure(() -> repository.update(id, stale, values("x", "x", Map.of())))
          .isEqualTo(Kind.VERSION_CONFLICT);
    }
    assertThat(repository.find(id)).contains(current);
    assertThat(optionRows(jdbcClient, id)).containsExactly(List.of("o", "2"));

    assertStoreFailure(
            () -> repository.update(new ConnectionId("nope"), 1, values("x", "x", Map.of())))
        .isEqualTo(Kind.NOT_FOUND);
    assertThat(count(jdbcClient, "database_connection")).isEqualTo(1);
  }

  // --- AC4: insert 실패 ---

  @Test
  void insertRefusesATakenNameKeyAndADuplicateIdAndLeavesNothing() {
    ConnectionId id = new ConnectionId("dup");
    StoredConnectionRow original = repository.insert(id, values("Name", "name", Map.of("o", "1")));

    assertStoreFailure(
            () ->
                repository.insert(
                    new ConnectionId("other"), values("NAME", "name", Map.of("p", "2"))))
        .isEqualTo(Kind.NAME_TAKEN);
    assertStoreFailure(() -> repository.insert(id, values("Name", "name", Map.of("q", "3"))))
        .as("같은 ID 는 이름이 같아도 FAILED")
        .isEqualTo(Kind.FAILED);
    assertStoreFailure(() -> repository.insert(id, values("Fresh", "fresh", Map.of())))
        .isEqualTo(Kind.FAILED);

    assertThat(repository.findAll()).containsExactly(original);
    assertThat(count(jdbcClient, "database_connection_option")).isEqualTo(1);
  }

  @Test
  void valuesTheChecksRefuseFailTheWriteAndLeaveNothing() {
    ConnectionId id = new ConnectionId("checked");
    StoredConnectionRow original = repository.insert(id, values("c", "c", Map.of("o", "1")));

    Values badPort =
        new Values(
            "p",
            "p",
            "POSTGRESQL",
            "h",
            0,
            "d",
            "u",
            5_000L,
            5,
            true,
            Map.of("o", "1"),
            CIPHERTEXT);
    assertStoreFailure(() -> repository.insert(new ConnectionId("bad"), badPort))
        .isEqualTo(Kind.FAILED);
    assertStoreFailure(() -> repository.update(id, 1, badPort)).isEqualTo(Kind.FAILED);
    Values plaintextPassword =
        new Values(
            "p", "p", "POSTGRESQL", "h", 5432, "d", "u", 5_000L, 5, true, Map.of(), "secret");
    assertStoreFailure(() -> repository.insert(new ConnectionId("bad"), plaintextPassword))
        .isEqualTo(Kind.FAILED);

    assertThat(repository.findAll()).containsExactly(original);
    assertThat(count(jdbcClient, "database_connection_option")).isEqualTo(1);
  }

  @Test
  void aFailureAfterSomeStatementsRollsBackTheWholeWrite() {
    ConnectionId id = new ConnectionId("atomic");
    StoredConnectionRow original = repository.insert(id, values("a", "a", Map.of("o", "1")));
    // 시험 전용 트리거: 옵션 'boom' 을 넣으면 그 문장이 실패한다. 접속 행과 앞의 옵션 행은 이미 쓴 뒤다.
    jdbcClient
        .sql(
            "CREATE TRIGGER boom BEFORE INSERT ON database_connection_option"
                + " WHEN NEW.option_name = 'boom' BEGIN SELECT RAISE(ABORT, 'boom'); END")
        .update();

    assertStoreFailure(
            () ->
                repository.insert(
                    new ConnectionId("partial"), values("p", "p", Map.of("a", "1", "boom", "x"))))
        .isEqualTo(Kind.FAILED);
    assertStoreFailure(
            () -> repository.update(id, 1, values("b", "b", Map.of("a", "1", "boom", "x"))))
        .isEqualTo(Kind.FAILED);

    assertThat(repository.findAll()).as("새 행도, 바뀐 값도, 지운 옵션도 없다").containsExactly(original);
    assertThat(optionRows(jdbcClient, id)).containsExactly(List.of("o", "1"));
  }

  // --- P1-08c AC6, AC7: 비밀번호만 바꾸기 (키 교체의 다시 암호화) ---

  /** CHECK 를 통과하는 다른 암호문 모양 값 (실제 암호문이 아니다). */
  static final String REENCRYPTED = "qh1.k2.bmV3LWtleQ";

  @Test
  void replaceEncryptedPasswordChangesOnlyThePasswordAndTheVersionInOneTransaction() {
    AtomicInteger transactionsRun = new AtomicInteger();
    TransactionOperations base = transactions(dataSource);
    JdbcConnectionRepository counted =
        new JdbcConnectionRepository(
            jdbcClient,
            new TransactionOperations() {
              @Override
              public <T> T execute(TransactionCallback<T> action) {
                transactionsRun.incrementAndGet();
                return base.execute(action);
              }
            },
            clock);
    ConnectionId id = new ConnectionId("rot");
    ConnectionId other = new ConnectionId("other");
    counted.insert(id, values("r", "r", Map.of("sslmode", "require", "app", "qh")));
    counted.insert(other, values("o", "o", Map.of("x", "1")));
    Map<String, Object> before = rawRow(jdbcClient, id);
    Map<String, Object> otherBefore = rawRow(jdbcClient, other);
    clock.set(T0.plus(Duration.ofHours(5)));
    transactionsRun.set(0);

    assertThat(counted.replaceEncryptedPassword(id, 1, CIPHERTEXT, REENCRYPTED)).isTrue();

    assertThat(transactionsRun).as("짧은 트랜잭션 하나").hasValue(1);
    Map<String, Object> after = rawRow(jdbcClient, id);
    assertThat(after.get("encrypted_password")).isEqualTo(REENCRYPTED);
    assertThat(((Number) after.get("row_version")).longValue()).isEqualTo(2);
    Map<String, Object> rest = new LinkedHashMap<>(after);
    Map<String, Object> restBefore = new LinkedHashMap<>(before);
    for (String changed : List.of("encrypted_password", "row_version")) {
      rest.remove(changed);
      restBefore.remove(changed);
    }
    assertThat(rest).as("updated_at, created_at 과 다른 열은 그대로다").isEqualTo(restBefore);
    assertThat(after.get("updated_at")).isEqualTo(T0_TEXT);
    assertThat(optionRows(jdbcClient, id))
        .containsExactly(List.of("app", "qh"), List.of("sslmode", "require"));
    assertThat(rawRow(jdbcClient, other)).as("다른 행은 그대로다").isEqualTo(otherBefore);
    StoredConnectionRow read = counted.find(id).orElseThrow();
    assertThat(read.version()).isEqualTo(2);
    assertThat(read.updatedAt()).isEqualTo(Instant.parse(T0_TEXT));
    assertThat(read.values().encryptedPassword()).isEqualTo(REENCRYPTED);

    assertStoreFailure(() -> counted.update(id, 1, values("x", "x", Map.of())))
        .as("버전이 늘었으므로 옛 버전의 수정은 충돌이다")
        .isEqualTo(Kind.VERSION_CONFLICT);
    assertThat(counted.update(id, 2, values("x", "x", Map.of())).version()).isEqualTo(3);
  }

  @Test
  void aMismatchingVersionValueOrIdIsNotAppliedAndWritesNothing() {
    ConnectionId id = new ConnectionId("cas");
    repository.insert(id, values("c", "c", Map.of("o", "1")));
    repository.update(id, 1, values("c", "c", Map.of("o", "2")));
    Map<String, Object> before = rawRow(jdbcClient, id);

    assertThat(repository.replaceEncryptedPassword(id, 1, CIPHERTEXT, REENCRYPTED))
        .as("옛 버전")
        .isFalse();
    assertThat(repository.replaceEncryptedPassword(id, 3, CIPHERTEXT, REENCRYPTED))
        .as("없는 버전")
        .isFalse();
    assertThat(repository.replaceEncryptedPassword(id, 2, "qh1.k1.b3RoZXI", REENCRYPTED))
        .as("다른 저장 값")
        .isFalse();
    assertThat(
            repository.replaceEncryptedPassword(
                id, 2, CIPHERTEXT.toUpperCase(Locale.ROOT), REENCRYPTED))
        .as("저장 값은 바이트로 비교한다")
        .isFalse();
    assertThat(
            repository.replaceEncryptedPassword(
                new ConnectionId("nope"), 2, CIPHERTEXT, REENCRYPTED))
        .as("없는 행")
        .isFalse();

    assertThat(rawRow(jdbcClient, id)).isEqualTo(before);
    assertThat(optionRows(jdbcClient, id)).containsExactly(List.of("o", "2"));
    assertThat(count(jdbcClient, "database_connection")).isEqualTo(1);
  }

  @Test
  void aForcedFailureDuringTheReplaceLeavesNothingAndTheNextReplaceCommits() throws Exception {
    ConnectionId id = new ConnectionId("forced");
    repository.insert(id, values("f", "f", Map.of("o", "1")));
    Map<String, Object> before = rawRow(jdbcClient, id);
    // 시험 전용 트리거: 이 값으로 바꾸면 옵션 행을 하나 쓴 다음 문장이 실패한다.
    jdbcClient
        .sql(
            "CREATE TRIGGER boom AFTER UPDATE OF encrypted_password ON database_connection"
                + " WHEN NEW.encrypted_password = 'qh1.k9.Ym9vbQ' BEGIN"
                + " INSERT INTO database_connection_option VALUES (NEW.connection_id, 'trace', 'x');"
                + " SELECT RAISE(ABORT, 'boom'); END")
        .update();

    assertStoreFailure(
            () -> repository.replaceEncryptedPassword(id, 1, CIPHERTEXT, "qh1.k9.Ym9vbQ"))
        .isEqualTo(Kind.FAILED);
    assertStoreFailure(() -> repository.replaceEncryptedPassword(id, 1, CIPHERTEXT, "plaintext"))
        .as("저장 형식의 CHECK 를 어기는 값")
        .isEqualTo(Kind.FAILED);
    assertThat(rawRow(jdbcClient, id)).as("아무것도 남지 않는다").isEqualTo(before);
    assertThat(optionRows(jdbcClient, id)).containsExactly(List.of("o", "1"));

    for (int i = 0; i < POOL_SIZE; i++) {
      // 풀의 모든 연결을 한 번씩 쓴다: 실패한 쓰기가 연결을 트랜잭션 안에 남기지 않았다.
      String next = i % 2 == 0 ? REENCRYPTED : CIPHERTEXT;
      String expected = i % 2 == 0 ? CIPHERTEXT : REENCRYPTED;
      assertThat(repository.replaceEncryptedPassword(id, 1 + i, expected, next)).isTrue();
    }
    try (Connection plain = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = plain.createStatement();
        var rows =
            statement.executeQuery(
                "SELECT encrypted_password, row_version FROM database_connection"
                    + " WHERE connection_id = 'forced'")) {
      assertThat(rows.next()).isTrue();
      assertThat(rows.getString(1)).as("다른 연결에서도 보인다 (커밋했다)").isEqualTo(CIPHERTEXT);
      assertThat(rows.getLong(2)).isEqualTo(1 + POOL_SIZE);
    }
  }

  /**
   * AC7 (저장소): 다시 암호화가 행을 읽은 뒤 수정(저장 값을 그대로 두는 KEEP 이라도)이 커밋되면 바꾸지 않는다. 다시 암호화가 먼저 커밋되면 그 전에 읽은 버전의
   * 수정은 VERSION_CONFLICT 다.
   */
  @Test
  void anUpdateCommittedAfterTheReadWinsAndAReplaceCommittedFirstMakesTheStaleUpdateAConflict() {
    ConnectionId id = new ConnectionId("race");
    repository.insert(id, values("r", "r", Map.of()));
    StoredConnectionRow readForReencryption = repository.find(id).orElseThrow();

    StoredConnectionRow updated = repository.update(id, 1, values("renamed", "renamed", Map.of()));
    assertThat(
            repository.replaceEncryptedPassword(
                id,
                readForReencryption.version(),
                readForReencryption.values().encryptedPassword(),
                REENCRYPTED))
        .isFalse();
    assertThat(repository.find(id)).contains(updated);

    StoredConnectionRow readByTheAdmin = repository.find(id).orElseThrow();
    assertThat(repository.replaceEncryptedPassword(id, 2, CIPHERTEXT, REENCRYPTED)).isTrue();
    assertStoreFailure(
            () -> repository.update(id, readByTheAdmin.version(), values("x", "x", Map.of())))
        .isEqualTo(Kind.VERSION_CONFLICT);
    StoredConnectionRow now = repository.find(id).orElseThrow();
    assertThat(now.values().encryptedPassword()).isEqualTo(REENCRYPTED);
    assertThat(now.values().name()).isEqualTo("renamed");
    assertThat(now.version()).isEqualTo(3);
  }

  // --- AC4: delete, 외래 키 ---

  @Test
  void deleteRemovesTheRowAndItsOptionsThroughTheCascadeAndAMissingIdIsNotFound() {
    assertThat(jdbcClient.sql("PRAGMA foreign_keys").query(Integer.class).single())
        .as("풀 연결은 foreign_keys=ON")
        .isEqualTo(1);
    ConnectionId gone = new ConnectionId("gone");
    ConnectionId kept = new ConnectionId("kept");
    repository.insert(gone, values("g", "g", Map.of("a", "1", "b", "2")));
    StoredConnectionRow keptRow = repository.insert(kept, values("k", "k", Map.of("a", "9")));

    repository.delete(gone);

    assertThat(repository.find(gone)).isEmpty();
    assertThat(optionRows(jdbcClient, gone)).as("ON DELETE CASCADE").isEmpty();
    assertThat(repository.findAll()).containsExactly(keptRow);
    assertThat(optionRows(jdbcClient, kept)).containsExactly(List.of("a", "9"));
    assertStoreFailure(() -> repository.delete(gone)).isEqualTo(Kind.NOT_FOUND);
    assertThatThrownBy(
            () ->
                jdbcClient
                    .sql("INSERT INTO database_connection_option VALUES ('gone', 'a', '1')")
                    .update())
        .as("부모 행이 없는 옵션 행은 외래 키가 막는다")
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("FOREIGN KEY constraint failed");
  }

  // --- P2-06b AC17, AC18(어댑터): SQL 정의가 쓰는 접속 ---

  @Test
  void aConnectionThatADefinitionUsesIsNotDeletedAndKeepsItsType() {
    ConnectionId used = new ConnectionId("used");
    ConnectionId free = new ConnectionId("free");
    repository.insert(used, values("u", "u", Map.of("o", "1", "p", "2")));
    repository.insert(free, values("f", "f", Map.of()));
    saveDefinition("d1", 1, used);
    saveDefinition("d2", 1, used);
    List<List<Map<String, Object>>> before = everything();

    assertStoreFailure(() -> repository.delete(used)).isEqualTo(Kind.IN_USE);
    assertStoreFailure(() -> repository.update(used, 1, ofType("MARIADB", "u")))
        .isEqualTo(Kind.IN_USE);
    assertStoreFailure(() -> repository.update(used, 2, ofType("MARIADB", "u")))
        .as("버전이 먼저다")
        .isEqualTo(Kind.VERSION_CONFLICT);
    assertStoreFailure(() -> repository.update(used, 1, ofType("MARIADB", "f")))
        .as("이름보다 먼저다")
        .isEqualTo(Kind.IN_USE);
    assertThat(everything()).as("아무것도 쓰지 않았다").isEqualTo(before);

    // 종류가 그대로면 쓰이는 접속도 고칠 수 있고, 비밀번호만 바꿀 수도 있다.
    assertThat(repository.update(used, 1, values("new", "new", Map.of("q", "3"))).version())
        .isEqualTo(2);
    assertThat(repository.replaceEncryptedPassword(used, 2, CIPHERTEXT, REENCRYPTED)).isTrue();
    // 쓰이지 않는 접속은 종류를 바꾸고 지울 수 있다.
    repository.update(free, 1, ofType("MARIADB", "f"));
    repository.delete(free);

    jdbcClient.sql("DELETE FROM sql_definition WHERE definition_id = 'd1'").update();
    assertStoreFailure(() -> repository.delete(used)).as("하나 남았다").isEqualTo(Kind.IN_USE);
    jdbcClient.sql("DELETE FROM sql_definition").update();
    repository.update(used, 3, ofType("MARIADB", "new"));
    repository.delete(used);
    assertThat(repository.findAll()).isEmpty();
  }

  @Test
  void aConnectionThatOnlyAnOldVersionUsedIsFree() {
    ConnectionId old = new ConnectionId("old");
    ConnectionId now = new ConnectionId("now");
    repository.insert(old, values("o", "o", Map.of()));
    repository.insert(now, values("n", "n", Map.of()));
    saveDefinition("d1", 1, old);
    saveDefinition("d1", 2, now);

    repository.update(old, 1, ofType("MARIADB", "o"));
    repository.delete(old);
    assertStoreFailure(() -> repository.delete(now)).isEqualTo(Kind.IN_USE);
  }

  /**
   * 둘째 층(V3 의 트리거)만 막은 쓰기는 FAILED 이고 아무것도 남기지 않는다. 검사와 쓰기 사이에 정의가 생기는 일은 없으므로, 쓰는 순간에 정의를 공개하는 시험
   * 전용 트리거로 흉내 낸다.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"DELETE", "UPDATE OF database_type"})
  void whenOnlyATriggerOfV3RefusesTheWriteItIsAStoreFailure(String write) {
    ConnectionId id = new ConnectionId("late");
    repository.insert(id, values("l", "l", Map.of("o", "1")));
    jdbcClient
        .sql(
            "CREATE TRIGGER late_use BEFORE "
                + write
                + " ON database_connection BEGIN "
                + String.join("; ", definitionSql("d1", 1, "late"))
                + "; END")
        .update();
    List<List<Map<String, Object>>> before = everything();

    assertStoreFailure(
            () -> {
              if (write.equals("DELETE")) {
                repository.delete(id);
              } else {
                repository.update(id, 1, ofType("MARIADB", "l"));
              }
            })
        .isEqualTo(Kind.FAILED);
    assertThat(everything()).isEqualTo(before);
  }

  /** 도구가 잃게 한 쓰이는 접속의 ID 로는 옛 종류만 넣을 수 있다 (D-P206b-7). 다른 종류는 트리거만 막으므로 FAILED 다. */
  @Test
  void anIdThatADefinitionStillUsesTakesOnlyItsOldType() throws Exception {
    ConnectionId lost = new ConnectionId("lost");
    ConnectionId other = new ConnectionId("other");
    repository.insert(lost, values("l", "l", Map.of()));
    repository.insert(other, values("o", "o", Map.of()));
    saveDefinition("d1", 1, lost);
    try (Connection tool = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = tool.createStatement()) {
      statement.execute(
          "UPDATE OR REPLACE database_connection SET name_key = 'l' WHERE connection_id = 'other'");
    }
    assertThat(repository.find(lost)).isEmpty();
    List<List<Map<String, Object>>> before = everything();

    // AC33: 없는 접속은 정의가 아직 그 ID 를 써도 IN_USE 가 아니라 NOT_FOUND 다. 고칠 때도 같다.
    assertStoreFailure(() -> repository.delete(lost)).isEqualTo(Kind.NOT_FOUND);
    assertStoreFailure(() -> repository.update(lost, 1, ofType("MARIADB", "l")))
        .isEqualTo(Kind.NOT_FOUND);
    assertStoreFailure(() -> repository.insert(lost, ofType("MARIADB", "again")))
        .isEqualTo(Kind.FAILED);
    assertThat(everything()).isEqualTo(before);

    repository.insert(lost, ofType("POSTGRESQL", "again"));
    assertThat(jdbcClient.sql("PRAGMA foreign_key_check").query().listOfRows()).isEmpty();
    assertStoreFailure(() -> repository.delete(lost)).isEqualTo(Kind.IN_USE);
  }

  // --- AC7(어댑터): CHECK 를 통과하지만 도메인 규칙을 어기는 행 ---

  @ParameterizedTest(name = "[{index}] {0}")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      value = {
        "host a/b                | UPDATE database_connection SET host = 'a/b'",
        "empty name              | UPDATE database_connection SET connection_name = ''",
        "name key mismatch       | UPDATE database_connection SET name_key = 'not-the-key'",
        "unsupported type        | UPDATE database_connection SET database_type = 'ORACLE'",
        "username control char   | UPDATE database_connection SET username = char(117, 7)",
        "sslmode bogus           | UPDATE database_connection_option SET option_value = 'bogus'",
        "unknown option name     | INSERT INTO database_connection_option VALUES ('raw', 'zz', '1')",
      })
  void rowsThatPassTheChecksButBreakDomainRulesAreReturnedRawAndCanBeRepairedOrDeleted(
      String description, String edit) {
    ConnectionId valid = new ConnectionId("valid");
    StoredConnectionRow validRow = repository.insert(valid, values("ok", "ok", Map.of()));
    ConnectionId raw = new ConnectionId("raw");
    repository.insert(raw, values("raw", "raw", Map.of("sslmode", "require")));

    assertThat(
            jdbcClient
                .sql(edit + (edit.startsWith("UPDATE") ? " WHERE connection_id = 'raw'" : ""))
                .update())
        .as(description)
        .isEqualTo(1);

    StoredConnectionRow edited = repository.find(raw).orElseThrow();
    Map<String, Object> stored = rawRow(jdbcClient, raw);
    assertThat(edited.values().host()).isEqualTo(stored.get("host"));
    assertThat(edited.values().name()).isEqualTo(stored.get("connection_name"));
    assertThat(edited.values().nameKey()).isEqualTo(stored.get("name_key"));
    assertThat(edited.values().databaseType()).isEqualTo(stored.get("database_type"));
    assertThat(edited.values().username()).isEqualTo(stored.get("username"));
    assertThat(edited.values().options().entrySet())
        .extracting(entry -> List.of(entry.getKey(), entry.getValue()))
        .containsExactlyElementsOf(optionRows(jdbcClient, raw));
    assertThat(repository.findAll()).containsExactlyInAnyOrder(validRow, edited);

    StoredConnectionRow repaired =
        repository.update(raw, 1, values("raw", "raw", Map.of("sslmode", "require")));
    assertThat(repository.find(raw)).contains(repaired);
    repository.delete(raw);
    assertThat(repository.findAll()).containsExactly(validRow);
  }

  @Test
  void aRowThatBreaksTheDomainRulesCanBeDeletedWithoutRepair() {
    ConnectionId raw = new ConnectionId("raw");
    repository.insert(raw, values("raw", "raw", Map.of("o", "1")));
    jdbcClient.sql("UPDATE database_connection SET host = 'a/b', database_type = 'MSSQL'").update();

    repository.delete(raw);

    assertThat(count(jdbcClient, "database_connection")).isZero();
    assertThat(count(jdbcClient, "database_connection_option")).isZero();
  }

  // --- F1: CHECK 제약 ---

  @ParameterizedTest(name = "[{index}] {0} = {1}")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      value = {
        "port                   | 0",
        "port                   | 65536",
        "port                   | 'abc'",
        "connect_timeout_millis | 999",
        "connect_timeout_millis | 120001",
        "max_pool_size          | 0",
        "max_pool_size          | 21",
        "enabled                | 2",
        "enabled                | -1",
        "row_version            | 0",
        "database_type          | 'SYBASE'",
        "database_type          | 'postgresql'",
        "encrypted_password     | 'plain-secret'",
        "encrypted_password     | ''",
        "encrypted_password     | 'qh1.k1.'",
        "encrypted_password     | 'qh1..abc'",
        "encrypted_password     | 'qh0.k1.abc'",
        "encrypted_password     | 'qh1.k1.a b'",
        "created_at             | '2026-01-02 03:04:05'",
        "created_at             | '2026-01-02T03:04:05.123Z'",
        "created_at             | '2026-13-01T00:00:00.000000Z'",
        "updated_at             | '2026-01-32T00:00:00.000000Z'",
        "updated_at             | '2026-01-01T25:00:00.000000Z'",
        "connection_id          | ''",
        "connection_id          | '-starts-with-dash'",
        "connection_id          | 'has space'",
        "connection_id          | 'dot.ted'",
        "connection_id          | 'é'",
        "connection_id          | char(97, 0, 98)",
        "connection_id          | 'a1234567890123456789012345678901234567890123456789012345678901_-x'",
        "name_key               | NULL",
        "host                   | NULL",
      })
  void theChecksRefuseValuesOutsideTheStorageFormat(String column, String sqlValue) {
    insertRawRow(jdbcClient, "target", "target");

    assertThatThrownBy(() -> jdbcClient.sql(writeOf(column, sqlValue)).update())
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("SQLITE_CONSTRAINT")
        .as("형식이 막는다. V3 의 트리거가 먼저 막으면 CHECK 를 보지 못한다")
        .hasMessageNotContaining("SQLITE_CONSTRAINT_TRIGGER");
    assertThat(rawRow(jdbcClient, new ConnectionId("target")))
        .containsEntry("row_version", 1)
        .containsEntry("created_at", T0_TEXT);
  }

  @ParameterizedTest(name = "[{index}] {0} = {1}")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      value = {
        "port                   | 1",
        "port                   | 65535",
        "connect_timeout_millis | 1000",
        "connect_timeout_millis | 120000",
        "max_pool_size          | 1",
        "max_pool_size          | 20",
        "enabled                | 0",
        "row_version            | 9007199254740993",
        "database_type          | 'MSSQL'",
        "encrypted_password     | 'qh1.0123456789abcdef.AbC_-09'",
        "encrypted_password     | 'qh2.k.x'",
        "created_at             | '0001-01-01T00:00:00.000000Z'",
        "updated_at             | '9999-12-31T23:59:59.999999Z'",
        "connection_id          | 'a_-Z9'",
        "connection_id          | 'a1234567890123456789012345678901234567890123456789012345678901_-'",
      })
  void theChecksAcceptTheBoundariesOfTheStorageFormat(String column, String sqlValue) {
    insertRawRow(jdbcClient, "target", "target");

    assertThat(jdbcClient.sql(writeOf(column, sqlValue)).update()).isEqualTo(1);
    if (column.equals("connection_id")) {
      jdbcClient.sql("DELETE FROM database_connection WHERE connection_id = 'target'").update();
    }
    assertThat(repository.findAll()).hasSize(1);
  }

  /** target 의 열 하나를 고치는 문장. ID 는 V3 부터 고칠 수 없으므로 그 ID 로 베껴 넣는다. */
  private static String writeOf(String column, String sqlValue) {
    return column.equals("connection_id")
        ? copyAs(sqlValue)
        : "UPDATE database_connection SET "
            + column
            + " = "
            + sqlValue
            + " WHERE connection_id = 'target'";
  }

  /** 하나뿐인 접속 행을 다른 ID 로 베껴 넣는 문장. */
  private static String copyAs(String sqlId) {
    return "INSERT INTO database_connection SELECT "
        + sqlId
        + ", 'copy', 'copy', database_type, host, port, database_name, username,"
        + " encrypted_password, connect_timeout_millis, max_pool_size, enabled, row_version,"
        + " created_at, updated_at FROM database_connection";
  }

  @Test
  void theOptionTableKeepsOptionNamesCaseSensitiveAndUniquePerConnection() {
    insertRawRow(jdbcClient, "target", "target");
    jdbcClient
        .sql("INSERT INTO database_connection_option VALUES ('target', 'sslmode', 'a')")
        .update();
    jdbcClient
        .sql("INSERT INTO database_connection_option VALUES ('target', 'sslMode', 'b')")
        .update();

    assertThatThrownBy(
            () ->
                jdbcClient
                    .sql("INSERT INTO database_connection_option VALUES ('target', 'sslmode', 'c')")
                    .update())
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("UNIQUE constraint failed");
    assertThat(repository.find(new ConnectionId("target")).orElseThrow().values().options())
        .containsExactly(Map.entry("sslMode", "b"), Map.entry("sslmode", "a"));
  }

  // --- 읽을 수 없는 행은 FAILED (CHECK 를 끈 직접 SQL 로만 만들 수 있다) ---

  @ParameterizedTest(name = "[{index}] {0}")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      value = {
        "unparseable created_at | UPDATE database_connection SET created_at = 'garbage'",
        "hour 24:30             | UPDATE database_connection SET updated_at = '2026-01-01T24:30:00.000000Z'",
        "version 0              | UPDATE database_connection SET row_version = 0",
        "id outside the rule    | ID '-bad'",
      })
  void aRowThatCannotBeBuiltIsAStoreFailureNotAnotherException(String description, String edit)
      throws Exception {
    insertRawRow(jdbcClient, "broken", "broken");
    try (Connection raw = DriverManager.getConnection(store.layout().plainJdbcUrl());
        Statement statement = raw.createStatement()) {
      statement.execute("PRAGMA ignore_check_constraints = ON");
      if (edit.startsWith("ID ")) {
        // ID 는 고칠 수 없으므로(V3) 그 ID 로 베껴 넣고 처음 행을 지운다.
        assertThat(statement.executeUpdate(copyAs(edit.substring(3)))).isEqualTo(1);
        assertThat(
                statement.executeUpdate(
                    "DELETE FROM database_connection WHERE connection_id = 'broken'"))
            .isEqualTo(1);
      } else {
        assertThat(statement.executeUpdate(edit)).as(description).isEqualTo(1);
      }
    }

    assertStoreFailure(() -> repository.findAll()).isEqualTo(Kind.FAILED);
    String id =
        jdbcClient
            .sql("SELECT connection_id FROM database_connection")
            .query(String.class)
            .single();
    if (!id.startsWith("-")) {
      assertStoreFailure(() -> repository.find(new ConnectionId(id))).isEqualTo(Kind.FAILED);
    }
  }

  @Test
  void nullArgumentsAreRefusedBeforeAnyStoreAccess() {
    Values values = values("n", "n", Map.of());
    ConnectionId id = new ConnectionId("n");
    assertThatThrownBy(() -> repository.insert(null, values))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.insert(id, null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.find(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.update(null, 1, values))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.update(id, 1, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.delete(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.replaceEncryptedPassword(null, 1, CIPHERTEXT, REENCRYPTED))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.replaceEncryptedPassword(id, 1, null, REENCRYPTED))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> repository.replaceEncryptedPassword(id, 1, CIPHERTEXT, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new JdbcConnectionRepository(null, transactions(dataSource), clock))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new JdbcConnectionRepository(jdbcClient, null, clock))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () -> new JdbcConnectionRepository(jdbcClient, transactions(dataSource), null))
        .isInstanceOf(NullPointerException.class);
    assertThat(count(jdbcClient, "database_connection")).isZero();
  }

  private void saveDefinition(String id, int version, ConnectionId connection) {
    transactions(dataSource)
        .executeWithoutResult(
            status ->
                definitionSql(id, version, connection.value())
                    .forEach(sql -> assertThat(jdbcClient.sql(sql).update()).isEqualTo(1)));
  }

  /** 접속과 정의의 모든 테이블의 모든 행. */
  private List<List<Map<String, Object>>> everything() {
    return Stream.of(
            "database_connection",
            "database_connection_option",
            "sql_definition",
            "sql_definition_version")
        .map(
            table ->
                jdbcClient.sql("SELECT * FROM " + table + " ORDER BY 1, 2").query().listOfRows())
        .toList();
  }

  // --- 도우미 (SqliteTransactionBoundaryTest 도 쓴다) ---

  /** PostgreSQL 접속을 쓰는 SQL 정의의 한 버전을 공개하는 문장들. 순서대로 한 트랜잭션에서 돌린다. */
  static List<String> definitionSql(String id, int version, String connectionId) {
    List<String> sql = new ArrayList<>();
    if (version == 1) {
      sql.add(
          "INSERT INTO sql_definition (definition_id, sql_code, connection_id, current_version,"
              + " created_at) VALUES ('%s', 'code_%s', '%s', 0, '%s')"
                  .formatted(id, id, connectionId, T0_TEXT));
    }
    sql.add(
        "INSERT INTO sql_definition_version (definition_id, version, sql_code, sql_name,"
            + " connection_id, database_type, enabled, parameter_count, saved_at, sql_content)"
            + " VALUES ('%s', %d, 'code_%s', 'name', '%s', 'POSTGRESQL', 1, 0, '%s', 'SELECT 1')"
                .formatted(id, version, id, connectionId, T0_TEXT));
    sql.add(
        "UPDATE sql_definition SET current_version = %d, connection_id = '%s'"
                .formatted(version, connectionId)
            + " WHERE definition_id = '%s'".formatted(id));
    return sql;
  }

  /** 종류만 다른 접속 값. 이름 키는 이름과 같다. */
  static Values ofType(String databaseType, String name) {
    Values v = values(name, name, Map.of());
    return new Values(
        v.name(),
        v.nameKey(),
        databaseType,
        v.host(),
        v.port(),
        v.databaseName(),
        v.username(),
        v.connectTimeoutMillis(),
        v.maxPoolSize(),
        v.enabled(),
        v.options(),
        v.encryptedPassword());
  }

  static HikariDataSource pool(OpenedMetadataStore store, String name, int size) {
    HikariDataSource pool = new HikariDataSource();
    pool.setJdbcUrl(store.jdbcUrl());
    pool.setPoolName(name);
    pool.setMaximumPoolSize(size);
    pool.setConnectionTimeout(10_000);
    return pool;
  }

  /** 저장소가 쓸 트랜잭션(JdbcConnectionRepository.transactionManager 위의 TransactionTemplate, app 과 같다). */
  static TransactionOperations transactions(HikariDataSource dataSource) {
    return new TransactionTemplate(JdbcConnectionRepository.transactionManager(dataSource));
  }

  static Values values(String name, String nameKey, Map<String, String> options) {
    return new Values(
        name,
        nameKey,
        "POSTGRESQL",
        "db-01.example.com",
        5432,
        "app_db",
        "app_user",
        5_000L,
        5,
        true,
        options,
        CIPHERTEXT);
  }

  /** 저장소를 거치지 않고 CHECK 를 통과하는 행 하나를 넣는다 (row_version 1, 시각 T0). */
  static void insertRawRow(JdbcClient jdbcClient, String id, String nameKey) {
    jdbcClient
        .sql(
            "INSERT INTO database_connection VALUES (:id, :id, :nameKey, 'POSTGRESQL', 'h', 5432,"
                + " 'd', 'u', :cipher, 5000, 5, 1, 1, :t0, :t0)")
        .param("id", id)
        .param("nameKey", nameKey)
        .param("cipher", CIPHERTEXT)
        .param("t0", T0_TEXT)
        .update();
  }

  static Map<String, Object> rawRow(JdbcClient jdbcClient, ConnectionId id) {
    return jdbcClient
        .sql("SELECT * FROM database_connection WHERE connection_id = :id")
        .param("id", id.value())
        .query()
        .singleRow();
  }

  static List<List<String>> optionRows(JdbcClient jdbcClient, ConnectionId id) {
    return jdbcClient
        .sql(
            "SELECT option_name, option_value FROM database_connection_option"
                + " WHERE connection_id = :id ORDER BY option_name")
        .param("id", id.value())
        .query((rs, n) -> List.of(rs.getString(1), rs.getString(2)))
        .list();
  }

  static long count(JdbcClient jdbcClient, String table) {
    return jdbcClient.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
  }

  /** 저장소 예외인지(원인 없음, 다른 예외 형식 아님) 확인하고 그 분류를 돌려준다. */
  static org.assertj.core.api.ObjectAssert<Kind> assertStoreFailure(ThrowingCallable call) {
    AtomicReference<Throwable> thrown = new AtomicReference<>();
    assertThatThrownBy(call)
        .isExactlyInstanceOf(ConnectionStoreException.class)
        .hasNoCause()
        .satisfies(thrown::set);
    assertThat(thrown.get().getSuppressed()).isEmpty();
    ConnectionStoreException failure = (ConnectionStoreException) thrown.get();
    assertThat(failure.getMessage()).isEqualTo(failure.kind().message());
    return org.assertj.core.api.Assertions.assertThatObject(failure.kind());
  }

  /** 바꿀 수 있는 시계. 시간대는 Asia/Seoul 이다 (저장소는 시간대를 쓰지 않아야 한다). */
  static final class TestClock extends Clock {
    private volatile Instant now;

    TestClock(Instant now) {
      this.now = now;
    }

    void set(Instant instant) {
      now = instant;
    }

    @Override
    public ZoneId getZone() {
      return SEOUL;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
