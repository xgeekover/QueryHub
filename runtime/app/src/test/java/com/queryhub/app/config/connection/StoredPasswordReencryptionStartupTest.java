package com.queryhub.app.config.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.crypto.AesGcmSecretCipher;
import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionRepository;
import com.queryhub.application.connection.ConnectionSecretContexts;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping;

/**
 * P1-08c AC10 (K1 「기동 때 자동 (권장)」, K4 「기동은 막지 않음 (권장)」), AC12 (앱 부분): 실제 QueryHubApplication 과 임시
 * 데이터 디렉터리의 SQLite 저장소로 기동 때의 다시 암호화를 본다.
 *
 * <ul>
 *   <li>이전 키 P 로 쓴 행이 있는 저장소를 현재 키 N 과 이전 키 P 로 띄우면, 웹 서버가 포트를 연 순간에 그 행들은 이미 N 의 키 ID 다. 다시 암호화 줄은
 *       INFO 이고 키 보고는 다른 키 0 이다. 줄의 순서는 다시 암호화, 키 보고, 포트 열기다. 새 값은 N 만 아는 암호기로 원래 비밀번호가 된다. 다시 띄우면
 *       0 행이다.
 *   <li>STORE_BUSY(다른 연결이 쓰기 잠금을 쥔 실제 SQLite), 손상된 값, 키 목록에 없는 세 번째 키의 행이 있으면 다시 암호화 줄은 WARN 이고 기동은
 *       성공한다. 그 행들의 저장 값은 바이트 그대로다. 세 번째 키의 행은 그대로 PASSWORD_KEY_UNKNOWN 이다. 첫 BUSY 뒤로는 쓰지 않고(리뷰
 *       A-R1, 옮길 수 있던 행도 저장소 실패로 센다), 키 보고는 재암호화 줄을 가리킨다(A-R2). 쓰기 잠금이 풀린 다음 기동이 남은 행을 옮긴다.
 *   <li>다시 암호화하는 관리 엔드포인트는 없다 (등록된 모든 요청 매핑).
 *   <li>출력에는 키 값, 저장 값, 비밀번호, 접속 ID 가 없다 (다시 암호화와 키 보고 줄에는 수와 키 ID 만).
 * </ul>
 *
 * <p>키는 고정 테스트 키(TestMasterKey, NOT A SECRET)와 실행마다 무작위로 만든 버리는 세 번째 키다. 이전 키는 프로세스 목록에 보이지 않는 속성
 * 소스(기본 속성)로 넘긴다.
 */
class StoredPasswordReencryptionStartupTest {

  private static final String REENCRYPTION = "저장된 접속 비밀번호 재암호화";
  private static final String REPORT = "저장된 접속 비밀번호의 키 보고";
  private static final String PORT_OPENED = "Tomcat started on port";

  private static final String CURRENT = TestMasterKey.VALUE;
  private static final String PREVIOUS = TestMasterKey.PREVIOUS_VALUE;

  private static final SecureRandom RANDOM = new SecureRandom();

  @TempDir Path tmp;

