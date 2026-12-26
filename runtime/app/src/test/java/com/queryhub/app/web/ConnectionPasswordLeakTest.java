package com.queryhub.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.LocalHttp;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggerConfiguration;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * P1-09 AC4 (Queen 이 고친 것)과 P108-2: 실제 런타임(임시 데이터 디렉터리의 SQLite 저장소, 실제 Tomcat, 실제 AES-GCM 암호기, 실제
 * PostgreSQL Provider 로 닫힌 루프백 포트에 접속 시험)에서 연결 API 로 보낸 평문 비밀번호가 출력(모든 로그), 응답, 저장소 파일 바이트
 * (queryhub.db, -wal, -shm) 어디에도 없다.
 *
 * <ul>
 *   <li>{@link #TRACE_LOGGERS} 를 TRACE 로 켜고 만들기, 새 비밀번호로 고치기, 접속 시험, 낡은 버전, 같은 이름, 깨진 JSON, 타입이 틀린
 *       본문, 값이 틀린 본문을 보낸다. 요청마다 새 비밀번호 표지({@link #MARK} + 이름 + UUID)를 쓴다.
 *   <li>Tomcat 의 소켓 계층({@link #RAW_SOCKET_LOGGERS})은 단언 집합 밖이다. {@code
 *       org.apache.coyote.http11.Http11InputBuffer} 가 TRACE 에서 읽은 원시 요청 버퍼를 남기고(tomcat-embed-core
 *       11.0.27 에서는 DEBUG 가 아니라 TRACE), 앱 코드는 그것을 막을 수 없다. 그 동작은 {@code residualRiskTomcatCoyote*}
 *       두 테스트가 따로 기록한다. 실제 비밀번호를 보내는 곳에서 이 로거를 TRACE 로 켜지 말 것.
 *   <li>P108-2 (P2-06b 에서 닫음): 저장하는 암호문({@code qh1.})도 출력 어디에도 없다. 암호문을 남기던 로거({@link
 *       #BIND_VALUE_LOGGER})의 수준을 application.yml 이 고정한다. 그 고정을 걷으면 암호문이 나온다는 것은 {@link
 *       #theCiphertextIsLoggedOnlyWhenTheBindValueLoggerItselfIsSetToTrace} 가 본다. 평문은 어느 경우에도 없다.
 * </ul>
 *
 * <p>업무 DB 에 접속하지 않는다. 키와 토큰은 테스트 전용 고정 값이고 비밀번호 표지는 실행마다 새로 만든다.
 */
@ExtendWith(OutputCaptureExtension.class)
class ConnectionPasswordLeakTest {

  private static final String CONNECTIONS = "/admin/api/v1/connections";

  /** 단언하는 시험의 비밀번호 표지 앞부분. 출력, 응답, 저장소 파일에 한 번도 나오면 안 된다. */
  private static final String MARK = "QhPwLeak";

  /** Tomcat coyote 관찰용 표지 앞부분. 저장소 파일에는 나오면 안 된다. */
  private static final String COYOTE_MARK = "QhCoyoteProbe";

  /** 단언하는 TRACE 집합: 앱, Spring(web, http, jdbc 포함), Catalina. */
  static final List<String> TRACE_LOGGERS =
      List.of(
          "com.queryhub",
          "org.springframework",
          "org.springframework.web",
          "org.springframework.http",
          "org.springframework.jdbc",
          "org.springframework.jdbc.core",
          "org.apache.catalina");

  /** 묶는 값을 TRACE 로 남기는 Spring JDBC 로거. application.yml 이 WARN 으로 고정한다 (P108-2). */
  static final String BIND_VALUE_LOGGER = "org.springframework.jdbc.core.StatementCreatorUtils";

  private static final String BIND_VALUE_RECORD = "Setting SQL statement parameter value";

  /** 단언 집합 밖: Tomcat 의 소켓·프로토콜 계층. 이 시험에서는 기본 수준 그대로 둔다. */
  static final List<String> RAW_SOCKET_LOGGERS = List.of("org.apache.coyote", "org.apache.tomcat");

  /** 원시 요청 버퍼를 TRACE 로 남기는 Tomcat 로거 (tomcat-embed-core 11.0.27). */
  static final String COYOTE_INPUT_BUFFER = "org.apache.coyote.http11.Http11InputBuffer";

  /**
   * Logback 이 줄여 찍는 org.apache.catalina.authenticator.AuthenticatorBase. 관리자 체인의 요청마다 DEBUG 를 남긴다.
   */
  static final String CATALINA_AUTHENTICATOR = "o.a.c.authenticator.AuthenticatorBase";

  /** 로그 기록의 첫 줄(Spring Boot 기본 콘솔 형식의 시각). 여러 줄 메시지를 한 기록으로 묶는 데 쓴다. */
  private static final Pattern RECORD_START =
      Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir static Path tmp;

  private static ConfigurableApplicationContext context;
  private static LocalHttp http;
  private static int closedPort;
  private static Path dataDir;

  @BeforeAll
  static void startRuntime() throws Exception {
    TestSqlite.loadNativeOnce();
    closedPort = closedLoopbackPort();
    dataDir = tmp.resolve("data");
    context =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
            .initializers(TestComponentScanExclusion::register)
            .run("--server.address=127.0.0.1", "--server.port=0", "--queryhub.data-dir=" + dataDir);
    http = new LocalHttp(((WebServerApplicationContext) context).getWebServer().getPort());
  }

  @AfterAll
  static void stopRuntime() {
    if (context != null) {
      context.close();
    }
  }

  @Test
  void plaintextPasswordsNeverReachTheTraceOutputTheResponsesOrTheStoreFiles(CapturedOutput output)
      throws IOException {
    LoggingSystem logging = context.getBean(LoggingSystem.class);
    for (String logger : RAW_SOCKET_LOGGERS) {
      assertThat(effectiveLevel(logging, logger))
          .as("%s 는 단언 집합 밖이므로 DEBUG 보다 높아야 한다", logger)
          .isGreaterThan(LogLevel.DEBUG);
    }
    List<String> plaintexts = new ArrayList<>();
    Map<String, HttpResponse<String>> responses = new LinkedHashMap<>();
    String name = "leak-" + UUID.randomUUID();
    String id;
    String createCiphertext;
    String updateCiphertext;
    Map<String, @Nullable LogLevel> previous = setLevels(logging, TRACE_LOGGERS, LogLevel.TRACE);
    try {
      HttpResponse<String> created =
          send(responses, "create", "POST", CONNECTIONS, body(name, marker(plaintexts, "Create")));
      assertThat(created.statusCode()).as("만들기, body=%s", created.body()).isEqualTo(201);
      id = LocalHttp.json(created).path("data").path("id").stringValue();
      String path = CONNECTIONS + "/" + id;
      createCiphertext = ciphertext(id);

      Map<String, Object> update = body(name, marker(plaintexts, "Update"));
      update.put("version", 1);
      assertThat(send(responses, "update", "PUT", path, update).statusCode()).isEqualTo(200);
      updateCiphertext = ciphertext(id);

      // 접속 시험은 저장된 암호문을 풀어 Provider 에 넘긴다(닫힌 포트라 UNREACHABLE).
      assertThat(send(responses, "test", "POST", path + "/test", null).statusCode()).isEqualTo(200);

      Map<String, Object> stale = body(name, marker(plaintexts, "Stale"));
      stale.put("version", 1);
      assertThat(send(responses, "stale", "PUT", path, stale).statusCode()).isEqualTo(409);
      assertThat(
              send(
                      responses,
                      "duplicate",
                      "POST",
                      CONNECTIONS,
                      body(name, marker(plaintexts, "Dup")))
                  .statusCode())
          .isEqualTo(409);

      // 깨진 JSON (POST, PUT)
      String malformedPost =
          "{\"name\":\"" + name + "-m\",\"password\":\"" + marker(plaintexts, "MalPost") + "\",";
      assertThat(
              sendRaw(responses, "malformedPost", "POST", CONNECTIONS, malformedPost).statusCode())
          .isEqualTo(400);
      String malformedPut =
          "{\"version\":2,\"password\":\"" + marker(plaintexts, "MalPut") + "\" \"port\":1}";
      assertThat(sendRaw(responses, "malformedPut", "PUT", path, malformedPut).statusCode())
          .isEqualTo(400);

      // 타입이 틀린 본문 (비밀번호는 올바른 문자열)
      Map<String, Object> wrongTypePost = body(name + "-t", marker(plaintexts, "TypePost"));
      wrongTypePost.put("port", "not-a-port");
      assertThat(send(responses, "wrongTypePost", "POST", CONNECTIONS, wrongTypePost).statusCode())
          .isEqualTo(400);
      Map<String, Object> wrongTypePut = body(name, marker(plaintexts, "TypePut"));
      wrongTypePut.put("version", 2);
      wrongTypePut.put("enabled", "yes");
      assertThat(send(responses, "wrongTypePut", "PUT", path, wrongTypePut).statusCode())
          .isEqualTo(400);

      // 값이 틀린 본문: 해석은 되지만 규칙에 어긋난다
      Map<String, Object> blankHost = body(name + "-h", marker(plaintexts, "BlankHost"));
      blankHost.put("host", " ");
      assertThat(send(responses, "blankHost", "POST", CONNECTIONS, blankHost).statusCode())
          .isEqualTo(400);
      Map<String, Object> jdbcUrl = body(name + "-u", marker(plaintexts, "JdbcUrl"));
      jdbcUrl.put("jdbcUrl", "jdbc:postgresql://127.0.0.1/x?password=" + marker(plaintexts, "Url"));
      assertThat(send(responses, "jdbcUrl", "POST", CONNECTIONS, jdbcUrl).statusCode())
          .isEqualTo(400);
    } finally {
      previous.forEach(logging::setLogLevel);
    }

    String all = output.getAll();
    assertThat(all).as("TRACE 가 켜져 있었다").contains(" TRACE ");
    assertThat(all).as("Spring JDBC 의 SQL 로그가 잡혔다").contains("Executing prepared SQL");
    assertThat(all).as("Spring JDBC 의 바인드 값 TRACE 는 고정되어 있다").doesNotContain(BIND_VALUE_RECORD);
    // 줄인 이름 o.a.c 는 org.apache.coyote 와도 겹치므로 Catalina 의 특정 클래스 기록을 본다 (RB7).
    assertThat(recordsContaining(all, CATALINA_AUTHENTICATOR))
        .as("Catalina(org.apache.catalina.authenticator.AuthenticatorBase)의 TRACE·DEBUG 가 잡혔다")
        .isNotEmpty()
        .allMatch(record -> record.contains(" DEBUG ") || record.contains(" TRACE "));
    assertThat(plaintexts).hasSize(11);
    for (String plaintext : plaintexts) {
      assertThat(all).as("출력").doesNotContain(plaintext);
    }
    assertThat(all).as("출력").doesNotContain(MARK);

    responses.forEach(
        (label, response) -> {
          assertThat(response.body()).as("응답 본문 (%s)", label).doesNotContain(MARK);
          assertThat(response.headers().map().toString())
              .as("응답 헤더 (%s)", label)
              .doesNotContain(MARK);
        });

    String store = storeBytes();
    assertThat(store).as("저장소 파일 바이트를 실제로 읽었다(마지막 암호문)").contains(updateCiphertext);
    assertThat(store).as("저장소 파일 바이트").doesNotContain(MARK).doesNotContain(COYOTE_MARK);

    // P108-2: 저장한 암호문도 출력에 없다.
    assertThat(createCiphertext).startsWith("qh1.");
    assertThat(updateCiphertext).startsWith("qh1.").isNotEqualTo(createCiphertext);
    assertThat(all).as("출력").doesNotContain("qh1.");
  }

  /**
   * P108-2 의 대조: 그 로거의 이름을 적어 TRACE 로 낮추면 만들기와 고치기의 암호문이 출력에 나온다. 그래서 위의 시험은 고정이 없어지면 실패한다. 다른 로거는
   * 이때도 암호문을 남기지 않고, 평문은 없다.
   */
  @Test
  void theCiphertextIsLoggedOnlyWhenTheBindValueLoggerItselfIsSetToTrace(CapturedOutput output) {
    LoggingSystem logging = context.getBean(LoggingSystem.class);
    assertThat(effectiveLevel(logging, BIND_VALUE_LOGGER))
        .as("application.yml 의 고정")
        .isEqualTo(LogLevel.WARN);
    List<String> loggers = new ArrayList<>(TRACE_LOGGERS);
    loggers.add(BIND_VALUE_LOGGER);
    List<String> plaintexts = new ArrayList<>();
    Map<String, HttpResponse<String>> responses = new LinkedHashMap<>();
    String name = "bind-" + UUID.randomUUID();
    String createCiphertext;
    String updateCiphertext;
    Map<String, @Nullable LogLevel> previous = setLevels(logging, loggers, LogLevel.TRACE);
    try {
      HttpResponse<String> created =
          send(responses, "create", "POST", CONNECTIONS, body(name, marker(plaintexts, "Bind")));
      assertThat(created.statusCode()).as("만들기, body=%s", created.body()).isEqualTo(201);
      String id = LocalHttp.json(created).path("data").path("id").stringValue();
      createCiphertext = ciphertext(id);
      Map<String, Object> update = body(name, marker(plaintexts, "Rebind"));
      update.put("version", 1);
      assertThat(send(responses, "update", "PUT", CONNECTIONS + "/" + id, update).statusCode())
          .isEqualTo(200);
      updateCiphertext = ciphertext(id);
    } finally {
      previous.forEach(logging::setLogLevel);
    }

    String all = output.getAll();
    for (String ciphertext : List.of(createCiphertext, updateCiphertext)) {
      assertThat(recordsContaining(all, ciphertext)).as("저장한 암호문").isNotEmpty();
    }
    assertThat(recordsContaining(all, "qh1."))
        .as("암호문을 남기는 로거는 하나뿐이다")
        .allSatisfy(
            record ->
                assertThat(record)
                    .contains(" TRACE ", "o.s.jdbc.core.StatementCreatorUtils", BIND_VALUE_RECORD));
    assertThat(plaintexts)
        .hasSize(2)
        .allSatisfy(plaintext -> assertThat(all).as("출력").doesNotContain(plaintext));
    assertThat(effectiveLevel(logging, BIND_VALUE_LOGGER)).as("되돌린 수준").isEqualTo(LogLevel.WARN);
  }

  /**
   * 잔여 위험 기록 (D5 문서용, 단언 집합 밖) 1/2: {@code org.apache.coyote} 를 DEBUG 로 켜도 원시 요청 버퍼는 출력에 나오지 않는다.
   * tomcat-embed-core 11.0.27 의 {@value #COYOTE_INPUT_BUFFER} 는 그 로그를 DEBUG 가 아니라 TRACE 로
   * 남긴다({@link #residualRiskTomcatCoyoteTraceLogsTheRawRequestBody}). Tomcat 을 올리면 다시 확인한다.
   */
  @Test
  void residualRiskTomcatCoyoteDebugDoesNotLogTheRawRequestBody(CapturedOutput output)
      throws IOException {
    String probe = coyoteProbe(LogLevel.DEBUG);

    assertThat(recordsContaining(output.getAll(), probe))
        .as("coyote DEBUG 에서는 원시 요청 본문이 출력에 없다 (관찰한 동작, Tomcat 11.0.27)")
        .isEmpty();
    assertThat(storeBytes()).as("저장소에는 평문이 없다").doesNotContain(probe);
  }

  /**
   * 잔여 위험 기록 (D5 문서용, 단언 집합 밖) 2/2: {@code org.apache.coyote} 를 TRACE 로 켜면 {@value
   * #COYOTE_INPUT_BUFFER} 가 소켓에서 읽은 원시 요청 버퍼를 {@code Received [...]} 로 남긴다(ISO-8859-1 로 읽은 바이트
   * 그대로). 요청 줄, 헤더(Authorization 의 관리자 토큰 포함)와 본문(평문 비밀번호)이 들어간다. Tomcat 은 JULI {@code trace}(JUL
   * FINER)로 남기므로 Logback 수준을 TRACE 로 켜야 나오고, jul-to-slf4j 가 FINER 를 DEBUG 로 옮기므로 출력 줄의 수준 표시는 DEBUG
   * 다. 요청을 앱에 넘기기 전의 Tomcat 계층이라 앱 코드는 이것을 막을 수 없다. 실제 비밀번호나 토큰을 보내는 곳에서 이 로거({@code
   * org.apache.coyote}, {@code org.apache.coyote.http11})를 TRACE 로 켜지 말 것. 저장소에는 여전히 평문이 없다.
   */
  @Test
  void residualRiskTomcatCoyoteTraceLogsTheRawRequestBody(CapturedOutput output)
      throws IOException {
    String probe = coyoteProbe(LogLevel.TRACE);

    assertThat(recordsContaining(output.getAll(), probe))
        .as("coyote TRACE 에서는 원시 요청 본문이 출력에 나온다 (관찰한 동작, Tomcat 11.0.27)")
        .isNotEmpty()
        .allSatisfy(
            record ->
                assertThat(record)
                    .contains(" DEBUG ")
                    .contains("o.a.coyote.http11.Http11InputBuffer")
                    .contains("Received [")
                    .contains("\"password\":\"" + probe + "\""));
    assertThat(storeBytes()).as("저장소에는 평문이 없다").doesNotContain(probe);
  }

  /** org.apache.coyote 를 level 로 켜고 새 표지를 비밀번호로 만들기 요청 하나를 보낸 뒤 수준을 되돌린다. */
  private static String coyoteProbe(LogLevel level) {
    LoggingSystem logging = context.getBean(LoggingSystem.class);
    String probe = COYOTE_MARK + level + UUID.randomUUID().toString().replace("-", "");
    Map<String, HttpResponse<String>> responses = new LinkedHashMap<>();
    Map<String, @Nullable LogLevel> previous =
        setLevels(logging, List.of("org.apache.coyote"), level);
    try {
      HttpResponse<String> created =
          send(
              responses, "create", "POST", CONNECTIONS, body("coyote-" + UUID.randomUUID(), probe));
      assertThat(created.statusCode()).as("body=%s", created.body()).isEqualTo(201);
      assertThat(created.body()).doesNotContain(probe);
    } finally {
      previous.forEach(logging::setLogLevel);
    }
    return probe;
  }

  // ---- 요청 ----

  private static String marker(List<String> plaintexts, String label) {
    String marker = MARK + label + UUID.randomUUID().toString().replace("-", "");
    plaintexts.add(marker);
    return marker;
  }

  private static HttpResponse<String> send(
      Map<String, HttpResponse<String>> responses,
      String label,
      String method,
      String path,
      @Nullable Map<String, Object> body) {
    if (body == null) {
      HttpResponse<String> response =
          http.send(
              http.adminRequest(path).method(method, HttpRequest.BodyPublishers.noBody()).build());
      responses.put(label, response);
      return response;
    }
    return sendRaw(responses, label, method, path, JSON.writeValueAsString(body));
  }

  private static HttpResponse<String> sendRaw(
      Map<String, HttpResponse<String>> responses,
      String label,
      String method,
      String path,
      String json) {
    HttpResponse<String> response = http.adminJson(method, path, json);
    responses.put(label, response);
    return response;
  }

  private static Map<String, Object> body(String name, String password) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", name);
    body.put("type", "POSTGRESQL");
    body.put("host", "127.0.0.1");
    body.put("port", closedPort);
    body.put("databaseName", "qh_app");
    body.put("username", "qh_reader");
    body.put("connectTimeoutSeconds", 2);
    body.put("maxPoolSize", 2);
    body.put("options", Map.of("sslmode", "prefer"));
    body.put("enabled", true);
    body.put("password", password);
    return body;
  }

  // ---- 로그 ----

  private static Map<String, @Nullable LogLevel> setLevels(
      LoggingSystem logging, List<String> loggers, LogLevel level) {
    Map<String, @Nullable LogLevel> previous = new LinkedHashMap<>();
    for (String logger : loggers) {
      LoggerConfiguration configuration = logging.getLoggerConfiguration(logger);
      previous.put(logger, configuration == null ? null : configuration.getConfiguredLevel());
      logging.setLogLevel(logger, level);
    }
    return previous;
  }

  private static LogLevel effectiveLevel(LoggingSystem logging, String logger) {
    LoggerConfiguration configuration = logging.getLoggerConfiguration(logger);
    assertThat(configuration).as(logger).isNotNull();
    return configuration.getEffectiveLevel();
  }

  /** 출력을 로그 기록(시각으로 시작하는 줄과 그 뒤 이어지는 줄)으로 나누고 needle 이 든 기록만 돌려준다. */
  static List<String> recordsContaining(String output, String needle) {
    List<String> records = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    for (String line : output.split("\\R", -1)) {
      if (RECORD_START.matcher(line).find() && current.length() > 0) {
        records.add(current.toString());
        current.setLength(0);
      }
      current.append(line).append('\n');
    }
    records.add(current.toString());
    return records.stream().filter(record -> record.contains(needle)).toList();
  }

  // ---- 저장소 ----

  private static String ciphertext(String id) {
    return context
        .getBean(JdbcClient.class)
        .sql("SELECT encrypted_password FROM database_connection WHERE connection_id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  /**
   * 데이터 디렉터리의 모든 파일 바이트(ISO-8859-1 로 한 바이트 한 글자). 런타임이 떠 있는 동안 읽으므로 queryhub.db, -wal, -shm 이 모두
   * 있다.
   */
  private static String storeBytes() throws IOException {
    List<Path> files;
    try (Stream<Path> walk = Files.walk(dataDir)) {
      files = walk.filter(Files::isRegularFile).sorted().toList();
    }
    assertThat(files)
        .extracting(file -> file.getFileName().toString())
        .contains("queryhub.db", "queryhub.db-wal", "queryhub.db-shm");
    StringBuilder all = new StringBuilder();
    for (Path file : files) {
      all.append(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)).append('\n');
    }
    return all.toString();
  }

  /**
   * 방금 닫은 로컬 포트. 닫은 뒤 쓰기 전에 다른 프로세스가 같은 포트를 잡으면 UNREACHABLE 단정이 틀릴 수 있다 (RB7). 운영체제는 방금 놓은 임시 포트를
   * 곧바로 다시 나눠 주지 않으므로 드물고, 그렇게 실패하면 다시 돌리면 된다. 포트를 쥔 채로 거절하는 방법은 없다 (리슨하는 소켓은 연결을 받는다).
   */
  private static int closedLoopbackPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }
}
