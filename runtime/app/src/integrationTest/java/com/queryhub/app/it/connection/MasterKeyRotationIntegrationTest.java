package com.queryhub.app.it.connection;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.app.it.support.IntegrationHttp;
import com.queryhub.app.it.support.IntegrationSqlite;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P1-08c AC11: 실행 JAR(runtime/app/build/libs/queryhub-runtime.jar)을 자식 프로세스로 띄워 키 교체를 본다. Docker 를
 * 쓰지 않는다.
 *
 * <ul>
 *   <li>QUERYHUB_MASTER_KEY=P 로 띄워 관리 API 로 접속 정보 하나를 만든다(저장 값은 P 의 키 ID). 그 데이터 디렉터리를
 *       QUERYHUB_MASTER_KEY=N, QUERYHUB_MASTER_KEY_PREVIOUS=P 로 다시 띄우면, 저장 값은 N 의 키 ID
 *       이고(IntegrationSqlite 로 읽는다) 표준 출력에는 포트를 열기 전의 수 줄이 있다.
 *   <li>이전 키를 명령행 속성으로 넘기면 포트를 열기 전에 0 이 아닌 코드로 끝난다.
 *   <li>모든 출력에는 두 키, 관리자 토큰, 비밀번호, 저장 값이 없다.
 * </ul>
 *
 * <p>키는 통합 테스트 전용 고정 키다(IntegrationHttp.MASTER_KEY 와 아래 PREVIOUS_KEY, NOT A SECRET). 물려받은
 * QUERYHUB_*, SPRING_* 는 지운다. 접속 정보의 호스트는 문서용 주소이고 이 시험은 접속하지 않는다.
 */
class MasterKeyRotationIntegrationTest {

  private static final String BOOT_JAR_PROPERTY = "queryhub.it.boot-jar";

  private static final Duration HEALTHY_WITHIN = Duration.ofSeconds(60);

  private static final String CURRENT_KEY = IntegrationHttp.MASTER_KEY;

  /** 통합 테스트 전용 이전 키(64 자리 16진수). NOT A SECRET: 고정 픽스처이고 운영에서 쓰지 않는다. */
  private static final String PREVIOUS_KEY =
      "b0a1c2d3e4f5061728394a5b6c7d8e9fb0a1c2d3e4f5061728394a5b6c7d8e9f";

  private static final String REENCRYPTION = "저장된 접속 비밀번호 재암호화";
  private static final String REPORT = "저장된 접속 비밀번호의 키 보고";
  private static final String PORT_OPENED = "Tomcat started on port";

  private static Path bootJar;

  @TempDir private Path workDir;

  @BeforeAll
  static void findBootJar() throws Exception {
    String path = System.getProperty(BOOT_JAR_PROPERTY);
    assertThat(path).as("Gradle 이 %s 를 넘겨야 한다", BOOT_JAR_PROPERTY).isNotBlank();
    bootJar = Path.of(path);
    assertThat(bootJar).as("bootJar 산출물").isRegularFile();
    IntegrationSqlite.loadNativeOnce();
  }

