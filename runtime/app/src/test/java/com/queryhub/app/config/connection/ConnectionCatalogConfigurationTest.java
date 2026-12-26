package com.queryhub.app.config.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcQueryExecutor;
import com.queryhub.adapter.dbprovider.provider.mariadb.MariaDbJdbcProvider;
import com.queryhub.adapter.dbprovider.provider.postgresql.PostgreSqlJdbcProvider;
import com.queryhub.adapter.sql.JSqlParserSqlInspector;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.config.metadata.MetadataDatabaseAutoConfiguration;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.application.connection.ConnectionPools;
import com.queryhub.application.connection.ConnectionRepository;
import com.queryhub.application.connection.DatabaseProvider;
import com.queryhub.application.connection.TestConnectionUseCase;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RowConsumer;
import com.queryhub.application.query.RunReadOnlyQueryUseCase;
import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.application.sqldefinition.SqlDefinitionCatalog;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionName;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.query.QueryValue;
import com.queryhub.domain.query.ReadOnlyQuery;
import com.queryhub.domain.sql.SqlRejectionReason;
import com.zaxxer.hikari.HikariDataSource;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.sql.DataSource;
import net.sf.jsqlparser.expression.CastExpression;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.InfrastructureProxy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P1-08b T5: 접속 정보 저장의 앱 조립을 실제 Metadata 저장소(임시 데이터 디렉터리의 SQLite)와 실제 AES-GCM 암호기로 시험한다.
 *
 * <ul>
 *   <li>트랜잭션 관리자는 하나이고 BEGIN 실패를 되돌리는 관리자다. 저장소가 그 관리자를 쓴다 (Queen 결정 1).
 *   <li>AC8: 묶인 필드를 SQL 로 바꾸거나 암호문을 다른 행으로 옮기면 testStored 가 PASSWORD_DAMAGED 이고 Provider 를 부르지 않는다.
 *       묶이지 않은 필드는 바꿔도 복호화된다.
 *   <li>AC14 (3): Provider 가 접속을 시험하는 동안 Metadata 풀의 활성 연결은 0 이고 다른 스레드의 create 가 커밋된다.
 *   <li>AC15: 실제 HikariConnectionPools 의 풀은 고친 뒤와 지운 뒤 닫혀 있다.
 *   <li>카탈로그의 System.Logger 로그가 앱의 Logback 출력에 WARN 으로 나온다 (Queen 결정 2).
 *   <li>AC3: 연결 정보를 쓴 뒤에도 저장소 파일은 0600, 데이터 디렉터리는 0700 이다.
 *   <li>P2-05 AC7: 앱의 조회 유스케이스는 실제 SQL 검사기로 SQL Server 의 여러 문장 batch(BACKLOG P112C-1)를 복호화와 풀보다 먼저
 *       거부한다. SQL 의 글은 가장 낮은 수준의 로그에도 없다.
 * </ul>
 *
 * <p>컨텍스트 하나를 클래스 동안 쓴다 (desktop, 127.0.0.1, 포트 0). 비밀번호는 실행마다 새로 만드는 UUID 값이다. 업무 DB 에 접속하지 않는다:
 * 시험 Provider 가 접속 시험을 대신하고, 풀은 열 때 접속하지 않는다.
 */
class ConnectionCatalogConfigurationTest {

  @TempDir static Path tmp;

  private static ConfigurableApplicationContext context;

  @BeforeAll
  static void startRuntime() throws Exception {
    TestSqlite.loadNativeOnce();
    context = start(tmp.resolve("data"));
  }

  @AfterAll
  static void stopRuntime() {
    if (context != null) {
      context.close();
    }
  }

  static ConfigurableApplicationContext start(Path dataDir, String... properties) {
    return new SpringApplicationBuilder(QueryHubApplication.class)
        .web(WebApplicationType.SERVLET)
        .profiles("desktop")
        .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
        .properties(properties)
        .initializers(TestComponentScanExclusion::register)
        .run("--server.address=127.0.0.1", "--server.port=0", "--queryhub.data-dir=" + dataDir);
  }

  // ---- 조립 ----

