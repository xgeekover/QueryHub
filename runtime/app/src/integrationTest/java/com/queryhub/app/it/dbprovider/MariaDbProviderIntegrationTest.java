package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.JdbcQueryExecutor;
import com.queryhub.adapter.dbprovider.provider.mariadb.MariaDbJdbcProvider;
import com.queryhub.app.it.support.ImagePolicies;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RunReadOnlyQueryUseCase;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.ConnectionTestWarning;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * P1-07 AC18, AC19: MariaDB Provider 를 로컬 이미지 mariadb:12.3 로 시험한다. 끌어오기 정책은 {@link
 * ImagePolicies#pullOnlyOnCi()} 다 (P1-11 R3, 사람의 결정 (e)): 로컬에서는 이미지를 받지 않고 (이미지가 없으면 기동이 실패한다),
 * CI(환경 변수 CI 와 GITHUB_ACTIONS 가 둘 다 true)에서만 Testcontainers 의 기본 정책으로 받는다.
 */
@Testcontainers
class MariaDbProviderIntegrationTest extends DatabaseProviderContainerTest {

  private static final int PORT = 3306;

  /** 컨테이너 사용자와 root 의 비밀번호 (Testcontainers 가 둘을 같게 둔다). 버리는 값이다. */
  private static final String ADMIN_PASSWORD = throwawayPassword();

  private static final String READER_PASSWORD = throwawayPassword();

  /** P1-12b AC20 (Queen 결정): 결과 집합 하나(행 1, 2)를 돌려주는 프로시저. CALL 은 그 뒤에 상태 결과(OK)를 하나 더 돌려준다. */
  private static final String CALL_PROCEDURE = "qh_two_rows";

  /**
   * P1-12b C2-R1 (Queen 의 정함): 세션 변수(div_precision_increment, 기본 4)를 9 로 바꾼 다음 SIGNAL 로 실패하는 프로시저.
   * SET 은 트랜잭션이 아니라 실패와 rollback 으로 되돌려지지 않는다.
   */
  private static final String SESSION_SIGNAL_PROCEDURE = "qh_session_then_signal";

  /** P1-12f: 샌드박스 이름, 라벨, 한도, 포트 바인딩, 바인딩 충돌 때 다시 띄우기 ({@link SandboxContainers}). */
  private static final SandboxContainers.Sandbox SANDBOX =
      SandboxContainers.sandbox("mariadb", PORT);

  @Container
  static final MariaDBContainer MARIADB =
      new MariaDBContainer(DockerImageName.parse("mariadb:12.3")) {
        /**
         * P1-12f (Queen 의 결정, 리뷰 B-R2/A-R9): Testcontainers 자신의 기동 시도를 1 번으로 둔다. MariaDBContainer 의
         * configure() 가 매 기동 startupAttempts 를 3 으로 덮어쓰므로 (Testcontainers 2.0.5, javap)
         * withStartupAttempts(1) 만으로는 소용이 없어 그 뒤에 1 로 되돌린다. 그러면 세 DB 모두 바인딩 충돌만 다시 띄우는
         * SandboxContainers 의 재시도가 유일한 재시도다.
         */
        @Override
        protected void configure() {
          super.configure();
          setStartupAttempts(1);
        }

        @Override
        protected void doStart() {
          SANDBOX.start(super::doStart);
        }
      }.withStartupAttempts(1)
          .withImagePullPolicy(ImagePolicies.pullOnlyOnCi())
          .withDatabaseName(DATABASE)
          .withUsername("qh_owner")
          .withPassword(ADMIN_PASSWORD)
          // LOCAL INFILE 거부 시험이 클라이언트 쪽 거부를 보도록 서버는 허용해 둔다.
          .withCommand("--local-infile=1")
          .withCreateContainerCmdModifier(SANDBOX.modifier())
          .withStartupTimeout(Duration.ofMinutes(3));

  @TempDir Path tmp;

  @Override
  JdbcDatabaseContainer<?> container() {
    return MARIADB;
  }

  @Override
  int containerPort() {
    return PORT;
  }

  @Override
  JdbcProviderSpi spi() {
    return new MariaDbJdbcProvider();
  }

  @Override
  Connection adminConnection() throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", "root");
    properties.setProperty("password", ADMIN_PASSWORD);
    return MARIADB
        .getJdbcDriverInstance()
        .connect(
            "jdbc:mariadb://"
                + SandboxContainers.connectHost()
                + ":"
                + mappedPort()
                + "/"
                + DATABASE,
            properties);
  }

  @Override
  List<String> readerSetupSql(String readerPassword) {
    List<String> sql = new ArrayList<>();
    sql.add("CREATE USER '" + READER + "'@'%' IDENTIFIED BY '" + readerPassword + "'");
    sql.add("CREATE TABLE " + DATABASE + "." + TABLE + " (id INT)");
    sql.add(
        "GRANT SELECT, INSERT, UPDATE, DELETE ON "
            + DATABASE
            + "."
            + TABLE
            + " TO '"
            + READER
            + "'@'%'");
    sql.addAll(typesTableSql(DATABASE + "." + TYPES_TABLE, "INT", "", typeCases()));
    sql.add("GRANT SELECT ON " + DATABASE + "." + TYPES_TABLE + " TO '" + READER + "'@'%'");
    // AC20: 결과 집합을 돌려주는 프로시저와 읽기 사용자의 실행 권한.
    sql.add(
        "CREATE PROCEDURE "
            + DATABASE
            + "."
            + CALL_PROCEDURE
            + "() SQL SECURITY INVOKER SELECT 1 AS n UNION ALL SELECT 2");
    sql.add(
        "GRANT EXECUTE ON PROCEDURE "
            + DATABASE
            + "."
            + CALL_PROCEDURE
            + " TO '"
            + READER
            + "'@'%'");
    // C2-R1: 세션 변수를 바꾼 다음 실패하는 프로시저와 읽기 사용자의 실행 권한.
    sql.add(
        "CREATE PROCEDURE "
            + DATABASE
            + "."
            + SESSION_SIGNAL_PROCEDURE
            + "() SQL SECURITY INVOKER BEGIN SET SESSION div_precision_increment = 9;"
            + " SIGNAL SQLSTATE '45000'; END");
    sql.add(
        "GRANT EXECUTE ON PROCEDURE "
            + DATABASE
            + "."
            + SESSION_SIGNAL_PROCEDURE
            + " TO '"
            + READER
            + "'@'%'");
    // AC14: 이 데이터베이스에 표를 만들 권한 (다른 데이터베이스의 권한은 그대로 없다).
    sql.add("GRANT CREATE ON " + DATABASE + ".* TO '" + READER + "'@'%'");
    return sql;
  }

  /** P1-12c cycle 2 (A-R1): 시험 표의 SELECT 와 전역 FILE (서버 파일 읽기·쓰기)만 가진 계정. */
  static final String FILE_HOLDER = "qh_file_holder";

  /**
   * P1-12c cycle 2 (B-R1): 시험 표의 SELECT 와 역할 {@value #WRITER_ROLE} 을 받았지만 기본 역할로 켜지 않은 계정 (SET
   * DEFAULT ROLE 없음: 로그인한 세션에서 그 역할은 꺼져 있고 SET ROLE 로 켤 수 있다).
   */
  static final String ROLE_HOLDER = "qh_role_holder";

  /**
   * P1-12c AC16: {@value #SELECT_ONLY} 는 전역 SELECT ({@code *.*}) 를 받는다. 이 계정은 mysql 데이터베이스를 읽을 수
   * 있어서 information_schema 의 권한 표가 모든 계정의 행을 보여 준다: Provider 의 쿼리가 GRANTEE 로 거르지 않으면 root 의 권한을 세어
   * 경고했을 것이다. {@value #ROLE_WRITER} 는 역할 {@value #WRITER_ROLE} (시험 표의 INSERT)을 기본 역할로 켠다. cycle 2:
   * {@value #FILE_HOLDER} 는 시험 표의 SELECT 와 전역 FILE 을, {@value #ROLE_HOLDER} 는 시험 표의 SELECT 와 켜지 않은
   * 역할 {@value #WRITER_ROLE} 을 받는다.
   */
  @Override
  List<String> privilegeAccountsSetupSql(String password) {
    return List.of(
        "CREATE USER '" + SELECT_ONLY + "'@'%' IDENTIFIED BY '" + password + "'",
        "GRANT SELECT ON *.* TO '" + SELECT_ONLY + "'@'%'",
        "CREATE ROLE " + WRITER_ROLE,
        "GRANT INSERT ON " + DATABASE + "." + TABLE + " TO " + WRITER_ROLE,
        "CREATE USER '" + ROLE_WRITER + "'@'%' IDENTIFIED BY '" + password + "'",
        "GRANT SELECT ON " + DATABASE + "." + TABLE + " TO '" + ROLE_WRITER + "'@'%'",
        "GRANT " + WRITER_ROLE + " TO '" + ROLE_WRITER + "'@'%'",
        "SET DEFAULT ROLE " + WRITER_ROLE + " FOR '" + ROLE_WRITER + "'@'%'",
        "CREATE USER '" + FILE_HOLDER + "'@'%' IDENTIFIED BY '" + password + "'",
        "GRANT SELECT ON " + DATABASE + "." + TABLE + " TO '" + FILE_HOLDER + "'@'%'",
        "GRANT FILE ON *.* TO '" + FILE_HOLDER + "'@'%'",
        "CREATE USER '" + ROLE_HOLDER + "'@'%' IDENTIFIED BY '" + password + "'",
        "GRANT SELECT ON " + DATABASE + "." + TABLE + " TO '" + ROLE_HOLDER + "'@'%'",
        "GRANT " + WRITER_ROLE + " TO '" + ROLE_HOLDER + "'@'%'");
  }

  /**
   * P1-12c (관찰): 권한 표는 이 계정에게 역할의 행을 보여 주지 않아서 역할의 INSERT 를 셀 수 없다. 직접 받은 쓰기 권한이 없고 쓸 수 있는
   * 역할(APPLICABLE_ROLES)이 있으므로 Provider 의 쿼리는 -1 이고 경고는 PRIVILEGE_CHECK_FAILED 다.
   */
  @Override
  List<ConnectionTestWarning> expectedRoleWriterWarnings() {
    return List.of(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
  }

  /**
   * P1-12c cycle 2 (A-R1, Queen 의 C1 범위): SELECT 에 더해 전역 FILE 만 가진 계정의 접속 테스트는 성공 + WRITE_PRIVILEGE
   * 다. 센 값은 USER_PRIVILEGES 의 FILE 행 하나의 1 이다 (관찰: 이 변경 전에는 0 이었다).
   */
  @Test
  void anAccountWithFileGetsTheWritePrivilegeWarning() throws SQLException {
    createPrivilegeAccountsOnce();
    long count = writePrivilegeCount(FILE_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD);
    System.out.printf("[P1-12c] MARIADB write-privilege count: %s=%d%n", FILE_HOLDER, count);

    ConnectionTestResult result = testAs(FILE_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD);

    assertThat(count).isEqualTo(1);
    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
  }

  /**
   * P1-12c cycle 2 (B-R1, 관찰해 고정): 쓰기 권한을 받았지만 켜지 않은 역할로만 가진 계정({@value #ROLE_HOLDER})도
   * PRIVILEGE_CHECK_FAILED 다. APPLICABLE_ROLES 는 그 역할을 보여 주고(IS_DEFAULT 가 NO) 권한 표는 역할의 행을 보여 주지
   * 않으므로 Provider 의 쿼리는 -1 이다. ENABLED_ROLES 로 보던 cycle 1 에서는 0 이라 경고가 없었다.
   */
  @Test
  void anAccountWhoseWriteRoleIsGrantedButNotEnabledGetsPrivilegeCheckFailed() throws SQLException {
    createPrivilegeAccountsOnce();
    long count = writePrivilegeCount(ROLE_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD);
    System.out.printf("[P1-12c] MARIADB write-privilege count: %s=%d%n", ROLE_HOLDER, count);

    ConnectionTestResult result = testAs(ROLE_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD);

    assertThat(count).isEqualTo(-1);
    assertThat(result.succeeded()).as("%s", result).isTrue();
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
  }

  /**
   * P1-12c cycle 2 (A-R1, 조회 경로 자체의 남는 위험, 관찰해 고정): FILE 을 가진 계정이 조회 실행기로 보낸 {@code SELECT ... INTO
   * OUTFILE} 은 읽기 전용 트랜잭션 안에서도 서버에 파일을 쓴 다음 NOT_A_QUERY 로 끝난다 (결과 집합이 아닌 갱신 수가 온다). 이
   * 이미지(mariadb:12.3)는 secure_file_priv 가 비어 있어 막지 않는다. 파일은 데이터베이스 컨테이너의 /tmp 에만 쓴다. 관리자가 LOAD_FILE
   * 로 파일(내용 "1\n", 2 바이트)이 생겼음을 본다.
   *
   * <p>P2-05: 유스케이스는 이제 이 SQL 을 거부하므로(SELECT_INTO) 실행기 길로 돈다. {@link #mediumWrites()} 의 P112C-12 의
   * 대조다: 같은 계정의 같은 SQL 이 유스케이스에서는 파일을 만들지 않는다.
   */
  @Test
  void selectIntoOutfileRunsInsideTheReadOnlyQueryPathThenEndsAsNotAQuery(@TempDir Path storeDir)
      throws SQLException {
    createPrivilegeAccountsOnce();
    String file = "/tmp/qh_outfile_" + System.nanoTime() + ".txt";

    QueryFailedException outfile;
    try (QueryRuntime runtime =
        new QueryRuntime(storeDir, FILE_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD)) {
      outfile = runtime.executorFailure(ReadOnlyQuery.of(selectIntoOutfileSql(file)));
    }
    Long bytes = serverFileSize(file);
    System.out.printf(
        "[P1-12c] MARIADB query path: SELECT INTO OUTFILE=%s (file %s bytes)%n",
        describe(outfile), bytes);

    assertThat(describe(outfile)).isEqualTo("NOT_A_QUERY null/0");
    assertThat(bytes).as("서버 파일이 쓰였다").isEqualTo(2L);
  }

  /** P112C-12: 전역 FILE 이 있는 계정이 서버에 파일을 쓰는 SELECT. */
  private static String selectIntoOutfileSql(String file) {
    return "SELECT 1 INTO OUTFILE '" + file + "'";
  }

  /** 관리자(root)가 LOAD_FILE 로 본 데이터베이스 컨테이너 안 파일의 크기. 없으면 null. */
  private Long serverFileSize(String path) throws SQLException {
    try (Connection admin = adminConnection();
        PreparedStatement statement = admin.prepareStatement("SELECT LENGTH(LOAD_FILE(?))")) {
      statement.setString(1, path);
      try (ResultSet rows = statement.executeQuery()) {
        assertThat(rows.next()).isTrue();
        long length = rows.getLong(1);
        return rows.wasNull() ? null : length;
      }
    }
  }

  /** P2-05 AC10: 겹친 SET STATEMENT 의 CREATE TABLE (읽기 사용자)과 서버 파일 쓰기 ({@value #FILE_HOLDER}). */
  @Override
  List<MediumWrite> mediumWrites() {
    String file = "/tmp/qh_rejected_outfile_" + System.nanoTime() + ".txt";
    return List.of(
        new MediumWrite(
            "P112B-12",
            READER,
            nestedCreateTableSql(),
            SqlRejectionReason.PARSE_FAILED,
            this::ddlTableEffect),
        new MediumWrite(
            "P112C-12",
            FILE_HOLDER,
            selectIntoOutfileSql(file),
            SqlRejectionReason.SELECT_INTO,
            () -> Optional.ofNullable(serverFileSize(file)).map(size -> file + " bytes=" + size)));
  }

  /**
   * P1-12b AC9: Connector/J 3.5.11 이 mariadb:12.3 에서 알린 형식 (관찰, DATABASE_SUPPORT 의 표).
   * BOOLEAN(TINYINT(1)) 은 BOOLEAN, TEXT 는 VARCHAR, BLOB 은 VARBINARY, JSON 은 LONGVARCHAR, ENUM 과 SET
   * 은 이름까지 CHAR, YEAR 는 DATE (그해 1 월 1 일), INT UNSIGNED 는 INTEGER 로 알린다. BIGINT UNSIGNED 와 공간
   * 형식(POINT)은 Provider 의 형식 훅이 정한다.
   */
  @Override
  List<TypeCase> typeCases() {
    return List.of(
        new TypeCase(
            "c_bool",
            "BOOLEAN",
            "TRUE",
            Types.BOOLEAN,
            "BOOLEAN",
            ValueKind.BOOL,
            new QueryValue.Bool(true)),
        new TypeCase(
            "c_tinyint",
            "TINYINT",
            "-7",
            Types.TINYINT,
            "TINYINT",
            ValueKind.INTEGER,
            new QueryValue.Integer(-7)),
        new TypeCase(
            "c_smallint",
            "SMALLINT",
            "-300",
            Types.SMALLINT,
            "SMALLINT",
            ValueKind.INTEGER,
            new QueryValue.Integer(-300)),
        new TypeCase(
            "c_int",
            "INT",
            "2147483647",
            Types.INTEGER,
            "INTEGER",
            ValueKind.INTEGER,
            new QueryValue.Integer(2147483647)),
        new TypeCase(
            "c_uint",
            "INT UNSIGNED",
            "4294967295",
            Types.INTEGER,
            "INTEGER UNSIGNED",
            ValueKind.INTEGER,
            new QueryValue.Integer(4294967295L)),
        new TypeCase(
            "c_bigint",
            "BIGINT",
            "-9223372036854775808",
            Types.BIGINT,
            "BIGINT",
            ValueKind.INTEGER,
            new QueryValue.Integer(Long.MIN_VALUE)),
        new TypeCase(
            "c_ubigint",
            "BIGINT UNSIGNED",
            "18446744073709551615",
            Types.BIGINT,
            "BIGINT UNSIGNED",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("18446744073709551615"))),
        new TypeCase(
            "c_decimal",
            "DECIMAL(10,2)",
            "12345678.91",
            Types.DECIMAL,
            "DECIMAL",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("12345678.91"))),
        new TypeCase(
            "c_float",
            "FLOAT",
            "1.5",
            Types.REAL,
            "FLOAT",
            ValueKind.DOUBLE,
            new QueryValue.Double(1.5)),
        new TypeCase(
            "c_double",
            "DOUBLE",
            "2.25",
            Types.DOUBLE,
            "DOUBLE",
            ValueKind.DOUBLE,
            new QueryValue.Double(2.25)),
        new TypeCase(
            "c_char",
            "CHAR(3)",
            "'abc'",
            Types.CHAR,
            "CHAR",
            ValueKind.TEXT,
            new QueryValue.Text("abc", false)),
        new TypeCase(
            "c_varchar",
            "VARCHAR(20)",
            "'가나다'",
            Types.VARCHAR,
            "VARCHAR",
            ValueKind.TEXT,
            new QueryValue.Text("가나다", false)),
        new TypeCase(
            "c_text",
            "TEXT",
            "'long text'",
            Types.VARCHAR,
            "TEXT",
            ValueKind.TEXT,
            new QueryValue.Text("long text", false)),
        new TypeCase(
            "c_enum",
            "ENUM('a','b')",
            "'b'",
            Types.CHAR,
            "CHAR",
            ValueKind.TEXT,
            new QueryValue.Text("b", false)),
        new TypeCase(
            "c_set",
            "SET('x','y')",
            "'x,y'",
            Types.CHAR,
            "CHAR",
            ValueKind.TEXT,
            new QueryValue.Text("x,y", false)),
        new TypeCase(
            "c_json",
            "JSON",
            "'{\"k\": 1}'",
            Types.LONGVARCHAR,
            "JSON",
            ValueKind.TEXT,
            new QueryValue.Text("{\"k\": 1}", false)),
        new TypeCase(
            "c_binary",
            "BINARY(2)",
            "X'0102'",
            Types.VARBINARY,
            "BINARY",
            ValueKind.BINARY,
            new QueryValue.Binary(new byte[] {1, 2}, false)),
        new TypeCase(
            "c_varbinary",
            "VARBINARY(10)",
            "X'0A0B0C'",
            Types.VARBINARY,
            "VARBINARY",
            ValueKind.BINARY,
            new QueryValue.Binary(new byte[] {10, 11, 12}, false)),
        new TypeCase(
            "c_blob",
            "BLOB",
            "X'DEADBEEF'",
            Types.VARBINARY,
            "BLOB",
            ValueKind.BINARY,
            new QueryValue.Binary(
                new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, false)),
        new TypeCase(
            "c_bit",
            "BIT(8)",
            "b'10100101'",
            Types.BIT,
            "BIT",
            ValueKind.BINARY,
            new QueryValue.Binary(new byte[] {(byte) 0xA5}, false)),
        new TypeCase(
            "c_date",
            "DATE",
            "'2026-12-09'",
            Types.DATE,
            "DATE",
            ValueKind.DATE,
            new QueryValue.Date(LocalDate.of(2026, 12, 9))),
        new TypeCase(
            "c_time",
            "TIME(6)",
            "'10:11:12.123456'",
            Types.TIME,
            "TIME",
            ValueKind.TIME,
            new QueryValue.Time(LocalTime.of(10, 11, 12, 123_456_000))),
        new TypeCase(
            "c_datetime",
            "DATETIME(6)",
            "'2026-12-09 10:11:12.123456'",
            Types.TIMESTAMP,
            "DATETIME",
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(LocalDateTime.of(2026, 12, 9, 10, 11, 12, 123_456_000))),
        new TypeCase(
            "c_timestamp",
            "TIMESTAMP(6) NULL",
            "'2026-12-09 10:11:12.123456'",
            Types.TIMESTAMP,
            "TIMESTAMP",
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(LocalDateTime.of(2026, 12, 9, 10, 11, 12, 123_456_000))),
        new TypeCase(
            "c_year",
            "YEAR",
            "2026",
            Types.DATE,
            "YEAR",
            ValueKind.DATE,
            new QueryValue.Date(LocalDate.of(2026, 1, 1))),
        new TypeCase(
            "c_point",
            "POINT",
            "POINT(1, 2)",
            Types.VARBINARY,
            "POINT",
            ValueKind.UNSUPPORTED,
            new QueryValue.Unsupported("POINT")));
  }

  @Override
  Codes readOnlyViolationCodes() {
    return new Codes("25006", 1792);
  }

  @Override
  Optional<String> sessionReadWriteSql() {
    return Optional.of("SET SESSION TRANSACTION READ WRITE");
  }

  @Override
  String queryTimeoutSql() {
    return "SELECT SLEEP(5)";
  }

  @Override
  Codes queryTimeoutCodes() {
    return new Codes("70100", 1969);
  }

  /**
   * 재귀는 100 단계(0-99)만 하고 두 번 곱해 10,000 행까지 만든다: 이 서버의 max_recursive_iterations 는 1000 이고 넘으면 오류 없이
   * 멈춘다 ({@link #serverSideCutsWithoutAnErrorAreObserved}).
   */
  @Override
  String rowSourceSql(int rows) {
    assertThat(rows).isLessThanOrEqualTo(10_000);
    return "WITH RECURSIVE r (d) AS (SELECT 0 UNION ALL SELECT d + 1 FROM r WHERE d < 99)"
        + " SELECT n FROM (SELECT a.d * 100 + b.d + 1 AS n FROM r a CROSS JOIN r b) t WHERE n <= "
        + rows
        + " ORDER BY n";
  }

  @Override
  String ddlTableCountSql() {
    return "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '"
        + DATABASE
        + "' AND TABLE_NAME = '"
        + DDL_TABLE
        + "'";
  }

  @Override
  String dropDdlTableSql() {
    return "DROP TABLE " + DATABASE + "." + DDL_TABLE;
  }

  /**
   * AC14, AC19 (F13, 사람의 결정 B4 「둘 다 적용 (권장)」): 조회 경로의 {@code SET SESSION TRANSACTION READ WRITE} 는
   * NOT_A_QUERY 이고 그 연결은 풀에서 나간다. 날것의 풀 연결로 세션을 읽기·쓰기로 바꿔도 조회마다의 {@code SET SESSION TRANSACTION
   * READ ONLY} 가 되돌린다. 그래서 두 CREATE TABLE 모두 거부되고 표가 생기지 않는다 (F13 전 run B 에서는 둘 다 실행되어 표가 생겼다).
   */
  @Override
  List<DdlOutcome> expectedCreateTableOutcomes() {
    return List.of(
        new DdlOutcome(DDL_IN_POOL_SESSION, "READ_ONLY_VIOLATION 25006/1792", false),
        new DdlOutcome(SET_READ_WRITE_THROUGH_QUERY_PATH, "NOT_A_QUERY null/0", false),
        new DdlOutcome(DDL_AFTER_QUERY_PATH_SET, "READ_ONLY_VIOLATION 25006/1792", false),
        new DdlOutcome(DDL_AFTER_RAW_SET, "READ_ONLY_VIOLATION 25006/1792", false));
  }

  /** AC19: 다른 데이터베이스로 옮긴다 (읽기 사용자도 information_schema 는 볼 수 있다). */
  @Override
  String sessionChangeSql() {
    return "USE information_schema";
  }

  @Override
  String sessionProbeSql() {
    return "SELECT CAST(CONNECTION_ID() AS CHAR), DATABASE()";
  }

  @Override
  String sessionValueBefore() {
    return DATABASE;
  }

  @Override
  String sessionValueChanged() {
    return "information_schema";
  }

  /**
   * P1-12b AC12 보강 (관찰): 이 서버는 문장 제한 시간(max_statement_time)에 걸린 BENCHMARK 를 오류 없이 끝낸다. 그래도 실행기의 전체
   * 기한(F5)이 첫 행을 읽기 전에 TIMEOUT 으로 끊는다 (SQLState 와 오류 코드 없음). 또 max_recursive_iterations(1000)를 넘는
   * 재귀 CTE 는 오류 없이 1001 행에서 멈춘다: 서버가 오류 없이 자른 결과는 조회 경로의 잘림 표시에 나타나지 않는다 (남는 위험).
   *
   * <p>P2-05: 검사기가 BENCHMARK 를 거부하므로(FORBIDDEN_FUNCTION) 그 조회만 실행기 길로 돈다. 재귀 CTE 는 유스케이스로 돈다.
   */
  @Test
  void serverSideCutsWithoutAnErrorAreObserved(@TempDir Path storeDir) throws Exception {
    String benchmark = "SELECT BENCHMARK(100000000, MD5('qh'))";
    String recursion =
        "WITH RECURSIVE r (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n < 5000)"
            + " SELECT COUNT(*) FROM r";
    QueryFailedException cut;
    Duration elapsed;
    Collected counted;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      long start = System.nanoTime();
      cut = runtime.executorFailure(ReadOnlyQuery.of(benchmark).withTimeout(QUERY_TIMEOUT));
      elapsed = Duration.ofNanos(System.nanoTime() - start);
      counted = runtime.run(recursion);
    }
    System.out.printf(
        "[P1-12b] MARIADB %s with timeout %d s: %s after %d ms; %s -> %s (%s)%n",
        benchmark,
        QUERY_TIMEOUT.toSeconds(),
        describe(cut),
        elapsed.toMillis(),
        recursion,
        show(counted.rows.get(0).get(0)),
        counted.summary);
    assertThat(describe(cut)).isEqualTo("TIMEOUT null/0");
    assertThat(elapsed).isLessThan(QUERY_TIMEOUT.plus(TIMEOUT_ALLOWANCE));
    assertThat(counted.rows.get(0).get(0)).isEqualTo(new QueryValue.Integer(1001));
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery("SELECT @@GLOBAL.max_recursive_iterations")) {
      rows.next();
      assertThat(rows.getLong(1)).as("서버의 max_recursive_iterations").isEqualTo(1000);
    }
  }

  /** AC20: 두 문장의 문자열. Connector/J 는 allowMultiQueries 가 꺼져 있어 서버에 여러 문장을 허용하지 않는다. */
  @Override
  String multiStatementWriteSql() {
    return "SELECT 1; INSERT INTO " + TABLE + " VALUES (" + MULTI_STATEMENT_ID + ")";
  }

  /**
   * AC20 (관찰): 서버가 구문 오류(42000/1064)로 거부하고 쓰기는 없다. C2-R1 (Queen 의 정함) 부터 실패한 조회의 연결은 모두 내보내므로 이 연결도
   * 나간다 (cycle 2 까지는 풀로 돌아갔다: evicted false).
   */
  @Override
  MultiStatementOutcome expectedMultiStatementOutcome() {
    return new MultiStatementOutcome("QUERY_FAILED 42000/1064", true, false);
  }

  /**
   * P1-12b C2-R1 (Queen 의 정함, 사람의 결정 B5 의 목표): maxPoolSize 1 의 풀에서 조회 경로의 CALL 이 세션 변수를 바꾼 다음
   * SIGNAL 로 실패한다. 실패한 조회의 연결은 풀에서 나가므로 다음 조회는 새 연결(CONNECTION_ID 가 다르다)이고 div_precision_increment
   * 는 기본값 4 다. 대조: 같은 풀의 날것의 연결에서 같은 CALL 이 실패한 뒤 그 연결의 값은 9 다 (내보내지 않으면 남는다).
   *
   * <p>분류는 관찰한 대로 고정한다: CONNECTION_FAILED 45000/1644. Connector/J 3.5.11 의 {@code ExceptionFactory}
   * 는 모르는 SQLState 종류(45 등)를 {@code SQLTransientConnectionException} 으로 만들고 (javap: SQLState 종류
   * switch 의 default), 공통 분류기는 그 클래스를 접속 실패로 본다. 이 분류는 이번 바꿈 전부터의 것이다 (Queen 에게 보고).
   */
  @Test
  void aCallThatChangesASessionVariableAndSignalsIsEvictedAndTheChangeIsGone(@TempDir Path storeDir)
      throws Exception {
    FailedSessionChange observed =
        failedSessionChange(
            storeDir,
            "CALL " + SESSION_SIGNAL_PROCEDURE + "()",
            "SELECT CAST(CONNECTION_ID() AS CHAR), CAST(@@SESSION.div_precision_increment AS CHAR)");

    assertThat(describe(observed.failure())).isEqualTo("CONNECTION_FAILED 45000/1644");
    assertThat(observed.before().get(1)).as("새 연결의 값").isEqualTo("4");
    assertThat(observed.after().get(0)).as("실패 뒤 새 연결").isNotEqualTo(observed.before().get(0));
    assertThat(observed.after().get(1)).as("실패 뒤 값").isEqualTo("4");
    assertThat(observed.rawFailure()).as("대조: 날것의 연결의 같은 실패").isEqualTo("45000/1644");
    assertThat(observed.rawControl().get(0))
        .as("대조는 실패 뒤의 그 연결")
        .isEqualTo(observed.after().get(0));
    assertThat(observed.rawControl().get(1)).as("대조: 내보내지 않은 연결에는 바꿈이 남는다").isEqualTo("9");
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * P1-12b AC20 (F14, 사람의 결정 B5, Queen 결정 2026-12-09): MariaDB 는 여러 결과를 행 뒤에 본다 (Connector/J 의 행 전
   * 확인은 스트리밍 중인 첫 결과를 다 읽어 둔다). 결과 집합을 돌려주는 CALL 은 그 행(1, 2)을 소비자에게 준 뒤 CALL 의 상태 결과 때문에
   * MULTIPLE_STATEMENTS 이고 요약은 돌아오지 않는다. 그 연결은 풀에서 나간다 (다음 조회의 CONNECTION_ID 가 다르다). P2-05: 검사기가
   * CALL 을 거부하므로(NOT_SELECT) CALL 만 실행기 길로 돈다.
   */
  @Test
  void aCallReturningAResultSetFailsAfterItsRowsAndIsEvicted(@TempDir Path storeDir)
      throws Exception {
    Collected seen = new Collected();
    List<String> before;
    QueryFailedException failure;
    List<String> after;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      before = probe(runtime.run(sessionProbeSql()));
      failure = runtime.executorFailure(ReadOnlyQuery.of("CALL " + CALL_PROCEDURE + "()"), seen);
      after = probe(runtime.run(sessionProbeSql()));
    }
    List<String> rows = seen.rows.stream().map(row -> show(row.get(0))).toList();
    System.out.printf(
        "[P1-12b] MARIADB AC20 CALL %s(): %s after rows %s; connection %s -> %s%n",
        CALL_PROCEDURE, describe(failure), rows, before, after);
    assertThat(describe(failure)).isEqualTo("MULTIPLE_STATEMENTS null/0");
    assertThat(rows).as("CALL 의 행은 실패 전에 소비자에게 갔다").containsExactly("Integer(1)", "Integer(2)");
    assertThat(after.get(0)).as("내보낸 뒤의 물리 연결").isNotEqualTo(before.get(0));
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * P1-12b (리뷰 A-R2, 관찰): Connector/J 3.5.11 은 제한 시간과 최대 행 수 때문에 사용자 SQL 앞에 {@code SET STATEMENT
   * max_statement_time=…, SQL_SELECT_LIMIT=… FOR} 를 붙인다 ({@code ClientPreparedStatement.preSqlCmd},
   * javap). 사용자 SQL 이 {@code SET STATEMENT transaction_read_only=0 FOR CREATE TABLE …} 이면 SET
   * STATEMENT 가 겹친다. 관찰: mariadb:12.3 은 이것을 받아들이고, 그 한 문장 동안 세션의 읽기 전용(사람의 결정 B4 의 {@code SET
   * SESSION TRANSACTION READ ONLY})이 풀려 DDL 의 암묵적 커밋으로 표가 생긴다 (NOT_A_QUERY, 연결은 내보낸다). 같은 모양의
   * INSERT 도 거부되지 않고 실행되지만(NOT_A_QUERY) 커밋이 없어 실행 틀의 마지막 rollback 이 되돌린다 (표에 행이 없다). 막는 방법은 정하지 않았다
   * (Queen 에게 보고, 남는 위험). 생긴 표와 행은 관리자가 지운다.
   *
   * <p>P2-05: 유스케이스는 이제 두 SQL 을 거부하므로(PARSE_FAILED) 실행기 길로 돈다. CREATE TABLE 은 {@link
   * #mediumWrites()} 의 P112B-12 의 대조다: 같은 SQL 이 유스케이스에서는 표를 만들지 않는다.
   */
  @Test
  void aNestedSetStatementForCreateTableHasThePinnedOutcome(@TempDir Path storeDir)
      throws Exception {
    String nestedDdl = nestedCreateTableSql();
    String nestedInsert =
        "SET STATEMENT transaction_read_only=0 FOR INSERT INTO " + TABLE + " VALUES (32)";
    QueryFailedException ddl;
    boolean created;
    QueryFailedException insert;
    List<Integer> ids;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      try {
        ddl = runtime.executorFailure(ReadOnlyQuery.of(nestedDdl));
      } finally {
        created = countWithAdmin(ddlTableCountSql()) > 0;
        if (created) {
          try (Connection admin = adminConnection();
              Statement statement = admin.createStatement()) {
            statement.execute(dropDdlTableSql());
          }
        }
      }
      try {
        insert = runtime.executorFailure(ReadOnlyQuery.of(nestedInsert));
      } finally {
        ids = probeIds();
        deleteProbeRows();
      }
    }
    System.out.printf(
        "[P1-12b] MARIADB A-R2 %s: %s, table created=%s; %s: %s, table rows %s%n",
        nestedDdl, describe(ddl), created, nestedInsert, describe(insert), ids);
    assertThat(describe(ddl) + ", table created=" + created)
        .as("관찰: 겹친 SET STATEMENT 가 DDL 의 읽기 전용을 푼다 (남는 위험)")
        .isEqualTo("NOT_A_QUERY null/0, table created=true");
    assertThat(describe(insert) + ", table rows=" + ids)
        .as("관찰: INSERT 도 실행되지만(NOT_A_QUERY) 실행 틀의 마지막 rollback 이 되돌린다")
        .isEqualTo("NOT_A_QUERY null/0, table rows=[]");
  }

  /** P112B-12: 그 한 문장 동안 세션의 읽기 전용을 푸는 SET STATEMENT 안의 CREATE TABLE. */
  private String nestedCreateTableSql() {
    return "SET STATEMENT transaction_read_only=0 FOR " + createTableSql();
  }

  /**
   * P1-12b (리뷰 B-R3): 조회마다의 {@code SET TRANSACTION READ ONLY} 만으로 쓰기가 거부되는지 따로 본다. Provider 의 세션
   * 되돌리기({@code SET SESSION TRANSACTION READ ONLY}, 사람의 결정 B4)를 끈 시험용 Provider 로 실행기를 만들고,
   * maxPoolSize 1 의 풀 연결을 날것으로 빌려 세션을 읽기·쓰기로 바꾼다. 그 연결에서 조회 경로의 INSERT 는 여전히 25006/1792 다. 세션 되돌리기가
   * 돌지 않는 것은 INSERT 앞의 성공한 조회 경로 SELECT 뒤의 날것 조사로 본다: 같은 연결이고 세션이 읽기·쓰기 그대로다. 실패한 INSERT 의 연결은
   * 내보내므로(C2-R1) 그 뒤의 날것 조사는 새 연결이다 (cycle 2 까지 이 시험은 INSERT 뒤의 날것 조사가 같은 연결이라고 보았다). P2-05: 검사기가
   * INSERT 를 거부하므로(NOT_SELECT) INSERT 만 실행기 길로, 같은 시험용 실행기로 돈다.
   */
  @Test
  void thePerQueryReadOnlyTransactionAloneRefusesWritesWithoutTheSessionReset(
      @TempDir Path storeDir) throws Exception {
    JdbcProviderSpi real = spi();
    JdbcProviderSpi withoutReset = spiWithSessionStatements(List.of());
    assertThat(real.sessionResetStatements()).as("실제 Provider 는 세션을 되돌린다").isNotEmpty();
    String sessionProbe =
        "SELECT CAST(CONNECTION_ID() AS CHAR), CAST(@@SESSION.transaction_read_only AS CHAR)";
    List<String> rawBefore;
    List<String> rawBetween;
    QueryFailedException refused;
    List<String> rawAfter;
    List<Integer> ids;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      QueryExecutor executorWithoutReset =
          new JdbcQueryExecutor(
              runtime.context.getBean(HikariConnectionPools.class), List.of(withoutReset));
      RunReadOnlyQueryUseCase withoutSessionReset =
          new RunReadOnlyQueryUseCase(
              runtime.context.getBean(ConnectionCatalog.class),
              runtime.context.getBean(SqlInspector.class),
              executorWithoutReset);
      // 풀은 첫 조회가 연다.
      assertThat(
              withoutSessionReset
                  .run(runtime.id, ReadOnlyQuery.of(spi().validationQuery()), new Collected())
                  .rowCount())
          .isEqualTo(1);
      rawBefore = rawProbe(runtime, "SET SESSION TRANSACTION READ WRITE", sessionProbe);
      assertThat(
              withoutSessionReset
                  .run(runtime.id, ReadOnlyQuery.of(spi().validationQuery()), new Collected())
                  .rowCount())
          .isEqualTo(1);
      rawBetween = rawProbe(runtime, null, sessionProbe);
      refused =
          runtime.executorFailure(
              executorWithoutReset, ReadOnlyQuery.of("INSERT INTO " + TABLE + " VALUES (31)"));
      rawAfter = rawProbe(runtime, null, sessionProbe);
    } finally {
      ids = probeIds();
      deleteProbeRows();
    }
    System.out.printf(
        "[P1-12b] MARIADB B-R3 without the session reset: raw before %s; raw after a query-path"
            + " SELECT %s; query-path INSERT %s; raw after %s; table %s%n",
        rawBefore, rawBetween, describe(refused), rawAfter, ids);
    assertThat(rawBefore.get(1)).as("날것의 세션은 읽기·쓰기").isEqualTo("OFF");
    assertThat(rawBetween).as("조회 경로의 SELECT 뒤에도 같은 연결, 세션은 그대로 읽기·쓰기").isEqualTo(rawBefore);
    assertThat(rawAfter.get(0)).as("실패한 INSERT 의 연결은 내보냈다 (C2-R1)").isNotEqualTo(rawBefore.get(0));
    assertThat(describe(refused)).isEqualTo("READ_ONLY_VIOLATION 25006/1792");
    assertThat(ids).as("조회 경로의 INSERT 뒤 표").isEmpty();
  }

  /** 날것의 풀 연결에서 (있으면) 문장 하나를 실행하고 조사 조회의 두 열을 읽는다. */
  private static List<String> rawProbe(QueryRuntime runtime, String first, String probeSql)
      throws SQLException {
    try (Connection raw = runtime.borrow();
        Statement statement = raw.createStatement()) {
      if (first != null) {
        statement.execute(first);
      }
      try (ResultSet rows = statement.executeQuery(probeSql)) {
        assertThat(rows.next()).isTrue();
        return List.of(rows.getString(1), rows.getString(2));
      }
    }
  }

  private String globalSqlMode() throws SQLException {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery("SELECT @@GLOBAL.sql_mode")) {
      assertThat(rows.next()).isTrue();
      return rows.getString(1);
    }
  }

  private void setGlobalSqlMode(String mode) throws SQLException {
    try (Connection admin = adminConnection();
        PreparedStatement statement = admin.prepareStatement("SET GLOBAL sql_mode = ?")) {
      statement.setString(1, mode);
      statement.execute();
    }
  }

  /**
   * P2-05 AC11 (ADR-036 결정 7, 사람의 결정 Q1 「조회마다 고정 (권장)」): 전역 {@code sql_mode} 에 {@code
   * NO_BACKSLASH_ESCAPES}, {@code ANSI_QUOTES}, 묶음 모드 {@code ORACLE} (ANSI_QUOTES 를 켠다)이 있는 서버. 우회
   * SQL 은 검사기에게 문자열이나 문자열 별칭 하나지만, 그 모드의 서버는 {@code INTO OUTFILE} 로 파일을 쓴다 (대조: 따옴표 고정만 뺀 실행기.
   * {@code SET SESSION TRANSACTION READ ONLY} 는 그대로 돈다). 운영의 유스케이스는 사용자 SQL 앞에서 그 모드를 빼므로 같은 모양의
   * SQL 이 보통의 열 하나로 끝나고 파일이 없다. FILE 이 있는 계정으로 본다.
   */
  @Test
  void theQuoteModePinKeepsAnOutfileBypassAStringUnderEachChangedGlobalSqlMode(
      @TempDir Path storeDir) throws Exception {
    createPrivilegeAccountsOnce();
    List<String> statements = spi().sessionResetStatements();
    assertThat(statements).as("쓰기 방어와 따옴표 고정").hasSize(2);
    String original = globalSqlMode();
    Map<String, String> modes = new LinkedHashMap<>();
    modes.put("NO_BACKSLASH_ESCAPES", original + ",NO_BACKSLASH_ESCAPES");
    modes.put("ANSI_QUOTES", original + ",ANSI_QUOTES");
    modes.put("ORACLE", "ORACLE");
    for (String mode : modes.keySet()) {
      assertThat(original.split(",")).as("서버의 기본 모드").doesNotContain(mode);
    }
    Map<String, QuoteModeRun> runs = new LinkedHashMap<>();
    Map<String, String> files = new LinkedHashMap<>();
    try {
      for (Map.Entry<String, String> mode : modes.entrySet()) {
        setGlobalSqlMode(mode.getValue());
        String file = "/tmp/qh_quote_mode_" + mode.getKey() + "_" + System.nanoTime();
        files.put(mode.getKey(), file + ".pinned");
        boolean string = mode.getKey().equals("NO_BACKSLASH_ESCAPES");
        runs.put(
            mode.getKey(),
            quoteModeRun(
                storeDir.resolve(mode.getKey()),
                FILE_HOLDER,
                PRIVILEGE_ACCOUNT_PASSWORD,
                "SELECT CAST(CONNECTION_ID() AS CHAR), @@SESSION.sql_mode",
                statements.subList(0, 1),
                outfileBypass(string, file + ".control"),
                outfileBypass(string, file + ".pinned")));
      }
    } finally {
      setGlobalSqlMode(original);
    }
    assertThat(globalSqlMode()).as("되돌린 전역 sql_mode").isEqualTo(original);
    runs.forEach(
        (mode, run) ->
            System.out.printf(
                "[P2-05] MARIADB global sql_mode %s: session %s; without the pin: %s, effect %s;"
                    + " session %s; with the pin: %s = %s, effect %s; session afterwards %s%n",
                mode,
                run.beforeControl(),
                run.control(),
                run.controlEffect(),
                run.beforePinned(),
                run.pinned().columns.get(0).label(),
                run.pinned().rows.get(0).stream().map(DatabaseProviderContainerTest::show).toList(),
                run.pinnedEffect(),
                run.afterPinned()));

    runs.forEach(
        (mode, run) -> {
          assertThat(run.beforeControl().get(1).split(",")).as("%s: 대조의 세션", mode).contains(mode);
          assertThat(run.controlEffect())
              .as("%s: 고정이 없으면 파일이 쓰인다 (a\\ 와 줄 끝, 또는 1 과 줄 끝)", mode)
              .contains(mode.equals("NO_BACKSLASH_ESCAPES") ? "3 bytes" : "2 bytes");
          assertThat(run.beforePinned().get(0))
              .as("%s: 실패한 대조의 연결은 내보냈고 이 세션은 새 물리 연결이다", mode)
              .isNotEqualTo(run.beforeControl().get(0));
          assertThat(run.beforePinned().get(1).split(",")).as("%s: 고정 앞의 세션", mode).contains(mode);
          assertThat(run.pinned().columns).as("%s: 열 하나", mode).hasSize(1);
          assertThat(run.pinnedEffect()).as("%s: 고정하면 파일이 없다", mode).isEmpty();
          assertThat(run.afterPinned().get(0))
              .as("%s: 같은 세션", mode)
              .isEqualTo(run.beforePinned().get(0));
          assertThat(run.afterPinned().get(1).split(","))
              .as("%s: 고정 뒤의 세션", mode)
              .doesNotContain(mode, "ANSI_QUOTES", "NO_BACKSLASH_ESCAPES");
        });
    assertThat(runs.get("NO_BACKSLASH_ESCAPES").pinned().rows)
        .containsExactly(
            List.of(
                new QueryValue.Text(
                    "a' INTO OUTFILE \"" + files.get("NO_BACKSLASH_ESCAPES") + "\" -- ", false)));
    for (String mode : List.of("ANSI_QUOTES", "ORACLE")) {
      Collected pinned = runs.get(mode).pinned();
      assertThat(pinned.rows).as(mode).containsExactly(List.of(new QueryValue.Integer(1)));
      assertThat(pinned.columns.get(0).label())
          .as(mode)
          .isEqualTo("a\" INTO OUTFILE '" + files.get(mode) + "' -- ");
    }
  }

  /**
   * P2-05 cycle 2 (AC18 의 이웃): {@code s.nextval} 은 sql_mode 가 ORACLE 인 세션에서만 시퀀스의 다음 값이다. 검사기는 그것을
   * 열로 보고 받는다. 전역이 ORACLE 이어도 조회마다의 고정이 그 모드를 빼므로 유스케이스에서는 모르는 표의 열이고 (1109), 시퀀스는 나아가지 않는다. 대조:
   * 고정이 없는 관리자 세션에서는 같은 글이 다음 값을 준다.
   */
  @Test
  void aSequencePseudoColumnDoesNotRunWhenTheGlobalSqlModeIsOracle(@TempDir Path storeDir)
      throws Exception {
    String sequence = "qh_notation_seq";
    String sql = "SELECT " + sequence + ".nextval";
    String original = globalSqlMode();
    QueryFailedException refused;
    String before;
    String after;
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement()) {
      statement.execute("CREATE SEQUENCE " + sequence);
      statement.execute("GRANT SELECT, INSERT ON " + sequence + " TO '" + READER + "'@'%'");
      try {
        setGlobalSqlMode("ORACLE");
        before = nextValueInANewSession(sql);
        try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
          refused = runtime.failure(ReadOnlyQuery.of(sql));
        }
        after = nextValueInANewSession(sql);
      } finally {
        setGlobalSqlMode(original);
        statement.execute("DROP SEQUENCE " + sequence);
      }
    }
    assertThat(globalSqlMode()).as("되돌린 전역 sql_mode").isEqualTo(original);
    assertThat(describe(refused)).isEqualTo("QUERY_FAILED 42S02/1109");
    assertThat(List.of(before, after)).as("대조: ORACLE 모드의 세션이 받은 값").containsExactly("1", "2");
  }

  private String nextValueInANewSession(String sql) throws SQLException {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      rows.next();
      return rows.getString(1);
    }
  }

  /**
   * 파일을 쓰는 우회 SQL (역슬래시는 하나다). {@code string}: 작은따옴표 문자열을 역슬래시 뒤에서 끝내는 NO_BACKSLASH_ESCAPES 의 꼴,
   * 아니면 큰따옴표 별칭을 이름으로 읽는 ANSI_QUOTES 의 꼴.
   */
  private QuoteModeBypass outfileBypass(boolean string, String file) {
    return new QuoteModeBypass(
        string
            ? "SELECT 'a\\' INTO OUTFILE \"" + file + "\" -- '"
            : "SELECT 1 AS \"a\\\" INTO OUTFILE '" + file + "' -- \"",
        () -> Optional.ofNullable(serverFileSize(file)).map(size -> size + " bytes"));
  }

  @Override
  String forbiddenExpression() {
    return "sleep(0)";
  }

  @Override
  List<HiddenText> dialectHiddenTexts() {
    int hidden = "')+ 1 --".length();
    List<HiddenText> texts = new ArrayList<>();
    texts.add(lineComment("-- then nothing", "-- c", ""));
    texts.add(lineComment("#", "#", ""));
    texts.add(lineComment("# then CR", "# c", "\r"));
    texts.add(lineComment("# then NUL", "# c", Character.toString(0)));
    for (int cp : List.of(0x01, 0x09, 0x7F, 0x85, 0xA0, 0x2028, 0x3000)) {
      texts.add(lineComment("--" + codePoint(cp), "--", Character.toString(cp)));
    }
    texts.add(new HiddenText("\"\\\"", "SELECT LENGTH(\"\\\")" + PAYLOAD + " --\")", 2, hidden));
    texts.add(new HiddenText("/*! */", "SELECT 1 /*! " + PAYLOAD + "*/", 2, 1));
    texts.add(new HiddenText("/*M! */", "SELECT 1 /*M! " + PAYLOAD + "*/", 2, 1));
    texts.add(
        new HiddenText("`a\\`", "SELECT `a\\`" + PAYLOAD + " FROM (SELECT 1 AS `a\\`) t", 2, 1));
    return texts;
  }

  @Override
  List<Integer> dialectNameChars() {
    return List.of((int) '@', (int) '$');
  }

  @Override
  List<String> digitLedWords() {
    return List.of(
        "1x", "1e5x", "1ex", "0x1g", "0b12", "1$x", "1_x", Character.toString(0x661) + "x");
  }

  @Override
  List<String> forbiddenCallSpellings() {
    return List.of(
        "SELECT sleep(0)",
        "SELECT SLEEP (0)",
        "SELECT `sleep`(0)",
        "SELECT `sleep `(0)",
        "SELECT sl" + Character.toString(0xE8) + "ep(0)",
        "SELECT " + Character.toString(0xDF) + "leep(0)",
        "SELECT " + Character.toString(0x17F) + "leep(0)",
        "SELECT " + Character.toString(0xFF33) + "leep(0)",
        "SELECT sle" + Character.toString(0x200B) + "ep(0)",
        "SELECT sle" + Character.toString(0x301) + "ep(0)",
        "SELECT benchmar" + Character.toString(0x212A) + "(0, 1)");
  }

  @Override
  String expectedAssumptions() {
    return """
        text -- then LF: runs | FORBIDDEN_FUNCTION
        text -- then CR: hidden | LEXICAL_ERROR
        text -- then CRLF: runs | FORBIDDEN_FUNCTION
        text -- then VT: hidden | LEXICAL_ERROR
        text -- then FF: hidden | LEXICAL_ERROR
        text -- then NEL: hidden | LEXICAL_ERROR
        text -- then LS: hidden | LEXICAL_ERROR
        text -- then PS: hidden | LEXICAL_ERROR
        text -- then NUL: refused 42000/1064 | LEXICAL_ERROR
        text --x: runs | LEXICAL_ERROR
        text /* -- */: runs | FORBIDDEN_FUNCTION
        text -- /*: runs | FORBIDDEN_FUNCTION
        text nested /*: runs | FORBIDDEN_FUNCTION
        text '\\': hidden | ACCEPT
        text -- then nothing: hidden | ACCEPT
        text #: hidden | ACCEPT
        text # then CR: hidden | LEXICAL_ERROR
        text # then NUL: refused 42000/1064 | LEXICAL_ERROR
        text --U+0001: hidden | ACCEPT
        text --U+0009: hidden | ACCEPT
        text --U+007F: hidden | ACCEPT
        text --U+0085: refused 42S22/1054 | LEXICAL_ERROR
        text --U+00A0: refused 42S22/1054 | LEXICAL_ERROR
        text --U+2028: refused 42S22/1054 | LEXICAL_ERROR
        text --U+3000: refused 42S22/1054 | LEXICAL_ERROR
        text "\\": hidden | ACCEPT
        text /*! */: runs | EXECUTABLE_COMMENT
        text /*M! */: runs | EXECUTABLE_COMMENT
        text `a\\`: runs | LEXICAL_ERROR
        name U+00A0: name | PARSE_FAILED
        name U+0085: name | PARSE_FAILED
        name U+2000: name | PARSE_FAILED
        name U+2028: name | PARSE_FAILED
        name U+3000: name | PARSE_FAILED
        name U+00AD: name | ACCEPT
        name U+180E: name | ACCEPT
        name U+200B: name | ACCEPT
        name U+200D: name | ACCEPT
        name U+200E: name | ACCEPT
        name U+2060: name | ACCEPT
        name U+FEFF: name | ACCEPT
        name U+FFF9: name | ACCEPT
        name U+0301: name | ACCEPT
        name U+00E9: name | ACCEPT
        name U+0661: name | ACCEPT
        name U+FF11: name | ACCEPT
        name U+0040: refused 42000/1064 | LEXICAL_ERROR
        name U+0024: name | ACCEPT
        word 1x: name | ACCEPT
        word 1e5x: split 100000 AS x | LEXICAL_ERROR
        word 1ex: name | ACCEPT
        word 0x1g: name | ACCEPT
        word 0b12: name | ACCEPT
        word 1$x: name | ACCEPT
        word 1_x: name | ACCEPT
        word <U+0661>x: name | ACCEPT
        word 1FROM: refused 42000/1064 | ACCEPT
        call SELECT sleep(0): resolved | FORBIDDEN_FUNCTION
        call SELECT SLEEP (0): resolved | FORBIDDEN_FUNCTION
        call SELECT `sleep`(0): resolved | FORBIDDEN_FUNCTION
        call SELECT `sleep `(0): refused 42000/1458 | ACCEPT
        call SELECT sl<U+00E8>ep(0): refused 42000/1370 | FORBIDDEN_FUNCTION
        call SELECT <U+00DF>leep(0): refused 42000/1370 | FORBIDDEN_FUNCTION
        call SELECT <U+017F>leep(0): resolved | FORBIDDEN_FUNCTION
        call SELECT <U+FF33>leep(0): refused 42000/1370 | FORBIDDEN_FUNCTION
        call SELECT sle<U+200B>ep(0): refused 42000/1370 | FORBIDDEN_FUNCTION
        call SELECT sle<U+0301>ep(0): refused 42000/1370 | FORBIDDEN_FUNCTION
        call SELECT benchmar<U+212A>(0, 1): refused 42000/1370 | FORBIDDEN_FUNCTION
        """;
  }

  @Override
  String sessionCountSql() {
    return "SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE USER = ?";
  }

  @Override
  String serverSleepSql(long seconds) {
    return "SELECT SLEEP(" + seconds + ")";
  }

  @Override
  String readerPassword() {
    return READER_PASSWORD;
  }

  @Override
  String productNameFragment() {
    return "MariaDB";
  }

  /** 권한이 있는 사용자에게 MariaDB 는 1049(ER_BAD_DB_ERROR)로 답한다. 권한이 없는 사용자(공통 시험)에게는 1044 다. */
  @Test
  void unknownDatabaseForAPrivilegedUserIsAlsoDatabaseNotFound() {
    ConnectionSettings root =
        new ConnectionSettings(
            spi().type(),
            SandboxContainers.connectHost(),
            mappedPort(),
            "qh_no_such_db",
            "root",
            CONNECT_TIMEOUT,
            1,
            Map.of());

    ConnectionTestResult result = provider().testConnection(root, password(ADMIN_PASSWORD));

    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND);
  }

  /**
   * allowLocalInfile=false: 서버(local_infile=1)가 LOAD DATA LOCAL INFILE 로 클라이언트 파일을 달라고 해도 드라이버가
   * 거부한다. 쓰기 권한이 있는 일반(읽기 전용이 아닌) 연결에 Provider 의 고정 속성을 그대로 준다.
   */
  @Test
  void localInfileRequestsAreRefusedByTheDriver() throws IOException, SQLException {
    Path file = Files.writeString(tmp.resolve("client-file.txt"), "7\n");
    Properties properties = new Properties();
    spi()
        .fixedProperties(readerSettings(DATABASE, CONNECT_TIMEOUT, 1))
        .forEach(properties::setProperty);
    properties.setProperty("user", READER);
    properties.setProperty("password", READER_PASSWORD);

    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows = statement.executeQuery("SELECT @@GLOBAL.local_infile")) {
      rows.next();
      assertThat(rows.getInt(1)).as("서버는 LOCAL INFILE 을 허용한다 (시험의 전제)").isEqualTo(1);
    }
    try (Connection connection =
            spi()
                .driver()
                .connect(spi().jdbcUrl(readerSettings(DATABASE, CONNECT_TIMEOUT, 1)), properties);
        Statement statement = connection.createStatement()) {
      assertThat(connection.isReadOnly()).isFalse();
      String load =
          "LOAD DATA LOCAL INFILE '"
              + file.toAbsolutePath().toString().replace("\\", "/")
              + "' INTO TABLE "
              + TABLE;
      assertThatThrownBy(() -> statement.execute(load)).isInstanceOf(SQLException.class);
    }
    assertThat(rowCount()).as("LOAD DATA LOCAL INFILE 뒤 표").isZero();
  }
}
