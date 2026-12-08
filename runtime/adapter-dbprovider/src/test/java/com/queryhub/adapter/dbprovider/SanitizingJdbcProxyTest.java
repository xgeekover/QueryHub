package com.queryhub.adapter.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.dbprovider.DriverConnectDataSource.Purpose;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.DatabaseType;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.ClientInfoStatus;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Wrapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * P1-12a AC9 (BACKLOG P107-R3): 풀 연결의 정리 감싸개. java.sql.Connection, Statement, PreparedStatement,
 * CallableStatement, ResultSet, DatabaseMetaData, ResultSetMetaData 의 모든 추상 메서드(와 기본 메서드)가 감싸개를 지나
 * 드라이버 객체에 닿고, 드라이버 예외는 감시 문구 없이 분류, SQLState, 오류 코드만 남는다. unwrap 과 isWrapperFor 는 감싸개 자신의 인터페이스만
 * 인정한다.
 */
class SanitizingJdbcProxyTest {

  /** 드라이버 예외 메시지, 원인, 덧붙은 예외, 다음 예외, 드라이버 객체의 toString 에 넣는 감시 문구. */
  static final String SENTINEL = "SENTINEL-drv-7f3a";

  static final int VENDOR_CODE = 4711;

  /** 감싸개가 다 지나야 하는 인터페이스 (AC9). */
  private static final List<Class<?>> COVERED =
      List.of(
          Connection.class,
          Statement.class,
          PreparedStatement.class,
          CallableStatement.class,
          ResultSet.class,
          DatabaseMetaData.class,
          ResultSetMetaData.class);

  /** 드라이버만 아는 인터페이스: 감싸개로 얻을 수 없어야 한다. */
  interface VendorConnection extends Connection {
    void vendorOnly();
  }

  /** 드라이버 쪽: 모든 가짜 JDBC 객체가 함께 쓰는 호출 기록과 실패. */
  static final class FakeJdbc {
    final List<String> calls = new CopyOnWriteArrayList<>();
    final Map<String, Object[]> arguments = Collections.synchronizedMap(new LinkedHashMap<>());
    volatile Supplier<Throwable> failure;
    final Connection connection = (Connection) fake(VendorConnection.class);

    Object fake(Class<?> type) {
      return Proxy.newProxyInstance(
          SanitizingJdbcProxyTest.class.getClassLoader(),
          new Class<?>[] {type},
          (self, method, args) -> call(self, method, args));
    }

    private Object call(Object self, Method method, Object[] args) throws Throwable {
      if (method.getDeclaringClass() == Object.class) {
        return switch (method.getName()) {
          case "toString" -> "driver object " + SENTINEL;
          case "hashCode" -> System.identityHashCode(self);
          default -> self == args[0];
        };
      }
      calls.add(key(method));
      arguments.put(key(method), args);
      Supplier<Throwable> asked = failure;
      if (asked != null) {
        Throwable thrown = asked.get();
        if (thrown instanceof SQLException sql && !declares(method, sql)) {
          // 진짜 드라이버처럼 선언된 하위 클래스(Connection.setClientInfo 의 SQLClientInfoException)로 던지고, 아무 검사 예외도
          // 선언하지
          // 않은 메서드(DatabaseMetaData.getDriverMajorVersion 등)는 RuntimeException 으로 던진다.
          if (declares(method, new SQLClientInfoException())) {
            SQLClientInfoException info =
                new SQLClientInfoException(
                    "client info " + SENTINEL,
                    sql.getSQLState(),
                    sql.getErrorCode(),
                    Map.of(SENTINEL, ClientInfoStatus.REASON_UNKNOWN),
                    sql.getCause());
            info.setNextException(sql.getNextException());
            thrown = info;
          } else {
            thrown = new IllegalStateException("runtime " + SENTINEL, sql);
          }
        }
        throw thrown;
      }
      Class<?> returned = method.getReturnType();
      if (returned == SQLWarning.class) {
        SQLWarning warning = new SQLWarning("warning " + SENTINEL, "01000", 7, new IOException());
        warning.setNextWarning(new SQLWarning("next " + SENTINEL, "01004", 8));
        return warning;
      }
      if (returned == Connection.class) {
        return connection;
      }
      if (SanitizingJdbcProxy.WRAPPED_TYPES.contains(returned)) {
        return fake(returned);
      }
      if (method.getName().equals("getObject") && returned == Object.class) {
        return fake(Blob.class);
      }
      return FakeDriver.defaultValue(returned);
    }
  }

