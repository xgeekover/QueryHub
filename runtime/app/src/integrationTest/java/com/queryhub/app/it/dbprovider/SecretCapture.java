package com.queryhub.app.it.dbprovider;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;

/**
 * 모든 로그를 가장 낮은 수준까지 붙잡는다: SLF4J/Logback(HikariCP, Connector/J, 우리 코드)과 java.util.logging(pgjdbc).
 * 붙잡은 글과 예외 사슬 글에 비밀번호가 없는지 시험이 확인한다.
 *
 * <p>P1-10 (AC19): ojdbc 의 JUL 로거({@value #ORACLE_JUL_ROOT}, oracle.jdbc, oracle.net)도 가장 낮은
 * 수준(ALL)으로 두고, 그 기록은 jul-to-slf4j 다리(SLF4JBridgeHandler)로 Logback 에 들어와 같은 목록에 붙잡힌다. 다리가 설치되어 있지
 * 않으면(Spring 런타임이 없는 시험) 붙잡는 동안만 설치하고 닫을 때 지운다. Spring 이 설치한 다리는 그대로 둔다.
 *
 * <p>P2-05 cycle 2: application.yml 은 드라이버의 로거({@link #DRIVER_LOGGERS})를 WARN 으로 고정한다. 비밀번호 시험은 그보다
 * 많이 보아야 하므로 이 클래스는 그 로거들도 TRACE 로 낮춘다. {@link #withConfiguredDriverLevels()} 만 설정된 수준을 그대로 두고 루트만
 * TRACE 로 낮춘다 (운영자가 {@code logging.level.root=TRACE} 를 준 것과 같다).
 */
final class SecretCapture implements AutoCloseable {

  private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
  private final Level previousRootLevel = root.getLevel();
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  // JUL 로거는 약한 참조라서 붙잡는 동안 강한 참조를 들고 있는다.
  private final java.util.logging.Logger pgjdbc =
      java.util.logging.Logger.getLogger("org.postgresql");
  private final java.util.logging.Level previousPgjdbcLevel = pgjdbc.getLevel();
  private final StringBuilder julText = new StringBuilder();

  static final String ORACLE_JUL_ROOT = "oracle";

  /** application.yml 이 수준을 고정하는 드라이버의 로거. */
  static final List<String> DRIVER_LOGGERS =
      List.of(
          "org.mariadb.jdbc", "org.postgresql", ORACLE_JUL_ROOT, "com.microsoft.sqlserver.jdbc");

  private final Map<Logger, Level> driverLevels = new LinkedHashMap<>();

