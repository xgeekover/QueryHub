package com.queryhub.adapter.dbprovider.provider.mariadb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.adapter.dbprovider.JdbcDatabaseProvider;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P1-09 cycle 2 RA1/RB1 (사람의 결정 Q4 「검증 없는 TLS에서만 평문 차단」): 선로에서 본 MariaDB 인증. 로컬 소켓의 가짜 MariaDB 서버가
 * caching_sha2_password 를 고르고(첫 인사 패킷의 기본 플러그인, 또는 mysql_native_password 로 시작한 뒤 인증 전환) 전체
 * 인증(0x04)을 요구한다. Connector/J 3.5.11 의 {@code CachingSha2PasswordPlugin} 은 TLS 연결에서 sslMode 가 trust
 * 이면 이때 평문 비밀번호를 보낸다.
 *
 * <p>서버를 검증하지 않는 모드(옵션 없음, disable, trust)의 Provider 는 restrictedAuth 로 이 플러그인을 막으므로 서버는 그 플러그인의
 * 응답을 받지 못하고, 받은 바이트(TLS 는 복호화한 바이트)에 비밀번호가 없다. 대조 시험은 같은 서버에 드라이버를 caching_sha2_password 를 허용하는
 * 목록(verify-ca 이상의 목록)과 trust 로 직접 붙여서 서버가 비밀번호 바이트를 받는다는 것, 곧 검사가 비밀번호를 볼 수 있다는 것을 보인다. 두 번째 대조는
 * TLS 가 없으면(disable) 같은 목록이어도 RSA 공개 키가 없어 평문이 나가지 않는다는 것을 보인다.
 *
 * <p>P1-10(P1-09 리뷰 C2-R2): 인증 전환의 대상도 가짜 서버의 매개변수다. trust 에서 서버가 {@code mysql_clear_password} 를
 * 고르면(첫 인사의 기본 플러그인, 또는 native 로 시작한 뒤 인증 전환) Provider 는 그 플러그인의 응답을 보내지 않는다. Connector/J 의 {@code
 * HandshakeResponse} 는 첫 인사의 플러그인이 {@code mysql_clear_password} 이면 인증 응답에 비밀번호를 싣는다. 그래서 거부가 인증
 * 응답보다 먼저라는 순서를 선로에서 고정한다. 대조 시험은 그 플러그인을 허용하는 목록과 trust 면 서버가 비밀번호를 받는다는 것을 보인다.
 *
 * <p>TLS 가짜 서버의 인증서는 시험마다 JDK keytool 로 @TempDir 에 새로 만든다 (EC P-256, 유효 기간 2 일, 키 저장소 비밀번호는 실행마다 새로
 * 만드는 버리는 값이고 명령줄이 아닌 환경변수로 넘긴다). 저장소에는 인증서도 키도 두지 않는다.
 */
class MariaDbAuthenticationWireTest {

  private static final String CACHING_SHA2 = "caching_sha2_password";
  private static final String NATIVE = "mysql_native_password";
  private static final String CLEAR_PASSWORD = "mysql_clear_password";

  @TempDir static Path work;

  private static SSLContext serverTls;

  private final MariaDbJdbcProvider provider = new MariaDbJdbcProvider();

