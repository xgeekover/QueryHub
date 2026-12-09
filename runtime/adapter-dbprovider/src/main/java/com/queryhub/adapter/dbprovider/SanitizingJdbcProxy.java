package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.DatabaseType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Struct;
import java.sql.Wrapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 풀 연결의 정리 감싸개 (P1-12a, BACKLOG P107-R3). {@link DriverConnectDataSource} 가 풀용으로 돌려주는 Connection 은
 * 드라이버의 Connection 이 아니라 이 감싸개다. HikariCP 7.0.2 는 그 위에 자신의 프록시를 얹으므로 Hikari 가 연결에 부르는 모든 호출(연결 준비,
 * 빌릴 때의 확인, 돌려받을 때의 상태 되돌리기, 닫기, 종료 때의 abort)과 업무 코드의 호출이 이 감싸개를 지난다.
 *
 * <ul>
 *   <li>하나의 {@link java.lang.reflect.Proxy} 처리기가 {@link #WRAPPED_TYPES} 의 모든 메서드를 받는다 (기본 메서드 포함).
 *       그래서 메서드를 하나씩 옮겨 적은 감싸개와 달리 빠지는 메서드가 없다 (단위 시험이 리플렉션으로 확인한다).
 *   <li>드라이버가 던진 {@link SQLException} 은 {@link Failures} 가 정리한 예외(보통 {@link
 *       DriverCallFailedException}: 고정 메시지, 원인 없음, 분류와 SQLState 와 오류 코드만)로 바뀐다. 다른
 *       예외(RuntimeException 등)도 같은 정리된 예외가 된다 (SQLException 을 선언하지 않은 메서드면 고정 메시지의
 *       IllegalStateException). Error 는 그대로 둔다 (VM 의 실패를 가리지 않는다).
 *   <li>돌려준 값이 {@link #WRAPPED_TYPES} 의 인터페이스이면 같은 방식으로 감싼다 (Statement, ResultSet, 메타데이터,
 *       Savepoint, LOB 등. Object 로 돌려주는 값, 예: getObject 의 Blob 도). 감싸개는 선언된 반환형과 그 하위 인터페이스 가운데 값이
 *       구현한 것만 구현한다. Statement.getConnection() 처럼 처음 연결을 돌려주면 그 연결의 감싸개를 준다. 돌려준 {@link SQLWarning}
 *       은 고정 메시지의 사본 사슬이 된다.
 *   <li>인자로 받은 감싸개(예: rollback(Savepoint), setBlob)는 드라이버에 넘기기 전에 드라이버 객체로 되돌린다.
 *   <li>{@link Wrapper#unwrap}, {@link Wrapper#isWrapperFor} 는 드라이버에 넘기지 않는다: 감싸개 자신이 구현한 인터페이스만
 *       내주고 나머지(드라이버 클래스, 드라이버 인터페이스)는 실패한다 (닫힌 쪽으로).
 *   <li>toString 은 감싼 인터페이스, DB 종류, 식별 번호만 보인다 (Hikari 가 로그에 연결의 toString 을 남긴다). equals 와 hashCode
 *       는 감싸개의 동일성이다.
 * </ul>
 *
 * <p>감싸지 않는 것: 스트림(InputStream, Reader 등)과 문자열 같은 값. 스트림을 읽다 난 IOException 은 정리되지 않는다 (Phase 1 의 조회
 * 경로는 LOB 을 스트림으로 읽지 않는다). 드라이버 고유 인터페이스나 클래스는 감싸개로 얻을 수 없다.
 *
 * <p>남는 빈 곳 (리뷰 A-R1, BACKLOG P112A-7, P1-12b 에서 조회 경로가 닿지 않게 했다): 실행 시 형식이 {@link #WRAPPED_TYPES}
 * 의 어느 것도 구현하지 않는 값은 그대로 나간다. 예: ojdbc17 의 getObject 가 BFILE 열에서 돌려주는 oracle.sql.BFILE 은
 * DatumWithConnection 을 상속하고 public getJavaSqlConnection()·getPhysicalConnection() 으로 감싸지 않은 드라이버
 * 연결에 닿는다 (javap). Array.getArray() 와 Struct.getAttributes() 가 돌려주는 Java 배열 안의 Blob·Clob·Struct 원소도
 * 감싸지 않은 드라이버 객체다. 그런 값의 메서드를 부르면 드라이버의 예외 글이나 드라이버 연결이 이 감싸개 밖으로 나간다. 운영 코드에서 조회 결과를 읽는 곳은 조회 경로의
 * {@link JdbcValueReader} 하나이고, 형식 있는 getter, JDK 형식만 쓰는 getObject(i, Class), 길이를 정한
 * Clob.getSubString·Blob.getBytes 만 쓴다: getObject(int), getObject(String) 과 Array, Struct, Ref,
 * SQLXML 은 부르지 않는다 (그 형식의 열은 값을 읽지 않는 자리 표시다).
 */
final class SanitizingJdbcProxy implements InvocationHandler {

  /** 감싸는 java.sql 인터페이스. 메서드가 SQLException 을 던지는 JDBC 객체들이다. */
  static final List<Class<?>> WRAPPED_TYPES =
      List.of(
          Connection.class,
          Statement.class,
          PreparedStatement.class,
          CallableStatement.class,
          ResultSet.class,
          DatabaseMetaData.class,
          ResultSetMetaData.class,
          ParameterMetaData.class,
          Savepoint.class,
          Array.class,
          Blob.class,
          Clob.class,
          NClob.class,
          SQLXML.class,
          Struct.class,
          Ref.class);

  /** 돌려준 SQLWarning 사본의 메시지. */
  static final String WARNING_MESSAGE = "업무 DB 드라이버 경고 (내용은 옮기지 않는다).";

  /** unwrap 이 감싸개 밖의 타입을 받았을 때의 메시지. */
  static final String UNWRAP_REFUSED = "감싼 드라이버 객체는 내주지 않는다.";

  /** 드라이버 호출의 실패를 정리한다. */
  @FunctionalInterface
  interface Failures {
    /**
     * 실패를 정리된 예외로 바꾸고 로그를 남긴다. 원래 예외의 메시지, 원인, 덧붙은 예외는 어디에도 옮기지 않는다.
     *
     * @param call 부른 메서드 (예: Connection.setReadOnly). 드라이버의 글이 아니다
     */
    SQLException sanitize(String call, Throwable failure);
  }

  /** 한 연결의 감싸개들이 함께 쓰는 것. */
  private static final class Session {
    private final DatabaseType type;
    private final Failures failures;
    private final Connection root;
    private volatile Connection rootProxy;

    private Session(DatabaseType type, Failures failures, Connection root) {
      this.type = type;
      this.failures = failures;
      this.root = root;
    }
  }

  private final Object target;
  private final String label;
  private final Session session;

  private SanitizingJdbcProxy(Object target, String label, Session session) {
    this.target = target;
    this.label = label;
    this.session = session;
  }

  /** 드라이버의 연결을 감싼다. */
  static Connection wrap(Connection connection, DatabaseType type, Failures failures) {
    Objects.requireNonNull(connection, "connection");
    Session session =
        new Session(
            Objects.requireNonNull(type, "type"),
            Objects.requireNonNull(failures, "failures"),
            connection);
    Connection proxy =
        (Connection) newProxy(connection, interfacesFor(Connection.class, connection), session);
    session.rootProxy = proxy;
    return proxy;
  }

  /** 이 클래스의 감싸개인가. */
  static boolean isWrapper(Object value) {
    return value != null
        && Proxy.isProxyClass(value.getClass())
        && Proxy.getInvocationHandler(value) instanceof SanitizingJdbcProxy;
  }

  private static Object newProxy(Object target, List<Class<?>> interfaces, Session session) {
    String label = "Sanitized" + interfaces.get(interfaces.size() - 1).getSimpleName();
    return Proxy.newProxyInstance(
        SanitizingJdbcProxy.class.getClassLoader(),
        interfaces.toArray(new Class<?>[0]),
        new SanitizingJdbcProxy(target, label, session));
  }

  /**
   * 감싸개가 구현할 인터페이스: {@link #WRAPPED_TYPES} 가운데 값이 구현하고, 선언된 반환형이거나 그 하위인 것 (반환형이 Object 이면 값이 구현한 것
   * 모두). 없으면 빈 목록 (감싸지 않는다).
   */
  private static List<Class<?>> interfacesFor(Class<?> declared, Object value) {
    List<Class<?>> interfaces = new ArrayList<>();
    for (Class<?> type : WRAPPED_TYPES) {
      if (type.isInstance(value) && (declared == Object.class || declared.isAssignableFrom(type))) {
        interfaces.add(type);
      }
    }
    return interfaces;
  }

  @Override
  public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
    Class<?> owner = method.getDeclaringClass();
    if (owner == Object.class) {
      return objectMethod(proxy, method, args);
    }
    if (owner == Wrapper.class) {
      return wrapperMethod(proxy, method, (Class<?>) args[0]);
    }
    Object result;
    try {
      result = method.invoke(target, targets(args));
    } catch (InvocationTargetException thrown) {
      throw sanitized(method, thrown.getCause());
    } catch (IllegalAccessException | IllegalArgumentException wrongCall) {
      // 메서드는 감싼 객체가 구현한 java.sql 인터페이스의 것이라 일어나지 않는다. 일어나도 정리한다.
      throw sanitized(method, wrongCall);
    }
    return wrapped(method.getReturnType(), result);
  }

  private Object objectMethod(Object proxy, Method method, Object[] args) {
    switch (method.getName()) {
      case "equals":
        return proxy == args[0];
      case "hashCode":
        return System.identityHashCode(proxy);
      default:
        return label
            + "["
            + session.type
            + "]@"
            + Integer.toHexString(System.identityHashCode(proxy));
    }
  }

  private static Object wrapperMethod(Object proxy, Method method, Class<?> iface)
      throws SQLException {
    boolean own = iface != null && iface.isInterface() && iface.isInstance(proxy);
    if (method.getName().equals("isWrapperFor")) {
      return own;
    }
    if (own) {
      return proxy;
    }
    throw new SQLException(UNWRAP_REFUSED);
  }

  private Throwable sanitized(Method method, Throwable failure) {
    if (failure instanceof Error) {
      return failure;
    }
    SQLException clean = session.failures.sanitize(owner(method) + "." + method.getName(), failure);
    Class<?>[] declaredTypes = method.getExceptionTypes();
    for (Class<?> declared : declaredTypes) {
      if (declared.isInstance(clean)) {
        return clean;
      }
    }
    for (Class<?> declared : declaredTypes) {
      if (declared == SQLClientInfoException.class) {
        // Connection.setClientInfo 만 SQLException 대신 이 하위 클래스를 선언한다. 분류는 옮길 수 없고(이 클래스는 정리된 예외의 상위가
        // 아니다) 고정 메시지, SQLState, 오류 코드, 다음 예외의 사본만 옮긴다. 실패한 속성 목록은 비운다.
        SQLClientInfoException info =
            new SQLClientInfoException(
                DriverCallFailedException.MESSAGE,
                clean.getSQLState(),
                clean.getErrorCode(),
                Map.of());
        if (clean.getNextException() != null) {
          info.setNextException(clean.getNextException());
        }
        return info;
      }
    }
    return new IllegalStateException(DriverCallFailedException.MESSAGE);
  }

  private static String owner(Method method) {
    return method.getDeclaringClass().getSimpleName();
  }

  private Object wrapped(Class<?> declared, Object result) {
    if (result == null) {
      return null;
    }
    if (result == session.root) {
      return session.rootProxy;
    }
    if (result instanceof SQLWarning warning) {
      return sanitizedWarnings(warning);
    }
    if (declared != Object.class && !declared.isInterface()) {
      // 문자열, 수, 배열, 스트림 등: 감싸지 않는다.
      return result;
    }
    List<Class<?>> interfaces = interfacesFor(declared, result);
    return interfaces.isEmpty() ? result : newProxy(result, interfaces, session);
  }

  /** 경고 사슬의 사본: 고정 메시지, SQLState(형식이 맞을 때), 오류 코드. 원인과 덧붙은 예외는 없다. */
  static SQLWarning sanitizedWarnings(SQLWarning warning) {
    SQLWarning first = copy(warning);
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    seen.add(warning);
    SQLWarning next = warning.getNextWarning();
    for (int count = 1;
        next != null && count < DriverCallFailedException.MAX_CHAIN && seen.add(next);
        count++) {
      first.setNextWarning(copy(next));
      next = next.getNextWarning();
    }
    return first;
  }

  private static SQLWarning copy(SQLWarning warning) {
    return new SQLWarning(
        WARNING_MESSAGE,
        ConnectionFailedException.safeSqlState(warning.getSQLState()),
        warning.getErrorCode());
  }

  /** 인자 가운데 이 클래스의 감싸개는 감싼 드라이버 객체로 바꾼다. */
  private static Object[] targets(Object[] args) {
    if (args == null) {
      return null;
    }
    Object[] actual = args;
    for (int i = 0; i < args.length; i++) {
      if (isWrapper(args[i])) {
        if (actual == args) {
          actual = args.clone();
        }
        actual[i] = ((SanitizingJdbcProxy) Proxy.getInvocationHandler(args[i])).target;
      }
    }
    return actual;
  }
}
