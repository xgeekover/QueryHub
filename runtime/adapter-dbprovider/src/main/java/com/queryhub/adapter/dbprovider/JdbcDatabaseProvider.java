package com.queryhub.adapter.dbprovider;

import com.queryhub.application.connection.DatabaseProvider;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * JDBC 공통 DatabaseProvider. 한 {@link JdbcProviderSpi} 로 접속을 시험한다.
 *
 * <p>제한 시간: 접속과 확인 쿼리를 데몬 작업 스레드(이름 {@value #THREAD_NAME_PREFIX}N)에서 돌리고, 호출한 스레드는 접속 제한 시간 +
 * {@link #DEADLINE_MARGIN} 까지만 기다린다. 드라이버가 멈추면 TIMEOUT 을 돌려주고 작업 스레드를 인터럽트하며 실행기를 닫는다. 인터럽트를 무시하는
 * 드라이버라도 작업 스레드는 데몬이고 드라이버가 돌아오는 즉시 끝나며, 늦게 생긴 연결은 바로 닫는다.
 *
 * <p>TLS 모드 순서 (P1-08b F11): 생성자가 SPI 의 {@link JdbcProviderSpi#tlsModeOrder()} 를 한 번 읽어 검사하고 그 값을
 * 그대로 {@link #tlsModeOrder()} 로 준다. 순서의 값 집합이 허용 목록의 그 옵션 값 집합과 다르면 잘못 만든 Provider 이므로 앱이 뜨지 않는다.
 *
 * <p>Provider 의 모양 (P1-12a, BACKLOG P108A-R6): 생성자가 허용 옵션의 값 집합, 스스로 해석하는 옵션, 고정 속성의 user/password
 * 도 검사한다 ({@code ConnectionProperties.checkProvider}). 접속 테스트와 설정 검사는 Provider 의 고정 속성({@link
 * JdbcProviderSpi#fixedProperties})을 쓰고 연결을 감싸지 않으며 읽기 제한을 바꾸지 않는다 (풀만 감싸고 로그인 뒤에 읽기 제한을 늘린다,
 * {@link HikariConnectionPools}).
 */
public final class JdbcDatabaseProvider implements DatabaseProvider {

  /** 접속 제한 시간에 더하는 여유. */
  public static final Duration DEADLINE_MARGIN = Duration.ofSeconds(2);

  static final String THREAD_NAME_PREFIX = "queryhub-conn-test-";

  private static final Logger LOG = LoggerFactory.getLogger(JdbcDatabaseProvider.class);

  private static final AtomicLong THREAD_SEQUENCE = new AtomicLong();

  private static final ThreadFactory THREADS =
      runnable -> {
        Thread thread =
            new Thread(runnable, THREAD_NAME_PREFIX + THREAD_SEQUENCE.incrementAndGet());
        thread.setDaemon(true);
        return thread;
      };

  private final JdbcProviderSpi spi;
  private final Duration margin;
  private final Optional<TlsModeOrder> tlsModeOrder;

  /**
   * @throws IllegalStateException Provider 가 잘못 만들어졌으면 (메시지에는 DB 종류만 있다): 허용 옵션에 값 집합이 없거나 비어 있거나,
   *     스스로 해석하는 옵션이 허용 옵션에 없거나, 고정 속성에 user 나 password 가 있으면 (P1-12a), 또는 SPI 의 TLS 모드 순서가 잘못되었으면:
   *     null 이거나, 만들다 실패했거나(예: 기본값이 목록에 없다), 그 옵션이 허용 목록에 없거나, 값 집합이 그 옵션의 허용 값 집합과 다르면 (빠진 값, 더한
   *     값, 대소문자만 다른 값)
   */
  public JdbcDatabaseProvider(JdbcProviderSpi spi) {
    this(spi, DEADLINE_MARGIN);
  }

  /** 테스트용: 여유 시간을 바꾼다. */
  JdbcDatabaseProvider(JdbcProviderSpi spi, Duration margin) {
    this.spi = Objects.requireNonNull(spi, "spi");
    this.margin = Objects.requireNonNull(margin, "margin");
    Objects.requireNonNull(spi.type(), "spi.type()");
    ConnectionProperties.checkProvider(spi);
    this.tlsModeOrder = checkedTlsModeOrder(spi);
  }

  /** SPI 의 TLS 모드 순서를 읽고 허용 목록과 맞는지 본다. 메시지에는 DB 종류만 있다. */
  private static Optional<TlsModeOrder> checkedTlsModeOrder(JdbcProviderSpi spi) {
    Optional<TlsModeOrder> declared;
    try {
      declared = spi.tlsModeOrder();
    } catch (IllegalArgumentException invalid) {
      // TlsModeOrder 생성자의 거부 (빈 목록, 겹치는 값, 목록 밖의 기본값). 그 메시지에도 값은 없다.
      throw new IllegalStateException(
          "Provider 의 TLS 모드 순서가 올바르지 않다 (" + spi.type() + ").", invalid);
    }
    if (declared == null) {
      throw new IllegalStateException("Provider 가 TLS 모드 순서를 정하지 않았다 (" + spi.type() + ").");
    }
    if (declared.isEmpty()) {
      return declared;
    }
    TlsModeOrder order = declared.get();
    Map<String, Set<String>> allowed = spi.allowedOptions();
    Set<String> allowedValues = allowed == null ? null : allowed.get(order.optionName());
    if (allowedValues == null
        || !allowedValues.equals(Set.copyOf(order.values()))
        || !allowedValues.contains(order.defaultValue())) {
      throw new IllegalStateException(
          "Provider 의 TLS 모드 순서가 그 옵션의 허용 값과 다르다 (" + spi.type() + ").");
    }
    return declared;
  }

  @Override
  public DatabaseType type() {
    return spi.type();
  }

  /**
   * {@inheritDoc}
   *
   * <p>{@link #testConnection} 과 풀이 쓰는 속성 만들기({@code ConnectionProperties.build})를 그대로 부르고 결과는 버린다.
   * 로그를 남기지 않는다.
   */
  @Override
  public void checkSettings(ConnectionSettings settings) {
    Objects.requireNonNull(settings, "settings");
    if (settings.type() != spi.type()) {
      throw new IllegalArgumentException(
          "접속 설정의 DB 종류(" + settings.type() + ")가 Provider(" + spi.type() + ")와 다르다.");
    }
    ConnectionProperties.build(spi, settings);
  }

  @Override
  public Optional<TlsModeOrder> tlsModeOrder() {
    return tlsModeOrder;
  }

  /**
   * {@inheritDoc}
   *
   * <p>거부된 옵션은 OPTION_REJECTED 결과다. Provider 의 필드 규칙({@link JdbcProviderSpi#checkFields})이 거부한 필드는
   * 공통 필드 규칙({@link ConnectionSettings} 의 생성자)과 같게 {@link InvalidConnectionSettingsException} 으로
   * 던진다 (P1-10 F4b). 드라이버를 부르지 않고 로그를 남기지 않는다.
   */
  @Override
  public ConnectionTestResult testConnection(
      ConnectionSettings settings, ConnectionPassword password) {
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(password, "password");
    long start = System.nanoTime();
    DriverConnectDataSource source;
    try {
      source = DriverConnectDataSource.create(spi, settings, password);
    } catch (InvalidConnectionSettingsException refused) {
      if (refused.rejectedOption() == null) {
        // Provider 의 필드 규칙 위반 (P1-10 F4b): 공통 필드 규칙 위반처럼 예외로 돌려준다 (실패 종류를 새로 만들지 않는다).
        throw refused;
      }
      LOG.info("업무 DB 접속 테스트: type={}, kind={}", spi.type(), ConnectionFailureKind.OPTION_REJECTED);
      return ConnectionTestResult.optionRejected(refused.rejectedOption(), elapsedSince(start));
    }
    ConnectionTestResult result;
    try (source) {
      result = runWithDeadline(source, settings, start);
    }
    LOG.info(
        "업무 DB 접속 테스트: type={}, outcome={}, kind={}, elapsedMs={}",
        spi.type(),
        result.outcome(),
        result.failureKind(),
        result.elapsed().toMillis());
    return result;
  }

  private ConnectionTestResult runWithDeadline(
      DriverConnectDataSource source, ConnectionSettings settings, long start) {
    AtomicBoolean abandoned = new AtomicBoolean();
    ExecutorService executor = Executors.newSingleThreadExecutor(THREADS);
    Future<ConnectionTestResult> attempt = null;
    try {
      attempt = executor.submit(() -> attempt(source, settings, start, abandoned));
      long deadlineNanos = settings.connectTimeout().plus(margin).toNanos();
      ConnectionTestResult result = attempt.get(deadlineNanos, TimeUnit.NANOSECONDS);
      return result != null
          ? result
          : ConnectionTestResult.failure(ConnectionFailureKind.TIMEOUT, elapsedSince(start));
    } catch (TimeoutException timedOut) {
      abandoned.set(true);
      attempt.cancel(true);
      return ConnectionTestResult.failure(ConnectionFailureKind.TIMEOUT, elapsedSince(start));
    } catch (ExecutionException unexpected) {
      // attempt 는 예외를 결과로 바꾸므로 여기에 오는 것은 Error 뿐이다. 메시지는 남기지 않는다.
      LOG.warn(
          "업무 DB 접속 테스트 작업이 예외로 끝났다: type={}, exception={}",
          spi.type(),
          unexpected.getCause() == null ? null : unexpected.getCause().getClass().getName());
      return ConnectionTestResult.failure(
          ConnectionFailureKind.CONNECTION_FAILED, elapsedSince(start));
    } catch (InterruptedException interrupted) {
      abandoned.set(true);
      if (attempt != null) {
        attempt.cancel(true);
      }
      Thread.currentThread().interrupt();
      return ConnectionTestResult.failure(
          ConnectionFailureKind.CONNECTION_FAILED, elapsedSince(start));
    } finally {
      executor.shutdownNow();
    }
  }

  /** 작업 스레드: 접속, 확인 쿼리, 제품 정보. 호출한 쪽이 기다리기를 그만두었으면(abandoned) 결과 없이 연결을 닫는다. */
  private ConnectionTestResult attempt(
      DriverConnectDataSource source,
      ConnectionSettings settings,
      long start,
      AtomicBoolean abandoned) {
    Connection connection;
    try {
      connection = source.getConnection();
    } catch (ConnectionFailedException failure) {
      return ConnectionTestResult.failure(failure.kind(), elapsedSince(start));
    } catch (SQLException | RuntimeException failure) {
      return ConnectionTestResult.failure(
          ConnectionFailureKind.CONNECTION_FAILED, elapsedSince(start));
    }
    try {
      if (abandoned.get()) {
        return null;
      }
      try (Statement statement = connection.createStatement()) {
        statement.setQueryTimeout(querySeconds(settings.connectTimeout()));
        statement.execute(spi.validationQuery());
      }
      DatabaseMetaData metaData = connection.getMetaData();
      return ConnectionTestResult.success(
          metaData.getDatabaseProductName(),
          metaData.getDatabaseProductVersion(),
          elapsedSince(start));
    } catch (SQLException failure) {
      return ConnectionTestResult.failure(source.validationFailure(failure), elapsedSince(start));
    } catch (RuntimeException failure) {
      return ConnectionTestResult.failure(
          ConnectionFailureKind.VALIDATION_FAILED, elapsedSince(start));
    } finally {
      closeQuietly(connection);
    }
  }

  private void closeQuietly(Connection connection) {
    try {
      connection.close();
    } catch (SQLException | RuntimeException failure) {
      LOG.debug(
          "업무 DB 테스트 연결을 닫지 못했다: type={}, exception={}", spi.type(), failure.getClass().getName());
    }
  }

  private static int querySeconds(Duration connectTimeout) {
    long seconds = Math.max(1, (connectTimeout.toMillis() + 999) / 1000);
    return (int) Math.min(Integer.MAX_VALUE, seconds);
  }

  private static Duration elapsedSince(long start) {
    return Duration.ofNanos(Math.max(0, System.nanoTime() - start));
  }
}