  @Test
  void theContextHasOneGuardedTransactionManagerOverTheMetadataPoolAndTheRepositoryUsesIt() {
    DataSource metadataPool = context.getBean(DataSource.class);
    assertThat(context.getBeanNamesForType(TransactionManager.class))
        .as("트랜잭션 관리자는 하나뿐이다 (Boot 의 자동 구성은 물러난다)")
        .containsExactly("transactionManager");
    PlatformTransactionManager manager = context.getBean(PlatformTransactionManager.class);

    assertThat(manager).isInstanceOf(JdbcTransactionManager.class);
    DataSource managed = ((JdbcTransactionManager) manager).getDataSource();
    assertThat(managed)
        .as("BEGIN 실패를 되돌리는 감싸기 (JdbcConnectionRepository.BeginGuardDataSource)")
        .isNotSameAs(metadataPool)
        .isInstanceOf(InfrastructureProxy.class);
    assertThat(((InfrastructureProxy) managed).getWrappedObject())
        .as("감싼 DataSource 는 Metadata 저장소 풀이다")
        .isSameAs(metadataPool)
        .isInstanceOf(HikariDataSource.class);

    ConnectionRepository repository = context.getBean(ConnectionRepository.class);
    assertThat(repository)
        .extracting("transactions")
        .isInstanceOfSatisfying(
            TransactionTemplate.class,
            template -> assertThat(template.getTransactionManager()).isSameAs(manager));
    assertThat(context.getBean(ConnectionCatalog.class))
        .extracting("repository", "cipher", "providers", "pools")
        .containsExactly(
            repository,
            context.getBean(SecretCipher.class),
            context.getBean(TestConnectionUseCase.class),
            context.getBean(ConnectionPools.class));
    assertThat(context.getBean(TransactionTemplate.class).getTransactionManager())
        .as("Boot 의 TransactionTemplate 도 같은 관리자를 쓴다")
        .isSameAs(manager);
    assertThat(context.getBeansOfType(StoredPasswordKeyReport.class)).hasSize(1);

    // P1-12b F12, P2-05: 조회 유스케이스는 이 카탈로그와 DatabaseProviderConfiguration 의 검사기 하나, 실행기 하나로 만든다.
    assertThat(context.getBeanNamesForType(SqlInspector.class)).hasSize(1);
    SqlInspector inspector = context.getBean(SqlInspector.class);
    assertThat(inspector).isInstanceOf(JSqlParserSqlInspector.class);
    assertThat(context.getBeanNamesForType(QueryExecutor.class)).hasSize(1);
    QueryExecutor executor = context.getBean(QueryExecutor.class);
    assertThat(executor).isInstanceOf(JdbcQueryExecutor.class);
    assertThat(context.getBeanNamesForType(RunReadOnlyQueryUseCase.class)).hasSize(1);
    assertThat(context.getBean(RunReadOnlyQueryUseCase.class))
        .extracting("catalog", "inspector", "executor")
        .containsExactly(context.getBean(ConnectionCatalog.class), inspector, executor);

    // P2-06b: 정의 저장소도 같은 관리자, JdbcClient, 시계를 쓰고, 유스케이스는 위의 카탈로그와 검사기를 쓴다.
    assertThat(context.getBeanNamesForType(SqlDefinitionRepository.class)).hasSize(1);
    SqlDefinitionRepository definitions = context.getBean(SqlDefinitionRepository.class);
    assertThat(definitions)
        .extracting("transactions")
        .isInstanceOfSatisfying(
            TransactionTemplate.class,
            template -> assertThat(template.getTransactionManager()).isSameAs(manager));
    assertThat(definitions)
        .extracting("jdbcClient", "clock")
        .containsExactly(context.getBean(JdbcClient.class), context.getBean(Clock.class));
    assertThat(context.getBeanNamesForType(SqlDefinitionCatalog.class)).hasSize(1);
    assertThat(context.getBean(SqlDefinitionCatalog.class))
        .extracting("repository", "connections", "inspector")
        .containsExactly(definitions, context.getBean(ConnectionCatalog.class), inspector);
  }

  /**
   * P112C-1 의 batch 네 개와 고정된 이유. adapter-sql 의 MediumWritePathsCorpusTest 와 같은 글이다 (시험 클래스를 서로 보지
   * 못한다).
   */
  static Stream<Arguments> sqlServerWriteBatches() {
    return Stream.of(
        Arguments.of(
            "SELECT 1; COMMIT; INSERT INTO probe VALUES (21)",
            SqlRejectionReason.MULTIPLE_STATEMENTS),
        Arguments.of(
            "SELECT 1; SET IMPLICIT_TRANSACTIONS OFF; INSERT INTO probe VALUES (21)",
            SqlRejectionReason.MULTIPLE_STATEMENTS),
        Arguments.of("SELECT 1 COMMIT INSERT INTO t VALUES (1)", SqlRejectionReason.PARSE_FAILED),
        Arguments.of(
            "SELECT 1 SET IMPLICIT_TRANSACTIONS OFF INSERT INTO t VALUES (1)",
            SqlRejectionReason.PARSE_FAILED));
  }