  @BeforeAll
  static void createThrowawayServerCertificate() throws Exception {
    Path keystore = work.resolve("fake-mariadb.p12");
    String storePassword = "kt-" + UUID.randomUUID();
    keytool(
        storePassword,
        "-genkeypair",
        "-alias",
        "fake-mariadb",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=localhost",
        "-ext",
        "SAN=ip:127.0.0.1",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        keystore.toString(),
        "-storepass:env",
        "QH_TEST_STOREPASS");
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(keystore)) {
      store.load(in, storePassword.toCharArray());
    }
    KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keys.init(store, storePassword.toCharArray());
    serverTls = SSLContext.getInstance("TLS");
    serverTls.init(keys.getKeyManagers(), null, null);
  }

  /**
   * 서버를 검증하지 않는 세 모드 × 서버가 caching_sha2_password 를 고르는 두 길, 그리고 trust 에서 서버가 mysql_clear_password 를
   * 고르는 두 길(P1-10, 리뷰 C2-R2). 첫 인사의 기본 플러그인이면 드라이버는 인증 응답을 보내기 전에 거부하고, 인증 전환이면 native 응답(SHA-1
   * 스크램블) 뒤의 전환에 응답하지 않는다. 어느 쪽이든 서버는 그 플러그인의 응답(전체 인증 요구 뒤의 평문, mysql_clear_password 의 평문)을 받지
   * 못한다. trust 는 TLS 서버라서 TLS 연결까지는 이루어진다. 결과는 연결 시험의 UNREACHABLE 이다(드라이버의 거부 08004/1251, BACKLOG
   * P109-2).
   */
  @ParameterizedTest(name = "{0} / {1} / 전환 {2}")
  @CsvSource({
    "ABSENT, caching_sha2_password, caching_sha2_password",
    "ABSENT, mysql_native_password, caching_sha2_password",
    "disable, caching_sha2_password, caching_sha2_password",
    "disable, mysql_native_password, caching_sha2_password",
    "trust, caching_sha2_password, caching_sha2_password",
    "trust, mysql_native_password, caching_sha2_password",
    "trust, mysql_clear_password, mysql_clear_password",
    "trust, mysql_native_password, mysql_clear_password"
  })
  void passwordSendingPluginsAreRefusedBeforeAnyPasswordDataInUnverifiedModes(
      String sslMode, String initialPlugin, String switchPlugin) throws Exception {
    String secret = "qh-ra1-" + UUID.randomUUID();
    boolean tls = sslMode.equals("trust");
    Map<String, String> options = sslMode.equals("ABSENT") ? Map.of() : Map.of("sslMode", sslMode);
    ConnectionTestResult result;
    FakeMariaDbServer server =
        new FakeMariaDbServer(initialPlugin, switchPlugin, tls ? serverTls : null);
    try (server) {
      result =
          new JdbcDatabaseProvider(provider)
              .testConnection(
                  onPort(server.port(), options), ConnectionPassword.of(secret.toCharArray()));
    }

    // 선로 검사가 먼저다: 비밀번호 바이트, 그 다음 서버가 어디까지 갔는지, 마지막에 결과.
    assertThat(server.handshakesSent()).as("가짜 서버가 첫 인사를 보냈다").isPositive();
    assertThat(server.tlsHandshakes()).as("TLS 연결").isEqualTo(tls ? 1 : 0);
    assertNoSecretIn(server.received(), secret);
    if (initialPlugin.equals(NATIVE)) {
      assertThat(server.handshakeResponses()).as("native 인증 응답").isEqualTo(1);
      assertThat(server.authSwitches()).as("%s 로 인증 전환", switchPlugin).isEqualTo(1);
    } else {
      assertThat(server.handshakeResponses()).as("첫 인사의 플러그인이 막혀 인증 응답이 없다").isZero();
      assertThat(server.authSwitches()).isZero();
    }
    assertThat(server.switchResponses()).as("%s 의 응답", switchPlugin).isZero();
    assertThat(server.fullAuthRequests()).as("전체 인증 요구").isZero();
    assertThat(result.succeeded()).isFalse();
    assertThat(result.failureKind()).as("%s", result).isEqualTo(ConnectionFailureKind.UNREACHABLE);
    assertThat(result.toString()).doesNotContain(secret);
  }

  /**
   * 대조 (RA1 그대로): caching_sha2_password 를 허용하는 목록(verify-ca, verify-full 의 목록)을 trust 와 함께 드라이버에 직접
   * 주면 같은 TLS 가짜 서버가 전체 인증 요구 뒤에 평문 비밀번호(끝에 NUL)를 받는다. 위 시험의 검사가 비밀번호를 볼 수 있다는 것과, 이 목록을 검증 없는 모드에
   * 쓰면 안 된다는 것을 보인다.
   */
  @Test
  void withCachingSha2AllowedUnderTrustTheDriverSendsTheCleartextPassword() throws Exception {
    String secret = "qh-ra1-control-" + UUID.randomUUID();
    FakeMariaDbServer server = new FakeMariaDbServer(NATIVE, CACHING_SHA2, serverTls);
    try (server) {
      assertThatThrownBy(() -> connectDirectly(server.port(), "trust", secret))
          .isInstanceOf(SQLException.class);
    }

    assertThat(server.tlsHandshakes()).isEqualTo(1);
    assertThat(server.switchResponses()).as("SHA-256 스크램블").isEqualTo(1);
    assertThat(server.fullAuthRequests()).isEqualTo(1);
    assertThat(server.packetsAfterFullAuth()).as("전체 인증 요구 뒤의 패킷").isEqualTo(1);
    byte[] cleartext = (secret + "\0").getBytes(StandardCharsets.UTF_8);
    assertThat(contains(server.received(), cleartext)).as("복호화한 바이트에 평문 비밀번호").isTrue();
  }

  /**
   * 두 번째 대조: TLS 가 없으면(disable) 같은 목록이어도 전체 인증 요구 뒤에 드라이버는 RSA 공개 키가 없어(allowPublicKeyRetrieval 꺼짐,
   * 키 파일 없음) 아무것도 보내지 않고 끝난다. disable 에서는 원래 평문이 나가지 않았다는 것을 보인다 (그래도 목록은 trust 와 같게 막는다).
   */
  @Test
  void withCachingSha2AllowedWithoutTlsTheFullAuthenticationStopsWithoutThePassword()
      throws Exception {
    String secret = "qh-ra1-rsa-" + UUID.randomUUID();
    FakeMariaDbServer server = new FakeMariaDbServer(NATIVE, CACHING_SHA2, null);
    try (server) {
      assertThatThrownBy(() -> connectDirectly(server.port(), "disable", secret))
          .isInstanceOfSatisfying(
              SQLException.class,
              failure -> assertThat(failure.getMessage()).contains("RSA public key"));
    }

    assertThat(server.switchResponses()).isEqualTo(1);
    assertThat(server.fullAuthRequests()).isEqualTo(1);
    assertThat(server.packetsAfterFullAuth()).isZero();
    assertNoSecretIn(server.received(), secret);
  }

  /**
   * 대조 (P1-10, 리뷰 C2-R2): mysql_clear_password 를 허용하는 목록(verify-ca, verify-full 의 목록)을 trust 와 함께
   * 드라이버에 직접 주면 같은 TLS 가짜 서버가 비밀번호를 받는다. 첫 인사의 기본 플러그인이면 인증 응답에 이미 비밀번호가 있고, 인증 전환이면 그 응답이 평문
   * 비밀번호(끝에 NUL)다. 위 시험의 mysql_clear_password 행의 검사가 비밀번호를 볼 수 있다는 것을 보인다.
   */
  @ParameterizedTest(name = "첫 인사 {0}")
  @ValueSource(strings = {CLEAR_PASSWORD, NATIVE})
  void withClearPasswordAllowedUnderTrustTheDriverSendsThePassword(String initialPlugin)
      throws Exception {
    String secret = "qh-c2r2-control-" + UUID.randomUUID();
    FakeMariaDbServer server = new FakeMariaDbServer(initialPlugin, CLEAR_PASSWORD, serverTls);
    try (server) {
      assertThatThrownBy(() -> connectDirectly(server.port(), "trust", secret))
          .isInstanceOf(SQLException.class);
    }

    byte[] password = secret.getBytes(StandardCharsets.UTF_8);
    assertThat(server.tlsHandshakes()).isEqualTo(1);
    assertThat(server.handshakeResponses()).isEqualTo(1);
    assertThat(contains(server.handshakeResponse(), password))
        .as("인증 응답의 비밀번호")
        .isEqualTo(initialPlugin.equals(CLEAR_PASSWORD));
    assertThat(server.authSwitches()).isEqualTo(1);
    assertThat(server.switchResponses()).as("mysql_clear_password 의 응답").isEqualTo(1);
    assertThat(server.fullAuthRequests()).isZero();
    byte[] cleartext = (secret + "\0").getBytes(StandardCharsets.UTF_8);
    assertThat(contains(server.received(), cleartext)).as("복호화한 바이트에 평문 비밀번호").isTrue();
  }

  /** Provider 를 거치지 않고 드라이버에 caching_sha2_password 를 허용하는 목록(verify-ca 이상의 목록)으로 직접 접속한다. */
  private static void connectDirectly(int port, String sslMode, String secret) throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", "reader");
    properties.setProperty("password", secret);
    properties.setProperty("sslMode", sslMode);
    properties.setProperty("restrictedAuth", MariaDbJdbcProvider.RESTRICTED_AUTH_VERIFIED);
    properties.setProperty("connectTimeout", "5000");
    properties.setProperty("socketTimeout", "5000");
    properties.setProperty("allowLocalInfile", "false");
    properties.setProperty("permitRedirect", "false");
    new org.mariadb.jdbc.Driver()
        .connect("jdbc:mariadb://127.0.0.1:" + port + "/app_db", properties)
        .close();
  }

  private static ConnectionSettings onPort(int port, Map<String, String> options) {
    return new ConnectionSettings(
        DatabaseType.MARIADB,
        "127.0.0.1",
        port,
        "app_db",
        "reader",
        Duration.ofSeconds(5),
        1,
        options);
  }

  private static void assertNoSecretIn(byte[] received, String secret) {
    assertThat(contains(received, secret.getBytes(StandardCharsets.UTF_8)))
        .as("가짜 서버가 받은 바이트 (16진수 %s)", HexFormat.of().formatHex(received))
        .isFalse();
  }

  private static boolean contains(byte[] haystack, byte[] needle) {
    outer:
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return true;
    }
    return false;
  }

  private static void keytool(String storePassword, String... arguments)
      throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(arguments));
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("QH_TEST_STOREPASS", storePassword);
    Process process = builder.start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("keytool 이 끝났다").isTrue();
    assertThat(process.exitValue()).as("keytool %s: %s", arguments[0], output).isZero();
  }

  /**
   * MariaDB 클라이언트/서버 프로토콜의 인증 단계만 흉내 내는 로컬 서버. 연결마다 첫 인사(protocol 10, 기본 플러그인은 생성자의 값, TLS 서버면
   * CLIENT_SSL)를 보내고, TLS 서버면 SSLRequest 뒤에 TLS 로 바꾼다. 인증 응답을 받으면 생성자의 전환 플러그인으로 인증 전환을 보낸다. 전환
   * 플러그인이 caching_sha2_password 이면 그 응답(스크램블)을 받은 뒤 전체 인증(0x01 0x04)을 요구하고 그 다음 패킷 하나를 받으면, 다른
   * 플러그인(mysql_clear_password)이면 그 응답을 받으면 바로 접근 거부(1045)로 끝낸다. 클라이언트가 보낸 바이트는 모두(TLS 는 복호화해서) 남기고,
   * 인증 응답은 따로도 남긴다.
   */
  private static final class FakeMariaDbServer implements AutoCloseable {
    private static final long CLIENT_CONNECT_WITH_DB = 8;
    private static final long CLIENT_PROTOCOL_41 = 512;
    private static final long CLIENT_SSL = 2048;
    private static final long CLIENT_TRANSACTIONS = 8192;
    private static final long CLIENT_SECURE_CONNECTION = 32768;
    private static final long CLIENT_MULTI_RESULTS = 1L << 17;
    private static final long CLIENT_PLUGIN_AUTH = 1L << 19;
    private static final int UTF8MB4_GENERAL_CI = 45;

    private final String initialPlugin;
    private final String switchPlugin;
    private final SSLContext tls;
    private final ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private volatile byte[] handshakeResponse = new byte[0];
    private final AtomicInteger handshakesSent = new AtomicInteger();
    private final AtomicInteger tlsHandshakes = new AtomicInteger();
    private final AtomicInteger handshakeResponses = new AtomicInteger();
    private final AtomicInteger authSwitches = new AtomicInteger();
    private final AtomicInteger switchResponses = new AtomicInteger();
    private final AtomicInteger fullAuthRequests = new AtomicInteger();
    private final AtomicInteger packetsAfterFullAuth = new AtomicInteger();
    private final Thread acceptor = new Thread(this::serve, "fake-mariadb-auth");

    FakeMariaDbServer(String initialPlugin, String switchPlugin, SSLContext tls)
        throws IOException {
      this.initialPlugin = initialPlugin;
      this.switchPlugin = switchPlugin;
      this.tls = tls;
      acceptor.setDaemon(true);
      acceptor.start();
    }

    int port() {
      return socket.getLocalPort();
    }

    int handshakesSent() {
      return handshakesSent.get();
    }

    int tlsHandshakes() {
      return tlsHandshakes.get();
    }

    int handshakeResponses() {
      return handshakeResponses.get();
    }

    int authSwitches() {
      return authSwitches.get();
    }

    int switchResponses() {
      return switchResponses.get();
    }

    int fullAuthRequests() {
      return fullAuthRequests.get();
    }

    int packetsAfterFullAuth() {
      return packetsAfterFullAuth.get();
    }

    byte[] handshakeResponse() {
      return handshakeResponse.clone();
    }

    byte[] received() {
      synchronized (received) {
        return received.toByteArray();
      }
    }

    private void serve() {
      while (!socket.isClosed()) {
        try (Socket client = socket.accept()) {
          client.setSoTimeout(5_000);
          handle(client);
        } catch (IOException endOfConnectionOrServer) {
          // 클라이언트가 끊었거나(거부, TLS 종료) 서버가 닫혔다. 다음 연결을 기다리거나 끝난다.
        }
      }
    }

    private void handle(Socket raw) throws IOException {
      byte[] seed = "fake-seed-0123456789".getBytes(StandardCharsets.US_ASCII);
      Packets packets = new Packets(raw.getInputStream(), raw.getOutputStream());
      packets.write(0, initialHandshake(seed));
      handshakesSent.incrementAndGet();
      byte[] response = packets.read();
      if (tls != null
          && response.length == 32
          && (littleEndian(response, 0, 4) & CLIENT_SSL) != 0) {
        SSLSocket secured =
            (SSLSocket)
                tls.getSocketFactory()
                    .createSocket(raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
        secured.setUseClientMode(false);
        secured.startHandshake();
        tlsHandshakes.incrementAndGet();
        packets = packets.over(secured.getInputStream(), secured.getOutputStream());
        response = packets.read();
      }
      handshakeResponse = response;
      handshakeResponses.incrementAndGet();

      ByteArrayOutputStream authSwitch = new ByteArrayOutputStream();
      authSwitch.write(0xFE);
      authSwitch.write(switchPlugin.getBytes(StandardCharsets.US_ASCII));
      authSwitch.write(0);
      authSwitch.write(seed);
      authSwitch.write(0);
      packets.reply(authSwitch.toByteArray());
      authSwitches.incrementAndGet();
      packets.read();
      switchResponses.incrementAndGet();

      if (switchPlugin.equals(CACHING_SHA2)) {
        packets.reply(new byte[] {0x01, 0x04});
        fullAuthRequests.incrementAndGet();
        packets.read();
        packetsAfterFullAuth.incrementAndGet();
      }

      ByteArrayOutputStream denied = new ByteArrayOutputStream();
      denied.write(0xFF);
      denied.write(1045 & 0xFF);
      denied.write(1045 >> 8);
      denied.write("#28000Access denied (fake server)".getBytes(StandardCharsets.US_ASCII));
      packets.reply(denied.toByteArray());
    }

    private byte[] initialHandshake(byte[] seed) {
      long capabilities =
          CLIENT_CONNECT_WITH_DB
              | CLIENT_PROTOCOL_41
              | CLIENT_TRANSACTIONS
              | CLIENT_SECURE_CONNECTION
              | CLIENT_MULTI_RESULTS
              | CLIENT_PLUGIN_AUTH
              | (tls != null ? CLIENT_SSL : 0);
      ByteArrayOutputStream payload = new ByteArrayOutputStream();
      payload.write(10);
      payload.writeBytes("5.5.5-10.11.99-MariaDB-fake".getBytes(StandardCharsets.US_ASCII));
      payload.write(0);
      writeLittleEndian(payload, 7, 4);
      payload.write(seed, 0, 8);
      payload.write(0);
      writeLittleEndian(payload, capabilities & 0xFFFF, 2);
      payload.write(UTF8MB4_GENERAL_CI);
      writeLittleEndian(payload, 2, 2);
      writeLittleEndian(payload, capabilities >>> 16, 2);
      payload.write(seed.length + 1);
      payload.writeBytes(new byte[6]);
      writeLittleEndian(payload, 0, 4);
      payload.write(seed, 8, seed.length - 8);
      payload.write(0);
      payload.writeBytes(initialPlugin.getBytes(StandardCharsets.US_ASCII));
      payload.write(0);
      return payload.toByteArray();
    }

    private static void writeLittleEndian(ByteArrayOutputStream out, long value, int bytes) {
      for (int i = 0; i < bytes; i++) {
        out.write((int) (value >>> (8 * i)) & 0xFF);
      }
    }

    private static long littleEndian(byte[] data, int offset, int bytes) {
      long value = 0;
      for (int i = 0; i < bytes; i++) {
        value |= (data[offset + i] & 0xFFL) << (8 * i);
      }
      return value;
    }

    @Override
    public void close() throws IOException {
      socket.close();
      try {
        acceptor.join(10_000);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("가짜 서버 스레드를 기다리다 끊겼다", interrupted);
      }
      assertThat(acceptor.isAlive()).as("가짜 서버 스레드가 끝났다").isFalse();
    }

    /** 패킷(3 바이트 길이, 1 바이트 순서 번호, 본문) 읽기와 쓰기. 읽은 바이트는 모두 received 에 남긴다. */
    private final class Packets {
      private final InputStream in;
      private final OutputStream out;
      private int sequence;

      Packets(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
      }

      /** 같은 순서 번호를 이어 쓰는, 다른 스트림(TLS)의 패킷 입출력. */
      Packets over(InputStream otherIn, OutputStream otherOut) {
        Packets next = new Packets(otherIn, otherOut);
        next.sequence = sequence;
        return next;
      }

      byte[] read() throws IOException {
        byte[] header = readFully(4);
        int length = (int) littleEndian(header, 0, 3);
        sequence = header[3] & 0xFF;
        return readFully(length);
      }

      void write(int sequenceId, byte[] payload) throws IOException {
        sequence = sequenceId;
        out.write(payload.length & 0xFF);
        out.write((payload.length >> 8) & 0xFF);
        out.write((payload.length >> 16) & 0xFF);
        out.write(sequenceId & 0xFF);
        out.write(payload);
        out.flush();
      }

      /** 마지막으로 읽은 패킷의 다음 순서 번호로 쓴다. */
      void reply(byte[] payload) throws IOException {
        write(sequence + 1, payload);
      }

      private byte[] readFully(int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
          int count = in.read(data, offset, length - offset);
          if (count < 0) {
            throw new EOFException("클라이언트가 끊었다");
          }
          synchronized (received) {
            received.write(data, offset, count);
          }
          offset += count;
        }
        return data;
      }
    }
  }
}
