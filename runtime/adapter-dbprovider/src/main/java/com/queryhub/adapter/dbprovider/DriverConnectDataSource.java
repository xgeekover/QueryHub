package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;

/**
 * Provider 의 드라이버로 {@link Driver#connect} 를 부르는 DataSource. 접속 테스트와 커넥션 풀이 함께 쓰는 유일한 접속 경로다.
 * 쓰임새({@link Purpose})마다 하나씩 만든다. 두 쓰임새 모두 Provider 의 고정 속성({@link
 * JdbcProviderSpi#fixedProperties}: 접속, 로그인, 읽기 제한 = 설정의 접속 제한 시간)으로 로그인한다. 그래서 응답 없는 서버에서 로그인은 접속
 * 제한 시간에 끝나고, 풀의 연결 추가 스레드나 드라이버의 로그인 스레드가 남지 않는다.
 *
 * <ul>
 *   <li>풀용이면 {@link Driver#connect} 가 성공한 바로 뒤, 연결을 감싸 HikariCP 에 주기 전에 드라이버 연결에 {@code
 *       setNetworkTimeout(실행기, }{@link #POOL_NETWORK_TIMEOUT_MILLIS}{@code )} 를 한 번 부른다 (P1-12a,
 *       BACKLOG P107-5, 사람의 결정 Q7 「30초·상한 300초 (권장)」): 풀 연결의 드라이버 읽기 제한은 {@link
 *       QueryTimeouts#POOL_READ_TIMEOUT}(330 초)이다. Hikari 는 첫 연결에서 이 값을 {@code getNetworkTimeout}
 *       으로 읽고 연결 준비와 확인 뒤에 이 값으로 되돌린다. 네 드라이버 모두 이 호출이 로그인 뒤의 소켓 읽기 제한({@code
 *       Socket.setSoTimeout})을 바꾼다 (javap: MariaDB Connector/J 3.5.11, pgjdbc 42.7.14, ojdbc17
 *       23.26.3.0.0, mssql-jdbc 13.4.0.jre11). 호출이 실패하면 연결을 닫고 정리된 {@link
 *       DriverCallFailedException} 을 던진다: 짧은 읽기 제한이나 제한 없는 연결은 풀에 들어가지 않는다.
 *   <li>JDBC 전역 드라이버 등록부를 쓰지 않는다: 클래스패스의 다른 드라이버가 URL 을 가로채지 못한다.
 *   <li>비밀번호는 char[] 사본으로 들고 있다가 접속하는 순간에만 속성에 넣고, 호출이 끝나면 속성을 비운다. {@link #close()} 가 사본을 지운다.
 *   <li>{@link Driver#connect} 의 드라이버 예외는 {@link ConnectionFailedException}(고정 메시지, 원인 없음)으로 바꾼다.
 *       로그에는 분류, SQLState, 오류 코드, 예외 클래스 이름만 남긴다.
 *   <li>풀용이면 연결을 {@link SanitizingJdbcProxy} 로 감싸 돌려준다 (P1-12a, BACKLOG P107-R3): connect 뒤에
 *       풀(HikariCP 7.0.2)과 업무 코드가 그 연결과 그것이 돌려준 JDBC 객체(Statement, ResultSet, 메타데이터 등)에 부르는 모든 호출의
 *       드라이버 예외가 {@link DriverCallFailedException}(고정 메시지, 원인 없음, 분류와 SQLState 와 오류 코드만)로 바뀌고, 로그는
 *       위와 같이 남는다. 그래서 Hikari 의 로그(어느 수준이든)와 Hikari 가 던지는 예외의 원인에 드라이버 메시지가 없다. 로그 수준 (P1-12b, 사람의
 *       결정 B3 「조회당 INFO 한 줄 (권장)」, BACKLOG P112A-3): Statement 계열, ResultSet, 메타데이터, LOB 객체의 호출
 *       실패({@link #PER_CALL_DEBUG_OWNERS})는 DEBUG 다 (실패한 조회는 조회 경로가 INFO 한 줄을 따로 남긴다). Connection 의
 *       호출 실패와 그 밖의 호출, 접속 실패는 WARN 그대로다. 접속 테스트용은 감싸지 않는다: 접속 테스트({@link JdbcDatabaseProvider})는
 *       Hikari 를 거치지 않고 실패를 고정 결과로 바꾸므로 결과와 로그가 P1-12a 전과 같다.
 * </ul>
 */