  static boolean declares(Method method, Throwable thrown) {
    for (Class<?> declared : method.getExceptionTypes()) {
      if (declared.isInstance(thrown)) {
        return true;
      }
    }
    return false;
  }

  static String key(Method method) {
    return method.getName() + Arrays.toString(method.getParameterTypes());
  }

  /** 드라이버 예외: 감시 문구가 메시지, 원인, 덧붙은 예외, 다음 예외에 있다. SQLState 08S01, 오류 코드 {@link #VENDOR_CODE}. */
  static SQLException driverFailure() {
    SQLException failure =
        new SQLException(
            "server said " + SENTINEL, "08S01", VENDOR_CODE, new IOException(SENTINEL));
    failure.addSuppressed(new IllegalStateException("suppressed " + SENTINEL));
    failure.setNextException(new SQLException("next " + SENTINEL, "08001", 17));
    return failure;
  }

  /** 예외의 모든 글: toString, 메시지, 원인, 덧붙은 예외, 다음 예외 (순환 방지). */
  static String describe(Throwable thrown) {
    StringBuilder text = new StringBuilder();
    describe(thrown, text, Collections.newSetFromMap(new IdentityHashMap<>()));
    return text.toString();
  }

  private static void describe(Throwable thrown, StringBuilder text, Set<Throwable> seen) {
    if (thrown == null || !seen.add(thrown)) {
      return;
    }
    text.append(thrown).append(" | ").append(thrown.getMessage()).append('\n');
    describe(thrown.getCause(), text, seen);
    for (Throwable suppressed : thrown.getSuppressed()) {
      describe(suppressed, text, seen);
    }
    if (thrown instanceof SQLException sql) {
      describe(sql.getNextException(), text, seen);
    }
  }

  private final FakeJdbc jdbc = new FakeJdbc();
  private DriverConnectDataSource source;
  private Connection connection;

  @BeforeEach
  void wrap() {
    source =
        DriverConnectDataSource.create(
            new FakeProviderSpi(new FakeDriver()),
            JdbcDatabaseProviderTest.settings(Map.of()),
            JdbcDatabaseProviderTest.password(),
            Purpose.POOL);
    connection =
        SanitizingJdbcProxy.wrap(jdbc.connection, DatabaseType.POSTGRESQL, source::sanitizedCall);
  }

  @AfterEach
  void close() {
    source.close();
  }

  /** 일곱 인터페이스마다 감싸개 하나 (실패 없이 얻는다). */
  private Map<Class<?>, Object> wrappers() throws SQLException {
    jdbc.failure = null;
    Map<Class<?>, Object> wrappers = new LinkedHashMap<>();
    wrappers.put(Connection.class, connection);
    Statement statement = connection.createStatement();
    wrappers.put(Statement.class, statement);
    wrappers.put(PreparedStatement.class, connection.prepareStatement("SELECT 1"));
    wrappers.put(CallableStatement.class, connection.prepareCall("{call p()}"));
    ResultSet rows = statement.executeQuery("SELECT 1");
    wrappers.put(ResultSet.class, rows);
    wrappers.put(DatabaseMetaData.class, connection.getMetaData());
    wrappers.put(ResultSetMetaData.class, rows.getMetaData());
    for (Map.Entry<Class<?>, Object> wrapper : wrappers.entrySet()) {
      assertThat(SanitizingJdbcProxy.isWrapper(wrapper.getValue()))
          .as(wrapper.getKey().getSimpleName())
          .isTrue();
      assertThat(wrapper.getKey().isInstance(wrapper.getValue())).isTrue();
    }
    jdbc.calls.clear();
    return wrappers;
  }

