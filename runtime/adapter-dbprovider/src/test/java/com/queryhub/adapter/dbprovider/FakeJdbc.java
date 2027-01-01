package com.queryhub.adapter.dbprovider;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * 조회 경로 단위 시험용 가짜 JDBC (P1-12b). HikariCP 와 정리 감싸개 없이 실행기가 부르는 순서를 그대로 기록한다.
 *
 * <ul>
 *   <li>{@link #calls}: Connection, Statement, PreparedStatement 에 불린 메서드를 {@code
 *       "Connection.setAutoCommit(false)"} 처럼 인자와 함께 부른 순서대로 (Object 의 메서드는 빼고).
 *   <li>{@link #failure}: {@code "PreparedStatement.execute"} 처럼 인자 없는 이름으로 묻고, 예외를 돌려주면 그 호출이 던진다.
 *   <li>결과 집합은 {@link FakeResultSet}: 열 정의와 Java 값의 행. {@code getObject(int)} 와 {@code
 *       getObject(String)} 은 {@link AssertionError} 를 던진다 (BACKLOG P112A-7).
 * </ul>
 */
final class FakeJdbc {

  /** 결과 집합의 열 정의. */
  record Col(String label, int jdbcType, String typeName, int precision, int scale) {
    static Col of(String label, int jdbcType, String typeName) {
      return new Col(label, jdbcType, typeName, 0, 0);
    }
  }

  /** CLOB, NCLOB 칸의 값. */
  record ClobValue(String text, boolean national) {}

  /** BLOB 칸의 값. */
  record BlobValue(byte[] bytes) {}

  final List<String> calls = new CopyOnWriteArrayList<>();
  final AtomicInteger borrows = new AtomicInteger();
  volatile Function<String, Throwable> failure = call -> null;
  volatile boolean returnsResultSet = true;

  /** P2-07a: 드라이버의 nativeSQL. 기본은 받은 글 그대로다. */
  volatile UnaryOperator<String> nativeSql = UnaryOperator.identity();

  /** {@code Connection.isClosed()} 의 답. */
  volatile boolean closed;

  volatile FakeResultSet results =
      new FakeResultSet(List.of(Col.of("N", Types.BIGINT, "BIGINT")), List.of());

  /** P1-12b F13: 가짜 풀이 연결을 내보낼 수 있는가 (false 면 풀이 닫힌 것처럼 내보내지 못한다). */
  volatile boolean evictable = true;

  /** P1-12b F14: 첫 결과 집합 다음에 결과 집합이 또 있는가 (PreparedStatement.getMoreResults 의 답). */
  volatile boolean moreResultSets;

  /** P1-12b F14: 다음 결과의 갱신 수 (PreparedStatement.getUpdateCount 의 답). -1 은 결과가 더 없다는 뜻이다. */
  volatile int nextUpdateCount = -1;

  /** 실행기의 Borrower 가 줄 새 연결. */
  Connection connection() {
    borrows.incrementAndGet();
    return proxy(Connection.class, "Connection");
  }

  /**
   * 실행기의 Borrower 가 줄 새 연결과 가짜 풀의 내보내기 ({@link #calls} 에 "Pool.evict()" 로 남는다). P1-12c A-R4: {@link
   * #failure} 가 {@code "Pool.evict"} 에 예외(Error 포함)를 돌려주면 내보내기가 그것을 던진다.
   */
  JdbcQueryExecutor.Borrowed lease() {
    Connection connection = connection();
    return new JdbcQueryExecutor.Borrowed() {
      @Override
      public Connection connection() {
        return connection;
      }

      @Override
      public boolean evict() {
        calls.add("Pool.evict()");
        Throwable failed = failure.apply("Pool.evict");
        if (failed != null) {
          throw FakeJdbc.<RuntimeException>sneaky(failed);
        }
        return evictable;
      }
    };
  }

  /** 선언하지 않은 checked 예외나 Error 를 그대로 던진다 (가짜 풀의 내보내기가 무엇이든 던질 수 있게). */
  @SuppressWarnings("unchecked")
  private static <T extends Throwable> T sneaky(Throwable failure) throws T {
    throw (T) failure;
  }

  /** 열이 BIGINT 하나인 결과: 1 부터 count 까지. */
  static FakeResultSet numbers(int count) {
    List<List<Object>> rows = new ArrayList<>();
    for (long i = 1; i <= count; i++) {
      rows.add(List.of(i));
    }
    return new FakeResultSet(List.of(Col.of("N", Types.BIGINT, "BIGINT")), rows);
  }

  private <T> T proxy(Class<T> type, String owner) {
    return type.cast(
        Proxy.newProxyInstance(
            FakeJdbc.class.getClassLoader(),
            new Class<?>[] {type},
            (self, method, args) -> call(self, owner, method, args)));
  }

  private Object call(Object self, String owner, Method method, Object[] args) throws Throwable {
    if (method.getDeclaringClass() == Object.class) {
      return objectMethod(self, owner, method, args);
    }
    calls.add(owner + "." + method.getName() + "(" + describe(args) + ")");
    Throwable failed = failure.apply(owner + "." + method.getName());
    if (failed != null) {
      throw failed;
    }
    return switch (method.getName()) {
      case "createStatement" -> proxy(Statement.class, "Statement");
      case "nativeSQL" -> nativeSql.apply((String) args[0]);
      case "isClosed" -> closed;
      case "prepareStatement" -> proxy(PreparedStatement.class, "PreparedStatement");
      case "execute" -> owner.equals("PreparedStatement") ? returnsResultSet : Boolean.FALSE;
      case "getResultSet" -> returnsResultSet ? results.proxy : null;
      case "getMoreResults" -> moreResultSets;
      case "getUpdateCount" -> nextUpdateCount;
      default -> FakeDriver.defaultValue(method.getReturnType());
    };
  }

  static Object objectMethod(Object self, String owner, Method method, Object[] args) {
    return switch (method.getName()) {
      case "equals" -> self == args[0];
      case "hashCode" -> System.identityHashCode(self);
      default -> "Fake" + owner;
    };
  }

  static String describe(Object[] args) {
    if (args == null) {
      return "";
    }
    return Arrays.stream(args)
        .map(arg -> arg instanceof Class<?> type ? type.getSimpleName() : String.valueOf(arg))
        .collect(Collectors.joining(","));
  }

  /**
   * 가짜 결과 집합. 행의 값은 Java 값이다 (null 은 SQL NULL). 형식 있는 getter 는 값을 그 형식으로 바꿔 주고, {@code getObject(i,
   * Class)} 는 값이 그 클래스일 때만 준다. 불린 메서드는 {@link #calls} 에 {@code "getLong(2)"} 처럼 남고, LOB 의 메서드는
   * {@code "Clob.getSubString(1,5)"} 처럼 남는다.
   */
  static final class FakeResultSet {
    final List<Col> columns;
    final List<List<Object>> rows;
    final List<String> calls = new CopyOnWriteArrayList<>();
    volatile Function<String, SQLException> failure = call -> null;
    final ResultSet proxy;
    private int cursor;
    private boolean lastNull;

    FakeResultSet(List<Col> columns, List<List<Object>> rows) {
      this.columns = List.copyOf(columns);
      this.rows = rows;
      this.proxy =
          (ResultSet)
              Proxy.newProxyInstance(
                  FakeJdbc.class.getClassLoader(),
                  new Class<?>[] {ResultSet.class},
                  (self, method, args) -> call(self, method, args));
    }

    /** 이 열 번호(1 부터)에 불린 getter. */
    List<String> gettersFor(int column) {
      List<String> getters = new ArrayList<>();
      for (String call : calls) {
        if (call.startsWith("get") && call.matches("get\\w+\\(" + column + "(,.*)?\\)")) {
          getters.add(call);
        }
      }
      return getters;
    }

    private Object call(Object self, Method method, Object[] args) throws Throwable {
      if (method.getDeclaringClass() == Object.class) {
        return objectMethod(self, "ResultSet", method, args);
      }
      String name = method.getName();
      calls.add(name + "(" + describe(args) + ")");
      if (name.equals("getObject")
          && (args.length == 1 || args[0] instanceof String || !(args[1] instanceof Class))) {
        throw new AssertionError("ResultSet.getObject(" + describe(args) + ") 는 부르지 않아야 한다");
      }
      if (name.startsWith("get") && args != null && args.length > 0 && args[0] instanceof String) {
        throw new AssertionError("열 이름으로 읽지 않는다: " + name);
      }
      SQLException failed = failure.apply(name);
      if (failed != null) {
        throw failed;
      }
      switch (name) {
        case "next":
          cursor++;
          return cursor <= rows.size();
        case "getMetaData":
          return metaData();
        case "wasNull":
          return lastNull;
        case "close":
          return null;
        default:
          break;
      }
      if (!name.startsWith("get") || args == null || !(args[0] instanceof Integer index)) {
        return FakeDriver.defaultValue(method.getReturnType());
      }
      Object value = rows.get(cursor - 1).get(index - 1);
      lastNull = value == null;
      return switch (name) {
        case "getBoolean" -> value != null && (Boolean) value;
        case "getLong" -> value == null ? 0L : ((Number) value).longValue();
        case "getDouble" -> value == null ? 0.0 : ((Number) value).doubleValue();
        case "getBigDecimal" -> (BigDecimal) value;
        case "getString" -> (String) value;
        case "getBytes" -> value == null ? null : ((byte[]) value).clone();
        case "getClob", "getNClob" -> value == null ? null : clob((ClobValue) value);
        case "getBlob" -> value == null ? null : blob((BlobValue) value);
        case "getObject" -> {
          Class<?> wanted = (Class<?>) args[1];
          if (value != null && !wanted.isInstance(value)) {
            throw new SQLException("형식이 다르다", "22018");
          }
          yield value;
        }
        default -> throw new AssertionError("가짜 결과 집합이 모르는 getter: " + name);
      };
    }

    private ResultSetMetaData metaData() {
      return (ResultSetMetaData)
          Proxy.newProxyInstance(
              FakeJdbc.class.getClassLoader(),
              new Class<?>[] {ResultSetMetaData.class},
              (self, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return objectMethod(self, "ResultSetMetaData", method, args);
                }
                SQLException failed = failure.apply("ResultSetMetaData." + method.getName());
                if (failed != null) {
                  throw failed;
                }
                if (method.getName().equals("getColumnCount")) {
                  return columns.size();
                }
                Col column = columns.get((Integer) args[0] - 1);
                return switch (method.getName()) {
                  case "getColumnLabel" -> column.label();
                  case "getColumnType" -> column.jdbcType();
                  case "getColumnTypeName" -> column.typeName();
                  case "getPrecision" -> column.precision();
                  case "getScale" -> column.scale();
                  default -> FakeDriver.defaultValue(method.getReturnType());
                };
              });
    }

    private Clob clob(ClobValue value) {
      Class<?> type = value.national() ? java.sql.NClob.class : Clob.class;
      return (Clob)
          Proxy.newProxyInstance(
              FakeJdbc.class.getClassLoader(),
              new Class<?>[] {type},
              (self, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return objectMethod(self, "Clob", method, args);
                }
                calls.add("Clob." + method.getName() + "(" + describe(args) + ")");
                SQLException failed = failure.apply("Clob." + method.getName());
                if (failed != null) {
                  throw failed;
                }
                return switch (method.getName()) {
                  case "length" -> (long) value.text().length();
                  case "getSubString" -> {
                    int from = (int) ((long) args[0]) - 1;
                    int length = (Integer) args[1];
                    yield value
                        .text()
                        .substring(from, Math.min(value.text().length(), from + length));
                  }
                  case "free" -> null;
                  default -> throw new AssertionError("CLOB 을 이 메서드로 읽지 않는다: " + method.getName());
                };
              });
    }

    private Blob blob(BlobValue value) {
      return (Blob)
          Proxy.newProxyInstance(
              FakeJdbc.class.getClassLoader(),
              new Class<?>[] {Blob.class},
              (self, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return objectMethod(self, "Blob", method, args);
                }
                calls.add("Blob." + method.getName() + "(" + describe(args) + ")");
                SQLException failed = failure.apply("Blob." + method.getName());
                if (failed != null) {
                  throw failed;
                }
                return switch (method.getName()) {
                  case "length" -> (long) value.bytes().length;
                  case "getBytes" -> {
                    int from = (int) ((long) args[0]) - 1;
                    int length = (Integer) args[1];
                    yield Arrays.copyOfRange(
                        value.bytes(), from, Math.min(value.bytes().length, from + length));
                  }
                  case "free" -> null;
                  default -> throw new AssertionError("BLOB 을 이 메서드로 읽지 않는다: " + method.getName());
                };
              });
    }
  }
}