final class DriverConnectDataSource implements DataSource, AutoCloseable {

  private static final org.slf4j.Logger LOG =
      LoggerFactory.getLogger(DriverConnectDataSource.class);

  private static final String CONNECT_FAILURE = "업무 DB 접속 실패";
  private static final String VALIDATION_FAILURE = "업무 DB 확인 쿼리 실패";
  private static final String CALL_FAILURE = "업무 DB 드라이버 호출 실패";

  private static final String SET_NETWORK_TIMEOUT = "Connection.setNetworkTimeout";

  /**
   * 호출 실패 줄을 DEBUG 로 남기는 객체 (P1-12b, 사람의 결정 B3 「조회당 INFO 한 줄 (권장)」): Statement 계열, ResultSet,
   * 메타데이터, LOB. 업무 SQL 의 실패는 이 객체들에서 나고 조회 경로가 조회마다 INFO 한 줄로 남긴다. 여기 없는 객체(Connection, Savepoint
   * 등)의 호출 실패는 WARN 이다.
   */
  static final Set<String> PER_CALL_DEBUG_OWNERS =
      Set.of(
          "Statement",
          "PreparedStatement",
          "CallableStatement",
          "ResultSet",
          "DatabaseMetaData",
          "ResultSetMetaData",
          "ParameterMetaData",
          "Blob",
          "Clob",
          "NClob");

  /** {@code setNetworkTimeout} 실행기의 스레드 이름. */
  static final String NETWORK_TIMEOUT_THREAD = "queryhub-pool-network-timeout";

  /** 풀 연결의 드라이버 읽기 제한(밀리초): {@link QueryTimeouts#POOL_READ_TIMEOUT}. */
  static final int POOL_NETWORK_TIMEOUT_MILLIS =
      Math.toIntExact(QueryTimeouts.POOL_READ_TIMEOUT.toMillis());

  /**
   * {@code setNetworkTimeout} 에 주는 실행기. ojdbc17 은 null 을 거부하고
   * (PhysicalConnection.setNetworkTimeout: 제한 시간이 0 보다 크고 실행기가 null 이면 드라이버 오류 번호 284 의
   * SQLException), 받은 실행기를 closeExecutor 로 두었다가 LOB 의 zero-copy 읽기 실패 때 연결의 close 를 그 실행기에 맡긴다
   * (T4C8TTILobd.unmarshalLobData → doAsynchronousClose). 호출한 스레드에서 바로 돌리는 실행기는 그 close 를 드라이버의 읽기
   * 경로 안에서 돌리므로 쓰지 않는다. 나머지 세 드라이버는 실행기를 쓰지 않는다. 스레드는 일이 들어올 때만 하나 생기고(데몬, 이름 {@value
   * #NETWORK_TIMEOUT_THREAD}) 10 초 쉬면 끝난다. Hikari 는 연결 준비 때 자기 실행기로 다시 부르므로 이 실행기가 쓰일 수 있는 때는 이 호출과
   * Hikari 의 연결 준비 사이뿐이다.
   */
  private static final Executor NETWORK_TIMEOUT_EXECUTOR = networkTimeoutExecutor();

  /** 연결의 쓰임새 (P1-12a). 로그인 속성은 같고, 로그인 뒤의 처리만 다르다. */
  enum Purpose {
    /** 접속 테스트와 설정 검사({@link JdbcDatabaseProvider}): 연결을 그대로 돌려준다. */
    CONNECTION_TEST,
    /**
     * 풀 연결({@link HikariConnectionPools}): 로그인 뒤에 읽기 제한을 {@link
     * DriverConnectDataSource#POOL_NETWORK_TIMEOUT_MILLIS} 로 늘리고 {@link SanitizingJdbcProxy} 로 감싸
     * 돌려준다.
     */
    POOL
  }

