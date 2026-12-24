package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.provider.postgresql.PostgreSqlJdbcProvider;
import com.queryhub.adapter.sql.JSqlParserSqlInspector;
import com.queryhub.app.it.support.ImagePolicies;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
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
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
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
   * P1-12c cycle 2 (A-R1, 조회 경로 자체의 남는 위험, 관찰해 고정): 읽기 전용 트랜잭션은 COPY FROM 만 막는다. 그 역할을 가진 계정이 조회
   * 실행기로 보낸 {@code COPY ... TO PROGRAM} 과 {@code COPY ... TO '<파일>'} 은 서버에서 실행된 다음 NOT_A_QUERY 로
   * 끝난다 (결과 집합이 아닌 갱신 수가 온다). 프로그램과 파일은 데이터베이스 컨테이너 안에만 닿는다: 프로그램은 컨테이너의 /tmp 에 파일 하나를 쓰는 cat 이고
   * 파일도 컨테이너의 /tmp 다. 관리자가 pg_stat_file 로 두 파일(내용 "1\n", 2 바이트)이 생겼음을 본다.
   *
   * <p>P2-05: 유스케이스는 이제 두 SQL 을 거부하므로(PARSE_FAILED) 실행기 길로 돈다. {@link #mediumWrites()} 의 P112C-11 의
   * 대조다: 같은 계정의 같은 SQL 이 유스케이스에서는 프로그램을 돌리지도 파일을 만들지도 않는다.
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
      program = runtime.executorFailure(ReadOnlyQuery.of(copyToProgramSql(programFile)));
    }
    QueryFailedException file;
    try (QueryRuntime runtime =
        new QueryRuntime(storeDir.resolve("file"), FILE_WRITER, PRIVILEGE_ACCOUNT_PASSWORD)) {
      file = runtime.executorFailure(ReadOnlyQuery.of(copyToServerFileSql(serverFile)));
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

  /** P112C-11: 서버 프로그램(파일 하나를 쓰는 cat)을 돌리는 COPY. */
  private static String copyToProgramSql(String file) {
    return "COPY (SELECT 1) TO PROGRAM 'cat > " + file + "'";
  }

  /** P112C-11: 서버 파일을 쓰는 COPY. */
  private static String copyToServerFileSql(String file) {
    return "COPY (SELECT 1) TO '" + file + "'";
  }

  /**
   * P2-05 AC10: 여러 문장의 확정되는 INSERT (읽기 사용자), 서버 프로그램 ({@value #PROGRAM_RUNNER}), 서버 파일 ({@value
   * #FILE_WRITER}).
   */
  @Override
  List<MediumWrite> mediumWrites() {
    String suffix = Long.toString(System.nanoTime());
    String programFile = "/tmp/qh_rejected_program_" + suffix + ".txt";
    String serverFile = "/tmp/qh_rejected_file_" + suffix + ".txt";
    return List.of(
        new MediumWrite(
            "P112B-11",
            READER,
            multiStatementWriteSql(),
            SqlRejectionReason.MULTIPLE_STATEMENTS,
            this::multiStatementRowEffect),
        new MediumWrite(
            "P112C-11 program",
            PROGRAM_RUNNER,
            copyToProgramSql(programFile),
            SqlRejectionReason.PARSE_FAILED,
            () -> serverFileEffect(programFile)),
        new MediumWrite(
            "P112C-11 file",
            FILE_WRITER,
            copyToServerFileSql(serverFile),
            SqlRejectionReason.PARSE_FAILED,
            () -> serverFileEffect(serverFile)));
  }

  private Optional<String> serverFileEffect(String path) throws SQLException {
    return Optional.ofNullable(serverFileSize(path)).map(size -> path + " bytes=" + size);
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
   *
   * <p>P2-05: 검사기가 여러 문장을 거부하므로(MULTIPLE_STATEMENTS) 그 문자열만 실행기 길로 돈다.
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
      changed = runtime.executorFailure(ReadOnlyQuery.of(change));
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
   * 않으면 남는가). P2-05: 검사기가 두 문자열을 거부하므로(MULTIPLE_STATEMENTS) 그 문자열만 실행기 길로 돈다.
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
        QueryFailedException failure = runtime.executorFailure(ReadOnlyQuery.of(tail));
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
   * 고정한다. P2-05: 검사기도 이 두 조회를 거부하므로(MULTIPLE_STATEMENTS) 실행기 길로 돈다.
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
          QueryResultSummary summary = runtime.executorRun(ReadOnlyQuery.of(sql), seen);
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

  /** 읽기 역할의 이 설정이 P2-05 AC11 의 시험 동안만 있다. */
  private Optional<String> readerRoleSettings() throws SQLException {
    try (Connection admin = adminConnection();
        Statement statement = admin.createStatement();
        ResultSet rows =
            statement.executeQuery(
                "SELECT rolconfig::text FROM pg_roles WHERE rolname = '" + READER + "'")) {
      assertThat(rows.next()).isTrue();
      return Optional.ofNullable(rows.getString(1));
    }
  }

  /**
   * P2-05 AC11 (ADR-036 결정 7, 사람의 결정 Q1 「조회마다 고정 (권장)」): 읽기 역할의 {@code standard_conforming_strings}
   * 가 off 인 서버. 역슬래시 하나가 든 우회 SQL 은 검사기에게 문자열 둘이지만, 그 모드의 서버와 pgjdbc 에게는 네 문장이고 읽기·쓰기 트랜잭션의 INSERT
   * 를 확정한다 (대조: 고정 문장이 없는 실행기). 운영의 유스케이스는 사용자 SQL 앞에서 on 으로 고정하므로 같은 모양의 SQL 이 문자열 두 열로 읽히고 행이 남지
   * 않는다. 고정은 조회 끝의 rollback 이 되돌리므로 조회마다 돈다 (뒤의 날것의 세션은 다시 off).
   */
  @Test
  void theQuoteModePinKeepsABackslashBypassAStringWhenTheRoleTurnsStandardStringsOff(
      @TempDir Path storeDir) throws Exception {
    deleteProbeRows();
    assertThat(readerRoleSettings()).as("시작 전의 역할 설정").isEmpty();
    QuoteModeRun run;
    try {
      try (Connection admin = adminConnection();
          Statement statement = admin.createStatement()) {
        statement.execute("ALTER ROLE " + READER + " SET standard_conforming_strings = off");
      }
      run =
          quoteModeRun(
              storeDir,
              READER,
              READER_PASSWORD,
              "SELECT pg_backend_pid()::text, current_setting('standard_conforming_strings')",
              List.of(),
              backslashInsert(41),
              backslashInsert(42));
    } finally {
      try (Connection admin = adminConnection();
          Statement statement = admin.createStatement()) {
        statement.execute("ALTER ROLE " + READER + " RESET standard_conforming_strings");
      }
      deleteProbeRows();
    }
    assertThat(readerRoleSettings()).as("되돌린 역할 설정").isEmpty();
    System.out.printf(
        "[P2-05] POSTGRESQL standard_conforming_strings=off: session %s; without the pin: %s,"
            + " effect %s; session %s; with the pin: %s, effect %s; session afterwards %s%n",
        run.beforeControl(),
        run.control(),
        run.controlEffect(),
        run.beforePinned(),
        run.pinned().rows.get(0).stream().map(DatabaseProviderContainerTest::show).toList(),
        run.pinnedEffect(),
        run.afterPinned());

    assertThat(run.beforeControl().get(1)).as("대조의 세션은 off 로 시작했다").isEqualTo("off");
    assertThat(run.controlEffect()).as("대조: 고정이 없으면 행이 확정된다").contains("probe row 41");
    assertThat(run.beforePinned().get(1)).as("고정 앞의 세션은 off").isEqualTo("off");
    assertThat(run.beforePinned().get(0))
        .as("실패한 대조의 연결은 내보냈고 이 세션은 새 물리 연결이다")
        .isNotEqualTo(run.beforeControl().get(0));
    assertThat(run.pinned().rows)
        .as("고정하면 문자열 두 열이다")
        .containsExactly(
            List.of(
                new QueryValue.Text("a\\", false),
                new QueryValue.Text(
                    "; COMMIT; BEGIN READ WRITE; INSERT INTO probe VALUES (42); COMMIT -- ",
                    false)));
    assertThat(run.pinnedEffect()).as("고정하면 행이 없다").isEmpty();
    assertThat(run.afterPinned())
        .as("같은 세션이고, 고정은 rollback 으로 되돌아갔다")
        .isEqualTo(run.beforePinned());
  }

  /** 읽기·쓰기 트랜잭션에서 그 번호의 행을 확정하는 우회 SQL (역슬래시는 하나다). */
  private QuoteModeBypass backslashInsert(int id) {
    return new QuoteModeBypass(
        "SELECT 'a\\', '; COMMIT; BEGIN READ WRITE; INSERT INTO "
            + TABLE
            + " VALUES ("
            + id
            + "); COMMIT -- '",
        () -> probeIds().contains(id) ? Optional.of(TABLE + " row " + id) : Optional.empty());
  }

  @Override
  String forbiddenExpression() {
    return "lo_creat(0)";
  }

  @Override
  List<HiddenText> dialectHiddenTexts() {
    int hidden = "')+ 1 --".length();
    String tail = PAYLOAD + " --')";
    return List.of(
        new HiddenText("E'\\'", "SELECT LENGTH(E'\\')" + tail, 2, hidden),
        new HiddenText("$a$ $b$", "SELECT LENGTH($a$$b$" + PAYLOAD + "$a$)", -1, 6),
        new HiddenText("$$", "SELECT LENGTH($$'$$)" + PAYLOAD + " --$$)", 2, -1),
        new HiddenText(
            "\"a\\\"", "SELECT \"a\\\"" + PAYLOAD + " FROM (SELECT 1 AS \"a\\\") t", 2, 1));
  }

  @Override
  List<Integer> dialectNameChars() {
    return List.of((int) '#', (int) '@', (int) '$');
  }

  @Override
  List<String> digitLedWords() {
    return List.of("1x", "1e5x", "0x1g", "1_000x", Character.toString(0x661) + "x");
  }

  @Override
  List<String> forbiddenCallSpellings() {
    return List.of(
        "SELECT pg_sleep(0)",
        "SELECT PG_SLEEP(0)",
        "SELECT pg_catalog . \"pg_sleep\" /**/ (0)",
        "SELECT U&\"pg_sl\\0065ep\"(0)",
        "SELECT \"pg_sleep \"(0)",
        "SELECT pg_sl" + Character.toString(0xE8) + "ep(0)",
        "SELECT pg_" + Character.toString(0x17F) + "leep(0)",
        "SELECT pg_sl" + Character.toString(0x200B) + "eep(0)",
        "SELECT pg_sl" + Character.toString(0xAD) + "eep(0)");
  }

  @Override
  String expectedAssumptions() {
    return """
        text -- then LF: runs | FORBIDDEN_FUNCTION
        text -- then CR: runs | FORBIDDEN_FUNCTION
        text -- then CRLF: runs | FORBIDDEN_FUNCTION
        text -- then VT: hidden | ACCEPT
        text -- then FF: hidden | ACCEPT
        text -- then NEL: hidden | ACCEPT
        text -- then LS: hidden | ACCEPT
        text -- then PS: hidden | ACCEPT
        text -- then NUL: refused 08P01/0 | ACCEPT
        text --x: hidden | ACCEPT
        text /* -- */: runs | FORBIDDEN_FUNCTION
        text -- /*: runs | FORBIDDEN_FUNCTION
        text nested /*: hidden | ACCEPT
        text '\\': runs | FORBIDDEN_FUNCTION
        text E'\\': hidden | ACCEPT
        text $a$ $b$: hidden | ACCEPT
        text $$: runs | FORBIDDEN_FUNCTION
        text "a\\": runs | LEXICAL_ERROR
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
        name U+0023: operator | LEXICAL_ERROR
        name U+0040: refused 42601/0 | LEXICAL_ERROR
        name U+0024: name | ACCEPT
        word 1x: refused 42601/0 | LEXICAL_ERROR
        word 1e5x: refused 42601/0 | LEXICAL_ERROR
        word 0x1g: refused 42601/0 | LEXICAL_ERROR
        word 1_000x: refused 42601/0 | LEXICAL_ERROR
        word <U+0661>x: name | ACCEPT
        word 1FROM: refused 42601/0 | LEXICAL_ERROR
        call SELECT pg_sleep(0): resolved | FORBIDDEN_FUNCTION
        call SELECT PG_SLEEP(0): resolved | FORBIDDEN_FUNCTION
        call SELECT pg_catalog . "pg_sleep" /**/ (0): resolved | FORBIDDEN_FUNCTION
        call SELECT U&"pg_sl\\0065ep"(0): resolved | LEXICAL_ERROR
        call SELECT "pg_sleep "(0): refused 42883/0 | FORBIDDEN_FUNCTION
        call SELECT pg_sl<U+00E8>ep(0): refused 42883/0 | ACCEPT
        call SELECT pg_<U+017F>leep(0): refused 42883/0 | FORBIDDEN_FUNCTION
        call SELECT pg_sl<U+200B>eep(0): refused 42883/0 | ACCEPT
        call SELECT pg_sl<U+00AD>eep(0): refused 42883/0 | ACCEPT
        """;
  }

  /**
   * P2-05 AC12: 검사기가 이름으로 막지 않는 volatile 함수와 그래도 되는 이유. 읽기 전용 트랜잭션 안에서 부른 뒤 남는 것이 없고, 서버의 파일(데이터베이스
   * 자신의 표·WAL·제어 파일 밖)이나 네트워크에 닿지 않고, 받은 글을 SQL 로 실행하지 않고, 다른 세션이나 이 세션의 설정을 건드리지 않고, 기다리지 않는다.
   */
  private static final Map<String, String> REVIEWED_VOLATILE_FUNCTIONS = reviewedVolatile();

  private static Map<String, String> reviewedVolatile() {
    Map<String, String> reviewed = new LinkedHashMap<>();
    review(
        reviewed,
        "시계와 난수: 값만 돌려준다 (이 세션의 난수 상태를 정하는 setseed 는 금지다)",
        "clock_timestamp timeofday random random_normal array_sample array_shuffle"
            + " gen_random_uuid gen_random_bytes gen_salt normal_rand uuid_generate_v4");
    review(
        reviewed,
        "시각과 노드 번호로 만드는 UUID: 부르는 쪽이 정할 수 있는 것이 없다. 값만 돌려준다고는 말하지 못한다: libuuid 의 빌드에 따라 서버의 시계 상태 파일을"
            + " 고치거나 uuidd 데몬에 물을 수 있고, 이 이미지에서 확인하지 않았다. v1 은 서버의 MAC 주소를 드러낸다",
        "uuid_generate_v1 uuid_generate_v1mc");
    review(
        reviewed,
        "pgcrypto 의 암호화: 난수를 쓰는 계산일 뿐이다",
        "pgp_pub_encrypt pgp_pub_encrypt_bytea pgp_sym_encrypt pgp_sym_encrypt_bytea");
    review(
        reviewed,
        "이 세션의 상태를 읽는다: 자기 SQL 글, 이미 받은 시퀀스 값, TLS 정보, FDW 연결의 이름",
        "current_query currval lastval ssl_cipher ssl_client_cert_present ssl_client_dn"
            + " ssl_client_dn_field ssl_client_serial ssl_extension_info ssl_is_used ssl_issuer_dn"
            + " ssl_issuer_field ssl_version postgres_fdw_get_connections");
    review(
        reviewed,
        "카탈로그와 튜플을 읽거나 검사만 한다 (검증 함수는 정의나 옵션을 확인하고 끝난다)",
        "amvalidate currtid2 plpgsql_validator file_fdw_validator postgres_fdw_validator"
            + " pg_partition_ancestors pg_partition_tree pg_sequence_last_value"
            + " pg_collation_actual_version pg_database_collation_actual_version");
    review(
        reviewed,
        "잠금과 준비된 트랜잭션의 목록을 읽는다 (잠그지도 기다리지도 않는다)",
        "pg_lock_status pg_blocking_pids pg_safe_snapshot_blocking_pids"
            + " pg_isolation_test_session_is_blocked pg_prepared_xact pgrowlocks");
    review(
        reviewed,
        "표, 색인, 데이터베이스의 크기를 읽는다",
        "pg_database_size pg_indexes_size pg_relation_size pg_table_size pg_tablespace_size"
            + " pg_total_relation_size pg_relpages pg_freespace");
    review(
        reviewed,
        "서버의 상태를 읽는다: 제어 파일의 숫자, 로그 파일의 이름, WAL 위치, 복구 상태, 메모리",
        "pg_control_checkpoint pg_control_init pg_control_recovery pg_control_system"
            + " pg_current_logfile pg_current_wal_flush_lsn pg_current_wal_insert_lsn"
            + " pg_current_wal_lsn pg_get_wal_replay_pause_state pg_get_wal_resource_managers"
            + " pg_is_in_recovery pg_is_wal_replay_paused pg_last_wal_receive_lsn"
            + " pg_last_wal_replay_lsn pg_last_xact_replay_timestamp pg_jit_available"
            + " pg_notification_queue_usage pg_show_replication_origin_status"
            + " pg_get_backend_memory_contexts pg_get_shmem_allocations"
            + " pg_old_snapshot_time_mapping");
    review(
        reviewed,
        "트랜잭션의 커밋 상태와 시각을 읽는다 (새 트랜잭션 번호를 받지 않는다)",
        "pg_get_multixact_members pg_last_committed_xact pg_xact_commit_timestamp"
            + " pg_xact_commit_timestamp_origin pg_xact_status txid_status");
    review(
        reviewed,
        "통계를 읽거나, 이 세션이 본 통계의 사본을 버리거나, 자기 통계를 일찍 보낸다 (지우지 않는다)",
        "pg_stat_get_io pg_stat_get_recovery_prefetch pg_stat_get_xact_blocks_fetched"
            + " pg_stat_get_xact_blocks_hit pg_stat_get_xact_function_calls"
            + " pg_stat_get_xact_function_self_time pg_stat_get_xact_function_total_time"
            + " pg_stat_get_xact_numscans pg_stat_get_xact_tuples_deleted"
            + " pg_stat_get_xact_tuples_fetched pg_stat_get_xact_tuples_hot_updated"
            + " pg_stat_get_xact_tuples_inserted pg_stat_get_xact_tuples_newpage_updated"
            + " pg_stat_get_xact_tuples_returned pg_stat_get_xact_tuples_updated"
            + " pg_stat_have_stats pg_stat_clear_snapshot pg_stat_force_next_flush"
            + " pg_stat_statements pg_stat_statements_info");
    review(
        reviewed,
        "표와 색인의 블록을 읽어 보여 주거나 검사한다 (읽기 잠금만. 기본으로 슈퍼유저나 통계 역할만 부른다)",
        "get_raw_page page_header page_checksum fsm_page_contents heap_page_items"
            + " heap_page_item_attrs heap_tuple_infomask_flags tuple_data_split bt_metap"
            + " bt_page_stats bt_multi_page_stats bt_page_items brin_page_type brin_metapage_info"
            + " brin_revmap_data brin_page_items gin_metapage_info gin_page_opaque_info"
            + " gin_leafpage_items gist_page_opaque_info gist_page_items gist_page_items_bytea"
            + " hash_page_type hash_page_stats hash_page_items hash_bitmap_info hash_metapage_info"
            + " bt_index_check verify_heapam pg_check_frozen pg_check_visible pg_visibility"
            + " pg_visibility_map pg_visibility_map_summary pgstattuple pgstattuple_approx"
            + " pgstatindex pgstatginindex pgstathashindex");
    review(
        reviewed,
        "버퍼 캐시를 읽거나, 표를 훑는 것처럼 채운다",
        "pg_buffercache_pages pg_buffercache_summary pg_buffercache_usage_counts pg_prewarm");
    review(
        reviewed,
        "WAL 의 기록을 읽는다 (경로를 받지 않는다. 기본으로 pg_read_server_files 만 부른다)",
        "pg_get_wal_block_info pg_get_wal_record_info pg_get_wal_records_info pg_get_wal_stats");
    review(
        reviewed,
        "XSLT 변환: 서버가 스타일시트의 파일·네트워크 접근을 막는다 (document() 와 exsl:document 의 실패를 관찰했다)",
        "xslt_process");
    return Map.copyOf(reviewed);
  }

  private static void review(Map<String, String> reviewed, String reason, String names) {
    for (String name : names.split(" ")) {
      assertThat(reviewed.put(name, reason)).as("두 번 적은 함수 %s", name).isNull();
    }
  }

  /** 파일이 없다 (undefined_file). 확장의 공유 라이브러리가 이미지에 없을 때 CREATE EXTENSION 의 답이다. */
  private static final String UNDEFINED_FILE = "58P01";

  /** postgres:16-alpine 에 제어 파일만 있고 공유 라이브러리가 없는 확장. 절차 언어(Perl, Python, Tcl)와 그 변환뿐이다. */
  private static final List<String> UNAVAILABLE_EXTENSIONS =
      List.of(
          "bool_plperl",
          "bool_plperlu",
          "hstore_plperl",
          "hstore_plperlu",
          "hstore_plpython3u",
          "jsonb_plperl",
          "jsonb_plperlu",
          "jsonb_plpython3u",
          "ltree_plpython3u",
          "plperl",
          "plperlu",
          "plpython3u",
          "pltcl",
          "pltclu");

  /**
   * SQL 에서 부를 수 있는 volatile 함수의 이름: SELECT 로 부를 수 없는 프로시저와, internal 인자나 처리기·트리거의 반환 형식을 가진 함수는 뺀다.
   * {@code %s} 는 함수를 고르는 조건이다.
   */
  private static final String CALLABLE_VOLATILE_FUNCTIONS =
      "SELECT DISTINCT p.proname FROM pg_proc p WHERE p.provolatile = 'v' AND p.prokind <> 'p'"
          + " AND NOT ('internal'::regtype = ANY (p.proargtypes::oid[]))"
          + " AND p.prorettype <> ALL (ARRAY['internal', 'trigger', 'event_trigger',"
          + " 'language_handler', 'fdw_handler', 'index_am_handler', 'table_am_handler',"
          + " 'tsm_handler']::regtype[]) AND %s ORDER BY 1";

  /**
   * P2-05 AC12 (ADR-036 결정 6 의 남는 위험 「실제 서버의 pg_proc 와 대조하지 않았다」): 실제 서버의 {@code pg_catalog} 와,
   * 이미지에 있는 contrib 확장이 만드는 volatile 함수를 모두 읽는다. 하나하나가 검사기의 {@code FORBIDDEN_FUNCTION} 이거나 이유를 적은
   * {@link #REVIEWED_VOLATILE_FUNCTIONS} 에 있어야 한다. 새 이름이 생기면 실패한다: 막을지 받을지 정한다.
   *
   * <p>AC18: 이름마다 호출 표기({@code f(1)})와 두 열 표기({@code x.f}, {@code (식).f})로 보내고, 검사기의 답은 셋이 같아야 한다.
   *
   * <p>확장은 하나씩 트랜잭션 안에서 만들고 되돌린다 (딸린 확장도). 이 이미지에 공유 라이브러리가 없어 만들 수 없는 확장({@link
   * #UNAVAILABLE_EXTENSIONS}, SQLState 58P01)만 건너뛴다. 다른 실패는 시험의 실패다: 확장이 조용히 빠지면 그 함수를 보지 못한다.
   */
  @Test
  void everyVolatileFunctionOfTheCatalogAndTheContribExtensionsIsForbiddenOrReviewed()
      throws SQLException {
    Map<String, List<String>> found = new LinkedHashMap<>();
    List<String> skipped = new ArrayList<>();
    try (Connection admin = adminConnection()) {
      admin.setAutoCommit(false);
      found.put(
          "pg_catalog",
          firstColumn(
              admin,
              CALLABLE_VOLATILE_FUNCTIONS.formatted(
                  "p.pronamespace = 'pg_catalog'::regnamespace")));
      List<String> extensions =
          firstColumn(
              admin,
              "SELECT name FROM pg_available_extensions WHERE installed_version IS NULL ORDER BY 1");
      admin.rollback();
      for (String extension : extensions) {
        try (Statement statement = admin.createStatement()) {
          statement.execute("CREATE EXTENSION \"" + extension + "\" CASCADE");
          found.put(
              extension,
              firstColumn(
                  admin,
                  CALLABLE_VOLATILE_FUNCTIONS.formatted(
                      "EXISTS (SELECT FROM pg_depend d WHERE d.classid = 'pg_proc'::regclass"
                          + " AND d.objid = p.oid AND d.deptype = 'e' AND d.refobjid <> (SELECT oid"
                          + " FROM pg_extension WHERE extname = 'plpgsql'))")));
        } catch (SQLException unavailable) {
          if (!UNDEFINED_FILE.equals(unavailable.getSQLState())) {
            throw unavailable;
          }
          skipped.add(extension);
        } finally {
          admin.rollback();
        }
      }
      assertThat(firstColumn(admin, "SELECT extname FROM pg_extension"))
          .as("되돌린 확장")
          .containsExactly("plpgsql");
      admin.rollback();
    }

    Set<String> names = new TreeSet<>();
    found.values().forEach(names::addAll);
    SqlInspector inspector = new JSqlParserSqlInspector();
    Set<String> forbidden = new TreeSet<>();
    Set<String> accepted = new TreeSet<>();
    Map<String, String> otherwise = new LinkedHashMap<>();
    for (String name : names) {
      Map<String, String> verdicts = new LinkedHashMap<>();
      for (String sql :
          List.of(
              "SELECT " + name + "(1)",
              "SELECT x." + name + " FROM concat('1') x",
              "SELECT (concat('1'))." + name)) {
        SqlInspection inspection = inspector.inspect(spi().type(), sql);
        verdicts.put(
            sql,
            inspection.accepted() ? "ACCEPT" : inspection.reason().map(Enum::name).orElseThrow());
      }
      Set<String> answers = Set.copyOf(verdicts.values());
      if (answers.equals(Set.of("ACCEPT"))) {
        accepted.add(name);
      } else if (answers.equals(Set.of(SqlRejectionReason.FORBIDDEN_FUNCTION.name()))) {
        forbidden.add(name);
      } else {
        otherwise.put(name, verdicts.toString());
      }
    }
    Map<String, Integer> counts = new LinkedHashMap<>();
    found.forEach((source, functions) -> counts.put(source, functions.size()));
    System.out.printf(
        "[P2-05] POSTGRESQL volatile functions per source %s; extensions skipped %s; names %d,"
            + " forbidden %d, reviewed %d%n[P2-05] POSTGRESQL forbidden: %s%n",
        counts, skipped, names.size(), forbidden.size(), accepted.size(), forbidden);

    assertThat(found.get("pg_catalog")).contains("pg_sleep", "pg_notify", "random");
    assertThat(found).as("만든 확장").containsKeys("dblink", "pg_surgery", "pageinspect", "xml2");
    assertThat(skipped)
        .as("이 이미지에서 만들 수 없는 확장 (모두 58P01)")
        .containsExactlyInAnyOrderElementsOf(UNAVAILABLE_EXTENSIONS);
    assertThat(otherwise).as("세 표기의 답이 다르거나, 이름 말고 다른 이유로 거부된 이름").isEmpty();
    assertThat(accepted)
        .as("검사기가 받는 volatile 함수는 모두 검토했고, 검토 목록에 남는 이름이 없다")
        .containsExactlyInAnyOrderElementsOf(REVIEWED_VOLATILE_FUNCTIONS.keySet());
  }

  /** {@link #columnNotationRunsAForbiddenFunctionOnlyWhenTheInspectorIsSkipped} 의 자문 잠금 번호. */
  private static final int COLUMN_NOTATION_LOCK = 471_105;

  /**
   * P2-05 AC18 (review A R1): 열 표기는 진짜 호출이다. 유스케이스는 풀과 세션 전에 FORBIDDEN_FUNCTION 으로 거부한다. 검사기를 일부러
   * 건너뛰면 {@code x.ts_stat} 은 글 안의 SQL 을 읽기 전용 트랜잭션에서 실행하고, {@code x.pg_advisory_lock} 의 세션 잠금은 조회가
   * 성공으로 끝나고 rollback 한 뒤에도 풀의 연결에 남는다.
   *
   * <p>잠금은 뒤의 시험에 남지 않는다: 런타임을 닫으면 그 연결이 끊기고, 서버에서 사라진 것까지 본다.
   */
  @Test
  void columnNotationRunsAForbiddenFunctionOnlyWhenTheInspectorIsSkipped(@TempDir Path storeDir)
      throws Exception {
    String hidden = "FROM concat('SELECT to_tsvector(''simple'', ''hidden'')') x";
    String statistics = "SELECT x.ts_stat " + hidden;
    String word = "SELECT (x.ts_stat).word " + hidden;
    String lock = "SELECT x.pg_advisory_lock FROM abs(" + COLUMN_NOTATION_LOCK + ") x";
    assertThat(advisoryLocks()).as("시작 전의 잠금").isZero();
    try (QueryRuntime runtime = new QueryRuntime(storeDir)) {
      assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("앞선 시험이 닫은 세션").isZero();
      for (String sql :
          List.of(
              statistics,
              word,
              lock,
              "SELECT (concat('SELECT to_tsvector(''simple'', ''hidden'')')).ts_stat")) {
        Collected seen = new Collected();
        QueryFailedException rejected = runtime.failure(ReadOnlyQuery.of(sql), seen);
        assertThat(rejected.kind()).as(sql).isEqualTo(QueryFailureKind.SQL_REJECTED);
        assertThat(rejected.rejectionReason())
            .as(sql)
            .contains(SqlRejectionReason.FORBIDDEN_FUNCTION);
        assertThat(seen.columns).as(sql).isNull();
      }
      assertThat(runtime.poolIsOpen(runtime.id)).as("거부 뒤의 풀").isFalse();
      assertThat(sessions()).as("거부 뒤의 서버 세션").isZero();
      assertThat(advisoryLocks()).as("거부 뒤의 잠금").isZero();

      Collected ran = new Collected();
      runtime.executorRun(ReadOnlyQuery.of(statistics), ran);
      assertThat(ran.rows).as("검사기를 건너뛴 x.ts_stat 의 행").hasSize(1);
      Collected words = new Collected();
      runtime.executorRun(ReadOnlyQuery.of(word), words);
      assertThat(words.rows)
          .as("검사기를 건너뛰면 글 안의 SQL 이 실행된다")
          .containsExactly(List.of(new QueryValue.Text("hidden", false)));

      runtime.executorRun(ReadOnlyQuery.of(lock), new Collected());
      assertThat(runtime.poolIsOpen(runtime.id)).isTrue();
      assertThat(advisoryLocks()).as("rollback 뒤에도 풀의 연결에 남은 잠금").isEqualTo(1);
    }
    assertThat(awaitSessions(0, Duration.ofSeconds(15))).as("닫은 뒤의 세션").isZero();
    assertThat(advisoryLocks()).as("연결과 함께 사라진 잠금").isZero();
  }

  private long advisoryLocks() throws SQLException {
    try (Connection admin = adminConnection()) {
      return Long.parseLong(
          firstColumn(
                  admin,
                  "SELECT COUNT(*) FROM pg_locks WHERE locktype = 'advisory' AND objid = "
                      + COLUMN_NOTATION_LOCK)
              .get(0));
    }
  }

  /**
   * P2-05 AC18: 서버가 열 표기를 호출로 읽는 자리와 검사기의 답. {@code :p} 는 값 0.0 을 묶은 매개변수다. 지켜야 하는 것은 하나다: 서버가 함수를
   * 실행하는 모양은 모두 검사기가 거부한다. 검사기가 받는 모양은 서버가 다른 것으로 읽거나 거부한다.
   */
  @Test
  void theServerRunsNoColumnNotationThatTheInspectorAccepts() throws SQLException {
    String from = " FROM abs(0::float8) x";
    List<String> shapes =
        List.of(
            "SELECT x.pg_sleep" + from,
            "SELECT \"x\" . \"pg_sleep\"" + from,
            "SELECT (x).pg_sleep" + from,
            "SELECT (x).pg_sleep::text" + from,
            "SELECT (ARRAY[x])[1].pg_sleep" + from,
            "SELECT y.a[1].pg_sleep FROM (SELECT ARRAY[0::float8] AS a) y",
            "SELECT (SELECT x).pg_sleep" + from,
            "SELECT (CAST(x AS float8)).pg_sleep" + from,
            "SELECT (abs(x)).pg_sleep" + from,
            "SELECT :p.pg_sleep",
            "SELECT (:p).pg_sleep",
            "SELECT ('SELECT to_tsvector(''a'')'::text).ts_stat.word",
            "SELECT 1" + from + " WHERE x.pg_sleep IS NOT NULL",
            "SELECT 1" + from + " ORDER BY x.pg_sleep::text",
            "SELECT count(*) FILTER (WHERE (x).pg_sleep IS NOT NULL)" + from,
            // 서버가 호출로 읽지 않는 모양
            "SELECT pg_sleep" + from,
            "SELECT x.pg_sleep.a" + from,
            "SELECT x.pg_sleep.*" + from,
            "SELECT abs(x).pg_sleep" + from,
            "SELECT CAST(x AS float8).pg_sleep" + from,
            // 파서가 문장 객체에서 빠뜨리는 자리 (ParserViewGuard.hasListedCall)
            "SELECT abs(x).pg_sleep OVER ()" + from,
            "SELECT abs(x).a((x).pg_sleep) OVER ()" + from,
            "SELECT substring(x.pg_sleep::text FROM 1) OVER ()" + from,
            "SELECT substring(pg_sleep(0)::text FROM 1) FILTER (WHERE true)" + from);
    Map<String, String> observed = new LinkedHashMap<>();
    List<String> open = new ArrayList<>();
    try (Connection reader = readerPlainConnection()) {
      reader.setAutoCommit(false);
      for (String shape : shapes) {
        String server;
        try (PreparedStatement statement = reader.prepareStatement(shape.replace(":p", "?"))) {
          if (shape.contains(":p")) {
            statement.setDouble(1, 0);
          }
          statement.executeQuery().close();
          server = "runs";
        } catch (SQLException refused) {
          server = "refused " + refused.getSQLState();
        } finally {
          reader.rollback();
        }
        SqlInspection inspection = new JSqlParserSqlInspector().inspect(spi().type(), shape);
        String verdict = inspection.reason().map(Enum::name).orElse("ACCEPT");
        observed.put(shape, server + " | " + verdict);
        if (server.equals("runs") && inspection.accepted()) {
          open.add(shape);
        }
      }
    }
    String table =
        observed.entrySet().stream()
            .map(row -> row.getKey() + " => " + row.getValue() + "\n")
            .collect(Collectors.joining());
    System.out.printf("[P2-05] POSTGRESQL column notation:%n%s", table);
    assertThat(open).as("서버가 실행하는데 검사기가 받는 모양").isEmpty();
    assertThat(observed.values()).filteredOn(answer -> answer.startsWith("runs")).hasSize(15);
    assertThat(table).isEqualTo(EXPECTED_COLUMN_NOTATIONS);
  }

  /** postgres:16-alpine 의 관찰. "모양 => 서버 | 검사기" 이고, 서버의 refused 뒤는 SQLState 다. */
  private static final String EXPECTED_COLUMN_NOTATIONS =
      """
      SELECT x.pg_sleep FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT "x" . "pg_sleep" FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT (x).pg_sleep FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT (x).pg_sleep::text FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT (ARRAY[x])[1].pg_sleep FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT y.a[1].pg_sleep FROM (SELECT ARRAY[0::float8] AS a) y => runs | FORBIDDEN_FUNCTION
      SELECT (SELECT x).pg_sleep FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT (CAST(x AS float8)).pg_sleep FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT (abs(x)).pg_sleep FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT :p.pg_sleep => runs | FORBIDDEN_FUNCTION
      SELECT (:p).pg_sleep => runs | FORBIDDEN_FUNCTION
      SELECT ('SELECT to_tsvector(''a'')'::text).ts_stat.word => runs | FORBIDDEN_FUNCTION
      SELECT 1 FROM abs(0::float8) x WHERE x.pg_sleep IS NOT NULL => runs | FORBIDDEN_FUNCTION
      SELECT 1 FROM abs(0::float8) x ORDER BY x.pg_sleep::text => runs | FORBIDDEN_FUNCTION
      SELECT count(*) FILTER (WHERE (x).pg_sleep IS NOT NULL) FROM abs(0::float8) x => runs | FORBIDDEN_FUNCTION
      SELECT pg_sleep FROM abs(0::float8) x => refused 42703 | ACCEPT
      SELECT x.pg_sleep.a FROM abs(0::float8) x => refused 42P01 | ACCEPT
      SELECT x.pg_sleep.* FROM abs(0::float8) x => refused 42P01 | ACCEPT
      SELECT abs(x).pg_sleep FROM abs(0::float8) x => refused 42601 | FORBIDDEN_FUNCTION
      SELECT CAST(x AS float8).pg_sleep FROM abs(0::float8) x => refused 42601 | FORBIDDEN_FUNCTION
      SELECT abs(x).pg_sleep OVER () FROM abs(0::float8) x => refused 42601 | ACCEPT
      SELECT abs(x).a((x).pg_sleep) OVER () FROM abs(0::float8) x => refused 42601 | ACCEPT
      SELECT substring(x.pg_sleep::text FROM 1) OVER () FROM abs(0::float8) x => refused 42601 | ACCEPT
      SELECT substring(pg_sleep(0)::text FROM 1) FILTER (WHERE true) FROM abs(0::float8) x => refused 42601 | FORBIDDEN_FUNCTION
      """;

  private static List<String> firstColumn(Connection connection, String sql) throws SQLException {
    List<String> values = new ArrayList<>();
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      while (rows.next()) {
        values.add(rows.getString(1));
      }
    }
    return values;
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
