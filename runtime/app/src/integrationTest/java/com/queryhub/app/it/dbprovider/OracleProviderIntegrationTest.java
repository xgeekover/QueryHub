package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.provider.oracle.OracleJdbcProvider;
import com.queryhub.app.it.support.ImagePolicies;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * P1-10 F14, AC11, AC12, AC19: Oracle Provider 를 이미지 gvenzl/oracle-free:23-slim 로 시험한다. 끌어오기 정책은
 * {@link ImagePolicies#pullOnlyOnCi()} 다 (P1-10a): 로컬에서는 이미지를 받지 않고 (이미지가 없으면 기동이 실패한다), CI(환경 변수
 * CI 와 GITHUB_ACTIONS 가 둘 다 true, P1-11 R2)에서만 Testcontainers 의 기본 정책으로 받는다 (약 715 MB).
 *
 * <p>서비스 FREEPDB1, 관리자 SYSTEM. 읽기 사용자 {@value #READER} 는 실패 로그인 수 제한이 없는 프로필을 쓴다 (틀린 비밀번호 시험이 여러 번
 * 돌아도 계정이 잠기지 않는다). 시험 표 {@value #TABLE} 는 SYSTEM 의 표이고 공개 동의어로 읽기 사용자에게 같은 이름으로 보인다.
 */
@Testcontainers
class OracleProviderIntegrationTest extends DatabaseProviderContainerTest {

  private static final int PORT = 1521;

  private static final String SERVICE = "FREEPDB1";

  private static final String ADMIN = "system";

  /** 이미지의 ORACLE_PASSWORD. 이미지 스크립트가 그대로 SQL 에 넣으므로 영문자로 시작하는 영숫자만 쓴다. */
  private static final String ADMIN_PASSWORD =
      "Qh" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);

  private static final String READER_PASSWORD = throwawayPassword();

  /** ORA-28000 시험용 잠긴 계정 (맞는 비밀번호로 접속한다). */
  private static final String LOCKED = "qh_locked";

  private static final String LOCKED_PASSWORD = throwawayPassword();

  private static final String PROFILE = "qh_it_profile";

  /** 함정 ojdbc.properties 가 읽히면 세션의 program 이 이 값이 된다. */
  private static final String TRAP_PROGRAM = "qh-trap-ojdbc";

  @Container
  static final OracleContainer ORACLE =
      new OracleContainer(DockerImageName.parse("gvenzl/oracle-free:23-slim"))
          .withPassword(ADMIN_PASSWORD)
          .withImagePullPolicy(ImagePolicies.pullOnlyOnCi())
          .withCreateContainerCmdModifier(LoopbackPorts.only(PORT))
          .withStartupTimeout(Duration.ofMinutes(5));

  @TempDir Path tmp;

  @Override
  JdbcDatabaseContainer<?> container() {
    return ORACLE;
  }

  @Override
  int containerPort() {
    return PORT;
  }

  @Override
  JdbcProviderSpi spi() {
    return new OracleJdbcProvider();
  }

  @Override
  String databaseName() {
    return SERVICE;
  }

  /** Q3 A: 풀의 readOnly=true 는 ojdbc 안의 표시일 뿐이다 (ojdbc-findings F3 b). 쓰기는 서버가 거부하지 않는다. */
  @Override
  boolean poolRefusesWrites() {
    return false;
  }

  /** 관리자 연결. 함정 시험의 시스템 속성과 상관없도록 ojdbc.properties 를 읽지 않게 한다. */
  @Override
  Connection adminConnection() throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", ADMIN);
    properties.setProperty("password", ADMIN_PASSWORD);
    properties.setProperty("oracle.jdbc.config.file", "");
    return ORACLE
        .getJdbcDriverInstance()
        .connect("jdbc:oracle:thin:@//127.0.0.1:" + mappedPort() + "/" + SERVICE, properties);
  }

  @Override
  List<String> readerSetupSql(String readerPassword) {
    return List.of(
        "CREATE PROFILE "
            + PROFILE
            + " LIMIT FAILED_LOGIN_ATTEMPTS UNLIMITED PASSWORD_LOCK_TIME UNLIMITED",
        "CREATE USER " + READER + " IDENTIFIED BY \"" + readerPassword + "\" PROFILE " + PROFILE,
        "GRANT CREATE SESSION TO " + READER,
        "CREATE TABLE " + TABLE + " (id NUMBER(10))",
        "CREATE PUBLIC SYNONYM " + TABLE + " FOR " + ADMIN + "." + TABLE,
        "GRANT SELECT, INSERT ON " + TABLE + " TO " + READER,
        "CREATE USER " + LOCKED + " IDENTIFIED BY \"" + LOCKED_PASSWORD + "\" ACCOUNT LOCK",
        "GRANT CREATE SESSION TO " + LOCKED);
  }

  @Override
  String sessionCountSql() {
    return "SELECT COUNT(*) FROM v$session WHERE username = UPPER(?)";
  }

  /** DBMS_SESSION 은 기본으로 PUBLIC 에 실행 권한이 있다 (읽기 사용자에게 따로 주지 않는다). */
  @Override
  String serverSleepSql(long seconds) {
    return "BEGIN DBMS_SESSION.SLEEP(" + seconds + "); END;";
  }

  @Override
  String readerPassword() {
    return READER_PASSWORD;
  }

  @Override
  String productNameFragment() {
    return "Oracle";
  }

  @Override
  String expectedReaderAuthenticationMethod() {
    return "PASSWORD";
  }

  /** 이 Provider 의 고정 속성(allowedLogonVersion=12 포함)으로 연 풀의 연결에서 본 인증 방식. */
  @Override
  String readerAuthenticationMethod() throws SQLException {
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      ConnectionId id = new ConnectionId("auth-method");
      pools.open(id, readerSettings(SERVICE, CONNECT_TIMEOUT, 1), password(READER_PASSWORD));
      try (Connection connection = pools.getConnection(id)) {
        return single(
            connection, "SELECT SYS_CONTEXT('USERENV', 'AUTHENTICATION_METHOD') FROM DUAL");
      }
    }
  }

  /**
   * Queen 결정 2: 고정 속성 oracle.jdbc.allowedLogonVersion=12 로 이 서버에 로그인한다. 서버 버전, 읽기 사용자의 비밀번호 검증자 버전,
   * 세션의 접속 정보(인증 방식, 드라이버)를 출력해 남긴다.
   */
  @Test
  void allowedLogonVersion12LogsInToThisServer() throws SQLException {
    assertThat(spi().fixedProperties(readerSettings(SERVICE, CONNECT_TIMEOUT, 1)))
        .containsEntry("oracle.jdbc.allowedLogonVersion", "12");
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      ConnectionId id = new ConnectionId("logon-version");
      pools.open(id, readerSettings(SERVICE, CONNECT_TIMEOUT, 1), password(READER_PASSWORD));
      try (Connection connection = pools.getConnection(id)) {
        int sid = sessionId(connection);
        String version;
        String verifiers;
        try (Connection admin = adminConnection()) {
          version = single(admin, "SELECT banner_full FROM v$version");
          verifiers =
              single(
                  admin,
                  "SELECT password_versions FROM dba_users WHERE username = '"
                      + READER.toUpperCase()
                      + "'");
        }
        List<String> info = connectInfo(sid);
        System.out.printf(
            "[P1-10] Oracle server: %s%n[P1-10] %s password_versions=%s%n"
                + "[P1-10] v$session_connect_info (allowedLogonVersion=12): %s%n",
            version.replace('\n', ' '), READER, verifiers, info);
        assertThat(info).as("세션의 접속 정보").isNotEmpty();
        assertThat(info).anyMatch(row -> row.startsWith("DATABASE|"));
      }
    }
  }

  /**
   * F14, Queen 결정 (run C): 함정 디렉터리(맞는 비밀번호와 다른 사용자, program 을 담은 ojdbc.properties, FREEPDB1 을 닫힌
   * 포트로 돌리는 tnsnames.ora, 암호화와 무결성 검사를 요구하고 EZConnect 를 끄는 sqlnet.ora)를 {@code
   * -Doracle.net.tns_admin} 과 {@code -DTNS_ADMIN} 으로 가리켜도 Provider 의 접속은 그 파일을 쓰지 않는다: 틀린 비밀번호는
   * AUTHENTICATION_FAILED, 맞는 비밀번호는 QueryHub 의 설정으로 접속한다 (program 은 드라이버 기본값, 네트워크 암호화 없음, 서비스는 실제
   * 포트의 FREEPDB1).
   *
   * <p>대조: 같은 함정에서 (1) 속성으로 암호화를 요구하면 검사가 암호화를 알아본다, (2) oracle.jdbc.config.file 고정을 뺀 연결은
   * ojdbc.properties 를 읽는다 (함정이 살아 있다), (3) TNS 별칭 URL 은 tnsnames.ora 를 쓴다 (QueryHub 는 별칭 URL 을 만들지
   * 않는다).
   */
  @Test
  void aTnsAdminTrapDirectoryIsNeverUsedByTheProvider() throws Exception {
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }
    Path trap = Files.createDirectories(tmp.resolve("tns-admin-trap"));
    Files.writeString(
        trap.resolve("ojdbc.properties"),
        "user=qh_trap_user\npassword="
            + READER_PASSWORD
            + "\nv$session.program="
            + TRAP_PROGRAM
            + "\n");
    Files.writeString(
        trap.resolve("tnsnames.ora"),
        tnsEntry(SERVICE, closedPort) + tnsEntry("QH_TRAP_ALIAS", mappedPort()));
    Files.writeString(
        trap.resolve("sqlnet.ora"),
        "SQLNET.ENCRYPTION_CLIENT = REQUIRED\n"
            + "SQLNET.ENCRYPTION_TYPES_CLIENT = (AES256)\n"
            + "SQLNET.CRYPTO_CHECKSUM_CLIENT = REQUIRED\n"
            + "SQLNET.CRYPTO_CHECKSUM_TYPES_CLIENT = (SHA256)\n"
            + "NAMES.DIRECTORY_PATH = (TNSNAMES)\n");
    ConnectionSettings settings = readerSettings(SERVICE, CONNECT_TIMEOUT, 1);
    String wrong = throwawayPassword();

    String previousTnsAdmin = System.setProperty("oracle.net.tns_admin", trap.toString());
    String previousTnsAdminUpper = System.setProperty("TNS_ADMIN", trap.toString());
    try {
      ConnectionTestResult rejected = provider().testConnection(settings, password(wrong));
      assertThat(rejected.failureKind())
          .as("함정의 맞는 비밀번호가 쓰이지 않는다: %s", rejected)
          .isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);

      ConnectionTestResult accepted =
          provider().testConnection(settings, password(READER_PASSWORD));
      assertThat(accepted.succeeded())
          .as("tnsnames.ora 의 FREEPDB1(닫힌 포트)도, sqlnet.ora 의 EZConnect 끄기도 쓰이지 않는다: %s", accepted)
          .isTrue();

      SessionView provider;
      try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
        ConnectionId id = new ConnectionId("tns-admin-trap");
        pools.open(id, settings, password(READER_PASSWORD));
        try (Connection connection = pools.getConnection(id)) {
          provider = view(connection);
        }
      }

      Properties encrypted = driverProperties(settings, READER, READER_PASSWORD);
      encrypted.setProperty("oracle.net.encryption_client", "REQUIRED");
      encrypted.setProperty("oracle.net.encryption_types_client", "(AES256)");
      SessionView encryptedControl;
      try (Connection connection = spi().driver().connect(spi().jdbcUrl(settings), encrypted)) {
        encryptedControl = view(connection);
      }

      Properties unpinned = driverProperties(settings, READER, READER_PASSWORD);
      unpinned.remove("oracle.jdbc.config.file");
      SessionView unpinnedControl;
      try (Connection connection = spi().driver().connect(spi().jdbcUrl(settings), unpinned)) {
        unpinnedControl = view(connection);
      }
      Properties unpinnedWrong = driverProperties(settings, READER, wrong);
      unpinnedWrong.remove("oracle.jdbc.config.file");
      String unpinnedWrongOutcome;
      try (Connection connection = spi().driver().connect(spi().jdbcUrl(settings), unpinnedWrong)) {
        unpinnedWrongOutcome = "connected as " + single(connection, "SELECT USER FROM DUAL");
      } catch (SQLException failure) {
        unpinnedWrongOutcome = "errorCode=" + failure.getErrorCode();
      }

      SessionView alias;
      try (Connection connection =
          spi()
              .driver()
              .connect(
                  "jdbc:oracle:thin:@QH_TRAP_ALIAS",
                  driverProperties(settings, READER, READER_PASSWORD))) {
        alias = view(connection);
      }

      System.out.printf(
          "[P1-10] Oracle trap (oracle.net.tns_admin=TNS_ADMIN=<trap>):%n  provider pool: %s%n"
              + "  encryption control (properties): %s%n  without config.file pin: %s%n"
              + "  without config.file pin, wrong password: %s%n  TNS alias URL: %s%n",
          provider, encryptedControl, unpinnedControl, unpinnedWrongOutcome, alias);

      assertThat(encryptedControl.encrypted())
          .as("대조: 검사가 네트워크 암호화를 알아본다 %s", encryptedControl)
          .isTrue();
      assertThat(provider.program())
          .as("Provider 연결은 ojdbc.properties 를 읽지 않는다")
          .isNotEqualTo(TRAP_PROGRAM);
      assertThat(provider.encrypted())
          .as("Provider 연결은 sqlnet.ora 의 암호화 요구를 쓰지 않는다 %s", provider)
          .isFalse();
      assertThat(unpinnedControl.program())
          .as("대조: config.file 고정이 없으면 함정 ojdbc.properties 가 읽힌다")
          .isEqualTo(TRAP_PROGRAM);
      assertThat(unpinnedControl.encrypted())
          .as("드라이버는 함정 디렉터리를 읽을 때도 sqlnet.ora 를 쓰지 않는다 %s", unpinnedControl)
          .isFalse();
      // P1-10 RB2: 고정이 없는 대조 연결도 틀린 비밀번호는 서버가 1017 로 거부한다 (함정 파일이 인증을 바꾸지 않는다).
      assertThat(unpinnedWrongOutcome)
          .as("대조: config.file 고정이 없을 때 틀린 비밀번호의 결과")
          .isEqualTo("errorCode=1017");
      assertThat(alias.program())
          .as("별칭 URL 은 tnsnames.ora 로 실제 포트에 닿는다")
          .isNotEqualTo(TRAP_PROGRAM);
    } finally {
      restore("oracle.net.tns_admin", previousTnsAdmin);
      restore("TNS_ADMIN", previousTnsAdminUpper);
    }
  }

  /**
   * 실제 서버의 오류 번호와 분류: 틀린 비밀번호 1017 AUTHENTICATION_FAILED, 없는 서비스 12514 DATABASE_NOT_FOUND, 잠긴 계정
   * 28000 CONNECTION_FAILED. 번호는 결과에 나오지 않고 공통 실패 로그(vendorCode)에만 있다.
   */
  @Test
  void realServerCodesAreClassifiedAndTheVendorCodeStaysInTheLog() throws SQLException {
    record Case(
        String what,
        String service,
        String user,
        String secret,
        int code,
        ConnectionFailureKind kind) {}
    List<Case> cases =
        List.of(
            new Case(
                "wrong password",
                SERVICE,
                READER,
                throwawayPassword(),
                1017,
                ConnectionFailureKind.AUTHENTICATION_FAILED),
            new Case(
                "unknown service",
                "qh_no_such_service",
                READER,
                READER_PASSWORD,
                12514,
                ConnectionFailureKind.DATABASE_NOT_FOUND),
            new Case(
                "locked account",
                SERVICE,
                LOCKED,
                LOCKED_PASSWORD,
                28000,
                ConnectionFailureKind.CONNECTION_FAILED));
    for (Case c : cases) {
      ConnectionSettings settings =
          new ConnectionSettings(
              spi().type(),
              LoopbackPorts.LOOPBACK,
              mappedPort(),
              c.service(),
              c.user(),
              CONNECT_TIMEOUT,
              1,
              Map.of());
      SQLException failure;
      try (Connection unexpected =
          spi()
              .driver()
              .connect(spi().jdbcUrl(settings), driverProperties(settings, c.user(), c.secret()))) {
        fail("%s: 접속이 되었다 %s", c.what(), unexpected);
        return;
      } catch (SQLException expected) {
        failure = expected;
      }
      System.out.printf(
          "[P1-10] Oracle %s: errorCode=%d sqlState=%s chain=%s%n",
          c.what(), failure.getErrorCode(), failure.getSQLState(), chain(failure));
      assertThat(failure.getErrorCode()).as(c.what()).isEqualTo(c.code());
      assertThat(spi().classify(failure)).as(c.what()).isEqualTo(c.kind());

      ConnectionTestResult result;
      String logs;
      try (SecretCapture capture = new SecretCapture()) {
        result = provider().testConnection(settings, password(c.secret()));
        logs = capture.text();
      }
      assertThat(result.failureKind()).as("%s: %s", c.what(), result).isEqualTo(c.kind());
      assertThat(result.message()).isEqualTo(c.kind().message(null));
      assertThat(result.toString() + result.message())
          .as("결과에 오류 번호가 없다")
          .doesNotContain(String.valueOf(c.code()));
      assertThat(logs).as("공통 실패 로그").contains("vendorCode=" + c.code());
      assertThat(logs + result + SecretCapture.describe(failure)).doesNotContain(c.secret());
    }
  }

  /**
   * AC12 (Q3 A): 풀 연결의 readOnly=true 로는 쓰기가 막히지 않는다(상속한 poolServesSelectAndRefusesWrites 가 관찰을
   * 고정한다). 명시적 SET TRANSACTION READ ONLY (자동 커밋 끔) 안의 SELECT 는 되고 INSERT 는 ORA-01456 으로 거부된다. 자동
   * 커밋이 켜진 채로는 그 문장의 커밋이 읽기 전용 트랜잭션을 끝내므로 다음 INSERT 가 들어간다 (P1-12b 는 자동 커밋을 끄고 써야 한다).
   */
  @Test
  void aReadOnlyTransactionRefusesInsertWithOra01456() throws SQLException {
    int before = rowCount();
    String autoCommitOutcome;
    try (HikariConnectionPools pools = new HikariConnectionPools(List.of(spi()))) {
      ConnectionId id = new ConnectionId("read-only-transaction");
      pools.open(id, readerSettings(SERVICE, CONNECT_TIMEOUT, 1), password(READER_PASSWORD));
      try (Connection connection = pools.getConnection(id);
          Statement statement = connection.createStatement()) {
        assertThat(connection.isReadOnly()).isTrue();
        assertThat(connection.getAutoCommit()).isTrue();
        connection.setAutoCommit(false);
        statement.execute("SET TRANSACTION READ ONLY");
        assertThat(single(connection, "SELECT COUNT(*) FROM " + TABLE))
            .isEqualTo(String.valueOf(before));
        assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (3)"))
            .as("SET TRANSACTION READ ONLY 안의 INSERT")
            .isInstanceOfSatisfying(
                SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(1456));
        connection.rollback();
        connection.setAutoCommit(true);

        statement.execute("SET TRANSACTION READ ONLY");
        try {
          autoCommitOutcome =
              "accepted " + statement.executeUpdate("INSERT INTO " + TABLE + " VALUES (4)");
        } catch (SQLException refused) {
          autoCommitOutcome = "refused " + refused.getErrorCode();
        }
      }
    }
    System.out.printf(
        "[P1-10] Oracle SET TRANSACTION READ ONLY with autoCommit=true, then INSERT: %s%n",
        autoCommitOutcome);
    assertThat(autoCommitOutcome).isEqualTo("accepted 1");
    assertThat(rowCount()).isEqualTo(before + 1);
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      statement.executeUpdate("DELETE FROM " + TABLE);
    }
  }

  /**
   * AC19 보강: 운영자가 드라이버 로그를 켜도(-Doracle.jdbc.diagnostic.enableLogging=true) 틀린 비밀번호와 맞는 비밀번호 어느 쪽도
   * oracle.* JUL 로거(가장 낮은 수준, jul-to-slf4j 다리)를 포함한 로그와 결과에 나오지 않는다.
   */
  @Test
  void switchingOnTheDriverLogStillLeaksNoPassword() {
    String wrong = throwawayPassword();
    ConnectionSettings settings = readerSettings(SERVICE, CONNECT_TIMEOUT, 1);
    ConnectionTestResult rejected;
    ConnectionTestResult accepted;
    String logs;
    long oracleRecords;
    String previous = System.setProperty("oracle.jdbc.diagnostic.enableLogging", "true");
    try (SecretCapture capture = new SecretCapture()) {
      rejected = provider().testConnection(settings, password(wrong));
      accepted = provider().testConnection(settings, password(READER_PASSWORD));
      logs = capture.text();
      oracleRecords = capture.eventCount(SecretCapture.ORACLE_JUL_ROOT + ".");
    } finally {
      restore("oracle.jdbc.diagnostic.enableLogging", previous);
    }
    System.out.printf(
        "[P1-10] Oracle driver log on: %d oracle.* records, %d characters captured%n",
        oracleRecords, logs.length());
    assertThat(rejected.failureKind()).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);
    assertThat(accepted.succeeded()).as("%s", accepted).isTrue();
    assertThat(oracleRecords).as("드라이버의 JUL 기록이 다리로 붙잡혔다").isPositive();
    for (String secret : List.of(wrong, READER_PASSWORD)) {
      assertThat(logs).doesNotContain(secret);
      assertThat(rejected.toString() + rejected.message() + accepted).doesNotContain(secret);
    }
  }

  /** 세션에서 본 것: program(v$session), 네트워크 암호화나 무결성 검사 어댑터가 붙었는가(v$session_connect_info), 사용자. */
  private record SessionView(
      String user, String program, boolean encrypted, List<String> banners) {}

  private SessionView view(Connection connection) throws SQLException {
    String user = single(connection, "SELECT USER FROM DUAL");
    int sid = sessionId(connection);
    String program;
    try (Connection admin = adminConnection();
        PreparedStatement statement =
            admin.prepareStatement("SELECT program FROM v$session WHERE sid = ?")) {
      statement.setInt(1, sid);
      try (ResultSet rows = statement.executeQuery()) {
        assertThat(rows.next()).isTrue();
        program = rows.getString(1);
      }
    }
    List<String> banners = new ArrayList<>();
    for (String row : connectInfo(sid)) {
      banners.add(row.substring(row.lastIndexOf('|') + 1));
    }
    boolean encrypted =
        banners.stream()
            .anyMatch(
                banner ->
                    banner.matches("(?i).*(encryption|crypto-checksumming) service adapter.*"));
    return new SessionView(user, program, encrypted, banners);
  }

  /** v$session_connect_info 의 행: "인증 방식|드라이버|드라이버 버전|배너". */
  private List<String> connectInfo(int sid) throws SQLException {
    List<String> info = new ArrayList<>();
    try (Connection admin = adminConnection();
        PreparedStatement statement =
            admin.prepareStatement(
                "SELECT authentication_type, client_driver, client_version, network_service_banner"
                    + " FROM v$session_connect_info WHERE sid = ?")) {
      statement.setInt(1, sid);
      try (ResultSet rows = statement.executeQuery()) {
        while (rows.next()) {
          info.add(
              rows.getString(1)
                  + "|"
                  + rows.getString(2)
                  + "|"
                  + rows.getString(3)
                  + "|"
                  + rows.getString(4));
        }
      }
    }
    return info;
  }

  private static int sessionId(Connection connection) throws SQLException {
    return Integer.parseInt(single(connection, "SELECT SYS_CONTEXT('USERENV', 'SID') FROM DUAL"));
  }

  private static String single(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      assertThat(rows.next()).as(sql).isTrue();
      return rows.getString(1);
    }
  }

  /** Provider 의 고정 속성과 사용자, 비밀번호 (드라이버에 직접 줄 때). */
  private Properties driverProperties(ConnectionSettings settings, String user, String secret) {
    Properties properties = new Properties();
    spi().fixedProperties(settings).forEach(properties::setProperty);
    properties.setProperty("user", user);
    properties.setProperty("password", secret);
    return properties;
  }

  private static String tnsEntry(String alias, int port) {
    return alias
        + " = (DESCRIPTION = (ADDRESS = (PROTOCOL = TCP)(HOST = 127.0.0.1)(PORT = "
        + port
        + "))(CONNECT_DATA = (SERVICE_NAME = "
        + SERVICE
        + ")))\n";
  }

  /** 원인 사슬: 클래스 이름과 (SQLException 이면) 오류 번호. */
  private static String chain(Throwable failure) {
    List<String> links = new ArrayList<>();
    for (Throwable cause = failure; cause != null && links.size() < 16; cause = cause.getCause()) {
      links.add(
          cause.getClass().getName()
              + (cause instanceof SQLException sql ? "(" + sql.getErrorCode() + ")" : ""));
    }
    return String.join(" <- ", links);
  }

  private static void restore(String key, String previous) {
    if (previous == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, previous);
    }
  }
}
