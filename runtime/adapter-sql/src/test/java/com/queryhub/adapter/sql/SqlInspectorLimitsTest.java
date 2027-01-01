package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import org.junit.jupiter.api.Test;

/** AC15 (길이 상한)·AC16 (파싱 제한 시간과 파서 스레드): 검사 한 번의 비용은 묶여 있다. */
class SqlInspectorLimitsTest {

  private static final String SELECT = "SELECT a FROM t WHERE b = :b";

  /** 렉서와 파서를 부른 횟수를 세는 검사기. */
  private static final class Spy {
    final AtomicInteger lexerCalls = new AtomicInteger();
    final AtomicInteger parserCalls = new AtomicInteger();
    final SqlInspector inspector =
        new JSqlParserSqlInspector(
            JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS,
            (type, sql) -> {
              lexerCalls.incrementAndGet();
              return NamedParameterSql.parse(type, sql);
            },
            sql -> {
              parserCalls.incrementAndGet();
              return CCJSqlParserUtil.newParser(sql);
            },
            () -> {});
  }

  private static String padded(int length) {
    return SELECT + " ".repeat(length - SELECT.length());
  }

  @Test
  void aSelectOfExactlyTheLimitIsInspectedAndOneCharMoreIsTooLongWithoutLexingOrParsing() {
    assertThat(SqlInspector.MAX_SQL_LENGTH).isEqualTo(100_000);
    for (DatabaseType type : DatabaseType.values()) {
      Spy atLimit = new Spy();
      SqlInspection accepted = atLimit.inspector.inspect(type, padded(100_000));
      assertThat(accepted.accepted()).as("%s", type).isTrue();
      assertThat(accepted.parameterNames()).hasSize(1);
      assertThat(atLimit.lexerCalls).hasValue(1);
      assertThat(atLimit.parserCalls).hasValue(1);

      Spy overLimit = new Spy();
      assertThat(overLimit.inspector.inspect(type, padded(100_001)))
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.SQL_TOO_LONG));
      assertThat(overLimit.lexerCalls).as("lexer not called").hasValue(0);
      assertThat(overLimit.parserCalls).as("parser not called").hasValue(0);
    }
  }

  @Test
  void theLengthIsCountedInUtf16CharsAndTooLongWinsOverEveryOtherRule() {
    // 보충 문자 하나는 UTF-16 문자 둘이다. 짝 잃은 대리 문자와 ; 가 있어도 길이가 먼저다.
    String emoji = SELECT + " /*" + "😀".repeat(50_000) + "*/";
    assertThat(emoji.length()).isGreaterThan(100_000);
    assertThat(new JSqlParserSqlInspector().inspect(DatabaseType.POSTGRESQL, emoji))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.SQL_TOO_LONG));
    String messy = "\uD800; INSERT INTO t VALUES (1); " + "x".repeat(100_000);
    assertThat(new JSqlParserSqlInspector().inspect(DatabaseType.MARIADB, messy))
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.SQL_TOO_LONG));
  }

  @Test
  void aLargeSelectTimesOutWithAOneMillisecondLimitOnANamedDaemonThread()
      throws InterruptedException {
    AtomicReference<String> threadName = new AtomicReference<>();
    AtomicReference<AssertionError> insideTask = new AtomicReference<>();
    // 1 ms 제한이면 inspect 가 파서 스레드보다 먼저 돌아올 수 있다. 스레드가 이름을 적은 뒤를 기다려 본다 (review B R4).
    CountDownLatch observed = new CountDownLatch(1);
    SqlInspector inspector =
        new JSqlParserSqlInspector(
            1,
            NamedParameterSql::parse,
            CCJSqlParserUtil::newParser,
            () -> {
              Thread current = Thread.currentThread();
              threadName.set(current.getName());
              try {
                assertThat(current.isDaemon()).as("daemon").isTrue();
                assertThat(current.getName()).startsWith(JSqlParserSqlInspector.THREAD_NAME_PREFIX);
              } catch (AssertionError e) {
                insideTask.set(e);
              } finally {
                observed.countDown();
              }
            });
    String large = "SELECT 1" + " + a".repeat(20_000) + " AS v FROM t";
    assertThat(large.length()).isLessThan(SqlInspector.MAX_SQL_LENGTH);

    long start = System.nanoTime();
    SqlInspection result = inspector.inspect(DatabaseType.POSTGRESQL, large);
    Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

    assertThat(result).isEqualTo(SqlInspection.reject(SqlRejectionReason.PARSE_TIMEOUT));
    assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
    assertThat(observed.await(2, TimeUnit.SECONDS)).as("the parser thread ran").isTrue();
    assertThat(threadName.get()).startsWith(JSqlParserSqlInspector.THREAD_NAME_PREFIX);
    assertThat(insideTask.get()).isNull();
  }

  @Test
  void theDefaultParseTimeLimitIsFiveSecondsAsInAdr036() {
    assertThat(JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS).isEqualTo(5_000L);
    assertThatThrownBy(
            () ->
                new JSqlParserSqlInspector(
                    0, NamedParameterSql::parse, CCJSqlParserUtil::newParser, () -> {}))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void parserThreadsThatOutliveTheirTimeoutAreBoundedAndReturnTheirSlotWhenTheyEnd()
      throws InterruptedException {
    awaitAllSlotsFree();
    int max = JSqlParserSqlInspector.MAX_CONCURRENT_PARSES;
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger started = new AtomicInteger();
    Semaphore hookRunning = new Semaphore(0);
    // review B R1 (cycle 3): 파서 스레드가 제한 시간보다 늦게 시작하면 부른 쪽이 자리를 돌려주고, 늦은 스레드는 자리 없이 훅만 돈다
    // (운영에서는 해가 없다: 취소된 작업은 파싱하지 않는다). 시험이 느린 러너에서 그 경우를 만나지 않게, 파서 스레드의 start() 는 그 스레드의
    // 훅이 돌기 시작할 때까지 기다리고(부른 쪽이 제한 시간을 재기 전에 스레드가 자리를 쥔다), 제한 시간도 수백 ms 로 넉넉히 둔다.
    SqlInspector stuck =
        new JSqlParserSqlInspector(
            STUCK_PARSE_TIME_LIMIT_MILLIS,
            NamedParameterSql::parse,
            CCJSqlParserUtil::newParser,
            () -> {
              // 끝나지 않는 파싱을 흉내 낸다: 호출은 제한 시간에 돌아가지만 스레드는 남는다.
              started.incrementAndGet();
              hookRunning.release();
              awaitQuietly(release);
            },
            task -> startingUntilItsHookRuns(task, hookRunning));
    AtomicInteger ninthStarted = new AtomicInteger();
    SqlInspector ninth =
        new JSqlParserSqlInspector(
            50,
            NamedParameterSql::parse,
            CCJSqlParserUtil::newParser,
            ninthStarted::incrementAndGet);
    try {
      for (int i = 0; i < max; i++) {
        assertThat(stuck.inspect(DatabaseType.ORACLE, "SELECT 1 FROM dual"))
            .isEqualTo(SqlInspection.reject(SqlRejectionReason.PARSE_TIMEOUT));
        assertThat(started).as("hook of parse %d ran before the call returned", i).hasValue(i + 1);
      }
      assertThat(started).hasValue(max);
      assertThat(JSqlParserSqlInspector.availableParseSlots()).isZero();

      // 자리가 없으면 스레드를 더 만들지 않고 PARSE_TIMEOUT 이다.
      assertThat(ninth.inspect(DatabaseType.ORACLE, "SELECT 1 FROM dual"))
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.PARSE_TIMEOUT));
      assertThat(ninthStarted).hasValue(0);
    } finally {
      release.countDown();
    }
    awaitAllSlotsFree();
    // 자리가 돌아온 뒤의 받음은 기본 제한 시간의 검사기로 본다: 50 ms 는 느린 러너의 첫 파싱에 모자랄 수 있다 (review B R5).
    AtomicInteger afterStarted = new AtomicInteger();
    SqlInspector after =
        new JSqlParserSqlInspector(
            JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS,
            NamedParameterSql::parse,
            CCJSqlParserUtil::newParser,
            afterStarted::incrementAndGet);
    assertThat(after.inspect(DatabaseType.ORACLE, "SELECT 1 FROM dual"))
        .isEqualTo(SqlInspection.accept(List.of(), "SELECT 1 FROM dual"));
    assertThat(afterStarted).hasValue(1);
    assertThat(ninthStarted).hasValue(0);
  }

  @Test
  void aTimedOutParseThreadEndsAndReturnsItsSlot() throws InterruptedException {
    awaitAllSlotsFree();
    SqlInspector inspector =
        new JSqlParserSqlInspector(
            1, NamedParameterSql::parse, CCJSqlParserUtil::newParser, () -> {});
    String large = "SELECT 1" + " + a".repeat(20_000) + " AS v FROM t";
    for (int i = 0; i < 3; i++) {
      assertThat(inspector.inspect(DatabaseType.MSSQL, large))
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.PARSE_TIMEOUT));
    }
    // JSqlParser 는 시간 초과에 파서에 중단 표시를 하고 작업을 취소한다. 파서 스레드는 협조적으로 멈추고 자리를 돌려준다.
    awaitAllSlotsFree();
  }

  /** 묶인 파서 스레드의 제한 시간: 스레드가 늦게 시작해도 넉넉하다 (review B R1). */
  private static final long STUCK_PARSE_TIME_LIMIT_MILLIS = 300;

  /**
   * start() 가 그 스레드의 훅이 돌기 시작할 때까지(hookRunning 을 하나 얻을 때까지) 기다리는 파서 스레드 (review B R1). JDK 17 의
   * ThreadPoolExecutor 는 작업을 넣는 스레드에서 start() 를 부르므로, 검사기가 제한 시간을 재기 전에 파서 스레드가 자리를 쥐고 있다.
   */
  private static Thread startingUntilItsHookRuns(Runnable task, Semaphore hookRunning) {
    return new Thread(task) {
      @Override
      public synchronized void start() {
        super.start();
        try {
          if (!hookRunning.tryAcquire(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("parser thread hook did not start within 30 s (test)");
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    };
  }

  /** 시작하지 못하는 파서 스레드 (review A R11: Thread.start 의 실패를 흉내 낸다). */
  private static Thread failingToStart(Runnable task, RuntimeException runtime) {
    return new Thread(task) {
      @Override
      public synchronized void start() {
        if (runtime != null) {
          throw runtime;
        }
        throw new OutOfMemoryError("unable to create native thread (test)");
      }
    };
  }

  @Test
  void aParserThreadThatFailsToStartReturnsItsSlot() throws InterruptedException {
    awaitAllSlotsFree();
    int max = JSqlParserSqlInspector.MAX_CONCURRENT_PARSES;
    AtomicInteger ran = new AtomicInteger();
    SqlInspector outOfThreads =
        new JSqlParserSqlInspector(
            JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS,
            NamedParameterSql::parse,
            CCJSqlParserUtil::newParser,
            ran::incrementAndGet,
            task -> failingToStart(task, null));
    // 자리 수보다 많이 실패해도 자리는 줄지 않는다 (예전에는 실패마다 하나씩 샜다).
    for (int i = 0; i < max + 2; i++) {
      assertThatThrownBy(() -> outOfThreads.inspect(DatabaseType.POSTGRESQL, SELECT))
          .isInstanceOf(OutOfMemoryError.class);
      assertThat(JSqlParserSqlInspector.availableParseSlots())
          .as("after failure %d", i)
          .isEqualTo(max);
    }
    SqlInspector refused =
        new JSqlParserSqlInspector(
            JSqlParserSqlInspector.DEFAULT_PARSE_TIME_LIMIT_MILLIS,
            NamedParameterSql::parse,
            CCJSqlParserUtil::newParser,
            ran::incrementAndGet,
            task -> failingToStart(task, new IllegalStateException("refused (test)")));
    for (int i = 0; i < max + 2; i++) {
      assertThat(refused.inspect(DatabaseType.MARIADB, SELECT))
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.PARSE_FAILED));
      assertThat(JSqlParserSqlInspector.availableParseSlots()).isEqualTo(max);
    }
    assertThat(ran).as("no wrapper ran").hasValue(0);

    // 그 뒤에도 보통의 검사는 자리를 얻어 받는다.
    assertThat(new JSqlParserSqlInspector().inspect(DatabaseType.POSTGRESQL, SELECT).accepted())
        .isTrue();
    awaitAllSlotsFree();
  }

  private static void awaitAllSlotsFree() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (JSqlParserSqlInspector.availableParseSlots()
        < JSqlParserSqlInspector.MAX_CONCURRENT_PARSES) {
      assertThat(System.nanoTime()).as("parser slots returned within 30 s").isLessThan(deadline);
      TimeUnit.MILLISECONDS.sleep(10);
    }
    assertThat(JSqlParserSqlInspector.availableParseSlots())
        .isEqualTo(JSqlParserSqlInspector.MAX_CONCURRENT_PARSES);
  }

  private static void awaitQuietly(CountDownLatch latch) {
    boolean interrupted = false;
    while (true) {
      try {
        latch.await();
        break;
      } catch (InterruptedException e) {
        // shutdownNow 의 중단을 무시해 멈추지 않는 파서를 흉내 낸다.
        interrupted = true;
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