  /** 인터페이스의 메서드 (static 제외, Wrapper 의 두 메서드 제외: 감싸개가 직접 답한다). */
  private static List<Method> methods(Class<?> type) {
    List<Method> methods = new ArrayList<>();
    for (Method method : type.getMethods()) {
      if (!Modifier.isStatic(method.getModifiers())
          && method.getDeclaringClass() != Wrapper.class) {
        methods.add(method);
      }
    }
    return methods;
  }

  private static Object[] arguments(Method method) {
    Class<?>[] types = method.getParameterTypes();
    Object[] values = new Object[types.length];
    for (int i = 0; i < types.length; i++) {
      values[i] = argument(types[i]);
    }
    return values;
  }

  private static Object argument(Class<?> type) {
    if (type == boolean.class) {
      return false;
    }
    if (type == int.class) {
      return 0;
    }
    if (type == long.class) {
      return 0L;
    }
    if (type == short.class) {
      return (short) 0;
    }
    if (type == byte.class) {
      return (byte) 0;
    }
    if (type == float.class) {
      return 0f;
    }
    if (type == double.class) {
      return 0d;
    }
    if (type == char.class) {
      return 'x';
    }
    if (type == String.class) {
      return "x";
    }
    if (type == Class.class) {
      return String.class;
    }
    if (type == Executor.class) {
      return (Executor) Runnable::run;
    }
    if (type.isArray()) {
      return java.lang.reflect.Array.newInstance(type.getComponentType(), 0);
    }
    return null;
  }

  private static Throwable invokeExpectingFailure(Object wrapper, Method method) throws Exception {
    try {
      method.invoke(wrapper, arguments(method));
    } catch (InvocationTargetException thrown) {
      return thrown.getCause();
    }
    throw new AssertionError(key(method) + " 가 실패하지 않았다");
  }

