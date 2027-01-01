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
import com.queryhub.domain.connection.ConnectionTestWarning;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

  /** P1-12f: 샌드박스 이름, 라벨, 한도, 포트 바인딩, 바인딩 충돌 때 다시 띄우기 ({@link SandboxContainers}). */
  private static final SandboxContainers.Sandbox SANDBOX =
      SandboxContainers.sandbox("oracle", PORT);

  @Container
  static final OracleContainer ORACLE =
      new OracleContainer(DockerImageName.parse("gvenzl/oracle-free:23-slim")) {
        @Override
        protected void doStart() {
          SANDBOX.start(super::doStart);
        }
      }.withPassword(ADMIN_PASSWORD)
          .withImagePullPolicy(ImagePolicies.pullOnlyOnCi())
          .withCreateContainerCmdModifier(SANDBOX.modifier())
          // P1-12f (Queen 의 결정): 원격 데몬에서 2 GiB/CPU 2 개 한도로 기동이 3분 48초 걸렸다(5 분 제한에 72 초 여유).
          // 바쁜 서버에서도 넘지 않도록 8 분으로 늘린다. integrationTest 태스크 제한(13 분, build.gradle)도 함께 늘렸다.
          .withStartupTimeout(Duration.ofMinutes(8));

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
        .connect(
            "jdbc:oracle:thin:@//"
                + SandboxContainers.connectHost()
                + ":"
                + mappedPort()
                + "/"
                + SERVICE,
            properties);
  }

  @Override
  List<String> readerSetupSql(String readerPassword) {
    List<String> sql = new ArrayList<>();
    sql.add(
        "CREATE PROFILE "
            + PROFILE
            + " LIMIT FAILED_LOGIN_ATTEMPTS UNLIMITED PASSWORD_LOCK_TIME UNLIMITED");
    sql.add(
        "CREATE USER " + READER + " IDENTIFIED BY \"" + readerPassword + "\" PROFILE " + PROFILE);
    sql.add("GRANT CREATE SESSION TO " + READER);
    sql.add("CREATE TABLE " + TABLE + " (id NUMBER(10))");
    sql.add("CREATE PUBLIC SYNONYM " + TABLE + " FOR " + ADMIN + "." + TABLE);
    sql.add("GRANT SELECT, INSERT, UPDATE, DELETE ON " + TABLE + " TO " + READER);
    // P1-12b AC9: JSON 열은 ASSM 표 공간(USERS)이 필요하다 (SYSTEM 표 공간은 아니다).
    sql.addAll(typesTableSql(TYPES_TABLE, "NUMBER(10)", " TABLESPACE USERS", typeCases()));
    sql.add("CREATE PUBLIC SYNONYM " + TYPES_TABLE + " FOR " + ADMIN + "." + TYPES_TABLE);
    sql.add("GRANT SELECT ON " + TYPES_TABLE + " TO " + READER);
    // AC14: 자기 스키마에 표를 만들 권한.
    sql.add("GRANT CREATE TABLE TO " + READER);
    sql.add("CREATE USER " + LOCKED + " IDENTIFIED BY \"" + LOCKED_PASSWORD + "\" ACCOUNT LOCK");
    sql.add("GRANT CREATE SESSION TO " + LOCKED);
    return sql;
  }

  /** P1-12c cycle 2 (A-R2): 시스템 권한 CREATE ANY TABLE 만 가진 역할. */
  static final String DDL_ROLE = "qh_ddl_role";

  /** P1-12c cycle 2 (A-R2): 역할 {@value #DDL_ROLE} 하나만 받은 역할 (안긴 역할 시험). */
  static final String OUTER_ROLE = "qh_outer_role";

  /**
   * P1-12c cycle 2 (A-R2): CREATE SESSION 과 역할 {@value #DDL_ROLE} 을 받았지만 기본 역할이 없는 계정 ({@code
   * DEFAULT ROLE NONE}: 로그인한 세션에서 그 역할은 꺼져 있고 SET ROLE 로 켤 수 있다).
   */
  static final String DDL_HOLDER = "qh_ddl_holder";

  /** P1-12c cycle 2 (A-R2): CREATE SESSION 과 역할 {@value #OUTER_ROLE} 을 받았지만 기본 역할이 없는 계정. */
  static final String NESTED_DDL_HOLDER = "qh_nested_ddl_holder";

  /**
   * P1-12c AC16: {@value #SELECT_ONLY} 는 CREATE SESSION, 시험 표의 SELECT, 시스템 권한 SELECT ANY TABLE 을
   * 받는다. {@value #ROLE_WRITER} 는 CREATE SESSION 과 역할 {@value #WRITER_ROLE} (시험 표의 INSERT, 기본 역할)을
   * 받는다. cycle 2 (A-R2): {@value #DDL_HOLDER} 와 {@value #NESTED_DDL_HOLDER} 는 CREATE SESSION 과,
   * CREATE ANY TABLE 을 바로 또는 한 단계 안긴 역할로 가진 역할을 받고 {@code DEFAULT ROLE NONE} 이다.
   */
  @Override
  List<String> privilegeAccountsSetupSql(String password) {
    return List.of(
        "CREATE USER " + SELECT_ONLY + " IDENTIFIED BY \"" + password + "\" PROFILE " + PROFILE,
        "GRANT CREATE SESSION TO " + SELECT_ONLY,
        "GRANT SELECT ON " + TABLE + " TO " + SELECT_ONLY,
        "GRANT SELECT ANY TABLE TO " + SELECT_ONLY,
        "CREATE ROLE " + WRITER_ROLE,
        "GRANT INSERT ON " + TABLE + " TO " + WRITER_ROLE,
        "CREATE USER " + ROLE_WRITER + " IDENTIFIED BY \"" + password + "\" PROFILE " + PROFILE,
        "GRANT CREATE SESSION TO " + ROLE_WRITER,
        "GRANT " + WRITER_ROLE + " TO " + ROLE_WRITER,
        "CREATE ROLE " + DDL_ROLE,
        "GRANT CREATE ANY TABLE TO " + DDL_ROLE,
        "CREATE ROLE " + OUTER_ROLE,
        "GRANT " + DDL_ROLE + " TO " + OUTER_ROLE,
        "CREATE USER " + DDL_HOLDER + " IDENTIFIED BY \"" + password + "\" PROFILE " + PROFILE,
        "GRANT CREATE SESSION TO " + DDL_HOLDER,
        "GRANT " + DDL_ROLE + " TO " + DDL_HOLDER,
        "ALTER USER " + DDL_HOLDER + " DEFAULT ROLE NONE",
        "CREATE USER "
            + NESTED_DDL_HOLDER
            + " IDENTIFIED BY \""
            + password
            + "\" PROFILE "
            + PROFILE,
        "GRANT CREATE SESSION TO " + NESTED_DDL_HOLDER,
        "GRANT " + OUTER_ROLE + " TO " + NESTED_DDL_HOLDER,
        "ALTER USER " + NESTED_DDL_HOLDER + " DEFAULT ROLE NONE");
  }

  @Override
  List<ConnectionTestWarning> expectedRoleWriterWarnings() {
    return List.of(ConnectionTestWarning.WRITE_PRIVILEGE);
  }

  /**
   * P1-12c cycle 2 (A-R2, 관찰해 고정): 쓰기 시스템 권한(CREATE ANY TABLE)을 받았지만 켜지 않은 역할로만 가진 계정도 성공 +
   * WRITE_PRIVILEGE 다. 그 역할을 바로 받은 계정({@value #DDL_HOLDER})과 한 단계 안긴 역할로 받은 계정({@value
   * #NESTED_DDL_HOLDER}) 모두. SESSION_PRIVS 에는 없지만 ROLE_SYS_PRIVS 가 켜지 않은 역할과 안긴 역할의 시스템 권한을 보여 준다.
   * 센 값은 그 권한 하나의 1 이다 (관찰: cycle 1 에서는 0 이었다).
   */
  @Test
  void anAccountWhoseDdlRoleIsGrantedButNotEnabledGetsTheWritePrivilegeWarning()
      throws SQLException {
    createPrivilegeAccountsOnce();
    long direct = writePrivilegeCount(DDL_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD);
    long nested = writePrivilegeCount(NESTED_DDL_HOLDER, PRIVILEGE_ACCOUNT_PASSWORD);
    System.out.printf(
        "[P1-12c] ORACLE write-privilege count: %s=%d, %s=%d%n",
        DDL_HOLDER, direct, NESTED_DDL_HOLDER, nested);

    assertThat(direct).isEqualTo(1);
    assertThat(nested).isEqualTo(1);
    for (String account : List.of(DDL_HOLDER, NESTED_DDL_HOLDER)) {
      ConnectionTestResult result = testAs(account, PRIVILEGE_ACCOUNT_PASSWORD);
      assertThat(result.succeeded()).as("%s: %s", account, result).isTrue();
      assertThat(result.warnings())
          .as(account)
          .containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
    }
  }

  /** TIMESTAMP WITH LOCAL TIME ZONE 의 값: 세션 시간대(ojdbc 는 JVM 기본 시간대로 연다)의 시각. */
  private static final LocalDateTime LOCAL_TIME_ZONE_VALUE =
      LocalDateTime.ofInstant(Instant.parse("2026-12-09T10:11:12.123456Z"), ZoneId.systemDefault());

  /**
   * P1-12b AC9: ojdbc17 23.26.3.0.0 이 gvenzl/oracle-free:23-slim 에서 알린 형식 (관찰, DATABASE_SUPPORT 의
   * 표). NUMBER, INTEGER, FLOAT(p) 는 모두 NUMERIC "NUMBER" (FLOAT(p) 는 소수 자리 수 -127), DATE 는 TIMESTAMP
   * "DATE", INTERVAL 두 가지는 -103 "INTERVALYM" 과 -104 "INTERVALDS", UROWID 는 ROWID "ROWID" 로 알린다.
   * TIMESTAMP WITH LOCAL TIME ZONE 은 세션 시간대(JVM 기본 시간대)의 시각이다.
   */
  @Override
  List<TypeCase> typeCases() {
    return List.of(
        new TypeCase(
            "c_number",
            "NUMBER(10,2)",
            "12345678.91",
            Types.NUMERIC,
            "NUMBER",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("12345678.91"))),
        new TypeCase(
            "c_number_plain",
            "NUMBER",
            "42",
            Types.NUMERIC,
            "NUMBER",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("42"))),
        new TypeCase(
            "c_integer",
            "INTEGER",
            "7",
            Types.NUMERIC,
            "NUMBER",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("7"))),
        new TypeCase(
            "c_float",
            "FLOAT(10)",
            "1.5",
            Types.NUMERIC,
            "NUMBER",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("1.5"))),
        new TypeCase(
            "c_bfloat",
            "BINARY_FLOAT",
            "1.5",
            100,
            "BINARY_FLOAT",
            ValueKind.DOUBLE,
            new QueryValue.Double(1.5)),
        new TypeCase(
            "c_bdouble",
            "BINARY_DOUBLE",
            "2.25",
            101,
            "BINARY_DOUBLE",
            ValueKind.DOUBLE,
            new QueryValue.Double(2.25)),
        new TypeCase(
            "c_bool",
            "BOOLEAN",
            "TRUE",
            Types.BOOLEAN,
            "BOOLEAN",
            ValueKind.BOOL,
            new QueryValue.Bool(true)),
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
            "VARCHAR2(20)",
            "'가나다'",
            Types.VARCHAR,
            "VARCHAR2",
            ValueKind.TEXT,
            new QueryValue.Text("가나다", false)),
        new TypeCase(
            "c_nchar",
            "NCHAR(3)",
            "N'abc'",
            Types.NCHAR,
            "NCHAR",
            ValueKind.TEXT,
            new QueryValue.Text("abc", false)),
        new TypeCase(
            "c_nvarchar",
            "NVARCHAR2(20)",
            "N'가나다'",
            Types.NVARCHAR,
            "NVARCHAR2",
            ValueKind.TEXT,
            new QueryValue.Text("가나다", false)),
        new TypeCase(
            "c_clob",
            "CLOB",
            "'clob 가나다'",
            Types.CLOB,
            "CLOB",
            ValueKind.TEXT,
            new QueryValue.Text("clob 가나다", false)),
        new TypeCase(
            "c_nclob",
            "NCLOB",
            "N'nclob 가나다'",
            Types.NCLOB,
            "NCLOB",
            ValueKind.TEXT,
            new QueryValue.Text("nclob 가나다", false)),
        new TypeCase(
            "c_raw",
            "RAW(10)",
            "HEXTORAW('0A0B0C')",
            Types.VARBINARY,
            "RAW",
            ValueKind.BINARY,
            new QueryValue.Binary(new byte[] {10, 11, 12}, false)),
        new TypeCase(
            "c_blob",
            "BLOB",
            "HEXTORAW('DEADBEEF')",
            Types.BLOB,
            "BLOB",
            ValueKind.BINARY,
            new QueryValue.Binary(
                new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, false)),
        new TypeCase(
            "c_date",
            "DATE",
            "TO_DATE('2026-12-09 10:11:12', 'YYYY-MM-DD HH24:MI:SS')",
            Types.TIMESTAMP,
            "DATE",
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(LocalDateTime.of(2026, 12, 9, 10, 11, 12))),
        new TypeCase(
            "c_timestamp",
            "TIMESTAMP",
            "TIMESTAMP '2026-12-09 10:11:12.123456'",
            Types.TIMESTAMP,
            "TIMESTAMP",
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(LocalDateTime.of(2026, 12, 9, 10, 11, 12, 123_456_000))),
        new TypeCase(
            "c_tstz",
            "TIMESTAMP WITH TIME ZONE",
            "TIMESTAMP '2026-12-09 10:11:12.123456 +09:00'",
            -101,
            "TIMESTAMP WITH TIME ZONE",
            ValueKind.TIMESTAMP_TZ,
            new QueryValue.TimestampTz(OffsetDateTime.parse("2026-12-09T10:11:12.123456+09:00"))),
        new TypeCase(
            "c_tsltz",
            "TIMESTAMP WITH LOCAL TIME ZONE",
            "TIMESTAMP '2026-12-09 10:11:12.123456 +00:00'",
            -102,
            "TIMESTAMP WITH LOCAL TIME ZONE",
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(LOCAL_TIME_ZONE_VALUE)),
        new TypeCase(
            "c_iym",
            "INTERVAL YEAR TO MONTH",
            "INTERVAL '1-2' YEAR TO MONTH",
            -103,
            "INTERVALYM",
            ValueKind.TEXT,
            new QueryValue.Text("1-2", false)),
        new TypeCase(
            "c_ids",
            "INTERVAL DAY TO SECOND",
            "INTERVAL '3 04:05:06.7' DAY TO SECOND",
            -104,
            "INTERVALDS",
            ValueKind.TEXT,
            new QueryValue.Text("3 4:5:6.7", false)),
        new TypeCase(
            "c_rowid",
            "ROWID",
            "CHARTOROWID('AAAR3sAAEAAAACXAAA')",
            Types.ROWID,
            "ROWID",
            ValueKind.TEXT,
            new QueryValue.Text("AAAR3sAAEAAAACXAAA", false)),
        new TypeCase(
            "c_urowid",
            "UROWID",
            "CHARTOROWID('AAAR3sAAEAAAACXAAB')",
            Types.ROWID,
            "ROWID",
            ValueKind.TEXT,
            new QueryValue.Text("AAAR3sAAEAAAACXAAB", false)),
        new TypeCase(
            "c_json",
            "JSON",
            "'{\"k\":1}'",
            2016,
            "JSON",
            ValueKind.UNSUPPORTED,
            new QueryValue.Unsupported("JSON")),
        new TypeCase(
            "c_bfile",
            "BFILE",
            "BFILENAME('QH_NO_DIR', 'qh.txt')",
            -13,
            "BFILE",
            ValueKind.UNSUPPORTED,
            new QueryValue.Unsupported("BFILE")));
  }

  /** AC10: MERGE 도 거부된다. */
  @Override
  List<String> writeStatements() {
    List<String> writes = new ArrayList<>(super.writeStatements());
    writes.add(
        "MERGE INTO "
            + TABLE
            + " t USING (SELECT 9 AS id FROM DUAL) s ON (t.id = s.id)"
            + " WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id)");
    return writes;
  }

  @Override
  Codes readOnlyViolationCodes() {
    return new Codes("72000", 1456);
  }

  /** 세션 읽기 전용이 없다 (풀의 readOnly 는 드라이버 안의 표시다, Q3 A). */
  @Override
  Optional<String> sessionReadWriteSql() {
    return Optional.empty();
  }

  /**
   * AC12: CPU 를 쓰는 SELECT (최대 3 억 행을 센다). ojdbc 의 제한 시간 취소가 이 문장을 ORA-01013 으로 끊는다. 서버가 잠자는
   * DBMS_SESSION.SLEEP 은 그 취소로 끊기지 않는다 ({@link #aPlsqlSleepOutcomeUnderTheQueryTimeoutIsObserved}).
   */
  @Override
  String queryTimeoutSql() {
    return CPU_BOUND_SELECT;
  }

  /** AC12: 1 초 안에 끝나지 않는 CPU 를 쓰는 SELECT (읽기 사용자에게 보이는 all_objects 의 곱, 최대 3 억 행). */
  static final String CPU_BOUND_SELECT =
      "SELECT COUNT(*) FROM (SELECT 1 FROM all_objects a, all_objects b WHERE ROWNUM <= 300000000)";

  /** P2-05: CPU 를 쓰는 SELECT 는 검사기가 받는다. 제한 시간 시험은 유스케이스로 돈다. */
  @Override
  boolean inspectorRejectsTheQueryTimeoutSql() {
    return false;
  }

  @Override
  Codes queryTimeoutCodes() {
    return new Codes("72000", 1013);
  }

  @Override
  String rowSourceSql(int rows) {
    return "SELECT LEVEL AS n FROM DUAL CONNECT BY LEVEL <= " + rows;
  }

  @Override
  String createTableSql() {
    return "CREATE TABLE " + DDL_TABLE + " (id NUMBER(10))";
  }

  @Override
  String ddlTableCountSql() {
    return "SELECT COUNT(*) FROM all_tables WHERE owner = '"
        + READER.toUpperCase()
        + "' AND table_name = '"
        + DDL_TABLE.toUpperCase()
        + "'";
  }

  @Override
  String dropDdlTableSql() {
    return "DROP TABLE " + READER + "." + DDL_TABLE;
  }

  /** AC19: 이름을 찾는 기본 스키마를 바꾼다 (권한이 필요 없다). */
  @Override
  String sessionChangeSql() {
    return "ALTER SESSION SET CURRENT_SCHEMA = " + ADMIN;
  }

  /** 물리 연결의 식별 값: SID 와 AUDSID(SESSIONID). SID 는 다시 쓰일 수 있어서 둘을 묶는다. */
  @Override
  String sessionProbeSql() {
    return "SELECT SYS_CONTEXT('USERENV', 'SID') || ',' || SYS_CONTEXT('USERENV', 'SESSIONID'),"
        + " SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') FROM DUAL";
  }

  @Override
  String sessionValueBefore() {
    return READER.toUpperCase();
  }

  @Override
  String sessionValueChanged() {
    return ADMIN.toUpperCase();
  }

  /**
   * AC20 (리뷰 B-R1): PL/SQL 블록 안의 COMMIT 이 조회의 읽기 전용 트랜잭션(Oracle 의 유일한 쓰기 거부)을 끝내고, 뒤의 INSERT 는 새
   * 읽기·쓰기 트랜잭션에서 실행되어 확정된다.
   */
  @Override
  String multiStatementWriteSql() {
    return "BEGIN COMMIT; INSERT INTO "
        + TABLE
        + " VALUES ("
        + MULTI_STATEMENT_ID
        + "); COMMIT; END;";
  }

  /** AC20 (관찰): 블록은 결과 집합이 없으므로 NOT_A_QUERY 이고 연결은 풀에서 나가지만 쓰기는 이미 확정되었다 (남는 위험). */
  @Override
  MultiStatementOutcome expectedMultiStatementOutcome() {
    return new MultiStatementOutcome("NOT_A_QUERY null/0", true, true);
  }

  @Override
  List<DdlOutcome> expectedCreateTableOutcomes() {
    return List.of(new DdlOutcome(DDL_IN_POOL_SESSION, "NOT_A_QUERY null/0", true));
  }

  /** P2-05 AC10: 암묵적으로 커밋하는 CREATE TABLE 과 COMMIT 뒤에 INSERT 하는 PL/SQL 블록 (둘 다 읽기 사용자). */
  @Override
  List<MediumWrite> mediumWrites() {
    return List.of(
        new MediumWrite(
            "P112B-1",
            READER,
            createTableSql(),
            SqlRejectionReason.NOT_SELECT,
            this::ddlTableEffect),
        new MediumWrite(
            "P112B-10",
            READER,
            multiStatementWriteSql(),
            SqlRejectionReason.MULTIPLE_STATEMENTS,
            this::multiStatementRowEffect));
  }

  @Override
  String fromDual() {
    return "FROM dual";
  }

  @Override
  String forbiddenExpression() {
    return "dbms_random.value";
  }

  /**
   * q-따옴표는 여는 구분자의 짝과 {@code '} 가 처음 이어지는 자리에서 끝난다. {@code q'[']'} 는 {@code '} 하나이므로 LENGTH 는 1 이고
   * 뒤는 코드다. {@code q'['] … q'[']'} 는 문자열 하나다 (첫 {@code ]'} 가 마지막이다).
   */
  @Override
  List<HiddenText> dialectHiddenTexts() {
    List<HiddenText> texts = new ArrayList<>();
    for (String pair : List.of("[]", "()", "{}", "<>", "!!", "''")) {
      String open = pair.substring(0, 1);
      String close = pair.substring(1);
      texts.add(
          new HiddenText(
              "q'" + open + " first closer",
              "SELECT LENGTH(q'"
                  + open
                  + "x"
                  + close
                  + "')"
                  + PAYLOAD
                  + "+LENGTH(q'"
                  + open
                  + "x"
                  + close
                  + "') FROM dual",
              3,
              -1));
    }
    texts.add(
        new HiddenText(
            "q'[ one string",
            "SELECT LENGTH(q'['] " + PAYLOAD + " q'[']') FROM dual",
            -1,
            "'] + 1 q'['".length()));
    texts.add(
        new HiddenText(
            "nq'[ first closer", "SELECT LENGTH(nq'[']')" + PAYLOAD + " FROM dual", 2, -1));
    texts.add(new HiddenText("/*+ */", "SELECT /*+ " + PAYLOAD + "*/ 1 FROM dual", 2, 1));
    texts.add(
        new HiddenText(
            "\"a\\\"",
            "SELECT \"a\\\"" + PAYLOAD + " FROM (SELECT 1 AS \"a\\\" FROM dual) t",
            2,
            1));
    return texts;
  }

  @Override
  List<Integer> dialectNameChars() {
    return List.of((int) '#', (int) '@', (int) '$');
  }

  @Override
  List<String> digitLedWords() {
    return List.of(
        "1x",
        "1e5x",
        "1d",
        "1fx",
        "0x1g",
        "1_x",
        Character.toString(0x661) + "x",
        Character.toString(0xFF11) + "x");
  }

  @Override
  List<String> forbiddenCallSpellings() {
    return List.of(
        "SELECT dbms_random.value FROM dual",
        "SELECT DBMS_RANDOM . \"VALUE\" FROM dual",
        "SELECT \"DBMS_RANDOM\".value FROM dual",
        "SELECT \"dbms_random\".value FROM dual",
        "SELECT \"DBMS_RANDOM \".value FROM dual",
        "SELECT dbm" + Character.toString(0x17F) + "_random.value FROM dual",
        "SELECT dbm" + Character.toString(0x15B) + "_random.value FROM dual",
        "SELECT " + Character.toString(0xFF24) + "BMS_RANDOM.value FROM dual",
        "SELECT dbm" + Character.toString(0x200B) + "s_random.value FROM dual",
        "SELECT dbm" + Character.toString(0xAD) + "s_random.value FROM dual",
        "SELECT utl_raw.length(HEXTORAW('41')) FROM dual",
        "SELECT httpuritype('x').getUrl() FROM dual",
        "SELECT httpur" + Character.toString(0x131) + "type('x').getUrl() FROM dual",
        "SELECT urifactory.getUri('http://127.0.0.1:1/x').getUrl() FROM dual",
        "SELECT CASE WHEN BFILENAME('QH_NO_DIR', 'qh.txt') IS NULL THEN 0 ELSE 1 END FROM dual");
  }

  // P2-07a: 따옴표를 구분자로 쓴 q'' 줄의 검사 결과는 FORBIDDEN_FUNCTION 에서 LEXICAL_ERROR 가 되었다. ojdbc 가 그 글을 다르게
  // 읽을 수 있어
  // 렉서가 먼저 거부한다. 서버가 한 일(runs)은 그대로다.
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
        text -- then NUL: hidden | LEXICAL_ERROR
        text --x: hidden | ACCEPT
        text /* -- */: runs | FORBIDDEN_FUNCTION
        text -- /*: runs | FORBIDDEN_FUNCTION
        text nested /*: runs | FORBIDDEN_FUNCTION
        text '\\': runs | FORBIDDEN_FUNCTION
        text q'[ first closer: runs | FORBIDDEN_FUNCTION
        text q'( first closer: runs | FORBIDDEN_FUNCTION
        text q'{ first closer: runs | FORBIDDEN_FUNCTION
        text q'< first closer: runs | FORBIDDEN_FUNCTION
        text q'! first closer: runs | FORBIDDEN_FUNCTION
        text q'' first closer: runs | LEXICAL_ERROR
        text q'[ one string: hidden | ACCEPT
        text nq'[ first closer: runs | FORBIDDEN_FUNCTION
        text /*+ */: hidden | ACCEPT
        text "a\\": runs | LEXICAL_ERROR
        name U+00A0: refused 22019/911 | PARSE_FAILED
        name U+0085: refused 22019/911 | PARSE_FAILED
        name U+2000: refused 22019/911 | PARSE_FAILED
        name U+2028: refused 22019/911 | PARSE_FAILED
        name U+3000: separator | PARSE_FAILED
        name U+00AD: refused 22019/911 | LEXICAL_ERROR
        name U+180E: refused 22019/911 | LEXICAL_ERROR
        name U+200B: refused 22019/911 | LEXICAL_ERROR
        name U+200D: refused 22019/911 | LEXICAL_ERROR
        name U+200E: refused 22019/911 | LEXICAL_ERROR
        name U+2060: refused 22019/911 | LEXICAL_ERROR
        name U+FEFF: refused 22019/911 | LEXICAL_ERROR
        name U+FFF9: refused 22019/911 | LEXICAL_ERROR
        name U+0301: name | LEXICAL_ERROR
        name U+00E9: name | ACCEPT
        name U+0661: name | ACCEPT
        name U+FF11: name | ACCEPT
        name U+0023: name | ACCEPT
        name U+0040: refused 42000/923 | LEXICAL_ERROR
        name U+0024: name | ACCEPT
        word 1x: split 1 AS X | LEXICAL_ERROR
        word 1e5x: split 100000 AS X | LEXICAL_ERROR
        word 1d: split 1.0 AS 1D | LEXICAL_ERROR
        word 1fx: split 1.0 AS X | LEXICAL_ERROR
        word 0x1g: split 0 AS X1G | LEXICAL_ERROR
        word 1_x: refused 22019/911 | LEXICAL_ERROR
        word <U+0661>x: refused 22019/911 | LEXICAL_ERROR
        word <U+FF11>x: refused 22019/911 | LEXICAL_ERROR
        word 1FROM: refused 42000/923 | LEXICAL_ERROR
        call SELECT dbms_random.value FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT DBMS_RANDOM . "VALUE" FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT "DBMS_RANDOM".value FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT "dbms_random".value FROM dual: refused 42000/904 | FORBIDDEN_FUNCTION
        call SELECT "DBMS_RANDOM ".value FROM dual: refused 42000/904 | FORBIDDEN_FUNCTION
        call SELECT dbm<U+017F>_random.value FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT dbm<U+015B>_random.value FROM dual: refused 42000/904 | ACCEPT
        call SELECT <U+FF24>BMS_RANDOM.value FROM dual: refused 42000/904 | ACCEPT
        call SELECT dbm<U+200B>s_random.value FROM dual: refused 22019/911 | LEXICAL_ERROR
        call SELECT dbm<U+00AD>s_random.value FROM dual: refused 22019/911 | LEXICAL_ERROR
        call SELECT utl_raw.length(HEXTORAW('41')) FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT httpuritype('x').getUrl() FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT httpur<U+0131>type('x').getUrl() FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT urifactory.getUri('http://127.0.0.1:1/x').getUrl() FROM dual: resolved | FORBIDDEN_FUNCTION
        call SELECT CASE WHEN BFILENAME('QH_NO_DIR', 'qh.txt') IS NULL THEN 0 ELSE 1 END FROM dual: resolved | FORBIDDEN_FUNCTION
        """;
  }

  /**
   * ojdbc17 23.26.3 은 로거의 수준만 낮춰서는 SQL 을 남기지 않는다 (관찰). 드라이버의 진단 로그를 켜는 설정({@code
   * oracle.jdbc.diagnostic.enableLogging})이 따로 있어야 하고, 이 앱은 켜지 않는다. 로거의 고정은 그 설정이 켜졌을 때의 겹이다.
   */
  @Override
  boolean driverLogsSqlWhenItsLoggersAreLowered() {
    return false;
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
        tnsEntry(SERVICE, LoopbackPorts.LOOPBACK, closedPort)
            + tnsEntry("QH_TRAP_ALIAS", SandboxContainers.connectHost(), mappedPort()));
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
              SandboxContainers.connectHost(),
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
      // 걸린 시간은 뺀다: PT0.101734S 처럼 잰 숫자에 오류 번호와 같은 숫자가 우연히 이어질 수 있다.
      assertThat(result.toString().replace(result.elapsed().toString(), "") + result.message())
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

  /**
   * P1-12b AC12 (관찰): 조회 경로의 제한 시간 1 초로 {@code BEGIN DBMS_SESSION.SLEEP(5); END;} 를 실행하면, 이 시험
   * 환경(Docker Desktop, 로컬 이미지)에서는 ojdbc 의 제한 시간 취소가 잠을 끊지 않는다. 블록은 5 초를 다 자고 결과 집합이 없으므로
   * NOT_A_QUERY 다 (실행기의 기한은 행 사이에서만 본다). 같은 풀의 연결은 그 뒤에도 쓸 수 있다. 같은 취소가 CPU 를 쓰는 SELECT 는 1.2–1.9
   * 초에 ORA-01013 으로 끊는다 (상속한 queryPathTimesOutAServerSleepAndThePoolStaysUsable, DATABASE_SUPPORT).
   * 취소가 잠자는 서버에 닿는 환경이면 TIMEOUT (72000/1013)이 1 초 + 5 초 안에 온다: 시험은 두 결과 중 하나만 받고 어느 쪽인지 출력한다 (리뷰
   * B-R4: 이름은 관찰한 결과를 고정한다는 뜻이다). P2-05: 검사기가 블록을 거부하므로(MULTIPLE_STATEMENTS) 블록만 실행기 길로 돈다.
   */
  @Test
  void aPlsqlSleepOutcomeUnderTheQueryTimeoutIsObserved(@TempDir Path storeDir) throws Exception {
    String sleep = serverSleepSql(5);
    QueryFailedException failure;
    Duration elapsed;
    int afterRows;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      long start = System.nanoTime();
      failure = runtime.executorFailure(ReadOnlyQuery.of(sleep).withTimeout(QUERY_TIMEOUT));
      elapsed = Duration.ofNanos(System.nanoTime() - start);
      afterRows = runtime.run(spi().validationQuery()).rows.size();
    }
    System.out.printf(
        "[P1-12b] ORACLE %s with timeout %d s: %s after %d ms%n",
        sleep, QUERY_TIMEOUT.toSeconds(), describe(failure), elapsed.toMillis());
    assertThat(afterRows).as("같은 풀의 다음 조회").isEqualTo(1);
    if (describe(failure).equals("NOT_A_QUERY null/0")) {
      assertThat(elapsed).as("끊기지 않은 잠").isGreaterThanOrEqualTo(Duration.ofSeconds(5));
      assertThat(elapsed).isLessThan(Duration.ofSeconds(5).plus(TIMEOUT_ALLOWANCE));
    } else {
      assertThat(describe(failure)).as("취소가 닿은 잠").isEqualTo("TIMEOUT 72000/1013");
      assertThat(elapsed).isLessThan(QUERY_TIMEOUT.plus(TIMEOUT_ALLOWANCE));
    }
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * P1-12b C2-R1 (Queen 의 정함, 사람의 결정 B5 의 목표): maxPoolSize 1 의 풀에서 조회 경로의 PL/SQL 블록이 {@code EXECUTE
   * IMMEDIATE 'ALTER SESSION SET CURRENT_SCHEMA=SYSTEM'} 다음 {@code RAISE_APPLICATION_ERROR} 로 실패한다.
   * 실패한 조회의 연결은 풀에서 나가므로 다음 조회는 새 세션(SID, AUDSID 가 다르다)이고 CURRENT_SCHEMA 는 읽기 사용자다. 대조: 같은 풀의 날것의
   * 연결에서 같은 블록이 실패한 뒤 그 연결의 CURRENT_SCHEMA 는 SYSTEM 이다 (ALTER SESSION 은 예외와 rollback 으로 되돌려지지 않는다:
   * 내보내지 않으면 남는다).
   */
  @Test
  void aPlsqlBlockThatChangesTheSchemaAndRaisesIsEvictedAndTheChangeIsGone(@TempDir Path storeDir)
      throws Exception {
    String block =
        "BEGIN EXECUTE IMMEDIATE 'ALTER SESSION SET CURRENT_SCHEMA="
            + ADMIN.toUpperCase()
            + "'; RAISE_APPLICATION_ERROR(-20001,'x'); END;";

    FailedSessionChange observed = failedSessionChange(storeDir, block, sessionProbeSql());

    assertThat(describe(observed.failure())).isEqualTo("QUERY_FAILED 72000/20001");
    assertThat(observed.before().get(1)).as("새 세션의 스키마").isEqualTo(READER.toUpperCase());
    assertThat(observed.after().get(0)).as("실패 뒤 새 세션").isNotEqualTo(observed.before().get(0));
    assertThat(observed.after().get(1)).as("실패 뒤 스키마").isEqualTo(READER.toUpperCase());
    assertThat(observed.rawFailure()).as("대조: 날것의 연결의 같은 실패").isEqualTo("72000/20001");
    assertThat(observed.rawControl().get(0))
        .as("대조는 실패 뒤의 그 세션")
        .isEqualTo(observed.after().get(0));
    assertThat(observed.rawControl().get(1))
        .as("대조: 내보내지 않은 연결에는 바꿈이 남는다")
        .isEqualTo(ADMIN.toUpperCase());
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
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

  /** tnsnames.ora 의 항목. FREEPDB1 은 닫힌 로컬 포트(127.0.0.1)로, 함정 별칭은 컨테이너(connectHost)로 돌린다. */
  private static String tnsEntry(String alias, String host, int port) {
    return alias
        + " = (DESCRIPTION = (ADDRESS = (PROTOCOL = TCP)(HOST = "
        + host
        + ")(PORT = "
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