  @BeforeAll
  static void loadNative() throws Exception {
    TestSqlite.loadNativeOnce();
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void previousKeyRowsCarryTheCurrentKidBeforeThePortOpensAndASecondStartChangesNothing(
      CapturedOutput output) throws Exception {
    Path dataDir = tmp.resolve("data");
    Map<ConnectionId, String> passwords = new LinkedHashMap<>();
    Map<ConnectionId, ConnectionSettings> settings = new LinkedHashMap<>();
    try (ConfigurableApplicationContext underPrevious = start(dataDir, PREVIOUS, null, null)) {
      ConnectionCatalog catalog = underPrevious.getBean(ConnectionCatalog.class);
      for (String name : List.of("rot-a", "rot-b")) {
        String password = "p8c-" + UUID.randomUUID();
        var created =
            catalog.create(
                ConnectionCatalogConfigurationTest.input(name, Map.of()),
                ConnectionPassword.of(password.toCharArray()));
        passwords.put(created.id(), password);
        settings.put(created.id(), created.settings());
      }
    }
    Map<ConnectionId, StoredRow> before = storedRows(dataDir);
    assertThat(before.values()).allSatisfy(row -> assertThat(row.kid()).isEqualTo(kid(PREVIOUS)));
    int start = output.getAll().length();

    AtomicReference<Map<ConnectionId, StoredRow>> atPortOpen = new AtomicReference<>();
    ApplicationListener<WebServerInitializedEvent> listener =
        event -> atPortOpen.set(readOrFail(dataDir));
    try (ConfigurableApplicationContext rotated = start(dataDir, CURRENT, PREVIOUS, listener)) {
      assertThat(rotated.isActive()).isTrue();
      assertThat(atPortOpen.get()).as("포트를 연 순간의 저장 값").isNotNull();
      assertThat(atPortOpen.get().values())
          .as("웹 서버가 포트를 열 때 이미 현재 키다")
          .allSatisfy(row -> assertThat(row.kid()).isEqualTo(kid(CURRENT)));

      String startOutput = output.getAll().substring(start);
      String reencryptionLine = singleLine(startOutput, REENCRYPTION);
      assertThat(reencryptionLine)
          .contains(" INFO ")
          .contains(
              REENCRYPTION
                  + " (현재 키 ID "
                  + kid(CURRENT)
                  + ", 이전 키 ID "
                  + kid(PREVIOUS)
                  + "): 전체 2, 대상 2, 다시 암호화 2, 모르는 키 0, 손상 0, 규칙 위반 0, 동시 변경으로 건너뜀 0, 저장소 실패 0");
      String reportLine = singleLine(startOutput, REPORT);
      assertThat(reportLine)
          .contains(" INFO ")
          .endsWith(REPORT + ": 전체 2, 현재 마스터 키 2, 다른 키 0 {}, 읽지 못함 0");
      assertThat(startOutput.indexOf(reencryptionLine))
          .as("다시 암호화 다음에 키 보고")
          .isLessThan(startOutput.indexOf(reportLine));
      assertThat(startOutput.indexOf(reportLine))
          .as("둘 다 포트를 열기 전")
          .isLessThan(startOutput.indexOf(PORT_OPENED));

      AesGcmSecretCipher currentOnly = new AesGcmSecretCipher(key(CURRENT), List.of());
      Map<ConnectionId, StoredRow> after = storedRows(dataDir);
      for (Map.Entry<ConnectionId, StoredRow> entry : after.entrySet()) {
        ConnectionId id = entry.getKey();
        StoredRow row = entry.getValue();
        assertThat(
                currentOnly.decrypt(
                    row.encrypted(), ConnectionSecretContexts.password(id, settings.get(id))))
            .as("새 값은 현재 키만으로 원래 비밀번호다")
            .isEqualTo(passwords.get(id));
        assertThat(row.version()).isEqualTo(before.get(id).version() + 1);
        assertThat(row.updatedAt()).as("updated_at 은 그대로다").isEqualTo(before.get(id).updatedAt());
      }

      assertNoReencryptionRoute(rotated);
    }

    Map<ConnectionId, StoredRow> rotatedRows = storedRows(dataDir);
    int again = output.getAll().length();
    try (ConfigurableApplicationContext second = start(dataDir, CURRENT, PREVIOUS, null)) {
      assertThat(second.isActive()).isTrue();
      assertThat(singleLine(output.getAll().substring(again), REENCRYPTION))
          .contains(" INFO ")
          .contains(": 전체 2, 대상 0, 다시 암호화 0, 모르는 키 0, 손상 0,");
    }
    assertThat(storedRows(dataDir)).as("두 번째 기동은 아무것도 쓰지 않는다").isEqualTo(rotatedRows);

    assertNoSecrets(output.getAll(), passwords.values(), before, rotatedRows);
  }

  @Test
  @Timeout(120)
  @ExtendWith(OutputCaptureExtension.class)
  void busyDamagedAndThirdKeyRowsGiveAWarnAndStartupStillSucceeds(CapturedOutput output)
      throws Exception {
    Path dataDir = tmp.resolve("data");
    Map<String, ConnectionId> ids = new LinkedHashMap<>();
    Map<String, ConnectionSettings> settings = new LinkedHashMap<>();
    List<String> passwords = new ArrayList<>();
    try (ConfigurableApplicationContext underPrevious = start(dataDir, PREVIOUS, null, null)) {
      ConnectionCatalog catalog = underPrevious.getBean(ConnectionCatalog.class);
      // 이름 키 순(findAll 의 순서)으로 a 가 처음 저장소에 쓴다.
      for (String name : List.of("a-busy", "b-damaged", "c-good", "d-third")) {
        String password = "p8c-" + UUID.randomUUID();
        passwords.add(password);
        var created =
            catalog.create(
                ConnectionCatalogConfigurationTest.input(name, Map.of()),
                ConnectionPassword.of(password.toCharArray()));
        ids.put(name, created.id());
        settings.put(name, created.settings());
      }
    }
    Map<ConnectionId, StoredRow> seeded = storedRows(dataDir);
    String damaged = tamper(seeded.get(ids.get("b-damaged")).encrypted());
    byte[] thirdBytes = randomKeyBytes();
    MasterKey third = new MasterKey(thirdBytes);
    String underThird =
        new AesGcmSecretCipher(third, List.of())
            .encrypt(
                passwords.get(3),
                ConnectionSecretContexts.password(ids.get("d-third"), settings.get("d-third")));
    setStoredValue(dataDir, ids.get("b-damaged"), damaged);
    setStoredValue(dataDir, ids.get("d-third"), underThird);
    Map<ConnectionId, StoredRow> before = storedRows(dataDir);
    int start = output.getAll().length();

    BusyOnFirstReplace busy = new BusyOnFirstReplace(dataDir);
    try (ConfigurableApplicationContext rotated =
        start(
            dataDir,
            CURRENT,
            PREVIOUS,
            null,
            context -> context.getBeanFactory().addBeanPostProcessor(busy))) {
      assertThat(rotated.isActive()).as("남은 행이 있어도 기동한다 (K4)").isTrue();
      assertThat(busy.replaces.get())
          .as("A-R1: a 의 BUSY 뒤로는 쓰지 않는다 (c 도 쓰기까지 가지 않는다)")
          .isEqualTo(1);
      assertThat(busy.busyKind.get()).as("a 의 쓰기는 실제 SQLITE_BUSY 였다").isEqualTo("BUSY");

      String startOutput = output.getAll().substring(start);
      assertThat(singleLine(startOutput, REENCRYPTION))
          .contains(" WARN ")
          .contains(
              "): 전체 4, 대상 4, 다시 암호화 0, 모르는 키 1, 손상 1, 규칙 위반 0, 동시 변경으로 건너뜀 0, 저장소 실패 2"
                  + " - 현재 키로 옮기지 못한 4 행의 비밀번호는 다시 입력해 저장해야 한다");
      TreeMap<String, Integer> otherKeys = new TreeMap<>(Map.of(kid(PREVIOUS), 3, third.kid(), 1));
      assertThat(singleLine(startOutput, REPORT))
          .contains(" WARN ")
          .endsWith(
              REPORT
                  + ": 전체 4, 현재 마스터 키 0, 다른 키 4 "
                  + otherKeys
                  + ", 읽지 못함 0 - 키 목록에 없는 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다"
                  + " (이전 키를 둔 이번 기동은 재암호화를 이미 시도했다."
                  + " 이전 키의 행이 남은 까닭은 바로 앞 재암호화 줄의 수를 본다)");

      Map<ConnectionId, StoredRow> after = storedRows(dataDir);
      for (String name : List.of("a-busy", "b-damaged", "c-good", "d-third")) {
        assertThat(after.get(ids.get(name)))
            .as("%s 는 바이트 그대로이고 버전도 그대로다", name)
            .isEqualTo(before.get(ids.get(name)));
      }

      // AC12: 이전 키가 있어도 키 목록에 없는 세 번째 키의 행은 PASSWORD_KEY_UNKNOWN 이다 (접속하기 전에 실패한다).
      ConnectionCatalog catalog = rotated.getBean(ConnectionCatalog.class);
      assertThatThrownBy(() -> catalog.testStored(ids.get("d-third")))
          .isInstanceOfSatisfying(
              ConnectionCatalogException.class,
              failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_KEY_UNKNOWN));
      assertThatThrownBy(() -> catalog.testStored(ids.get("b-damaged")))
          .isInstanceOfSatisfying(
              ConnectionCatalogException.class,
              failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_DAMAGED));
    }

