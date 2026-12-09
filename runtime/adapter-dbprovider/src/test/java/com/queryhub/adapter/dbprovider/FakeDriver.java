package com.queryhub.adapter.dbprovider;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * 단위 테스트용 java.sql.Driver. DriverManager 에 등록하지 않는다: 운영 코드가 DriverManager 를 쓰면 "No suitable driver"
 * 로 실패한다. 연결, 문장, 메타데이터는 Proxy 로 만든다.
 */
final class FakeDriver implements Driver {

  static final String URL_PREFIX = "jdbc:fake:";

  enum Mode {
    SUCCEED,
    THROW,
    RETURN_NULL,
    THROW_RUNTIME,
    /** 인터럽트되면 끝난다 (소켓이 아닌 대기). */
    BLOCK_INTERRUPTIBLY,
    /** 인터럽트를 무시하고 {@link #release} 까지 기다린 뒤 연결을 돌려준다. */
    BLOCK_IGNORING_INTERRUPTS
  }

  volatile Mode mode = Mode.SUCCEED;
  volatile Supplier<SQLException> failure = () -> new SQLException("fail", "08001");
  volatile SQLException validationFailure;

  final AtomicInteger connects = new AtomicInteger();
  final List<Properties> seenProperties = new CopyOnWriteArrayList<>();

  /** connect 가 받은 속성 객체 그대로 (사본이 아니다): 호출이 끝난 뒤 공통 코드가 비웠는지 본다 (P1-12a). */
  final List<Properties> givenProperties = new CopyOnWriteArrayList<>();

  /**
   * 연결, 문장, 메타데이터의 메서드마다 (인터페이스, 메서드 이름)으로 묻는다 (P1-12a). 예외를 돌려주면 그 호출이 그 예외를 던진다. null 이거나 null 을
   * 돌려주면 평소대로 답한다. toString, hashCode, equals 에는 묻지 않는다.
   */
  volatile BiFunction<Class<?>, String, Throwable> callFailure;

  /**
   * 조회 경로 시험용 (P1-12b): prepareStatement 가 돌려준 문장의 결과 집합 행 수. 열은 BIGINT 하나(N)이고 값은 1 부터다. 문장과 결과
   * 집합도 {@link #callFailure} 에 (PreparedStatement, ResultSet, ResultSetMetaData 인터페이스로) 묻는다.
   */
  volatile int resultRows = 1;

  /** P1-12b F13: prepareStatement 가 돌려준 문장의 execute() 가 결과 집합을 돌려주는가 (false 면 조회가 아닌 문장). */
  volatile boolean preparedReturnsResultSet = true;

  /**
   * P1-12b F14: prepareStatement 가 돌려준 문장의 첫 결과 집합 다음 갱신 수 (getUpdateCount 의 답, getMoreResults 는 늘
   * false). -1 은 결과가 더 없다는 뜻이고 0 이상이면 한 호출에 문장이 더 있었다는 뜻이다.
   */
  volatile int preparedNextUpdateCount = -1;

  final List<String> seenUrls = new CopyOnWriteArrayList<>();
  final List<FakeConnection> connections = new CopyOnWriteArrayList<>();
  final CountDownLatch entered = new CountDownLatch(1);
  final CountDownLatch release = new CountDownLatch(1);
  final AtomicBoolean interruptIgnored = new AtomicBoolean();

  @Override
  public Connection connect(String url, Properties info) throws SQLException {
    if (!acceptsURL(url)) {
      return null;
    }
    connects.incrementAndGet();
    seenUrls.add(url);
    Properties copy = new Properties();
    copy.putAll(info);
    seenProperties.add(copy);
    givenProperties.add(info);
    entered.countDown();
    switch (mode) {
      case THROW -> throw failure.get();
      case RETURN_NULL -> {
        return null;
      }
      case THROW_RUNTIME ->
          throw new IllegalStateException("runtime " + info.getProperty("password"));
      case BLOCK_INTERRUPTIBLY -> {
        try {
          new CountDownLatch(1).await();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new SQLException("interrupted", "08000");
        }
      }
      case BLOCK_IGNORING_INTERRUPTS -> {
        boolean released = false;
        while (!released) {
          try {
            release.await();
            released = true;
          } catch (InterruptedException ignored) {
            interruptIgnored.set(true);
          }
        }
      }
      default -> {}
    }
    FakeConnection connection = new FakeConnection(this, copy);
    connections.add(connection);
    return connection.proxy;
  }