  /**
   * P2-05 AC7 (P112C-1, SQL Server 컨테이너 없이 단위 시험으로만 본다, 사람의 결정 R11): 저장된 SQL Server 접속 정보로 보낸 쓰기
   * batch 는 실제 검사기가 고정된 이유로 거부하고, 실제 풀 관리자에 그 접속의 풀이 열리지 않는다. 저장된 암호문을 복호화할 수 없게 바꿔도 답이 같다: 복호화하지
   * 않았다. 대조로 받은 SELECT 는 복호화까지 가서 PASSWORD_DAMAGED 다 (받은 SELECT 가 이 종류의 풀을 여는 것은 {@link
   * #theAppsQueryUseCaseRunsThroughTheCatalogTheRealPoolsAndTheRealExecutor} 가 본다).
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("sqlServerWriteBatches")
  void aSqlServerWriteBatchIsRejectedBeforeDecryptionAndNoPoolOpens(
      String batch, SqlRejectionReason reason) throws Exception {
    RunReadOnlyQueryUseCase queries = context.getBean(RunReadOnlyQueryUseCase.class);
    HikariConnectionPools pools = context.getBean(HikariConnectionPools.class);
    CountingConsumer consumer = new CountingConsumer();
    StoredConnection mssql = createSqlServer(closedLocalPort());
    try {
      assertSqlRejected(
          catchThrowable(() -> queries.run(mssql.id(), ReadOnlyQuery.of(batch), consumer)), reason);
      assertThat(pools.isOpen(mssql.id())).as("거부한 SQL 뒤의 풀").isFalse();

      // 다른 행의 암호문은 문맥(AAD)이 달라서 복호화할 수 없다 (저장소의 CHECK 는 저장 형식이 아닌 값을 받지 않는다).
      setEncryptedPassword(mssql, encryptedPassword(createSqlServer(closedLocalPort())));
      assertSqlRejected(
          catchThrowable(() -> queries.run(mssql.id(), ReadOnlyQuery.of(batch), consumer)), reason);
      assertThatThrownBy(() -> queries.run(mssql.id(), ReadOnlyQuery.of("SELECT 1"), consumer))
          .as("대조: 받은 SQL 은 복호화한다")
          .isInstanceOfSatisfying(
              ConnectionCatalogException.class,
              failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_DAMAGED));
      assertThat(pools.isOpen(mssql.id())).isFalse();
      assertThat(consumer.calls).as("소비자 호출").hasValue(0);
    } finally {
      pools.close(mssql.id());
    }
  }

  /**
   * P2-05 AC5: 실제 빈으로 거부한 SQL 의 글은 루트 수준이 TRACE 여도 로그에 없다. application.yml 의 {@code
   * logging.level.net.sf.jsqlparser: off} 가 하는 일도 본다: JSqlParser 가 읽은 글을 남기는 자리({@code
   * CastExpression.DataType.from}, 검사기는 지금 닿지 않는다)를 직접 불러도 기록이 없고, 그 설정을 걷으면 같은 호출이 글을 남긴다.
   */
  @Test
  void aRejectedSqlLeavesNoTextInTheAppsLogsEvenAtTrace() throws Exception {
    String marker = "qh_marker_p205";
    RunReadOnlyQueryUseCase queries = context.getBean(RunReadOnlyQueryUseCase.class);
    StoredConnection mssql = createSqlServer(closedLocalPort());
    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    Logger parser = (Logger) LoggerFactory.getLogger("net.sf.jsqlparser");
    Level rootLevel = root.getLevel();
    Level parserLevel = parser.getLevel();
    assertThat(parserLevel).as("application.yml 의 설정").isEqualTo(Level.OFF);
    ListAppender<ILoggingEvent> captured = new ListAppender<>();
    captured.start();
    root.addAppender(captured);
    root.setLevel(Level.TRACE);
    try {
      for (String sql :
          List.of(
              "SELECT 1; INSERT INTO " + marker + " VALUES (1)",
              "SELECT 1 COMMIT INSERT INTO " + marker + " VALUES (1)",
              "SELECT a INTO " + marker + " FROM t",
              "SELECT CAST(a AS " + marker + ") FROM t FOR UPDATE")) {
        Throwable thrown =
            catchThrowable(
                () -> queries.run(mssql.id(), ReadOnlyQuery.of(sql), new CountingConsumer()));
        assertThat(thrown)
            .isInstanceOfSatisfying(
                QueryFailedException.class,
                failure -> {
                  assertThat(failure.kind()).isEqualTo(QueryFailureKind.SQL_REJECTED);
                  assertThat(failure.toString()).doesNotContain(marker);
                })
            .hasNoCause();
      }
      CastExpression.DataType.from(marker);
      assertThat(messages(captured)).noneMatch(message -> message.contains(marker));

      parser.setLevel(null);
      CastExpression.DataType.from(marker);
      assertThat(messages(captured))
          .as("대조: 설정이 없으면 같은 호출이 글을 남기고, 이 처리기가 그것을 받는다")
          .anyMatch(message -> message.contains(marker));
    } finally {
      parser.setLevel(parserLevel);
      root.setLevel(rootLevel);
      root.detachAppender(captured);
      captured.stop();
    }
  }