    // A-R1: 쓰기 잠금이 풀린 다음 기동(이전 키 그대로)이 BUSY 로 남은 a 와 c 를 옮긴다.
    int restart = output.getAll().length();
    try (ConfigurableApplicationContext retried = start(dataDir, CURRENT, PREVIOUS, null)) {
      assertThat(retried.isActive()).isTrue();
      assertThat(singleLine(output.getAll().substring(restart), REENCRYPTION))
          .contains(" WARN ")
          .contains("): 전체 4, 대상 4, 다시 암호화 2, 모르는 키 1, 손상 1, 규칙 위반 0, 동시 변경으로 건너뜀 0, 저장소 실패 0");
      Map<ConnectionId, StoredRow> retriedRows = storedRows(dataDir);
      for (String name : List.of("a-busy", "c-good")) {
        assertThat(retriedRows.get(ids.get(name)).kid()).as(name).isEqualTo(kid(CURRENT));
      }
    }

    assertNoSecrets(output.getAll(), passwords, before, storedRows(dataDir));
    assertThat(output.getAll()).doesNotContainIgnoringCase(HexFormat.of().formatHex(thirdBytes));
  }

  // ---- 도우미 ----

  private static void assertNoReencryptionRoute(ConfigurableApplicationContext context) {
    List<String> routes = new ArrayList<>();
    for (RequestMappingInfoHandlerMapping mapping :
        context.getBeansOfType(RequestMappingInfoHandlerMapping.class).values()) {
      for (Map.Entry<RequestMappingInfo, ?> entry : mapping.getHandlerMethods().entrySet()) {
        routes.add(entry.getKey().getPatternValues() + " -> " + entry.getValue());
      }
    }
    assertThat(routes)
        .as("관리 API 의 접속 정보 경로는 있다")
        .anySatisfy(route -> assertThat(route).contains("/admin/api/v1/connections"));
    assertThat(routes)
        .as("다시 암호화하는 엔드포인트는 없다 (K1)")
        .noneSatisfy(
            route -> assertThat(route.toLowerCase(Locale.ROOT)).containsAnyOf("encrypt", "rotat"));
  }

  private static void assertNoSecrets(
      String output,
      Iterable<String> passwords,
      Map<ConnectionId, StoredRow> before,
      Map<ConnectionId, StoredRow> after) {
    assertThat(output)
        .doesNotContainIgnoringCase(CURRENT)
        .doesNotContainIgnoringCase(PREVIOUS)
        .doesNotContain(TestAdminToken.VALUE);
    for (String password : passwords) {
      assertThat(output).doesNotContain(password);
    }
    for (Map<ConnectionId, StoredRow> rows : List.of(before, after)) {
      for (Map.Entry<ConnectionId, StoredRow> entry : rows.entrySet()) {
        String stored = entry.getValue().encrypted();
        assertThat(output)
            .doesNotContain(stored)
            .doesNotContain(stored.substring(stored.lastIndexOf('.') + 1));
        for (String line : output.lines().toList()) {
          if (line.contains(REENCRYPTION) || line.contains(REPORT)) {
            assertThat(line)
                .as("수와 키 ID 만")
                .doesNotContain(entry.getKey().value())
                .doesNotContain("qh1.")
                .doesNotContainPattern("[0-9a-fA-F]{64}");
          }
        }
      }
    }
  }

  private static String singleLine(String output, String marker) {
    List<String> lines = output.lines().filter(line -> line.contains(marker)).toList();
    assertThat(lines).as("'%s' 줄", marker).hasSize(1);
    return lines.get(0);
  }

  private static ConfigurableApplicationContext start(
      Path dataDir,
      String currentHex,
      @Nullable String previousHex,
      @Nullable ApplicationListener<?> listener) {
    return start(dataDir, currentHex, previousHex, listener, null);
  }

  private static ConfigurableApplicationContext start(
      Path dataDir,
      String currentHex,
      @Nullable String previousHex,
      @Nullable ApplicationListener<?> listener,
      @Nullable ApplicationContextInitializer<ConfigurableApplicationContext> initializer) {
    List<String> properties = new ArrayList<>(List.of(TestAdminToken.PROPERTY));
    properties.add("queryhub.master-key=" + currentHex);
    if (previousHex != null) {
      properties.add("queryhub.master-key-previous=" + previousHex);
    }
    SpringApplicationBuilder builder =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(properties.toArray(String[]::new))
            .initializers(TestComponentScanExclusion::register);
    if (initializer != null) {
      builder.initializers(initializer);
    }
    if (listener != null) {
      builder.listeners(listener);
    }
    return builder.run(
        "--server.address=127.0.0.1", "--server.port=0", "--queryhub.data-dir=" + dataDir);
  }

  private static MasterKey key(String hex) {
    return new MasterKey(HexFormat.of().parseHex(hex));
  }

  private static String kid(String hex) {
    return key(hex).kid();
  }

  private static byte[] randomKeyBytes() {
    byte[] bytes = new byte[MasterKey.LENGTH];
    do {
      RANDOM.nextBytes(bytes);
    } while (MasterKey.allIdentical(bytes));
    return bytes;
  }

  /** 키 ID 는 그대로 두고 본문 가운데 글자 하나를 바꾼다 (저장 형식의 CHECK 는 통과하고 인증은 실패한다). */
  private static String tamper(String stored) {
    int body = stored.lastIndexOf('.') + 1;
    int at = body + (stored.length() - body) / 2;
    char replacement = stored.charAt(at) == 'A' ? 'B' : 'A';
    return stored.substring(0, at) + replacement + stored.substring(at + 1);
  }

  private static Connection open(Path dataDir) throws SQLException {
    return DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("queryhub.db"));
  }

  private static void setStoredValue(Path dataDir, ConnectionId id, String stored)
      throws SQLException {
    try (Connection connection = open(dataDir);
        PreparedStatement statement =
            connection.prepareStatement(
                "UPDATE database_connection SET encrypted_password = ? WHERE connection_id = ?")) {
      statement.setString(1, stored);
      statement.setString(2, id.value());
      assertThat(statement.executeUpdate()).isEqualTo(1);
    }
  }

  private static Map<ConnectionId, StoredRow> readOrFail(Path dataDir) {
    try {
      return storedRows(dataDir);
    } catch (SQLException failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static Map<ConnectionId, StoredRow> storedRows(Path dataDir) throws SQLException {
    Map<ConnectionId, StoredRow> rows = new LinkedHashMap<>();
    try (Connection connection = open(dataDir);
        Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT connection_id, encrypted_password, row_version, updated_at"
                    + " FROM database_connection ORDER BY name_key")) {
      while (result.next()) {
        rows.put(
            new ConnectionId(result.getString(1)),
            new StoredRow(result.getString(2), result.getLong(3), result.getString(4)));
      }
    }
    return rows;
  }

  /** 저장된 행에서 이 시험이 보는 값. */
  private record StoredRow(String encrypted, long version, String updatedAt) {
    String kid() {
      return encrypted.split("\\.")[1];
    }
  }

  /**
   * 저장소 빈을 감싼다: 다시 암호화의 첫 쓰기 동안 다른 SQLite 연결이 쓰기 잠금(BEGIN IMMEDIATE)을 쥔다. 그래서 그 쓰기는 busy_timeout 뒤
   * 실제 SQLITE_BUSY 로 끝난다 (저장소가 BUSY 로 바꾼다). 나머지 호출은 그대로 넘긴다.
   */
  private static final class BusyOnFirstReplace implements BeanPostProcessor {
    private final Path dataDir;
    private final AtomicInteger replaces = new AtomicInteger();
    private final AtomicReference<String> busyKind = new AtomicReference<>();

    BusyOnFirstReplace(Path dataDir) {
      this.dataDir = dataDir;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
      if (bean instanceof ConnectionRepository repository) {
        return new HoldingRepository(repository);
      }
      return bean;
    }

    private final class HoldingRepository implements ConnectionRepository {
      private final ConnectionRepository delegate;

      HoldingRepository(ConnectionRepository delegate) {
        this.delegate = delegate;
      }

      @Override
      public StoredConnectionRow insert(ConnectionId id, StoredConnectionRow.Values values) {
        return delegate.insert(id, values);
      }

      @Override
      public Optional<StoredConnectionRow> find(ConnectionId id) {
        return delegate.find(id);
      }

      @Override
      public List<StoredConnectionRow> findAll() {
        return delegate.findAll();
      }

      @Override
      public StoredConnectionRow update(
          ConnectionId id, long expectedVersion, StoredConnectionRow.Values values) {
        return delegate.update(id, expectedVersion, values);
      }

      @Override
      public boolean replaceEncryptedPassword(
          ConnectionId id, long expectedVersion, String expectedEncrypted, String newEncrypted) {
        if (replaces.getAndIncrement() > 0) {
          return delegate.replaceEncryptedPassword(
              id, expectedVersion, expectedEncrypted, newEncrypted);
        }
        try (Connection holder = open(dataDir);
            Statement statement = holder.createStatement()) {
          statement.execute("BEGIN IMMEDIATE");
          try {
            return delegate.replaceEncryptedPassword(
                id, expectedVersion, expectedEncrypted, newEncrypted);
          } catch (com.queryhub.application.connection.ConnectionStoreException failure) {
            busyKind.set(failure.kind().name());
            throw failure;
          } finally {
            statement.execute("ROLLBACK");
          }
        } catch (SQLException failure) {
          throw new IllegalStateException(failure);
        }
      }

      @Override
      public void delete(ConnectionId id) {
        delegate.delete(id);
      }
    }
  }
}
