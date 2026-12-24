package com.queryhub.adapter.dbprovider;

import com.queryhub.application.connection.ConnectionPools;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 업무 DB 접속 정보마다 하나씩 두는 읽기 전용 HikariCP 풀.
 *
 * <ul>
 *   <li>풀 이름 {@value #POOL_NAME_PREFIX}&lt;id&gt;, 최대 크기는 설정의 maxPoolSize(1-20), readOnly=true,
 *       MBean 등록 없음.
 *   <li>여는 순간에는 접속하지 않는다 (minimumIdle=0, initializationFailTimeout=-1). 연결은 {@link #getConnection}
 *       때 만든다.
 *   <li>연결은 풀용 {@link DriverConnectDataSource} 로 만든다 (P1-12a): Provider 드라이버의 connect, 접속 테스트와 같은
 *       고정 속성({@link JdbcProviderSpi#fixedProperties}: 로그인은 접속 제한 시간에 끝난다), 로그인 바로 뒤의 {@code
 *       setNetworkTimeout}({@link QueryTimeouts#POOL_READ_TIMEOUT} 330 초, BACKLOG P107-5. 실패하면 연결을
 *       닫고 정리된 예외), 정리된 예외. 연결은 {@link SanitizingJdbcProxy} 로 감싸여 있어서 connect 뒤에 HikariCP 7.0.2 가
 *       연결에 부르는 모든 호출(연결 준비의 setReadOnly(readOnly=true 라서), getAutoCommit, getTransactionIsolation,
 *       getNetworkTimeout/setNetworkTimeout, isValid, 빌릴 때의 확인, beginRequest/endRequest, 돌려받을 때의
 *       rollback 과 상태 되돌리기, close, 종료 때의 abort)과 업무 코드의 호출이 실패해도 Hikari 는 정리된 {@link
 *       DriverCallFailedException} 만 받는다 (BACKLOG P107-R3). 그래서 Hikari 의 로그(어느 수준이든)와 Hikari 가 던지는
 *       예외의 원인에 드라이버 메시지가 없다. SQLState 와 오류 코드는 남으므로 Hikari 가 연결을 버릴지 정하는
 *       판단(ProxyConnection.checkException)은 그대로다.
 *   <li>Hikari 의 connectionTimeout(빌리기 대기)과 validationTimeout 은 그대로 설정의 접속 제한 시간을 따른다.
 *   <li>생성자가 Provider 의 모양을 검사한다 (P1-12a, BACKLOG P108A-R6, {@code
 *       ConnectionProperties.checkProvider}).
 *   <li>조회 경로(P1-12b)는 {@link #ensureOpen} 으로 연다: 풀마다 연 행의 버전을 기억하고, 같은 버전이면 열린 풀을 그대로 쓰며 버전이 다를 때만
 *       닫고 다시 연다. 판단과 열기는 {@link #open}, {@link #close} 와 같은 잠금 안이라 같은 버전의 조회 둘이 서로의 풀을 닫지 않는다
 *       ({@link #open} 은 같은 ID 의 풀을 언제나 먼저 닫는다). 카탈로그가 다시 읽은 행이 없거나 꺼졌으면 {@link #closeIfVersion} 이
 *       그 조회가 연 버전의 풀만 닫는다 (리뷰 B-R2).
 *   <li>조회 경로는 {@link #lease} 로 빌린다 (P1-12b F13, 사람의 결정 B4 「둘 다 적용 (권장)」, Queen 의 정함 C2-R1): 실패한
 *       조회(조회가 아닌 문장 포함)의 연결은 그 연결을 준 바로 그 풀에서 내보낸다 ({@link Lease#evict()}). 그 문장이 바꾼 세션 설정이 다음 조회로
 *       넘어가지 않는다.
 *   <li>Spring 빈이 아니다 (앱의 DataSource 는 Metadata 저장소 하나뿐이다). 앱은 종료할 때 {@link #closeAll()} 을 부른다.
 * </ul>
 */
public final class HikariConnectionPools implements ConnectionPools, AutoCloseable {

  public static final String POOL_NAME_PREFIX = "queryhub-conn-";

  /** 연결을 기다리는 시간 = 접속 제한 시간 + 이 여유. */
  static final Duration BORROW_MARGIN = Duration.ofSeconds(2);

  /** {@link #open} 으로 버전 없이 연 풀의 버전. 저장된 행의 버전은 1 부터라서 어느 행 버전과도 같지 않다. */
  static final long UNVERSIONED = 0;

  private record Pool(
      HikariDataSource dataSource,
      DriverConnectDataSource source,
      DatabaseType type,
      long version) {
    void close() {
      try {
        dataSource.close();
      } finally {
        source.close();
      }
    }
  }

  private final Map<DatabaseType, JdbcProviderSpi> providers;
  private final Duration borrowMargin;
  private final Map<ConnectionId, Pool> pools = new HashMap<>();

  /**
   * @throws IllegalArgumentException 같은 DB 종류의 Provider 가 둘 이상이면
   * @throws IllegalStateException Provider 가 잘못 만들어졌으면: 허용 옵션에 값 집합이 없거나 비어 있거나, 스스로 해석하는 옵션이 허용
   *     옵션에 없거나, 고정 속성에 user 나 password 가 있으면. 메시지에는 DB 종류만 있다
   */
  public HikariConnectionPools(Collection<? extends JdbcProviderSpi> providers) {
    this(providers, BORROW_MARGIN);
  }

  /** 테스트용: 연결을 기다리는 여유를 바꾼다. */
  HikariConnectionPools(Collection<? extends JdbcProviderSpi> providers, Duration borrowMargin) {
    Objects.requireNonNull(providers, "providers");
    EnumMap<DatabaseType, JdbcProviderSpi> byType = new EnumMap<>(DatabaseType.class);
    for (JdbcProviderSpi provider : providers) {
      ConnectionProperties.checkProvider(provider);
      if (byType.putIfAbsent(provider.type(), provider) != null) {
        throw new IllegalArgumentException("DB 종류 " + provider.type() + " 의 Provider 가 둘 이상이다.");
      }
    }
    this.providers = byType;
    this.borrowMargin = Objects.requireNonNull(borrowMargin, "borrowMargin");
  }

  @Override
  public synchronized void open(
      ConnectionId id, ConnectionSettings settings, ConnectionPassword password) {
    openAt(id, UNVERSIONED, settings, password);
  }

  @Override
  public synchronized boolean ensureOpen(
      ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(password, "password");
    if (version < 1) {
      throw new IllegalArgumentException("접속 정보의 버전은 1 이상이어야 한다.");
    }
    Pool current = pools.get(id);
    if (current != null && current.version() == version && !current.dataSource().isClosed()) {
      return false;
    }
    openAt(id, version, settings, password);
    return true;
  }

  private void openAt(
      ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(password, "password");
    JdbcProviderSpi spi = providers.get(settings.type());
    if (spi == null) {
      throw InvalidConnectionSettingsException.unsupportedType(settings.type());
    }
    // 검사(옵션 허용 목록)를 먼저 한다: 실패하면 기존 풀은 그대로다.
    DriverConnectDataSource source =
        DriverConnectDataSource.create(
            spi, settings, password, DriverConnectDataSource.Purpose.POOL);
    Pool previous = pools.remove(id);
    if (previous != null) {
      previous.close();
    }
    HikariDataSource dataSource;
    try {
      dataSource = new HikariDataSource(config(id, settings, source));
    } catch (RuntimeException failure) {
      source.close();
      throw failure;
    }
    pools.put(id, new Pool(dataSource, source, settings.type(), version));
  }

  private HikariConfig config(
      ConnectionId id, ConnectionSettings settings, DriverConnectDataSource source) {
    long connectMillis = settings.connectTimeout().toMillis();
    HikariConfig config = new HikariConfig();
    config.setPoolName(POOL_NAME_PREFIX + id.value());
    config.setDataSource(source);
    config.setMaximumPoolSize(settings.maxPoolSize());
    config.setMinimumIdle(0);
    config.setReadOnly(true);
    config.setRegisterMbeans(false);
    config.setAllowPoolSuspension(false);
    // 여는 순간 접속하지 않는다: 앱 기동이 업무 DB 에 기대지 않는다.
    config.setInitializationFailTimeout(-1);
    config.setConnectionTimeout(connectMillis + borrowMargin.toMillis());
    config.setValidationTimeout(connectMillis);
    return config;
  }

  /** 조회 경로가 빌린 연결과 그 연결을 준 풀 (P1-12b F13). 그사이 같은 ID 의 풀이 다시 열려도(행 버전이 바뀌었다) 내보내기는 연결을 준 풀에 한다. */
  static final class Lease implements JdbcQueryExecutor.Borrowed {
    private final HikariDataSource owner;
    private final Connection connection;

    private Lease(HikariDataSource owner, Connection connection) {
      this.owner = owner;
      this.connection = connection;
    }

    @Override
    public Connection connection() {
      return connection;
    }

    /**
     * 아직 닫지 않은 연결을 풀에서 내보낸다 (HikariCP 7.0.2 {@code HikariDataSource.evictConnection}, javap 로 확인):
     * 풀은 그 항목을 바로 빼고 물리 연결을 자기 닫기 스레드에서 닫는다. 다시 빌려주지 않는다. 내보낸 뒤 이 연결의 {@code close()} 는 부르지 않는다:
     * Hikari 의 close 는 상태 되돌리기(setAutoCommit)와 clearWarnings 를 물리 연결에 보내는데, 그 연결은 닫히는 중이다. 로그는
     * Hikari 의 DEBUG 줄(풀 이름, 연결의 toString: 인터페이스, DB 종류, 식별 번호, 이유)뿐이고 SQL, 값, 드라이버 글이 없다.
     *
     * @return 내보냈으면 true. 풀이 이미 닫혔으면 false (닫힌 풀은 돌려받은 연결을 닫는다)
     */
    @Override
    public boolean evict() {
      if (owner.isClosed()) {
        return false;
      }
      owner.evictConnection(connection);
      return true;
    }
  }

  /**
   * 조회 경로용 (P1-12b F13): {@link #getConnection} 처럼 빌리고, 연결을 준 풀에서 그 연결을 내보낼 수 있게 한다.
   *
   * <p>풀은 저장된 행의 접속 정보로 열리므로, 조회가 유스케이스에서 여기까지 오는 사이에 행의 DB 종류가 바뀌고 다른 조회가 그 풀을 열 수 있다. 그러면 SQL 은
   * 앞의 DB 종류의 규칙으로 검사했는데 다른 DB 로 간다. 그래서 풀의 종류가 검사한 종류와 다르면 연결을 빌리지 않는다 (P2-05 cycle 2). 종류와 풀은 한
   * 잠금 안에서 함께 읽으므로 그 뒤에 풀이 바뀌어도 연결은 확인한 종류의 풀에서만 온다.
   *
   * @param type SQL 을 검사한 DB 종류
   * @throws IllegalStateException 열린 풀이 없거나 그 풀의 DB 종류가 type 이 아니면
   * @throws SQLException {@link #getConnection} 과 같다
   */
  Lease lease(ConnectionId id, DatabaseType type) throws SQLException {
    HikariDataSource owner = dataSource(id, Objects.requireNonNull(type, "type"));
    return new Lease(owner, owner.getConnection());
  }

  /**
   * 풀에서 연결을 꺼낸다 (readOnly). 다 쓰면 닫아 돌려준다.
   *
   * @throws IllegalStateException 열린 풀이 없으면
   * @throws SQLException 제한 시간 안에 연결을 얻지 못하면. 접속(Driver.connect) 실패이면 원인은 정리된 {@link
   *     ConnectionFailedException} 이다. 로그인 뒤의 setNetworkTimeout 이나 Hikari 가 연결에 부른 호출(연결 준비, 빌릴 때의
   *     확인 등)의 실패이면 원인 사슬에 정리된 {@link DriverCallFailedException} 이 있다 (분류, SQLState, 오류 코드). 돌려준
   *     연결과 그 연결이 돌려주는 JDBC 객체의 실패도 {@link DriverCallFailedException} 이다 (P1-12a)
   */
  public Connection getConnection(ConnectionId id) throws SQLException {
    return dataSource(id).getConnection();
  }

  @Override
  public synchronized void close(ConnectionId id) {
    Pool pool = pools.remove(Objects.requireNonNull(id, "id"));
    if (pool != null) {
      pool.close();
    }
  }

  @Override
  public synchronized boolean closeIfVersion(ConnectionId id, long version) {
    Pool pool = pools.get(Objects.requireNonNull(id, "id"));
    if (pool == null || pool.version() != version) {
      return false;
    }
    pools.remove(id);
    pool.close();
    return true;
  }

  @Override
  public synchronized boolean isOpen(ConnectionId id) {
    Pool pool = pools.get(Objects.requireNonNull(id, "id"));
    return pool != null && !pool.dataSource().isClosed();
  }

  @Override
  public synchronized void closeAll() {
    List<Pool> open = new ArrayList<>(pools.values());
    pools.clear();
    RuntimeException first = null;
    for (Pool pool : open) {
      try {
        pool.close();
      } catch (RuntimeException failure) {
        if (first == null) {
          first = failure;
        }
      }
    }
    if (first != null) {
      throw first;
    }
  }

  @Override
  public void close() {
    closeAll();
  }

  /** 그 DB 종류로 연 풀. 종류가 다르면 열린 풀이 없는 것과 같다. */
  private synchronized HikariDataSource dataSource(ConnectionId id, DatabaseType type) {
    HikariDataSource open = dataSource(id);
    DatabaseType opened = pools.get(id).type();
    if (opened != type) {
      throw new IllegalStateException(
          "접속 풀의 DB 종류가 다르다: " + id + ", " + opened + " (조회 " + type + ")");
    }
    return open;
  }

  /** 테스트와 같은 패키지 코드용: 열린 풀. */
  synchronized HikariDataSource dataSource(ConnectionId id) {
    Pool pool = pools.get(Objects.requireNonNull(id, "id"));
    if (pool == null || pool.dataSource().isClosed()) {
      throw new IllegalStateException("열린 접속 풀이 없다: " + id);
    }
    return pool.dataSource();
  }

  /** 테스트용: 풀을 연 행의 버전 ({@link #open} 으로 열었으면 {@link #UNVERSIONED}). */
  synchronized long version(ConnectionId id) {
    Pool pool = pools.get(Objects.requireNonNull(id, "id"));
    if (pool == null) {
      throw new IllegalStateException("열린 접속 풀이 없다: " + id);
    }
    return pool.version();
  }

  /** 테스트용: 풀의 접속 경로. */
  synchronized DriverConnectDataSource source(ConnectionId id) {
    Pool pool = pools.get(Objects.requireNonNull(id, "id"));
    if (pool == null) {
      throw new IllegalStateException("열린 접속 풀이 없다: " + id);
    }
    return pool.source();
  }
}
