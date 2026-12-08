package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.provider.mariadb.MariaDbJdbcProvider;
import com.queryhub.adapter.dbprovider.provider.mssql.SqlServerJdbcProvider;
import com.queryhub.adapter.dbprovider.provider.oracle.OracleJdbcProvider;
import com.queryhub.adapter.dbprovider.provider.postgresql.PostgreSqlJdbcProvider;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P1-12a AC7b (F8 amended, BACKLOG P107-5): 풀 연결은 접속 테스트와 같은 고정 속성(드라이버의 접속, 로그인, 읽기 제한 = 접속 제한
 * 시간)으로 로그인하고, 로그인이 끝난 뒤에만 setNetworkTimeout 으로 읽기 제한 {@code QueryTimeouts.POOL_READ_TIMEOUT}(330
 * 초)을 받는다. 그래서 연결은 받지만 한 바이트도 답하지 않는 서버({@link SilentServer})에서도 풀의 로그인은 접속 제한 시간에 끝난다. 이 시험은 네
 * Provider 의 풀을 접속 제한 시간 2 초로 그 서버에 열고 다음을 단언한다 (컨테이너가 필요 없다: 서버는 127.0.0.1 의 보통 소켓이다).
 *
 * <ul>
 *   <li>빌리기는 접속 제한 시간 + {@link #BORROW_ALLOWANCE} 안에 SQLException 으로 실패한다.
 *   <li>closeAll 뒤 {@value #GRACE_SECONDS} 초 안에 그 풀의 HikariCP 스레드(&lt;풀 이름&gt;:connection-adder,
 *       :connection-closer, :housekeeper)와 드라이버의 로그인 스레드가 하나도 남지 않는다. 로그인 스레드는 시험 전에 없던 살아 있는 스레드
 *       가운데 이름이 {@value #PGJDBC_LOGIN_THREAD} 인 것, 그리고 스택에 JDBC 드라이버의 프레임과 소켓 읽기가 함께 있는 것이다.
 *   <li>같은 시간 안에 시험 전에 없던 살아 있는 스레드 가운데 스택에 JDBC 드라이버({@link #DRIVER_PACKAGES})의 프레임이 있는 것이 하나도 남지
 *       않는다. 무엇에서 기다리든(소켓 읽기, 접속, Object.wait, sleep) 상관없다 (P1-12a 리뷰 B-B4: 앞으로의 드라이버가 소켓 읽기가 아닌
 *       곳에서 기다리는 자기 로그인 스레드를 남겨도 잡는다). 예외는 {@link #SHARED_DRIVER_THREADS} 의 이름뿐이다 (드라이버 전체가 함께 쓰는
 *       스레드, 이유는 그 주석).
 *   <li>서버가 받은 소켓은 같은 시간 안에 모두 드라이버가 닫았다.
 *   <li>비밀번호는 로그(가장 낮은 수준까지)와 빌리기 실패의 예외 사슬 어디에도 없다.
 * </ul>
 *
 * <p>이력 (P1-12a run B, 2026-12-08): 330 초를 풀의 고정 속성(드라이버 읽기 제한)으로 주었을 때 Oracle(ojdbc17)의 로그인({@code
 * NSProtocolNIO.negotiateConnection} 의 소켓 읽기)이 {@code oracle.jdbc.ReadTimeout} 330 초에 묶여 closeAll
 * 뒤에도 connection-adder 스레드와 소켓이 남았고, PostgreSQL(pgjdbc)은 {@value #PGJDBC_LOGIN_THREAD} 가
 * socketTimeout 330 초의 소켓 읽기에서 기다리며 소켓 하나를 열어 두었다. 그 뒤 Queen 이 방식을 바꿨다 (사람의 결정 Q7 은 그대로): 로그인 뒤의
 * setNetworkTimeout.
 */
class PoolLoginSilentServerIntegrationTest {

  private static final Duration CONNECT_TIMEOUT = DatabaseProviderContainerTest.SHORT_TIMEOUT;

  /** 빌리기 실패가 접속 제한 시간을 넘어도 되는 시간 (AC7b: connectTimeout + 5 s). */
  private static final Duration BORROW_ALLOWANCE = Duration.ofSeconds(5);

  private static final long GRACE_SECONDS = 10;

  /** closeAll 뒤 풀과 드라이버의 스레드가 끝나고 소켓이 닫히기를 기다리는 시간. */
  private static final Duration GRACE = Duration.ofSeconds(GRACE_SECONDS);

  /** pgjdbc 가 loginTimeout 을 위해 로그인을 맡기는 자기 스레드의 이름. */
  static final String PGJDBC_LOGIN_THREAD = "PostgreSQL JDBC driver connection thread";

  /** 로그인 스레드를 알아보는 드라이버 프레임의 패키지. */
  private static final List<String> DRIVER_PACKAGES =
      List.of(
          "org.mariadb.jdbc.",
          "org.postgresql.",
          "oracle.jdbc.",
          "oracle.net.",
          "com.microsoft.sqlserver.");

  /**
   * 드라이버 프레임이 있어도 남아도 되는 스레드의 이름 (드라이버 전체가 함께 쓰는, 설계상의 스레드).
   *
   * <p>ojdbc17 23.26.3.0.0 의 {@code BlockSource$ThreadedCachingBlockSource$BlockReleaser}: 정적 필드
   * SOLE_INSTANCE 하나뿐인 데몬 스레드이고 ThreadedCachingBlockSource 의 클래스 초기화(이 JVM 의 첫 Oracle 연결) 때 생겨 쓰지
   * 않는 버퍼 블록을 놓는다(javap). 연결이나 풀마다 생기지 않으므로 closeAll 로 끝나지 않는다. P1-12a cycle 2 의 대상 실행(이 클래스만)에서
   * Oracle 행이 이 스레드를 새로 보였다. 다른 세 드라이버는 드라이버 프레임이 있는 새 스레드가 없었다.
   */
  private static final Set<String> SHARED_DRIVER_THREADS =
      Set.of("oracle.jdbc.driver.BlockSource.ThreadedCachingBlockSource.BlockReleaser");

  /** 소켓 읽기에서 기다리는 프레임 (java.net 의 소켓, NIO 채널). */
  private static final List<String> SOCKET_READS =
      List.of(
          "sun.nio.ch.NioSocketImpl.",
          "sun.nio.ch.SocketChannelImpl.",
          "java.net.SocketInputStream.");

  private static final String PASSWORD = DatabaseProviderContainerTest.throwawayPassword();

  /** 남은 스레드마다 출력하는 스택 프레임 수. */
  private static final int FRAMES = 12;

  static Stream<Arguments> providers() {
    return Stream.of(
        Arguments.of(DatabaseType.MARIADB, new MariaDbJdbcProvider(), "qh_it"),
        Arguments.of(DatabaseType.POSTGRESQL, new PostgreSqlJdbcProvider(), "qh_it"),
        Arguments.of(DatabaseType.ORACLE, new OracleJdbcProvider(), "FREEPDB1"),
        Arguments.of(DatabaseType.MSSQL, new SqlServerJdbcProvider(), "qh_it"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("providers")
  void aPoolLoginAgainstASilentServerGivesUpInTimeAndLeavesNoThreadOrSocket(
      DatabaseType type, JdbcProviderSpi spi, String database) throws Exception {
    Set<Thread> before = Set.copyOf(Thread.getAllStackTraces().keySet());
    ConnectionId id = new ConnectionId("silent-pool-" + type.name().toLowerCase(Locale.ROOT));
    String poolThreads = HikariConnectionPools.POOL_NAME_PREFIX + id.value() + ":";
    Duration borrowed;
    Duration closing;
    Duration settled;
    String failure;
    String logs;
    int accepted;
    int driverClosed;
    List<String> leftPoolThreads;
    List<String> leftLoginThreads;
    List<String> leftDriverThreads;
    List<String> newThreads;
    try (SilentServer silent = new SilentServer();
        SecretCapture capture = new SecretCapture()) {
      HikariConnectionPools pools = new HikariConnectionPools(List.of(spi));
      try {
        ConnectionSettings settings =
            new ConnectionSettings(
                type,
                LoopbackPorts.LOOPBACK,
                silent.port(),
                database,
                DatabaseProviderContainerTest.READER,
                CONNECT_TIMEOUT,
                1,
                Map.of());
        pools.open(id, settings, ConnectionPassword.of(PASSWORD.toCharArray()));
        long start = System.nanoTime();
        try (Connection unexpected = pools.getConnection(id)) {
          fail("응답 없는 서버에서 풀 연결이 생겼다: " + unexpected);
          return;
        } catch (SQLException expected) {
          borrowed = Duration.ofNanos(System.nanoTime() - start);
          failure = SecretCapture.describe(expected);
        }
      } finally {
        long start = System.nanoTime();
        pools.closeAll();
        closing = Duration.ofNanos(System.nanoTime() - start);
      }
      // closeAll 뒤 GRACE 안에: 풀 스레드와 로그인 스레드가 끝나고 받은 소켓을 드라이버가 모두 닫는다.
      long closed = System.nanoTime();
      long deadline = closed + GRACE.toNanos();
      while (true) {
        leftPoolThreads = threadsNamed(poolThreads);
        leftLoginThreads = loginThreads(before);
        leftDriverThreads = driverThreads(before);
        accepted = silent.acceptedCount();
        driverClosed = silent.peerClosedCount();
        boolean done =
            leftPoolThreads.isEmpty()
                && leftLoginThreads.isEmpty()
                && leftDriverThreads.isEmpty()
                && driverClosed == accepted;
        if (done || System.nanoTime() >= deadline) {
          break;
        }
        Thread.sleep(50);
      }
      settled = Duration.ofNanos(System.nanoTime() - closed);
      newThreads =
          Thread.getAllStackTraces().entrySet().stream()
              .filter(entry -> entry.getKey().isAlive())
              .filter(entry -> !before.contains(entry.getKey()))
              .filter(entry -> !entry.getKey().getName().startsWith("it-silent-server"))
              .map(entry -> entry.getKey().getName() + " " + topFrames(entry.getValue()))
              .sorted()
              .collect(Collectors.toList());
      logs = capture.text();
    }

    System.out.printf(
        "[P1-12a] %s pool login against a silent server (connectTimeout %d s): borrow failed after"
            + " %d ms, closeAll took %d ms; settled %d ms after closeAll; sockets accepted=%d,"
            + " closed by the driver=%d; pool threads left=%s; driver login threads left=%s; new"
            + " threads with a driver frame left=%s; other new live threads=%s%n",
        type,
        CONNECT_TIMEOUT.toSeconds(),
        borrowed.toMillis(),
        closing.toMillis(),
        settled.toMillis(),
        accepted,
        driverClosed,
        leftPoolThreads,
        leftLoginThreads,
        leftDriverThreads,
        newThreads);

    assertThat(accepted).as("드라이버가 실제로 접속했다").isPositive();
    assertThat(borrowed).as("빌리기 실패까지의 시간").isLessThan(CONNECT_TIMEOUT.plus(BORROW_ALLOWANCE));
    assertThat(leftPoolThreads).as("closeAll 뒤 %d 초가 지나도 남은 풀 스레드", GRACE_SECONDS).isEmpty();
    assertThat(leftLoginThreads)
        .as("closeAll 뒤 %d 초가 지나도 남은 드라이버 로그인 스레드", GRACE_SECONDS)
        .isEmpty();
    assertThat(leftDriverThreads)
        .as("closeAll 뒤 %d 초가 지나도 남은, 드라이버 프레임이 있는 새 스레드", GRACE_SECONDS)
        .isEmpty();
    assertThat(driverClosed)
        .as("closeAll 뒤 %d 초 안에 드라이버가 닫은 소켓 (받은 소켓 %d 개)", GRACE_SECONDS, accepted)
        .isEqualTo(accepted);
    assertThat(logs + failure).as("로그와 빌리기 실패").doesNotContain(PASSWORD);
  }

  private static List<String> threadsNamed(String prefix) {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(Thread::isAlive)
        .map(Thread::getName)
        .filter(name -> name.startsWith(prefix))
        .toList();
  }

  /**
   * 시험 전에 없던 살아 있는 스레드 가운데 드라이버의 로그인 스레드: 이름이 {@value #PGJDBC_LOGIN_THREAD} 이거나, 스택에 JDBC 드라이버의
   * 프레임과 소켓 읽기가 함께 있는 것.
   */
  private static List<String> loginThreads(Set<Thread> before) {
    return Thread.getAllStackTraces().entrySet().stream()
        .filter(entry -> entry.getKey().isAlive())
        .filter(entry -> !before.contains(entry.getKey()))
        .filter(
            entry ->
                entry.getKey().getName().equals(PGJDBC_LOGIN_THREAD)
                    || (hasFrame(entry.getValue(), DRIVER_PACKAGES)
                        && hasFrame(entry.getValue(), SOCKET_READS)))
        .map(entry -> entry.getKey().getName() + " " + topFrames(entry.getValue()))
        .sorted()
        .toList();
  }

  /**
   * 시험 전에 없던 살아 있는 스레드 가운데 스택에 JDBC 드라이버({@link #DRIVER_PACKAGES})의 프레임이 있는 것. 무엇에서 기다리는지는 보지 않는다.
   * {@link #SHARED_DRIVER_THREADS} 의 이름은 뺀다. 시험의 가짜 서버 스레드(it-silent-server)는 드라이버 프레임이 없어 걸리지 않는다.
   */
  private static List<String> driverThreads(Set<Thread> before) {
    return Thread.getAllStackTraces().entrySet().stream()
        .filter(entry -> entry.getKey().isAlive())
        .filter(entry -> !before.contains(entry.getKey()))
        .filter(entry -> hasFrame(entry.getValue(), DRIVER_PACKAGES))
        .filter(entry -> !SHARED_DRIVER_THREADS.contains(entry.getKey().getName()))
        .map(entry -> entry.getKey().getName() + " " + topFrames(entry.getValue()))
        .sorted()
        .toList();
  }

  private static boolean hasFrame(StackTraceElement[] stack, List<String> prefixes) {
    for (StackTraceElement frame : stack) {
      for (String prefix : prefixes) {
        if ((frame.getClassName() + ".").startsWith(prefix)) {
          return true;
        }
      }
    }
    return false;
  }

  /** 스레드가 어디에서 기다리는지 (출력용): 맨 위의 프레임 몇 개. */
  private static String topFrames(StackTraceElement[] stack) {
    return Stream.of(stack)
        .limit(FRAMES)
        .map(frame -> frame.getClassName() + "." + frame.getMethodName())
        .collect(Collectors.joining(" < ", "[", "]"));
  }
}