  /**
   * P2-05 AC20 (review A R5): application.yml 은 SQL 을 로그로 남기는 네 드라이버의 로거를 WARN 으로 고정한다. 루트가 TRACE
   * 여도 드라이버가 SQL 을 남기는 수준은 꺼져 있고 경고는 켜져 있다. java.util.logging 을 쓰는 드라이버는 자기 로거의 수준도 그렇다 (ojdbc 에는
   * CONFIG 로 SQL 을 남기는 자리가 있다). 실제 서버의 증명은 통합 시험
   * anAcceptedSqlStaysOutOfTheLogsWhenTheRootLevelIsTrace 다.
   */
  @Test
  void theDriverLoggersStayAtWarnWhenTheRootLevelIsTrace() {
    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    Level rootLevel = root.getLevel();
    root.setLevel(Level.TRACE);
    try {
      for (String name :
          List.of(
              "org.mariadb.jdbc.client.impl.StandardClient",
              "org.postgresql.core.v3.QueryExecutorImpl",
              "oracle.jdbc.driver",
              "com.microsoft.sqlserver.jdbc.internals.SQLServerStatement")) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        assertThat(logger.getEffectiveLevel()).as(name).isEqualTo(Level.WARN);
        java.util.logging.Logger jul = java.util.logging.Logger.getLogger(name);
        assertThat(jul.isLoggable(java.util.logging.Level.INFO)).as("%s INFO", name).isFalse();
        assertThat(jul.isLoggable(java.util.logging.Level.CONFIG)).as("%s CONFIG", name).isFalse();
        assertThat(jul.isLoggable(java.util.logging.Level.WARNING)).as("%s WARNING", name).isTrue();
      }
      assertThat(LoggerFactory.getLogger("com.zaxxer.hikari").isTraceEnabled())
          .as("대조: 수준을 고정하지 않은 로거는 루트를 따른다")
          .isTrue();
    } finally {
      root.setLevel(rootLevel);
    }
  }

  private static List<String> messages(ListAppender<ILoggingEvent> captured) {
    List<String> messages = new ArrayList<>();
    for (ILoggingEvent event : List.copyOf(captured.list)) {
      messages.add(event.getFormattedMessage());
      if (event.getThrowableProxy() != null) {
        messages.add(event.getThrowableProxy().getClassName());
        messages.add(String.valueOf(event.getThrowableProxy().getMessage()));
      }
    }
    return messages;
  }

  private static void assertSqlRejected(Throwable thrown, SqlRejectionReason reason) {
    assertThat(thrown)
        .isInstanceOfSatisfying(
            QueryFailedException.class,
            failure -> {
              assertThat(failure.kind()).isEqualTo(QueryFailureKind.SQL_REJECTED);
              assertThat(failure.rejectionReason()).contains(reason);
            })
        .hasNoCause();
  }

  private static StoredConnection createSqlServer(int port) {
    return context
        .getBean(ConnectionCatalog.class)
        .create(
            new ConnectionInput(
                "query-mssql-" + UUID.randomUUID(),
                DatabaseType.MSSQL,
                "127.0.0.1",
                port,
                "app",
                "qh_user",
                Duration.ofSeconds(1),
                1,
                Map.of(),
                true),
            password());
  }

  private static int closedLocalPort() throws Exception {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static void setEncryptedPassword(StoredConnection stored, String value) {
    int updated =
        jdbc()
            .sql(
                "UPDATE database_connection SET encrypted_password = :value"
                    + " WHERE connection_id = :id")
            .param("value", value)
            .param("id", id(stored))
            .update();
    assertThat(updated).isEqualTo(1);
  }

  /** 불린 수만 세는 소비자. */
  private static final class CountingConsumer implements RowConsumer {
    final AtomicInteger calls = new AtomicInteger();

    @Override
    public void columns(List<ColumnInfo> columns) {
      calls.incrementAndGet();
    }

    @Override
    public Next row(List<QueryValue> values) {
      calls.incrementAndGet();
      return Next.CONTINUE;
    }
  }

  /**
   * P1-12b F12: 앱의 조회 유스케이스가 카탈로그, 실제 풀 관리자, 실제 실행기로 이어진다. 업무 DB 는 없다. PostgreSQL 과 SQL Server
   * (P1-12c F13 부터, 그 전에는 풀을 열지 않는 UNSUPPORTED_DATABASE_TYPE 이었다) 모두 카탈로그가 그 행 버전의 풀을 열고(열 때 접속하지
   * 않는다) 실행기가 빌리려다 닫힌 로컬 포트라서 CONNECTION_FAILED. 어느 경우에도 소비자는 불리지 않는다.
   */
  @Test
  void theAppsQueryUseCaseRunsThroughTheCatalogTheRealPoolsAndTheRealExecutor() throws Exception {
    RunReadOnlyQueryUseCase queries = context.getBean(RunReadOnlyQueryUseCase.class);
    HikariConnectionPools pools = context.getBean(HikariConnectionPools.class);
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }
    AtomicInteger consumerCalls = new AtomicInteger();
    RowConsumer consumer =
        new RowConsumer() {
          @Override
          public void columns(List<ColumnInfo> columns) {
            consumerCalls.incrementAndGet();
          }

          @Override
          public Next row(List<QueryValue> values) {
            consumerCalls.incrementAndGet();
            return Next.CONTINUE;
          }
        };
    ReadOnlyQuery query = ReadOnlyQuery.of("SELECT 1");

    StoredConnection mssql =
        context
            .getBean(ConnectionCatalog.class)
            .create(
                new ConnectionInput(
                    "query-mssql-" + UUID.randomUUID(),
                    DatabaseType.MSSQL,
                    "127.0.0.1",
                    closedPort,
                    "app",
                    "qh_user",
                    Duration.ofSeconds(1),
                    1,
                    Map.of(),
                    true),
                password());
    try {
      assertThatThrownBy(() -> queries.run(mssql.id(), query, consumer))
          .isInstanceOfSatisfying(
              QueryFailedException.class,
              failure -> assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED))
          .hasNoCause();
      assertThat(pools.isOpen(mssql.id())).as("P1-12c: 카탈로그가 연 SQL Server 풀").isTrue();
      assertThat(consumerCalls).as("소비자 호출").hasValue(0);
    } finally {
      pools.close(mssql.id());
    }

    StoredConnection postgres =
        context
            .getBean(ConnectionCatalog.class)
            .create(
                new ConnectionInput(
                    "query-pg-" + UUID.randomUUID(),
                    DatabaseType.POSTGRESQL,
                    "127.0.0.1",
                    closedPort,
                    "qh",
                    "qh_user",
                    Duration.ofSeconds(1),
                    1,
                    Map.of(),
                    true),
                password());
    try {
      assertThatThrownBy(() -> queries.run(postgres.id(), query, consumer))
          .isInstanceOfSatisfying(
              QueryFailedException.class,
              failure -> assertThat(failure.kind()).isEqualTo(QueryFailureKind.CONNECTION_FAILED))
          .hasNoCause();
      assertThat(pools.isOpen(postgres.id())).as("카탈로그가 연 풀").isTrue();
      assertThat(consumerCalls).as("소비자 호출").hasValue(0);
    } finally {
      pools.close(postgres.id());
    }
  }

  /**
   * P1-10 AC4, P1-11 AC12: 앱의 Provider 로 만든 유스케이스(컨텍스트의 빈)는 {@link DatabaseType} 의 네 종류를 모두 다룬다.
   * 그래서 앱에서는 UNSUPPORTED_DATABASE_TYPE 경로에 닿지 않는다 (그 경로는 application 계층 시험 ConnectionCatalogTest,
   * TestConnectionUseCaseTest 가 자기 Provider 묶음으로 확인한다). ORACLE 과 MSSQL 은 실제 Provider 의 검사와 TLS 순서를
   * 쓰고, 닫힌 로컬 포트라 UNREACHABLE 이다.
   */
  @Test
  void theAppsUseCaseHandlesEveryDatabaseTypeIncludingOracleAndMssql() throws Exception {
    TestConnectionUseCase useCase = context.getBean(TestConnectionUseCase.class);
    assertThat(useCase.supportedTypes())
        .containsExactlyInAnyOrder(
            DatabaseType.POSTGRESQL, DatabaseType.MARIADB, DatabaseType.ORACLE, DatabaseType.MSSQL)
        .as("Provider 가 없는 DatabaseType 이 없다")
        .containsExactlyInAnyOrder(DatabaseType.values());
    int closedPort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closedPort = socket.getLocalPort();
    }

    ConnectionSettings oracle =
        new ConnectionSettings(
            DatabaseType.ORACLE,
            "127.0.0.1",
            closedPort,
            "FREEPDB1",
            "qh_reader",
            Duration.ofSeconds(3),
            1,
            Map.of("sslMode", "verify-full"));
    useCase.checkSettings(oracle);
    assertThat(useCase.tlsModeOrder(DatabaseType.ORACLE).orElseThrow().values())
        .containsExactly("disable", "verify-ca", "verify-full");
    assertThat(useCase.test(oracle, password()).failureKind())
        .isEqualTo(ConnectionFailureKind.UNREACHABLE);
    ConnectionSettings sysdba =
        new ConnectionSettings(
            DatabaseType.ORACLE,
            "127.0.0.1",
            closedPort,
            "FREEPDB1",
            "sys as sysdba",
            Duration.ofSeconds(3),
            1,
            Map.of());
    assertThatThrownBy(() -> useCase.checkSettings(sysdba))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> assertThat(refused.field()).isEqualTo("username"));

    ConnectionSettings mssql = mssql(closedPort, "qh_reader", Map.of());
    useCase.checkSettings(mssql);
    useCase.checkSettings(mssql(closedPort, "qh_reader", Map.of("sslMode", "strict")));
    // P1-11 RB1: 등록된 SQL Server Provider 의 순서 전체(옵션 이름, 값, 기본값)가 application 시험의 사본
    // PasswordRebindPolicyTest.MSSQL_ORDER 와 같은 값이다. application 은 Provider 모듈을, app 시험은
    // application 의 시험 클래스를 보지 못하므로 같은 값을 여기서도 적는다. P1-12a AC11 (BACKLOG P111-1, 사람의 결정 Q3
    // 「trust < disable로 변경 (권장)」, 2026-12-08): trust 가 가장 약하다.
    TlsModeOrder mssqlOrder = useCase.tlsModeOrder(DatabaseType.MSSQL).orElseThrow();
    assertThat(mssqlOrder.optionName()).isEqualTo("sslMode");
    assertThat(mssqlOrder.values()).containsExactly("trust", "disable", "verify-full", "strict");
    assertThat(mssqlOrder.defaultValue()).as("옵션 없음 = verify-full").isEqualTo("verify-full");
    assertThat(mssqlOrder)
        .isEqualTo(
            new TlsModeOrder(
                "sslMode", List.of("trust", "disable", "verify-full", "strict"), "verify-full"));
    assertThat(useCase.test(mssql, password()).failureKind())
        .as("P1-11 AC12: 닫힌 포트의 MSSQL")
        .isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThatThrownBy(() -> useCase.checkSettings(mssql(closedPort, "CORP\\reader", Map.of())))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> {
              assertThat(refused.field()).isEqualTo("username");
              assertThat(refused.rejectedOption()).isNull();
              assertThat(refused.getMessage()).doesNotContain("CORP");
            });
    assertThatThrownBy(
            () -> useCase.checkSettings(mssql(closedPort, "qh_reader", Map.of("sslMode", "Trust"))))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> assertThat(refused.rejectedOption()).isEqualTo("sslMode"));
  }

  private static ConnectionSettings mssql(int port, String username, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.MSSQL, "127.0.0.1", port, "app", username, Duration.ofSeconds(3), 1, options);
  }

  @Test
  void theConfigurationIsAnAutoConfigurationOrderedBetweenTheStoreAndBootsTransactionManager() {
    List<String> candidates =
        ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates();
    assertThat(candidates)
        .containsSubsequence(
            MetadataDatabaseAutoConfiguration.class.getName(),
            ConnectionCatalogConfiguration.class.getName());
    AutoConfiguration order =
        ConnectionCatalogConfiguration.class.getAnnotation(AutoConfiguration.class);
    assertThat(order.after()).contains(MetadataDatabaseAutoConfiguration.class);
    assertThat(order.before()).contains(DataSourceTransactionManagerAutoConfiguration.class);
  }

  @Test
  void withoutTheMetadataStoreTheConfigurationAddsNothing() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ConnectionCatalogConfiguration.class))
        .run(
            empty -> {
              assertThat(empty).hasNotFailed();
              assertThat(empty).doesNotHaveBean(ConnectionCatalog.class);
              assertThat(empty).doesNotHaveBean(ConnectionRepository.class);
              assertThat(empty).doesNotHaveBean(TransactionManager.class);
              assertThat(empty).doesNotHaveBean(StoredPasswordKeyReport.class);
              assertThat(empty).doesNotHaveBean(RunReadOnlyQueryUseCase.class);
              assertThat(empty).doesNotHaveBean(SqlDefinitionRepository.class);
              assertThat(empty).doesNotHaveBean(SqlDefinitionCatalog.class);
            });
  }

  // ---- AC8: 묶인 필드와 실제 암호기 ----

  static Stream<Arguments> boundFieldChanges() {
    return Stream.of(
        Arguments.of("host", "UPDATE database_connection SET host = '127.0.0.2' WHERE %s"),
        Arguments.of("port", "UPDATE database_connection SET port = port + 1 WHERE %s"),
        Arguments.of("username", "UPDATE database_connection SET username = 'qh_other' WHERE %s"),
        Arguments.of(
            "databaseName", "UPDATE database_connection SET database_name = 'qh_other' WHERE %s"),
        Arguments.of("type", "UPDATE database_connection SET database_type = 'MARIADB' WHERE %s"),
        Arguments.of(
            "option value",
            "UPDATE database_connection_option SET option_value = 'verify-full'"
                + " WHERE option_name = 'sslmode' AND %s"),
        Arguments.of("option removed", "DELETE FROM database_connection_option WHERE %s"),
        Arguments.of(
            "option added (the default value)",
            "INSERT INTO database_connection_option (connection_id, option_name, option_value)"
                + " SELECT connection_id, 'sslmode', 'prefer' FROM database_connection WHERE %s"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("boundFieldChanges")
  void changingABoundFieldBySqlMakesTestStoredPasswordDamagedWithoutCallingTheProvider(
      String field, String sql) {
    boolean withOption = field.startsWith("option value") || field.startsWith("option removed");
    StoredConnection stored =
        create(
            "bound-" + UUID.randomUUID(),
            withOption ? Map.of("sslmode", "require") : Map.of(),
            password());
    CountingProviders providers = new CountingProviders();
    ConnectionCatalog catalog = catalog(providers, pools());
    assertThat(catalog.testStored(stored.id()).succeeded()).as("SQL 로 바꾸기 전").isTrue();
    assertThat(providers.calls()).isEqualTo(1);

    assertThat(jdbc().sql(sql.formatted("connection_id = :id")).param("id", id(stored)).update())
        .as("바뀐 행")
        .isEqualTo(1);

    assertThatThrownBy(() -> catalog.testStored(stored.id()))
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_DAMAGED))
        .hasMessage(Kind.PASSWORD_DAMAGED.message())
        .hasNoCause();
    assertThat(providers.calls()).as("Provider 는 다시 불리지 않는다").isEqualTo(1);
  }

  @Test
  void copyingAnotherRowsCiphertextMakesTestStoredPasswordDamagedButTheSourceStillDecrypts() {
    String sameName = "copy-" + UUID.randomUUID();
    StoredConnection source = create(sameName + "-a", Map.of(), password());
    StoredConnection target = create(sameName + "-b", Map.of(), password());
    CountingProviders providers = new CountingProviders();
    ConnectionCatalog catalog = catalog(providers, pools());

    jdbc()
        .sql(
            "UPDATE database_connection SET encrypted_password = (SELECT encrypted_password FROM"
                + " database_connection WHERE connection_id = :source) WHERE connection_id ="
                + " :target")
        .param("source", id(source))
        .param("target", id(target))
        .update();

    assertThat(encryptedPassword(target)).isEqualTo(encryptedPassword(source));
    assertThatThrownBy(() -> catalog.testStored(target.id()))
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_DAMAGED));
    assertThat(providers.calls()).as("옮긴 행은 Provider 를 부르지 않는다").isZero();
    assertThat(catalog.testStored(source.id()).succeeded()).isTrue();
    assertThat(providers.calls()).isEqualTo(1);
  }

  static Stream<Arguments> unboundFieldChanges() {
    return Stream.of(
        Arguments.of(
            "name",
            "UPDATE database_connection SET connection_name = :name,"
                + " name_key = :nameKey WHERE connection_id = :id"),
        Arguments.of(
            "connect_timeout_millis",
            "UPDATE database_connection SET connect_timeout_millis = 7000 WHERE connection_id ="
                + " :id"),
        Arguments.of(
            "max_pool_size",
            "UPDATE database_connection SET max_pool_size = 3 WHERE connection_id = :id"),
        Arguments.of(
            "enabled", "UPDATE database_connection SET enabled = 0 WHERE connection_id = :id"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unboundFieldChanges")
  void changingAnUnboundFieldBySqlStillDecrypts(String field, String sql) {
    StoredConnection stored = create("unbound-" + UUID.randomUUID(), Map.of(), password());
    String before = encryptedPassword(stored);
    CountingProviders providers = new CountingProviders();
    ConnectionCatalog catalog = catalog(providers, pools());
    String renamed = "Renamed-" + UUID.randomUUID();

    var statement = jdbc().sql(sql).param("id", id(stored));
    if (sql.contains(":name")) {
      statement =
          statement.param("name", renamed).param("nameKey", new ConnectionName(renamed).key());
    }
    assertThat(statement.update()).isEqualTo(1);

    assertThat(catalog.testStored(stored.id()).succeeded()).as(field).isTrue();
    assertThat(providers.calls()).as("복호화한 다음 Provider 가 한 번 불린다").isEqualTo(1);
    assertThat(encryptedPassword(stored)).isEqualTo(before);
  }

  // ---- AC14 (3): 접속 시험 동안 Metadata 풀 ----

  @Test
  void duringTheProviderCallTheMetadataPoolHasNoActiveConnectionAndAConcurrentCreateCommits() {
    StoredConnection stored = create("busy-" + UUID.randomUUID(), Map.of(), password());
    HikariDataSource metadataPool = (HikariDataSource) context.getBean(DataSource.class);
    ConnectionCatalog shared = context.getBean(ConnectionCatalog.class);
    String concurrentName = "concurrent-" + UUID.randomUUID();
    AtomicInteger activeDuringTest = new AtomicInteger(-1);
    CompletableFuture<StoredConnection> concurrent = new CompletableFuture<>();
    CountingProviders providers =
        new CountingProviders(
            settings -> {
              activeDuringTest.set(metadataPool.getHikariPoolMXBean().getActiveConnections());
              // busy_timeout(5 s) 보다 짧게 기다린다: 쓰기 잠금이 잡혀 있으면 여기서 실패로 드러난다.
              concurrent.complete(
                  CompletableFuture.supplyAsync(
                          () -> shared.create(input(concurrentName, Map.of()), password()))
                      .orTimeout(3, TimeUnit.SECONDS)
                      .join());
            });

    ConnectionTestResult result = catalog(providers, pools()).testStored(stored.id());

    assertThat(result.succeeded()).isTrue();
    assertThat(providers.calls()).isEqualTo(1);
    assertThat(activeDuringTest.get()).as("Provider 호출 중 Metadata 풀의 활성 연결").isZero();
    StoredConnection created = concurrent.join();
    assertThat(
            jdbc()
                .sql("SELECT connection_name FROM database_connection WHERE connection_id = :id")
                .param("id", id(created))
                .query(String.class)
                .single())
        .as("동시에 만든 접속 정보는 커밋되었다")
        .isEqualTo(concurrentName);
  }

  // ---- AC15: 실제 풀 ----

  @Test
  void theRealPoolOfAConnectionIsClosedAfterUpdateAndAfterDeleteButNotAfterARefusedUpdate() {
    HikariConnectionPools pools = context.getBean(HikariConnectionPools.class);
    ConnectionCatalog catalog = context.getBean(ConnectionCatalog.class);
    String name = "pool-" + UUID.randomUUID();
    StoredConnection stored = create(name, Map.of("sslmode", "verify-full"), password());
    ConnectionId id = stored.id();

    pools.open(id, stored.settings(), password());
    assertThat(pools.isOpen(id)).isTrue();
    assertThatThrownBy(() -> catalog.update(id, 1, input(name, Map.of("sslmode", "require")), null))
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_REQUIRED));
    assertThat(pools.isOpen(id)).as("거부된 고치기 뒤").isTrue();

    StoredConnection renamed =
        catalog.update(id, 1, input(name + "-renamed", Map.of("sslmode", "verify-full")), null);
    assertThat(renamed.version()).isEqualTo(2);
    assertThat(pools.isOpen(id)).as("고친 뒤").isFalse();

    pools.open(id, renamed.settings(), password());
    assertThat(pools.isOpen(id)).isTrue();
    catalog.delete(id);
    assertThat(pools.isOpen(id)).as("지운 뒤").isFalse();
    assertThatThrownBy(() -> catalog.get(id))
        .isInstanceOfSatisfying(
            ConnectionCatalogException.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.NOT_FOUND));
  }

  // ---- Queen 결정 2: System.Logger 의 길 ----

  /** 출력은 이 메서드 동안만 붙잡는다 (클래스 단위로도 붙잡으면 OutputCapture 가 같은 줄을 두 번 돌려준다). */
  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void aCatalogWarningReachesTheLogbackOutputAtWarnThroughTheJulBridge(CapturedOutput output) {
    StoredConnection stored = create("close-" + UUID.randomUUID(), Map.of(), password());
    ConnectionPools failingClose =
        new FixedPools() {
          @Override
          public void close(ConnectionId id) {
            throw new IllegalStateException("close failed: secret-looking detail");
          }
        };
    ConnectionCatalog catalog = catalog(new CountingProviders(), failingClose);

    catalog.delete(stored.id());

    List<String> lines =
        output.getAll().lines().filter(line -> line.contains("업무 DB 풀을 닫지 못했다")).toList();
    assertThat(lines).as("카탈로그의 경고 줄").hasSize(1);
    assertThat(lines.get(0))
        .as("Logback 의 콘솔 형식: 수준 WARN 과 줄인 로거 이름")
        .contains(" WARN ")
        .contains("c.q.a.connection.ConnectionCatalog")
        .contains("id=" + id(stored))
        .contains("exception=java.lang.IllegalStateException")
        .doesNotContain("secret-looking detail")
        .doesNotContain("WARNING");
    assertThat(
            Arrays.stream(java.util.logging.Logger.getLogger("").getHandlers())
                .map(handler -> handler.getClass().getName())
                .toList())
        .as("java.util.logging 루트의 처리기는 Boot 가 설치한 SLF4J 다리 하나다")
        .containsExactly("org.slf4j.bridge.SLF4JBridgeHandler");
    assertThat(
            jdbc()
                .sql("SELECT COUNT(*) FROM database_connection WHERE connection_id = :id")
                .param("id", id(stored))
                .query(Integer.class)
                .single())
        .as("풀을 닫지 못해도 지운 것은 그대로다")
        .isZero();
  }

  // ---- AC3: 저장소 파일 권한 ----

  @Test
  void storeFilesStayOwnerOnlyAfterTheMigrationsAndConnectionWrites() throws Exception {
    StoredConnection stored = create("mode-" + UUID.randomUUID(), Map.of(), password());
    context
        .getBean(ConnectionCatalog.class)
        .update(stored.id(), 1, input("mode-" + UUID.randomUUID(), Map.of()), password());
    Path dataDir = tmp.resolve("data");

    assertThat(
            jdbc()
                .sql("SELECT version FROM flyway_schema_history ORDER BY installed_rank")
                .query(String.class)
                .list())
        .containsExactly("1", "2", "3");
    assertThat(mode(dataDir)).isEqualTo("rwx------");
    for (String file : List.of("queryhub.db", "queryhub.db-wal", "queryhub.db-shm")) {
      assertThat(mode(dataDir.resolve(file))).as(file).isEqualTo("rw-------");
    }
  }

  // ---- 도우미 ----

  private static String mode(Path path) throws Exception {
    return PosixFilePermissions.toString(
        Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS));
  }

  private static JdbcClient jdbc() {
    return context.getBean(JdbcClient.class);
  }

  private static String id(StoredConnection stored) {
    return stored.id().value();
  }

  private static String encryptedPassword(StoredConnection stored) {
    return jdbc()
        .sql("SELECT encrypted_password FROM database_connection WHERE connection_id = :id")
        .param("id", id(stored))
        .query(String.class)
        .single();
  }

  private static ConnectionPassword password() {
    return ConnectionPassword.of(("t5-" + UUID.randomUUID()).toCharArray());
  }

  static ConnectionInput input(String name, Map<String, String> options) {
    return new ConnectionInput(
        name,
        DatabaseType.POSTGRESQL,
        "127.0.0.1",
        5432,
        "qh",
        "qh_user",
        Duration.ofSeconds(5),
        2,
        options,
        true);
  }

  private static StoredConnection create(
      String name, Map<String, String> options, ConnectionPassword password) {
    return context.getBean(ConnectionCatalog.class).create(input(name, options), password);
  }

  private static ConnectionPools pools() {
    return context.getBean(ConnectionPools.class);
  }

  private static ConnectionCatalog catalog(CountingProviders providers, ConnectionPools pools) {
    return new ConnectionCatalog(
        context.getBean(ConnectionRepository.class),
        context.getBean(SecretCipher.class),
        providers.useCase(),
        pools);
  }

  /** 실제 Provider 의 검사와 TLS 순서를 쓰고, 접속 시험만 대신하는 Provider 들 (PostgreSQL, MariaDB). 접속 시험 호출 수를 센다. */
  static final class CountingProviders {

    private final AtomicInteger calls = new AtomicInteger();
    private final Consumer<ConnectionSettings> duringTest;

    CountingProviders() {
      this(settings -> {});
    }

    CountingProviders(Consumer<ConnectionSettings> duringTest) {
      this.duringTest = duringTest;
    }

    int calls() {
      return calls.get();
    }

    TestConnectionUseCase useCase() {
      return new TestConnectionUseCase(
          List.of(
              counting(new JdbcDatabaseProvider(new PostgreSqlJdbcProvider())),
              counting(new JdbcDatabaseProvider(new MariaDbJdbcProvider()))));
    }

    private DatabaseProvider counting(DatabaseProvider real) {
      return new DatabaseProvider() {
        @Override
        public DatabaseType type() {
          return real.type();
        }

        @Override
        public ConnectionTestResult testConnection(
            ConnectionSettings settings, ConnectionPassword password) {
          calls.incrementAndGet();
          duringTest.accept(settings);
          return ConnectionTestResult.success("Fake " + real.type(), "1", Duration.ZERO);
        }

        @Override
        public void checkSettings(ConnectionSettings settings) {
          real.checkSettings(settings);
        }

        @Override
        public Optional<TlsModeOrder> tlsModeOrder() {
          return real.tlsModeOrder();
        }
      };
    }
  }

  /** 아무것도 하지 않는 풀. 시험이 메서드를 바꾼다. */
  static class FixedPools implements ConnectionPools {

    @Override
    public void open(ConnectionId id, ConnectionSettings settings, ConnectionPassword password) {}

    @Override
    public boolean ensureOpen(
        ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password) {
      return false;
    }

    @Override
    public void close(ConnectionId id) {}

    @Override
    public boolean closeIfVersion(ConnectionId id, long version) {
      return false;
    }

    @Override
    public boolean isOpen(ConnectionId id) {
      return false;
    }

    @Override
    public void closeAll() {}
  }
}