  /**
   * AC9: 일곱 인터페이스의 모든 추상 메서드(와 기본 메서드)는 드라이버 객체에 꼭 한 번 닿고, 드라이버의 SQLException 은 감시 문구 없는 {@link
   * DriverCallFailedException} 이 된다 (분류 UNREACHABLE, SQLState 08S01, 오류 코드 4711, 다음 예외의 사본
   * 08001/17). 로그에도 감시 문구가 없다.
   */
  @Test
  void everyMethodOfTheSevenInterfacesGoesThroughTheWrapperAndIsSanitized() throws Exception {
    Map<Class<?>, Object> wrappers = wrappers();
    jdbc.failure = SanitizingJdbcProxyTest::driverFailure;
    Map<Class<?>, Set<String>> tested = new LinkedHashMap<>();
    Set<String> clientInfo = new LinkedHashSet<>();
    Set<String> undeclared = new LinkedHashSet<>();
    String logs;
    try (LogCapture capture = new LogCapture()) {
      for (Class<?> type : COVERED) {
        Object wrapper = wrappers.get(type);
        Set<String> keys = new LinkedHashSet<>();
        for (Method method : methods(type)) {
          jdbc.calls.clear();
          Throwable thrown = invokeExpectingFailure(wrapper, method);

          assertThat(jdbc.calls)
              .as("%s.%s 이 드라이버에 닿았다", type, key(method))
              .containsExactly(key(method));
          if (!declares(method, new SQLException())
              && !declares(method, new SQLClientInfoException())) {
            // 검사 예외를 선언하지 않은 메서드: 고정 메시지의 IllegalStateException (원인 없음).
            assertThat(thrown).as(key(method)).isInstanceOf(IllegalStateException.class);
            assertThat(thrown.getMessage()).isEqualTo(DriverCallFailedException.MESSAGE);
            assertThat(thrown.getCause()).isNull();
            assertThat(describe(thrown)).as(key(method)).doesNotContain(SENTINEL);
            undeclared.add(key(method));
            keys.add(key(method));
            continue;
          }
          SQLException clean;
          if (declares(method, new SQLException())) {
            assertThat(thrown).as(key(method)).isInstanceOf(DriverCallFailedException.class);
            assertThat(((DriverCallFailedException) thrown).kind())
                .isEqualTo(ConnectionFailureKind.UNREACHABLE);
            clean = (SQLException) thrown;
          } else {
            // Connection.setClientInfo: 선언된 SQLClientInfoException (분류는 옮길 수 없다).
            assertThat(thrown).as(key(method)).isInstanceOf(SQLClientInfoException.class);
            clean = (SQLException) thrown;
            assertThat(((SQLClientInfoException) clean).getFailedProperties()).isEmpty();
            clientInfo.add(key(method));
          }
          assertThat(clean.getMessage()).isEqualTo(DriverCallFailedException.MESSAGE);
          assertThat(clean.getCause()).isNull();
          assertThat(clean.getSuppressed()).isEmpty();
          assertThat(clean.getSQLState()).isEqualTo("08S01");
          assertThat(clean.getErrorCode()).isEqualTo(VENDOR_CODE);
          SQLException next = clean.getNextException();
          assertThat((Throwable) next).isInstanceOf(DriverCallFailedException.class);
          assertThat(next.getSQLState()).isEqualTo("08001");
          assertThat(next.getErrorCode()).isEqualTo(17);
          assertThat((Throwable) next.getNextException()).isNull();
          assertThat(describe(clean)).as(key(method)).doesNotContain(SENTINEL);
          keys.add(key(method));
        }
        tested.put(type, keys);
      }
      logs = capture.text();
    }

    for (Class<?> type : COVERED) {
      Set<String> abstractMethods = new LinkedHashSet<>();
      for (Method method : type.getMethods()) {
        if (Modifier.isAbstract(method.getModifiers())
            && method.getDeclaringClass() != Wrapper.class) {
          abstractMethods.add(key(method));
        }
      }
      assertThat(tested.get(type)).as(type.getSimpleName()).containsAll(abstractMethods);
    }
    assertThat(clientInfo)
        .containsExactlyInAnyOrder(
            "setClientInfo[class java.lang.String, class java.lang.String]",
            "setClientInfo[class java.util.Properties]");
    assertThat(undeclared)
        .containsExactlyInAnyOrder("getDriverMajorVersion[]", "getDriverMinorVersion[]");
    assertThat(tested.get(Connection.class)).hasSizeGreaterThan(50);
    assertThat(tested.get(ResultSet.class)).hasSizeGreaterThan(180);
    assertThat(tested.get(DatabaseMetaData.class)).hasSizeGreaterThan(170);
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains(
            "업무 DB 드라이버 호출 실패: type=POSTGRESQL, call=Connection.setReadOnly, kind=UNREACHABLE,"
                + " sqlState=08S01, vendorCode=4711, exception=java.sql.SQLException")
        .contains("call=ResultSet.getString")
        .contains("call=ResultSetMetaData.getColumnCount");
  }

