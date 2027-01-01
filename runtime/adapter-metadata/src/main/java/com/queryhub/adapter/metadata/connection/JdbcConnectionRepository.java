package com.queryhub.adapter.metadata.connection;

import com.queryhub.adapter.metadata.StoreFailures;
import com.queryhub.adapter.metadata.StoreTimestamps;
import com.queryhub.application.connection.ConnectionRepository;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.ConnectionStoreException.Kind;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.domain.connection.ConnectionId;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.core.InfrastructureProxy;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.ConnectionProxy;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * {@link ConnectionRepository} 의 JDBC 구현 (database_connection, database_connection_option 테이블, 내장
 * SQLite, P1-08b).
 *
 * <ul>
 *   <li>읽기(find, findAll)는 autocommit 의 SQL 문 하나다(LEFT JOIN 하나). 명시적 트랜잭션이나 읽기 전용 트랜잭션을 쓰지 않는다:
 *       저장소는 transaction_mode=IMMEDIATE 라서 트랜잭션은 시작할 때 쓰기 잠금을 잡는다. WAL 이라 다른 연결이 쓰는 중에도 읽기는 기다리지
 *       않고, 커밋한 행만 본다.
 *   <li>쓰기(insert, update, replaceEncryptedPassword, delete)는 각각 주입받은 {@link TransactionOperations}
 *       의 트랜잭션 하나다. 그 안에서는 메타데이터 SQL 만 돈다. ID, 이름 키, 버전, SQL 정의가 쓰는지의 검사도 그 트랜잭션 안에서 한다. 실패한 쓰기는
 *       아무것도 남기지 않는다(롤백).
 *   <li>값은 검사하지 않고 열 형식 그대로 저장하고 돌려준다(name_key, database_type 포함). 도메인 규칙 검사는 application 의 카탈로그가
 *       한다.
 *   <li>시각은 Clock 의 시각을 UTC 고정 폭 문자열로 저장한다({@link StoreTimestamps}). 돌려주는 시각은 저장한 문자열의 시각이다.
 * </ul>
 *
 * <p>예외는 {@link ConnectionStoreException} 만 던진다. 원인 사슬 어디에든 SQLITE_BUSY(기본 결과 코드 5)가 있으면 {@code
 * BUSY} 다. SQL 문에서 나든 트랜잭션 시작(BEGIN IMMEDIATE, Spring 의 {@code CannotCreateTransactionException})에서
 * 나든 같다. 다른 {@link DataAccessException}, {@link TransactionException}, 읽은 행을 만들 수 없는 경우는 {@code
 * FAILED} 다. Spring 예외와 원인은 밖으로 내보내지 않는다. null 인자는 저장소에 닿기 전에 NPE 다.
 *
 * <p>쓰이는 접속(P2-06b)은 쓰기 전에 직접 보고 {@code IN_USE} 로 거부한다. V3 의 외래 키와 트리거는 둘째 층이다. 트랜잭션이 시작할 때 쓰기 잠금을
 * 잡아 검사와 쓰기 사이에 다른 저장이 끼어들지 못하므로 둘째 층까지 가지 않는다. 그래도 둘째 층이 막으면 {@code FAILED} 이고 아무것도 쓰지 않는다: 결과 코드는
 * 모든 제약에서 같아서(SQLITE_CONSTRAINT) 무엇이 막았는지 가릴 수 없다.
 *
 * <p>알려진 한계 두 가지 (P1-08b 리뷰 RA1, RA2. ADR-028 「결과」, BACKLOG P108-8):
 *
 * <ul>
 *   <li>RA1: sqlite-jdbc 3.53.4.0 의 {@code rollback()} 은 {@code commit()} 처럼 {@code rollback;} 바로
 *       뒤에 {@code begin immediate;} 를 다시 실행한다. 쓰기 트랜잭션 안에서 NAME_TAKEN, VERSION_CONFLICT, NOT_FOUND,
 *       IN_USE 를 던져 롤백하는 순간 다른 연결이 쓰기 잠금을 잡고 busy_timeout 보다 오래 쥐면, 롤백이 SQLITE_BUSY 로 실패하고 Spring 이
 *       원래 예외 대신 롤백 예외를 던진다(ERROR 로그 "Application exception overridden by rollback exception"). 원인
 *       사슬에 SQLITE_BUSY 가 있으므로 그 실패는 {@code BUSY} 로 보고된다. 드문 창이고 아무것도 쓰이지 않는다(롤백된 쓰기다). 로그에는 고정
 *       메시지만 있다.
 *   <li>RA2: 읽은 행 하나라도 행 값으로 만들 수 없으면(connection_id, row_version, created_at, updated_at 이
 *       STRICT·CHECK 를 우회해 쓰인 행) {@link #find} 와 {@link #findAll} 전체가 {@code FAILED} 다. 그 행만 표시하지
 *       않는다. 그래서 ConnectionCatalog.list() 와 기동 때의 키 보고도 전체가 실패한다. 그런 행은 sqlite3 로 고치거나 지운다.
 * </ul>
 *
 * <p>트랜잭션은 {@link #transactionManager(DataSource)} 가 만든 트랜잭션 관리자로 돌려야 한다. Spring 의 기본 관리자를 저장소 풀에
 * 그대로 쓰면, BEGIN IMMEDIATE 가 SQLITE_BUSY 로 실패한 풀 연결이 autocommit 이 꺼진 채(열린 트랜잭션 없이) 풀로 돌아가고, 그 연결의 다음
 * 쓰기는 트랜잭션 없이 문장마다 커밋된다(sqlite-jdbc 3.53.4.0 은 BEGIN 전에 autocommit 표시를 바꾸고, 실패해도 되돌리지 않는다).
 *
 * <p>Spring 스테레오타입이 없다. 빈은 app 의 설정 클래스가 만든다. 드라이버 클래스를 참조하지 않는다(ArchUnit R6): 결과 코드는 {@link
 * SQLException#getErrorCode()} 로 읽는다.
 */
public final class JdbcConnectionRepository implements ConnectionRepository {

  private static final String SELECT_ROWS =
      "SELECT c.connection_id, c.connection_name, c.name_key, c.database_type, c.host, c.port,"
          + " c.database_name, c.username, c.encrypted_password, c.connect_timeout_millis,"
          + " c.max_pool_size, c.enabled, c.row_version, c.created_at, c.updated_at,"
          + " o.option_name, o.option_value"
          + " FROM database_connection c"
          + " LEFT JOIN database_connection_option o ON o.connection_id = c.connection_id";

  private static final String FIND = SELECT_ROWS + " WHERE c.connection_id = :id";

  // 한 접속의 옵션 행이 이어서 나오도록 (name_key, connection_id) 로 정렬한다. 둘 다 BINARY(바이트 순서)다.
  private static final String FIND_ALL = SELECT_ROWS + " ORDER BY c.name_key, c.connection_id";

  private static final String ID_EXISTS =
      "SELECT COUNT(*) FROM database_connection WHERE connection_id = :id";

  // 그 행 자신은 빼고 본다: 자기 이름을 대소문자만 바꿔 고치는 것은 허용한다.
  private static final String NAME_KEY_TAKEN =
      "SELECT COUNT(*) FROM database_connection WHERE name_key = :nameKey AND connection_id <> :id";

  // 지금 버전이 이 접속을 쓰는 SQL 정의의 수 (P2-06b). 지난 버전의 접속은 쓰이는 것이 아니다.
  private static final String USED_BY =
      "SELECT COUNT(*) FROM sql_definition WHERE connection_id = :id";

  private static final String CURRENT_ROW =
      "SELECT row_version, created_at, database_type FROM database_connection"
          + " WHERE connection_id = :id";

  private static final String INSERT =
      "INSERT INTO database_connection (connection_id, connection_name, name_key, database_type,"
          + " host, port, database_name, username, encrypted_password, connect_timeout_millis,"
          + " max_pool_size, enabled, row_version, created_at, updated_at)"
          + " VALUES (:id, :name, :nameKey, :databaseType, :host, :port, :databaseName, :username,"
          + " :encryptedPassword, :connectTimeoutMillis, :maxPoolSize, :enabled, 1, :now, :now)";

  private static final String UPDATE =
      "UPDATE database_connection SET connection_name = :name, name_key = :nameKey,"
          + " database_type = :databaseType, host = :host, port = :port,"
          + " database_name = :databaseName, username = :username,"
          + " encrypted_password = :encryptedPassword,"
          + " connect_timeout_millis = :connectTimeoutMillis, max_pool_size = :maxPoolSize,"
          + " enabled = :enabled, row_version = row_version + 1, updated_at = :now"
          + " WHERE connection_id = :id AND row_version = :expectedVersion";

  // 키 교체의 다시 암호화 (P1-08c F5): 비밀번호 저장 값과 버전만 바꾼다. updated_at 과 다른 열은 그대로다. 버전과 저장 값이 둘 다
  // 호출한 쪽이 읽은 값일 때만 바꾸므로 그 사이의 수정이나 다른 다시 암호화를 덮지 않는다.
  private static final String REPLACE_PASSWORD =
      "UPDATE database_connection SET encrypted_password = :newEncrypted,"
          + " row_version = row_version + 1"
          + " WHERE connection_id = :id AND row_version = :expectedVersion"
          + " AND encrypted_password = :expectedEncrypted";

  private static final String INSERT_OPTION =
      "INSERT INTO database_connection_option (connection_id, option_name, option_value)"
          + " VALUES (:id, :optionName, :optionValue)";

  private static final String DELETE_OPTIONS =
      "DELETE FROM database_connection_option WHERE connection_id = :id";

  // 옵션 행은 외래 키의 ON DELETE CASCADE 가 지운다 (foreign_keys=ON). 드라이버의 행 수에는 함께 지운 행도 들어간다.
  private static final String DELETE = "DELETE FROM database_connection WHERE connection_id = :id";

  private static final System.Logger LOG =
      System.getLogger("com.queryhub.adapter.metadata.connection.JdbcConnectionRepository");

  private final JdbcClient jdbcClient;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * @param jdbcClient Metadata 저장소 풀의 JdbcClient
   * @param transactions 같은 풀(DataSource)의 트랜잭션. 쓰기 하나마다 한 번 쓴다
   * @param clock created_at, updated_at 의 시각
   */
  public JdbcConnectionRepository(
      JdbcClient jdbcClient, TransactionOperations transactions, Clock clock) {
    this.jdbcClient = Objects.requireNonNull(jdbcClient, "jdbcClient");
    this.transactions = Objects.requireNonNull(transactions, "transactions");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * 이 저장소의 쓰기가 쓸 트랜잭션 관리자. Boot 의 기본과 같은 {@link JdbcTransactionManager} 이고, 트랜잭션을 시작하는 연결만 감싼다.
   *
   * <p>저장소는 transaction_mode=IMMEDIATE 라서 sqlite-jdbc 는 {@code setAutoCommit(false)} 에서 바로 BEGIN
   * IMMEDIATE 를 실행한다. 드라이버는 그 전에 연결의 autocommit 표시를 false 로 바꾸고, BEGIN 이 실패해도(busy_timeout 뒤
   * SQLITE_BUSY 같은 것) 되돌리지 않는다. Hikari 는 실패한 호출을 기록하지 않으므로 그 연결은 autocommit 이 꺼진 채, 열린 트랜잭션 없이 풀로
   * 돌아간다. 그러면 다음 트랜잭션은 BEGIN 없이 문장마다 커밋되고 커밋·롤백은 "no transaction is active" 로 실패한다. 이 관리자의 연결은
   * BEGIN 이 실패하면 곧바로 {@code setAutoCommit(true)} 로 드라이버의 표시를 되돌린 뒤(이때 드라이버가 내는 "no transaction is
   * active" 는 버린다) 원래 예외를 던진다.
   *
   * <p>감싼 DataSource 는 {@link InfrastructureProxy} 라서 트랜잭션의 연결은 풀 자체를 키로 묶인다. 그래서 같은 풀로 만든 {@link
   * JdbcClient} 가 트랜잭션 안에서 그 연결을 쓴다.
   *
   * <p>이 관리자의 연결은 커밋이 실패하면 롤백하고 커밋의 예외를 그대로 던진다 (P2-06b). V3 의 미룬 외래 키(정의에서 지금 버전으로)는 커밋할 때 검사하고,
   * 어긋나면 SQLite 는 커밋을 거부한 채 트랜잭션을 열어 둔다. 그대로 두면 그 연결이 열린 트랜잭션과 쓰기 잠금을 쥔 채 풀로 돌아가고 저장소의 모든 쓰기가 실패한다.
   * 지금 그 커밋에 닿는 코드는 없다(저장은 언제나 공개로 끝난다). Spring 의 rollbackOnCommitFailure 는 쓰지 않는다: 커밋은 됐는데 드라이버가
   * 바로 뒤에 여는 BEGIN 이 SQLITE_BUSY 인 드문 때에(BACKLOG P108-8) 되돌릴 트랜잭션이 없어 롤백도 실패하고, Spring 은 커밋의 예외 대신
   * 그 예외를 던져 BUSY 가 FAILED 로 바뀐다.
   *
   * @param dataSource Metadata 저장소의 풀 (JdbcClient 가 쓰는 것과 같은 DataSource)
   */
  public static JdbcTransactionManager transactionManager(DataSource dataSource) {
    return new JdbcTransactionManager(new BeginGuardDataSource(dataSource));
  }

  @Override
  public StoredConnectionRow insert(ConnectionId id, StoredConnectionRow.Values values) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(values, "values");
    return guarded(
        () ->
            inTransaction(
                () -> {
                  if (count(ID_EXISTS, id, null) > 0) {
                    throw new ConnectionStoreException(Kind.FAILED);
                  }
                  if (count(NAME_KEY_TAKEN, id, values.nameKey()) > 0) {
                    throw new ConnectionStoreException(Kind.NAME_TAKEN);
                  }
                  String now = StoreTimestamps.format(clock.instant());
                  bindValues(jdbcClient.sql(INSERT), id, values).param("now", now).update();
                  insertOptions(id, values.options());
                  Instant at = StoreTimestamps.parse(now);
                  return new StoredConnectionRow(id, values, 1, at, at);
                }));
  }

  @Override
  public Optional<StoredConnectionRow> find(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    return guarded(
        () -> {
          List<StoredConnectionRow> rows =
              jdbcClient.sql(FIND).param("id", id.value()).query(JdbcConnectionRepository::rows);
          return rows.isEmpty() ? Optional.<StoredConnectionRow>empty() : Optional.of(rows.get(0));
        });
  }

  @Override
  public List<StoredConnectionRow> findAll() {
    return guarded(
        () ->
            Collections.unmodifiableList(
                jdbcClient.sql(FIND_ALL).query(JdbcConnectionRepository::rows)));
  }

  @Override
  public StoredConnectionRow update(
      ConnectionId id, long expectedVersion, StoredConnectionRow.Values values) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(values, "values");
    return guarded(
        () ->
            inTransaction(
                () -> {
                  Optional<CurrentRow> current =
                      jdbcClient
                          .sql(CURRENT_ROW)
                          .param("id", id.value())
                          .query(
                              (rs, rowNum) ->
                                  new CurrentRow(rs.getLong(1), rs.getString(2), rs.getString(3)))
                          .optional();
                  if (current.isEmpty()) {
                    throw new ConnectionStoreException(Kind.NOT_FOUND);
                  }
                  if (current.get().version() != expectedVersion) {
                    throw new ConnectionStoreException(Kind.VERSION_CONFLICT);
                  }
                  if (!values.databaseType().equals(current.get().databaseType())) {
                    requireUnused(id);
                  }
                  if (count(NAME_KEY_TAKEN, id, values.nameKey()) > 0) {
                    throw new ConnectionStoreException(Kind.NAME_TAKEN);
                  }
                  Instant createdAt = parseStored(current.get().createdAt());
                  String now = StoreTimestamps.format(clock.instant());
                  int changed =
                      bindValues(jdbcClient.sql(UPDATE), id, values)
                          .param("now", now)
                          .param("expectedVersion", expectedVersion)
                          .update();
                  if (changed != 1) {
                    // 같은 트랜잭션에서 버전을 읽었으므로 일어나지 않는다. 일어나면 아무것도 바꾸지 않고 충돌로 끝낸다.
                    throw new ConnectionStoreException(Kind.VERSION_CONFLICT);
                  }
                  jdbcClient.sql(DELETE_OPTIONS).param("id", id.value()).update();
                  insertOptions(id, values.options());
                  return new StoredConnectionRow(
                      id, values, expectedVersion + 1, createdAt, StoreTimestamps.parse(now));
                }));
  }

  @Override
  public boolean replaceEncryptedPassword(
      ConnectionId id, long expectedVersion, String expectedEncrypted, String newEncrypted) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(expectedEncrypted, "expectedEncrypted");
    Objects.requireNonNull(newEncrypted, "newEncrypted");
    return guarded(
        () ->
            inTransaction(
                () ->
                    jdbcClient
                            .sql(REPLACE_PASSWORD)
                            .param("id", id.value())
                            .param("expectedVersion", expectedVersion)
                            .param("expectedEncrypted", expectedEncrypted)
                            .param("newEncrypted", newEncrypted)
                            .update()
                        == 1));
  }

  @Override
  public void delete(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    guarded(
        () ->
            inTransaction(
                () -> {
                  if (count(ID_EXISTS, id, null) == 0) {
                    throw new ConnectionStoreException(Kind.NOT_FOUND);
                  }
                  requireUnused(id);
                  jdbcClient.sql(DELETE).param("id", id.value()).update();
                  return null;
                }));
  }

  /** 쓰기 하나를 트랜잭션 하나로 돌린다. 예외가 나면 롤백한다. */
  private <T> T inTransaction(Supplier<T> work) {
    return transactions.execute(status -> work.get());
  }

  /** SQL 정의가 쓰는 접속이면 IN_USE. 쓰기 트랜잭션 안에서 쓰기 전에 부른다. */
  private void requireUnused(ConnectionId id) {
    if (count(USED_BY, id, null) > 0) {
      throw new ConnectionStoreException(Kind.IN_USE);
    }
  }

  private long count(String sql, ConnectionId id, String nameKey) {
    JdbcClient.StatementSpec statement = jdbcClient.sql(sql).param("id", id.value());
    if (nameKey != null) {
      statement = statement.param("nameKey", nameKey);
    }
    return statement.query(Long.class).single();
  }

  private void insertOptions(ConnectionId id, Map<String, String> options) {
    for (Map.Entry<String, String> option : options.entrySet()) {
      jdbcClient
          .sql(INSERT_OPTION)
          .param("id", id.value())
          .param("optionName", option.getKey())
          .param("optionValue", option.getValue())
          .update();
    }
  }

  private static JdbcClient.StatementSpec bindValues(
      JdbcClient.StatementSpec statement, ConnectionId id, StoredConnectionRow.Values values) {
    return statement
        .param("id", id.value())
        .param("name", values.name())
        .param("nameKey", values.nameKey())
        .param("databaseType", values.databaseType())
        .param("host", values.host())
        .param("port", values.port())
        .param("databaseName", values.databaseName())
        .param("username", values.username())
        .param("encryptedPassword", values.encryptedPassword())
        .param("connectTimeoutMillis", values.connectTimeoutMillis())
        .param("maxPoolSize", values.maxPoolSize())
        .param("enabled", values.enabled() ? 1 : 0);
  }

  /**
   * LEFT JOIN 의 결과를 행으로 모은다. 한 접속의 옵션 행은 이어서 나온다(FIND 는 한 접속, FIND_ALL 은 접속 순서로 정렬). 옵션이 없는 접속은
   * option_name 이 NULL 인 행 하나다.
   */
  private static List<StoredConnectionRow> rows(ResultSet rs) throws SQLException {
    List<StoredConnectionRow> rows = new ArrayList<>();
    RowReader current = null;
    while (rs.next()) {
      String id = rs.getString("connection_id");
      if (current == null || !current.id.equals(id)) {
        if (current != null) {
          rows.add(current.toRow());
        }
        current = new RowReader(rs, id);
      }
      String optionName = rs.getString("option_name");
      if (optionName != null) {
        current.options.put(optionName, rs.getString("option_value"));
      }
    }
    if (current != null) {
      rows.add(current.toRow());
    }
    return rows;
  }

  /** 저장된 시각 문자열을 읽는다. 읽을 수 없으면 FAILED 다(마이그레이션의 검사를 통과한 값은 읽힌다). */
  private static Instant parseStored(String text) {
    try {
      return StoreTimestamps.parse(text);
    } catch (RuntimeException unreadable) {
      throw unreadableRow(unreadable);
    }
  }

  /** 저장소 작업을 돌리고 Spring 예외를 {@link ConnectionStoreException} 으로 바꾼다. */
  private static <T> T guarded(Supplier<T> work) {
    return StoreFailures.translate(
        work,
        LOG,
        "접속 정보",
        () -> new ConnectionStoreException(Kind.BUSY),
        () -> new ConnectionStoreException(Kind.FAILED));
  }

  /** 저장된 행으로 행 값을 만들 수 없을 때(CHECK 를 끄고 고친 행). 값과 메시지는 남기지 않는다. */
  private static ConnectionStoreException unreadableRow(RuntimeException unreadable) {
    LOG.log(
        System.Logger.Level.WARNING,
        "Metadata 저장소의 접속 정보 행을 읽지 못했다: exception={0}",
        unreadable.getClass().getName());
    return new ConnectionStoreException(Kind.FAILED);
  }

  private record CurrentRow(long version, String createdAt, String databaseType) {}

  /** 트랜잭션 관리자의 DataSource: 연결을 {@link BeginGuard} 로 감싼다. 트랜잭션 자원의 키는 감싸기 전의 풀이다. */
  static final class BeginGuardDataSource extends DelegatingDataSource
      implements InfrastructureProxy {

    BeginGuardDataSource(DataSource pool) {
      super(Objects.requireNonNull(pool, "dataSource"));
    }

    @Override
    public Connection getConnection() throws SQLException {
      return BeginGuard.wrap(obtainTargetDataSource().getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
      return BeginGuard.wrap(obtainTargetDataSource().getConnection(username, password));
    }

    @Override
    public Object getWrappedObject() {
      return obtainTargetDataSource();
    }
  }

  /**
   * 풀 연결의 대리 객체. {@code setAutoCommit(false)}(= BEGIN IMMEDIATE)가 실패하면 {@code setAutoCommit(true)}
   * 로 드라이버의 autocommit 표시를 되돌린다. {@code commit()} 이 실패하면 어떤 예외든 롤백한다. 둘 다 원래 예외를 던지고, 되돌리다 난 실패는
   * 거기에 붙인다. 나머지 호출은 그대로 넘긴다.
   */
  static final class BeginGuard implements InvocationHandler {

    private final Connection target;

    private BeginGuard(Connection target) {
      this.target = target;
    }

    static Connection wrap(Connection target) {
      return (Connection)
          Proxy.newProxyInstance(
              JdbcConnectionRepository.class.getClassLoader(),
              new Class<?>[] {ConnectionProxy.class},
              new BeginGuard(target));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
      switch (method.getName()) {
        case "getTargetConnection":
          return target;
        case "equals":
          return proxy == args[0];
        case "hashCode":
          return System.identityHashCode(proxy);
        case "toString":
          return "BeginGuard[" + target + "]";
        case "setAutoCommit":
          if (!((Boolean) args[0])) {
            begin();
            return null;
          }
          break;
        case "commit":
          commit();
          return null;
        default:
          break;
      }
      try {
        return method.invoke(target, args);
      } catch (InvocationTargetException failure) {
        throw failure.getTargetException();
      }
    }

    private void begin() throws SQLException {
      try {
        target.setAutoCommit(false);
      } catch (SQLException | RuntimeException | Error beginFailed) {
        try {
          // 드라이버는 표시를 이미 false 로 바꿨다. true 로 되돌리며 실행하는 commit 은 열린 트랜잭션이 없어 실패한다.
          target.setAutoCommit(true);
        } catch (SQLException | RuntimeException | Error expected) {
          suppress(beginFailed, expected);
        }
        throw beginFailed;
      }
    }

    private void commit() throws SQLException {
      try {
        target.commit();
      } catch (SQLException | RuntimeException | Error commitFailed) {
        try {
          // 외래 키가 거부한 커밋은 트랜잭션을 열어 둔다. 커밋은 됐고 뒤의 BEGIN 만 실패했으면 열린 트랜잭션이 없어 이 롤백도 실패한다.
          target.rollback();
        } catch (SQLException | RuntimeException | Error rollbackFailed) {
          suppress(commitFailed, rollbackFailed);
        }
        throw commitFailed;
      }
    }

    /** JVM 은 미리 만들어 둔 OutOfMemoryError 하나를 두 번 던질 수 있다. 자기 자신은 붙일 수 없다. */
    private static void suppress(Throwable failure, Throwable second) {
      if (second != failure) {
        failure.addSuppressed(second);
      }
    }
  }

  /** LEFT JOIN 의 첫 행에서 접속 열을 읽고, 이어지는 행에서 옵션을 모은다. */
  private static final class RowReader {
    private final String id;
    private final String name;
    private final String nameKey;
    private final String databaseType;
    private final String host;
    private final int port;
    private final String databaseName;
    private final String username;
    private final String encryptedPassword;
    private final long connectTimeoutMillis;
    private final int maxPoolSize;
    private final int enabled;
    private final long version;
    private final String createdAt;
    private final String updatedAt;
    private final Map<String, String> options = new TreeMap<>();

    RowReader(ResultSet rs, String id) throws SQLException {
      this.id = id;
      this.name = rs.getString("connection_name");
      this.nameKey = rs.getString("name_key");
      this.databaseType = rs.getString("database_type");
      this.host = rs.getString("host");
      this.port = rs.getInt("port");
      this.databaseName = rs.getString("database_name");
      this.username = rs.getString("username");
      this.encryptedPassword = rs.getString("encrypted_password");
      this.connectTimeoutMillis = rs.getLong("connect_timeout_millis");
      this.maxPoolSize = rs.getInt("max_pool_size");
      this.enabled = rs.getInt("enabled");
      this.version = rs.getLong("row_version");
      this.createdAt = rs.getString("created_at");
      this.updatedAt = rs.getString("updated_at");
    }

    /** 값을 검사하지 않고 행을 만든다. 행 자체를 만들 수 없으면(ID, 버전, 시각) FAILED 다. */
    StoredConnectionRow toRow() {
      try {
        return new StoredConnectionRow(
            new ConnectionId(id),
            new StoredConnectionRow.Values(
                name,
                nameKey,
                databaseType,
                host,
                port,
                databaseName,
                username,
                connectTimeoutMillis,
                maxPoolSize,
                enabled == 1,
                options,
                encryptedPassword),
            version,
            StoreTimestamps.parse(createdAt),
            StoreTimestamps.parse(updatedAt));
      } catch (RuntimeException unreadable) {
        throw unreadableRow(unreadable);
      }
    }
  }
}