  private final JdbcProviderSpi spi;
  private final Driver driver;
  private final String url;
  private final Properties baseProperties;
  private final String username;
  private final ConnectionPassword password;
  private final Purpose purpose;
  private volatile int loginTimeoutSeconds;

  private DriverConnectDataSource(
      JdbcProviderSpi spi,
      Driver driver,
      String url,
      Properties baseProperties,
      String username,
      ConnectionPassword password,
      Purpose purpose) {
    this.spi = spi;
    this.driver = driver;
    this.url = url;
    this.baseProperties = baseProperties;
    this.username = username;
    this.password = password;
    this.purpose = purpose;
  }

  /** 접속 테스트용 ({@link Purpose#CONNECTION_TEST}). */
  static DriverConnectDataSource create(
      JdbcProviderSpi spi, ConnectionSettings settings, ConnectionPassword password) {
    return create(spi, settings, password, Purpose.CONNECTION_TEST);
  }

  /**
   * 옵션을 검사하고 쓰임새의 URL 과 속성을 준비한다. 아직 접속하지 않는다.
   *
   * @throws com.queryhub.domain.connection.InvalidConnectionSettingsException 허용되지 않은 옵션이나 옵션 값이
   *     있으면
   */
  static DriverConnectDataSource create(
      JdbcProviderSpi spi,
      ConnectionSettings settings,
      ConnectionPassword password,
      Purpose purpose) {
    Objects.requireNonNull(spi, "spi");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(password, "password");
    Objects.requireNonNull(purpose, "purpose");
    if (settings.type() != spi.type()) {
      throw new IllegalArgumentException(
          "접속 설정의 DB 종류(" + settings.type() + ")가 Provider(" + spi.type() + ")와 다르다.");
    }
    Properties properties = ConnectionProperties.build(spi, settings);
    String url = Objects.requireNonNull(spi.jdbcUrl(settings), "jdbcUrl");
    Driver driver = Objects.requireNonNull(spi.driver(), "driver");
    return new DriverConnectDataSource(
        spi, driver, url, properties, settings.username(), password.copy(), purpose);
  }

  @Override
  public Connection getConnection() throws SQLException {
    Properties properties = new Properties();
    properties.putAll(baseProperties);
    properties.setProperty(ConnectionProperties.USER, username);
    char[] secret = password.copyChars();
    try {
      properties.setProperty(ConnectionProperties.PASSWORD, new String(secret));
    } finally {
      Arrays.fill(secret, '\0');
    }
    Connection connection;
    try {
      connection = driver.connect(url, properties);
    } catch (SQLException failure) {
      throw sanitized(failure);
    } catch (RuntimeException failure) {
      log(ConnectionFailureKind.CONNECTION_FAILED, null, 0, failure);
      throw new ConnectionFailedException(ConnectionFailureKind.CONNECTION_FAILED, null, 0);
    } finally {
      // 드라이버가 속성 객체를 들고 있더라도 비밀번호 문자열을 더는 가리키지 않게 한다.
      properties.clear();
    }
    if (connection == null) {
      // Driver.connect 는 URL 이 자기 것이 아니면 null 을 돌려준다 (Provider 의 URL 과 드라이버가 맞지 않는다).
      LOG.warn("업무 DB 드라이버가 접속 URL 을 받아들이지 않았다: type={}", spi.type());
      throw new ConnectionFailedException(ConnectionFailureKind.CONNECTION_FAILED, null, 0);
    }
    if (purpose != Purpose.POOL) {
      return connection;
    }
    raiseReadTimeoutForThePool(connection);
    return SanitizingJdbcProxy.wrap(connection, spi.type(), this::sanitizedCall);
  }