  /**
   * AC9: unwrap 과 isWrapperFor 는 드라이버에 닿지 않는다. 감싸개가 구현한 인터페이스만 인정하고, 드라이버 클래스와 드라이버 인터페이스는 거부한다
   * (메시지에 클래스 이름도 없다).
   */
  @Test
  void unwrapAndIsWrapperForAnswerOnlyForTheWrappersOwnInterfaces() throws Exception {
    Map<Class<?>, Object> wrappers = wrappers();
    jdbc.failure = SanitizingJdbcProxyTest::driverFailure;
    List<Class<?>> candidates = new ArrayList<>(SanitizingJdbcProxy.WRAPPED_TYPES);
    candidates.addAll(List.of(Wrapper.class, AutoCloseable.class, Object.class, Proxy.class));

    for (Map.Entry<Class<?>, Object> entry : wrappers.entrySet()) {
      Wrapper wrapper = (Wrapper) entry.getValue();
      Object driverObject = targetOf(wrapper);
      Class<?> driverClass = driverObject.getClass();
      assertThat(wrapper.isWrapperFor(driverClass)).as("드라이버 클래스").isFalse();
      assertThatThrownBy(() -> wrapper.unwrap(driverClass))
          .isInstanceOf(SQLException.class)
          .hasMessage(SanitizingJdbcProxy.UNWRAP_REFUSED)
          .hasNoCause();
      for (Class<?> candidate : candidates) {
        boolean own = candidate.isInterface() && candidate.isInstance(wrapper);
        assertThat(wrapper.isWrapperFor(candidate))
            .as("%s isWrapperFor %s", entry.getKey().getSimpleName(), candidate.getSimpleName())
            .isEqualTo(own);
        if (own) {
          assertThat(wrapper.unwrap(candidate)).isSameAs(wrapper);
        } else {
          assertThatThrownBy(() -> wrapper.unwrap(candidate))
              .isInstanceOf(SQLException.class)
              .hasMessage(SanitizingJdbcProxy.UNWRAP_REFUSED);
        }
      }
      assertThat(wrapper.isWrapperFor(null)).isFalse();
    }
    assertThat(connection.isWrapperFor(VendorConnection.class)).isFalse();
    assertThatThrownBy(() -> connection.unwrap(VendorConnection.class))
        .isInstanceOf(SQLException.class)
        .hasMessage(SanitizingJdbcProxy.UNWRAP_REFUSED);
    assertThat(connection).isNotInstanceOf(VendorConnection.class);
    assertThat(jdbc.calls).as("unwrap, isWrapperFor 는 드라이버에 넘기지 않는다").isEmpty();
  }

  private static Object targetOf(Object wrapper) throws Exception {
    Object handler = Proxy.getInvocationHandler(wrapper);
    java.lang.reflect.Field target = SanitizingJdbcProxy.class.getDeclaredField("target");
    target.setAccessible(true);
    return target.get(handler);
  }

  /** 돌려준 JDBC 객체는 선언된 인터페이스로 감싸이고, 처음 연결을 돌려주는 메서드는 그 연결의 감싸개를 준다. */
  @Test
  void returnedJdbcObjectsAreWrappedAndTheRootConnectionKeepsItsWrapper() throws Exception {
    Map<Class<?>, Object> wrappers = wrappers();
    for (Map.Entry<Class<?>, Object> entry : wrappers.entrySet()) {
      for (Method method : methods(entry.getKey())) {
        Class<?> returned = method.getReturnType();
        if (!SanitizingJdbcProxy.WRAPPED_TYPES.contains(returned)) {
          continue;
        }
        Object result = method.invoke(entry.getValue(), arguments(method));
        assertThat(SanitizingJdbcProxy.isWrapper(result)).as(key(method)).isTrue();
        assertThat(returned.isInstance(result)).as(key(method)).isTrue();
        if (returned == Connection.class) {
          assertThat(result).as(key(method)).isSameAs(connection);
        }
      }
    }
    Statement statement = (Statement) wrappers.get(Statement.class);
    assertThat(statement.getConnection()).isSameAs(connection);
    assertThat(((DatabaseMetaData) wrappers.get(DatabaseMetaData.class)).getConnection())
        .isSameAs(connection);
    // Object 로 돌려준 LOB 도 감싼다.
    Object blob = ((ResultSet) wrappers.get(ResultSet.class)).getObject(1);
    assertThat(blob).isInstanceOf(Blob.class);
    assertThat(SanitizingJdbcProxy.isWrapper(blob)).isTrue();
  }