  @Override
  public boolean acceptsURL(String url) {
    return url != null && url.startsWith(URL_PREFIX);
  }

  @Override
  public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
    return new DriverPropertyInfo[0];
  }

  @Override
  public int getMajorVersion() {
    return 1;
  }

  @Override
  public int getMinorVersion() {
    return 0;
  }

  @Override
  public boolean jdbcCompliant() {
    return false;
  }

  @Override
  public Logger getParentLogger() throws SQLFeatureNotSupportedException {
    throw new SQLFeatureNotSupportedException();
  }

  /** Proxy 연결의 상태. */
  static final class FakeConnection {
    final Connection proxy;
    final AtomicBoolean closed = new AtomicBoolean();
    final List<Boolean> readOnlyCalls = new CopyOnWriteArrayList<>();
    final List<String> executed = new CopyOnWriteArrayList<>();
    volatile boolean readOnly;
    volatile boolean autoCommit = true;

    /**
     * 연결에 불린 메서드 이름, 부른 순서대로 (P1-12a). Object 의 메서드는 빼고, 실패하도록 정한 호출도 넣는다. 그 가운데
     * get/setNetworkTimeout 은 값과 함께 {@code "getNetworkTimeout=330000"}, {@code
     * "setNetworkTimeout=330000"} 처럼 남는다 (get 은 그때의 값, set 은 받은 값. set 이 실패하면 받은 값만 남고 상태는 그대로다).
     */
    final List<String> calls = new CopyOnWriteArrayList<>();

    /**
     * prepareStatement 가 돌려준 문장과 그 결과 집합에 불린 메서드 ({@code "PreparedStatement.execute"} 처럼, P1-12b).
     */
    final List<String> statementCalls = new CopyOnWriteArrayList<>();

    /** setNetworkTimeout 이 받은 실행기 (P1-12a). */
    final List<Executor> networkTimeoutExecutors = new CopyOnWriteArrayList<>();

    /**
     * 드라이버의 읽기 제한(밀리초) (P1-12a). 실제 드라이버처럼 처음 값은 로그인 속성의 connectTimeout 이고(없으면 0),
     * setNetworkTimeout 이 바꾸고 getNetworkTimeout 이 돌려준다.
     */
    volatile int networkTimeout;

    private final FakeDriver driver;

    FakeConnection(FakeDriver driver, Properties login) {
      this.driver = driver;
      this.networkTimeout = Integer.parseInt(login.getProperty("connectTimeout", "0"));
      this.proxy =
          (Connection)
              Proxy.newProxyInstance(
                  FakeDriver.class.getClassLoader(),
                  new Class<?>[] {Connection.class},
                  (self, method, args) -> connectionCall(self, method, args));
    }

    private Object connectionCall(Object self, Method method, Object[] args) throws Throwable {
      if (method.getDeclaringClass() != Object.class) {
        calls.add(
            method.getName().equals("setNetworkTimeout")
                ? "setNetworkTimeout=" + args[1]
                : method.getName().equals("getNetworkTimeout")
                    ? "getNetworkTimeout=" + networkTimeout
                    : method.getName());
        if (method.getName().equals("setNetworkTimeout")) {
          networkTimeoutExecutors.add((Executor) args[0]);
        }
      }
      driver.failIfAsked(Connection.class, method);
      switch (method.getName()) {
        case "setNetworkTimeout" -> {
          networkTimeout = (Integer) args[1];
          return null;
        }
        case "getNetworkTimeout" -> {
          return networkTimeout;
        }
        case "close" -> {
          closed.set(true);
          return null;
        }
        case "isClosed" -> {
          return closed.get();
        }
        case "isValid" -> {
          return !closed.get();
        }
        case "setReadOnly" -> {
          readOnly = (Boolean) args[0];
          readOnlyCalls.add(readOnly);
          return null;
        }
        case "isReadOnly" -> {
          return readOnly;
        }
        case "setAutoCommit" -> {
          autoCommit = (Boolean) args[0];
          return null;
        }
        case "getAutoCommit" -> {
          return autoCommit;
        }
        case "getTransactionIsolation" -> {
          return Connection.TRANSACTION_READ_COMMITTED;
        }
        case "createStatement" -> {
          return statement();
        }
        case "prepareStatement" -> {
          return preparedStatement();
        }
        case "getMetaData" -> {
          return metaData();
        }
        case "toString" -> {
          return "FakeConnection";
        }
        case "hashCode" -> {
          return System.identityHashCode(self);
        }
        case "equals" -> {
          return self == args[0];
        }
        default -> {
          return defaultValue(method.getReturnType());
        }
      }
    }

    private Statement statement() {
      return (Statement)
          Proxy.newProxyInstance(
              FakeDriver.class.getClassLoader(),
              new Class<?>[] {Statement.class},
              (self, method, args) -> {
                driver.failIfAsked(Statement.class, method);
                if (method.getName().equals("execute")) {
                  executed.add((String) args[0]);
                  SQLException failure = driver.validationFailure;
                  if (failure != null) {
                    throw failure;
                  }
                  return true;
                }
                if (method.getName().equals("toString")) {
                  return "FakeStatement";
                }
                return defaultValue(method.getReturnType());
              });
    }

    private PreparedStatement preparedStatement() {
      return (PreparedStatement)
          Proxy.newProxyInstance(
              FakeDriver.class.getClassLoader(),
              new Class<?>[] {PreparedStatement.class},
              (self, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return FakeJdbc.objectMethod(self, "PreparedStatement", method, args);
                }
                statementCalls.add("PreparedStatement." + method.getName());
                driver.failIfAsked(PreparedStatement.class, method);
                return switch (method.getName()) {
                  case "execute" -> driver.preparedReturnsResultSet;
                  case "getResultSet" -> driver.preparedReturnsResultSet ? resultSet() : null;
                  case "getUpdateCount" -> driver.preparedNextUpdateCount;
                  default -> defaultValue(method.getReturnType());
                };
              });
    }

    private ResultSet resultSet() {
      int rows = driver.resultRows;
      int[] cursor = {0};
      return (ResultSet)
          Proxy.newProxyInstance(
              FakeDriver.class.getClassLoader(),
              new Class<?>[] {ResultSet.class},
              (self, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return FakeJdbc.objectMethod(self, "ResultSet", method, args);
                }
                statementCalls.add("ResultSet." + method.getName());
                if (method.getName().equals("getObject") && args.length == 1) {
                  throw new AssertionError("ResultSet.getObject(int|String) 는 부르지 않아야 한다");
                }
                driver.failIfAsked(ResultSet.class, method);
                return switch (method.getName()) {
                  case "next" -> ++cursor[0] <= rows;
                  case "getLong" -> (long) cursor[0];
                  case "getMetaData" -> resultSetMetaData();
                  default -> defaultValue(method.getReturnType());
                };
              });
    }

    private ResultSetMetaData resultSetMetaData() {
      return (ResultSetMetaData)
          Proxy.newProxyInstance(
              FakeDriver.class.getClassLoader(),
              new Class<?>[] {ResultSetMetaData.class},
              (self, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return FakeJdbc.objectMethod(self, "ResultSetMetaData", method, args);
                }
                driver.failIfAsked(ResultSetMetaData.class, method);
                return switch (method.getName()) {
                  case "getColumnCount" -> 1;
                  case "getColumnLabel" -> "N";
                  case "getColumnType" -> Types.BIGINT;
                  case "getColumnTypeName" -> "BIGINT";
                  case "getPrecision" -> 19;
                  default -> defaultValue(method.getReturnType());
                };
              });
    }

    private DatabaseMetaData metaData() {
      return (DatabaseMetaData)
          Proxy.newProxyInstance(
              FakeDriver.class.getClassLoader(),
              new Class<?>[] {DatabaseMetaData.class},
              (self, method, args) -> {
                driver.failIfAsked(DatabaseMetaData.class, method);
                return switch (method.getName()) {
                  case "getDatabaseProductName" -> "FakeDB";
                  case "getDatabaseProductVersion" -> "1.2.3";
                  case "toString" -> "FakeMetaData";
                  default -> defaultValue(method.getReturnType());
                };
              });
    }
  }

  /** {@link #callFailure} 가 이 호출에 예외를 주면 던진다. Object 의 메서드는 묻지 않는다. */
  void failIfAsked(Class<?> type, Method method) throws Throwable {
    BiFunction<Class<?>, String, Throwable> asked = callFailure;
    if (asked == null || method.getDeclaringClass() == Object.class) {
      return;
    }
    Throwable failure = asked.apply(type, method.getName());
    if (failure != null) {
      throw failure;
    }
  }

  static Object defaultValue(Class<?> type) {
    if (type == boolean.class) {
      return false;
    }
    if (type == int.class) {
      return 0;
    }
    if (type == long.class) {
      return 0L;
    }
    if (type.isPrimitive() && type != void.class) {
      return 0;
    }
    return null;
  }
}
