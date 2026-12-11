package com.queryhub.adapter.dbprovider.provider.mssql;

import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.ENCRYPT_NOT_SUP;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.ENCRYPT_OFF;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.ENCRYPT_ON;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.ENCRYPT_REQ;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.PACKET_LOGIN7;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.PACKET_PRELOGIN;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.TLS_CLIENT_HELLO;
import static com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.TLS_HANDSHAKE_RECORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.microsoft.sqlserver.jdbc.SQLServerDriver;
import com.microsoft.sqlserver.jdbc.SQLServerException;
import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.adapter.dbprovider.provider.mssql.FakeTdsServer.Packet;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * P1-11 run C (계획 T4): 127.0.0.1 의 가짜 TDS 서버({@link FakeTdsServer})로 선로에서 본 SQL Server Provider.
 *
 * <ul>
 *   <li>AC10 (수정, p1-11-decisions.md 「SqlPassword 유지」, 「드라이버 기본값(검증)」): Provider 의 고정 속성으로 접속하는 줄은
 *       모두 공개 경로({@link JdbcDatabaseProvider#testConnection})를 탄다. 비밀번호는 실행마다 새로 만드는 버리는 센티넬이고, 서버가
 *       받은 바이트에 그 평문(UTF-8), UTF-16LE, TDS 난독화(UTF-16LE 바이트마다 니블 맞바꿈 다음 XOR 0xA5) 꼴이 없어야 한다. 대조 시험만
 *       드라이버를 직접 {@code authentication=NotSpecified, encrypt=false} 로 불러 LOGIN7 의 난독화 비밀번호가 센티넬로
 *       풀린다는 것, 곧 검사가 비밀번호를 볼 수 있다는 것을 보인다 (시험 전용, 제품 속성 아님).
 *   <li>AC9 (드라이버 관찰): 실패 종류와 함께 드라이버가 실제로 던진 예외 사슬을 고정한다. 공개 경로의 분류기 호출을 {@link RecordingSpi} 가
 *       엿본다 (모든 메서드를 실제 Provider 에 넘기므로 고정 속성, 옵션 검사, 분류는 그대로다).
 *   <li>AC11: 모든 줄에서 JUL 로거 {@code com.microsoft.sqlserver.jdbc} 를 ALL 로 열고 기록(메시지, 매개변수, 예외 사슬)에
 *       센티넬과 그 16진수 꼴이 없는지 본다. 드라이버의 패킷 덤프({@code TDSChannel.logPacket}, 로거 {@code
 *       ...internals.TDS.DATA})는 줄마다 16진수 칸 뒤에 인쇄 가능 칸이 붙어 있으므로, 16진수 칸만 줄을 이어 패킷 바이트로 되살린 뒤 세 꼴을
 *       찾는다 ({@link #packetDumps}). 대조 시험에서 그 검사가 실제 덤프 속 데이터베이스 이름을 찾는다는 것을 함께 보인다. 덤프에 비밀번호가 없는
 *       것은 이 검사와 함께 드라이버가 LOGIN7 의 사용자 이름과 비밀번호를 덤프에서 가리는 것({@code sendLogon} 의 {@code
 *       setDataLoggable(false)}, javap)에 기댄다. 수준과 처리기는 {@link DriverLogCapture#close()} 가 되돌린다.
 *       QueryHub 결과와 분류기에 넘어온 예외에도 없어야 한다. logback 출력은 이 모듈의 시험 클래스패스에 logback 이 없어 보지 않는다 (공통 코드의
 *       로그 문장은 adapter-dbprovider 의 LogCapture 시험이 맡는다).
 * </ul>
 */
class SqlServerWireTest {

  private static final String DRIVER_LOGGER = "com.microsoft.sqlserver.jdbc";

  /** {@code TDSChannel.packetLogger} (javap): 패킷 덤프를 FINEST 로 쓰는 로거. */
  private static final String PACKET_LOGGER = "com.microsoft.sqlserver.jdbc.internals.TDS.DATA";

  /** 덤프 줄의 인쇄 가능 칸 시작 (그 앞 48 자가 16진수 칸, 2 자가 빈칸). */
  private static final int DUMP_TEXT_COLUMN = 50;

  private static final int DUMP_BYTES_PER_LINE = 16;

  /** {@link Leak#place()}: 기록 글자 그대로. */
  private static final String IN_TEXT = "text";

  /** {@link Leak#place()}: 기록 글자에서 공백을 뺀 16진수. */
  private static final String IN_HEX_TEXT = "hex-text";

  /** {@link Leak#place()}: 드라이버 패킷 덤프에서 되살린 바이트. */
  private static final String IN_PACKET_DUMP = "packet-dump";

  /** 검사기 자체 시험의 LOGIN7 패킷 머리 8 바이트 (종류 0x10, 상태 0x01, 길이, SPID, 번호, 창). */
  private static final byte[] LOGIN7_HEADER = {0x10, 0x01, 0x00, (byte) 0x90, 0, 0, 0x01, 0x00};

  private static final String USER = "qh_reader";
  private static final String DATABASE = "app";
  private static final Duration TIMEOUT = Duration.ofSeconds(3);

  /** 시험별 JUL 기록 수 (handback 의 근거, 표준 출력으로 남긴다). */
  private static final Map<String, Integer> JUL_RECORDS =
      Collections.synchronizedMap(new TreeMap<>());

  private final SqlServerJdbcProvider provider = new SqlServerJdbcProvider();

  private String testName = "?";

  @BeforeEach
  void rememberTestName(TestInfo info) {
    testName =
        info.getTestMethod().map(method -> method.getName()).orElse("?")
            + " "
            + info.getDisplayName();
  }

  @AfterAll
  static void reportDriverLogRecordCounts() {
    synchronized (JUL_RECORDS) {
      int total = JUL_RECORDS.values().stream().mapToInt(Integer::intValue).sum();
      System.out.println("P1-11 run C JUL records total=" + total);
      JUL_RECORDS.forEach((name, count) -> System.out.println("  JUL " + count + " " + name));
    }
  }

  // ------------------------------------------------------------------ AC9, AC10 줄 1-2

  /** 줄 1: 닫힌 포트. 드라이버 예외는 08S01, 코드 0, 원인 없음 → UNREACHABLE. */
  @Test
  void aClosedPortIsUnreachable() throws IOException {
    String secret = sentinel();
    int port = closedLocalPort();
    Outcome outcome;
    try (DriverLogCapture log = new DriverLogCapture()) {
      outcome = viaProvider(port, Map.of(), TIMEOUT, secret);
      assertNoSecretOffTheWire(secret, log, outcome);
    }

    assertThat(outcome.kind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    SQLException failure = outcome.driverFailure();
    assertThat((Throwable) failure).isInstanceOf(SQLServerException.class);
    assertThat(failure.getSQLState()).isEqualTo("08S01");
    assertThat(failure.getErrorCode()).isZero();
    assertThat(failure.getCause()).isNull();
  }

  /**
   * 줄 2: TCP 는 받지만 PRELOGIN 에 답하지 않는 서버. 접속 제한 시간 1 초(loginTimeout=1, socketTimeout=1000)에서 드라이버가
   * 스스로 읽기 제한 시간으로 끝낸다 (공통 코드의 마감인 1 초 + 2 초보다 먼저). 08S01 ← SocketTimeoutException → TIMEOUT.
   */
  @Test
  void aSilentServerTimesOutWithinTheLoginTimeout() throws IOException {
    String secret = sentinel();
    Duration timeout = Duration.ofSeconds(1);
    FakeTdsServer server =
        new FakeTdsServer(
            conversation -> {
              conversation.readPacket();
              conversation.awaitClientClose();
            });
    Outcome outcome;
    try (DriverLogCapture log = new DriverLogCapture()) {
      try (server) {
        outcome = viaProvider(server.port(), Map.of(), timeout, secret);
      }
      assertNoSecretOffTheWire(secret, log, outcome);
    }

    assertNoSecretOnTheWire(server.received(), secret);
    assertThat(server.connections()).isEqualTo(1);
    assertThat(types(server.packets())).containsExactly(PACKET_PRELOGIN);
    assertThat(server.ending()).as("드라이버가 먼저 끊었다").isEqualTo("client-closed");
    assertThat(outcome.kind()).isEqualTo(ConnectionFailureKind.TIMEOUT);
    assertThat(outcome.result().elapsed())
        .as("드라이버의 제한 시간이다 (공통 코드의 마감이 아니다)")
        .isGreaterThanOrEqualTo(Duration.ofMillis(500))
        .isLessThan(timeout.plus(JdbcDatabaseProvider.DEADLINE_MARGIN));
    SQLException failure = outcome.driverFailure();
    assertThat((Throwable) failure).isInstanceOf(SQLServerException.class);
    assertThat(failure.getSQLState()).isEqualTo("08S01");
    assertThat(failure.getErrorCode()).isZero();
    assertThat(failure.getCause()).isInstanceOf(SocketTimeoutException.class);
  }

  // ------------------------------------------------------------------ AC10 줄 3: strict

  /**
   * 줄 3: strict(TDS 8.0)는 첫 바이트부터 TLS 레코드다 (0x16 0x03, ClientHello). PRELOGIN(0x12)도 LOGIN7(0x10)도
   * 평문으로 오지 않는다. 서버가 fatal alert 를 보내면 08S01 ← SSLHandshakeException → TLS_FAILED.
   */
  @Test
  void strictSendsOnlyTlsRecordsAndFailsAsTlsOnAnAlert() throws IOException {
    String secret = sentinel();
    FakeTdsServer server =
        new FakeTdsServer(
            conversation -> {
              conversation.readTlsRecord();
              conversation.sendTlsAlert();
              conversation.finish();
            });
    Outcome outcome;
    List<LogRecord> records;
    try (DriverLogCapture log = new DriverLogCapture()) {
      try (server) {
        outcome = viaProvider(server.port(), Map.of("sslMode", "strict"), TIMEOUT, secret);
      }
      records = assertNoSecretOffTheWire(secret, log, outcome);
    }

    byte[] wire = server.received();
    assertNoSecretOnTheWire(wire, secret);
    assertThat(server.connections()).isEqualTo(1);
    assertThat(server.packets()).as("TDS 패킷으로 읽은 것이 없다").isEmpty();
    assertThat(wire.length).isGreaterThan(5);
    assertThat(wire[0] & 0xFF).as("첫 바이트: TLS handshake 레코드").isEqualTo(TLS_HANDSHAKE_RECORD);
    assertThat(wire[1] & 0xFF).as("TLS 레코드 버전의 상위 바이트").isEqualTo(0x03);
    assertThat(wire[5] & 0xFF).as("ClientHello").isEqualTo(TLS_CLIENT_HELLO);
    assertThat(tlsRecordTypes(wire))
        .as("받은 바이트가 모두 TLS 레코드다 (16진수 %s)", HexFormat.of().formatHex(wire))
        .isNotEmpty()
        .allMatch(type -> type >= 0x14 && type <= 0x17);
    assertThat(outcome.kind()).isEqualTo(ConnectionFailureKind.TLS_FAILED);
    assertThat(trustDecisions(records)).containsExactly("validate server certificate");
    SQLException failure = outcome.driverFailure();
    assertThat(failure.getSQLState()).isEqualTo("08S01");
    assertThat(failure.getErrorCode()).isZero();
    assertThat(failure.getCause()).isInstanceOf(SSLHandshakeException.class);
  }

  // ------------------------------------------------------------------ AC10 줄 4-5: TLS 를 받는 서버

  /**
   * 줄 4 와 5(ON, REQ): 서버가 PRELOGIN 에 ENCRYPTION=ON 또는 REQ 로 답하면 모든 모드의 다음 패킷이 TLS ClientHello 를 실은
   * 0x12 다. <b>disable 도 그렇다</b>: authentication=SqlPassword 때문에 드라이버의 PRELOGIN 이 encrypt=false 에서도
   * ENCRYPTION=ON 을 요구하고, 서버가 받아들이면 TLS 를 시작한다 (Q-A1). LOGIN7 은 오지 않는다. 서버가 ClientHello 뒤에 끊으면
   * 08S01 ← SSLException → TLS_FAILED. 드라이버의 FINER 기록으로 본 인증서 처리는 trust 만 「trust any certificate」
   * 이고 disable, verify-full, 옵션 없음은 「validate server certificate」 다: disable 도 verify-full 과 같은
   * 검증하는 신뢰 관리자를 쓴다 (Q-A2).
   */
  @ParameterizedTest(name = "sslMode {0}, 서버 ENCRYPTION {1}")
  @CsvSource({
    "trust, ON",
    "verify-full, ON",
    "ABSENT, ON",
    "disable, ON",
    "trust, REQ",
    "verify-full, REQ",
    "disable, REQ"
  })
  void serversThatAcceptEncryptionGetATlsClientHelloAndNoLogin(
      String sslMode, String serverEncryption) throws IOException {
    String secret = sentinel();
    int encryption = encryption(serverEncryption);
    FakeTdsServer server =
        new FakeTdsServer(
            conversation -> {
              conversation.readPacket();
              conversation.write(FakeTdsServer.preloginResponse(encryption));
              conversation.readPacket();
              conversation.finish();
            });
    Outcome outcome;
    List<LogRecord> records;
    try (DriverLogCapture log = new DriverLogCapture()) {
      try (server) {
        outcome = viaProvider(server.port(), sslModeOption(sslMode), TIMEOUT, secret);
      }
      records = assertNoSecretOffTheWire(secret, log, outcome);
    }

    assertNoSecretOnTheWire(server.received(), secret);
    assertThat(server.connections()).isEqualTo(1);
    List<Packet> packets = server.packets();
    assertThat(types(packets)).containsExactly(PACKET_PRELOGIN, PACKET_PRELOGIN);
    assertThat(FakeTdsServer.clientEncryption(packets.get(0)))
        .as("클라이언트 PRELOGIN 의 ENCRYPTION (SqlPassword 라 모드와 상관없이 ON)")
        .isEqualTo(ENCRYPT_ON);
    Packet hello = packets.get(1);
    assertThat(hello.payloadByte(0)).as("TLS handshake 레코드").isEqualTo(TLS_HANDSHAKE_RECORD);
    assertThat(hello.payloadByte(1)).isEqualTo(0x03);
    assertThat(hello.payloadByte(5)).as("ClientHello").isEqualTo(TLS_CLIENT_HELLO);
    assertThat(server.receivedAfterScript()).as("ClientHello 뒤에 보낸 바이트 (LOGIN7 없음)").isEmpty();
    assertThat(server.ending()).isEqualTo("client-closed");
    assertThat(outcome.kind()).isEqualTo(ConnectionFailureKind.TLS_FAILED);
    assertThat(trustDecisions(records))
        .as("드라이버가 고른 인증서 처리 (TDS.Channel FINER)")
        .containsExactly(
            sslMode.equals("trust") ? "trust any certificate" : "validate server certificate");
    SQLException failure = outcome.driverFailure();
    assertThat(failure.getSQLState()).isEqualTo("08S01");
    assertThat(failure.getErrorCode()).isZero();
    assertThat(failure.getCause()).isInstanceOf(SSLException.class);
  }

  // ------------------------------------------------------------------ AC10 줄 5-6: TLS 를 받지 않는 서버

  /**
   * 줄 5(disable, 수정된 AC10 vi') 와 6(trust, verify-full, 옵션 없음): 서버가 NOT_SUP 또는 OFF 로 답하면 드라이버는
   * LOGIN7 전에 포기하고 끊는다. PRELOGIN 뒤에 아무 바이트도 오지 않는다. 08S01, 코드 0, 원인 없음 → UNREACHABLE (run B 의
   * observedDriverChains 줄과 같다).
   */
  @ParameterizedTest(name = "sslMode {0}, 서버 ENCRYPTION {1}")
  @CsvSource({
    "trust, NOT_SUP",
    "verify-full, NOT_SUP",
    "ABSENT, NOT_SUP",
    "disable, NOT_SUP",
    "trust, OFF",
    "verify-full, OFF",
    "disable, OFF"
  })
  void serversWithoutEncryptionAreAbandonedBeforeLogin(String sslMode, String serverEncryption)
      throws IOException {
    String secret = sentinel();
    int encryption = encryption(serverEncryption);
    FakeTdsServer server =
        new FakeTdsServer(
            conversation -> {
              conversation.readPacket();
              conversation.write(FakeTdsServer.preloginResponse(encryption));
              conversation.finish();
            });
    Outcome outcome;
    List<LogRecord> records;
    try (DriverLogCapture log = new DriverLogCapture()) {
      try (server) {
        outcome = viaProvider(server.port(), sslModeOption(sslMode), TIMEOUT, secret);
      }
      records = assertNoSecretOffTheWire(secret, log, outcome);
    }

    assertNoSecretOnTheWire(server.received(), secret);
    assertThat(server.connections()).isEqualTo(1);
    assertThat(types(server.packets())).containsExactly(PACKET_PRELOGIN);
    assertThat(FakeTdsServer.clientEncryption(server.packets().get(0))).isEqualTo(ENCRYPT_ON);
    assertThat(server.receivedAfterScript()).as("PRELOGIN 응답 뒤에 보낸 바이트").isEmpty();
    assertThat(server.ending()).isEqualTo("client-closed");
    assertThat(outcome.kind()).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(trustDecisions(records)).as("TLS 를 시작하지 않았다").isEmpty();
    SQLException failure = outcome.driverFailure();
    assertThat((Throwable) failure).isInstanceOf(SQLServerException.class);
    assertThat(failure.getSQLState()).isEqualTo("08S01");
    assertThat(failure.getErrorCode()).isZero();
    assertThat(failure.getCause()).isNull();
  }

  // ------------------------------------------------------------------ AC10 줄 7, AC9 줄 8: 대조

  /**
   * 줄 7 (대조, 시험 전용): Provider 를 거치지 않고 드라이버를 {@code authentication=NotSpecified, encrypt=false} 로
   * 직접 부르면 NOT_SUP 서버에 LOGIN7(0x10)이 평문으로 오고, 난독화된 비밀번호가 센티넬로 풀린다. 그러니 위 줄들의 바이트 검사는 비밀번호를 볼 수 있다.
   * 줄 8: 서버가 LOGIN7 에 ERROR 토큰으로 답하면 드라이버의 SQLServerException 이 그 번호를 갖고, Provider 의 분류기가 그것을 표대로
   * 나눈다.
   *
   * <p>AC11 의 양성 대조: 데이터베이스 이름은 드라이버가 덤프에서 가리지 않는 LOGIN7 칸이다 ({@code sendLogon} 은 사용자 이름과 비밀번호를 쓸
   * 때만 {@code setDataLoggable(false)}, javap). 그래서 실행마다 새로 만든 긴 이름(UTF-16LE 48 바이트, 덤프 줄 여럿에 걸친다)을
   * 같은 검사기가 실제 {@code TDS.DATA} 덤프에서 찾아야 하고, 같은 가림 칸의 사용자 이름은 덤프에 없어야 한다.
   */
  @ParameterizedTest(name = "ERROR {0} → {2}")
  @CsvSource({
    "18456, 14, AUTHENTICATION_FAILED",
    "4060, 11, DATABASE_NOT_FOUND",
    "18488, 14, CONNECTION_FAILED"
  })
  void controlWithoutSqlPasswordSendsTheLoginInClearAndRealErrorTokensAreClassified(
      int number, int severity, ConnectionFailureKind kind) throws IOException {
    String secret = sentinel();
    String database = distinctiveDatabaseName();
    FakeTdsServer server =
        new FakeTdsServer(
            conversation -> {
              conversation.readPacket();
              conversation.write(FakeTdsServer.preloginResponse(ENCRYPT_NOT_SUP));
              conversation.readPacket();
              conversation.write(FakeTdsServer.loginErrorResponse(number, severity));
              conversation.finish();
            });
    SQLException failure;
    try (DriverLogCapture log = new DriverLogCapture()) {
      try (server) {
        failure = connectDirectlyWithoutSqlPassword(server.port(), database, secret);
      }
      List<LogRecord> records = recordCount(log);
      assertThat(leaks(records, secret)).as("JUL 기록의 센티넬").isEmpty();
      assertThat(throwableText(failure)).doesNotContain(secret);
      assertThat(leaks(records, database))
          .as("실제 TDS.DATA 덤프 속 데이터베이스 이름 (검사기의 양성 대조)")
          .filteredOn(leak -> leak.place().equals(IN_PACKET_DUMP))
          .anySatisfy(
              leak -> {
                assertThat(leak.logger()).isEqualTo(PACKET_LOGGER);
                assertThat(leak.form()).isEqualTo("UTF-16LE");
              });
      assertThat(leaks(records, database))
          .as("같은 덤프 기록을 줄 단위 글자로만 보면 이름을 못 찾는다 (RA1)")
          .filteredOn(leak -> PACKET_LOGGER.equals(leak.logger()))
          .allSatisfy(leak -> assertThat(leak.place()).isEqualTo(IN_PACKET_DUMP));
      assertThat(leaks(records, USER))
          .as("드라이버가 가리는 LOGIN7 칸(사용자 이름)은 덤프에 없다")
          .filteredOn(leak -> leak.place().equals(IN_PACKET_DUMP))
          .isEmpty();
    }

    List<Packet> packets = server.packets();
    assertThat(types(packets)).containsExactly(PACKET_PRELOGIN, PACKET_LOGIN7);
    assertThat(FakeTdsServer.clientEncryption(packets.get(0)))
        .as("NotSpecified + encrypt=false 의 PRELOGIN")
        .isEqualTo(ENCRYPT_OFF);
    Packet login = packets.get(1);
    assertThat(FakeTdsServer.loginUser(login)).isEqualTo(USER);
    assertThat(FakeTdsServer.loginDatabase(login)).isEqualTo(database);
    assertThat(FakeTdsServer.loginPassword(login)).as("LOGIN7 의 비밀번호를 풀면").isEqualTo(secret);
    assertThat(formsFoundIn(server.received(), secret))
        .as("선로 검사가 찾는 꼴")
        .containsExactly("TDS-obfuscated");

    assertThat((Throwable) failure).isInstanceOf(SQLServerException.class);
    assertThat(failure.getErrorCode()).isEqualTo(number);
    assertThat(failure.getSQLState()).isEqualTo("S0001");
    assertThat(failure.getCause()).isNull();
    assertThat(provider.classify(failure)).isEqualTo(kind);
  }

  /**
   * AC11 의 검사기 자체: 메시지, 매개변수, 원인 사슬, 16진수 글자, 드라이버 꼴의 패킷 덤프 속 센티넬을 찾는다. 덤프는 {@link #driverDump} 가
   * {@code TDSChannel.logPacket} 의 줄 꼴(javap)대로 만든다: 16진수 칸 뒤의 인쇄 가능 칸이 비밀번호 꼴을 줄마다 끊으므로 줄 단위 글자
   * 검사로는 못 찾고 패킷 덤프 검사로만 찾는다. 깨끗한 기록과 깨끗한 덤프는 찾지 않는다.
   */
  @Test
  void theDriverLogScanFindsTheSecretInEveryPlaceItLooks() {
    String secret = sentinel();
    Map<String, byte[]> forms = secretForms(secret);
    LogRecord inMessage = new LogRecord(Level.FINE, "login " + secret);
    LogRecord inParameter = new LogRecord(Level.FINE, "login {0}");
    inParameter.setParameters(new Object[] {"x", new Object[] {secret}});
    LogRecord inCause = new LogRecord(Level.FINE, "failed");
    inCause.setThrown(new SQLException("outer", new IOException("inner " + secret)));
    LogRecord inHexText =
        new LogRecord(
            Level.FINER, "bytes " + HexFormat.of().formatHex(forms.get("UTF-16LE")) + " end");
    List<LogRecord> dumps = new ArrayList<>();
    for (byte[] form : forms.values()) {
      dumps.add(
          new LogRecord(Level.FINEST, driverDump(concat(LOGIN7_HEADER, form, LOGIN7_HEADER))));
    }
    LogRecord clean = new LogRecord(Level.FINEST, "Prelogin request\n12 01 00 49 00 00 00 00");
    LogRecord cleanDump = new LogRecord(Level.FINEST, driverDump(new byte[70]));
    List<LogRecord> records = new ArrayList<>(List.of(inMessage, inParameter, inCause, inHexText));
    records.addAll(dumps);
    records.addAll(List.of(clean, cleanDump));

    List<Leak> found = leaks(records, secret);

    assertThat(found)
        .extracting(Leak::record, Leak::place, Leak::form)
        .containsExactly(
            tuple(0, IN_TEXT, "raw"),
            tuple(1, IN_TEXT, "raw"),
            tuple(2, IN_TEXT, "raw"),
            tuple(3, IN_HEX_TEXT, "UTF-16LE"),
            tuple(4, IN_PACKET_DUMP, "raw"),
            tuple(5, IN_PACKET_DUMP, "UTF-16LE"),
            tuple(6, IN_PACKET_DUMP, "TDS-obfuscated"));
    assertThat(found).noneMatch(leak -> leak.toString().contains(secret));
  }

  /** {@link #packetDumps} 의 경계: 덤프 줄의 16진수 칸만 잇고, 덤프 줄이 아닌 줄에서 패킷을 끊는다. */
  @Test
  void packetDumpsJoinOnlyTheHexColumnsOfConsecutiveDumpLines() {
    byte[] packet = new byte[40];
    for (int i = 0; i < packet.length; i++) {
      packet[i] = (byte) (0x30 + i);
    }
    String dump = driverDump(packet);
    String[] lines = dump.split("\r\n");

    assertThat(lines).hasSize(4);
    assertThat(lines[1]).hasSize(66).endsWith("  0123456789:;<=>?");
    assertThat(lines[3]).hasSize(50 + 8);
    assertThat(packetDumps(dump)).singleElement().isEqualTo(packet);
    assertThat(packetDumps(dump + "\r\nnot a dump line\r\n" + lines[3]))
        .as("덤프 줄이 아닌 줄 뒤는 다른 패킷")
        .hasSize(2);
    assertThat(packetDumps(lines[1].substring(0, 48) + "X" + lines[1].substring(49)))
        .as("16진수 칸과 인쇄 가능 칸 사이가 빈칸이 아니면 덤프 줄이 아니다")
        .isEmpty();
    assertThat(packetDumps("Prelogin request\n12 01 00 49 00 00 00 00")).isEmpty();
  }

  /** AC11 의 정리: 캡처를 닫으면 로거의 수준과 처리기가 열기 전과 같다. */
  @Test
  void theDriverLogCaptureRestoresTheLoggerLevelAndHandlers() {
    Logger logger = Logger.getLogger(DRIVER_LOGGER);
    Level before = logger.getLevel();
    List<Handler> handlersBefore = List.of(logger.getHandlers());

    DriverLogCapture capture = new DriverLogCapture();
    try {
      assertThat(logger.getLevel()).isEqualTo(Level.ALL);
      assertThat(logger.getHandlers()).hasSize(handlersBefore.size() + 1);
    } finally {
      capture.close();
    }

    assertThat(logger.getLevel()).isEqualTo(before);
    assertThat(logger.getHandlers()).containsExactlyElementsOf(handlersBefore);
  }

  // ------------------------------------------------------------------ 경로

  /** 공개 경로: JdbcDatabaseProvider(실제 Provider 를 감싼 RecordingSpi).testConnection. */
  private Outcome viaProvider(
      int port, Map<String, String> options, Duration timeout, String secret) {
    RecordingSpi spi = new RecordingSpi(provider);
    ConnectionSettings settings =
        new ConnectionSettings(
            DatabaseType.MSSQL, "127.0.0.1", port, DATABASE, USER, timeout, 1, options);
    ConnectionTestResult result =
        new JdbcDatabaseProvider(spi)
            .testConnection(settings, ConnectionPassword.of(secret.toCharArray()));
    return new Outcome(result, spi.classified());
  }

  /**
   * 대조 전용: SQLServerDriver 를 직접, authentication=NotSpecified, encrypt=false 로 부른다. 제품의 고정 속성이 아니다.
   */
  private static SQLException connectDirectlyWithoutSqlPassword(
      int port, String database, String secret) {
    Properties properties = new Properties();
    properties.setProperty("serverName", "127.0.0.1");
    properties.setProperty("portNumber", Integer.toString(port));
    properties.setProperty("databaseName", database);
    properties.setProperty("user", USER);
    properties.setProperty("password", secret);
    properties.setProperty("authentication", "NotSpecified");
    properties.setProperty("encrypt", "false");
    properties.setProperty("trustServerCertificate", "false");
    properties.setProperty("integratedSecurity", "false");
    properties.setProperty("loginTimeout", "3");
    properties.setProperty("socketTimeout", "3000");
    properties.setProperty("connectRetryCount", "0");
    try {
      new SQLServerDriver().connect("jdbc:sqlserver://", properties).close();
    } catch (SQLException expected) {
      return expected;
    }
    throw new AssertionError("가짜 서버에 접속이 되었다");
  }

  /** 결과와, 분류기에 넘어온 드라이버 예외 (공개 경로에서 엿본 것). */
  private record Outcome(ConnectionTestResult result, List<SQLException> classified) {
    ConnectionFailureKind kind() {
      assertThat(result.succeeded()).isFalse();
      return result.failureKind();
    }

    SQLException driverFailure() {
      assertThat(classified).as("분류기에 넘어온 드라이버 예외").hasSize(1);
      return classified.get(0);
    }
  }

  /** 실제 SqlServerJdbcProvider 에 모든 메서드를 넘기고, classify 에 넘어온 예외만 남기는 SPI. */
  private static final class RecordingSpi implements JdbcProviderSpi {
    private final JdbcProviderSpi delegate;
    private final List<SQLException> classified = new CopyOnWriteArrayList<>();

    RecordingSpi(JdbcProviderSpi delegate) {
      this.delegate = delegate;
    }

    List<SQLException> classified() {
      return List.copyOf(classified);
    }

    @Override
    public DatabaseType type() {
      return delegate.type();
    }

    @Override
    public Driver driver() {
      return delegate.driver();
    }

    @Override
    public String jdbcUrl(ConnectionSettings settings) {
      return delegate.jdbcUrl(settings);
    }

    @Override
    public Map<String, String> fixedProperties(ConnectionSettings settings) {
      return delegate.fixedProperties(settings);
    }

    @Override
    public Map<String, Set<String>> allowedOptions() {
      return delegate.allowedOptions();
    }

    @Override
    public Optional<TlsModeOrder> tlsModeOrder() {
      return delegate.tlsModeOrder();
    }

    @Override
    public Set<String> interpretedOptions() {
      return delegate.interpretedOptions();
    }

    @Override
    public void checkFields(ConnectionSettings settings) {
      delegate.checkFields(settings);
    }

    @Override
    public String validationQuery() {
      return delegate.validationQuery();
    }

    @Override
    public String writePrivilegeQuery() {
      return delegate.writePrivilegeQuery();
    }

    @Override
    public ReadOnlyMode readOnlyMode() {
      return delegate.readOnlyMode();
    }

    @Override
    public ConnectionFailureKind classify(SQLException failure) {
      classified.add(failure);
      return delegate.classify(failure);
    }
  }

  // ------------------------------------------------------------------ AC11: JUL

  /** 로거 com.microsoft.sqlserver.jdbc 를 ALL 로 열고 기록을 모은다. close 가 수준과 처리기를 되돌린다. */
  private static final class DriverLogCapture implements AutoCloseable {
    private final Logger logger = Logger.getLogger(DRIVER_LOGGER);
    private final Level previousLevel = logger.getLevel();
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();
    private final Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            records.add(record);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };

    DriverLogCapture() {
      handler.setLevel(Level.ALL);
      logger.addHandler(handler);
      logger.setLevel(Level.ALL);
    }

    List<LogRecord> records() {
      return List.copyOf(records);
    }

    @Override
    public void close() {
      try {
        logger.setLevel(previousLevel);
      } finally {
        logger.removeHandler(handler);
      }
    }
  }

  /** 공개 경로 줄의 선로 밖 검사: JUL 기록, QueryHub 결과, 분류기에 넘어온 예외. */
  private List<LogRecord> assertNoSecretOffTheWire(
      String secret, DriverLogCapture log, Outcome outcome) {
    List<LogRecord> records = recordCount(log);
    assertThat(records).as("드라이버 JUL 기록이 잡힌다").isNotEmpty();
    assertThat(records)
        .as("FINE 아래 수준(FINER, FINEST)도 잡힌다")
        .anyMatch(record -> record.getLevel().intValue() < Level.FINE.intValue());
    assertThat(leaks(records, secret)).as("JUL 기록의 센티넬").isEmpty();
    assertThat(outcome.result().toString()).doesNotContain(secret);
    assertThat(String.valueOf(outcome.result().message())).doesNotContain(secret);
    for (SQLException failure : outcome.classified()) {
      assertThat(throwableText(failure)).doesNotContain(secret);
    }
    return records;
  }

  /**
   * 드라이버가 TLS 를 시작하기 전에 고른 인증서 처리: TDS.Channel 의 FINER 기록 「SSL handshake will trust any
   * certificate」 ({@code PermissiveX509TrustManager}) 또는 「… will validate server certificate」 의
   * 뒷부분.
   */
  private static List<String> trustDecisions(List<LogRecord> records) {
    String marker = "SSL handshake will ";
    List<String> decisions = new ArrayList<>();
    for (LogRecord record : records) {
      String message = String.valueOf(record.getMessage());
      int at = message.indexOf(marker);
      if (at >= 0) {
        decisions.add(message.substring(at + marker.length()).strip());
      }
    }
    return decisions;
  }

  private List<LogRecord> recordCount(DriverLogCapture log) {
    List<LogRecord> records = log.records();
    JUL_RECORDS.merge(testName, records.size(), Integer::sum);
    return records;
  }

  /**
   * 기록 속에서 찾은 비밀 꼴 하나: 몇 번째 기록, 수준, 로거, 찾은 곳({@link #IN_TEXT}, {@link #IN_HEX_TEXT}, {@link
   * #IN_PACKET_DUMP}), 꼴 이름. 비밀 자체는 담지 않는다.
   */
  private record Leak(int record, Level level, String logger, String place, String form) {}

  /**
   * 센티넬의 흔적: 글자 그대로({@link #IN_TEXT}), 세 꼴의 16진수 글자(공백, 줄바꿈 무시, {@link #IN_HEX_TEXT}), 드라이버 패킷 덤프에서
   * 되살린 바이트 속 세 꼴({@link #IN_PACKET_DUMP}).
   */
  private static List<Leak> leaks(List<LogRecord> records, String secret) {
    Map<String, byte[]> forms = secretForms(secret);
    List<Leak> found = new ArrayList<>();
    for (int i = 0; i < records.size(); i++) {
      LogRecord record = records.get(i);
      String text = recordText(record);
      String compact = text.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
      List<byte[]> packets = packetDumps(text);
      if (text.contains(secret)) {
        found.add(new Leak(i, record.getLevel(), record.getLoggerName(), IN_TEXT, "raw"));
      }
      for (Map.Entry<String, byte[]> form : forms.entrySet()) {
        if (compact.contains(HexFormat.of().withUpperCase().formatHex(form.getValue()))) {
          found.add(
              new Leak(i, record.getLevel(), record.getLoggerName(), IN_HEX_TEXT, form.getKey()));
        }
      }
      for (Map.Entry<String, byte[]> form : forms.entrySet()) {
        if (packets.stream().anyMatch(packet -> indexOf(packet, form.getValue()) >= 0)) {
          found.add(
              new Leak(
                  i, record.getLevel(), record.getLoggerName(), IN_PACKET_DUMP, form.getKey()));
        }
      }
    }
    return found;
  }

  /**
   * 글 속의 드라이버 패킷 덤프를 패킷 바이트로 되살린다. {@code TDSChannel.logPacket} (mssql-jdbc 13.4.0, javap) 의 꼴: 머리
   * 줄 다음에 패킷 16 바이트마다 한 줄, 줄은 CRLF 로 나뉜다. 한 줄은 66 자 틀이다: 0..47 은 바이트마다 「HH 」 (대문자 16진수와 빈칸), 48..49
   * 는 빈칸, 50..65 는 인쇄 가능 칸(0x20..0x7E 는 그 글자, 나머지는 '.'). 마지막 줄은 n 바이트면 n 칸 뒤의 16진수 칸이 빈칸이고 길이가 50 +
   * n 이다. 인쇄 가능 칸은 버리고 이어진 덤프 줄의 16진수 칸만 이어 붙인다. 덤프 줄이 아닌 줄에서 패킷이 끝난다.
   *
   * <p>검사는 TDS 패킷 단위다: {@code logPacket} 한 번이 패킷 하나이고 JUL 기록 하나다. 두 패킷에 걸쳐 나뉜 비밀 값은 다시 잇지 않는다. 지금의
   * 시험은 그 경우에 닿지 않는다(LOGIN7 은 패킷 하나이고 그 안의 비밀번호는 드라이버가 가린다). 이 검사를 로그인 뒤의 트래픽(예: P1-12c 의 SQL
   * Server 조회)에 다시 쓰려면 먼저 한 연결의 이어진 {@code TDS.DATA} 기록을 이어 붙여야 한다.
   */
  private static List<byte[]> packetDumps(String text) {
    List<byte[]> packets = new ArrayList<>();
    ByteArrayOutputStream packet = new ByteArrayOutputStream();
    for (String line : text.split("\\r?\\n", -1)) {
      byte[] bytes = dumpLineBytes(line);
      if (bytes != null) {
        packet.writeBytes(bytes);
      } else if (packet.size() > 0) {
        packets.add(packet.toByteArray());
        packet.reset();
      }
    }
    if (packet.size() > 0) {
      packets.add(packet.toByteArray());
    }
    return packets;
  }

  /** 덤프 한 줄의 16진수 칸 바이트. 덤프 줄 꼴이 아니면 null. */
  private static byte[] dumpLineBytes(String line) {
    int count = line.length() - DUMP_TEXT_COLUMN;
    if (count < 1
        || count > DUMP_BYTES_PER_LINE
        || !line.substring(DUMP_TEXT_COLUMN - 2, DUMP_TEXT_COLUMN).equals("  ")) {
      return null;
    }
    byte[] bytes = new byte[count];
    for (int i = 0; i < DUMP_BYTES_PER_LINE; i++) {
      String cell = line.substring(3 * i, 3 * i + 3);
      if (i < count && cell.matches("[0-9A-F]{2} ")) {
        bytes[i] = (byte) HexFormat.fromHexDigits(cell, 0, 2);
      } else if (i < count || !cell.equals("   ")) {
        return null;
      }
    }
    return bytes;
  }

  /** {@link #packetDumps} 의 꼴대로 만든 덤프 (검사기 자체 시험용, 머리 줄은 아무 글). */
  private static String driverDump(byte[] packet) {
    StringBuilder dump =
        new StringBuilder("/127.0.0.1:50000 SPID:0 self-test (" + packet.length + " bytes)");
    for (int start = 0; start < packet.length; start += DUMP_BYTES_PER_LINE) {
      char[] line = (" ".repeat(DUMP_TEXT_COLUMN) + ".".repeat(DUMP_BYTES_PER_LINE)).toCharArray();
      int count = Math.min(DUMP_BYTES_PER_LINE, packet.length - start);
      for (int i = 0; i < count; i++) {
        int value = packet[start + i] & 0xFF;
        String hex = HexFormat.of().withUpperCase().toHexDigits((byte) value);
        line[3 * i] = hex.charAt(0);
        line[3 * i + 1] = hex.charAt(1);
        line[DUMP_TEXT_COLUMN + i] = value >= 0x20 && value <= 0x7E ? (char) value : '.';
      }
      dump.append("\r\n").append(line, 0, DUMP_TEXT_COLUMN + count);
    }
    return dump.toString();
  }

  private static byte[] concat(byte[]... parts) {
    ByteArrayOutputStream joined = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      joined.writeBytes(part);
    }
    return joined.toByteArray();
  }

  private static String recordText(LogRecord record) {
    StringBuilder text = new StringBuilder(String.valueOf(record.getMessage()));
    if (record.getParameters() != null) {
      for (Object parameter : record.getParameters()) {
        text.append('\n')
            .append(
                parameter instanceof Object[] array
                    ? Arrays.deepToString(array)
                    : String.valueOf(parameter));
      }
    }
    return text.append('\n').append(throwableText(record.getThrown())).toString();
  }

  /** 예외 사슬(원인과 억제된 예외, 순환 방지)의 toString 전부. */
  private static String throwableText(Throwable thrown) {
    StringBuilder text = new StringBuilder();
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    List<Throwable> pending = new ArrayList<>();
    if (thrown != null) {
      pending.add(thrown);
    }
    while (!pending.isEmpty() && seen.size() < 64) {
      Throwable current = pending.remove(0);
      if (current == null || !seen.add(current)) {
        continue;
      }
      text.append(current).append('\n');
      pending.add(current.getCause());
      pending.addAll(Arrays.asList(current.getSuppressed()));
      if (current instanceof SQLException sql) {
        pending.add(sql.getNextException());
      }
    }
    return text.toString();
  }

  // ------------------------------------------------------------------ 선로 바이트

  /** 비밀번호의 세 꼴: 평문(UTF-8), UTF-16LE, TDS 난독화(UTF-16LE 바이트마다 니블 맞바꿈 다음 XOR 0xA5). */
  private static Map<String, byte[]> secretForms(String secret) {
    byte[] utf16 = secret.getBytes(StandardCharsets.UTF_16LE);
    byte[] obfuscated = new byte[utf16.length];
    for (int i = 0; i < utf16.length; i++) {
      int value = utf16[i] & 0xFF;
      obfuscated[i] = (byte) ((((value << 4) & 0xF0) | (value >> 4)) ^ 0xA5);
    }
    Map<String, byte[]> forms = new LinkedHashMap<>();
    forms.put("raw", secret.getBytes(StandardCharsets.UTF_8));
    forms.put("UTF-16LE", utf16);
    forms.put("TDS-obfuscated", obfuscated);
    return forms;
  }

  private static List<String> formsFoundIn(byte[] wire, String secret) {
    List<String> found = new ArrayList<>();
    secretForms(secret)
        .forEach(
            (name, form) -> {
              if (indexOf(wire, form) >= 0) {
                found.add(name);
              }
            });
    return found;
  }

  private static void assertNoSecretOnTheWire(byte[] wire, String secret) {
    assertThat(formsFoundIn(wire, secret))
        .as("서버가 받은 바이트 속 비밀번호 꼴 (16진수 %s)", HexFormat.of().formatHex(wire))
        .isEmpty();
  }

  private static int indexOf(byte[] haystack, byte[] needle) {
    outer:
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return i;
    }
    return -1;
  }

  /** 바이트 전체를 TLS 레코드(종류, 버전 2 바이트, BE 길이, 본문)로 나눈 종류 목록. 나머지가 남으면 실패한다. */
  private static List<Integer> tlsRecordTypes(byte[] wire) {
    List<Integer> types = new ArrayList<>();
    int offset = 0;
    while (offset < wire.length) {
      assertThat(offset + 5).as("TLS 레코드 머리가 잘렸다").isLessThanOrEqualTo(wire.length);
      assertThat(wire[offset + 1] & 0xFF).as("TLS 레코드 버전").isEqualTo(0x03);
      int length = ((wire[offset + 3] & 0xFF) << 8) | (wire[offset + 4] & 0xFF);
      types.add(wire[offset] & 0xFF);
      offset += 5 + length;
    }
    assertThat(offset).as("마지막 TLS 레코드가 바이트 끝에서 끝난다").isEqualTo(wire.length);
    return types;
  }

  private static List<Integer> types(List<Packet> packets) {
    return packets.stream().map(Packet::type).toList();
  }

  // ------------------------------------------------------------------ 값

  /** 실행마다 새로 만드는 버리는 비밀번호. 자격 증명이 아니다. */
  private static String sentinel() {
    return "qhC" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
  }

  /**
   * 대조 시험의 데이터베이스 이름: 실행마다 새로 만드는 24 자 (UTF-16LE 48 바이트, 덤프 줄 셋 이상에 걸친다). 비밀이 아니고 드라이버가 덤프에서 가리지 않는
   * 칸이라 검사기의 양성 대조에 쓴다.
   */
  private static String distinctiveDatabaseName() {
    return "qhDb" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
  }

  /** CSV 의 sslMode: ABSENT 는 옵션 없음(기본 verify-full). */
  private static Map<String, String> sslModeOption(String sslMode) {
    return sslMode.equals("ABSENT") ? Map.of() : Map.of("sslMode", sslMode);
  }

  private static int encryption(String name) {
    return switch (name) {
      case "OFF" -> ENCRYPT_OFF;
      case "ON" -> ENCRYPT_ON;
      case "NOT_SUP" -> ENCRYPT_NOT_SUP;
      case "REQ" -> ENCRYPT_REQ;
      default -> throw new IllegalArgumentException(name);
    };
  }

  private static int closedLocalPort() throws IOException {
    try (ServerSocket socket =
        new ServerSocket(0, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
      return socket.getLocalPort();
    }
  }
}
