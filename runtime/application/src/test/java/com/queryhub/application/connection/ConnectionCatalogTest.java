package com.queryhub.application.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.application.connection.ConnectionCatalog.KeyReport;
import com.queryhub.application.connection.ConnectionCatalog.ListEntry;
import com.queryhub.application.connection.ConnectionCatalog.ReencryptionResult;
import com.queryhub.application.connection.InMemoryConnectionRepository.Method;
import com.queryhub.application.connection.PasswordRebindPolicy.Decision;
import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.secret.SecretCipherException.Reason;
import com.queryhub.application.secret.SecretContext;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionDraft;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.connection.TlsModeOrder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P1-08b F4, F6, F9, F10, F11: 메모리 저장소, 기록하는 암호기, 가짜 Provider 와 풀로 카탈로그를 시험한다. AC10 의 15 경우, AC6,
 * AC7 (유스케이스 부분), AC11 (PASSWORD_KEY_UNKNOWN), AC12, AC13 (모든 Reason), AC14 (3) (순서), AC15 (쓰기 뒤에만
 * 풀 닫기).
 *
 * <p>모든 테스트가 끝날 때 {@link #nothingLeakedAndEveryPlaintextArrayWasZeroed()} 가 확인한다: String 경로를 쓰지
 * 않았고, 암호기에 넘긴 배열과 암호기가 돌려준 배열이 모두 0 으로 덮였고, 붙잡은 로그(모든 수준)와 카탈로그 예외에 비밀번호와 암호문이 없고, 호출한 쪽의 비밀번호를
 * 지우지 않았다.
 */
class ConnectionCatalogTest {

  private static final TlsModeOrder PG_ORDER = PasswordRebindPolicyTest.PG_ORDER;
  private static final TlsModeOrder MARIADB_ORDER = PasswordRebindPolicyTest.MARIADB_ORDER;

  private static final String UUID_V4 =
      "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  /** 테스트가 독립적으로 적은 암호기 실패의 분류 (F6). */
  private static final Map<Reason, Kind> REASON_KINDS =
      Map.of(
          Reason.UNKNOWN_KEY, Kind.PASSWORD_KEY_UNKNOWN,
          Reason.AUTHENTICATION_FAILED, Kind.PASSWORD_DAMAGED,
          Reason.MALFORMED, Kind.PASSWORD_DAMAGED,
          Reason.UNSUPPORTED_VERSION, Kind.PASSWORD_DAMAGED,
          Reason.PLAINTEXT_TOO_LONG, Kind.INVALID_PASSWORD,
          Reason.INVALID_PLAINTEXT, Kind.INVALID_PASSWORD);

  /** 테스트가 독립적으로 적은 저장소 실패의 분류. */
  private static final Map<ConnectionStoreException.Kind, Kind> STORE_KINDS =
      Map.of(
          ConnectionStoreException.Kind.NOT_FOUND, Kind.NOT_FOUND,
          ConnectionStoreException.Kind.NAME_TAKEN, Kind.NAME_TAKEN,
          ConnectionStoreException.Kind.VERSION_CONFLICT, Kind.VERSION_CONFLICT,
          ConnectionStoreException.Kind.IN_USE, Kind.CONNECTION_IN_USE,
          ConnectionStoreException.Kind.BUSY, Kind.STORE_BUSY,
          ConnectionStoreException.Kind.FAILED, Kind.STORE_FAILED);

  private final List<String> events = new ArrayList<>();
  private final String secret = UUID.randomUUID().toString();
  private final String newSecret = UUID.randomUUID().toString();
  private final InMemoryConnectionRepository repository =
      new InMemoryConnectionRepository(events::add);
  private final RecordingSecretCipher cipher = new RecordingSecretCipher(events::add);
  private final FakeProvider postgres =
      new FakeProvider(
          DatabaseType.POSTGRESQL,
          PG_ORDER,
          Map.of(
              "sslmode",
              Set.copyOf(PG_ORDER.values()),
              "applicationName",
              Set.of("qh", "qh-admin")));
  private final FakeProvider mariadb =
      new FakeProvider(
          DatabaseType.MARIADB,
          MARIADB_ORDER,
          Map.of("sslMode", Set.copyOf(MARIADB_ORDER.values())));
  private final FakePools pools = new FakePools();
  private final TestConnectionUseCase providers =
      new TestConnectionUseCase(List.of(postgres, mariadb));
  private final ConnectionCatalog catalog =
      new ConnectionCatalog(repository, cipher, providers, pools);
  private final List<ConnectionCatalogException> caught = new ArrayList<>();
  private final List<ConnectionPassword> callerPasswords = new ArrayList<>();
  private LogCapture logs;

  @BeforeEach
  void captureLogs() {
    logs = LogCapture.start(ConnectionCatalog.class.getName());
  }

  @AfterEach
  void nothingLeakedAndEveryPlaintextArrayWasZeroed() {
    logs.stop();
    assertThat(cipher.stringPathCalls()).as("String 경로").isZero();
    assertThat(pools.opens).as("풀 열기").isZero();
    for (char[] array : cipher.encryptInputs()) {
      assertZeroed(array);
    }
    for (char[] array : cipher.decryptOutputs()) {
      assertZeroed(array);
    }
    List<String> needles = new ArrayList<>(List.of(secret, newSecret));
    needles.addAll(cipher.produced());
    for (String needle : needles) {
      assertThat(logs.text()).doesNotContain(needle);
      for (ConnectionCatalogException failure : caught) {
        assertThat(failure.getMessage()).doesNotContain(needle);
        assertThat(failure.clientMessage()).doesNotContain(needle);
        assertThat(failure.toString()).doesNotContain(needle);
      }
    }
    assertThat(callerPasswords).noneMatch(ConnectionPassword::isDestroyed);
  }

  // ---- AC10: 새 비밀번호 없는 수정 (1)-(12) ----

  static Stream<Arguments> updatesWithoutAPassword() {
    return Stream.of(
        Arguments.of(
            "(1) type PG -> MariaDB", In.pg(null), In.maria(null), Decision.PASSWORD_REQUIRED),
        // RB1: 종류만 다르다 (PG db-01:5432 -> MariaDB db-01:5432, 같은 사용자와 데이터베이스, 옵션 없음).
        Arguments.of(
            "(1) type only PG -> MariaDB at the same host and port",
            In.pg(null),
            In.pg(null).type(DatabaseType.MARIADB),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(2) host",
            In.pg(null),
            In.pg(null).host("db-02.example.com"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(2) host case only",
            In.pg(null),
            In.pg(null).host("DB-01.example.com"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(2) host IPv6 notation only",
            In.pg(null).host("2001:db8::1"),
            In.pg(null).host("2001:db8:0::1"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of("(3) port", In.pg(null), In.pg(null).port(5433), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(4) username",
            In.pg(null),
            In.pg(null).user("report_user"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(5) PG verify-full -> disable",
            In.pg("verify-full"),
            In.pg("disable"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(5) PG prefer -> allow", In.pg("prefer"), In.pg("allow"), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(5) PG verify-full -> verify-ca",
            In.pg("verify-full"),
            In.pg("verify-ca"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(5) MariaDB verify-ca -> trust",
            In.maria("verify-ca"),
            In.maria("trust"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of("(6) PG absent -> prefer", In.pg(null), In.pg("prefer"), Decision.REENCRYPT),
        Arguments.of(
            "(6) MariaDB disable -> absent",
            In.maria("disable"),
            In.maria(null),
            Decision.REENCRYPT),
        Arguments.of(
            "(7) PG prefer -> verify-full",
            In.pg("prefer"),
            In.pg("verify-full"),
            Decision.REENCRYPT),
        Arguments.of(
            "(7) MariaDB disable -> trust",
            In.maria("disable"),
            In.maria("trust"),
            Decision.REENCRYPT),
        Arguments.of(
            "(8) PG verify-full -> absent",
            In.pg("verify-full"),
            In.pg(null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of("(8) PG disable -> absent", In.pg("disable"), In.pg(null), Decision.REENCRYPT),
        Arguments.of(
            "(8) MariaDB trust -> absent",
            In.maria("trust"),
            In.maria(null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(9) PG absent -> allow", In.pg(null), In.pg("allow"), Decision.PASSWORD_REQUIRED),
        Arguments.of("(9) PG absent -> require", In.pg(null), In.pg("require"), Decision.REENCRYPT),
        Arguments.of(
            "(9) MariaDB absent -> verify-full",
            In.maria(null),
            In.maria("verify-full"),
            Decision.REENCRYPT),
        Arguments.of(
            "(10) databaseName only",
            In.pg("require"),
            In.pg("require").db("app2"),
            Decision.REENCRYPT),
        Arguments.of(
            "(10) a non-TLS option only",
            In.pg("require"),
            In.pg("require").option("applicationName", "qh"),
            Decision.REENCRYPT),
        Arguments.of(
            "(11) databaseName + weaker TLS",
            In.pg("verify-full"),
            In.pg("require").db("app2"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "(12) name only", In.pg("require"), In.pg("require").name("renamed"), Decision.KEEP),
        Arguments.of(
            "(12) timeout only",
            In.pg("require"),
            In.pg("require").timeout(Duration.ofSeconds(30)),
            Decision.KEEP),
        Arguments.of(
            "(12) pool size only", In.pg("require"), In.pg("require").pool(20), Decision.KEEP),
        Arguments.of(
            "(12) enabled only",
            In.maria("trust"),
            In.maria("trust").enabled(false),
            Decision.KEEP),
        Arguments.of(
            "(12) all unbound fields together",
            In.pg("require"),
            In.pg("require").name("other").timeout(Duration.ofSeconds(1)).pool(1).enabled(false),
            Decision.KEEP));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("updatesWithoutAPassword")
  void updateWithoutANewPasswordFollowsTheQ1Matrix(
      String label, In before, In after, Decision expected) {
    StoredConnection created = catalog.create(before.build(), password(secret));
    ConnectionId id = created.id();
    String storedBefore = storedValue(id);
    SecretContext oldContext = ConnectionSecretContexts.password(id, created.settings());
    clearRecorders();

    if (expected == Decision.PASSWORD_REQUIRED) {
      ConnectionCatalogException failure =
          expectFailure(() -> catalog.update(id, 1, after.build(), null), Kind.PASSWORD_REQUIRED);
      assertThat(failure.getMessage())
          .isEqualTo(Kind.PASSWORD_REQUIRED.message())
          .doesNotContain(after.host, after.db, after.user, after.name);
      assertThat(repository.writes()).as("쓰기").isZero();
      assertThat(cipher.decryptContexts()).as("복호화").isEmpty();
      assertThat(cipher.encryptContexts()).as("암호화").isEmpty();
      assertThat(storedValue(id)).isEqualTo(storedBefore);
      assertThat(repository.row(id).orElseThrow().version()).isEqualTo(1);
      assertThat(pools.closed).isEmpty();
      return;
    }

    StoredConnection updated = catalog.update(id, 1, after.build(), null);
    SecretContext newContext = ConnectionSecretContexts.password(id, updated.settings());
    String storedAfter = storedValue(id);
    assertThat(repository.calls()).containsExactly(Method.FIND, Method.UPDATE);
    assertThat(updated.version()).isEqualTo(2);
    assertThat(pools.closed).containsExactly(id);
    if (expected == Decision.REENCRYPT) {
      assertThat(newContext).isNotEqualTo(oldContext);
      assertThat(cipher.decryptContexts()).containsExactly(oldContext);
      assertThat(cipher.encryptContexts()).containsExactly(newContext);
      assertThat(storedAfter).isNotEqualTo(storedBefore);
      assertThat(cipher.contextOf(storedAfter)).isEqualTo(newContext);
      assertThat(cipher.plaintextOf(storedAfter)).isEqualTo(secret);
    } else {
      assertThat(newContext).isEqualTo(oldContext);
      assertThat(cipher.decryptContexts()).isEmpty();
      assertThat(cipher.encryptContexts()).isEmpty();
      assertThat(storedAfter.getBytes(StandardCharsets.UTF_8))
          .isEqualTo(storedBefore.getBytes(StandardCharsets.UTF_8));
    }
    // 저장된 값은 새 설정의 문맥으로 풀린다.
    assertThat(catalog.testStored(id).succeeded()).isTrue();
    assertThat(provider(updated.settings().type()).receivedPasswords).containsExactly(secret);
  }

  @Test
  void case12KeepWorksEvenWhenTheStoredKeyIsUnknown() {
    StoredConnection created = catalog.create(In.pg("require").build(), password(secret));
    ConnectionId id = created.id();
    String foreign =
        cipher.seal(
            RecordingSecretCipher.UNKNOWN_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(id, created.settings()));
    replaceStoredValue(id, foreign);
    clearRecorders();

    StoredConnection updated =
        catalog.update(
            id,
            1,
            In.pg("require")
                .name("renamed")
                .timeout(Duration.ofSeconds(9))
                .pool(3)
                .enabled(false)
                .build(),
            null);

    assertThat(updated.name().value()).isEqualTo("renamed");
    assertThat(updated.enabled()).isFalse();
    assertThat(storedValue(id)).isEqualTo(foreign);
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(cipher.encryptContexts()).isEmpty();
    assertThat(repository.writes()).isEqualTo(1);
    // 그 값으로 시험하면 키를 모른다고 답한다 (AC11).
    expectFailure(() -> catalog.testStored(id), Kind.PASSWORD_KEY_UNKNOWN);
  }

  @Test
  void case13FailuresInTheReencryptBranchWriteNothing() {
    StoredConnection created = catalog.create(In.pg(null).build(), password(secret));
    ConnectionId id = created.id();
    SecretContext oldContext = ConnectionSecretContexts.password(id, created.settings());

    String unknownKey =
        cipher.seal(RecordingSecretCipher.UNKNOWN_KID, secret.toCharArray(), oldContext);
    replaceStoredValue(id, unknownKey);
    clearRecorders();
    expectFailure(
        () -> catalog.update(id, 1, In.pg("verify-full").build(), null), Kind.PASSWORD_KEY_UNKNOWN);
    assertThat(cipher.decryptContexts()).containsExactly(oldContext);
    assertThat(cipher.encryptContexts()).isEmpty();
    assertThat(repository.writes()).isZero();
    assertThat(storedValue(id)).isEqualTo(unknownKey);
    assertThat(pools.closed).isEmpty();

    // 다른 문맥(다른 행)의 값: 인증 실패.
    String otherRow =
        cipher.seal(
            RecordingSecretCipher.CURRENT_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(new ConnectionId("other-row"), created.settings()));
    replaceStoredValue(id, otherRow);
    clearRecorders();
    expectFailure(
        () -> catalog.update(id, 1, In.pg("verify-full").build(), null), Kind.PASSWORD_DAMAGED);
    assertThat(cipher.decryptContexts()).containsExactly(oldContext);
    assertThat(cipher.encryptContexts()).isEmpty();
    assertThat(repository.writes()).isZero();
    assertThat(storedValue(id)).isEqualTo(otherRow);
    assertThat(pools.closed).isEmpty();
  }

  @Test
  void case14AStaleVersionIsAConflictBeforeAnyDecryptOrEncrypt() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    catalog.update(id, 1, In.pg(null).name("second").build(), null);
    String stored = storedValue(id);
    clearRecorders();

    for (long stale : new long[] {1, 3, 0}) {
      expectFailure(
          () -> catalog.update(id, stale, In.pg("verify-full").build(), null),
          Kind.VERSION_CONFLICT);
      expectFailure(
          () -> catalog.update(id, stale, In.pg("disable").build(), password(newSecret)),
          Kind.VERSION_CONFLICT);
    }
    assertThat(repository.calls()).containsOnly(Method.FIND);
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(cipher.encryptContexts()).isEmpty();
    assertThat(storedValue(id)).isEqualTo(stored);
    assertThat(pools.closed).isEmpty();
  }

  // ---- AC10 (15): 새 비밀번호가 있으면 언제나 새 문맥으로 암호화한다 ----

  static Stream<Arguments> updatesWithANewPassword() {
    return Stream.of(
        Arguments.of("type", In.pg("verify-full"), In.maria(null)),
        Arguments.of("host", In.pg("verify-full"), In.pg("verify-full").host("db-09.example.com")),
        Arguments.of("weaker TLS", In.pg("verify-full"), In.pg("disable")),
        Arguments.of("port and username", In.pg(null), In.pg(null).port(6432).user("other")),
        Arguments.of("databaseName", In.pg(null), In.pg(null).db("app2")),
        Arguments.of("nothing bound", In.pg("require"), In.pg("require").name("renamed")));
  }

  @ParameterizedTest(name = "(15) {0}")
  @MethodSource("updatesWithANewPassword")
  void case15ANewPasswordIsEncryptedUnderTheNewContextWithoutDecrypting(
      String label, In before, In after) {
    StoredConnection created = catalog.create(before.build(), password(secret));
    ConnectionId id = created.id();
    // 저장된 값이 모르는 키여도 상관없다: 복호화하지 않는다.
    replaceStoredValue(
        id,
        cipher.seal(
            RecordingSecretCipher.UNKNOWN_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(id, created.settings())));
    clearRecorders();
    ConnectionPassword replacement = password(newSecret);

    StoredConnection updated = catalog.update(id, 1, after.build(), replacement);

    SecretContext newContext = ConnectionSecretContexts.password(id, updated.settings());
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(cipher.encryptContexts()).containsExactly(newContext);
    assertThat(cipher.plaintextOf(storedValue(id))).isEqualTo(newSecret);
    assertThat(cipher.contextOf(storedValue(id))).isEqualTo(newContext);
    assertThat(repository.calls()).containsExactly(Method.FIND, Method.UPDATE);
    assertThat(pools.closed).containsExactly(id);
    assertThat(replacement.isDestroyed()).isFalse();
    // 카탈로그는 사본을 암호화하고 지운다: 호출한 쪽의 비밀번호는 값이 그대로다.
    assertThat(new String(replacement.copyChars())).isEqualTo(newSecret);
  }

  // ---- AC6: 쓰기 전 검사 ----

  static Stream<Arguments> invalidInputs() {
    return Stream.of(
        Arguments.of("empty name", In.pg(null).name(""), Kind.INVALID_SETTINGS, "name"),
        Arguments.of(
            "name with a control character",
            In.pg(null).name("a\u0007b"),
            Kind.INVALID_SETTINGS,
            "name"),
        Arguments.of("null type", In.pg(null).type(null), Kind.INVALID_SETTINGS, "type"),
        Arguments.of("host a/b", In.pg(null).host("a/b"), Kind.INVALID_SETTINGS, "host"),
        Arguments.of("port 0", In.pg(null).port(0), Kind.INVALID_SETTINGS, "port"),
        Arguments.of(
            "databaseName a;b", In.pg(null).db("a;b"), Kind.INVALID_SETTINGS, "databaseName"),
        Arguments.of(
            "username with an unpaired surrogate",
            In.pg(null).user("u\uD800"),
            Kind.INVALID_SETTINGS,
            "username"),
        Arguments.of(
            "timeout 999 ms",
            In.pg(null).timeout(Duration.ofMillis(999)),
            Kind.INVALID_SETTINGS,
            "connectTimeout"),
        Arguments.of("pool size 21", In.pg(null).pool(21), Kind.INVALID_SETTINGS, "maxPoolSize"),
        Arguments.of(
            "option name format",
            In.pg(null).option("1bad", "x"),
            Kind.INVALID_SETTINGS,
            "options"),
        Arguments.of(
            "option outside the allow-list",
            In.pg(null).option("socketFactory", "x"),
            Kind.OPTION_REJECTED,
            "socketFactory"),
        Arguments.of("PG sslmode PREFER", In.pg("PREFER"), Kind.OPTION_REJECTED, "sslmode"),
        Arguments.of("MariaDB sslMode allow", In.maria("allow"), Kind.OPTION_REJECTED, "sslMode"),
        Arguments.of(
            "PG applicationName value",
            In.pg(null).option("applicationName", "evil"),
            Kind.OPTION_REJECTED,
            "applicationName"),
        Arguments.of(
            "ORACLE", In.pg(null).type(DatabaseType.ORACLE), Kind.UNSUPPORTED_DATABASE_TYPE, null),
        Arguments.of(
            "MSSQL", In.pg(null).type(DatabaseType.MSSQL), Kind.UNSUPPORTED_DATABASE_TYPE, null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidInputs")
  void createAndUpdateRefuseInvalidInputBeforeAnyStoreOrCipherCall(
      String label, In invalid, Kind kind, String name) {
    ConnectionId id =
        catalog.create(In.pg("require").name("existing").build(), password(secret)).id();
    clearRecorders();

    List<ConnectionCatalogException> failures =
        List.of(
            expectFailure(() -> catalog.create(invalid.build(), password(secret)), kind),
            expectFailure(() -> catalog.update(id, 1, invalid.build(), null), kind),
            expectFailure(() -> catalog.update(id, 1, invalid.build(), password(newSecret)), kind));

    for (ConnectionCatalogException failure : failures) {
      if (kind == Kind.OPTION_REJECTED) {
        assertThat(failure.rejectedOption()).isEqualTo(name);
        assertThat(failure.field()).isEqualTo("options");
      } else {
        assertThat(failure.field()).isEqualTo(name);
      }
      for (String value : invalid.values()) {
        if (value != null && value.length() > 1 && !(name != null && name.contains(value))) {
          assertThat(failure.getMessage()).doesNotContain(value);
        }
      }
    }
    assertThat(repository.calls()).as("저장소 호출").isEmpty();
    assertThat(cipher.encryptContexts()).as("암호화").isEmpty();
    assertThat(cipher.decryptContexts()).as("복호화").isEmpty();
    assertThat(pools.closed).isEmpty();
  }

  // ---- AC7 (유스케이스 부분), F10: 저장소 밖에서 바뀐 행 ----

  static Stream<Arguments> invalidRows() {
    return Stream.of(
        Arguments.of("host a/b", "host", "a/b", "host"),
        Arguments.of("sslmode bogus", "options", Map.of("sslmode", "bogus"), "options"),
        Arguments.of("unknown option", "options", Map.of("socketFactory", "x"), "options"),
        Arguments.of("unknown type", "databaseType", "SYBASE", "type"),
        Arguments.of("type without a provider", "databaseType", "ORACLE", "type"),
        Arguments.of("empty name", "name", "", "name"),
        Arguments.of("name key edited", "nameKey", "something-else", "name"),
        Arguments.of("timeout below 1 s", "connectTimeoutMillis", 999L, "connectTimeout"),
        Arguments.of("pool size 0", "maxPoolSize", 0, "maxPoolSize"),
        Arguments.of("username with a control character", "username", "u\u0000", "username"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidRows")
  void anInvalidStoredRowIsFlaggedNeverDecryptedAndCanBeRepairedOrDeleted(
      String label, String column, Object rawValue, String field) {
    // 목록의 글에는 임의의 ID 도 있다. ID 는 0-9, a-f, '-' 뿐이므로 그 밖의 글자가 든 이름이라야 우연히 겹치지 않는다.
    String badName = "z-broken";
    StoredConnection good =
        catalog.create(In.pg("require").name("a-good").build(), password(secret));
    StoredConnection bad = catalog.create(In.pg("require").name(badName).build(), password(secret));
    ConnectionId id = bad.id();
    repository.replaceValues(id, edit(repository.row(id).orElseThrow().values(), column, rawValue));
    clearRecorders();

    ConnectionCatalogException onGet =
        expectFailure(() -> catalog.get(id), Kind.STORED_CONNECTION_INVALID);
    assertThat(onGet.field()).isEqualTo(field);
    if (rawValue instanceof String text && text.length() > 1) {
      assertThat(onGet.getMessage()).doesNotContain(text);
    }

    List<ListEntry> entries = catalog.list();
    assertThat(entries).extracting(ListEntry::id).containsExactlyInAnyOrder(good.id(), id);
    assertThat(entries)
        .filteredOn(ListEntry::valid)
        .extracting(ListEntry::connection)
        .containsExactly(good);
    assertThat(entries)
        .filteredOn(entry -> !entry.valid())
        .extracting(ListEntry::id)
        .containsExactly(id);
    assertThat(entries.toString()).doesNotContain(badName);

    expectFailure(() -> catalog.testStored(id), Kind.STORED_CONNECTION_INVALID);
    expectFailure(
        () -> catalog.update(id, 1, In.pg("require").name(badName).build(), null),
        Kind.STORED_CONNECTION_INVALID);
    assertThat(cipher.decryptContexts()).as("복호화").isEmpty();
    assertThat(postgres.receivedPasswords).isEmpty();
    assertThat(repository.writes()).as("쓰기").isZero();
    assertThat(pools.closed).isEmpty();

    // 새 비밀번호와 함께 고치면 모든 필드가 바뀌고 행이 다시 규칙에 맞는다.
    StoredConnection repaired =
        catalog.update(id, 1, In.maria("trust").name("b-repaired").build(), password(newSecret));
    assertThat(catalog.get(id)).isEqualTo(repaired);
    assertThat(catalog.list()).allMatch(ListEntry::valid);
    assertThat(catalog.testStored(id).succeeded()).isTrue();
    assertThat(mariadb.receivedPasswords).containsExactly(newSecret);

    // 규칙을 어긴 행도 지운다.
    repository.replaceValues(id, edit(repository.row(id).orElseThrow().values(), column, rawValue));
    catalog.delete(id);
    assertThat(repository.row(id)).isEmpty();
    assertThat(pools.closed).containsExactly(id, id);
  }

  // ---- AC11, AC13: 암호기 실패의 분류 ----

  @Test
  void theReasonTableCoversEveryReason() {
    assertThat(REASON_KINDS).containsOnlyKeys(Reason.values());
    assertThat(STORE_KINDS).containsOnlyKeys(ConnectionStoreException.Kind.values());
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void everyCipherReasonBecomesAFixedCatalogKindAndWritesNothing(Reason reason) {
    Kind expected = REASON_KINDS.get(reason);
    StoredConnection created = catalog.create(In.pg(null).build(), password(secret));
    ConnectionId id = created.id();
    String stored = storedValue(id);
    clearRecorders();

    cipher.failNextDecrypt(reason);
    expectFailure(() -> catalog.testStored(id), expected);
    assertThat(postgres.receivedPasswords).isEmpty();

    cipher.failNextEncrypt(reason);
    expectFailure(
        () -> catalog.create(In.pg(null).name("second").build(), password(secret)), expected);

    cipher.failNextDecrypt(reason);
    expectFailure(() -> catalog.update(id, 1, In.pg("require").build(), null), expected);

    cipher.failNextEncrypt(reason);
    expectFailure(() -> catalog.update(id, 1, In.pg("require").build(), null), expected);

    cipher.failNextEncrypt(reason);
    expectFailure(
        () -> catalog.update(id, 1, In.pg("disable").build(), password(newSecret)), expected);

    assertThat(repository.writes()).as("쓰기").isZero();
    assertThat(repository.size()).isEqualTo(1);
    assertThat(storedValue(id)).isEqualTo(stored);
    assertThat(pools.closed).isEmpty();
  }

  @Test
  void testStoredUnderAnotherMasterKeyAsksForThePasswordAgain() {
    StoredConnection created = catalog.create(In.maria("verify-ca").build(), password(secret));
    ConnectionId id = created.id();
    replaceStoredValue(
        id,
        cipher.seal(
            RecordingSecretCipher.UNKNOWN_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(id, created.settings())));

    ConnectionCatalogException failure =
        expectFailure(() -> catalog.testStored(id), Kind.PASSWORD_KEY_UNKNOWN);

    assertThat(failure.getMessage())
        .isEqualTo(Kind.PASSWORD_KEY_UNKNOWN.message())
        .contains("비밀번호를 다시 입력");
    assertThat(mariadb.receivedPasswords).isEmpty();
  }

  @Test
  void aDecryptedValueThatIsNotAPasswordIsDamaged() {
    StoredConnection created = catalog.create(In.pg(null).build(), password(secret));
    ConnectionId id = created.id();
    SecretContext context = ConnectionSecretContexts.password(id, created.settings());
    for (char[] plaintext :
        new char[][] {new char[0], "x".repeat(1025).toCharArray(), {'a', '\uD800'}}) {
      replaceStoredValue(id, cipher.seal(RecordingSecretCipher.CURRENT_KID, plaintext, context));
      expectFailure(() -> catalog.testStored(id), Kind.PASSWORD_DAMAGED);
    }
    assertThat(postgres.receivedPasswords).isEmpty();
  }

  // ---- 저장소 실패의 분류 ----

  @ParameterizedTest
  @EnumSource(ConnectionStoreException.Kind.class)
  void everyStoreFailureBecomesAFixedCatalogKind(ConnectionStoreException.Kind storeKind) {
    Kind expected = STORE_KINDS.get(storeKind);
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    String stored = storedValue(id);
    clearRecorders();
    Map<Method, List<ThrowingCallable>> operations = new EnumMap<>(Method.class);
    operations.put(
        Method.INSERT,
        List.of(() -> catalog.create(In.pg(null).name("second").build(), password(secret))));
    operations.put(
        Method.FIND,
        List.of(
            () -> catalog.get(id),
            () -> catalog.testStored(id),
            () -> catalog.update(id, 1, In.pg("require").build(), null),
            () -> catalog.update(id, 1, In.pg(null).build(), password(newSecret))));
    operations.put(Method.FIND_ALL, List.of(catalog::list, catalog::keyReport));
    operations.put(
        Method.UPDATE,
        List.of(
            () -> catalog.update(id, 1, In.pg(null).name("renamed").build(), null),
            () -> catalog.update(id, 1, In.pg("require").build(), null),
            () -> catalog.update(id, 1, In.pg(null).build(), password(newSecret))));
    operations.put(Method.DELETE, List.of(() -> catalog.delete(id)));

    operations.forEach(
        (method, calls) -> {
          for (ThrowingCallable call : calls) {
            repository.failNext(method, storeKind);
            expectFailure(call, expected);
          }
        });

    assertThat(postgres.receivedPasswords).isEmpty();
    assertThat(repository.size()).isEqualTo(1);
    assertThat(repository.row(id).orElseThrow().version()).isEqualTo(1);
    assertThat(storedValue(id)).isEqualTo(stored);
    assertThat(pools.closed).as("실패한 쓰기 뒤에는 풀을 닫지 않는다").isEmpty();
  }

  @Test
  void aMissingIdIsNotFoundForEveryOperation() {
    ConnectionId missing = new ConnectionId("missing-1");
    expectFailure(() -> catalog.get(missing), Kind.NOT_FOUND);
    expectFailure(() -> catalog.testStored(missing), Kind.NOT_FOUND);
    expectFailure(() -> catalog.update(missing, 1, In.pg(null).build(), null), Kind.NOT_FOUND);
    expectFailure(
        () -> catalog.update(missing, 1, In.pg(null).build(), password(newSecret)), Kind.NOT_FOUND);
    expectFailure(() -> catalog.delete(missing), Kind.NOT_FOUND);
    assertThat(cipher.encryptContexts()).isEmpty();
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(pools.closed).isEmpty();
  }

  @Test
  void aDuplicateGeneratedIdIsAStoreFailureAndNotAnotherException() {
    ConnectionId fixed = new ConnectionId("fixed-id");
    ConnectionCatalog fixedIds =
        new ConnectionCatalog(repository, cipher, providers, pools, () -> fixed);
    fixedIds.create(In.pg(null).name("first").build(), password(secret));

    expectFailure(
        () -> fixedIds.create(In.pg(null).name("second").build(), password(secret)),
        Kind.STORE_FAILED);
    assertThat(repository.size()).isEqualTo(1);
  }

  // ---- create, get, list, 이름 ----

  @Test
  void createValidatesThenMakesAUuidV4IdThenEncryptsUnderItsContextThenInserts() {
    ConnectionPassword password = password(secret);
    StoredConnection created =
        catalog.create(
            In.pg("verify-full")
                .name("Prod PG")
                .host("[2001:db8::7]")
                .option("applicationName", "qh")
                .build(),
            password);

    ConnectionId id = created.id();
    assertThat(id.value()).matches(UUID_V4);
    assertThat(events)
        .containsExactly("provider.checkSettings", "cipher.encrypt", "repository." + Method.INSERT);
    SecretContext context = ConnectionSecretContexts.password(id, created.settings());
    assertThat(cipher.encryptContexts()).containsExactly(context);
    assertThat(context.recordId()).startsWith(id.value() + ":b1:");
    StoredConnectionRow row = repository.row(id).orElseThrow();
    assertThat(row.values())
        .isEqualTo(
            StoredConnectionRow.Values.of(
                new ConnectionDraft(created.name(), created.settings(), true),
                row.values().encryptedPassword()));
    assertThat(row.values().nameKey()).isEqualTo("prod pg");
    assertThat(row.values().host()).isEqualTo("2001:db8::7");
    assertThat(cipher.plaintextOf(row.values().encryptedPassword())).isEqualTo(secret);
    assertThat(created.version()).isEqualTo(1);
    assertThat(created.createdAt()).isEqualTo(row.createdAt());
    assertThat(catalog.get(id)).isEqualTo(created);
    assertThat(password.isDestroyed()).isFalse();
    assertThat(new String(password.copyChars())).isEqualTo(secret);
  }

  @Test
  void namesAreUniqueIgnoringCaseAndNormalFormAndARenameToTheOwnNameInAnotherCaseIsAllowed() {
    ConnectionId prod = catalog.create(In.pg(null).name("Prod").build(), password(secret)).id();
    expectFailure(
        () -> catalog.create(In.pg(null).name("prod").build(), password(secret)), Kind.NAME_TAKEN);

    String nfc = "운영 DB";
    catalog.create(In.pg(null).name(nfc).build(), password(secret));
    String nfd = Normalizer.normalize(nfc, Normalizer.Form.NFD);
    assertThat(nfd).isNotEqualTo(nfc);
    expectFailure(
        () -> catalog.create(In.pg(null).name(nfd).build(), password(secret)), Kind.NAME_TAKEN);
    expectFailure(
        () -> catalog.update(prod, 1, In.pg(null).name(nfd).build(), null), Kind.NAME_TAKEN);
    assertThat(pools.closed).isEmpty();

    StoredConnection renamed = catalog.update(prod, 1, In.pg(null).name("PROD").build(), null);
    assertThat(renamed.name().value()).isEqualTo("PROD");
    assertThat(repository.size()).isEqualTo(2);
  }

  @Test
  void listOrdersByNameKeyAndGetAndListCarryNoSecret() {
    catalog.create(In.pg(null).name("beta").build(), password(secret));
    catalog.create(In.maria(null).name("Alpha").build(), password(secret));
    catalog.create(In.pg("require").name("gamma").build(), password(secret));

    List<ListEntry> entries = catalog.list();

    assertThat(entries).allMatch(ListEntry::valid);
    assertThat(entries)
        .extracting(entry -> entry.connection().name().value())
        .containsExactly("Alpha", "beta", "gamma");
    assertThatThrownBy(() -> entries.add(entries.get(0)))
        .isInstanceOf(UnsupportedOperationException.class);
    for (ListEntry entry : entries) {
      String text = entry + " " + catalog.get(entry.id());
      assertThat(text).doesNotContain(secret);
      cipher.produced().forEach(stored -> assertThat(text).doesNotContain(stored));
    }
    assertThat(cipher.decryptContexts()).isEmpty();
  }

  @Test
  void inputAndListEntryRefuseWhatTheyShouldAndInputHidesOptionValues() {
    ConnectionInput input = In.pg("verify-full").option("applicationName", "qh-admin").build();
    assertThat(input.toString())
        .contains("sslmode", "applicationName")
        .doesNotContain("verify-full", "qh-admin");
    Map<String, String> options = new HashMap<>();
    options.put("sslmode", null);
    ConnectionInput withNull = In.pg(null).build();
    ConnectionInput copied =
        new ConnectionInput(
            "n",
            DatabaseType.POSTGRESQL,
            "h",
            1,
            "d",
            "u",
            Duration.ofSeconds(5),
            1,
            options,
            true);
    options.put("later", "x");
    assertThat(copied.options()).containsOnlyKeys("sslmode");
    assertThat(withNull.options()).isEmpty();
    expectFailure(() -> catalog.create(copied, password(secret)), Kind.INVALID_SETTINGS);

    StoredConnection a = catalog.create(In.pg(null).name("a").build(), password(secret));
    assertThatThrownBy(() -> new ListEntry(new ConnectionId("other"), a))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ListEntry(null, null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.create(null, password(secret)))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.create(In.pg(null).build(), null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.update(null, 1, In.pg(null).build(), null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.update(a.id(), 1, null, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.get(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.testStored(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.delete(null)).isInstanceOf(NullPointerException.class);
  }

  // ---- testStored, AC12, AC14 (3) ----

  @Test
  void testStoredReadsThenDecryptsThenTestsWithNoStoreCallDuringTheProviderCall() {
    StoredConnection created = catalog.create(In.pg("require").build(), password(secret));
    ConnectionId id = created.id();
    clearRecorders();
    postgres.duringTest = () -> assertThat(repository.calls()).containsExactly(Method.FIND);

    ConnectionTestResult result = catalog.testStored(id);

    assertThat(result.succeeded()).isTrue();
    assertThat(events)
        .containsExactly(
            "repository." + Method.FIND,
            "provider.checkSettings",
            "cipher.decryptChars",
            "provider.testConnection");
    assertThat(repository.calls()).containsExactly(Method.FIND);
    assertThat(cipher.decryptContexts())
        .containsExactly(ConnectionSecretContexts.password(id, created.settings()));
    assertThat(postgres.tested).containsExactly(created.settings());
    assertThat(postgres.receivedPasswords).containsExactly(secret);
    assertThat(postgres.passwords).allMatch(ConnectionPassword::isDestroyed);
    assertThat(pools.closed).isEmpty();
  }

  @Test
  void thePasswordTheCatalogMadeIsDestroyedOnSuccessOnAFailureResultAndOnAnException() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();

    assertThat(catalog.testStored(id).succeeded()).isTrue();

    postgres.result =
        () ->
            ConnectionTestResult.failure(
                ConnectionFailureKind.AUTHENTICATION_FAILED, Duration.ofMillis(1));
    ConnectionTestResult failed = catalog.testStored(id);
    assertThat(failed.succeeded()).isFalse();
    assertThat(failed.failureKind()).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);

    postgres.result =
        () -> {
          throw new IllegalStateException("provider bug");
        };
    assertThatThrownBy(() -> catalog.testStored(id))
        .isExactlyInstanceOf(IllegalStateException.class);

    assertThat(postgres.passwords).hasSize(3).allMatch(ConnectionPassword::isDestroyed);
    assertThat(postgres.receivedPasswords).containsOnly(secret);
    assertThat(cipher.decryptOutputs()).hasSize(3);
  }

  @Test
  void decryptionHappensOnlyInTestStoredAndTheReencryptBranch() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    catalog.get(id);
    catalog.list();
    catalog.keyReport();
    catalog.update(id, 1, In.pg(null).name("keep").build(), null);
    catalog.update(id, 2, In.pg(null).build(), password(newSecret));
    assertThat(cipher.decryptContexts()).isEmpty();

    catalog.update(id, 3, In.pg("require").build(), null);
    assertThat(cipher.decryptContexts()).hasSize(1);
    catalog.testStored(id);
    assertThat(cipher.decryptContexts()).hasSize(2);
    catalog.delete(id);
    assertThat(cipher.decryptContexts()).hasSize(2);
  }

  // ---- P1-12b AC3: 조회 경로의 풀 열기 (복호화의 세 번째 자리) ----

  private static final Set<DatabaseType> QUERYABLE =
      Set.of(DatabaseType.POSTGRESQL, DatabaseType.MARIADB);

  /** 복호화 전의 검사(P2-05)를 보지 않는 시험이 준다: 모두 받는다. */
  private static final Consumer<DatabaseType> ACCEPT_ALL = type -> {};

  @Test
  void openPoolForQueryReadsChecksDecryptsEnsuresThePoolAtTheRowVersionAndDestroysThePassword() {
    StoredConnection created = catalog.create(In.pg("require").build(), password(secret));
    ConnectionId id = created.id();
    clearRecorders();

    StoredConnection checked = catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);

    assertThat(checked.settings()).isEqualTo(created.settings());
    assertThat(checked.version()).isEqualTo(1);
    // 리뷰 B-R2: ensureOpen 다음에 행을 다시 읽는다 (마지막 FIND).
    assertThat(events)
        .containsExactly(
            "repository." + Method.FIND,
            "provider.checkSettings",
            "cipher.decryptChars",
            "pools.ensureOpen",
            "repository." + Method.FIND);
    assertThat(pools.conditionalCloses).as("살아 있는 행의 풀은 닫지 않는다").isEmpty();
    assertThat(cipher.decryptContexts())
        .containsExactly(ConnectionSecretContexts.password(id, created.settings()));
    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.ensureReceived).containsExactly(secret);
    assertThat(pools.ensurePasswords).allMatch(ConnectionPassword::isDestroyed);
    assertThat(cipher.decryptOutputs()).hasSize(1);
    assertThat(postgres.tested).as("접속 시험은 하지 않는다").isEmpty();
  }

  @Test
  void twoQueriesAtTheSameVersionOpenThePoolOnceAndANewVersionReopensIt() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();

    catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);
    catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);
    assertThat(pools.ensured).containsExactly(id.value() + "@1", id.value() + "@1");
    assertThat(pools.ensureOpens).isEqualTo(1);

    catalog.update(id, 1, In.pg(null).name("renamed").build(), null);
    // 다른 곳에서 버전 1 의 풀을 다시 열었다고 친다: 버전이 다르면 새로 연다.
    pools.openVersions.put(id, 1L);
    catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);
    catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);

    assertThat(pools.ensured).endsWith(id.value() + "@2", id.value() + "@2");
    assertThat(pools.ensureOpens).isEqualTo(2);
    assertThat(pools.ensurePasswords).hasSize(4).allMatch(ConnectionPassword::isDestroyed);
    assertThat(cipher.decryptOutputs()).as("조회마다 복호화한다").hasSize(4);
  }

  @Test
  void refusalsComeBeforeAnyDecryptAndAnyPoolCall() {
    ConnectionId valid = catalog.create(In.pg(null).build(), password(secret)).id();
    ConnectionId disabled =
        catalog.create(In.pg(null).name("off").enabled(false).build(), password(secret)).id();
    ConnectionId maria = catalog.create(In.maria(null).build(), password(secret)).id();
    ConnectionId broken = catalog.create(In.pg(null).name("broken").build(), password(secret)).id();
    repository.replaceValues(
        broken, edit(repository.row(broken).orElseThrow().values(), "host", "a/b"));
    clearRecorders();

    expectFailure(
        () -> catalog.openPoolForQuery(new ConnectionId("missing"), QUERYABLE, ACCEPT_ALL),
        Kind.NOT_FOUND);
    ConnectionCatalogException invalid =
        expectFailure(
            () -> catalog.openPoolForQuery(broken, QUERYABLE, ACCEPT_ALL),
            Kind.STORED_CONNECTION_INVALID);
    assertThat(invalid.field()).isEqualTo("host");
    expectQueryRefusal(
        () -> catalog.openPoolForQuery(disabled, QUERYABLE, ACCEPT_ALL),
        com.queryhub.domain.query.QueryFailureKind.CONNECTION_DISABLED);
    expectQueryRefusal(
        () -> catalog.openPoolForQuery(maria, Set.of(DatabaseType.POSTGRESQL), ACCEPT_ALL),
        com.queryhub.domain.query.QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);

    assertThat(cipher.decryptContexts()).as("복호화 없음").isEmpty();
    assertThat(pools.ensured).as("풀 호출 없음").isEmpty();
    assertThat(events).doesNotContain("cipher.decryptChars", "pools.ensureOpen");

    catalog.openPoolForQuery(valid, QUERYABLE, ACCEPT_ALL);
    assertThat(pools.ensured).containsExactly(valid.value() + "@1");
  }

  @Test
  void thePasswordIsDestroyedWhenThePoolRefusesAndNothingIsOpenedWhenDecryptionFails() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();

    pools.ensureFailure = new IllegalStateException("pool bug");
    assertThatThrownBy(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL))
        .isExactlyInstanceOf(IllegalStateException.class);
    pools.ensureFailure = InvalidConnectionSettingsException.optionNotAllowed("sslmode");
    ConnectionCatalogException refused =
        expectFailure(
            () -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL),
            Kind.STORED_CONNECTION_INVALID);
    assertThat(refused.field()).isEqualTo("options");
    assertThat(pools.ensurePasswords).hasSize(2).allMatch(ConnectionPassword::isDestroyed);
    pools.ensureFailure = null;

    cipher.failNextDecrypt(Reason.UNKNOWN_KEY);
    expectFailure(
        () -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.PASSWORD_KEY_UNKNOWN);
    assertThat(pools.ensured).hasSize(2);
    assertThat(cipher.decryptOutputs()).hasSize(2);
  }

  @Test
  void openPoolForQueryRefusesNullArguments() {
    assertThatThrownBy(() -> catalog.openPoolForQuery(null, QUERYABLE, ACCEPT_ALL))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.openPoolForQuery(new ConnectionId("x"), null, ACCEPT_ALL))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> catalog.openPoolForQuery(new ConnectionId("x"), QUERYABLE, null))
        .isInstanceOf(NullPointerException.class);
    assertThat(events).as("저장소도 부르지 않았다").isEmpty();
  }

  // ---- P2-05: 복호화 전의 검사 (beforeDecryption) ----

  /** 검사는 행 검사 뒤, 복호화 앞에서 그 행의 종류로 한 번 돈다. 거부된 행(없음, 규칙 위반, 꺼짐, 목록 밖의 종류)에서는 돌지 않는다. */
  @Test
  void theCheckRunsOnceWithTheRowTypeAfterTheRowChecksAndBeforeDecryption() {
    ConnectionId id = catalog.create(In.maria(null).build(), password(secret)).id();
    ConnectionId disabled =
        catalog.create(In.pg(null).name("off").enabled(false).build(), password(secret)).id();
    ConnectionId broken = catalog.create(In.pg(null).name("broken").build(), password(secret)).id();
    repository.replaceValues(
        broken, edit(repository.row(broken).orElseThrow().values(), "host", "a/b"));
    clearRecorders();
    Consumer<DatabaseType> recording = type -> events.add("check." + type);

    catalog.openPoolForQuery(id, QUERYABLE, recording);

    assertThat(events)
        .containsExactly(
            "repository." + Method.FIND,
            "provider.checkSettings",
            "check.MARIADB",
            "cipher.decryptChars",
            "pools.ensureOpen",
            "repository." + Method.FIND);

    events.clear();
    expectFailure(
        () -> catalog.openPoolForQuery(new ConnectionId("missing"), QUERYABLE, recording),
        Kind.NOT_FOUND);
    expectFailure(
        () -> catalog.openPoolForQuery(broken, QUERYABLE, recording),
        Kind.STORED_CONNECTION_INVALID);
    expectQueryRefusal(
        () -> catalog.openPoolForQuery(disabled, QUERYABLE, recording),
        com.queryhub.domain.query.QueryFailureKind.CONNECTION_DISABLED);
    expectQueryRefusal(
        () -> catalog.openPoolForQuery(id, Set.of(DatabaseType.POSTGRESQL), recording),
        com.queryhub.domain.query.QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);
    assertThat(events).noneMatch(event -> event.startsWith("check."));
  }

  /** 검사가 던지면 그 예외가 그대로 나가고, 복호화와 풀 호출이 없다. 앞선 조회가 연 같은 버전의 풀은 닫지 않는다. */
  @Test
  void aThrowingCheckDecryptsNothingCallsNoPoolAndKeepsAnOpenPool() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    IllegalStateException refusal = new IllegalStateException("refused by the caller");
    clearRecorders();

    assertThat(catchThrowable(() -> catalog.openPoolForQuery(id, QUERYABLE, throwing(refusal))))
        .isSameAs(refusal);
    assertThat(events).containsExactly("repository." + Method.FIND, "provider.checkSettings");
    assertThat(cipher.decryptContexts()).as("복호화 없음").isEmpty();
    assertThat(pools.ensured).as("풀 호출 없음").isEmpty();
    assertThat(pools.openVersions).doesNotContainKey(id);

    catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);
    assertThat(catchThrowable(() -> catalog.openPoolForQuery(id, QUERYABLE, throwing(refusal))))
        .isSameAs(refusal);
    assertThat(pools.openVersions).as("앞선 조회의 풀").containsEntry(id, 1L);
    assertThat(pools.closed).isEmpty();
    assertThat(pools.conditionalCloses).isEmpty();
    assertThat(cipher.decryptContexts()).as("받은 조회 하나만 복호화했다").hasSize(1);
  }

  /**
   * 다시 하는 갈래(C2-R3)도 검사를 다시 받는다: 처음 버전의 풀을 닫은 뒤, 다시 읽은 행의 종류로, 그 행을 복호화하기 전에. 그 검사가 던지면 새 행은 복호화하지도
   * 열지도 않고 남는 풀이 없다.
   */
  @Test
  void theRetryChecksTheNewRowTypeAfterClosingTheOldPoolAndBeforeDecryptingAgain() {
    StoredConnection created = catalog.create(In.pg(null).build(), password(secret));
    ConnectionId id = created.id();
    IllegalStateException refusal = new IllegalStateException("refused by the caller");
    List<DatabaseType> checked = new ArrayList<>();
    pools.beforeEnsure = () -> catalog.update(id, 1, In.maria(null).build(), password(newSecret));

    Throwable thrown =
        catchThrowable(
            () ->
                catalog.openPoolForQuery(
                    id,
                    QUERYABLE,
                    type -> {
                      checked.add(type);
                      if (type == DatabaseType.MARIADB) {
                        assertThat(pools.conditionalCloseResults)
                            .as("다시 검사하기 전에 처음 버전의 풀을 정말 닫았다")
                            .containsExactly(true);
                        throw refusal;
                      }
                    }));

    assertThat(thrown).isSameAs(refusal);
    assertThat(checked).containsExactly(DatabaseType.POSTGRESQL, DatabaseType.MARIADB);
    assertThat(cipher.decryptContexts())
        .as("처음 행만 복호화했다")
        .containsExactly(ConnectionSecretContexts.password(id, created.settings()));
    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.openVersions).as("남은 풀").doesNotContainKey(id);
    assertThat(pools.ensurePasswords).hasSize(1).allMatch(ConnectionPassword::isDestroyed);
  }

  private static Consumer<DatabaseType> throwing(RuntimeException failure) {
    return type -> {
      throw failure;
    };
  }

  // ---- 리뷰 B-R2: 풀을 여는 사이에 지우거나 끈 접속 정보 ----

  /**
   * 행을 읽은 뒤 관리자가 지우고 풀을 닫았는데 이 조회의 ensureOpen 이 풀을 다시 열었다: 다시 읽기가 NOT_FOUND 를 보고 이 조회가 읽은 버전의 풀을
   * 닫는다. 남는 풀이 없다.
   */
  @Test
  void aConnectionDeletedWhileItsPoolOpensIsRefusedAndThePoolReopenedForItIsClosed() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> catalog.delete(id);

    expectFailure(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.NOT_FOUND);

    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.closed).as("관리자의 닫기").containsExactly(id);
    assertThat(pools.conditionalCloses).as("이 조회가 연 버전만 닫는다").containsExactly(id.value() + "@1");
    assertThat(pools.openVersions).as("남은 풀").doesNotContainKey(id);
    assertThat(pools.ensurePasswords).allMatch(ConnectionPassword::isDestroyed);
  }

  /** 같은 경쟁에서 관리자가 끈 접속 정보: CONNECTION_DISABLED 로 거부하고 이 조회가 연 버전(1)의 풀을 닫는다. */
  @Test
  void aConnectionDisabledWhileItsPoolOpensIsRefusedAndThePoolReopenedForItIsClosed() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> catalog.update(id, 1, In.pg(null).enabled(false).build(), null);

    expectQueryRefusal(
        () -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL),
        com.queryhub.domain.query.QueryFailureKind.CONNECTION_DISABLED);

    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.openVersions).doesNotContainKey(id);
    assertThat(pools.ensurePasswords).allMatch(ConnectionPassword::isDestroyed);
  }

  /**
   * 거부하는 닫기는 처음 읽은 버전에만 한다: 다시 읽기와 닫기 사이에 관리자가 다시 켜고(버전 3) 다른 조회가 그 버전으로 풀을 열었으면 그 풀은 그대로다 (살아 있는
   * 행의 조회를 끊지 않는다).
   */
  @Test
  void theRefusingCloseNeverTouchesAPoolANewerLiveVersionOpened() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> catalog.update(id, 1, In.pg(null).enabled(false).build(), null);
    pools.beforeConditionalClose = () -> pools.openVersions.put(id, 3L);

    expectQueryRefusal(
        () -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL),
        com.queryhub.domain.query.QueryFailureKind.CONNECTION_DISABLED);

    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.openVersions).as("새 버전의 풀").containsEntry(id, 3L);
  }

  /**
   * 다시 읽기가 저장소 실패로 끝나면 그 실패를 던지고 풀을 닫지 않는다. (cycle 2 까지 이 시험은 앞부분에서 「버전만 바뀐 살아 있는 행은 처음 읽은 행(버전 1)을
   * 돌려주고 풀을 닫지 않는다」도 보았다. 리뷰 C2-R3 의 Queen 의 정함으로 그 갈래는 바뀌었다: {@link
   * #aVersionChangeAfterTheEnsureIsRetriedOnceAtTheNewVersion}.)
   */
  @Test
  void aStoreFailureOnTheRereadClosesNothing() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> repository.failNext(Method.FIND, ConnectionStoreException.Kind.BUSY);

    expectFailure(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.STORE_BUSY);

    assertThat(pools.conditionalCloses).isEmpty();
    assertThat(pools.openVersions).as("살아 있는 행의 풀").containsEntry(id, 1L);
    assertThat(pools.ensurePasswords).hasSize(1).allMatch(ConnectionPassword::isDestroyed);
  }

  // ---- 리뷰 C2-R2: ensureOpen 보다 먼저 지우거나 끈 접속 정보 (관리자의 close 가 먼저 온다) ----

  /**
   * 행을 읽은 뒤, 이 조회의 ensureOpen 보다 먼저 관리자가 지우고 풀을 닫았다: ensureOpen 이 지운 행의 비밀번호로 풀을 다시 열고 아무도 그 풀을 닫지
   * 않을 차례다. 다시 읽기가 NOT_FOUND 를 보고 closeIfVersion 이 그 풀을 정말 닫는다 (true, 남는 풀 없음).
   */
  @Test
  void aConnectionDeletedBeforeItsPoolOpensIsRefusedAndThePoolItReopenedIsReallyClosed() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.beforeEnsure = () -> catalog.delete(id);

    expectFailure(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.NOT_FOUND);

    assertThat(pools.closed).as("관리자의 닫기는 ensureOpen 보다 먼저").containsExactly(id);
    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.ensureOpens).as("지운 행으로 다시 연 풀").isEqualTo(1);
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloseResults).as("정말 닫았다").containsExactly(true);
    assertThat(pools.openVersions).as("남은 풀").doesNotContainKey(id);
    assertThat(pools.ensurePasswords).hasSize(1).allMatch(ConnectionPassword::isDestroyed);
  }

  /** 같은 순서로 관리자가 끈 접속 정보: CONNECTION_DISABLED 로 거부하고 closeIfVersion 이 다시 연 버전 1 의 풀을 정말 닫는다. */
  @Test
  void aConnectionDisabledBeforeItsPoolOpensIsRefusedAndThePoolItReopenedIsReallyClosed() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.beforeEnsure = () -> catalog.update(id, 1, In.pg(null).enabled(false).build(), null);

    expectQueryRefusal(
        () -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL),
        com.queryhub.domain.query.QueryFailureKind.CONNECTION_DISABLED);

    assertThat(pools.closed).as("관리자의 닫기는 ensureOpen 보다 먼저").containsExactly(id);
    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloseResults).as("정말 닫았다").containsExactly(true);
    assertThat(pools.openVersions).doesNotContainKey(id);
    assertThat(pools.ensurePasswords).hasSize(1).allMatch(ConnectionPassword::isDestroyed);
  }

  // ---- 리뷰 C2-R3 (Queen 의 정함): 다시 읽은 행의 버전이 바뀌었다 ----

  /**
   * ensureOpen 보다 먼저 관리자가 접속 정보를 PostgreSQL 에서 MariaDB 로 고치고(새 비밀번호, 버전 2, 켜져 있다) 풀을 닫았다. 이 조회는 버전
   * 1 의 풀을 다시 열지만, 다시 읽기가 버전 2 를 보고 버전 1 의 풀을 정말 닫은 뒤(closeIfVersion true) 버전 2 의 행으로 한 번 더 한다: 다시
   * 복호화(새 문맥, 새 비밀번호), ensureOpen(버전 2), 다시 읽기. 돌려준 접속 정보는 ensureOpen 에 준 버전 2 의 종류와 설정이다. 비밀번호 사본은
   * 모두 지웠다.
   */
  @Test
  void aVersionChangeSeenByTheRereadClosesTheOldPoolAndRetriesOnceWithTheNewRow() {
    StoredConnection created = catalog.create(In.pg("require").build(), password(secret));
    ConnectionId id = created.id();
    List<StoredConnection> updated = new ArrayList<>();
    pools.beforeEnsure =
        () -> updated.add(catalog.update(id, 1, In.maria(null).build(), password(newSecret)));
    clearRecorders();

    StoredConnection checked = catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);

    assertThat(updated).hasSize(1);
    StoredConnection v2 = updated.get(0);
    assertThat(v2.version()).isEqualTo(2);
    assertThat(checked.version()).as("ensureOpen 에 준 버전").isEqualTo(2);
    assertThat(checked.settings().type()).isEqualTo(DatabaseType.MARIADB);
    assertThat(checked.settings()).isEqualTo(v2.settings());
    assertThat(pools.ensured).containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloseResults).as("버전 1 의 풀을 정말 닫았다").containsExactly(true);
    assertThat(pools.openVersions).containsEntry(id, 2L);
    assertThat(cipher.decryptContexts())
        .containsExactly(
            ConnectionSecretContexts.password(id, created.settings()),
            ConnectionSecretContexts.password(id, v2.settings()));
    assertThat(pools.ensureReceived).containsExactly(secret, newSecret);
    assertThat(pools.ensurePasswords).hasSize(2).allMatch(ConnectionPassword::isDestroyed);
    assertThat(cipher.decryptOutputs()).hasSize(2);
    assertThat(repository.calls().stream().filter(call -> call == Method.FIND))
        .as("처음 읽기, 관리자의 읽기, 다시 읽기 둘")
        .hasSize(4);
  }

  /**
   * 관리자의 고침과 풀 닫기가 ensureOpen 다음에 와도(관리자가 버전 1 의 풀을 닫았다) 다시 읽기가 버전 2 를 보고 버전 2 로 한 번 더 한다. 그때
   * closeIfVersion 은 닫을 풀이 없다 (false).
   */
  @Test
  void aVersionChangeAfterTheEnsureIsRetriedOnceAtTheNewVersion() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> catalog.update(id, 1, In.pg(null).name("renamed").build(), null);

    StoredConnection checked = catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);

    assertThat(checked.version()).isEqualTo(2);
    assertThat(checked.name().value()).isEqualTo("renamed");
    assertThat(pools.ensured).containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloseResults).as("관리자가 이미 닫았다").containsExactly(false);
    assertThat(pools.openVersions).containsEntry(id, 2L);
    assertThat(pools.ensurePasswords).hasSize(2).allMatch(ConnectionPassword::isDestroyed);
  }

  /**
   * 한 번 더 하는 사이에 버전이 또 바뀌면(1 → 2 → 3) STORE_BUSY 로 거부한다 (다시 해 볼 수 있다). 이 조회가 연 버전 1 과 버전 2 의 풀은 모두
   * closeIfVersion 이 정말 닫고 남는 풀이 없다. 비밀번호 사본은 모두 지웠다.
   */
  @Test
  void aSecondVersionChangeIsRefusedWithStoreBusyAndLeavesNoPoolItOpened() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.beforeEnsure =
        () -> {
          catalog.update(id, 1, In.pg(null).name("second").build(), null);
          pools.beforeEnsure = () -> catalog.update(id, 2, In.pg(null).name("third").build(), null);
        };

    ConnectionCatalogException busy =
        expectFailure(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.STORE_BUSY);

    assertThat(busy.kind()).isEqualTo(Kind.STORE_BUSY);
    assertThat(repository.row(id).orElseThrow().version()).isEqualTo(3);
    assertThat(pools.ensured).as("한 번만 더 한다").containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(pools.conditionalCloseResults).containsExactly(true, true);
    assertThat(pools.openVersions).as("남은 풀").doesNotContainKey(id);
    assertThat(pools.ensurePasswords).hasSize(2).allMatch(ConnectionPassword::isDestroyed);
    assertThat(cipher.decryptOutputs()).hasSize(2);
  }

  /**
   * 한 번 더 하는 갈래가 실패해도 비밀번호 사본은 모두 지운다: 다시 읽은 행의 복호화 실패(PASSWORD_KEY_UNKNOWN), 그 행의 ensureOpen 실패,
   * 다시 읽은 행이 조회할 수 없는 종류(UNSUPPORTED_DATABASE_TYPE, 복호화 전). 어느 경우에도 처음 버전의 풀은 먼저 닫았다.
   */
  @Test
  void aFailingRetryStillDestroysEveryPasswordCopyAndClosesTheOldPool() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.beforeEnsure =
        () -> {
          catalog.update(id, 1, In.pg(null).name("second").build(), null);
          cipher.failNextDecrypt(Reason.UNKNOWN_KEY);
        };
    expectFailure(
        () -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.PASSWORD_KEY_UNKNOWN);
    assertThat(pools.ensured).containsExactly(id.value() + "@1");
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.openVersions).doesNotContainKey(id);

    pools.afterEnsure =
        () -> {
          catalog.update(id, 2, In.pg(null).name("third").build(), null);
          pools.ensureFailure = new IllegalStateException("pool bug");
        };
    assertThatThrownBy(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL))
        .isExactlyInstanceOf(IllegalStateException.class);
    pools.ensureFailure = null;
    assertThat(pools.ensured).endsWith(id.value() + "@2", id.value() + "@3");
    assertThat(pools.conditionalCloses).endsWith(id.value() + "@2");

    pools.beforeEnsure = () -> catalog.update(id, 3, In.maria(null).build(), password(newSecret));
    expectQueryRefusal(
        () -> catalog.openPoolForQuery(id, Set.of(DatabaseType.POSTGRESQL), ACCEPT_ALL),
        com.queryhub.domain.query.QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);
    assertThat(pools.ensured)
        .as("조회할 수 없는 종류의 버전 4 는 열지 않는다")
        .containsExactly(
            id.value() + "@1", id.value() + "@2", id.value() + "@3", id.value() + "@3");
    assertThat(pools.conditionalCloses).endsWith(id.value() + "@3");
    assertThat(pools.conditionalCloseResults).endsWith(true);
    assertThat(pools.openVersions).doesNotContainKey(id);

    assertThat(pools.ensurePasswords).hasSize(4).allMatch(ConnectionPassword::isDestroyed);
    assertThat(cipher.decryptOutputs()).as("실패한 복호화는 배열을 돌려주지 않았다").hasSize(4);
  }

  /**
   * 거부하는 닫기가 실패해도 거부는 그대로이고, 로그는 어느 경우인지 단정하지 않는 고정 글에 접속 ID, 닫으려던 버전, 예외 클래스 이름만 남는다 (P1-12c AC2,
   * C3A-R2: 예전 글은 「지워지거나 꺼진 접속 정보」라고 단정했다). 줄 전체를 비교하므로 예외의 다른 것(메시지, 원인)은 없다.
   */
  @Test
  void aFailingRefusingCloseKeepsTheRefusal() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> catalog.delete(id);
    pools.conditionalCloseFailure =
        new IllegalStateException("close bug " + secret, new RuntimeException("cause " + secret));

    expectFailure(() -> catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL), Kind.NOT_FOUND);

    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(logs.lines)
        .containsExactly(
            "WARNING 조회 경로가 연 그 버전의 업무 DB 풀을 닫지 못했다: id="
                + id.value()
                + ", version=1, exception="
                + IllegalStateException.class.getName());
    assertThat(logs.text()).doesNotContain(secret, "close bug", "cause", "지워지거나 꺼진");
  }

  /**
   * P1-12c AC2 (C3A-R2): 행 버전이 바뀐 살아 있는 행으로 다시 하는 갈래(C2-R3)의 닫기가 실패해도 다시 하기는 그대로 성공하고, 로그는 같은 고정 글에
   * 접속 ID, 닫으려던 버전(1), 예외 클래스 이름만 남는다 (지워지거나 꺼졌다고 말하지 않는다).
   */
  @Test
  void aFailingCloseOnTheVersionChangeRetryKeepsTheRetryAndLogsTheNeutralLine() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.afterEnsure = () -> catalog.update(id, 1, In.pg(null).name("renamed").build(), null);
    pools.conditionalCloseFailure = new UnsupportedOperationException("close bug " + secret);

    StoredConnection checked = catalog.openPoolForQuery(id, QUERYABLE, ACCEPT_ALL);

    assertThat(checked.version()).isEqualTo(2);
    assertThat(pools.conditionalCloses).containsExactly(id.value() + "@1");
    assertThat(pools.ensured).containsExactly(id.value() + "@1", id.value() + "@2");
    assertThat(logs.lines)
        .containsExactly(
            "WARNING 조회 경로가 연 그 버전의 업무 DB 풀을 닫지 못했다: id="
                + id.value()
                + ", version=1, exception="
                + UnsupportedOperationException.class.getName());
    assertThat(logs.text()).doesNotContain(secret, "close bug", "지워지거나 꺼진");
    assertThat(pools.ensurePasswords).hasSize(2).allMatch(ConnectionPassword::isDestroyed);
  }

  private static void expectQueryRefusal(
      ThrowingCallable call, com.queryhub.domain.query.QueryFailureKind kind) {
    Throwable thrown = catchThrowable(call);
    assertThat(thrown).isExactlyInstanceOf(com.queryhub.domain.query.QueryFailedException.class);
    com.queryhub.domain.query.QueryFailedException failure =
        (com.queryhub.domain.query.QueryFailedException) thrown;
    assertThat(failure.kind()).isEqualTo(kind);
    assertThat(failure.getCause()).isNull();
  }

  // ---- AC15: 쓰기 뒤에만 풀을 닫는다 ----

  @Test
  void thePoolIsClosedOnceAfterEachSuccessfulUpdateAndDeleteAndNeverOnARefusedWrite() {
    ConnectionId id = catalog.create(In.pg("verify-full").build(), password(secret)).id();
    assertThat(pools.closed).as("create 는 풀을 닫지 않는다").isEmpty();
    clearRecorders();

    catalog.update(id, 1, In.pg("verify-full").name("renamed").build(), null);
    assertThat(events)
        .containsExactly(
            "provider.checkSettings",
            "repository." + Method.FIND,
            "provider.checkSettings",
            "repository." + Method.UPDATE,
            "pools.close");
    assertThat(pools.closed).containsExactly(id);
    assertThat(pools.writesAtClose).as("닫을 때 쓰기는 이미 끝났다").containsExactly(1L);

    expectFailure(
        () -> catalog.update(id, 2, In.pg("disable").build(), null), Kind.PASSWORD_REQUIRED);
    expectFailure(
        () -> catalog.update(id, 1, In.pg("verify-full").build(), null), Kind.VERSION_CONFLICT);
    expectFailure(
        () -> catalog.update(id, 2, In.pg("verify-full").host("a/b").build(), null),
        Kind.INVALID_SETTINGS);
    repository.failNext(Method.UPDATE, ConnectionStoreException.Kind.BUSY);
    expectFailure(() -> catalog.update(id, 2, In.pg("verify-full").build(), null), Kind.STORE_BUSY);
    repository.failNext(Method.DELETE, ConnectionStoreException.Kind.FAILED);
    expectFailure(() -> catalog.delete(id), Kind.STORE_FAILED);
    expectFailure(() -> catalog.delete(new ConnectionId("missing")), Kind.NOT_FOUND);
    assertThat(pools.closed).containsExactly(id);

    clearRecorders();
    catalog.delete(id);
    assertThat(events).containsExactly("repository." + Method.DELETE, "pools.close");
    assertThat(pools.closed).containsExactly(id);
    assertThat(pools.writesAtClose).containsExactly(1L);
  }

  /** P2-06b AC17, AC18: SQL 정의가 쓰는 접속 정보의 거부는 아무것도 쓰지 않고 풀도 닫지 않는다. */
  @Test
  void aConnectionInUseKeepsItsRowAndItsPoolWhenDeletingItOrChangingItsTypeIsRefused() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    StoredConnectionRow row = repository.row(id).orElseThrow();
    repository.use(id);
    clearRecorders();

    expectFailure(() -> catalog.delete(id), Kind.CONNECTION_IN_USE);
    expectFailure(
        () -> catalog.update(id, 1, In.maria(null).build(), password(newSecret)),
        Kind.CONNECTION_IN_USE);
    // D8: 새 비밀번호 없이 종류를 바꾸면 쓰이는지 보기 전에 PASSWORD_REQUIRED 다. 낡은 버전은 그보다도 먼저다.
    clearRecorders();
    expectFailure(
        () -> catalog.update(id, 1, In.maria(null).build(), null), Kind.PASSWORD_REQUIRED);
    expectFailure(
        () -> catalog.update(id, 2, In.maria(null).build(), password(newSecret)),
        Kind.VERSION_CONFLICT);
    assertThat(repository.writes()).as("저장소의 쓰기를 부르지 않는다").isZero();
    assertThat(repository.row(id)).contains(row);
    assertThat(pools.closed).isEmpty();

    // 종류가 그대로면 쓰이는 접속 정보도 고칠 수 있다.
    catalog.update(
        id, 1, In.pg(null).name("moved").host("db-02.example.com").build(), password(newSecret));
    assertThat(repository.row(id).orElseThrow().values().host()).isEqualTo("db-02.example.com");
    assertThat(pools.closed).containsExactly(id);

    // AC33: 없는 접속은 정의가 아직 그 ID 를 써도 NOT_FOUND 다.
    ConnectionId lost = new ConnectionId("lost");
    repository.use(lost);
    expectFailure(() -> catalog.delete(lost), Kind.NOT_FOUND);

    repository.release(id);
    catalog.update(id, 2, In.maria(null).build(), password(newSecret));
    assertThat(repository.row(id).orElseThrow().values().databaseType()).isEqualTo("MARIADB");
    catalog.delete(id);
    assertThat(repository.row(id)).isEmpty();
    assertThat(pools.closed).containsExactly(id, id, id);
  }

  @Test
  void aFailingCloseKeepsTheCommitAndLogsNoDriverText() {
    ConnectionId id = catalog.create(In.pg(null).build(), password(secret)).id();
    pools.closeFailure =
        new IllegalStateException("driver said: connection to " + secret + " refused");

    StoredConnection updated = catalog.update(id, 1, In.pg(null).name("renamed").build(), null);
    assertThat(updated.version()).isEqualTo(2);
    assertThat(repository.row(id).orElseThrow().values().name()).isEqualTo("renamed");

    catalog.delete(id);
    assertThat(repository.row(id)).isEmpty();

    assertThat(pools.closed).containsExactly(id, id);
    assertThat(logs.lines)
        .hasSize(2)
        .allSatisfy(
            line ->
                assertThat(line)
                    .startsWith("WARNING ")
                    .contains("id=" + id.value(), IllegalStateException.class.getName())
                    .doesNotContain("driver said", "refused")
                    .doesNotContain("thrown="));
  }

  // ---- keyReport (F6) ----

  @Test
  void keyReportCountsRowsByKeyIdWithoutDecryptingOrValidatingRows() {
    StoredConnection a = catalog.create(In.pg(null).name("a").build(), password(secret));
    catalog.create(In.pg(null).name("b").build(), password(secret));
    StoredConnection c = catalog.create(In.pg(null).name("c").build(), password(secret));
    StoredConnection d = catalog.create(In.pg(null).name("d").build(), password(secret));
    StoredConnection e = catalog.create(In.pg(null).name("e").build(), password(secret));
    StoredConnection f = catalog.create(In.pg(null).name("f").build(), password(secret));
    StoredConnection g = catalog.create(In.pg(null).name("g").build(), password(secret));
    SecretContext context = ConnectionSecretContexts.password(a.id(), a.settings());
    replaceStoredValue(
        c.id(), cipher.seal(RecordingSecretCipher.UNKNOWN_KID, secret.toCharArray(), context));
    replaceStoredValue(
        d.id(), cipher.seal(RecordingSecretCipher.UNKNOWN_KID, secret.toCharArray(), context));
    replaceStoredValue(e.id(), cipher.seal("00000000000000aa", secret.toCharArray(), context));
    replaceStoredValue(f.id(), "not-a-stored-value");
    replaceStoredValue(g.id(), "qh2.00000000000000c1.payload");
    // 규칙을 어긴 행도 센다 (키 보고는 비밀번호 값만 본다).
    repository.replaceValues(
        a.id(), edit(repository.row(a.id()).orElseThrow().values(), "host", "a/b"));
    clearRecorders();

    KeyReport report = catalog.keyReport();

    assertThat(report.total()).isEqualTo(7);
    assertThat(report.currentKey()).isEqualTo(2);
    assertThat(report.otherKeys())
        .containsExactly(
            Map.entry("00000000000000aa", 1), Map.entry(RecordingSecretCipher.UNKNOWN_KID, 2));
    assertThat(report.otherKeyCount()).isEqualTo(3);
    assertThat(report.unreadable()).isEqualTo(2);
    assertThat(cipher.needsReencryptionCalls()).isEqualTo(7);
    assertThat(cipher.keyIdCalls()).as("키 ID 는 다른 키의 행에서만 암호기에 묻는다 (P108-7)").isEqualTo(3);
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(repository.calls()).containsExactly(Method.FIND_ALL);
    String text = report.toString();
    assertThat(text).doesNotContain(secret, "not-a-stored-value", "payload");
    cipher.produced().forEach(stored -> assertThat(text).doesNotContain(stored));
    assertThatThrownBy(() -> report.otherKeys().put("x", 1))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(
            new ConnectionCatalog(
                    new InMemoryConnectionRepository(events::add), cipher, providers, pools)
                .keyReport())
        .isEqualTo(new KeyReport(0, 0, Map.of(), 0));
  }

  /**
   * P1-08c AC4 (P108-7): 보고의 키 ID 는 암호기의 {@link SecretCipher#keyId} 가 준 값이다. 카탈로그는 저장 형식을 나누지 않는다:
   * 암호기가 저장 값과 다른 키 ID 를 답하면 보고에 그 키 ID 가 나온다. 복호화 전용 이전 키의 행도 현재 키가 아니므로 다른 키로 센다.
   */
  @Test
  void keyReportTakesTheKeyIdFromTheCipherAndCountsPreviousKeyRowsAsOtherKeys() {
    StoredConnection a = catalog.create(In.pg(null).name("a").build(), password(secret));
    StoredConnection b = catalog.create(In.pg(null).name("b").build(), password(secret));
    catalog.create(In.pg(null).name("c").build(), password(secret));
    replaceStoredValue(
        a.id(),
        cipher.seal(
            RecordingSecretCipher.PREVIOUS_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(a.id(), a.settings())));
    replaceStoredValue(
        b.id(),
        cipher.seal(
            RecordingSecretCipher.UNKNOWN_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(b.id(), b.settings())));
    clearRecorders();

    KeyReport report = catalog.keyReport();

    assertThat(report.total()).isEqualTo(3);
    assertThat(report.currentKey()).isEqualTo(1);
    assertThat(report.otherKeys())
        .containsExactly(
            Map.entry(RecordingSecretCipher.PREVIOUS_KID, 1),
            Map.entry(RecordingSecretCipher.UNKNOWN_KID, 1));
    assertThat(report.unreadable()).isZero();
    assertThat(cipher.keyIdCalls()).isEqualTo(2);

    SecretCipher renaming =
        new SecretCipher() {
          @Override
          public String encrypt(String plaintext, SecretContext context) {
            throw new AssertionError("encrypt");
          }

          @Override
          public String encrypt(char[] plaintext, SecretContext context) {
            throw new AssertionError("encrypt");
          }

          @Override
          public String decrypt(String stored, SecretContext context) {
            throw new AssertionError("decrypt");
          }

          @Override
          public char[] decryptChars(String stored, SecretContext context) {
            throw new AssertionError("decryptChars");
          }

          @Override
          public boolean needsReencryption(String stored) {
            return true;
          }

          @Override
          public String keyId(String stored) {
            return "kid-from-the-cipher";
          }

          @Override
          public String reencrypt(String stored, SecretContext context) {
            throw new AssertionError("reencrypt");
          }
        };
    assertThat(
            new ConnectionCatalog(repository, renaming, providers, pools).keyReport().otherKeys())
        .containsExactly(Map.entry("kid-from-the-cipher", 3));
  }

  /**
   * P1-08c AC12 (카탈로그 부분): 복호화 전용 이전 키로 암호화한 행은 PASSWORD_KEY_UNKNOWN 이 아니다. 그 행의 문맥으로 복호화해 시험한다. 키
   * 목록에 없는 세 번째 키의 행은 그대로 PASSWORD_KEY_UNKNOWN 이다.
   */
  @Test
  void aPreviousKeyRowIsReadableAndAThirdKeyRowIsStillPasswordKeyUnknown() {
    StoredConnection previous =
        catalog.create(In.pg(null).name("previous").build(), password(secret));
    StoredConnection third = catalog.create(In.pg(null).name("third").build(), password(secret));
    SecretContext previousContext =
        ConnectionSecretContexts.password(previous.id(), previous.settings());
    String previousValue =
        cipher.seal(RecordingSecretCipher.PREVIOUS_KID, secret.toCharArray(), previousContext);
    replaceStoredValue(previous.id(), previousValue);
    replaceStoredValue(
        third.id(),
        cipher.seal(
            RecordingSecretCipher.UNKNOWN_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(third.id(), third.settings())));
    clearRecorders();

    assertThat(catalog.testStored(previous.id()).succeeded()).isTrue();
    assertThat(postgres.receivedPasswords).containsExactly(secret);
    assertThat(cipher.decryptContexts()).containsExactly(previousContext);
    assertThat(storedValue(previous.id())).as("시험은 저장 값을 바꾸지 않는다").isEqualTo(previousValue);

    ConnectionCatalogException failure =
        expectFailure(() -> catalog.testStored(third.id()), Kind.PASSWORD_KEY_UNKNOWN);
    assertThat(failure.getMessage()).isEqualTo(Kind.PASSWORD_KEY_UNKNOWN.message());
    assertThat(postgres.receivedPasswords).containsExactly(secret);
  }

  // ---- P1-08c 키 교체의 다시 암호화 (F5): AC5, AC7, AC8 ----

  /**
   * AC5: 이전 키의 행은 그 행 자신의 문맥으로 복호화해 같은 문맥으로 현재 키에 다시 암호화하고, 비밀번호 열과 버전만 바뀐다. 현재 키, 모르는 키, 손상(인증 실패,
   * 다른 행의 문맥, 형식, 버전), 규칙 위반의 행은 바이트 그대로다. 수가 정확하다. 결과는 이전 키를 뺀(현재 키만 아는) 암호기로 열린다.
   */
  @Test
  void reencryptionMovesPreviousKeyRowsUnderTheirOwnContextAndLeavesEveryOtherRowAsIs() {
    StoredConnection prevPg =
        catalog.create(In.pg("require").name("a-prev").build(), password(secret));
    StoredConnection prevMaria =
        catalog.create(In.maria(null).name("b-prev").port(3307).build(), password(newSecret));
    StoredConnection current =
        catalog.create(In.pg(null).name("c-current").build(), password(secret));
    StoredConnection unknown =
        catalog.create(In.pg(null).name("d-unknown").build(), password(secret));
    StoredConnection tampered =
        catalog.create(In.pg(null).name("e-tampered").build(), password(secret));
    StoredConnection otherContext =
        catalog.create(In.pg(null).name("f-other-context").build(), password(secret));
    StoredConnection malformed =
        catalog.create(In.pg(null).name("g-malformed").build(), password(secret));
    StoredConnection newer = catalog.create(In.pg(null).name("h-newer").build(), password(secret));
    StoredConnection invalid =
        catalog.create(In.pg(null).name("i-invalid").build(), password(secret));
    sealUnder(RecordingSecretCipher.PREVIOUS_KID, prevPg, secret);
    sealUnder(RecordingSecretCipher.PREVIOUS_KID, prevMaria, newSecret);
    sealUnder(RecordingSecretCipher.UNKNOWN_KID, unknown, secret);
    replaceStoredValue(tampered.id(), "qh1." + RecordingSecretCipher.PREVIOUS_KID + ".notsealed");
    replaceStoredValue(
        otherContext.id(),
        cipher.seal(
            RecordingSecretCipher.PREVIOUS_KID,
            secret.toCharArray(),
            ConnectionSecretContexts.password(prevPg.id(), prevPg.settings())));
    replaceStoredValue(malformed.id(), "not-a-stored-value");
    replaceStoredValue(newer.id(), "qh2." + RecordingSecretCipher.PREVIOUS_KID + ".payload");
    sealUnder(RecordingSecretCipher.PREVIOUS_KID, invalid, secret);
    repository.replaceValues(
        invalid.id(), edit(repository.row(invalid.id()).orElseThrow().values(), "host", "a/b"));
    Map<ConnectionId, StoredConnectionRow> before = rowsById();
    clearRecorders();

    ReencryptionResult result = catalog.reencryptStoredPasswords();

    assertThat(result).isEqualTo(new ReencryptionResult(9, 1, 2, 1, 4, 1, 0, 0));
    assertThat(result.candidates()).isEqualTo(8);
    assertThat(result.remaining()).isEqualTo(6);
    SecretContext pgContext = ConnectionSecretContexts.password(prevPg.id(), prevPg.settings());
    SecretContext mariaContext =
        ConnectionSecretContexts.password(prevMaria.id(), prevMaria.settings());
    assertThat(cipher.encryptContexts())
        .as("행 자신의 문맥으로 암호화")
        .containsExactly(pgContext, mariaContext);
    assertThat(cipher.decryptContexts())
        .as("복호화도 행 자신의 문맥이다 (다른 행의 문맥으로 봉인한 값은 그래서 열리지 않는다)")
        .containsExactly(
            pgContext,
            mariaContext,
            ConnectionSecretContexts.password(unknown.id(), unknown.settings()),
            ConnectionSecretContexts.password(tampered.id(), tampered.settings()),
            ConnectionSecretContexts.password(otherContext.id(), otherContext.settings()));
    assertThat(repository.calls())
        .containsExactly(Method.FIND_ALL, Method.REPLACE_PASSWORD, Method.REPLACE_PASSWORD);
    assertThat(pools.closed).as("풀은 닫지 않는다 (비밀번호는 같다)").isEmpty();

    Map<ConnectionId, StoredConnectionRow> after = rowsById();
    for (StoredConnection moved : List.of(prevPg, prevMaria)) {
      StoredConnectionRow old = before.get(moved.id());
      StoredConnectionRow now = after.get(moved.id());
      String value = now.values().encryptedPassword();
      assertThat(value).startsWith("qh1." + RecordingSecretCipher.CURRENT_KID + ".");
      assertThat(cipher.contextOf(value))
          .isEqualTo(ConnectionSecretContexts.password(moved.id(), moved.settings()));
      assertThat(now.version()).isEqualTo(old.version() + 1);
      assertThat(now.createdAt()).isEqualTo(old.createdAt());
      assertThat(now.updatedAt()).as("updated_at 은 그대로다").isEqualTo(old.updatedAt());
      assertThat(edit(now.values(), "encryptedPassword", old.values().encryptedPassword()))
          .as("비밀번호 열 말고는 그대로다 (옵션 포함)")
          .isEqualTo(old.values());
    }
    for (StoredConnection untouched :
        List.of(current, unknown, tampered, otherContext, malformed, newer, invalid)) {
      assertThat(after.get(untouched.id())).isEqualTo(before.get(untouched.id()));
    }

    cipher.forgetPreviousKey();
    assertThat(catalog.testStored(prevPg.id()).succeeded()).isTrue();
    assertThat(catalog.testStored(prevMaria.id()).succeeded()).isTrue();
    assertThat(postgres.receivedPasswords).containsExactly(secret);
    assertThat(mariadb.receivedPasswords).containsExactly(newSecret);
    expectFailure(() -> catalog.testStored(otherContext.id()), Kind.PASSWORD_KEY_UNKNOWN);
  }

  /**
   * AC5, F5: 행마다의 저장소 실패 STORE_FAILED 는 세고 다음 행으로 간다 (기다림 없이 끝나는 실패다). 그 행은 그대로다. 행을 읽지 못하면 아무것도 쓰지
   * 않고 실패한다. 쓰기의 STORE_BUSY 는 아래 시험이다 (P1-08c 리뷰 A-R1).
   */
  @Test
  void perRowStoreFailedIsCountedAndTheRunContinues() {
    List<StoredConnection> rows = new ArrayList<>();
    for (String name : List.of("a", "b", "c")) {
      StoredConnection row = catalog.create(In.pg(null).name(name).build(), password(secret));
      sealUnder(RecordingSecretCipher.PREVIOUS_KID, row, secret);
      rows.add(row);
    }
    Map<ConnectionId, StoredConnectionRow> before = rowsById();
    List<ConnectionStoreException.Kind> failures =
        new ArrayList<>(
            List.of(ConnectionStoreException.Kind.FAILED, ConnectionStoreException.Kind.FAILED));
    repository.beforeReplace(
        () -> {
          if (!failures.isEmpty()) {
            throw new ConnectionStoreException(failures.remove(0));
          }
        });
    clearRecorders();

    assertThat(catalog.reencryptStoredPasswords())
        .isEqualTo(new ReencryptionResult(3, 0, 1, 0, 0, 0, 0, 2));
    assertThat(repository.calls())
        .as("실패한 행 뒤에도 계속한다")
        .containsExactly(
            Method.FIND_ALL,
            Method.REPLACE_PASSWORD,
            Method.REPLACE_PASSWORD,
            Method.REPLACE_PASSWORD);
    assertThat(rowsById().get(rows.get(0).id())).isEqualTo(before.get(rows.get(0).id()));
    assertThat(rowsById().get(rows.get(1).id())).isEqualTo(before.get(rows.get(1).id()));
    assertThat(storedValue(rows.get(2).id()))
        .startsWith("qh1." + RecordingSecretCipher.CURRENT_KID + ".");

    for (ConnectionStoreException.Kind kind :
        List.of(ConnectionStoreException.Kind.BUSY, ConnectionStoreException.Kind.FAILED)) {
      repository.failNext(Method.FIND_ALL, kind);
      expectFailure(catalog::reencryptStoredPasswords, STORE_KINDS.get(kind));
    }
    assertThat(repository.calls())
        .as("행을 읽지 못하면 쓰지 않는다")
        .containsExactly(Method.FIND_ALL, Method.FIND_ALL);
  }

  /**
   * P1-08c 리뷰 A-R1: 쓰기가 처음 STORE_BUSY 로 끝나면 그 뒤로는 쓰지 않는다 (행마다 busy_timeout 을 기다리지 않는다). 옮길 수 있었던
   * 나머지 행은 암호화하지 않고 저장소 실패로 센다. 현재 키와 모르는 키의 행은 그대로 센다. 모든 행은 바이트 그대로이고, 다음 실행이 남은 행을 옮긴다.
   */
  @Test
  void theFirstBusyWriteStopsFurtherWritesAndTheRestCountAsStoreFailed() {
    Map<String, StoredConnection> rows = new LinkedHashMap<>();
    for (String name : List.of("a-busy", "b-prev", "c-current", "d-prev", "e-unknown", "f-prev")) {
      rows.put(name, catalog.create(In.pg(null).name(name).build(), password(secret)));
    }
    for (String name : List.of("a-busy", "b-prev", "d-prev", "f-prev")) {
      sealUnder(RecordingSecretCipher.PREVIOUS_KID, rows.get(name), secret);
    }
    sealUnder(RecordingSecretCipher.UNKNOWN_KID, rows.get("e-unknown"), secret);
    Map<ConnectionId, StoredConnectionRow> before = rowsById();
    AtomicInteger writes = new AtomicInteger();
    repository.beforeReplace(
        () -> {
          if (writes.incrementAndGet() == 1) {
            throw new ConnectionStoreException(ConnectionStoreException.Kind.BUSY);
          }
        });
    clearRecorders();

    ReencryptionResult result = catalog.reencryptStoredPasswords();

    assertThat(result)
        .as("a 는 BUSY, b·d·f 는 쓰지 않아 저장소 실패, c 는 현재 키, e 는 모르는 키")
        .isEqualTo(new ReencryptionResult(6, 1, 0, 1, 0, 0, 0, 4));
    assertThat(result.remaining()).isEqualTo(5);
    assertThat(writes.get()).as("쓰기 시도는 정확히 한 번").isEqualTo(1);
    assertThat(repository.calls()).containsExactly(Method.FIND_ALL, Method.REPLACE_PASSWORD);
    assertThat(cipher.encryptContexts())
        .as("BUSY 뒤의 행은 암호화하지 않는다")
        .containsExactly(
            ConnectionSecretContexts.password(
                rows.get("a-busy").id(), rows.get("a-busy").settings()));
    assertThat(rowsById()).as("모든 행이 바이트 그대로다").isEqualTo(before);

    repository.beforeReplace(() -> {});
    assertThat(catalog.reencryptStoredPasswords())
        .as("다음 실행(다음 기동)은 남은 이전 키의 행을 옮긴다")
        .isEqualTo(new ReencryptionResult(6, 1, 4, 1, 0, 0, 0, 0));
    for (String name : List.of("a-busy", "b-prev", "d-prev", "f-prev")) {
      assertThat(storedValue(rows.get(name).id()))
          .as(name)
          .startsWith("qh1." + RecordingSecretCipher.CURRENT_KID + ".");
    }
  }

  /** P1-08c 리뷰 A-R1: STORE_FAILED 는 계속 가고, 그 뒤의 첫 STORE_BUSY 에서 쓰기를 멈춘다. 앞에서 옮긴 행은 그대로 현재 키다. */
  @Test
  void aBusyWriteAfterSuccessfulAndFailedWritesStopsOnlyTheRowsAfterIt() {
    List<StoredConnection> rows = new ArrayList<>();
    for (String name : List.of("a", "b", "c", "d", "e")) {
      StoredConnection row = catalog.create(In.pg(null).name(name).build(), password(secret));
      sealUnder(RecordingSecretCipher.PREVIOUS_KID, row, secret);
      rows.add(row);
    }
    List<Optional<ConnectionStoreException.Kind>> outcomes =
        new ArrayList<>(
            List.of(
                Optional.empty(),
                Optional.of(ConnectionStoreException.Kind.FAILED),
                Optional.of(ConnectionStoreException.Kind.BUSY)));
    repository.beforeReplace(
        () -> {
          Optional<ConnectionStoreException.Kind> next =
              outcomes.isEmpty() ? Optional.empty() : outcomes.remove(0);
          next.ifPresent(
              kind -> {
                throw new ConnectionStoreException(kind);
              });
        });
    clearRecorders();

    assertThat(catalog.reencryptStoredPasswords())
        .isEqualTo(new ReencryptionResult(5, 0, 1, 0, 0, 0, 0, 4));
    assertThat(repository.calls())
        .as("a 는 쓰고, b 는 FAILED 로 계속, c 는 BUSY 로 멈춤, d·e 는 쓰지 않는다")
        .containsExactly(
            Method.FIND_ALL,
            Method.REPLACE_PASSWORD,
            Method.REPLACE_PASSWORD,
            Method.REPLACE_PASSWORD);
    assertThat(outcomes).isEmpty();
    assertThat(storedValue(rows.get(0).id()))
        .startsWith("qh1." + RecordingSecretCipher.CURRENT_KID + ".");
    for (StoredConnection row : rows.subList(1, rows.size())) {
      assertThat(storedValue(row.id()))
          .startsWith("qh1." + RecordingSecretCipher.PREVIOUS_KID + ".");
    }
  }

  /**
   * AC7: 다시 암호화가 행을 읽은 뒤 쓰기 전에 관리자의 수정이 커밋되면 그 행은 동시 변경으로 건너뛰고 수정의 값이 남는다. 저장 값을 그대로 두는 수정(KEEP)도
   * 버전이 늘었으므로 덮지 않는다.
   */
  @Test
  void anAdminUpdateBetweenReadAndWriteWinsAndTheRowIsSkipped() {
    StoredConnection keep = catalog.create(In.pg(null).name("a-keep").build(), password(secret));
    StoredConnection change =
        catalog.create(In.pg(null).name("b-change").build(), password(secret));
    String keptValue = sealUnder(RecordingSecretCipher.PREVIOUS_KID, keep, secret);
    sealUnder(RecordingSecretCipher.PREVIOUS_KID, change, secret);
    List<Runnable> adminWrites =
        new ArrayList<>(
            List.of(
                () -> catalog.update(keep.id(), 1, In.pg(null).name("a-renamed").build(), null),
                () ->
                    catalog.update(
                        change.id(),
                        1,
                        In.pg(null).name("b-change").build(),
                        password(newSecret))));
    repository.beforeReplace(
        () -> {
          if (!adminWrites.isEmpty()) {
            adminWrites.remove(0).run();
          }
        });

    assertThat(catalog.reencryptStoredPasswords())
        .isEqualTo(new ReencryptionResult(2, 0, 0, 0, 0, 0, 2, 0));

    StoredConnectionRow kept = repository.row(keep.id()).orElseThrow();
    assertThat(kept.values().name()).isEqualTo("a-renamed");
    assertThat(kept.values().encryptedPassword()).as("KEEP 이 쓴 값 그대로").isEqualTo(keptValue);
    assertThat(kept.version()).isEqualTo(2);
    StoredConnectionRow changed = repository.row(change.id()).orElseThrow();
    assertThat(cipher.plaintextOf(changed.values().encryptedPassword())).isEqualTo(newSecret);
    assertThat(changed.version()).isEqualTo(2);

    repository.beforeReplace(() -> {});
    assertThat(catalog.reencryptStoredPasswords())
        .as("다음 실행은 남은 이전 키의 행을 옮긴다")
        .isEqualTo(new ReencryptionResult(2, 1, 1, 0, 0, 0, 0, 0));
  }

  /** AC7: 다시 암호화가 먼저 커밋되면 그 전에 읽은 버전으로 하는 수정은 VERSION_CONFLICT 이고 아무것도 쓰지 않는다. */
  @Test
  void afterAReencryptionAnUpdateWithTheVersionReadBeforeIsAVersionConflict() {
    StoredConnection row = catalog.create(In.pg(null).name("a").build(), password(secret));
    sealUnder(RecordingSecretCipher.PREVIOUS_KID, row, secret);
    long readByTheAdmin = catalog.get(row.id()).version();

    assertThat(catalog.reencryptStoredPasswords().reencrypted()).isEqualTo(1);
    String reencrypted = storedValue(row.id());

    expectFailure(
        () -> catalog.update(row.id(), readByTheAdmin, In.pg(null).name("x").build(), null),
        Kind.VERSION_CONFLICT);
    expectFailure(
        () ->
            catalog.update(
                row.id(), readByTheAdmin, In.pg(null).name("x").build(), password(newSecret)),
        Kind.VERSION_CONFLICT);
    assertThat(storedValue(row.id())).isEqualTo(reencrypted);
    assertThat(catalog.get(row.id()).version()).isEqualTo(readByTheAdmin + 1);
    assertThat(
            catalog
                .update(row.id(), readByTheAdmin + 1, In.pg(null).name("x").build(), null)
                .version())
        .isEqualTo(readByTheAdmin + 2);
  }

  /**
   * AC8: 두 번째 실행은 0 행이고 아무것도 쓰지 않는다. k 행 뒤에 멈춘 실행(저장소가 예외를 던진다)은 앞의 k 행을 현재 키로, 나머지를 이전 키로 남기고 모든
   * 행은 현재 키와 이전 키를 아는 암호기로 열린다. 다시 실행하면 끝난다.
   */
  @Test
  void aRunThatStopsAfterKRowsLeavesEveryRowReadableAndARerunFinishesIdempotently() {
    List<StoredConnection> rows = new ArrayList<>();
    for (String name : List.of("a", "b", "c", "d", "e")) {
      StoredConnection row = catalog.create(In.pg(null).name(name).build(), password(secret));
      sealUnder(RecordingSecretCipher.PREVIOUS_KID, row, secret);
      rows.add(row);
    }
    int k = 2;
    AtomicInteger replaces = new AtomicInteger();
    repository.beforeReplace(
        () -> {
          if (replaces.incrementAndGet() > k) {
            throw new IllegalStateException("simulated crash");
          }
        });

    assertThat(catchThrowable(catalog::reencryptStoredPasswords))
        .isExactlyInstanceOf(IllegalStateException.class);

    for (int i = 0; i < rows.size(); i++) {
      String kid = i < k ? RecordingSecretCipher.CURRENT_KID : RecordingSecretCipher.PREVIOUS_KID;
      assertThat(storedValue(rows.get(i).id())).as("row %d", i).startsWith("qh1." + kid + ".");
      assertThat(catalog.testStored(rows.get(i).id()).succeeded()).isTrue();
    }

    repository.beforeReplace(() -> {});
    assertThat(catalog.reencryptStoredPasswords())
        .isEqualTo(new ReencryptionResult(5, k, 5 - k, 0, 0, 0, 0, 0));
    Map<ConnectionId, StoredConnectionRow> done = rowsById();
    clearRecorders();

    assertThat(catalog.reencryptStoredPasswords())
        .isEqualTo(new ReencryptionResult(5, 5, 0, 0, 0, 0, 0, 0));
    assertThat(repository.calls()).as("두 번째 실행은 읽기만 한다").containsExactly(Method.FIND_ALL);
    assertThat(cipher.decryptContexts()).isEmpty();
    assertThat(rowsById()).isEqualTo(done);
    cipher.forgetPreviousKey();
    for (StoredConnection row : rows) {
      assertThat(catalog.testStored(row.id()).succeeded()).isTrue();
    }
  }

  private String sealUnder(String kid, StoredConnection connection, String plaintext) {
    String stored =
        cipher.seal(
            kid,
            plaintext.toCharArray(),
            ConnectionSecretContexts.password(connection.id(), connection.settings()));
    replaceStoredValue(connection.id(), stored);
    return stored;
  }

  private Map<ConnectionId, StoredConnectionRow> rowsById() {
    Map<ConnectionId, StoredConnectionRow> rows = new HashMap<>();
    for (StoredConnectionRow row : repository.findAll()) {
      rows.put(row.connectionId(), row);
    }
    repository.clearCalls();
    return rows;
  }

  // ---- 도우미 ----

  private ConnectionPassword password(String value) {
    ConnectionPassword password = ConnectionPassword.of(value.toCharArray());
    callerPasswords.add(password);
    return password;
  }

  private ConnectionCatalogException expectFailure(ThrowingCallable call, Kind kind) {
    Throwable thrown = catchThrowable(call);
    assertThat(thrown).isExactlyInstanceOf(ConnectionCatalogException.class);
    ConnectionCatalogException failure = (ConnectionCatalogException) thrown;
    assertThat(failure.kind()).isEqualTo(kind);
    assertThat(failure.getCause()).isNull();
    assertThat(failure.getSuppressed()).isEmpty();
    caught.add(failure);
    return failure;
  }

  private String storedValue(ConnectionId id) {
    return repository.row(id).orElseThrow().values().encryptedPassword();
  }

  private void replaceStoredValue(ConnectionId id, String stored) {
    repository.replaceValues(
        id, edit(repository.row(id).orElseThrow().values(), "encryptedPassword", stored));
  }

  private void clearRecorders() {
    events.clear();
    repository.clearCalls();
    cipher.clearCalls();
    pools.closed.clear();
    pools.writesAtClose.clear();
  }

  private FakeProvider provider(DatabaseType type) {
    return type == DatabaseType.POSTGRESQL ? postgres : mariadb;
  }

  private static void assertZeroed(char[] array) {
    for (char c : array) {
      assertThat(c).as("평문 배열을 0 으로 덮었다").isEqualTo('\0');
    }
  }

  /** 저장소 밖에서 한 열을 바꾼 값 (직접 SQL 에 해당). */
  @SuppressWarnings("unchecked")
  private static StoredConnectionRow.Values edit(
      StoredConnectionRow.Values v, String column, Object value) {
    return new StoredConnectionRow.Values(
        column.equals("name") ? (String) value : v.name(),
        column.equals("nameKey") ? (String) value : v.nameKey(),
        column.equals("databaseType") ? (String) value : v.databaseType(),
        column.equals("host") ? (String) value : v.host(),
        v.port(),
        v.databaseName(),
        column.equals("username") ? (String) value : v.username(),
        column.equals("connectTimeoutMillis") ? (Long) value : v.connectTimeoutMillis(),
        column.equals("maxPoolSize") ? (Integer) value : v.maxPoolSize(),
        v.enabled(),
        column.equals("options") ? (Map<String, String>) value : v.options(),
        column.equals("encryptedPassword") ? (String) value : v.encryptedPassword());
  }

  /** 입력을 만드는 도우미. 기본값은 규칙에 맞는 PostgreSQL 또는 MariaDB 설정이다. */
  static final class In {
    private String name;
    private DatabaseType type;
    private String host;
    private int port;
    private String db = "app";
    private String user = "app_user";
    private Duration timeout = Duration.ofSeconds(5);
    private int pool = 5;
    private final Map<String, String> options = new HashMap<>();
    private boolean enabled = true;

    static In pg(String sslmode) {
      In in = new In();
      in.name = "prod-pg";
      in.type = DatabaseType.POSTGRESQL;
      in.host = "db-01.example.com";
      in.port = 5432;
      return in.option("sslmode", sslmode);
    }

    static In maria(String sslMode) {
      In in = new In();
      in.name = "prod-maria";
      in.type = DatabaseType.MARIADB;
      in.host = "maria.example.com";
      in.port = 3306;
      return in.option("sslMode", sslMode);
    }

    In name(String value) {
      name = value;
      return this;
    }

    In type(DatabaseType value) {
      type = value;
      return this;
    }

    In host(String value) {
      host = value;
      return this;
    }

    In port(int value) {
      port = value;
      return this;
    }

    In db(String value) {
      db = value;
      return this;
    }

    In user(String value) {
      user = value;
      return this;
    }

    In timeout(Duration value) {
      timeout = value;
      return this;
    }

    In pool(int value) {
      pool = value;
      return this;
    }

    In enabled(boolean value) {
      enabled = value;
      return this;
    }

    /** null 값이면 그 옵션을 뺀다. */
    In option(String optionName, String value) {
      if (value == null) {
        options.remove(optionName);
      } else {
        options.put(optionName, value);
      }
      return this;
    }

    /** 메시지에 나오면 안 되는 입력 값들. */
    List<String> values() {
      List<String> values = new ArrayList<>(List.of(host, db, user));
      values.addAll(options.values());
      return values;
    }

    ConnectionInput build() {
      return new ConnectionInput(name, type, host, port, db, user, timeout, pool, options, enabled);
    }

    @Override
    public String toString() {
      return build().toString();
    }
  }

  /** 정해진 순서와 허용 목록을 가진 Provider. 접속하지 않고 받은 것을 기록한다. */
  private final class FakeProvider implements DatabaseProvider {
    private final DatabaseType type;
    private final Optional<TlsModeOrder> order;
    private final Map<String, Set<String>> allowed;
    final List<ConnectionSettings> tested = new ArrayList<>();
    final List<ConnectionPassword> passwords = new ArrayList<>();
    final List<String> receivedPasswords = new ArrayList<>();
    Supplier<ConnectionTestResult> result;
    Runnable duringTest = () -> {};

    FakeProvider(DatabaseType type, TlsModeOrder order, Map<String, Set<String>> allowed) {
      this.type = type;
      this.order = Optional.of(order);
      this.allowed = allowed;
      this.result = () -> ConnectionTestResult.success(type.name(), "1", Duration.ofMillis(2));
    }

    @Override
    public DatabaseType type() {
      return type;
    }

    @Override
    public ConnectionTestResult testConnection(
        ConnectionSettings settings, ConnectionPassword password) {
      events.add("provider.testConnection");
      assertThat(password.isDestroyed()).isFalse();
      tested.add(settings);
      passwords.add(password);
      receivedPasswords.add(new String(password.copyChars()));
      duringTest.run();
      return result.get();
    }

    @Override
    public void checkSettings(ConnectionSettings settings) {
      if (settings.type() != type) {
        throw new IllegalArgumentException("다른 종류");
      }
      events.add("provider.checkSettings");
      for (Map.Entry<String, String> option : settings.options().entrySet()) {
        Set<String> values = allowed.get(option.getKey());
        if (values == null || !values.contains(option.getValue())) {
          throw InvalidConnectionSettingsException.optionNotAllowed(option.getKey());
        }
      }
    }

    @Override
    public Optional<TlsModeOrder> tlsModeOrder() {
      return order;
    }
  }

  /**
   * 닫기와 조회 경로의 풀 열기(ensureOpen, P1-12b)를 기록하는 풀. 버전 없는 열기(open)는 카탈로그가 부르지 않아야 한다. ensureOpen 은 실제
   * 풀처럼 같은 버전이면 그대로 두고 없거나 다르면 연다 ({@link #ensureOpens} 가 센다).
   */
  private final class FakePools implements ConnectionPools {
    final List<ConnectionId> closed = new ArrayList<>();
    final List<Long> writesAtClose = new ArrayList<>();
    final List<String> ensured = new ArrayList<>();
    final List<ConnectionPassword> ensurePasswords = new ArrayList<>();
    final List<String> ensureReceived = new ArrayList<>();
    final Map<ConnectionId, Long> openVersions = new HashMap<>();
    RuntimeException closeFailure;
    RuntimeException ensureFailure;
    int opens;
    int ensureOpens;

    /** 리뷰 B-R2: 버전을 정한 닫기 ("id@버전"). */
    final List<String> conditionalCloses = new ArrayList<>();

    /** 리뷰 B-R2: ensureOpen 이 끝난 바로 뒤에 일어나는 일 (관리자의 지우기, 끄기 등). */
    Runnable afterEnsure = () -> {};

    /**
     * 리뷰 C2-R2: ensureOpen 이 풀을 보기 바로 앞에 일어나는 일 (관리자가 쓰기를 확정하고 풀을 닫은 다음 이 조회의 ensureOpen 이 온다). 한
     * 번만 돈다. 그 안에서 다음 ensureOpen 의 일을 다시 정할 수 있다.
     */
    Runnable beforeEnsure = () -> {};

    /** 리뷰 C2-R2: closeIfVersion 이 돌려준 값 (true 면 그 버전의 풀을 정말 닫았다). */
    final List<Boolean> conditionalCloseResults = new ArrayList<>();

    /** 리뷰 B-R2: 버전을 정한 닫기 바로 앞에 일어나는 일. */
    Runnable beforeConditionalClose = () -> {};

    RuntimeException conditionalCloseFailure;

    @Override
    public void open(ConnectionId id, ConnectionSettings settings, ConnectionPassword password) {
      opens++;
    }

    @Override
    public boolean ensureOpen(
        ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password) {
      Runnable before = beforeEnsure;
      beforeEnsure = () -> {};
      before.run();
      events.add("pools.ensureOpen");
      assertThat(password.isDestroyed()).as("풀에 줄 때 비밀번호는 살아 있다").isFalse();
      ensured.add(id.value() + "@" + version);
      ensurePasswords.add(password);
      ensureReceived.add(new String(password.copyChars()));
      if (ensureFailure != null) {
        throw ensureFailure;
      }
      Long current = openVersions.get(id);
      boolean opened = current == null || current != version;
      if (opened) {
        openVersions.put(id, version);
        ensureOpens++;
      }
      Runnable after = afterEnsure;
      afterEnsure = () -> {};
      after.run();
      return opened;
    }

    @Override
    public boolean closeIfVersion(ConnectionId id, long version) {
      events.add("pools.closeIfVersion");
      beforeConditionalClose.run();
      conditionalCloses.add(id.value() + "@" + version);
      if (conditionalCloseFailure != null) {
        throw conditionalCloseFailure;
      }
      Long current = openVersions.get(id);
      if (current == null || current != version) {
        conditionalCloseResults.add(false);
        return false;
      }
      openVersions.remove(id);
      conditionalCloseResults.add(true);
      return true;
    }

    @Override
    public void close(ConnectionId id) {
      events.add("pools.close");
      openVersions.remove(id);
      closed.add(id);
      writesAtClose.add(repository.writes());
      if (closeFailure != null) {
        throw closeFailure;
      }
    }

    @Override
    public boolean isOpen(ConnectionId id) {
      return false;
    }

    @Override
    public void closeAll() {}
  }

  /** 카탈로그의 System.Logger (기본 구현은 java.util.logging) 를 모든 수준에서 붙잡는다. */
  private static final class LogCapture extends Handler {
    private final Logger logger;
    private final Level previousLevel;
    private final boolean previousParents;
    final List<String> lines = new CopyOnWriteArrayList<>();

    private LogCapture(Logger logger) {
      this.logger = logger;
      this.previousLevel = logger.getLevel();
      this.previousParents = logger.getUseParentHandlers();
    }

    static LogCapture start(String name) {
      LogCapture capture = new LogCapture(Logger.getLogger(name));
      capture.setLevel(Level.ALL);
      capture.logger.setLevel(Level.ALL);
      capture.logger.setUseParentHandlers(false);
      capture.logger.addHandler(capture);
      return capture;
    }

    @Override
    public void publish(LogRecord record) {
      lines.add(
          record.getLevel()
              + " "
              + new SimpleFormatter().formatMessage(record)
              + (record.getThrown() == null ? "" : " thrown=" + record.getThrown()));
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}

    void stop() {
      logger.removeHandler(this);
      logger.setLevel(previousLevel);
      logger.setUseParentHandlers(previousParents);
    }

    String text() {
      return String.join("\n", lines);
    }
  }
}
