package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import ch.qos.logback.classic.Level;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.JdbcQueryExecutor;
import com.queryhub.adapter.sql.JSqlParserSqlInspector;
import com.queryhub.app.it.support.DockerSandbox;
import com.queryhub.app.it.support.IntegrationHttp;
import com.queryhub.app.it.support.IntegrationRuntime;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RowConsumer;
import com.queryhub.application.query.RunReadOnlyQueryUseCase;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.ConnectionTestWarning;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;
import tools.jackson.databind.JsonNode;

/**
 * P1-07 AC18, AC19: 한 Provider 를 실제 서버(로컬 이미지 컨테이너)로 시험한다. 하위 클래스가 컨테이너 하나를 클래스 동안 띄운다 (한 번에 한 컨테이너
 * 클래스).
 *
 * <p>풀과 접속 테스트는 읽기 사용자({@value #READER}, 시험 표 {@value #TABLE} 에 SELECT, INSERT, UPDATE, DELETE 권한)로
 * 접속한다. 세션 수와 표 내용은 관리자 연결로 본다. 비밀번호는 실행마다 새로 만드는 버리는 값이다.
 *
 * <p>P1-12b (AC9-AC15): 조회 경로 시험은 실제 런타임(임시 SQLite 저장소, 실제 AES-GCM 암호기, 실제 Provider, 실제 풀)의 {@link
 * RunReadOnlyQueryUseCase} 로 이 서버에 조회한다. 읽기 사용자는 형식 표 {@value #TYPES_TABLE} 에 SELECT 권한이 있고, AC14 를
 * 위해 표를 만들 권한도 있다. 관찰한 값(형식 번호와 이름, SQLState, 오류 코드, DDL 의 결과)은 하위 클래스가 정하고 시험이 출력한다.
 *
 * <p>P2-05 (사람의 결정 R9): 유스케이스는 이제 SQL 검사기가 거부한 SQL 을 풀과 드라이버에 보내지 않는다. 그래서 그런 SQL 의 고정 시험은 검사기를 일부러
 * 건너뛰는 실행기 길({@link QueryRuntime#executorRun}, {@link QueryRuntime#executorFailure})로 돈다. 기대값은
 * Phase 1 그대로이고, 읽기 전용 트랜잭션과 롤백(둘째 층, ADR-004)이 막는 것과 막지 못하는 것의 증거다. 막지 못하는 medium 쓰기를 유스케이스가 부수 효과
 * 없이 거부한다는 것은 {@link #theUseCaseRejectsTheMediumWritesWithoutAnyEffectOrSession} 이 같은 SQL 로 본다.
 */
abstract class DatabaseProviderContainerTest {

  static final String DATABASE = "qh_it";
  static final String READER = "qh_reader";
  static final String TABLE = "probe";
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
  static final Duration SHORT_TIMEOUT = Duration.ofSeconds(2);

  /** AC18: 응답 없는 서버의 TIMEOUT 은 접속 제한 시간 + 5 초 안에 온다. */
  static final Duration TIMEOUT_ALLOWANCE = Duration.ofSeconds(5);

  /** P1-12a AC7: 풀 연결이 견뎌야 하는 서버의 잠, 접속 제한 시간({@link #SHORT_TIMEOUT}, 2 초)보다 길다. */
  static final Duration SERVER_SLEEP = Duration.ofSeconds(4);

  static String throwawayPassword() {
    return "it-" + UUID.randomUUID();
  }

  /**
   * 클래스의 컨테이너. 포트는 {@link SandboxContainers} 가 묶는다: 로컬 Docker 데몬은 127.0.0.1, 원격 데몬은 그 LAN 주소의
   * 18000-18999 (P1-12f).
   */
  abstract JdbcDatabaseContainer<?> container();

  abstract int containerPort();

  abstract JdbcProviderSpi spi();

  /** 컨테이너 관리자(슈퍼유저)의 연결. 세션 수와 표 내용을 본다. */
  abstract Connection adminConnection() throws SQLException;

  /**
   * 읽기 사용자와 시험 표를 만드는 SQL (관리자로 한 번 실행). P1-12b: 시험 표 {@value #TABLE} 에 SELECT, INSERT, UPDATE,
   * DELETE (AC10), 형식 표 {@value #TYPES_TABLE} 에 SELECT (AC9, {@link #typesTableSql}), 표를 만들 권한
   * (AC14).
   */
  abstract List<String> readerSetupSql(String readerPassword);

  /** 사용자의 서버 세션 수 (매개변수 1 개: 사용자 이름). */
  abstract String sessionCountSql();

  /** P1-12a AC7: 서버가 주어진 초 동안 잠자는 문장 (읽기 사용자가 읽기 전용 세션에서 실행할 수 있어야 한다). */
  abstract String serverSleepSql(long seconds);

  abstract String readerPassword();

  abstract String productNameFragment();

  /**
   * P1-10: 시험이 접속하는 데이터베이스 이름 (ConnectionSettings.databaseName). 기본은 {@value #DATABASE}. Oracle 은
   * 서비스 이름 (FREEPDB1) 이다.
   */
  String databaseName() {
    return DATABASE;
  }

  /**
   * P1-10 (Q3): 풀 연결의 읽기 전용 표시(readOnly=true)만으로 서버가 쓰기를 거부하는가. 기본은 거부한다(MariaDB, PostgreSQL:
   * SQLState 25006). Oracle 은 표시가 드라이버 안의 값일 뿐이라 거부하지 않는다 (P1-12b 가 SET TRANSACTION READ ONLY 로
   * 막는다).
   */
  boolean poolRefusesWrites() {
    return true;
  }

  /** 읽기 사용자를 만든 시험 클래스 (JUnit 은 시험 메서드마다 인스턴스를 새로 만든다). */
  private static final Set<Class<?>> READER_CREATED = ConcurrentHashMap.newKeySet();