  // 강한 참조와 이전 수준. 부모(oracle)만 낮추면 드라이버가 자식에 수준을 두었을 때 막히므로 자식도 낮춘다.
  private final Map<java.util.logging.Logger, java.util.logging.Level> oracleJul =
      new LinkedHashMap<>();
  private final boolean bridgeInstalledHere;
  private final Handler julHandler =
      new Handler() {
        private final SimpleFormatter formatter = new SimpleFormatter();

        @Override
        public void publish(LogRecord record) {
          synchronized (julText) {
            julText.append(formatter.format(record)).append('\n');
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  SecretCapture() {
    this(true);
  }

  /** 드라이버의 로거는 설정된 수준 그대로 두고 루트만 TRACE 로 낮춘다. */
  static SecretCapture withConfiguredDriverLevels() {
    return new SecretCapture(false);
  }

  private SecretCapture(boolean lowerDriverLevels) {
    appender.start();
    root.addAppender(appender);
    root.setLevel(Level.TRACE);
    julHandler.setLevel(java.util.logging.Level.ALL);
    pgjdbc.addHandler(julHandler);
    if (lowerDriverLevels) {
      lowerDriverLevels();
    }
    bridgeInstalledHere = !SLF4JBridgeHandler.isInstalled();
    if (bridgeInstalledHere) {
      SLF4JBridgeHandler.install();
    }
  }

  /** JUL 의 이전 수준을 먼저 적는다: Spring 이 설치한 LevelChangePropagator 는 Logback 의 수준을 같은 이름의 JUL 로거에 옮긴다. */
  private void lowerDriverLevels() {
    for (String name : List.of(ORACLE_JUL_ROOT, "oracle.jdbc", "oracle.net")) {
      java.util.logging.Logger logger = java.util.logging.Logger.getLogger(name);
      oracleJul.put(logger, logger.getLevel());
    }
    for (String name : DRIVER_LOGGERS) {
      Logger logger = (Logger) LoggerFactory.getLogger(name);
      driverLevels.put(logger, logger.getLevel());
      logger.setLevel(Level.TRACE);
    }
    pgjdbc.setLevel(java.util.logging.Level.ALL);
    oracleJul.keySet().forEach(logger -> logger.setLevel(java.util.logging.Level.ALL));
  }

  /**
   * 붙잡은 기록의 사본. Logback 의 {@code AppenderBase.doAppend} 는 appender 에 동기화되어 있으므로 같은 잠금으로 복사한다: 다른
   * 스레드(예: 내보낸 연결을 닫는 Hikari 의 스레드, P1-12b)가 기록하는 중에 읽어도 목록이 깨지지 않는다.
   */
  private List<ILoggingEvent> events() {
    synchronized (appender) {
      return new ArrayList<>(appender.list);
    }
  }

  /** 붙잡은 모든 로그 (메시지, 인자, 예외 스택). */
  String text() {
    StringBuilder text = new StringBuilder();
    for (ILoggingEvent event : events()) {
      text.append(event.getLevel())
          .append(' ')
          .append(event.getLoggerName())
          .append(' ')
          .append(event.getFormattedMessage())
          .append('\n');
      IThrowableProxy thrown = event.getThrowableProxy();
      if (thrown != null) {
        text.append(ThrowableProxyUtil.asString(thrown)).append('\n');
      }
    }
    synchronized (julText) {
      text.append(julText);
    }
    return text.toString();
  }

  /**
   * 이름이 {@code loggerPrefixes} 중 하나로 시작하는 로거의 붙잡은 로그만 (메시지, 인자, 예외 스택). JUL 기록은 다리를 거쳐 같은 이름으로 온다
   * (P1-12b AC15: com.queryhub, com.zaxxer.hikari).
   */
  String text(String... loggerPrefixes) {
    StringBuilder text = new StringBuilder();
    for (ILoggingEvent event : events()) {
      String name = event.getLoggerName();
      boolean selected = false;
      for (String prefix : loggerPrefixes) {
        selected |= name.startsWith(prefix);
      }
      if (!selected) {
        continue;
      }
      text.append(event.getLevel())
          .append(' ')
          .append(name)
          .append(' ')
          .append(event.getFormattedMessage())
          .append('\n');
      IThrowableProxy thrown = event.getThrowableProxy();
      if (thrown != null) {
        text.append(ThrowableProxyUtil.asString(thrown)).append('\n');
      }
    }
    return text.toString();
  }

  int eventCount() {
    return events().size();
  }

  /** 이름이 {@code loggerPrefix} 로 시작하는 로거의 붙잡은 기록 수 (JUL 기록은 다리를 거쳐 같은 이름으로 온다). */
  long eventCount(String loggerPrefix) {
    return events().stream()
        .filter(event -> event.getLoggerName().startsWith(loggerPrefix))
        .count();
  }

  /** 예외와 원인, 다음 예외, 억제된 예외의 toString 과 스택 전체. */
  static String describe(Throwable failure) {
    StringWriter text = new StringWriter();
    failure.printStackTrace(new PrintWriter(text));
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof java.sql.SQLException sql && sql.getNextException() != null) {
        sql.getNextException().printStackTrace(new PrintWriter(text));
      }
    }
    return text.toString();
  }

  @Override
  public void close() {
    root.detachAppender(appender);
    appender.stop();
    root.setLevel(previousRootLevel);
    driverLevels.forEach(Logger::setLevel);
    pgjdbc.removeHandler(julHandler);
    pgjdbc.setLevel(previousPgjdbcLevel);
    oracleJul.forEach(java.util.logging.Logger::setLevel);
    if (bridgeInstalledHere) {
      SLF4JBridgeHandler.uninstall();
    }
  }
}