  @Test
  void aStartWithThePreviousKeyMovesAPreviousKeyRowToTheCurrentKeyBeforeThePortOpens()
      throws Exception {
    Path dataDir = workDir.resolve("data");
    Path db = dataDir.resolve("queryhub.db");
    String password = "it-p8c-" + UUID.randomUUID();

    Path firstLog = workDir.resolve("under-previous.log");
    int firstPort = freeLoopbackPort();
    Process first = start(firstLog, firstPort, dataDir, PREVIOUS_KEY, null);
    String id;
    try {
      awaitHealthy(first, firstPort, firstLog);
      HttpResponse<String> created =
          IntegrationHttp.adminPost(
              firstPort, "/admin/api/v1/connections", IntegrationHttp.toJson(body(password)));
      assertThat(created.statusCode()).as("body=%s", created.body()).isEqualTo(201);
      id = IntegrationHttp.json(created).path("data").path("id").stringValue();
      assertThat(id).isNotBlank();
    } finally {
      stop(first);
    }
    Map<String, Object> seeded = storedRow(db, id);
    String seededValue = (String) seeded.get("encrypted_password");
    assertThat(seededValue).startsWith("qh1." + kid(PREVIOUS_KEY) + ".");

    Path rotatedLog = workDir.resolve("rotated.log");
    int rotatedPort = freeLoopbackPort();
    Process rotated = start(rotatedLog, rotatedPort, dataDir, CURRENT_KEY, PREVIOUS_KEY);
    Map<String, Object> after;
    try {
      awaitHealthy(rotated, rotatedPort, rotatedLog);
      after = storedRow(db, id);
      HttpResponse<String> read =
          IntegrationHttp.adminGet(rotatedPort, "/admin/api/v1/connections/" + id);
      assertThat(read.statusCode()).as("body=%s", read.body()).isEqualTo(200);
    } finally {
      stop(rotated);
    }

    String afterValue = (String) after.get("encrypted_password");
    assertThat(afterValue).as("현재 키(N)의 키 ID").startsWith("qh1." + kid(CURRENT_KEY) + ".");
    assertThat(((Number) after.get("row_version")).longValue())
        .isEqualTo(((Number) seeded.get("row_version")).longValue() + 1);
    assertThat(after.get("updated_at")).isEqualTo(seeded.get("updated_at"));

    String output = read(rotatedLog);
    List<String> lines = output.lines().filter(line -> line.contains(REENCRYPTION)).toList();
    assertThat(lines).as("수 줄은 하나다").hasSize(1);
    assertThat(lines.get(0))
        .contains(" INFO ")
        .contains(
            REENCRYPTION
                + " (현재 키 ID "
                + kid(CURRENT_KEY)
                + ", 이전 키 ID "
                + kid(PREVIOUS_KEY)
                + "): 전체 1, 대상 1, 다시 암호화 1, 모르는 키 0, 손상 0, 규칙 위반 0, 동시 변경으로 건너뜀 0, 저장소 실패 0");
    assertThat(output.indexOf(lines.get(0)))
        .as("포트를 열기 전")
        .isNotNegative()
        .isLessThan(output.indexOf(PORT_OPENED));
    assertThat(output).contains(REPORT + ": 전체 1, 현재 마스터 키 1, 다른 키 0 {}, 읽지 못함 0");

    for (Path log : List.of(firstLog, rotatedLog)) {
      assertThat(read(log))
          .doesNotContainIgnoringCase(CURRENT_KEY)
          .doesNotContainIgnoringCase(PREVIOUS_KEY)
          .doesNotContain(IntegrationHttp.ADMIN_TOKEN)
          .doesNotContain(password)
          .doesNotContain(seededValue)
          .doesNotContain(afterValue);
    }
    assertThat(lines.get(0)).doesNotContain(id).doesNotContain("qh1.");
  }

  @Test
  void aPreviousKeyOnTheCommandLineExitsNonZeroBeforeThePortOpens() throws Exception {
    Path log = workDir.resolve("argv-previous.log");

    Process process =
        start(
            log,
            freeLoopbackPort(),
            workDir.resolve("data"),
            CURRENT_KEY,
            null,
            "--queryhub.master-key-previous=" + PREVIOUS_KEY);
    try {
      assertThat(process.waitFor(HEALTHY_WITHIN.toSeconds(), TimeUnit.SECONDS))
          .as("기동 실패로 스스로 끝나야 한다")
          .isTrue();
      assertThat(process.exitValue()).isNotZero();
    } finally {
      stop(process);
    }
    String output = read(log);
    assertThat(output).as("웹 서버가 포트를 열지 않았다").doesNotContain(PORT_OPENED);
    assertThat(output).contains("queryhub.master-key-previous").contains("명령행 인자");
    assertThat(output)
        .doesNotContainIgnoringCase(PREVIOUS_KEY)
        .doesNotContainIgnoringCase(CURRENT_KEY)
        .doesNotContain(IntegrationHttp.ADMIN_TOKEN);
  }