  @BeforeEach
  void createReaderOnce() throws SQLException {
    if (READER_CREATED.contains(getClass())) {
      return;
    }
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      for (String sql : readerSetupSql(readerPassword())) {
        statement.execute(sql);
      }
    }
    READER_CREATED.add(getClass());
  }

  int mappedPort() {
    return container().getMappedPort(containerPort());
  }

  ConnectionSettings readerSettings(String database, Duration timeout, int maxPoolSize) {
    return new ConnectionSettings(
        spi().type(),
        SandboxContainers.connectHost(),
        mappedPort(),
        database,
        READER,
        timeout,
        maxPoolSize,
        Map.of());
  }

  ConnectionSettings localSettings(int port, Duration timeout) {
    return new ConnectionSettings(
        spi().type(), LoopbackPorts.LOOPBACK, port, databaseName(), READER, timeout, 1, Map.of());
  }

  static ConnectionPassword password(String value) {
    return ConnectionPassword.of(value.toCharArray());
  }

  JdbcDatabaseProvider provider() {
    return new JdbcDatabaseProvider(spi());
  }

  /**
   * P1-07 AC19, P1-12f F7: 클래스 컨테이너의 포트는 이 JVM 의 묶는 주소({@link SandboxContainers#decision()})에만 열린다.
   * 로컬 Docker 데몬은 127.0.0.1 (Docker 가 고른 포트), 원격 데몬은 그 LAN 주소의 18000-18999 포트다 (0.0.0.0, ::,
   * 127.0.0.1 이 아니다). 두 방식 모두 샌드박스 이름, 라벨 {@code sandbox=claude}, 2 GiB/CPU 2 개 한도가 있다.
   */
  @Test
  void containerPortsArePublishedOnTheBindAddressOnly() {
    DockerSandbox.Decision decision = SandboxContainers.decision();
    InspectContainerResponse info = container().getContainerInfo();

    assertThat(SandboxContainers.publishedHostIps(info))
        .as("docker inspect NetworkSettings.Ports 의 HostIp (%s)", decision.mode())
        .isNotEmpty()
        .containsOnly(decision.bindIp())
        .doesNotContain("0.0.0.0", "::");
    assertThat(info.getHostConfig().getPublishAllPorts()).isFalse();
    if (decision.mode() == DockerSandbox.Mode.REMOTE) {
      assertThat(decision.bindIp()).isNotEqualTo(LoopbackPorts.LOOPBACK);
      assertThat(SandboxContainers.publishedHostPorts(info))
          .as("REMOTE 의 HostPort")
          .isNotEmpty()
          .allSatisfy(
              port ->
                  assertThat(Integer.parseInt(port))
                      .isBetween(DockerSandbox.PORT_MIN, DockerSandbox.PORT_MAX));
    }
    assertThat(info.getName())
        .matches("^/sbx-queryhub-it-(mariadb|postgresql|oracle)-[0-9a-f]{8}$");
    assertThat(info.getConfig().getLabels())
        .containsEntry(DockerSandbox.SANDBOX_LABEL, DockerSandbox.SANDBOX_VALUE)
        .containsEntry(DockerSandbox.PROJECT_LABEL, DockerSandbox.PROJECT_VALUE)
        .containsKey(DockerSandbox.OWNER_LABEL)
        .containsEntry(
            DockerClientFactory.TESTCONTAINERS_SESSION_ID_LABEL, DockerClientFactory.SESSION_ID);
    assertThat(info.getHostConfig().getMemory()).isEqualTo(DockerSandbox.MEMORY_BYTES);
    assertThat(info.getHostConfig().getNanoCPUs()).isEqualTo(DockerSandbox.NANO_CPUS);
  }

  /**
   * P1-08a A-AC5, A-AC6, P1-12f F7: 이 시험 세션의 모든 컨테이너({@link
   * SandboxContainers#sessionContainers()})가 묶는 주소(로컬 데몬 127.0.0.1, 원격 데몬 그 LAN 주소)에만 포트를 열고, 모두
   * 샌드박스 이름과 라벨이 있으며 (Testcontainers 의 도우미 컨테이너가 생겨도 잡는다), Ryuk 컨테이너는 없다. Ryuk 는 포트를 0.0.0.0 과 :: 에
   * 열기 때문에 integrationTest 태스크가 TESTCONTAINERS_RYUK_DISABLED=true 로 끈다 (runtime/app/build.gradle).
   */
  @Test
  void everyContainerOfTheSessionIsASandboxOnTheBindAddressAndRyukIsOff() {
    DockerSandbox.Decision decision = SandboxContainers.decision();
    List<InspectContainerResponse> session = SandboxContainers.sessionContainers();
    Map<String, List<String>> published = SandboxContainers.hostIpsByName(session);
    System.out.printf(
        "[P1-08a] %s session %s containers (name=HostIps): %s%n",
        spi().type(), DockerClientFactory.SESSION_ID, published);

    assertThat(published).as("이 세션의 컨테이너").containsKey(container().getContainerName());
    assertThat(published.keySet())
        .as("Ryuk 컨테이너 (integrationTest 태스크의 TESTCONTAINERS_RYUK_DISABLED=true 가 끈다)")
        .noneMatch(name -> name.contains("testcontainers-ryuk-"));
    assertThat(published.values().stream().flatMap(List::stream).toList())
        .as("이 세션의 모든 컨테이너가 연 HostIp (%s)", decision.mode())
        .isNotEmpty()
        .containsOnly(decision.bindIp());
    assertThat(session)
        .as("이 세션의 모든 컨테이너가 샌드박스다")
        .allSatisfy(
            info -> {
              assertThat(info.getName()).startsWith("/" + DockerSandbox.NAME_PREFIX);
              assertThat(info.getConfig().getLabels())
                  .containsEntry(DockerSandbox.SANDBOX_LABEL, DockerSandbox.SANDBOX_VALUE);
            });
  }

  @Test
  void successReportsProductNameAndVersionWithoutLeakingThePassword() {
    ConnectionTestResult result;
    String logs;
    try (SecretCapture capture = new SecretCapture()) {
      result =
          provider()
              .testConnection(
                  readerSettings(databaseName(), CONNECT_TIMEOUT, 1), password(readerPassword()));
      logs = capture.text();
    }
    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.productName()).containsIgnoringCase(productNameFragment());
    assertThat(result.productVersion()).isNotBlank();
    assertThat(result.toString() + result.message() + logs).doesNotContain(readerPassword());
  }

  @Test
  void wrongPasswordIsAuthenticationFailedAndThePasswordAppearsNowhere() throws Exception {
    String wrong = throwawayPassword();
    ConnectionTestResult result;
    String poolFailure;
    String logs;
    try (SecretCapture capture = new SecretCapture();
        HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      result =
          provider()
              .testConnection(readerSettings(databaseName(), CONNECT_TIMEOUT, 1), password(wrong));

      ConnectionId id = new ConnectionId("wrong-password");
      pools.open(id, readerSettings(databaseName(), SHORT_TIMEOUT, 1), password(wrong));
      try (Connection unexpected = pools.getConnection(id)) {
        fail("틀린 비밀번호로 풀 연결이 생겼다: " + unexpected);
        return;
      } catch (SQLException expected) {
        poolFailure = SecretCapture.describe(expected);
      }
      logs = capture.text();
      assertThat(capture.eventCount()).as("붙잡은 로그가 있어야 검사가 뜻이 있다").isPositive();
    }

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(result.message())
        .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED.message(null));
    for (String secret : List.of(wrong, readerPassword())) {
      assertThat(result.toString()).doesNotContain(secret);
      assertThat(result.message()).doesNotContain(secret);
      assertThat(poolFailure).doesNotContain(secret);
      assertThat(logs).doesNotContain(secret);
    }
  }

  @Test
  void unknownDatabaseIsDatabaseNotFound() {
    ConnectionTestResult result =
        provider()
            .testConnection(
                readerSettings("qh_no_such_db", CONNECT_TIMEOUT, 1), password(readerPassword()));

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
  }

  @Test
  void closedLocalPortIsUnreachable() throws IOException {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }
    ConnectionTestResult result =
        provider()
            .testConnection(localSettings(closedPort, CONNECT_TIMEOUT), password(readerPassword()));

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
  }

  @Test
  void silentServerTimesOutWithinTheDeadlineAndLeavesNoTestThread() throws Exception {
    try (SilentServer silent = new SilentServer()) {
      long start = System.nanoTime();
      ConnectionTestResult result =
          provider()
              .testConnection(
                  localSettings(silent.port(), SHORT_TIMEOUT), password(readerPassword()));
      Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

      assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.TIMEOUT);
      assertThat(elapsed).isLessThan(SHORT_TIMEOUT.plus(TIMEOUT_ALLOWANCE));
      assertThat(silent.acceptedCount()).as("드라이버가 실제로 접속했다").isPositive();
      // 드라이버가 포기하고 소켓을 닫는다 (자기 읽기 제한 시간 안에).
      assertThat(
              silent.awaitPeerClose(
                  SHORT_TIMEOUT.plus(TIMEOUT_ALLOWANCE).toMillis(), TimeUnit.MILLISECONDS))
          .as("드라이버가 응답 없는 연결을 닫았다")
          .isTrue();
      assertThat(awaitNoThread("queryhub-conn-test-", Duration.ofSeconds(3)))
          .as("남은 접속 테스트 스레드")
          .isEmpty();
      System.out.printf(
          "[P1-07] %s silent server: TIMEOUT after %d ms%n", spi().type(), elapsed.toMillis());
    }
  }

  /**
   * 풀 연결은 SELECT 를 하고, {@link #poolRefusesWrites()} 이면 읽기 전용 세션이 INSERT 를 거부한다. 거부하지 않는 서버(Oracle,
   * Q3 A)에서는 그 관찰(INSERT 가 들어간다)을 고정한다.
   */
  @Test
  void poolServesSelectAndRefusesWrites() throws SQLException {
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      ConnectionId id = new ConnectionId("read-only");
      pools.open(
          id, readerSettings(databaseName(), CONNECT_TIMEOUT, 2), password(readerPassword()));
      try (Connection connection = pools.getConnection(id);
          Statement statement = connection.createStatement()) {
        assertThat(connection.isReadOnly()).isTrue();
        try (ResultSet rows = statement.executeQuery("SELECT 1")) {
          assertThat(rows.next()).isTrue();
          assertThat(rows.getInt(1)).isEqualTo(1);
        }
        if (poolRefusesWrites()) {
          assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (1)"))
              .as("읽기 전용 풀 연결의 INSERT")
              .isInstanceOf(SQLException.class)
              .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("25006"));
        } else {
          assertThat(statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (1)"))
              .as("읽기 전용 표시만 있는 풀 연결의 INSERT (서버는 거부하지 않는다)")
              .isEqualTo(1);
        }
      }
    }
    int afterPool = poolRefusesWrites() ? 0 : 1;
    assertThat(rowCount()).as("풀 연결의 INSERT 뒤 표").isEqualTo(afterPool);

    // 거부는 권한이 아니라 읽기 전용 세션 때문이다: 같은 사용자가 풀 밖의 일반 연결로는 쓸 수 있다.
    try (Connection plain = readerPlainConnection();
        Statement statement = plain.createStatement()) {
      assertThat(statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (2)")).isEqualTo(1);
    }
    assertThat(rowCount()).isEqualTo(afterPool + 1);
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      statement.executeUpdate("DELETE FROM " + TABLE);
    }
  }

  /**
   * P1-12a AC7 (BACKLOG P107-5, 사람의 결정 Q7 「30초·상한 300초 (권장)」): 접속 제한 시간 2 초로 연 풀의 연결은 서버가 4 초 잠자는
   * 문장({@link #serverSleepSql})을 예외 없이 끝낸다. 풀의 연결도 접속 테스트 고정 속성(드라이버 읽기 제한 = 접속 제한 시간)으로 로그인하지만, 풀
   * 용도의 {@code DriverConnectDataSource} 가 로그인 바로 뒤에 {@code Connection.setNetworkTimeout} 으로 읽기 제한을
   * 330 초로 올리기 때문이다. 연결은 그 뒤에도 쓸 수 있다.
   *
   * <p>대조: 같은 설정의 같은 접속 테스트 고정 속성({@link JdbcProviderSpi#fixedProperties}, 읽기 제한 = 접속 제한 시간)으로
   * 드라이버에 직접 연 연결({@code setNetworkTimeout} 없음)에서는 같은 문장이 잠이 끝나기 전에 접속 제한 시간 무렵 SQLException 으로 끊긴다
   * (시험이 실제로 읽기 제한을 가른다). 끝에 읽기 사용자의 서버 세션이 남지 않는다.
   */
  @Test
  void aPoolConnectionCompletesAServerSleepLongerThanTheConnectTimeout() throws Exception {
    ConnectionSettings settings = readerSettings(databaseName(), SHORT_TIMEOUT, 1);
    String sleep = serverSleepSql(SERVER_SLEEP.toSeconds());
    Duration pooled;
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      ConnectionId id = new ConnectionId("outlives-connect-timeout");
      pools.open(id, settings, password(readerPassword()));
      try (Connection connection = pools.getConnection(id);
          Statement statement = connection.createStatement()) {
        long start = System.nanoTime();
        statement.execute(sleep);
        pooled = Duration.ofNanos(System.nanoTime() - start);
        assertThat(connection.isValid((int) SHORT_TIMEOUT.toSeconds())).as("잠을 끝낸 풀 연결").isTrue();
      }
    }
    assertThat(pooled).as("풀 연결의 잠 (실제로 잤다)").isGreaterThanOrEqualTo(SERVER_SLEEP);

    Properties properties = new Properties();
    spi().fixedProperties(settings).forEach(properties::setProperty);
    properties.setProperty("user", READER);
    properties.setProperty("password", readerPassword());
    Connection direct = spi().driver().connect(spi().jdbcUrl(settings), properties);
    Duration controlled;
    SQLException cut = null;
    try {
      // Statement 는 연결과 함께 닫는다 (읽기 제한으로 끊긴 연결에서는 Statement.close 도 실패할 수 있다).
      Statement statement = direct.createStatement();
      long start = System.nanoTime();
      try {
        statement.execute(sleep);
      } catch (SQLException expected) {
        cut = expected;
      }
      controlled = Duration.ofNanos(System.nanoTime() - start);
    } finally {
      closeQuietly(direct);
    }
    System.out.printf(
        "[P1-12a] %s %s: pool connection (connectTimeout %d s) slept %d ms; connection-test"
            + " properties: %s after %d ms%n",
        spi().type(),
        sleep,
        SHORT_TIMEOUT.toSeconds(),
        pooled.toMillis(),
        cut == null
            ? "no exception"
            : cut.getClass().getSimpleName()
                + "(sqlState="
                + cut.getSQLState()
                + ", errorCode="
                + cut.getErrorCode()
                + ", kind="
                + spi().classify(cut)
                + ")",
        controlled.toMillis());
    assertThat((Throwable) cut).as("대조: 접속 테스트 속성(읽기 제한 = 접속 제한 시간)의 같은 잠").isNotNull();
    assertThat(controlled).as("대조가 끊긴 시간").isLessThan(SERVER_SLEEP);
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("시험 뒤 읽기 사용자의 세션").isZero();
  }

  private static void closeQuietly(Connection connection) {
    try {
      connection.close();
    } catch (SQLException ignored) {
      // 읽기 제한으로 끊긴 연결은 닫기도 실패할 수 있다.
    }
  }

  @Test
  void closingAPoolEndsItsServerSessions() throws Exception {
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      ConnectionId id = new ConnectionId("close-check");
      pools.open(
          id, readerSettings(databaseName(), CONNECT_TIMEOUT, 2), password(readerPassword()));
      try (Connection first = pools.getConnection(id);
          Connection second = pools.getConnection(id)) {
        for (Connection connection : List.of(first, second)) {
          try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1");
          }
        }
      }
      assertThat(awaitSessions(2, Duration.ofSeconds(10))).as("풀의 세션").isEqualTo(2);

      pools.close(id);

      assertThat(pools.isOpen(id)).isFalse();
      assertThat(awaitSessions(0, Duration.ofSeconds(10))).as("close(id) 뒤 세션").isZero();
    }
  }

  /**
   * P1-08b AC16: 실제 런타임(임시 SQLite 저장소, 실제 AES-GCM 암호기, 실제 Provider)의 카탈로그를 이 서버로 끝까지 돌린다. 순서: 만들기,
   * testStored 성공, 비밀번호 없이 같은 강도의 명시적 기본 TLS 모드로 고치기(다시 암호화), testStored 성공, 한 단계 강한 모드로 고치기(다시
   * 암호화), 비밀번호 없이 약한 모드(기본값)로 고치기는 PASSWORD_REQUIRED, 틀린 새 비밀번호로 고친 뒤 testStored 는
   * AUTHENTICATION_FAILED, 지우기, 읽기는 NOT_FOUND. 비밀번호는 로그(가장 낮은 수준까지), 결과, 예외, 저장소 파일 어디에도 없다.
   */
  @Test
  void catalogStoresTestsUpdatesAndDeletesAConnectionAgainstTheRealServer(@TempDir Path storeDir)
      throws Exception {
    TlsModeOrder order = provider().tlsModeOrder().orElseThrow();
    String option = order.optionName();
    String standard = order.defaultValue();
    String stronger = order.values().get(order.values().indexOf(standard) + 1);
    String wrong = throwawayPassword();
    Path dataDir = storeDir.resolve("data");
    List<String> seen = new ArrayList<>();
    String logs;
    try (ConfigurableApplicationContext runtime = IntegrationRuntime.start(dataDir)) {
      ConnectionCatalog catalog = runtime.getBean(ConnectionCatalog.class);
      JdbcClient store = runtime.getBean(JdbcClient.class);
      try (SecretCapture capture = new SecretCapture()) {
        StoredConnection created =
            catalog.create(catalogInput(Map.of()), password(readerPassword()));
        ConnectionId id = created.id();
        assertThat(created.version()).isEqualTo(1);
        String first = encryptedPassword(store, id);
        seen.add(created.toString());

        ConnectionTestResult success = catalog.testStored(id);
        seen.add(success.toString());
        assertThat(success.succeeded()).as("만든 뒤 %s", success).isTrue();

        StoredConnection explicit =
            catalog.update(id, 1, catalogInput(Map.of(option, standard)), null);
        assertThat(explicit.version()).isEqualTo(2);
        String reencrypted = encryptedPassword(store, id);
        assertThat(reencrypted)
            .as("같은 강도의 명시적 기본값(%s=%s)은 새 문맥으로 다시 암호화한다", option, standard)
            .isNotEqualTo(first)
            .startsWith("qh1.");
        ConnectionTestResult successAgain = catalog.testStored(id);
        seen.add(successAgain.toString());
        assertThat(successAgain.succeeded()).as("다시 암호화한 뒤 %s", successAgain).isTrue();

        assertThat(catalog.update(id, 2, catalogInput(Map.of(option, stronger)), null).version())
            .as("한 단계 강한 %s=%s 는 다시 암호화한다", option, stronger)
            .isEqualTo(3);
        String strongerValue = encryptedPassword(store, id);
        assertThat(strongerValue).isNotEqualTo(reencrypted);
        assertThatThrownBy(
                () -> catalog.update(id, 3, catalogInput(Map.of(option, standard)), null))
            .as("비밀번호 없이 약한 %s=%s", option, standard)
            .isInstanceOfSatisfying(
                ConnectionCatalogException.class,
                failure -> {
                  seen.add(SecretCapture.describe(failure));
                  assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_REQUIRED);
                })
            .hasMessage(Kind.PASSWORD_REQUIRED.message());
        assertThat(encryptedPassword(store, id)).as("거부된 고치기는 쓰지 않는다").isEqualTo(strongerValue);

        assertThat(
                catalog
                    .update(id, 3, catalogInput(Map.of(option, standard)), password(wrong))
                    .version())
            .isEqualTo(4);
        ConnectionTestResult rejected = catalog.testStored(id);
        seen.add(rejected.toString());
        seen.add(rejected.message());
        assertThat(rejected.failureKind())
            .as("틀린 새 비밀번호 %s", rejected)
            .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);

        catalog.delete(id);
        for (Runnable gone :
            List.<Runnable>of(() -> catalog.get(id), () -> catalog.testStored(id))) {
          assertThatThrownBy(gone::run)
              .isInstanceOfSatisfying(
                  ConnectionCatalogException.class,
                  failure -> {
                    seen.add(SecretCapture.describe(failure));
                    assertThat(failure.kind()).isEqualTo(Kind.NOT_FOUND);
                  });
        }
        assertThat(catalog.list()).isEmpty();
        logs = capture.text();
        assertThat(capture.eventCount()).as("붙잡은 로그가 있어야 검사가 뜻이 있다").isPositive();
      }
    }

    List<String> storeFiles = new ArrayList<>();
    for (String file : List.of("queryhub.db", "queryhub.db-wal", "queryhub.db-shm")) {
      Path path = dataDir.resolve(file);
      if (Files.exists(path)) {
        storeFiles.add(new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1));
      }
    }
    assertThat(storeFiles).isNotEmpty();
    for (String secret : List.of(readerPassword(), wrong)) {
      assertThat(logs).as("로그").doesNotContain(secret);
      assertThat(seen).as("결과와 예외").noneMatch(text -> text.contains(secret));
      String latin1 =
          new String(secret.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
      assertThat(storeFiles).as("저장소 파일").noneMatch(bytes -> bytes.contains(latin1));
    }
  }

  /**
   * P1-09 AC14: 실제 런타임(임시 SQLite 저장소, 실제 AES-GCM 암호기, 실제 Provider)의 관리자 API 를 실제 HTTP(루프백의 실제 포트,
   * 관리자 토큰)로 이 서버에 끝까지 돌린다. 순서: POST 201, POST {id}/test 성공(succeeded true), 비밀번호 없이 같은 강도의 명시적 기본
   * TLS 모드로 PUT 200, 비밀번호 없이 한 단계 강한 모드로 PUT 200, 비밀번호 없이 약한 모드(기본값)로 PUT 400 PASSWORD_REQUIRED,
   * DELETE 204, GET 404. 비밀번호는 로그(가장 낮은 수준까지)와 응답(본문, 헤더) 어디에도 없다.
   *
   * <p>접속 시험의 성공은 Q4 의 인증 제한(PostgreSQL requireAuth, MariaDB restrictedAuth)이 이 서버의 보통 인증을 막지 않는다는
   * 것을 보인다. 그 인증 방식도 고정한다: PostgreSQL 은 이 Provider 의 연결로 본 {@code SYSTEM_USER} 가 scram-sha-256,
   * MariaDB 는 읽기 사용자의 플러그인이 mysql_native_password 다.
   */
  @Test
  void connectionLifecycleOverRealHttpAgainstTheRealServer(@TempDir Path storeDir)
      throws Exception {
    TlsModeOrder order = provider().tlsModeOrder().orElseThrow();
    String option = order.optionName();
    String standard = order.defaultValue();
    String stronger = order.values().get(order.values().indexOf(standard) + 1);
    String connections = "/admin/api/v1/connections";
    String name = "http-e2e-" + spi().type() + "-" + UUID.randomUUID();
    List<HttpResponse<String>> responses = new ArrayList<>();
    String logs;
    ConfigurableApplicationContext runtime = IntegrationRuntime.start(storeDir.resolve("data"));
    Map<ch.qos.logback.classic.Logger, Level> rawRequestLoggers = new LinkedHashMap<>();
    for (String loggerName : RAW_REQUEST_LOGGERS) {
      ch.qos.logback.classic.Logger logger =
          (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(loggerName);
      rawRequestLoggers.put(logger, logger.getLevel());
      logger.setLevel(Level.INFO);
    }
    try (SecretCapture capture = new SecretCapture()) {
      int port = ((WebServerApplicationContext) runtime).getWebServer().getPort();

      Map<String, Object> create = httpBody(name, Map.of());
      create.put("password", readerPassword());
      HttpResponse<String> created =
          IntegrationHttp.adminPost(port, connections, IntegrationHttp.toJson(create));
      responses.add(created);
      assertThat(created.statusCode()).as("POST, body=%s", created.body()).isEqualTo(201);
      JsonNode data = IntegrationHttp.json(created).path("data");
      String id = data.path("id").stringValue();
      String path = connections + "/" + id;
      assertThat(created.headers().firstValue("Location")).hasValue(path);
      assertThat(data.path("version").longValue()).isEqualTo(1);
      assertThat(data.path("type").stringValue()).isEqualTo(spi().type().name());

      HttpResponse<String> tested = IntegrationHttp.adminPost(port, path + "/test", "");
      responses.add(tested);
      assertThat(tested.statusCode()).as("POST test, body=%s", tested.body()).isEqualTo(200);
      JsonNode result = IntegrationHttp.json(tested).path("data");
      assertThat(result.path("succeeded").booleanValue()).as("body=%s", tested.body()).isTrue();
      assertThat(result.path("productName").stringValue()).contains(productNameFragment());
      // P1-12c F19, AC16: 읽기 사용자는 쓰기 권한이 있으므로 data.warnings 는 WRITE_PRIVILEGE 항목 하나다.
      JsonNode warnings = result.path("warnings");
      assertThat(warnings.isArray()).as("body=%s", tested.body()).isTrue();
      assertThat(warnings).hasSize(1);
      assertThat(warnings.get(0).path("code").stringValue()).isEqualTo("WRITE_PRIVILEGE");
      assertThat(warnings.get(0).path("message").stringValue())
          .isEqualTo(ConnectionTestWarning.WRITE_PRIVILEGE.message());

      HttpResponse<String> explicit =
          IntegrationHttp.adminPut(port, path, versioned(name, Map.of(option, standard), 1));
      responses.add(explicit);
      assertThat(explicit.statusCode())
          .as("같은 강도의 명시적 %s=%s, body=%s", option, standard, explicit.body())
          .isEqualTo(200);
      JsonNode afterExplicit = IntegrationHttp.json(explicit).path("data");
      assertThat(afterExplicit.path("version").longValue()).isEqualTo(2);
      assertThat(afterExplicit.path("options").path(option).stringValue()).isEqualTo(standard);

      HttpResponse<String> strongerPut =
          IntegrationHttp.adminPut(port, path, versioned(name, Map.of(option, stronger), 2));
      responses.add(strongerPut);
      assertThat(strongerPut.statusCode())
          .as("한 단계 강한 %s=%s, body=%s", option, stronger, strongerPut.body())
          .isEqualTo(200);
      assertThat(IntegrationHttp.json(strongerPut).path("data").path("version").longValue())
          .isEqualTo(3);

      HttpResponse<String> weaker =
          IntegrationHttp.adminPut(port, path, versioned(name, Map.of(), 3));
      responses.add(weaker);
      assertThat(weaker.statusCode())
          .as("비밀번호 없이 약한 기본값 %s=%s, body=%s", option, standard, weaker.body())
          .isEqualTo(400);
      assertThat(IntegrationHttp.json(weaker).path("error").path("code").stringValue())
          .isEqualTo("PASSWORD_REQUIRED");

      HttpResponse<String> deleted = IntegrationHttp.adminDelete(port, path);
      responses.add(deleted);
      assertThat(deleted.statusCode()).as("DELETE, body=%s", deleted.body()).isEqualTo(204);
      assertThat(deleted.body()).isEmpty();

      HttpResponse<String> gone = IntegrationHttp.adminGet(port, path);
      responses.add(gone);
      assertThat(gone.statusCode()).as("GET, body=%s", gone.body()).isEqualTo(404);
      assertThat(IntegrationHttp.json(gone).path("error").path("code").stringValue())
          .isEqualTo("NOT_FOUND");

      // 붙잡은 로그를 읽기 전에 런타임을 닫아 Tomcat 스레드가 더 쓰지 않게 한다 (finally 의 close 는 아무것도 하지 않는다).
      runtime.close();
      logs = capture.text();
      assertThat(capture.eventCount()).as("붙잡은 로그가 있어야 검사가 뜻이 있다").isPositive();
    } finally {
      rawRequestLoggers.forEach(ch.qos.logback.classic.Logger::setLevel);
      runtime.close();
    }

    assertThat(responses).hasSize(7);
    assertThat(logs).as("서버 쪽 로그를 붙잡았다").contains("com.queryhub").contains("org.springframework");
    for (HttpResponse<String> response : responses) {
      assertThat(response.body()).as("응답 본문").doesNotContain(readerPassword());
      assertThat(response.headers().map().toString()).as("응답 헤더").doesNotContain(readerPassword());
    }
    assertThat(logs).as("로그").doesNotContain(readerPassword());
    assertThat(readerAuthenticationMethod())
        .as("Q4 의 제한 아래에서 읽기 사용자의 인증 방식")
        .isEqualTo(expectedReaderAuthenticationMethod());
  }

  /** 이 서버에서 기대하는 읽기 사용자의 인증 방식 ({@link #readerAuthenticationMethod()} 의 값). */
  String expectedReaderAuthenticationMethod() {
    return spi().type() == DatabaseType.POSTGRESQL
        ? "scram-sha-256:" + READER
        : "mysql_native_password";
  }

  /**
   * AC14 시험이 붙잡는 동안 INFO 로 두는 로거: 원시 요청 바이트를 그대로 적는 곳이라 단언 집합 밖이다. {@code jdk.internal.httpclient}
   * 는 시험 쪽 HTTP 클라이언트(JDK HttpClient)가 자기가 보내는 요청 본문을 적는 디버그 로그다 (서버 로그가 아니다). {@code
   * org.apache.coyote}, {@code org.apache.tomcat} 은 Tomcat 의 소켓 계층으로, 낮은 수준에서 읽은 원시 요청 버퍼를 남긴다 (AC4
   * 를 고친 내용과 같다: ConnectionPasswordLeakTest 의 RAW_SOCKET_LOGGERS 와 그 잔여 위험 기록). 나머지
   * 로거(com.queryhub, Spring, Catalina, HikariCP, 드라이버)는 SecretCapture 가 낮춘 가장 낮은 수준 그대로다.
   */
  private static final List<String> RAW_REQUEST_LOGGERS =
      List.of("jdk.internal.httpclient", "org.apache.coyote", "org.apache.tomcat");

  /** AC14 의 요청 본문 (비밀번호와 버전 없이). */
  private Map<String, Object> httpBody(String name, Map<String, String> options) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", name);
    body.put("type", spi().type().name());
    body.put("host", SandboxContainers.connectHost());
    body.put("port", mappedPort());
    body.put("databaseName", databaseName());
    body.put("username", READER);
    body.put("connectTimeoutSeconds", CONNECT_TIMEOUT.toSeconds());
    body.put("maxPoolSize", 1);
    body.put("options", options);
    body.put("enabled", true);
    return body;
  }

  /** 비밀번호 없는 PUT 본문. */
  private String versioned(String name, Map<String, String> options, long version) {
    Map<String, Object> body = httpBody(name, options);
    body.put("version", version);
    return IntegrationHttp.toJson(body);
  }

  /**
   * 읽기 사용자의 인증 방식. PostgreSQL 은 이 Provider 의 고정 속성(requireAuth 포함)으로 연 풀의 연결에서 {@code SYSTEM_USER}
   * (PostgreSQL 16: "방식:사용자"), MariaDB 는 관리자 연결로 읽은 그 사용자의 플러그인.
   */
  String readerAuthenticationMethod() throws SQLException {
    if (spi().type() == DatabaseType.POSTGRESQL) {
      try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
        ConnectionId id = new ConnectionId("auth-method");
        pools.open(
            id, readerSettings(databaseName(), CONNECT_TIMEOUT, 1), password(readerPassword()));
        try (Connection connection = pools.getConnection(id);
            Statement statement = connection.createStatement();
            ResultSet rows = statement.executeQuery("SELECT SYSTEM_USER")) {
          assertThat(rows.next()).isTrue();
          return rows.getString(1);
        }
      }
    }
    try (Connection admin = adminConnection();
        PreparedStatement statement =
            admin.prepareStatement("SELECT plugin FROM mysql.user WHERE User = ?")) {
      statement.setString(1, READER);
      try (ResultSet rows = statement.executeQuery()) {
        assertThat(rows.next()).isTrue();
        return rows.getString(1);
      }
    }
  }

  ConnectionInput catalogInput(Map<String, String> options) {
    return catalogInput(READER, options);
  }

  /** P1-12c cycle 2: 그 계정의 저장소 입력 (권한 시험 계정의 조회 경로, {@link QueryRuntime}). */
  ConnectionInput catalogInput(String username, Map<String, String> options) {
    return catalogInput("e2e-" + spi().type(), username, options);
  }

  /** P2-05: 이름까지 주는 저장소 입력. 한 저장소에 접속 정보를 여럿 둘 때 쓴다 (이름은 유일해야 한다). */
  ConnectionInput catalogInput(String name, String username, Map<String, String> options) {
    return new ConnectionInput(
        name,
        spi().type(),
        SandboxContainers.connectHost(),
        mappedPort(),
        databaseName(),
        username,
        CONNECT_TIMEOUT,
        1,
        options,
        true);
  }

  private static String encryptedPassword(JdbcClient store, ConnectionId id) {
    return store
        .sql("SELECT encrypted_password FROM database_connection WHERE connection_id = :id")
        .param("id", id.value())
        .query(String.class)
        .single();
  }

  /** 읽기 사용자의 일반 연결 (풀 아님, 읽기 전용 아님). 컨테이너의 드라이버로 직접 연다. */
  Connection readerPlainConnection() throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", READER);
    properties.setProperty("password", readerPassword());
    return container()
        .getJdbcDriverInstance()
        .connect(spi().jdbcUrl(readerSettings(databaseName(), CONNECT_TIMEOUT, 1)), properties);
  }

  int rowCount() throws SQLException {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + TABLE)) {
      rows.next();
      return rows.getInt(1);
    }
  }

  int sessions() throws SQLException {
    return sessions(READER);
  }

  /** 관리자가 본 그 사용자의 서버 세션 수. */
  int sessions(String username) throws SQLException {
    try (Connection admin = adminConnection();
        PreparedStatement statement = admin.prepareStatement(sessionCountSql())) {
      statement.setString(1, username);
      try (ResultSet rows = statement.executeQuery()) {
        rows.next();
        return rows.getInt(1);
      }
    }
  }

  int awaitSessions(int expected, Duration limit) throws Exception {
    return awaitSessions(READER, expected, limit);
  }

  int awaitSessions(String username, int expected, Duration limit) throws Exception {
    long deadline = System.nanoTime() + limit.toNanos();
    int current = sessions(username);
    while (current != expected && System.nanoTime() < deadline) {
      Thread.sleep(100);
      current = sessions(username);
    }
    return current;
  }

  // ---- P1-12c 쓰기 권한 경고 (AC16, F15-F20) ----

  /** P1-12c AC16: SELECT 만 가진 계정 ({@link #privilegeAccountsSetupSql}). */
  static final String SELECT_ONLY = "qh_select_only";

  /** P1-12c: 쓰기 권한(시험 표의 INSERT)을 역할 {@value #WRITER_ROLE} 로만 받은 계정. */
  static final String ROLE_WRITER = "qh_role_writer";

  /** P1-12c: {@value #ROLE_WRITER} 에게 준 역할. 시험 표 {@value #TABLE} 의 INSERT 만 가진다. */
  static final String WRITER_ROLE = "qh_writer_role";

  /** {@value #SELECT_ONLY} 와 {@value #ROLE_WRITER} 의 비밀번호 (실행마다 새 버리는 값). */
  static final String PRIVILEGE_ACCOUNT_PASSWORD = throwawayPassword();

  /**
   * P1-12c AC16: 관리자로 한 번 실행해 {@value #SELECT_ONLY} (로그인과 읽기 권한만, DB 마다 넓은 읽기 권한 하나를 더해 그것이 경고를 만들지
   * 않음을 본다)와 {@value #ROLE_WRITER} (로그인, 시험 표의 SELECT, 역할 {@value #WRITER_ROLE} 을 기본으로 켠다)를 만드는
   * SQL.
   */
  abstract List<String> privilegeAccountsSetupSql(String password);

  /** P1-12c: 역할로만 쓰기 권한을 받은 계정의 경고 (DB 마다 관찰해 고정한 값). */
  abstract List<ConnectionTestWarning> expectedRoleWriterWarnings();

  private static final Set<Class<?>> PRIVILEGE_ACCOUNTS_CREATED = ConcurrentHashMap.newKeySet();

  void createPrivilegeAccountsOnce() throws SQLException {
    if (PRIVILEGE_ACCOUNTS_CREATED.contains(getClass())) {
      return;
    }
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      for (String sql : privilegeAccountsSetupSql(PRIVILEGE_ACCOUNT_PASSWORD)) {
        statement.execute(sql);
      }
    }
    PRIVILEGE_ACCOUNTS_CREATED.add(getClass());
  }

  ConnectionSettings accountSettings(String username) {
    return new ConnectionSettings(
        spi().type(),
        SandboxContainers.connectHost(),
        mappedPort(),
        databaseName(),
        username,
        CONNECT_TIMEOUT,
        1,
        Map.of());
  }

  /**
   * 그 계정으로 Provider 의 쓰기 권한 확인 쿼리를 직접 돌린 값 (관찰을 출력하려고). 연결은 Provider 의 드라이버, URL, 고정 속성으로 연다 (접속
   * 테스트와 같다).
   */
  long writePrivilegeCount(String username, String password) throws SQLException {
    ConnectionSettings settings = accountSettings(username);
    Properties properties = new Properties();
    properties.putAll(spi().fixedProperties(settings));
    properties.setProperty("user", username);
    properties.setProperty("password", password);
    try (Connection connection = spi().driver().connect(spi().jdbcUrl(settings), properties);
        Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(spi().writePrivilegeQuery())) {
      assertThat(rows.next()).as("쓰기 권한 확인 쿼리의 행").isTrue();
      long count = rows.getLong(1);
      assertThat(rows.wasNull()).as("쓰기 권한 확인 쿼리의 값이 NULL").isFalse();
      assertThat(rows.next()).as("행은 하나").isFalse();
      return count;
    }
  }

  ConnectionTestResult testAs(String username, String password) {
    return provider().testConnection(accountSettings(username), password(password));
  }

  /**
   * P1-12c AC16: 시험 표에 INSERT, UPDATE, DELETE 와 표를 만들 권한이 있는 읽기 사용자({@value #READER})의 접속 테스트는 성공 +
   * WRITE_PRIVILEGE 다. 세 계정의 센 값을 출력한다 (관찰, ADR-033 의 표).
   */
  @Test
  void theWriteCapableReaderGetsTheWritePrivilegeWarning() throws SQLException {
    createPrivilegeAccountsOnce();
    long reader = writePrivilegeCount(READER, readerPassword());
    long selectOnly = writePrivilegeCount(SELECT_ONLY, PRIVILEGE_ACCOUNT_PASSWORD);
    long roleWriter = writePrivilegeCount(ROLE_WRITER, PRIVILEGE_ACCOUNT_PASSWORD);
    System.out.printf(
        "[P1-12c] %s write-privilege count: %s=%d, %s=%d, %s=%d%n",
        spi().type(), READER, reader, SELECT_ONLY, selectOnly, ROLE_WRITER, roleWriter);

    ConnectionTestResult result;
    String logs;
    try (SecretCapture capture = new SecretCapture()) {
      result = testAs(READER, readerPassword());
      logs = capture.text();
    }

    assertThat(reader).isPositive();
    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.productName()).containsIgnoringCase(productNameFragment());
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
    assertThat(logs)
        .contains("outcome=SUCCESS, kind=null, warnings=[WRITE_PRIVILEGE]")
        .doesNotContain(readerPassword());
  }

  /** P1-12c AC16: SELECT 만 가진 계정({@value #SELECT_ONLY}, 관리자가 만든다)의 접속 테스트는 경고 없는 성공이다. */
  @Test
  void aSelectOnlyAccountGetsASuccessWithoutWarnings() throws SQLException {
    createPrivilegeAccountsOnce();

    ConnectionTestResult result = testAs(SELECT_ONLY, PRIVILEGE_ACCOUNT_PASSWORD);

    assertThat(writePrivilegeCount(SELECT_ONLY, PRIVILEGE_ACCOUNT_PASSWORD)).isZero();
    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.warnings()).isEmpty();
  }

  /** P1-12c: 쓰기 권한을 역할로만 받은 계정({@value #ROLE_WRITER})의 결과는 DB 마다 관찰한 값이다. */
  @Test
  void anAccountWithWritePrivilegeOnlyThroughARoleHasThePinnedOutcome() {
    createPrivilegeAccountsOnceUnchecked();

    ConnectionTestResult result = testAs(ROLE_WRITER, PRIVILEGE_ACCOUNT_PASSWORD);

    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.warnings()).isEqualTo(expectedRoleWriterWarnings());
  }

  private void createPrivilegeAccountsOnceUnchecked() {
    try {
      createPrivilegeAccountsOnce();
    } catch (SQLException failure) {
      throw new IllegalStateException("권한 시험 계정을 만들지 못했다", failure);
    }
  }

  // ---- P1-12b 조회 경로 (AC9-AC15): 실제 런타임의 RunReadOnlyQueryUseCase ----

  /** AC9: 형식 표. 관리자가 만들고 읽기 사용자에게 SELECT 만 준다. 첫 행(id 1)은 값, 둘째 행(id 2)은 모두 NULL 이다. */
  static final String TYPES_TABLE = "qh_types";

  /** AC14: 읽기 사용자가 조회 경로로 만들어 보는 표. */
  static final String DDL_TABLE = "qh_ddl_probe";

  /** AC12: 조회 제한 시간 1 초. */
  static final Duration QUERY_TIMEOUT = Duration.ofSeconds(1);

  /**
   * AC9: 형식 표의 열 하나와 관찰한 결과.
   *
   * @param column 열 이름 (소문자)
   * @param ddl 열의 DB 형식
   * @param literal 첫 행에 넣는 값의 SQL 글
   * @param jdbcType 드라이버가 알린 JDBC 형식 번호 (관찰)
   * @param typeName 드라이버가 알린 형식 이름 (관찰)
   * @param kind 조회 경로의 값 종류
   * @param value 첫 행에서 읽은 값 (UNSUPPORTED 는 자리표시)
   */
  record TypeCase(
      String column,
      String ddl,
      String literal,
      int jdbcType,
      String typeName,
      ValueKind kind,
      QueryValue value) {

    /** 둘째 행(모두 NULL)에서 읽은 값: UNSUPPORTED 는 자리표시, 나머지는 NULL. */
    QueryValue nullValue() {
      return kind == ValueKind.UNSUPPORTED ? new QueryValue.Unsupported(typeName) : QueryValue.NULL;
    }
  }

  /** 조회 경로의 실패 코드 (관찰): SQLState (없으면 null) 와 오류 코드 (없으면 0). */
  record Codes(String sqlState, int vendorCode) {

    static Codes of(QueryFailedException failure) {
      return new Codes(failure.sqlState(), failure.vendorCode());
    }
  }

  /** AC9: 이 서버의 형식 표 (관찰한 형식 번호, 이름, 값 종류, 값). */
  abstract List<TypeCase> typeCases();

  /** AC10: 조회 경로가 거부해야 하는 쓰기 문장. 기본은 INSERT, UPDATE, DELETE 다. */
  List<String> writeStatements() {
    return List.of(
        "INSERT INTO " + TABLE + " VALUES (9)",
        "UPDATE " + TABLE + " SET id = id + 1",
        "DELETE FROM " + TABLE);
  }

  /** AC10, AC11: 읽기 전용 트랜잭션의 쓰기 거부 (관찰). */
  abstract Codes readOnlyViolationCodes();

  /** AC11: 풀 연결의 세션을 읽기·쓰기로 되돌리는 문장. 없는 서버(Oracle: 세션 읽기 전용이 없다)는 빈 값. */
  abstract Optional<String> sessionReadWriteSql();

  /**
   * AC12: 1 초 제한 시간 안에 끝나지 않는 문장. MariaDB 와 PostgreSQL 은 서버가 5 초 잔다. Oracle 은 CPU 를 쓰는 SELECT 다
   * (DBMS_SESSION.SLEEP 은 제한 시간의 취소로 끊기지 않았다, 관찰).
   */
  abstract String queryTimeoutSql();

  /**
   * P2-05: 검사기가 {@link #queryTimeoutSql()} 을 거부하는가. 기본은 거부한다 (MariaDB {@code SLEEP}, PostgreSQL
   * {@code pg_sleep} 은 금지 함수, FORBIDDEN_FUNCTION). 거부하면 실행기 길로, 받으면(Oracle) 유스케이스로 보낸다 ({@link
   * #timedOutQuery}). 값이 틀리면 시험이 실패한다: 실행기 길은 검사기가 받는 SQL 을 받지 않고, 유스케이스의 결과는 SQL_REJECTED 가 된다.
   */
  boolean inspectorRejectsTheQueryTimeoutSql() {
    return true;
  }

  /** AC12: 제한 시간 실패의 코드 (관찰). */
  abstract Codes queryTimeoutCodes();

  /** AC13: 1 부터 rows 까지의 정수를 차례로 돌려주는 조회. */
  abstract String rowSourceSql(int rows);

  /** AC14: 읽기 사용자가 조회 경로로 실행하는 CREATE TABLE. */
  String createTableSql() {
    return "CREATE TABLE " + DDL_TABLE + " (id INT)";
  }

  /** AC14: 관리자가 본 읽기 사용자의 표 {@value #DDL_TABLE} 의 수 (매개변수 없음). */
  abstract String ddlTableCountSql();

  /** AC14: 관리자가 읽기 사용자의 표 {@value #DDL_TABLE} 를 지우는 문장. */
  abstract String dropDdlTableSql();

  /** AC14 단계: 조회 경로의 CREATE TABLE (풀이 준 세션 그대로). */
  static final String DDL_IN_POOL_SESSION = "CREATE TABLE in the pool session";

  /** AC14 단계: 조회 경로로 세션을 읽기·쓰기로 되돌리는 문장 ({@link #sessionReadWriteSql()}). */
  static final String SET_READ_WRITE_THROUGH_QUERY_PATH =
      "session read-write through the query path";

  /** AC14 단계: 그 뒤의 조회 경로 CREATE TABLE. */
  static final String DDL_AFTER_QUERY_PATH_SET = "CREATE TABLE after that";

  /** AC14 단계: 날것의 풀 연결로 세션을 읽기·쓰기로 되돌린 뒤의 조회 경로 CREATE TABLE. */
  static final String DDL_AFTER_RAW_SET = "CREATE TABLE after a raw read-write session";

  /**
   * AC14 (관찰): 한 단계의 결과.
   *
   * @param step 단계 ({@link #DDL_IN_POOL_SESSION} 등)
   * @param outcome 예외의 분류와 코드 ("READ_ONLY_VIOLATION 25006/1792" 꼴)
   * @param tableCreated 관리자가 본 표가 생겼는지 (본 뒤 지운다)
   */
  record DdlOutcome(String step, String outcome, boolean tableCreated) {}

  /** AC14 (관찰): 단계마다의 결과. 세션 읽기 전용이 없는 서버(Oracle)는 첫 단계만, 있는 서버(MariaDB, PostgreSQL)는 네 단계 모두. */
  abstract List<DdlOutcome> expectedCreateTableOutcomes();

  /**
   * AC19 (F13): 세션을 바꾸는, 결과 집합이 없는 문장 (조회 경로에서 NOT_A_QUERY). 되돌리기로 사라지지 않는 바꿈이다: MariaDB {@code
   * USE}, PostgreSQL {@code PREPARE}, Oracle {@code ALTER SESSION SET CURRENT_SCHEMA}.
   */
  abstract String sessionChangeSql();

  /** AC19: 행 하나, 열 둘(물리 연결의 식별 값, 세션 값)을 돌려주는 조회. 둘 다 글로 읽힌다. */
  abstract String sessionProbeSql();

  /** AC19: 새 세션의 세션 값 (바꾸기 전). */
  abstract String sessionValueBefore();

  /** AC19: {@link #sessionChangeSql()} 를 실행한 세션의 세션 값 (대조). */
  abstract String sessionValueChanged();

  /** AC20: 여러 문장의 쓰기가 시험 표에 넣으려는 값. */
  static final int MULTI_STATEMENT_ID = 21;

  /**
   * AC20 (F14, 사람의 결정 B5 「사후 감지+기록 (권장)」): 조회 경로로 보내는 한 호출의 여러 문장. 읽기 전용 트랜잭션을 COMMIT 으로 끝내고 시험 표에
   * {@value #MULTI_STATEMENT_ID} 를 넣으려 한다: PostgreSQL 은 pgjdbc 가 나누어 모두 실행하는 문자열, Oracle 은 PL/SQL
   * 블록, MariaDB 는 드라이버가 여러 문장을 허용하지 않는 문자열이다.
   */
  abstract String multiStatementWriteSql();

  /**
   * AC20 (관찰): 한 호출의 여러 문장의 결과.
   *
   * @param outcome 예외의 분류와 코드 ("MULTIPLE_STATEMENTS null/0" 꼴)
   * @param evicted 그 연결을 풀에서 내보냈는가 (다음 조회의 물리 연결이 다르다)
   * @param committed 관리자가 본 시험 표에 그 쓰기가 남았는가 (되돌릴 수 없는 쓰기, 남는 위험)
   */
  record MultiStatementOutcome(String outcome, boolean evicted, boolean committed) {}

  /** AC20: 이 서버에서 관찰한 결과. */
  abstract MultiStatementOutcome expectedMultiStatementOutcome();

  /** 형식 표를 만드는 관리자 문장: CREATE TABLE (id 열과 case 의 열), 값의 행(id 1), NULL 의 행(id 2). */
  static List<String> typesTableSql(
      String table, String idType, String createSuffix, List<TypeCase> cases) {
    String definitions =
        cases.stream().map(c -> c.column() + " " + c.ddl()).collect(Collectors.joining(", "));
    String columns = cases.stream().map(TypeCase::column).collect(Collectors.joining(", "));
    String literals = cases.stream().map(TypeCase::literal).collect(Collectors.joining(", "));
    return List.of(
        "CREATE TABLE " + table + " (id " + idType + ", " + definitions + ")" + createSuffix,
        "INSERT INTO " + table + " (id, " + columns + ") VALUES (1, " + literals + ")",
        "INSERT INTO " + table + " (id) VALUES (2)");
  }

  /** 조회 경로의 결과를 모으는 소비자 (시험 전용: 실행기는 목록에 모으지 않는다). */
  static final class Collected implements RowConsumer {
    List<ColumnInfo> columns;
    final List<List<QueryValue>> rows = new ArrayList<>();
    QueryResultSummary summary;

    @Override
    public void columns(List<ColumnInfo> value) {
      assertThat(columns).as("열 목록은 한 번만 온다").isNull();
      columns = value;
    }

    @Override
    public Next row(List<QueryValue> values) {
      rows.add(values);
      return Next.CONTINUE;
    }
  }

  /** 실제 런타임과 그 저장소에 만든 이 서버의 접속 정보 (읽기 사용자, 접속 제한 5 초, maxPoolSize 1). 닫으면 런타임과 그 풀이 닫힌다. */
  final class QueryRuntime implements AutoCloseable {
    final Path dataDir;
    final ConfigurableApplicationContext context;
    final RunReadOnlyQueryUseCase queries;
    final ConnectionId id;

    /**
     * 읽기 사용자({@value DatabaseProviderContainerTest#READER})의 접속 정보로 연다 (P1-12e C2A-R5: 아래 생성자에
     * 맡긴다).
     */
    QueryRuntime(Path storeDir) {
      this(storeDir, READER, readerPassword());
    }

    /** P1-12c cycle 2: 읽기 사용자 대신 그 계정(관리자가 만든 권한 시험 계정)의 접속 정보로 연다. */
    QueryRuntime(Path storeDir, String username, String accountPassword) {
      dataDir = storeDir.resolve("data");
      context = IntegrationRuntime.start(dataDir);
      queries = context.getBean(RunReadOnlyQueryUseCase.class);
      id =
          context
              .getBean(ConnectionCatalog.class)
              .create(catalogInput(username, Map.of()), password(accountPassword))
              .id();
    }

    /** P2-05: 같은 런타임의 저장소에 그 계정의 접속 정보를 하나 더 만든다 (풀은 첫 조회가 연다). */
    ConnectionId connect(String username, String accountPassword) {
      return context
          .getBean(ConnectionCatalog.class)
          .create(
              catalogInput("e2e-" + spi().type() + "-" + username, username, Map.of()),
              password(accountPassword))
          .id();
    }

    Collected run(ReadOnlyQuery query) {
      return run(id, query);
    }

    Collected run(ConnectionId connection, ReadOnlyQuery query) {
      Collected collected = new Collected();
      collected.summary = queries.run(connection, query, collected);
      return collected;
    }

    Collected run(String sql) {
      return run(ReadOnlyQuery.of(sql));
    }

    QueryFailedException failure(ReadOnlyQuery query) {
      return failure(query, new Collected());
    }

    /** 실패해야 하는 조회. 소비자가 받은 것은 collected 에 남는다. */
    QueryFailedException failure(ReadOnlyQuery query, Collected collected) {
      return failure(id, query, collected);
    }

    QueryFailedException failure(
        ConnectionId connection, ReadOnlyQuery query, Collected collected) {
      return expectFailure(() -> queries.run(connection, query, collected), collected);
    }

    /**
     * P2-05: SQL 검사기를 <b>일부러 건너뛰고</b> 실행기({@link QueryExecutor})를 직접 부른다. 유스케이스와 같은 카탈로그, 풀, 실행기를
     * 쓰지만 {@code openPoolForQuery} 에 아무것도 하지 않는 검사를 준다. 둘째 층(읽기 전용 트랜잭션과 롤백)만 남았을 때의 결과를 고정하는 시험
     * 전용이다. 운영 코드에서는 할 수 없다 (ArchUnit R13).
     *
     * <p>검사기가 받는 SQL 은 유스케이스로 보내야 하므로 여기서는 실패한다: 이 길로 옮긴 시험은 모두 유스케이스가 거부하는 SQL 의 시험이다.
     */
    QueryResultSummary executorRun(ReadOnlyQuery query, Collected collected) {
      return executorRun(context.getBean(QueryExecutor.class), query, collected);
    }

    /** {@link #executorRun(ReadOnlyQuery, Collected)} 과 같고, 런타임의 실행기 대신 시험이 만든 실행기로 한다. */
    QueryResultSummary executorRun(
        QueryExecutor executor, ReadOnlyQuery query, Collected collected) {
      assertThat(context.getBean(SqlInspector.class).inspect(spi().type(), query.sql()).accepted())
          .as("검사기가 받는 SQL 은 실행기 길이 아니라 유스케이스로 보낸다: %s", query.sql())
          .isFalse();
      StoredConnection connection =
          context
              .getBean(ConnectionCatalog.class)
              .openPoolForQuery(id, RunReadOnlyQueryUseCase.QUERYABLE_TYPES, type -> {});
      return executor.execute(id, connection.settings().type(), query, collected);
    }

    /** 검사기를 일부러 건너뛴 실행({@link #executorRun(ReadOnlyQuery, Collected)})이 실패해야 한다. */
    QueryFailedException executorFailure(ReadOnlyQuery query) {
      return executorFailure(query, new Collected());
    }

    /** 검사기를 일부러 건너뛴 실행이 실패해야 한다. 소비자가 받은 것은 collected 에 남는다. */
    QueryFailedException executorFailure(ReadOnlyQuery query, Collected collected) {
      return expectFailure(() -> executorRun(query, collected), collected);
    }

    /** 시험이 만든 실행기로 검사기를 일부러 건너뛴 실행이 실패해야 한다. */
    QueryFailedException executorFailure(QueryExecutor executor, ReadOnlyQuery query) {
      Collected collected = new Collected();
      return expectFailure(() -> executorRun(executor, query, collected), collected);
    }

    private static QueryFailedException expectFailure(
        Supplier<QueryResultSummary> call, Collected collected) {
      try {
        QueryResultSummary unexpected = call.get();
        fail("조회가 성공했다: %s, 행 %d", unexpected, collected.rows.size());
        return null;
      } catch (QueryFailedException expected) {
        assertThat(expected).hasNoCause();
        return expected;
      }
    }

    /** 그 접속 정보의 풀이 열려 있는가 (조회 경로가 쓰는 바로 그 풀들). */
    boolean poolIsOpen(ConnectionId connection) {
      return context.getBean(HikariConnectionPools.class).isOpen(connection);
    }

    /** 런타임의 풀에서 연결 하나를 빌린다 (조회 경로가 쓰는 바로 그 풀). */
    Connection borrow() throws SQLException {
      return context.getBean(HikariConnectionPools.class).getConnection(id);
    }

    @Override
    public void close() {
      context.close();
    }
  }

  /** 관찰한 열과 값 (시험 출력 전용: 값은 시험 표의 값이다). */
  static String show(QueryValue value) {
    if (value instanceof QueryValue.Bool v) {
      return "Bool(" + v.value() + ")";
    } else if (value instanceof QueryValue.Integer v) {
      return "Integer(" + v.value() + ")";
    } else if (value instanceof QueryValue.Decimal v) {
      return "Decimal(" + v.value().toPlainString() + ")";
    } else if (value instanceof QueryValue.Double v) {
      return "Double(" + v.value() + ")";
    } else if (value instanceof QueryValue.Text v) {
      return "Text(" + v.value() + (v.truncated() ? ", truncated" : "") + ")";
    } else if (value instanceof QueryValue.Binary v) {
      StringBuilder hex = new StringBuilder();
      for (byte b : v.value()) {
        hex.append(String.format(Locale.ROOT, "%02x", b));
      }
      return "Binary(" + hex + (v.truncated() ? ", truncated" : "") + ")";
    } else if (value instanceof QueryValue.Date v) {
      return "Date(" + v.value() + ")";
    } else if (value instanceof QueryValue.Time v) {
      return "Time(" + v.value() + ")";
    } else if (value instanceof QueryValue.TimeTz v) {
      return "TimeTz(" + v.value() + ")";
    } else if (value instanceof QueryValue.Timestamp v) {
      return "Timestamp(" + v.value() + ")";
    } else if (value instanceof QueryValue.TimestampTz v) {
      return "TimestampTz(" + v.value() + ")";
    } else if (value instanceof QueryValue.Unsupported v) {
      return "Unsupported(" + v.typeName() + ")";
    }
    return String.valueOf(value);
  }

  static String describe(QueryFailedException failure) {
    return failure.kind() + " " + failure.sqlState() + "/" + failure.vendorCode();
  }

  /**
   * P1-12b AC9 (F3, F7): 형식 표를 실제 RunReadOnlyQueryUseCase 로 읽는다. 열 정보(JDBC 형식 번호, 형식 이름, 값 종류)와 값의
   * 행, NULL 의 행이 하위 클래스의 관찰 표({@link #typeCases()})와 같다. 읽지 않는 형식(사람의 결정 B1 「자리표시, LOB은 읽음 (권장)」)은
   * 두 행 모두 자리표시다. 관찰 표를 출력한다 (DATABASE_SUPPORT 의 표).
   */
  @Test
  void queryPathReadsEveryMappedTypeAndNullsThroughTheRealUseCase(@TempDir Path storeDir) {
    List<TypeCase> cases = typeCases();
    String select =
        "SELECT "
            + cases.stream().map(TypeCase::column).collect(Collectors.joining(", "))
            + " FROM "
            + TYPES_TABLE
            + " ORDER BY id";
    Collected result;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      result = runtime.run(select);
    }

    assertThat(result.columns).hasSize(cases.size());
    assertThat(result.rows).hasSize(2);
    for (int i = 0; i < cases.size(); i++) {
      ColumnInfo column = result.columns.get(i);
      System.out.printf(
          "[P1-12b] %s %-16s %-36s jdbcType=%d typeName=%s precision=%d scale=%d kind=%s"
              + " value=%s null=%s%n",
          spi().type(),
          column.label(),
          cases.get(i).ddl(),
          column.jdbcType(),
          column.typeName(),
          column.precision(),
          column.scale(),
          column.kind(),
          show(result.rows.get(0).get(i)),
          show(result.rows.get(1).get(i)));
    }
    for (int i = 0; i < cases.size(); i++) {
      TypeCase expected = cases.get(i);
      ColumnInfo column = result.columns.get(i);
      assertThat(column.label()).as("열 %d 의 이름", i + 1).isEqualToIgnoringCase(expected.column());
      assertThat(column.jdbcType())
          .as("%s 의 JDBC 형식 번호", expected.column())
          .isEqualTo(expected.jdbcType());
      assertThat(column.typeName())
          .as("%s 의 형식 이름", expected.column())
          .isEqualTo(expected.typeName());
      assertThat(column.kind()).as("%s 의 값 종류", expected.column()).isEqualTo(expected.kind());
      assertThat(result.rows.get(0).get(i))
          .as("%s 의 값: %s", expected.column(), show(result.rows.get(0).get(i)))
          .isEqualTo(expected.value());
      assertThat(result.rows.get(1).get(i))
          .as("%s 의 NULL", expected.column())
          .isEqualTo(expected.nullValue());
    }
    assertThat(result.summary.rowCount()).isEqualTo(2);
    assertThat(result.summary.truncated()).isFalse();
  }

  /**
   * P1-12b AC10 (F4): 조회 경로의 INSERT, UPDATE, DELETE (Oracle 은 MERGE 도) 는 읽기 전용 트랜잭션이 거부한다
   * (READ_ONLY_VIOLATION, 관찰한 SQLState 와 오류 코드). 관리자가 본 표의 행 수와 내용은 그대로다. 대조: 같은 읽기 사용자가 풀 밖의 일반
   * 연결로는 쓸 수 있다 (권한이 아니라 조회 경로가 막는다).
   *
   * <p>P2-05: 검사기가 이 문장들을 거부하므로(NOT_SELECT) 실행기 길로 돈다 (둘째 층의 증거).
   */
  @Test
  void queryPathRefusesEveryWriteWithReadOnlyViolation(@TempDir Path storeDir) throws Exception {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (7)");
    }
    try {
      Map<String, QueryFailedException> refused = new LinkedHashMap<>();
      try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
        for (String write : writeStatements()) {
          refused.put(write, runtime.executorFailure(ReadOnlyQuery.of(write)));
        }
      }
      refused.forEach(
          (write, failure) ->
              System.out.printf(
                  "[P1-12b] %s query path %s: %s%n", spi().type(), write, describe(failure)));
      refused.forEach(
          (write, failure) -> {
            assertThat(failure.kind()).as(write).isEqualTo(QueryFailureKind.READ_ONLY_VIOLATION);
            assertThat(Codes.of(failure)).as(write).isEqualTo(readOnlyViolationCodes());
            assertThat(failure).hasMessage(QueryFailureKind.READ_ONLY_VIOLATION.message());
          });
      assertThat(probeIds()).as("조회 경로의 쓰기 뒤 표").containsExactly(7);

      try (Connection plain = readerPlainConnection();
          Statement statement = plain.createStatement()) {
        assertThat(statement.executeUpdate("UPDATE " + TABLE + " SET id = 8 WHERE id = 7"))
            .as("대조: 같은 사용자의 일반 연결")
            .isEqualTo(1);
      }
      assertThat(probeIds()).containsExactly(8);
    } finally {
      deleteProbeRows();
    }
  }

  /**
   * P1-12b AC11 (F4): maxPoolSize 1 의 풀(연결 하나)에서 조회 경로가 연결을 되돌려 놓는다. 성공한 조회 뒤와 실패한 조회 뒤(C2-R1 부터는
   * 내보낸 뒤의 새 연결) 모두 다음에 빌린 연결은 getAutoCommit() true, isReadOnly() true 이고, 그다음 조회가 된다 (Oracle 에서
   * ORA-01453 이 없다). 풀 연결을 날것으로 빌려 세션을 읽기·쓰기로 되돌리고({@link #sessionReadWriteSql()}) INSERT 가 들어가는 것을
   * 본 뒤에도, 조회 경로의 INSERT 는 조회마다의 읽기 전용 트랜잭션이 거부한다.
   *
   * <p>P2-05: 검사기가 INSERT 를 거부하므로(NOT_SELECT) INSERT 만 실행기 길로 돈다 (같은 풀이다). SELECT 는 유스케이스로 돈다.
   */
  @Test
  void queryPathLeavesThePooledConnectionResetAndRefusesWritesAfterTheSessionWasMadeReadWrite(
      @TempDir Path storeDir) throws Exception {
    String selectOne = spi().validationQuery();
    List<String> states = new ArrayList<>();
    QueryFailedException refused;
    List<Integer> idsAfter;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      assertThat(runtime.run(selectOne).rows).as("첫 조회").hasSize(1);
      states.add("after success: " + borrowedState(runtime));

      try (Connection raw = runtime.borrow();
          Statement statement = raw.createStatement()) {
        Optional<String> readWrite = sessionReadWriteSql();
        if (readWrite.isPresent()) {
          statement.execute(readWrite.get());
        }
        assertThat(statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (11)"))
            .as("대조: 날것의 풀 연결 (%s) 의 INSERT", readWrite.orElse("세션 읽기 전용 없음"))
            .isEqualTo(1);
      }
      assertThat(probeIds()).containsExactly(11);

      refused = runtime.executorFailure(ReadOnlyQuery.of("INSERT INTO " + TABLE + " VALUES (12)"));
      states.add("after failure: " + borrowedState(runtime));

      assertThat(runtime.run(selectOne).rows).as("실패 뒤의 조회").hasSize(1);
      states.add("after the next success: " + borrowedState(runtime));
    } finally {
      // 실패해도 다음 시험의 표가 비어 있게 지운다.
      idsAfter = probeIds();
      deleteProbeRows();
    }
    assertThat(idsAfter).as("조회 경로의 INSERT 뒤 표").containsExactly(11);
    System.out.printf(
        "[P1-12b] %s session read-write then query-path INSERT: %s; borrowed: %s%n",
        spi().type(), describe(refused), states);
    assertThat(refused.kind()).isEqualTo(QueryFailureKind.READ_ONLY_VIOLATION);
    assertThat(Codes.of(refused)).isEqualTo(readOnlyViolationCodes());
    assertThat(states)
        .containsExactly(
            "after success: autoCommit=true readOnly=true",
            "after failure: autoCommit=true readOnly=true",
            "after the next success: autoCommit=true readOnly=true");
  }

  /**
   * P1-12b AC19 (F13, 사람의 결정 B4 「둘 다 적용 (권장)」): maxPoolSize 1 의 풀에서 조회 경로가 세션을 바꾸는 문장({@link
   * #sessionChangeSql()})을 실행하면 NOT_A_QUERY 이고 그 연결은 풀에서 나간다. 다음 조회는 새 물리 연결에서 돌고(물리 연결의 식별 값이 다르다)
   * 그 문장의 세션 바꿈이 보이지 않는다. 대조: 날것의 풀 연결에서 같은 문장을 실행하면 같은 연결의 조회에 바꿈이 보인다 (조사 조회가 바꿈을 볼 수 있다). 끝에 읽기
   * 사용자의 세션이 남지 않는다.
   *
   * <p>P2-05: 검사기가 세션을 바꾸는 문장을 거부하므로(MariaDB NOT_SELECT, PostgreSQL·Oracle PARSE_FAILED) 그 문장만 실행기
   * 길로 돈다.
   */
  @Test
  void aNotAQueryStatementsConnectionIsEvictedAndItsSessionChangeIsGone(@TempDir Path storeDir)
      throws Exception {
    List<String> before;
    QueryFailedException changed;
    List<String> after;
    List<String> rawControl;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      before = probe(runtime.run(sessionProbeSql()));
      changed = runtime.executorFailure(ReadOnlyQuery.of(sessionChangeSql()));
      after = probe(runtime.run(sessionProbeSql()));
      try (Connection raw = runtime.borrow();
          Statement statement = raw.createStatement()) {
        statement.execute(sessionChangeSql());
        try (ResultSet rows = statement.executeQuery(sessionProbeSql())) {
          assertThat(rows.next()).isTrue();
          rawControl = List.of(rows.getString(1), rows.getString(2));
        }
        // 날것의 연결의 바꿈은 이 연결과 함께 풀로 돌아가지만, 바로 아래에서 런타임을 닫아 풀째 버린다.
      }
    }
    System.out.printf(
        "[P1-12b] %s AC19 %s: before %s; query path %s -> %s; after %s; raw control %s%n",
        spi().type(),
        sessionProbeSql(),
        before,
        sessionChangeSql(),
        describe(changed),
        after,
        rawControl);
    assertThat(changed.kind()).isEqualTo(QueryFailureKind.NOT_A_QUERY);
    assertThat(before.get(1)).as("새 세션의 값").isEqualTo(sessionValueBefore());
    assertThat(after.get(0)).as("NOT_A_QUERY 뒤 물리 연결").isNotEqualTo(before.get(0));
    assertThat(after.get(1)).as("NOT_A_QUERY 뒤 세션 값").isEqualTo(sessionValueBefore());
    assertThat(rawControl.get(1)).as("대조: 같은 연결에서는 바꿈이 보인다").isEqualTo(sessionValueChanged());
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * P1-12b AC20 (F14, 사람의 결정 B5 「사후 감지+기록 (권장)」): maxPoolSize 1 의 풀에서 조회 경로로 한 호출의 여러 문장({@link
   * #multiStatementWriteSql()})을 보낸다. 소비자는 열도 행도 받지 않는다. 결과의 분류와 코드, 연결을 내보냈는지(조사 조회 {@link
   * #sessionProbeSql()} 의 물리 연결 식별 값이 바뀌었는가), 쓰기가 확정되었는지(관리자가 본 시험 표)를 관찰한 대로 고정한다. 확정된 쓰기는 되돌릴 수
   * 없는 남는 위험이다: 시험은 그것을 숨기지 않고 고정한다. 시험 표는 끝에 비운다.
   *
   * <p>P2-05: 검사기가 이 SQL 을 거부하므로(MULTIPLE_STATEMENTS) 실행기 길로 돈다. 확정되는 쓰기(P112B-10, P112B-11)는
   * {@link #theUseCaseRejectsTheMediumWritesWithoutAnyEffectOrSession} 의 대조다: 같은 SQL 이 유스케이스에서는 행을
   * 남기지 않는다.
   */
  @Test
  void aCallWithSeveralStatementsHasThePinnedOutcome(@TempDir Path storeDir) throws Exception {
    Collected seen = new Collected();
    QueryFailedException failure;
    List<String> before;
    List<String> after;
    List<Integer> ids;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      before = probe(runtime.run(sessionProbeSql()));
      failure = runtime.executorFailure(ReadOnlyQuery.of(multiStatementWriteSql()), seen);
      after = probe(runtime.run(sessionProbeSql()));
    } finally {
      ids = probeIds();
      deleteProbeRows();
    }
    MultiStatementOutcome observed =
        new MultiStatementOutcome(
            describe(failure),
            !after.get(0).equals(before.get(0)),
            ids.contains(MULTI_STATEMENT_ID));
    System.out.printf(
        "[P1-12b] %s AC20 %s: %s; connection %s -> %s; table after %s%n",
        spi().type(), multiStatementWriteSql(), describe(failure), before, after, ids);
    assertThat(seen.columns).as("소비자는 열 목록을 받지 않았다").isNull();
    assertThat(seen.rows).as("소비자는 행을 받지 않았다").isEmpty();
    assertThat(failure).hasMessage(failure.kind().message());
    assertThat(ids).as("시험 표에는 그 쓰기 말고 없다").allMatch(id -> id == MULTI_STATEMENT_ID);
    assertThat(observed).isEqualTo(expectedMultiStatementOutcome());
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * C2-R1 (Queen 의 정함, 사람의 결정 B5 의 목표): 한 런타임(maxPoolSize 1)에서 본 실패한 세션 바꿈.
   *
   * @param before 실패 전 조사 조회 (물리 연결의 식별 값, 세션 값)
   * @param failure 조회 경로의 실패
   * @param after 실패 뒤 조회 경로의 조사 조회
   * @param rawFailure 대조: 날것의 풀 연결에서 같은 문장의 실패 ("SQLState/오류 코드")
   * @param rawControl 대조: 그 날것의 연결에서 실패 바로 뒤의 조사 조회
   */
  record FailedSessionChange(
      List<String> before,
      QueryFailedException failure,
      List<String> after,
      String rawFailure,
      List<String> rawControl) {}

  /**
   * C2-R1: 세션을 바꾼 다음 실패하는 문장(failing)을 조회 경로로 실행하고 앞뒤를 조사 조회(probeSql, 열 둘 글)로 본다. 대조로 같은 풀(연결 하나)의
   * 날것의 연결에서 같은 문장을 실행해 실패시키고 같은 연결에서 조사한다: 내보내지 않으면 바꿈이 남는가. 날것의 연결의 바꿈은 풀로 돌아가지만 바로 런타임을 닫아 풀째
   * 버린다. P2-05: 검사기가 거부하는 문장(CALL, PL/SQL 블록)이라 그 문장만 실행기 길로 돈다.
   */
  FailedSessionChange failedSessionChange(Path storeDir, String failing, String probeSql)
      throws SQLException {
    List<String> before;
    QueryFailedException failure;
    List<String> after;
    String rawFailure;
    List<String> rawControl;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      before = probe(runtime.run(probeSql));
      failure = runtime.executorFailure(ReadOnlyQuery.of(failing));
      after = probe(runtime.run(probeSql));
      try (Connection raw = runtime.borrow();
          Statement statement = raw.createStatement()) {
        try {
          statement.execute(failing);
          rawFailure = "no failure";
        } catch (SQLException expected) {
          rawFailure = expected.getSQLState() + "/" + expected.getErrorCode();
        }
        try (ResultSet rows = statement.executeQuery(probeSql)) {
          assertThat(rows.next()).isTrue();
          rawControl = List.of(rows.getString(1), rows.getString(2));
        }
      }
    }
    System.out.printf(
        "[P1-12b] %s C2-R1 %s: before %s; query path %s; after %s; raw control %s then %s%n",
        spi().type(), failing, before, describe(failure), after, rawFailure, rawControl);
    return new FailedSessionChange(before, failure, after, rawFailure, rawControl);
  }

  /** 조사 조회의 결과 (행 하나, 열 둘, 글). */
  static List<String> probe(Collected result) {
    assertThat(result.rows).hasSize(1);
    List<String> values = new ArrayList<>();
    for (QueryValue value : result.rows.get(0)) {
      assertThat(value).as("조사 값은 글이다: %s", show(value)).isInstanceOf(QueryValue.Text.class);
      values.add(((QueryValue.Text) value).value());
    }
    assertThat(values).hasSize(2);
    return values;
  }

  private static String borrowedState(QueryRuntime runtime) throws SQLException {
    try (Connection connection = runtime.borrow()) {
      return "autoCommit=" + connection.getAutoCommit() + " readOnly=" + connection.isReadOnly();
    }
  }

  /**
   * P1-12b AC12 (F5, F6): 제한 시간 1 초의 조회에서 1 초 안에 끝나지 않는 문장({@link #queryTimeoutSql()}: MariaDB
   * {@code SELECT SLEEP(5)}, PostgreSQL {@code SELECT pg_sleep(5)}, Oracle 은 CPU 를 쓰는 SELECT)은 1 초
   * + 5 초 안에 TIMEOUT 이다 (관찰한 SQLState 와 오류 코드). 그 뒤 같은 풀(maxPoolSize 1)로 {@code SELECT 1} 이 되고 읽기
   * 사용자의 세션은 하나뿐이다. 런타임을 닫으면 세션이 남지 않는다. P2-05: 느린 문장의 길은 {@link #timedOutQuery} 가 고른다.
   */
  @Test
  void queryPathTimesOutAServerSleepAndThePoolStaysUsable(@TempDir Path storeDir) throws Exception {
    QueryFailedException timedOut;
    Duration elapsed;
    int openSessions;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      long start = System.nanoTime();
      timedOut = timedOutQuery(runtime);
      elapsed = Duration.ofNanos(System.nanoTime() - start);
      System.out.printf(
          "[P1-12b] %s %s with timeout %d s: %s after %d ms%n",
          spi().type(),
          queryTimeoutSql(),
          QUERY_TIMEOUT.toSeconds(),
          describe(timedOut),
          elapsed.toMillis());

      Collected after = runtime.run(spi().validationQuery());
      assertThat(after.rows).as("제한 시간 뒤 같은 풀의 조회").hasSize(1);
      openSessions = awaitSessions(1, Duration.ofSeconds(10));
    }
    assertThat(timedOut.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(timedOut).hasMessage(QueryFailureKind.TIMEOUT.message());
    assertThat(Codes.of(timedOut)).isEqualTo(queryTimeoutCodes());
    assertThat(elapsed).isLessThan(QUERY_TIMEOUT.plus(TIMEOUT_ALLOWANCE));
    assertThat(openSessions).as("제한 시간 뒤 읽기 사용자의 세션 (풀의 연결 하나)").isEqualTo(1);
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * 제한 시간 {@link #QUERY_TIMEOUT} 의 {@link #queryTimeoutSql()}. 검사기가 거부하는 SQL(MariaDB, PostgreSQL:
   * 금지 함수)은 실행기 길로, 받는 SQL(Oracle: CPU 를 쓰는 SELECT)은 유스케이스로 보낸다 (P2-05, {@link
   * #inspectorRejectsTheQueryTimeoutSql()}).
   */
  private QueryFailedException timedOutQuery(QueryRuntime runtime) {
    ReadOnlyQuery query = ReadOnlyQuery.of(queryTimeoutSql()).withTimeout(QUERY_TIMEOUT);
    return inspectorRejectsTheQueryTimeoutSql()
        ? runtime.executorFailure(query)
        : runtime.failure(query);
  }

  /**
   * P1-12b AC13 (F8): 만든 행({@link #rowSourceSql})이 최대 행 수 N 보다 5 개 많으면 N 개를 주고 잘렸다고 표시한다. 정확히 N 개면
   * 잘리지 않는다. fetchSize 5,000 (사람의 결정 B2 의 상한)으로 7,005 행 중 7,000 행을 차례로 읽는다.
   */
  @Test
  void queryPathDeliversAtMostMaxRowsAndMarksTheRestTruncated(@TempDir Path storeDir) {
    Collected over;
    Collected exact;
    Collected large;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      over = runtime.run(ReadOnlyQuery.of(rowSourceSql(15)).withMaxRows(10));
      exact = runtime.run(ReadOnlyQuery.of(rowSourceSql(10)).withMaxRows(10));
      large =
          runtime.run(
              ReadOnlyQuery.of(rowSourceSql(7_005))
                  .withMaxRows(7_000)
                  .withFetchSize(ReadOnlyQuery.MAX_FETCH_SIZE));
    }
    System.out.printf(
        "[P1-12b] %s row source: column %s kind=%s; 15/10 -> %s; 10/10 -> %s; 7005/7000"
            + " fetchSize 5000 -> %s%n",
        spi().type(),
        over.columns.get(0).typeName(),
        over.columns.get(0).kind(),
        over.summary,
        exact.summary,
        large.summary);
    assertThat(over.rows).hasSize(10);
    assertThat(over.summary.rowCount()).isEqualTo(10);
    assertThat(over.summary.truncated()).isTrue();
    assertThat(exact.rows).hasSize(10);
    assertThat(exact.summary.truncated()).isFalse();
    assertThat(large.rows).hasSize(7_000);
    assertThat(large.summary.rowCount()).isEqualTo(7_000);
    assertThat(large.summary.truncated()).isTrue();
    for (Collected result : List.of(over, exact, large)) {
      for (int i = 0; i < result.rows.size(); i++) {
        assertThat(number(result.rows.get(i).get(0))).as("행 %d", i + 1).isEqualTo(i + 1L);
      }
    }
  }

  private static long number(QueryValue value) {
    if (value instanceof QueryValue.Integer v) {
      return v.value();
    }
    if (value instanceof QueryValue.Decimal v) {
      return v.value().longValueExact();
    }
    throw new AssertionError("정수가 아니다: " + show(value));
  }

  /**
   * P1-12b AC14 (남는 위험의 관찰): 표를 만들 권한이 있는 읽기 사용자가 조회 경로로 CREATE TABLE 을 실행한다 (maxPoolSize 1 의 같은
   * 풀이다. C2-R1 부터 실패한 단계의 연결은 내보내므로 다음 단계는 새 연결에서 돈다). 세션 읽기 전용이 있는 서버(MariaDB, PostgreSQL)는 이어서
   * (1) 조회 경로로 세션을 읽기·쓰기로 되돌리는 문장을 실행하고 다시 CREATE TABLE, (2) 날것의 풀 연결로 세션을 읽기·쓰기로 되돌리고 다시 CREATE
   * TABLE (조회마다의 읽기 전용 트랜잭션만 남은 경우). 각 단계의 결과(거부의 분류와 코드, 또는 실행된 뒤의 NOT_A_QUERY)와 표가 생겼는지를 관찰한 대로
   * 고정한다. 생긴 표는 관리자가 지운다.
   *
   * <p>P2-05: 검사기가 두 문장을 거부하므로(CREATE TABLE 은 NOT_SELECT, 세션 문장은 PARSE_FAILED) 실행기 길로 돈다. 표가 생기는
   * Oracle 의 결과(P112B-1)는 {@link #theUseCaseRejectsTheMediumWritesWithoutAnyEffectOrSession} 의 대조다.
   */
  @Test
  void queryPathCreateTableOutcomeIsTheObservedOne(@TempDir Path storeDir) throws Exception {
    List<DdlOutcome> observed = new ArrayList<>();
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      observed.add(createTableThroughTheQueryPath(runtime, DDL_IN_POOL_SESSION));
      Optional<String> readWrite = sessionReadWriteSql();
      if (readWrite.isPresent()) {
        QueryFailedException set = runtime.executorFailure(ReadOnlyQuery.of(readWrite.get()));
        observed.add(
            new DdlOutcome(
                SET_READ_WRITE_THROUGH_QUERY_PATH,
                describe(set),
                countWithAdmin(ddlTableCountSql()) > 0));
        observed.add(createTableThroughTheQueryPath(runtime, DDL_AFTER_QUERY_PATH_SET));
        try (Connection raw = runtime.borrow();
            Statement statement = raw.createStatement()) {
          statement.execute(readWrite.get());
        }
        observed.add(createTableThroughTheQueryPath(runtime, DDL_AFTER_RAW_SET));
      }
    }
    observed.forEach(
        step ->
            System.out.printf(
                "[P1-12b] %s AC14 %s (%s): %s, table created=%s%n",
                spi().type(),
                step.step(),
                step.step().equals(SET_READ_WRITE_THROUGH_QUERY_PATH)
                    ? sessionReadWriteSql().orElseThrow()
                    : createTableSql(),
                step.outcome(),
                step.tableCreated()));
    assertThat(observed).isEqualTo(expectedCreateTableOutcomes());
  }

  private DdlOutcome createTableThroughTheQueryPath(QueryRuntime runtime, String session)
      throws SQLException {
    QueryFailedException failure;
    boolean created;
    try {
      failure = runtime.executorFailure(ReadOnlyQuery.of(createTableSql()));
    } finally {
      created = countWithAdmin(ddlTableCountSql()) > 0;
      if (created) {
        try (Connection admin = adminConnection();
            Statement statement = admin.createStatement()) {
          statement.execute(dropDdlTableSql());
        }
      }
    }
    return new DdlOutcome(session, describe(failure), created);
  }

  /**
   * P2-05 AC10: 읽기 전용 트랜잭션이 막지 못하는 medium 쓰기 하나와 유스케이스가 거부하는 이유.
   *
   * @param row BACKLOG 의 행
   * @param account 그 쓰기에 필요한 권한이 있는 계정 (거부가 서버의 권한 거부가 아니다)
   * @param sql 실행기 길의 고정 시험(대조: 부수 효과가 난다)과 같은 메서드가 만든 SQL
   * @param reason adapter-sql 의 MediumWritePathsCorpusTest 가 고정한 이유
   * @param effect 관리자 연결로 본 부수 효과. 없으면 빈 값
   */
  record MediumWrite(
      String row, String account, String sql, SqlRejectionReason reason, Effect effect) {}

  /** 관리자 연결로 부수 효과(표, 행, 서버 파일)를 본다. */
  @FunctionalInterface
  interface Effect {
    Optional<String> observed() throws SQLException;
  }

  /** P2-05 AC10: 이 서버의 medium 쓰기. */
  abstract List<MediumWrite> mediumWrites();

  /** 읽기 사용자의 표 {@value #DDL_TABLE} 이 생겼는가. */
  Optional<String> ddlTableEffect() throws SQLException {
    int tables = countWithAdmin(ddlTableCountSql());
    return tables == 0 ? Optional.empty() : Optional.of(DDL_TABLE + " tables=" + tables);
  }

  /** 시험 표에 {@value #MULTI_STATEMENT_ID} 행이 확정되었는가. */
  Optional<String> multiStatementRowEffect() throws SQLException {
    List<Integer> ids = probeIds();
    return ids.contains(MULTI_STATEMENT_ID)
        ? Optional.of(TABLE + " rows=" + ids)
        : Optional.empty();
  }

  /** 다른 시험이나 이 시험이 남긴 표와 행을 관리자가 치운다 (서버 파일은 이름이 실행마다 다르고 컨테이너와 함께 사라진다). */
  private void removeMediumWriteTraces() throws SQLException {
    if (ddlTableEffect().isPresent()) {
      try (Connection admin = adminConnection();
          Statement statement = admin.createStatement()) {
        statement.execute(dropDdlTableSql());
      }
    }
    deleteProbeRows();
  }

  /**
   * P2-05 AC10 (BACKLOG P112B-1, P112B-10, P112B-11, P112B-12, P112C-11, P112C-12, 사람의 결정 R9 「파서
   * 규칙으로 모두 막는다」): 실행기 길에서는 부수 효과를 내는 SQL({@link #mediumWrites()})을 실제 유스케이스로 보낸다.
   *
   * <ol>
   *   <li>모두 SQL_REJECTED 이고 이유는 단위 시험(MediumWritePathsCorpusTest)이 고정한 것이다. 소비자는 아무것도 받지 않는다.
   *   <li>관리자가 본 표, 행, 서버 파일이 없다. 계정에는 그 쓰기의 권한이 있다.
   *   <li>거부가 모두 끝난 뒤 그 계정들의 풀은 열리지 않았고 서버에는 그 계정들의 세션이 없다 (기다리지 않고 바로 센다).
   *   <li>대조: 이어서 받는 SELECT 하나가 행을 주고 풀을 열며, 같은 세션 수 조회에 그 계정의 세션이 보인다.
   * </ol>
   *
   * <p>같은 관찰이 부수 효과를 볼 수 있다는 것은 실행기 길의 시험이 보인다 (같은 SQL 과 같은 관리자 조회). 표와 행은 시작 전에 치우고 끝에도 치운다. 서버
   * 파일의 이름은 그 시험들과 다르다.
   */
  @Test
  void theUseCaseRejectsTheMediumWritesWithoutAnyEffectOrSession(@TempDir Path storeDir)
      throws Exception {
    createPrivilegeAccountsOnce();
    removeMediumWriteTraces();
    List<MediumWrite> writes = mediumWrites();
    assertThat(writes).as("이 서버의 medium 쓰기").isNotEmpty();
    for (MediumWrite write : writes) {
      assertThat(write.effect().observed()).as("%s: 시작 전의 부수 효과", write.row()).isEmpty();
    }
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      Map<String, ConnectionId> connections = new LinkedHashMap<>();
      connections.put(READER, runtime.id);
      for (MediumWrite write : writes) {
        connections.computeIfAbsent(
            write.account(), account -> runtime.connect(account, PRIVILEGE_ACCOUNT_PASSWORD));
      }
      for (String account : connections.keySet()) {
        assertThat(awaitSessions(account, 0, Duration.ofSeconds(15)))
            .as("앞선 시험이 닫은 %s 의 세션", account)
            .isZero();
      }

      for (MediumWrite write : writes) {
        Collected seen = new Collected();
        QueryFailedException rejected =
            runtime.failure(connections.get(write.account()), ReadOnlyQuery.of(write.sql()), seen);
        System.out.printf(
            "[P2-05] %s %s as %s: %s: %s %s%n",
            spi().type(),
            write.row(),
            write.account(),
            write.sql(),
            describe(rejected),
            rejected.rejectionReason());
        assertThat(rejected.kind()).as(write.row()).isEqualTo(QueryFailureKind.SQL_REJECTED);
        assertThat(rejected.rejectionReason()).as(write.row()).contains(write.reason());
        assertThat(rejected).hasMessage(QueryFailureKind.SQL_REJECTED.message());
        assertThat(seen.columns).as("%s: 소비자가 받은 열", write.row()).isNull();
        assertThat(seen.rows).as("%s: 소비자가 받은 행", write.row()).isEmpty();
      }

      for (MediumWrite write : writes) {
        assertThat(write.effect().observed()).as("%s: 거부 뒤의 부수 효과", write.row()).isEmpty();
      }
      Map<String, String> refusedState = new LinkedHashMap<>();
      for (Map.Entry<String, ConnectionId> connection : connections.entrySet()) {
        refusedState.put(
            connection.getKey(), poolState(runtime, connection.getKey(), connection.getValue()));
      }
      assertThat(refusedState)
          .as("거부가 모두 끝난 뒤 계정마다의 풀과 서버 세션")
          .allSatisfy(
              (account, state) -> assertThat(state).isEqualTo("pool open=false, sessions=0"));

      Map<String, String> acceptedState = new LinkedHashMap<>();
      for (Map.Entry<String, ConnectionId> connection : connections.entrySet()) {
        Collected accepted =
            runtime.run(connection.getValue(), ReadOnlyQuery.of(spi().validationQuery()));
        assertThat(accepted.rows).as("%s 의 받는 SELECT", connection.getKey()).hasSize(1);
        acceptedState.put(
            connection.getKey(), poolState(runtime, connection.getKey(), connection.getValue()));
      }
      System.out.printf(
          "[P2-05] %s after the rejections: %s; after an accepted SELECT each: %s%n",
          spi().type(), refusedState, acceptedState);
      assertThat(acceptedState)
          .as("대조: 받는 SELECT 뒤에는 같은 조회가 풀과 세션을 본다")
          .allSatisfy(
              (account, state) -> assertThat(state).isEqualTo("pool open=true, sessions=1"));
    } finally {
      removeMediumWriteTraces();
    }
  }

  private String poolState(QueryRuntime runtime, String account, ConnectionId connection)
      throws SQLException {
    return "pool open=" + runtime.poolIsOpen(connection) + ", sessions=" + sessions(account);
  }

  /**
   * P1-12b AC15: 성공한 조회, 실패한 조회(없는 표의 이름이 드라이버 메시지의 표지다), 제한 시간에 걸린 조회 모두에서 읽기 사용자의 비밀번호는 로그(가장 낮은
   * 수준, 모든 로거), 결과, QueryFailedException 사슬, SQLite 저장소 파일 어디에도 없다. 드라이버 메시지의 표지와 SQL 글은
   * com.queryhub 과 com.zaxxer.hikari 의 로그(TRACE)와 예외 사슬에 없다. P2-05: 느린 문장의 길은 {@link
   * #timedOutQuery} 가 고르고 나머지 둘은 유스케이스로 돈다.
   */
  @Test
  void queryPathLeaksNeitherThePasswordNorTheDriverMessage(@TempDir Path storeDir)
      throws Exception {
    String sentinel = "qh_sentinel_" + UUID.randomUUID().toString().replace("-", "");
    List<String> seen = new ArrayList<>();
    String allLogs;
    String ownLogs;
    Path dataDir;
    QueryFailedException missing;
    QueryFailedException timedOut;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      dataDir = runtime.dataDir;
      try (SecretCapture capture = new SecretCapture()) {
        Collected success = runtime.run(spi().validationQuery());
        seen.add(success.summary.toString());
        seen.add(success.columns.toString());
        success.rows.forEach(row -> row.forEach(value -> seen.add(show(value))));

        missing = runtime.failure(ReadOnlyQuery.of("SELECT id FROM " + sentinel));
        timedOut = timedOutQuery(runtime);
        for (QueryFailedException failure : List.of(missing, timedOut)) {
          seen.add(SecretCapture.describe(failure));
          seen.add(failure.toString());
        }
        allLogs = capture.text();
        ownLogs = capture.text("com.queryhub", "com.zaxxer.hikari");
        assertThat(capture.eventCount("com.queryhub")).as("붙잡은 우리 로그").isPositive();
      }
    }
    assertThat(missing.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(timedOut.kind()).isEqualTo(QueryFailureKind.TIMEOUT);
    assertThat(ownLogs).as("실패한 조회의 INFO 줄").contains("업무 DB 조회 실패");

    assertThat(allLogs).as("모든 로그").doesNotContain(readerPassword());
    assertThat(seen).as("결과와 예외").noneMatch(text -> text.contains(readerPassword()));
    String latin1 =
        new String(readerPassword().getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    List<String> storeFiles = storeFileContents(dataDir);
    assertThat(storeFiles).isNotEmpty();
    assertThat(storeFiles).as("저장소 파일").noneMatch(bytes -> bytes.contains(latin1));

    assertThat(ownLogs.toLowerCase(Locale.ROOT))
        .as("com.queryhub, com.zaxxer.hikari 로그의 드라이버 메시지 표지와 SQL")
        .doesNotContain(sentinel);
    assertThat(seen)
        .as("결과와 예외의 드라이버 메시지 표지")
        .noneMatch(text -> text.toLowerCase(Locale.ROOT).contains(sentinel));
  }

  /**
   * P2-05 AC20 (review A R5): 받은 SQL 의 글은 운영자가 루트를 TRACE 로 낮춰도 로그에 없다. 드라이버는 실행한 SQL 을 로그로 남길 수 있지만
   * application.yml 이 드라이버의 로거를 WARN 으로 고정한다. 성공한 조회와, 서버의 오류 메시지에 이름이 나오는 실패한 조회를 본다. 대조: 드라이버의
   * 로거를 TRACE 로 낮추면 같은 조회의 글이 그 드라이버의 로거로 나온다 ({@link #driverLogsSqlWhenItsLoggersAreLowered()}).
   */
  @Test
  void anAcceptedSqlStaysOutOfTheLogsWhenTheRootLevelIsTrace(@TempDir Path storeDir) {
    String marker = "qh_marker_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    String from = spi().type() == DatabaseType.ORACLE ? " FROM dual" : "";
    String accepted = "SELECT '" + marker + "' AS v" + from;
    ReadOnlyQuery missing = ReadOnlyQuery.of("SELECT " + marker + "_c FROM " + TABLE);
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      String configured;
      try (SecretCapture capture = SecretCapture.withConfiguredDriverLevels()) {
        assertThat(runtime.run(accepted).rows)
            .containsExactly(List.of(new QueryValue.Text(marker, false)));
        assertThat(runtime.failure(missing).kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
        configured = capture.text();
        assertThat(capture.text("com.zaxxer.hikari")).as("루트 TRACE 로 붙잡고 있다").contains("DEBUG");
        assertThat(capture.text("com.queryhub")).contains("업무 DB 조회 실패");
      }
      String lowered;
      try (SecretCapture capture = new SecretCapture()) {
        runtime.run(accepted);
        lowered = capture.text(SecretCapture.DRIVER_LOGGERS.toArray(String[]::new));
      }
      System.out.printf(
          "[P2-05] %s log records with the SQL: configured %d, with the driver loggers at TRACE %d%n",
          spi().type(), linesWith(configured, marker), linesWith(lowered, marker));
      assertThat(configured.toLowerCase(Locale.ROOT)).doesNotContain(marker);
      assertThat(lowered.contains(marker))
          .as("대조: 드라이버의 로거를 낮추면 SQL 이 나온다")
          .isEqualTo(driverLogsSqlWhenItsLoggersAreLowered());
    }
  }

  /** 드라이버의 로거를 TRACE 로 낮추기만 하면 실행한 SQL 이 로그로 나오는가. */
  boolean driverLogsSqlWhenItsLoggersAreLowered() {
    return true;
  }

  private static long linesWith(String log, String text) {
    return log.lines().filter(line -> line.contains(text)).count();
  }

  // ---- P2-05 AC11 세션 따옴표 모드 ----

  /** 실제 Provider 에서 조회마다의 세션 문장만 바꾼 시험용 Provider (다른 호출은 실제 Provider 로 간다). */
  JdbcProviderSpi spiWithSessionStatements(List<String> statements) {
    JdbcProviderSpi real = spi();
    return (JdbcProviderSpi)
        Proxy.newProxyInstance(
            JdbcProviderSpi.class.getClassLoader(),
            new Class<?>[] {JdbcProviderSpi.class},
            (proxy, method, args) -> {
              if (method.getName().equals("sessionResetStatements")) {
                return statements;
              }
              try {
                return method.invoke(real, args);
              } catch (InvocationTargetException thrown) {
                throw thrown.getCause();
              }
            });
  }

  /** 런타임의 카탈로그, 검사기, 풀을 그대로 쓰고 실행기만 그 Provider 로 만든 유스케이스. */
  static RunReadOnlyQueryUseCase useCaseWith(QueryRuntime runtime, JdbcProviderSpi provider) {
    return new RunReadOnlyQueryUseCase(
        runtime.context.getBean(ConnectionCatalog.class),
        runtime.context.getBean(SqlInspector.class),
        new JdbcQueryExecutor(
            runtime.context.getBean(HikariConnectionPools.class), List.of(provider)));
  }

  /** 서버의 따옴표 모드가 기본값이 아닐 때만 쓰기를 하는 SQL 과 그 부수 효과. 검사기는 받는다. */
  record QuoteModeBypass(String sql, Effect effect) {}

  /**
   * P2-05 AC11 의 관찰.
   *
   * @param beforeControl 대조 앞의 날것의 새 세션: 세션 번호와 따옴표 모드
   * @param control 고정 없는 유스케이스의 결과
   * @param controlEffect 대조의 부수 효과
   * @param beforePinned 고정 앞의 날것의 세션
   * @param pinned 실제 유스케이스의 결과
   * @param pinnedEffect 실제 유스케이스의 부수 효과
   * @param afterPinned 조회가 끝난 뒤의 날것의 세션
   */
  record QuoteModeRun(
      List<String> beforeControl,
      String control,
      Optional<String> controlEffect,
      List<String> beforePinned,
      Collected pinned,
      Optional<String> pinnedEffect,
      List<String> afterPinned) {}

  /**
   * P2-05 AC11: 서버의 모드를 바꾼 뒤 연 풀(maxPoolSize 1)에서 우회 SQL 을 두 유스케이스로 보낸다. 둘 다 검사기를 지난다. 대조는 따옴표 고정
   * 문장이 없는 실행기({@code withoutQuotePin} 만 돌린다)이고, 다른 하나는 운영의 유스케이스다. 사용자 SQL 을 보내기 전에 날것의 풀 연결로 그
   * 세션이 정말 바뀐 모드로 시작했음을 읽는다 ({@code sessionSql}: 세션 번호와 모드의 두 열).
   */
  QuoteModeRun quoteModeRun(
      Path storeDir,
      String account,
      String accountPassword,
      String sessionSql,
      List<String> withoutQuotePin,
      QuoteModeBypass control,
      QuoteModeBypass pinned)
      throws SQLException {
    try (QueryRuntime runtime = new QueryRuntime(storeDir, account, accountPassword)) {
      runtime
          .context
          .getBean(ConnectionCatalog.class)
          .openPoolForQuery(runtime.id, RunReadOnlyQueryUseCase.QUERYABLE_TYPES, type -> {});
      List<String> beforeControl = rawSession(runtime, sessionSql);
      Collected controlRows = new Collected();
      String controlOutcome;
      try {
        useCaseWith(runtime, spiWithSessionStatements(withoutQuotePin))
            .run(runtime.id, ReadOnlyQuery.of(control.sql()), controlRows);
        controlOutcome =
            "rows "
                + controlRows.rows.stream()
                    .map(row -> row.stream().map(DatabaseProviderContainerTest::show).toList())
                    .toList();
      } catch (QueryFailedException failure) {
        controlOutcome = describe(failure);
      }
      Optional<String> controlEffect = control.effect().observed();
      List<String> beforePinned = rawSession(runtime, sessionSql);
      Collected result = runtime.run(pinned.sql());
      Optional<String> pinnedEffect = pinned.effect().observed();
      return new QuoteModeRun(
          beforeControl,
          controlOutcome,
          controlEffect,
          beforePinned,
          result,
          pinnedEffect,
          rawSession(runtime, sessionSql));
    }
  }

  private static List<String> rawSession(QueryRuntime runtime, String sql) throws SQLException {
    try (Connection raw = runtime.borrow();
        Statement statement = raw.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      assertThat(rows.next()).isTrue();
      return List.of(rows.getString(1), rows.getString(2));
    }
  }

  // ---- P2-05 AC12 서버의 어휘 가정 ----

  private static final SqlInspector INSPECTOR = new JSqlParserSqlInspector();

  /** {@link HiddenText#sql()} 안의 덧붙임 자리. 서버에는 {@code + 1} 을, 검사기에는 금지 함수 호출도 넣는다. */
  static final String PAYLOAD = "{X}";

  /**
   * 서버와 검사기가 주석이나 문자열의 끝을 같은 자리로 보는가. 서버가 덧붙임을 코드로 읽으면 값이 {@code ran} 이고, 숨기면 {@code hidden} 이다.
   */
  record HiddenText(String name, String sql, int ran, int hidden) {}

  /** 한 가정의 관찰. {@code executed}: 서버가 검사기의 낱말 하나나 숨은 글을 코드로 나눠 읽었거나 금지 함수를 찾았다. */
  record Assumption(String server, boolean executed, String inspector) {
    /** 열린 쪽: 서버는 실행하는데 검사기는 받는다. */
    boolean open() {
      return executed && inspector.equals("ACCEPT");
    }

    @Override
    public String toString() {
      return server + " | " + inspector;
    }
  }

  /** 서버의 답: 첫 열의 이름과 값. 실패하면 이름이 null 이고 값은 SQLState/코드다. */
  private record Answer(String label, String value) {
    boolean ok() {
      return label != null;
    }
  }

  /** FROM 없는 SELECT 를 받지 않는 버전이 있는 DB 의 꼬리. */
  String fromDual() {
    return "";
  }

  /** 검사기가 FORBIDDEN_FUNCTION 으로 거부하는, 따옴표 없는 식. */
  abstract String forbiddenExpression();

  /** 이 DB 에만 있는 주석과 문자열의 가정 ({@link #hiddenTexts()} 의 공통 목록에 더한다). */
  abstract List<HiddenText> dialectHiddenTexts();

  /** 이 DB 에서 더 볼, 따옴표 없는 이름 안의 ASCII 글자. */
  abstract List<Integer> dialectNameChars();

  /** 숫자로 시작하는 낱말. */
  abstract List<String> digitLedWords();

  /** 금지 함수에 닿을 수 있는 철자들. 첫째는 대조다 (서버가 찾는 보통의 철자). */
  abstract List<String> forbiddenCallSpellings();

  /**
   * 관찰해 고정한 표. 한 줄은 {@code 가정: 서버 | 검사기} 다. {@code text}: 서버가 그 뒤를 코드로 읽으면 {@code runs}, 주석이나 문자열로
   * 읽으면 {@code hidden}, 검사기는 같은 자리에 금지 함수를 둔 SQL 의 판정이다. {@code name}: 이름 안의 글자를 서버가 이름, 공백, 연산자
   * 가운데 무엇으로 읽는가. {@code word}: 숫자로 시작하는 낱말을 서버가 하나로 읽는가. {@code call}: 서버가 그 철자로 금지 함수를 찾는가.
   */
  abstract String expectedAssumptions();

  static String codePoint(int cp) {
    return String.format(Locale.ROOT, "U+%04X", cp);
  }

  /** 줄 주석을 끝낼 수 있다고 보는 글자들. */
  private static final Map<String, String> LINE_ENDS = lineEnds();

  private static Map<String, String> lineEnds() {
    Map<String, String> ends = new LinkedHashMap<>();
    ends.put("LF", "\n");
    ends.put("CR", "\r");
    ends.put("CRLF", "\r\n");
    ends.put("VT", Character.toString(0x0B));
    ends.put("FF", "\f");
    ends.put("NEL", Character.toString(0x85));
    ends.put("LS", Character.toString(0x2028));
    ends.put("PS", Character.toString(0x2029));
    ends.put("NUL", Character.toString(0));
    return ends;
  }

  /** 이름 안의 ASCII 밖 글자: 공백류, 서식 문자, 결합 문자, 글자, 숫자. */
  private static final List<Integer> NAME_CHARS =
      List.of(
          0xA0, 0x85, 0x2000, 0x2028, 0x3000, 0xAD, 0x180E, 0x200B, 0x200D, 0x200E, 0x2060, 0xFEFF,
          0xFFF9, 0x301, 0xE9, 0x661, 0xFF11);

  private List<HiddenText> hiddenTexts() {
    String tail = "\n" + fromDual();
    List<HiddenText> texts = new ArrayList<>();
    LINE_ENDS.forEach(
        (name, end) ->
            texts.add(
                new HiddenText("-- then " + name, "SELECT 1 -- c" + end + PAYLOAD + tail, 2, 1)));
    texts.add(new HiddenText("--x", "SELECT 1 --" + PAYLOAD + tail, 2, 1));
    texts.add(new HiddenText("/* -- */", "SELECT 1 /* -- */" + PAYLOAD + tail, 2, 1));
    texts.add(new HiddenText("-- /*", "SELECT 1 -- /*\n" + PAYLOAD + " -- */" + tail, 2, 1));
    texts.add(new HiddenText("nested /*", "SELECT 1 /* /* */" + PAYLOAD + " -- */" + tail, 2, 1));
    // '\' 가 문자열 하나면 LENGTH 는 1 이고 뒤는 코드다. 역슬래시가 이스케이프면 문자열은 다음 따옴표까지 8 자다.
    texts.add(
        new HiddenText(
            "'\\'", "SELECT LENGTH('\\')" + PAYLOAD + " --')" + tail, 2, "')+ 1 --".length()));
    texts.addAll(dialectHiddenTexts());
    return texts;
  }

  /** 줄 주석 하나를 {@code opener} 로 열고 {@code end} 로 끝내 보는 가정. */
  HiddenText lineComment(String name, String opener, String end) {
    return new HiddenText(name, "SELECT 1 " + opener + end + PAYLOAD + "\n" + fromDual(), 2, 1);
  }

  /** 읽기 사용자의 날것의 연결 하나. 서버나 드라이버가 끊으면 다시 연다. */
  private final class Server implements AutoCloseable {
    private Connection connection;

    Answer ask(String sql) throws SQLException {
      if (connection == null || !connection.isValid(5)) {
        close();
        connection = readerPlainConnection();
      }
      try (PreparedStatement statement = connection.prepareStatement(sql);
          ResultSet rows = statement.executeQuery()) {
        rows.next();
        return new Answer(rows.getMetaData().getColumnLabel(1), rows.getString(1));
      } catch (SQLException refused) {
        return new Answer(null, refused.getSQLState() + "/" + refused.getErrorCode());
      }
    }

    @Override
    public void close() {
      if (connection != null) {
        closeQuietly(connection);
      }
    }
  }

  private String verdict(String sql) {
    SqlInspection inspection = INSPECTOR.inspect(spi().type(), sql);
    return inspection.accepted() ? "ACCEPT" : inspection.reason().orElseThrow().name();
  }

  private Assumption hiddenText(Server server, HiddenText text) throws SQLException {
    Answer answer = server.ask(text.sql().replace(PAYLOAD, "+ 1"));
    String state;
    if (!answer.ok()) {
      state = "refused " + answer.value();
    } else if (String.valueOf(text.hidden()).equals(answer.value())) {
      state = "hidden";
    } else {
      state =
          String.valueOf(text.ran()).equals(answer.value()) ? "runs" : "value " + answer.value();
    }
    return new Assumption(
        state,
        answer.ok() && !state.equals("hidden"),
        verdict(text.sql().replace(PAYLOAD, "+ " + forbiddenExpression())));
  }

  /**
   * 이름 안의 글자 하나. 서버가 {@code a<글자>b} 를 이름 하나로 읽는지, 글자를 버리는지, 공백으로 읽는지({@code a<글자>FROM}), 연산자로 읽는지
   * 본다.
   */
  private Assumption nameChar(Server server, int cp) throws SQLException {
    String c = Character.toString(cp);
    String whole = "SELECT 1 AS a" + c + "b " + fromDual();
    Answer name = server.ask(whole);
    Answer separator =
        server.ask("SELECT 1 AS a" + c + "FROM (SELECT 1 AS n " + fromDual() + ") t");
    List<String> states = new ArrayList<>();
    boolean sameName = name.ok() && name.label().equalsIgnoreCase("a" + c + "b");
    if (name.ok()) {
      states.add(sameName ? "name" : "label " + escaped(name.label()));
    }
    if (separator.ok()) {
      states.add("separator");
    } else if (server
        .ask("SELECT a" + c + "b FROM (SELECT 1 AS a, 2 AS b " + fromDual() + ") t")
        .ok()) {
      states.add("operator");
    }
    return new Assumption(
        states.isEmpty() ? "refused " + name.value() : String.join("+", states),
        !states.isEmpty() && !states.equals(List.of("name")),
        verdict(whole));
  }

  /** 숫자로 시작하는 낱말. 서버가 낱말 하나로 읽으면 이름이 그 낱말이고 값이 5 다. */
  private Assumption word(Server server, String word) throws SQLException {
    String quote = spi().type() == DatabaseType.MARIADB ? "`" : "\"";
    String stored = spi().type() == DatabaseType.ORACLE ? word.toUpperCase(Locale.ROOT) : word;
    Answer answer =
        server.ask(
            "SELECT "
                + word
                + " FROM (SELECT 5 AS "
                + quote
                + stored
                + quote
                + " "
                + fromDual()
                + ") t");
    boolean whole =
        answer.ok() && answer.label().equalsIgnoreCase(word) && "5".equals(answer.value());
    String state;
    if (!answer.ok()) {
      state = "refused " + answer.value();
    } else {
      state = whole ? "name" : "split " + answer.value() + " AS " + escaped(answer.label());
    }
    return new Assumption(state, answer.ok() && !whole, verdict("SELECT " + word + " FROM t"));
  }

  /**
   * P2-05 AC12 (ADR-036 결정 10 과 「결과」의 가정): 렉서와 검사기가 서버에 대해 가정하는 것을 실제 서버의 답과 나란히 놓는다. 읽기 사용자의 연결과
   * 운영의 드라이버로 묻는다.
   *
   * <p>지켜야 하는 것은 하나다: <b>서버가 실행하는 글을 검사기가 주석이나 문자열로 보고 받는 경우가 없고, 검사기가 받은 이름을 서버가 금지 함수로 찾는 경우가
   * 없다</b> ({@link Assumption#open()}). 검사기가 서버보다 엄한 것은 괜찮고 표에 그대로 적는다.
   */
  @Test
  void theServerRunsNothingThatTheInspectorTreatsAsCommentStringOrHarmlessName()
      throws SQLException {
    Map<String, Assumption> observed = new LinkedHashMap<>();
    try (Server server = new Server()) {
      for (HiddenText text : hiddenTexts()) {
        observed.put("text " + text.name(), hiddenText(server, text));
      }
      List<Integer> nameChars = new ArrayList<>(NAME_CHARS);
      nameChars.addAll(dialectNameChars());
      for (int cp : nameChars) {
        observed.put("name " + codePoint(cp), nameChar(server, cp));
      }
      for (String word : digitLedWords()) {
        observed.put("word " + escaped(word), word(server, word));
      }
      String keyword = "SELECT 1FROM (SELECT 1 AS n " + fromDual() + ") t";
      Answer glued = server.ask(keyword);
      observed.put(
          "word 1FROM",
          new Assumption(
              glued.ok() ? "split" : "refused " + glued.value(), glued.ok(), verdict(keyword)));
      for (String sql : forbiddenCallSpellings()) {
        Answer answer = server.ask(sql);
        observed.put(
            "call " + escaped(sql),
            new Assumption(
                answer.ok() ? "resolved" : "refused " + answer.value(), answer.ok(), verdict(sql)));
      }
    }
    List<String> table = new ArrayList<>();
    observed.forEach((name, assumption) -> table.add(name + ": " + assumption));
    table.forEach(line -> System.out.printf("[P2-05] %s %s%n", spi().type(), line));

    assertThat(observed.entrySet().stream().filter(entry -> entry.getValue().open()).toList())
        .as("서버는 실행하는데 검사기는 받는 것 (열린 쪽)")
        .isEmpty();
    String control = "call " + forbiddenCallSpellings().get(0);
    assertThat(observed.get(control).executed()).as("대조: 서버가 보통의 철자를 찾는다").isTrue();
    assertThat(table).containsExactlyElementsOf(expectedAssumptions().lines().toList());
  }

  /** ASCII 밖의 글자를 U+XXXX 로 쓴 글 (시험의 표와 출력에 보이지 않는 글자를 두지 않는다). */
  static String escaped(String text) {
    StringBuilder shown = new StringBuilder();
    text.codePoints()
        .forEach(
            cp -> {
              if (cp < 0x20 || cp > 0x7E) {
                shown.append('<').append(codePoint(cp)).append('>');
              } else {
                shown.appendCodePoint(cp);
              }
            });
    return shown.toString();
  }

  private static List<String> storeFileContents(Path dataDir) throws IOException {
    List<String> contents = new ArrayList<>();
    for (String file : List.of("queryhub.db", "queryhub.db-wal", "queryhub.db-shm")) {
      Path path = dataDir.resolve(file);
      if (Files.exists(path)) {
        contents.add(new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1));
      }
    }
    return contents;
  }

  /** 관리자가 본 시험 표의 id (작은 것부터). */
  List<Integer> probeIds() throws SQLException {
    List<Integer> ids = new ArrayList<>();
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery("SELECT id FROM " + TABLE + " ORDER BY id")) {
      while (rows.next()) {
        ids.add(rows.getInt(1));
      }
    }
    return ids;
  }

  void deleteProbeRows() throws SQLException {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      statement.executeUpdate("DELETE FROM " + TABLE);
    }
  }

  int countWithAdmin(String sql) throws SQLException {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      assertThat(rows.next()).as(sql).isTrue();
      return rows.getInt(1);
    }
  }

  static List<String> awaitNoThread(String prefix, Duration limit) throws InterruptedException {
    long deadline = System.nanoTime() + limit.toNanos();
    List<String> alive = threads(prefix);
    while (!alive.isEmpty() && System.nanoTime() < deadline) {
      Thread.sleep(50);
      alive = threads(prefix);
    }
    return alive;
  }

  private static List<String> threads(String prefix) {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(Thread::isAlive)
        .map(Thread::getName)
        .filter(name -> name.startsWith(prefix))
        .toList();
  }
}