  /**
   * 풀 연결의 읽기 제한을 {@link #POOL_NETWORK_TIMEOUT_MILLIS} 로 늘린다. 실패하면 연결을 닫고 정리된 예외를 던진다 (로그와 예외에는 분류,
   * SQLState, 오류 코드, 예외 클래스 이름만 있다).
   */
  private void raiseReadTimeoutForThePool(Connection connection) throws SQLException {
    boolean raised = false;
    try {
      connection.setNetworkTimeout(NETWORK_TIMEOUT_EXECUTOR, POOL_NETWORK_TIMEOUT_MILLIS);
      raised = true;
    } catch (SQLException | RuntimeException failure) {
      throw sanitizedCall(SET_NETWORK_TIMEOUT, failure);
    } finally {
      if (!raised) {
        closeQuietly(connection);
      }
    }
  }

  private void closeQuietly(Connection connection) {
    try {
      connection.close();
    } catch (SQLException | RuntimeException closeFailure) {
      // 정리된 로그만 남기고 버린다: 호출한 쪽은 setNetworkTimeout 의 실패를 받는다.
      sanitizedCall("Connection.close", closeFailure);
    }
  }

  private static Executor networkTimeoutExecutor() {
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            1,
            1,
            10,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            task -> {
              Thread thread = new Thread(task, NETWORK_TIMEOUT_THREAD);
              thread.setDaemon(true);
              return thread;
            });
    executor.allowCoreThreadTimeOut(true);
    return executor;
  }

  /**
   * 풀 연결의 드라이버 호출 실패를 정리한다 ({@link SanitizingJdbcProxy.Failures}). SQLException 이면 Provider 의 분류기로
   * 분류하고, 다음 예외 사슬(최대 {@value DriverCallFailedException#MAX_CHAIN} 개)도 같은 방식의 사본으로 잇는다. 다른 예외는
   * CONNECTION_FAILED 다. 로그에는 부른 메서드, 분류, SQLState, 오류 코드, 예외 클래스 이름만 남는다. 이미 정리된 예외는 그대로 돌려준다.
   */
  SQLException sanitizedCall(String call, Throwable failure) {
    if (failure instanceof DriverCallFailedException
        || failure instanceof ConnectionFailedException) {
      return (SQLException) failure;
    }
    if (!(failure instanceof SQLException sql)) {
      logCall(call, ConnectionFailureKind.CONNECTION_FAILED, null, 0, failure);
      return new DriverCallFailedException(ConnectionFailureKind.CONNECTION_FAILED, null, 0);
    }
    ConnectionFailureKind kind = classify(spi, sql);
    logCall(call, kind, sql.getSQLState(), sql.getErrorCode(), sql);
    DriverCallFailedException first =
        new DriverCallFailedException(kind, sql.getSQLState(), sql.getErrorCode());
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    seen.add(sql);
    SQLException next = sql.getNextException();
    for (int count = 1;
        next != null && count < DriverCallFailedException.MAX_CHAIN && seen.add(next);
        count++) {
      first.setNextException(
          new DriverCallFailedException(
              classify(spi, next), next.getSQLState(), next.getErrorCode()));
      next = next.getNextException();
    }
    return first;
  }

  /** 드라이버 예외를 분류하고 정리된 예외로 바꾼다. 원래 예외의 메시지와 원인은 어디에도 남지 않는다. */
  ConnectionFailedException sanitized(SQLException failure) {
    if (failure instanceof ConnectionFailedException already) {
      return already;
    }
    ConnectionFailureKind kind = classify(spi, failure);
    log(kind, failure.getSQLState(), failure.getErrorCode(), failure);
    return new ConnectionFailedException(kind, failure.getSQLState(), failure.getErrorCode());
  }

  /**
   * 확인 쿼리(연결은 됨)의 실패 분류: 드라이버 분류가 TIMEOUT 이면 TIMEOUT, 아니면 VALIDATION_FAILED. 로그에도 결과와 같은 분류를 남긴다.
   */
  ConnectionFailureKind validationFailure(SQLException failure) {
    ConnectionFailureKind kind =
        classify(spi, failure) == ConnectionFailureKind.TIMEOUT
            ? ConnectionFailureKind.TIMEOUT
            : ConnectionFailureKind.VALIDATION_FAILED;
    log(VALIDATION_FAILURE, kind, failure.getSQLState(), failure.getErrorCode(), failure);
    return kind;
  }

  static ConnectionFailureKind classify(JdbcProviderSpi spi, SQLException failure) {
    try {
      ConnectionFailureKind kind = spi.classify(failure);
      return kind == null ? ConnectionFailureKind.CONNECTION_FAILED : kind;
    } catch (RuntimeException classifierFailure) {
      return ConnectionFailureKind.CONNECTION_FAILED;
    }
  }

  private void log(ConnectionFailureKind kind, String sqlState, int vendorCode, Throwable failure) {
    log(CONNECT_FAILURE, kind, sqlState, vendorCode, failure);
  }

  private void logCall(
      String call, ConnectionFailureKind kind, String sqlState, int vendorCode, Throwable failure) {
    // 예외 객체를 로그 인자로 넘기지 않는다: 스택 트레이스에 드라이버 메시지가 찍힌다.
    String format = "{}: type={}, call={}, kind={}, sqlState={}, vendorCode={}, exception={}";
    Object[] arguments = {
      CALL_FAILURE,
      spi.type(),
      call,
      kind,
      ConnectionFailedException.safeSqlState(sqlState),
      vendorCode,
      failure.getClass().getName()
    };
    if (isPerCallDebug(call)) {
      LOG.debug(format, arguments);
    } else {
      LOG.warn(format, arguments);
    }
  }

  /** 호출 실패 줄이 DEBUG 인가: 부른 메서드({@code 객체.메서드})의 객체가 {@link #PER_CALL_DEBUG_OWNERS} 에 있다. */
  static boolean isPerCallDebug(String call) {
    int dot = call == null ? -1 : call.indexOf('.');
    return dot > 0 && PER_CALL_DEBUG_OWNERS.contains(call.substring(0, dot));
  }

  private void log(
      String what, ConnectionFailureKind kind, String sqlState, int vendorCode, Throwable failure) {
    // 예외 객체를 로그 인자로 넘기지 않는다: 스택 트레이스에 드라이버 메시지가 찍힌다.
    LOG.warn(
        "{}: type={}, kind={}, sqlState={}, vendorCode={}, exception={}",
        what,
        spi.type(),
        kind,
        ConnectionFailedException.safeSqlState(sqlState),
        vendorCode,
        failure.getClass().getName());
  }

  /** 비밀번호 사본을 0 으로 덮는다. 이후 {@link #getConnection()} 은 실패한다. */
  @Override
  public void close() {
    password.destroy();
  }

  boolean isClosed() {
    return password.isDestroyed();
  }

  @Override
  public Connection getConnection(String user, String pass) throws SQLException {
    throw new SQLFeatureNotSupportedException("이 DataSource 는 설정된 사용자로만 접속한다.");
  }

  @Override
  public PrintWriter getLogWriter() {
    return null;
  }

  @Override
  public void setLogWriter(PrintWriter out) {
    // 드라이버 로그 출력은 쓰지 않는다.
  }

  /** 풀이 넣는 값을 기억만 한다. 드라이버의 제한 시간은 Provider 의 고정 속성이 정한다. */
  @Override
  public void setLoginTimeout(int seconds) {
    this.loginTimeoutSeconds = seconds;
  }

  @Override
  public int getLoginTimeout() {
    return loginTimeoutSeconds;
  }

  @Override
  public Logger getParentLogger() throws SQLFeatureNotSupportedException {
    throw new SQLFeatureNotSupportedException("java.util.logging 을 쓰지 않는다.");
  }

  @Override
  public <T> T unwrap(Class<T> iface) throws SQLException {
    if (iface != null && iface.isInstance(this)) {
      return iface.cast(this);
    }
    throw new SQLException("감싼 객체가 없다.");
  }

  @Override
  public boolean isWrapperFor(Class<?> iface) {
    return iface != null && iface.isInstance(this);
  }

  /** 테스트용: 쓰임새. */
  Purpose purpose() {
    return purpose;
  }

  /** 로그와 풀 설정 출력에 쓰인다. URL 은 검사된 필드로만 만들었고 비밀번호는 없다. */
  @Override
  public String toString() {
    return "DriverConnectDataSource[type=" + spi.type() + ", url=" + url + "]";
  }
}