  // ---- 도우미 ----

  private static Map<String, Object> body(String password) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", "rotation-it");
    body.put("type", "POSTGRESQL");
    // RFC 5737 TEST-NET-1: 이 시험은 접속하지 않는다.
    body.put("host", "192.0.2.1");
    body.put("port", 5432);
    body.put("databaseName", "qh_app");
    body.put("username", "qh_reader");
    body.put("connectTimeoutSeconds", 2);
    body.put("maxPoolSize", 2);
    body.put("options", Map.of());
    body.put("enabled", true);
    body.put("password", password);
    return body;
  }

  private static Map<String, Object> storedRow(Path db, String id) throws Exception {
    List<Map<String, Object>> rows =
        IntegrationSqlite.rows(
            db,
            "SELECT encrypted_password, row_version, updated_at FROM database_connection"
                + " WHERE connection_id = ?",
            id);
    assertThat(rows).hasSize(1);
    return rows.get(0);
  }

  private static String kid(String hex) {
    return new MasterKey(HexFormat.of().parseHex(hex)).kid();
  }

  private Process start(
      Path log,
      int port,
      Path dataDir,
      String masterKey,
      @Nullable String previousKey,
      String... extraArgs)
      throws IOException {
    List<String> command = new ArrayList<>(List.of(javaExecutable()));
    command.addAll(List.of("-jar", bootJar.toString(), "--server.port=" + port));
    command.addAll(List.of(extraArgs));
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(workDir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    Map<String, String> env = builder.environment();
    env.keySet().removeIf(name -> name.startsWith("QUERYHUB_") || name.startsWith("SPRING_"));
    env.put("QUERYHUB_DATA_DIR", dataDir.toString());
    env.put("QUERYHUB_ADMIN_TOKEN", IntegrationHttp.ADMIN_TOKEN);
    // 두 키 모두 자식 프로세스의 환경변수로만 넘긴다 (P1-04, ADR-013, P1-08c).
    env.put("QUERYHUB_MASTER_KEY", masterKey);
    if (previousKey != null) {
      env.put("QUERYHUB_MASTER_KEY_PREVIOUS", previousKey);
    }
    return builder.start();
  }

  /** /actuator/health 가 200 이 될 때까지 기다린다. 프로세스가 먼저 끝나거나 시간이 지나면 출력과 함께 실패한다. */
  private static void awaitHealthy(Process process, int port, Path log) throws Exception {
    Instant deadline = Instant.now().plus(HEALTHY_WITHIN);
    while (Instant.now().isBefore(deadline)) {
      if (!process.isAlive()) {
        throw new AssertionError("실행 JAR 이 끝났다 (exit " + process.exitValue() + "):\n" + read(log));
      }
      try {
        if (IntegrationHttp.get(port, "/actuator/health").statusCode() == 200) {
          return;
        }
      } catch (IOException notYetListening) {
        // 아직 포트를 열지 않았다.
      }
      Thread.sleep(250);
    }
    throw new AssertionError(HEALTHY_WITHIN.toSeconds() + " 초 안에 healthy 가 되지 않았다:\n" + read(log));
  }

  private static String read(Path log) throws IOException {
    return Files.readString(log, StandardCharsets.UTF_8);
  }

  private static void stop(Process process) throws InterruptedException {
    if (process.isAlive()) {
      process.destroy();
      if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
      }
    }
  }

  /** 지금 JVM 의 java 실행 파일(Gradle toolchain 의 Java 17, ADR-025). */
  private static String javaExecutable() {
    return ProcessHandle.current()
        .info()
        .command()
        .orElseGet(() -> Path.of(System.getProperty("java.home"), "bin", "java").toString());
  }

  private static int freeLoopbackPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }
}
