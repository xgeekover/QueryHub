package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.provider.postgresql.PostgreSqlJdbcProvider;
import com.queryhub.app.it.support.ImagePolicies;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.ConnectionTestWarning;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryResultSummary;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.query.ValueKind;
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
import java.time.OffsetDateTime;
import java.time.OffsetTime;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * P1-07 AC18, AC19: PostgreSQL Provider 를 로컬 이미지 postgres:16-alpine 로 시험한다. 끌어오기 정책은 {@link
 * ImagePolicies#pullOnlyOnCi()} 다 (P1-11 R3, 사람의 결정 (e)): 로컬에서는 이미지를 받지 않고 (이미지가 없으면 기동이 실패한다),
 * CI(환경 변수 CI 와 GITHUB_ACTIONS 가 둘 다 true)에서만 Testcontainers 의 기본 정책으로 받는다.
 */
@Testcontainers
class PostgreSqlProviderIntegrationTest extends DatabaseProviderContainerTest {

  private static final int PORT = 5432;

  private static final String ADMIN_PASSWORD = throwawayPassword();

  private static final String READER_PASSWORD = throwawayPassword();

  /** P1-12f: 샌드박스 이름, 라벨, 한도, 포트 바인딩, 바인딩 충돌 때 다시 띄우기 ({@link SandboxContainers}). */
  private static final SandboxContainers.Sandbox SANDBOX =
      SandboxContainers.sandbox("postgresql", PORT);

  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine")) {
        @Override
        protected void doStart() {
          SANDBOX.start(super::doStart);
        }
      }.withImagePullPolicy(ImagePolicies.pullOnlyOnCi())
          .withDatabaseName(DATABASE)
          .withUsername("qh_admin")
          .withPassword(ADMIN_PASSWORD)
          .withCreateContainerCmdModifier(SANDBOX.modifier())
          .withStartupTimeout(Duration.ofMinutes(3));

  @TempDir Path tmp;

  @Override
  JdbcDatabaseContainer<?> container() {
    return POSTGRES;
  }

  @Override
  int containerPort() {
    return PORT;
  }

  @Override
  JdbcProviderSpi spi() {
    return new PostgreSqlJdbcProvider();
  }

  @Override
  Connection adminConnection() throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", "qh_admin");
    properties.setProperty("password", ADMIN_PASSWORD);
    return POSTGRES
        .getJdbcDriverInstance()
        .connect(
            "jdbc:postgresql://"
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
    sql.add("CREATE ROLE " + READER + " LOGIN PASSWORD '" + readerPassword + "'");
    sql.add("CREATE TABLE " + TABLE + " (id INT)");
    sql.add("GRANT SELECT, INSERT, UPDATE, DELETE ON " + TABLE + " TO " + READER);
    sql.addAll(typesTableSql(TYPES_TABLE, "INT", "", typeCases()));
    sql.add("GRANT SELECT ON " + TYPES_TABLE + " TO " + READER);
    // AC14: PostgreSQL 15 부터 public 스키마의 CREATE 는 PUBLIC 에 없다. 읽기 사용자에게만 준다.
    sql.add("GRANT CREATE ON SCHEMA public TO " + READER);
    return sql;
  }

  /**
   * P1-12c cycle 2 (A-R1): 시험 표의 SELECT 와 미리 정의된 역할 pg_execute_server_program (서버 프로그램 실행)만 가진 계정.
   */
  static final String PROGRAM_RUNNER = "qh_program_runner";

  /** P1-12c cycle 2 (A-R1): 시험 표의 SELECT 와 미리 정의된 역할 pg_write_server_files (서버 파일 쓰기)만 가진 계정. */
  static final String FILE_WRITER = "qh_file_writer";

  /**
   * P1-12c AC16: {@value #SELECT_ONLY} 는 시험 표의 SELECT 와 미리 정의된 역할 pg_read_all_data (모든 표의 SELECT)를
   * 받는다. {@value #ROLE_WRITER} 는 역할 {@value #WRITER_ROLE} (시험 표의 INSERT, 상속하는 멤버십)을 받는다. cycle 2
   * (A-R1): {@value #PROGRAM_RUNNER} 와 {@value #FILE_WRITER} 는 시험 표의 SELECT 와 서버 프로그램·서버 파일 역할 하나씩만
   * (상속하는 멤버십) 받는다.
   */
  @Override
  List<String> privilegeAccountsSetupSql(String password) {
    return List.of(
        "CREATE ROLE " + SELECT_ONLY + " LOGIN PASSWORD '" + password + "'",
        "GRANT SELECT ON " + TABLE + " TO " + SELECT_ONLY,
        "GRANT pg_read_all_data TO " + SELECT_ONLY,
        "CREATE ROLE " + WRITER_ROLE + " NOLOGIN",
        "GRANT INSERT ON " + TABLE + " TO " + WRITER_ROLE,
        "CREATE ROLE " + ROLE_WRITER + " LOGIN PASSWORD '" + password + "'",
        "GRANT " + WRITER_ROLE + " TO " + ROLE_WRITER,
        "CREATE ROLE " + PROGRAM_RUNNER + " LOGIN PASSWORD '" + password + "'",
        "GRANT SELECT ON " + TABLE + " TO " + PROGRAM_RUNNER,
        "GRANT pg_execute_server_program TO " + PROGRAM_RUNNER,
        "CREATE ROLE " + FILE_WRITER + " LOGIN PASSWORD '" + password + "'",
        "GRANT SELECT ON " + TABLE + " TO " + FILE_WRITER,
        "GRANT pg_write_server_files TO " + FILE_WRITER);
  }

  @Override
  List<ConnectionTestWarning> expectedRoleWriterWarnings() {
    return List.of(ConnectionTestWarning.WRITE_PRIVILEGE);
  }

  /**
   * P1-12c cycle 2 (A-R1, Queen 의 C1 범위): SELECT 에 더해 서버 프로그램 실행 역할이나 서버 파일 쓰기 역할만 가진 계정의 접속 테스트는
   * 성공 + WRITE_PRIVILEGE 다. 둘 다 센 값이 그 역할 하나의 1 이다 (관찰: 이 변경 전에는 0 이었다). 두 역할을 따로 시험한다: 쿼리의 두 항이 각각
   * 경고를 만드는지 본다.
   */
  @Test
  void anAccountThatCanRunServerProgramsOrWriteServerFilesGetsTheWritePrivilegeWarning()
      throws SQLException {
    createPrivilegeAccountsOnce();
    long programRunner = writePrivilegeCount(PROGRAM_RUNNER, PRIVILEGE_ACCOUNT_PASSWORD);
    long fileWriter = writePrivilegeCount(FILE_WRITER, PRIVILEGE_ACCOUNT_PASSWORD);
    System.out.printf(
        "[P1-12c] POSTGRESQL write-privilege count: %s=%d, %s=%d%n",
        PROGRAM_RUNNER, programRunner, FILE_WRITER, fileWriter);

    assertThat(programRunner).isEqualTo(1);
    assertThat(fileWriter).isEqualTo(1);
    for (String account : List.of(PROGRAM_RUNNER, FILE_WRITER)) {
      ConnectionTestResult result = testAs(account, PRIVILEGE_ACCOUNT_PASSWORD);
      assertThat(result.succeeded()).as("%s: %s", account, result).isTrue();
      assertThat(result.warnings())
          .as(account)
          .containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
    }
  }

  /**
   * P1-12c cycle 2 (A-R1, 조회 경로 자체의 남는 위험, 관찰해 고정): 읽기 전용 트랜잭션은 COPY FROM 만 막는다. 그 역할을 가진 계정이 실제
   * RunReadOnlyQueryUseCase 로 보낸 {@code COPY ... TO PROGRAM} 과 {@code COPY ... TO '<파일>'} 은 서버에서
   * 실행된 다음 NOT_A_QUERY 로 끝난다 (결과 집합이 아닌 갱신 수가 온다). 프로그램과 파일은 데이터베이스 컨테이너 안에만 닿는다: 프로그램은 컨테이너의 /tmp
   * 에 파일 하나를 쓰는 cat 이고 파일도 컨테이너의 /tmp 다. 관리자가 pg_stat_file 로 두 파일(내용 "1\n", 2 바이트)이 생겼음을 본다.
   */
  @Test
  void copyToProgramAndToAServerFileRunInsideTheReadOnlyQueryPathThenEndAsNotAQuery(
      @TempDir Path storeDir) throws SQLException {
    createPrivilegeAccountsOnce();
    String suffix = Long.toString(System.nanoTime());
    String programFile = "/tmp/qh_copy_program_" + suffix + ".txt";
    String serverFile = "/tmp/qh_copy_file_" + suffix + ".txt";

    QueryFailedException program;
    try (QueryRuntime runtime =
        new QueryRuntime(storeDir.resolve("program"), PROGRAM_RUNNER, PRIVILEGE_ACCOUNT_PASSWORD)) {
      program =
          runtime.failure(
              ReadOnlyQuery.of("COPY (SELECT 1) TO PROGRAM 'cat > " + programFile + "'"));
    }
    QueryFailedException file;
    try (QueryRuntime runtime =
        new QueryRuntime(storeDir.resolve("file"), FILE_WRITER, PRIVILEGE_ACCOUNT_PASSWORD)) {
      file = runtime.failure(ReadOnlyQuery.of("COPY (SELECT 1) TO '" + serverFile + "'"));
    }
    Long programBytes = serverFileSize(programFile);
    Long fileBytes = serverFileSize(serverFile);
    System.out.printf(
        "[P1-12c] POSTGRESQL query path: COPY TO PROGRAM=%s (file %s bytes), COPY TO file=%s"
            + " (file %s bytes)%n",
        describe(program), programBytes, describe(file), fileBytes);

    assertThat(describe(program)).isEqualTo("NOT_A_QUERY null/0");
    assertThat(describe(file)).isEqualTo("NOT_A_QUERY null/0");
    assertThat(programBytes).as("프로그램이 실행됐다").isEqualTo(2L);
    assertThat(fileBytes).as("서버 파일이 쓰였다").isEqualTo(2L);
  }

  /** 관리자(슈퍼유저)가 본 데이터베이스 컨테이너 안 파일의 크기. 없으면 null. */
  private Long serverFileSize(String path) throws SQLException {
    try (Connection admin = adminConnection();
        PreparedStatement statement =
            admin.prepareStatement("SELECT (pg_stat_file(?, true)).size")) {
      statement.setString(1, path);
      try (ResultSet rows = statement.executeQuery()) {
        assertThat(rows.next()).isTrue();
        long size = rows.getLong(1);
        return rows.wasNull() ? null : size;
      }
    }
  }

  /** P1-12b AC9: pgjdbc 가 알린 형식 (관찰, DATABASE_SUPPORT 의 표). */
  @Override
  List<TypeCase> typeCases() {
    return List.of(
        new TypeCase(
            "c_bool",
            "boolean",
            "TRUE",
            Types.BIT,
            "bool",
            ValueKind.BOOL,
            new QueryValue.Bool(true)),
        new TypeCase(
            "c_smallint",
            "smallint",
            "-300",
            Types.SMALLINT,
            "int2",
            ValueKind.INTEGER,
            new QueryValue.Integer(-300)),
        new TypeCase(
            "c_int",
            "integer",
            "2147483647",
            Types.INTEGER,
            "int4",
            ValueKind.INTEGER,
            new QueryValue.Integer(2147483647)),
        new TypeCase(
            "c_bigint",
            "bigint",
            "-9223372036854775808",
            Types.BIGINT,
            "int8",
            ValueKind.INTEGER,
            new QueryValue.Integer(Long.MIN_VALUE)),
        new TypeCase(
            "c_numeric",
            "numeric(10,2)",
            "12345678.91",
            Types.NUMERIC,
            "numeric",
            ValueKind.DECIMAL,
            new QueryValue.Decimal(new BigDecimal("12345678.91"))),
        new TypeCase(
            "c_real",
            "real",
            "1.5",
            Types.REAL,
            "float4",
            ValueKind.DOUBLE,
            new QueryValue.Double(1.5)),
        new TypeCase(
            "c_double",
            "double precision",
            "2.25",
            Types.DOUBLE,
            "float8",
            ValueKind.DOUBLE,
            new QueryValue.Double(2.25)),
        new TypeCase(
            "c_char",
            "char(3)",
            "'abc'",
            Types.CHAR,
            "bpchar",
            ValueKind.TEXT,
            new QueryValue.Text("abc", false)),
        new TypeCase(
            "c_varchar",
            "varchar(20)",
            "'가나다'",
            Types.VARCHAR,
            "varchar",
            ValueKind.TEXT,
            new QueryValue.Text("가나다", false)),
        new TypeCase(
            "c_text",
            "text",
            "'long text'",
            Types.VARCHAR,
            "text",
            ValueKind.TEXT,
            new QueryValue.Text("long text", false)),
        new TypeCase(
            "c_bytea",
            "bytea",
            "'\\x0a0b0c'::bytea",
            Types.BINARY,
            "bytea",
            ValueKind.BINARY,
            new QueryValue.Binary(new byte[] {10, 11, 12}, false)),
        new TypeCase(
            "c_date",
            "date",
            "'2026-12-09'",
            Types.DATE,
            "date",
            ValueKind.DATE,
            new QueryValue.Date(LocalDate.of(2026, 12, 9))),
        new TypeCase(
            "c_time",
            "time",
            "'10:11:12.123456'",
            Types.TIME,
            "time",
            ValueKind.TIME,
            new QueryValue.Time(LocalTime.of(10, 11, 12, 123_456_000))),
        new TypeCase(
            "c_timetz",
            "timetz",
            "'10:11:12.123456+09'",
            Types.TIME,
            "timetz",
            ValueKind.TIME_TZ,
            new QueryValue.TimeTz(OffsetTime.parse("10:11:12.123456+09:00"))),
        new TypeCase(
            "c_timestamp",
            "timestamp",
            "'2026-12-09 10:11:12.123456'",
            Types.TIMESTAMP,
            "timestamp",
            ValueKind.TIMESTAMP,
            new QueryValue.Timestamp(LocalDateTime.of(2026, 12, 9, 10, 11, 12, 123_456_000))),
        new TypeCase(
            "c_timestamptz",
            "timestamptz",
            "'2026-12-09 10:11:12.123456+09'",
            Types.TIMESTAMP,
            "timestamptz",
            ValueKind.TIMESTAMP_TZ,
            new QueryValue.TimestampTz(OffsetDateTime.parse("2026-12-09T01:11:12.123456Z"))),
        new TypeCase(
            "c_uuid",
            "uuid",
            "'6f1c2a8e-3b4d-4e5f-8a9b-0c1d2e3f4a5b'",
            Types.OTHER,
            "uuid",
            ValueKind.TEXT,
            new QueryValue.Text("6f1c2a8e-3b4d-4e5f-8a9b-0c1d2e3f4a5b", false)),
        new TypeCase(
            "c_json",
            "json",
            "'{\"k\": 1}'",
            Types.OTHER,
            "json",
            ValueKind.TEXT,
            new QueryValue.Text("{\"k\": 1}", false)),
        new TypeCase(
            "c_jsonb",
            "jsonb",
            "'{\"k\":1}'",
            Types.OTHER,
            "jsonb",
            ValueKind.TEXT,
            new QueryValue.Text("{\"k\": 1}", false)),
        new TypeCase(
            "c_interval",
            "interval",
            "'1 day 02:03:04'",
            Types.OTHER,
            "interval",
            ValueKind.TEXT,
            new QueryValue.Text("1 day 02:03:04", false)),
        new TypeCase(
            "c_inet",
            "inet",
            "'192.168.0.1/24'",
            Types.OTHER,
            "inet",
            ValueKind.TEXT,
            new QueryValue.Text("192.168.0.1/24", false)),
        new TypeCase(
            "c_cidr",
            "cidr",
            "'10.0.0.0/8'",
            Types.OTHER,
            "cidr",
            ValueKind.TEXT,
            new QueryValue.Text("10.0.0.0/8", false)),
        new TypeCase(
            "c_int_array",
            "integer[]",
            "'{1,2}'",
            Types.ARRAY,
            "_int4",
            ValueKind.UNSUPPORTED,
            new QueryValue.Unsupported("_int4")),
        new TypeCase(
            "c_xml",
            "xml",
            "'<a/>'",
            Types.SQLXML,
            "xml",
            ValueKind.UNSUPPORTED,
            new QueryValue.Unsupported("xml")),
        new TypeCase(
            "c_point",
            "point",
            "'(1,2)'",
            Types.OTHER,
            "point",
            ValueKind.UNSUPPORTED,
            new QueryValue.Unsupported("point")));
  }

  @Override
  Codes readOnlyViolationCodes() {
    return new Codes("25006", 0);
  }

  @Override
  Optional<String> sessionReadWriteSql() {
    return Optional.of("SET SESSION CHARACTERISTICS AS TRANSACTION READ WRITE");
  }

  @Override
  String queryTimeoutSql() {
    return "SELECT pg_sleep(5)";
  }

  @Override
  Codes queryTimeoutCodes() {
    return new Codes("57014", 0);
  }

  @Override
  String rowSourceSql(int rows) {
    return "SELECT n FROM generate_series(1, " + rows + ") AS n";
  }

  @Override
  String ddlTableCountSql() {
    return "SELECT COUNT(*) FROM pg_tables WHERE tablename = '" + DDL_TABLE + "'";
  }

  @Override
  String dropDdlTableSql() {
    return "DROP TABLE public." + DDL_TABLE;
  }

  /** AC19: 세션의 준비된 문장. 되돌리기로 사라지지 않는다 (SET 은 트랜잭션과 함께 되돌려진다). */
  @Override
  String sessionChangeSql() {
    return "PREPARE qh_marker AS SELECT 1";
  }

  @Override
  String sessionProbeSql() {
    return "SELECT CAST(pg_backend_pid() AS text),"
        + " CAST((SELECT COUNT(*) FROM pg_prepared_statements WHERE name = 'qh_marker') AS text)";
  }

  @Override
  String sessionValueBefore() {
    return "0";
  }

  @Override
  String sessionValueChanged() {
    return "1";
  }

  @Override
  List<DdlOutcome> expectedCreateTableOutcomes() {
    return List.of(
        new DdlOutcome(DDL_IN_POOL_SESSION, "READ_ONLY_VIOLATION 25006/0", false),
        new DdlOutcome(SET_READ_WRITE_THROUGH_QUERY_PATH, "NOT_A_QUERY null/0", false),
        new DdlOutcome(DDL_AFTER_QUERY_PATH_SET, "READ_ONLY_VIOLATION 25006/0", false),
        new DdlOutcome(DDL_AFTER_RAW_SET, "READ_ONLY_VIOLATION 25006/0", false));
  }

  /**
   * AC20: pgjdbc 42.7.14 는 이 문자열을 다섯 문장으로 나누어 {@code execute()} 안에서 모두 실행한다. COMMIT 이 조회의 읽기 전용
   * 트랜잭션을 끝내고 BEGIN READ WRITE 가 세션의 읽기 전용(readOnlyMode=always)을 이기므로 INSERT 가 들어가 확정된다.
   */
  @Override
  String multiStatementWriteSql() {
    return "SELECT 1; COMMIT; BEGIN READ WRITE; INSERT INTO "
        + TABLE
        + " VALUES ("
        + MULTI_STATEMENT_ID
        + "); COMMIT";
  }

  /** AC20 (관찰): 실행기가 행을 주기 전에 알아채고 연결을 내보내지만 쓰기는 이미 확정되었다 (남는 위험). */
  @Override
  MultiStatementOutcome expectedMultiStatementOutcome() {
    return new MultiStatementOutcome("MULTIPLE_STATEMENTS null/0", true, true);
  }

  /**
   * P1-12b AC20 (F14, 사람의 결정 B5): 조회 경로의 {@code SELECT 1; COMMIT; SET search_path TO …} 는
   * MULTIPLE_STATEMENTS 이고 그 연결은 풀에서 나간다. 다음 조회는 새 백엔드(pg_backend_pid)에서 돌고 search_path 는 처음 그대로다.
   * 대조: 날것의 풀 연결에서 SET 한 search_path 는 같은 연결의 조회에 보인다.
   *
   * <p>pgjdbc 의 관찰 (날것의 풀 연결, 자동 커밋 끔, forward-only, fetchSize 2, 실행기와 같은 조건): {@code SELECT n FROM
   * generate_series(1, 3); SELECT 2; COMMIT} 의 {@code execute()} 뒤 {@code
   * getMoreResults(KEEP_CURRENT_RESULT)} 는 둘째 SELECT 를, 그다음은 COMMIT 의 갱신 수를 돌려준다 (실행기의 확인과 같은 호출).
   * 갱신 수가 네트워크 없이 바로 나오므로 {@code execute()} 가 돌아올 때 모든 문장이 이미 실행되었다. 첫 결과 집합은 열린 채 남지만, 그 포털은
   * fetchSize(2) 만큼만 가져왔고 같은 호출의 COMMIT 이 포털을 닫았다: 셋째 행을 가져오려 하면 34000 (invalid_cursor_name) 이다.
   */
  @Test
  void aMultiStatementSessionChangeDoesNotCarryOverAndPgjdbcHasRunEveryStatementAtExecute(
      @TempDir Path storeDir) throws Exception {
    String probeSql = "SELECT CAST(pg_backend_pid() AS text), current_setting('search_path')";
    String change = "SELECT 1; COMMIT; SET search_path TO qh_marker_schema";
    List<String> before;
    QueryFailedException changed;
    List<String> after;
    String pgjdbc;
    List<String> rawControl;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      before = probe(runtime.run(probeSql));
      changed = runtime.failure(ReadOnlyQuery.of(change));
      after = probe(runtime.run(probeSql));
      pgjdbc = observeMultipleResults(runtime);
      try (Connection raw = runtime.borrow();
          Statement statement = raw.createStatement()) {
        statement.execute("SET search_path TO qh_marker_schema");
        try (ResultSet rows = statement.executeQuery(probeSql)) {
          assertThat(rows.next()).isTrue();
          rawControl = List.of(rows.getString(1), rows.getString(2));
        }
        // 날것의 연결의 바꿈은 풀로 돌아가지만, 바로 아래에서 런타임을 닫아 풀째 버린다.
      }
    }
    System.out.printf(
        "[P1-12b] POSTGRESQL AC20 %s: before %s; %s -> %s; after %s; raw control %s%n"
            + "[P1-12b] POSTGRESQL pgjdbc multiple results: %s%n",
        probeSql, before, change, describe(changed), after, rawControl, pgjdbc);
    assertThat(describe(changed)).isEqualTo("MULTIPLE_STATEMENTS null/0");
    assertThat(after.get(0)).as("내보낸 뒤의 백엔드").isNotEqualTo(before.get(0));
    assertThat(after.get(1)).as("다음 조회의 search_path").isEqualTo(before.get(1));
    assertThat(rawControl.get(1)).as("대조: 같은 연결에서는 바꿈이 보인다").isEqualTo("qh_marker_schema");
    assertThat(pgjdbc)
        .isEqualTo(
            "execute=true, second result set=true, then=false, update count=0,"
                + " first result rows=[1, 2, failed 34000]");
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * P1-12b AC20 (F14, 사람의 결정 B5, Queen 결정 2026-12-09): 여러 문장의 마지막이 실패하면 pgjdbc 의 {@code execute()}
   * 가 던진다. 실패한 조회의 연결은 모든 DB 에서 풀에서 나간다 (Queen 의 정함 C2-R1. cycle 2 에는 PostgreSQL 전용 훅 {@code
   * evictsAfterExecuteFailure} 였다). 두 문자열 모두 실패의 분류를 고정하고, 다음 조회가 새 백엔드에서 처음 search_path 로 도는 것을
   * 본다. 대조: 실행기와 같은 조건(자동 커밋 끔)의 날것의 풀 연결에서 같은 문자열을 실행한 뒤 같은 연결의 search_path 를 관찰한 대로 고정한다 (내보내지
   * 않으면 남는가).
   */
  @Test
  void aMultiStatementCallWhoseTailFailsIsEvictedAndItsSessionChangeIsGone(@TempDir Path storeDir)
      throws Exception {
    String probeSql = "SELECT CAST(pg_backend_pid() AS text), current_setting('search_path')";
    List<String> tails =
        List.of(
            "SELECT 1; COMMIT; SET search_path TO qh_marker_schema; SELECT 1/0",
            "SELECT 1; COMMIT; SET search_path TO qh_marker_schema; COMMIT; SELECT 1/0");
    List<String> observed = new ArrayList<>();
    List<String> rawControls = new ArrayList<>();
    String defaultPath;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      List<String> before = probe(runtime.run(probeSql));
      defaultPath = before.get(1);
      for (String tail : tails) {
        QueryFailedException failure = runtime.failure(ReadOnlyQuery.of(tail));
        List<String> after = probe(runtime.run(probeSql));
        observed.add(
            describe(failure)
                + ", new backend="
                + !after.get(0).equals(before.get(0))
                + ", search_path="
                + after.get(1));
        before = after;
      }
      try (Connection raw = runtime.borrow()) {
        for (String tail : tails) {
          raw.setAutoCommit(false);
          String outcome;
          try (Statement statement = raw.createStatement()) {
            statement.execute(tail);
            outcome = "no failure";
          } catch (SQLException failure) {
            outcome = failure.getSQLState();
          }
          raw.rollback();
          String path;
          try (Statement statement = raw.createStatement();
              ResultSet rows = statement.executeQuery("SELECT current_setting('search_path')")) {
            assertThat(rows.next()).isTrue();
            path = rows.getString(1);
          }
          rawControls.add(outcome + ", search_path=" + path);
          try (Statement statement = raw.createStatement()) {
            statement.execute("RESET search_path");
          }
          raw.commit();
        }
      }
    }
    System.out.printf(
        "[P1-12b] POSTGRESQL AC20 failed tail %s: query path %s; raw control (autoCommit off) %s%n",
        tails, observed, rawControls);
    assertThat(observed)
        .containsExactly(
            "QUERY_FAILED 22012/0, new backend=true, search_path=" + defaultPath,
            "QUERY_FAILED 22012/0, new backend=true, search_path=" + defaultPath);
    assertThat(rawControls)
        .containsExactly(
            "22012, search_path=" + defaultPath, "22012, search_path=qh_marker_schema");
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("런타임을 닫은 뒤 세션").isZero();
  }

  /**
   * P1-12b 리뷰 C2-R4 (관찰만, 실행 전 검사는 더하지 않는다: 사람의 결정 B5): 마지막 ';' 뒤에 주석만 있는 조회({@code SELECT 1; --
   * note} 와 같은 자리의 블록 주석)가 조회 경로에서 어떻게 끝나는지, 소비자가 행을 받았는지, 그 연결을 내보냈는지(다음 조회의 백엔드가 다른가)를 관찰한 대로
   * 고정한다.
   */
  @Test
  void aTrailingCommentAfterTheLastSemicolonHasThePinnedOutcome(@TempDir Path storeDir) {
    String probeSql = "SELECT CAST(pg_backend_pid() AS text), current_setting('search_path')";
    List<String> queries = List.of("SELECT 1; -- note", "SELECT 1; /* note */");
    List<String> observed = new ArrayList<>();
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      for (String sql : queries) {
        List<String> before = probe(runtime.run(probeSql));
        Collected seen = new Collected();
        String outcome;
        try {
          QueryResultSummary summary = runtime.queries.run(runtime.id, ReadOnlyQuery.of(sql), seen);
          outcome = "rows=" + summary.rowCount();
        } catch (QueryFailedException failure) {
          assertThat(failure).hasNoCause();
          outcome = describe(failure) + " after rows=" + seen.rows.size();
        }
        List<String> after = probe(runtime.run(probeSql));
        observed.add(outcome + ", new backend=" + !after.get(0).equals(before.get(0)));
      }
    }
    System.out.printf("[P1-12b] POSTGRESQL C2-R4 trailing comment %s: %s%n", queries, observed);
    assertThat(observed)
        .containsExactly(
            "MULTIPLE_STATEMENTS null/0 after rows=0, new backend=true",
            "MULTIPLE_STATEMENTS null/0 after rows=0, new backend=true");
  }

  /** 실행기와 같은 조건으로 pgjdbc 의 여러 결과를 본다 (날것의 풀 연결, 끝에 되돌린다). */
  private static String observeMultipleResults(QueryRuntime runtime) throws SQLException {
    try (Connection raw = runtime.borrow()) {
      raw.setAutoCommit(false);
      try (PreparedStatement statement =
          raw.prepareStatement(
              "SELECT n FROM generate_series(1, 3) AS n; SELECT 2; COMMIT",
              ResultSet.TYPE_FORWARD_ONLY,
              ResultSet.CONCUR_READ_ONLY)) {
        statement.setFetchSize(2);
        boolean first = statement.execute();
        ResultSet rows = statement.getResultSet();
        boolean second = statement.getMoreResults(Statement.KEEP_CURRENT_RESULT);
        boolean then = statement.getMoreResults(Statement.KEEP_CURRENT_RESULT);
        int count = statement.getUpdateCount();
        List<String> read = new ArrayList<>();
        try {
          while (rows.next()) {
            read.add(rows.getString(1));
          }
        } catch (SQLException failure) {
          read.add("failed " + failure.getSQLState());
        }
        return "execute="
            + first
            + ", second result set="
            + second
            + ", then="
            + then
            + ", update count="
            + count
            + ", first result rows="
            + read;
      } finally {
        raw.rollback();
      }
    }
  }

  /**
   * P1-12b (리뷰 A-R3, 관찰): pgjdbc 의 getBigDecimal 은 numeric 의 NaN 과 ±Infinity 를 읽지 못한다. 그런 칸 하나가 조회
   * 전체를 실패시킨다 (값 모델은 바꾸지 않는다, DATABASE_SUPPORT 와 BACKLOG 에 적는다). 앞의 행은 이미 소비자에게 갔다. double
   * precision 의 NaN 은 읽힌다 (대조).
   */
  @Test
  void numericNanAndInfinityFailTheWholeQuery(@TempDir Path storeDir) {
    Map<String, String> single = new LinkedHashMap<>();
    Collected partial = new Collected();
    QueryFailedException mixed;
    Collected control;
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      for (String value : List.of("NaN", "Infinity", "-Infinity")) {
        single.put(
            value,
            describe(
                runtime.failure(ReadOnlyQuery.of("SELECT CAST('" + value + "' AS numeric) AS n"))));
      }
      mixed =
          runtime.failure(
              ReadOnlyQuery.of(
                  "SELECT n FROM (VALUES (1, CAST(1.5 AS numeric)), (2, CAST('NaN' AS numeric)))"
                      + " AS t (i, n) ORDER BY i"),
              partial);
      control = runtime.run("SELECT CAST('NaN' AS double precision) AS d");
    }
    System.out.printf(
        "[P1-12b] POSTGRESQL numeric special values: %s; [1.5, NaN] -> %s after %d row(s);"
            + " double precision NaN -> %s%n",
        single, describe(mixed), partial.rows.size(), show(control.rows.get(0).get(0)));
    assertThat(single)
        .containsExactly(
            Map.entry("NaN", "QUERY_FAILED 22003/0"),
            Map.entry("Infinity", "QUERY_FAILED 22003/0"),
            Map.entry("-Infinity", "QUERY_FAILED 22003/0"));
    assertThat(describe(mixed)).isEqualTo("QUERY_FAILED 22003/0");
    assertThat(mixed.kind()).isEqualTo(QueryFailureKind.QUERY_FAILED);
    assertThat(partial.rows)
        .as("NaN 앞의 행")
        .containsExactly(List.of(new QueryValue.Decimal(new BigDecimal("1.5"))));
    assertThat(control.rows.get(0).get(0)).isEqualTo(new QueryValue.Double(Double.NaN));
  }

  @Override
  String sessionCountSql() {
    return "SELECT COUNT(*) FROM pg_stat_activity WHERE usename = ?";
  }

  @Override
  String serverSleepSql(long seconds) {
    return "SELECT pg_sleep(" + seconds + ")";
  }

  @Override
  String readerPassword() {
    return READER_PASSWORD;
  }

  @Override
  String productNameFragment() {
    return "PostgreSQL";
  }

  /**
   * pgjdbc 는 비밀번호가 없을 때 .pgpass 를, service 옵션이 있을 때 pg_service.conf 를 읽는다. 맞는 비밀번호를 담은 두 파일을
   * 가리켜도(시스템 속성, 사용자 홈의 파일보다 앞선다) 틀린 비밀번호는 인증 실패이고 service 옵션은 거부된다.
   */
  @Test
  void pgpassAndServiceFilesAreNeverUsed() throws IOException {
    Path pgpass =
        Files.writeString(tmp.resolve("pgpass"), "*:*:*:" + READER + ":" + READER_PASSWORD + "\n");
    Path services =
        Files.writeString(
            tmp.resolve("pg_service.conf"),
            "[qh_it_service]\nhost="
                + SandboxContainers.connectHost()
                + "\nport="
                + mappedPort()
                + "\ndbname="
                + DATABASE
                + "\nuser="
                + READER
                + "\npassword="
                + READER_PASSWORD
                + "\n");
    String previousPass = System.setProperty("org.postgresql.pgpassfile", pgpass.toString());
    String previousService =
        System.setProperty("org.postgresql.pgservicefile", services.toString());
    try {
      ConnectionTestResult wrong =
          provider()
              .testConnection(
                  readerSettings(DATABASE, CONNECT_TIMEOUT, 1), password(throwawayPassword()));
      assertThat(wrong.failureKind()).isEqualTo(ConnectionFailureKind.AUTHENTICATION_FAILED);

      ConnectionSettings service =
          new ConnectionSettings(
              spi().type(),
              SandboxContainers.connectHost(),
              mappedPort(),
              DATABASE,
              READER,
              CONNECT_TIMEOUT,
              1,
              Map.of("service", "qh_it_service"));
      assertThat(provider().testConnection(service, password(throwawayPassword())).failureKind())
          .isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    } finally {
      restore("org.postgresql.pgpassfile", previousPass);
      restore("org.postgresql.pgservicefile", previousService);
    }
  }

  private static void restore(String key, String previous) {
    if (previous == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, previous);
    }
  }
}