  /** 인자로 받은 감싸개는 드라이버 객체로 되돌려 넘긴다 (드라이버는 자기 Savepoint 를 기대한다). */
  @Test
  void wrappedArgumentsReachTheDriverAsTheDriversOwnObjects() throws Exception {
    Savepoint savepoint = connection.setSavepoint();
    assertThat(SanitizingJdbcProxy.isWrapper(savepoint)).isTrue();
    Object driverSavepoint = targetOf(savepoint);

    connection.rollback(savepoint);
    connection.releaseSavepoint(savepoint);
    Blob blob = connection.createBlob();
    PreparedStatement statement = connection.prepareStatement("SELECT ?");
    statement.setBlob(1, blob);

    Object[] rollback = jdbc.arguments.get("rollback[interface java.sql.Savepoint]");
    assertThat(rollback[0]).isSameAs(driverSavepoint);
    assertThat(jdbc.arguments.get("releaseSavepoint[interface java.sql.Savepoint]")[0])
        .isSameAs(driverSavepoint);
    Object[] setBlob = jdbc.arguments.get("setBlob[int, interface java.sql.Blob]");
    assertThat(SanitizingJdbcProxy.isWrapper(setBlob[1])).isFalse();
    assertThat(setBlob[1]).isSameAs(targetOf(blob));
  }

  /** 돌려준 경고는 고정 메시지의 사본 사슬이다 (SQLState, 오류 코드만 남는다). */
  @Test
  void returnedWarningsAreSanitizedCopies() throws Exception {
    SQLWarning warning = connection.getWarnings();
    assertThat(warning.getMessage()).isEqualTo(SanitizingJdbcProxy.WARNING_MESSAGE);
    assertThat(warning.getSQLState()).isEqualTo("01000");
    assertThat(warning.getErrorCode()).isEqualTo(7);
    assertThat(warning.getCause()).isNull();
    SQLWarning next = warning.getNextWarning();
    assertThat(next.getSQLState()).isEqualTo("01004");
    assertThat(next.getErrorCode()).isEqualTo(8);
    assertThat(describe(warning)).doesNotContain(SENTINEL);
    Statement statement = connection.createStatement();
    assertThat(describe(statement.getWarnings())).doesNotContain(SENTINEL);
  }

  /** 드라이버의 RuntimeException 도 고정 메시지가 된다 (CONNECTION_FAILED, SQLState 없음). Error 는 가리지 않는다. */
  @Test
  void runtimeExceptionsAreSanitizedAndErrorsPassThrough() throws Exception {
    String logs;
    try (LogCapture capture = new LogCapture()) {
      jdbc.failure = () -> new IllegalStateException("runtime " + SENTINEL);
      assertThatThrownBy(() -> connection.setReadOnly(true))
          .isInstanceOfSatisfying(
              DriverCallFailedException.class,
              clean -> {
                assertThat(clean.kind()).isEqualTo(ConnectionFailureKind.CONNECTION_FAILED);
                assertThat(clean.getSQLState()).isNull();
                assertThat(clean.getErrorCode()).isZero();
                assertThat(describe(clean)).doesNotContain(SENTINEL);
              });
      logs = capture.text();
    }
    assertThat(logs)
        .doesNotContain(SENTINEL)
        .contains("call=Connection.setReadOnly, kind=CONNECTION_FAILED")
        .contains("exception=java.lang.IllegalStateException");

    AssertionError error = new AssertionError("vm");
    jdbc.failure = () -> error;
    assertThatThrownBy(() -> connection.isReadOnly()).isSameAs(error);
  }

  /** toString 은 드라이버 객체의 글을 보이지 않는다. equals 와 hashCode 는 감싸개의 동일성이다. */
  @Test
  void objectMethodsNeverReachTheDriver() throws Exception {
    Statement statement = connection.createStatement();
    jdbc.calls.clear();
    jdbc.failure = SanitizingJdbcProxyTest::driverFailure;

    assertThat(connection.toString())
        .startsWith("SanitizedConnection[POSTGRESQL]@")
        .doesNotContain(SENTINEL);
    assertThat(statement.toString()).startsWith("SanitizedStatement[POSTGRESQL]@");
    assertThat(connection.equals(connection)).isTrue();
    assertThat(connection.equals(jdbc.connection)).isFalse();
    assertThat(connection.hashCode()).isEqualTo(System.identityHashCode(connection));
    assertThat(jdbc.calls).isEmpty();
  }
}
