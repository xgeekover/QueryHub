package com.queryhub.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.LocalHttp;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionName;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.error.ErrorCode;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * P1-09 연결 관리 API 를 실제 런타임으로 시험한다: 임시 데이터 디렉터리의 SQLite 저장소, 실제 Tomcat, 실제 관리자 토큰 체인, 실제 AES-GCM
 * 암호기와 실제 PostgreSQL Provider (닫힌 루프백 포트로 접속 시험).
 *
 * <ul>
 *   <li>AC2: 만들기 201 + Location, 목록, 읽기, 고치기(버전 + 1), 지우기 204 뒤 404, 접속 시험 200 UNREACHABLE.
 *   <li>AC3: 모든 응답의 본문과 헤더에 password·encryptedPassword 키, 시험 비밀번호(실행마다 새 UUID), 저장된 암호문, {@code
 *       qh1.} 접두사가 없다. 모든 요청이 {@link #exchange} 를 지나며 그때마다 검사한다.
 *   <li>AC5: 빠진 필드와 틀린 값은 400 INVALID_PARAMETER 와 API 필드 이름, 모르는 속성은 400 INVALID_REQUEST(field 없음),
 *       JSON 이 아닌 Content-Type 은 415. 어느 경우든 저장소의 행 수가 그대로다.
 *   <li>AC6 낡은 버전 409, AC7 비밀번호 재입력 규칙, AC8 대소문자만 다른 이름 409, AC10 규칙을 어긴 저장 행.
 *   <li>P2-06b AC17, AC18: SQL 정의가 쓰는 연결의 삭제와 종류 변경은 409 CONNECTION_IN_USE.
 *   <li>HTTP 규약: PATCH 405 + Allow, 빈 본문과 깨진 JSON 400 INVALID_REQUEST, 형식이 틀린 ID 404.
 * </ul>
 *
 * <p>런타임은 클래스마다 한 번 띄운다 (desktop, 127.0.0.1, 포트 0). 테스트마다 UUID 를 붙인 이름으로 자기 행을 만들고, 행 수는 같은 테스트 안의
 * 전후만 비교한다(테스트는 차례로 돈다). 키와 토큰은 테스트 전용 고정 값({@link TestMasterKey}, {@link TestAdminToken})이고 비밀번호는
 * 실행마다 새로 만든다. 업무 DB 에 접속하지 않는다: 접속 시험은 방금 닫은 루프백 포트로 간다.
 */
class ConnectionAdminApiTest {

  private static final String CONNECTIONS = "/admin/api/v1/connections";

  /** ConnectionResponse 의 키, 응답에 나오는 순서 그대로. */
  private static final List<String> CONNECTION_KEYS =
      List.of(
          "id",
          "name",
          "type",
          "host",
          "port",
          "databaseName",
          "username",
          "connectTimeoutSeconds",
          "maxPoolSize",
          "options",
          "enabled",
          "version",
          "createdAt",
          "updatedAt");

  /** P1-09 의 여덟 키에 P1-12c F19 의 warnings 를 더했다 (실패면 빈 배열). */
  private static final List<String> TEST_RESULT_KEYS =
      List.of(
          "succeeded",
          "outcome",
          "failureKind",
          "message",
          "productName",
          "productVersion",
          "elapsedMillis",
          "rejectedOption",
          "warnings");

  /** 응답 어디에도 나오면 안 되는 JSON 키 (대소문자 무시). */
  private static final Set<String> FORBIDDEN_KEYS = Set.of("password", "encryptedpassword");

  /** 이 실행에서 보낸 비밀번호와 저장소에서 읽은 암호문. 어느 응답에도 나오면 안 된다. */
  private static final Set<String> SECRETS = ConcurrentHashMap.newKeySet();

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir static Path tmp;

  private static ConfigurableApplicationContext context;
  private static LocalHttp http;
  private static int closedPort;
  private static int responsesChecked;

  @BeforeAll
  static void startRuntime() throws Exception {
    TestSqlite.loadNativeOnce();
    closedPort = closedLoopbackPort();
    context =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
            .initializers(TestComponentScanExclusion::register)
            .run(
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--queryhub.data-dir=" + tmp.resolve("data"));
    http = new LocalHttp(((WebServerApplicationContext) context).getWebServer().getPort());
  }

  @AfterAll
  static void stopRuntime() {
    if (context != null) {
      context.close();
    }
  }

  // ---- AC2: 여섯 경로의 성공 흐름 ----

  @Test
  void theFullLifecycleOverRealHttp() {
    String name = "api-life-" + UUID.randomUUID();
    String password = newPassword();

    HttpResponse<String> created = exchange(post(body(name, password)));
    assertThat(created.statusCode()).as("POST, body=%s", created.body()).isEqualTo(201);
    JsonNode data = successData(created);
    String id = data.path("id").stringValue();
    assertThat(created.headers().firstValue("Location")).hasValue(CONNECTIONS + "/" + id);
    assertThat(data.propertyNames()).containsExactlyElementsOf(CONNECTION_KEYS);
    assertThat(data.path("version").longValue()).isEqualTo(1);
    assertThat(data.path("name").stringValue()).isEqualTo(name);
    assertThat(data.path("type").stringValue()).isEqualTo("POSTGRESQL");
    assertThat(data.path("host").stringValue()).isEqualTo("127.0.0.1");
    assertThat(data.path("port").intValue()).isEqualTo(closedPort);
    assertThat(data.path("connectTimeoutSeconds").intValue()).isEqualTo(2);
    assertThat(data.path("options").path("sslmode").stringValue()).isEqualTo("prefer");
    assertThat(data.path("enabled").booleanValue()).isTrue();
    assertThat(rowState(id).version()).isEqualTo(1);

    HttpResponse<String> list = exchange(http.adminGet(CONNECTIONS));
    assertThat(list.statusCode()).isEqualTo(200);
    JsonNode item = listItem(successData(list), id);
    List<String> itemKeys = new ArrayList<>(List.of("valid"));
    itemKeys.addAll(CONNECTION_KEYS);
    assertThat(item.propertyNames()).containsExactlyElementsOf(itemKeys);
    assertThat(item.path("valid").booleanValue()).isTrue();
    assertThat(item.path("version").longValue()).isEqualTo(1);

    HttpResponse<String> read = exchange(http.adminGet(CONNECTIONS + "/" + id));
    assertThat(read.statusCode()).isEqualTo(200);
    assertThat(successData(read)).isEqualTo(data);

    Map<String, Object> change = body(name, null);
    change.put("maxPoolSize", 5);
    change.put("enabled", false);
    change.put("version", 1);
    HttpResponse<String> updated = exchange(put(id, change));
    assertThat(updated.statusCode()).as("PUT, body=%s", updated.body()).isEqualTo(200);
    JsonNode afterUpdate = successData(updated);
    assertThat(afterUpdate.path("version").longValue()).isEqualTo(2);
    assertThat(afterUpdate.path("maxPoolSize").intValue()).isEqualTo(5);
    assertThat(afterUpdate.path("enabled").booleanValue()).isFalse();
    assertThat(afterUpdate.path("createdAt")).isEqualTo(data.path("createdAt"));
    assertThat(rowState(id).version()).isEqualTo(2);

    HttpResponse<String> tested = exchange(postTest(id));
    assertThat(tested.statusCode()).as("POST /test, body=%s", tested.body()).isEqualTo(200);
    JsonNode result = successData(tested);
    assertThat(result.propertyNames()).containsExactlyElementsOf(TEST_RESULT_KEYS);
    assertThat(result.path("succeeded").booleanValue()).isFalse();
    assertThat(result.path("outcome").stringValue()).isEqualTo("FAILURE");
    assertThat(result.path("failureKind").stringValue()).isEqualTo("UNREACHABLE");
    assertThat(result.path("message").stringValue()).isNotBlank();
    assertThat(result.path("productName").isNull()).isTrue();
    assertThat(result.path("rejectedOption").isNull()).isTrue();
    assertThat(result.path("warnings").isArray()).as("P1-12c F19: 실패의 warnings").isTrue();
    assertThat(result.path("warnings")).isEmpty();

    HttpResponse<String> deleted = exchange(delete(id));
    assertThat(deleted.statusCode()).isEqualTo(204);
    assertThat(deleted.body()).isEmpty();
    assertThat(LocalHttp.requestIdHeader(deleted)).isNotBlank();
    assertThat(rowsWithId(id)).isZero();

    LocalHttp.assertErrorEnvelope(
        exchange(http.adminGet(CONNECTIONS + "/" + id)), 404, ErrorCode.NOT_FOUND);
    LocalHttp.assertErrorEnvelope(exchange(delete(id)), 404, ErrorCode.NOT_FOUND);
    LocalHttp.assertErrorEnvelope(exchange(postTest(id)), 404, ErrorCode.NOT_FOUND);
    assertThat(ids(successData(exchange(http.adminGet(CONNECTIONS))))).doesNotContain(id);
  }

  // ---- AC3: 비밀번호, 암호문, 비밀번호 키가 응답에 없다 ----

  @Test
  void noResponseCarriesThePasswordItsCiphertextOrAPasswordKey() {
    String name = "api-secret-" + UUID.randomUUID();
    String first = newPassword();
    int checkedBefore = responsesChecked;

    String id = createdId(name, first);
    String firstCiphertext = rowState(id).encrypted();
    assertThat(firstCiphertext).as("실제 암호기의 저장 형식").startsWith("qh1.").doesNotContain(first);
    SECRETS.add(firstCiphertext);

    exchange(http.adminGet(CONNECTIONS));
    exchange(http.adminGet(CONNECTIONS + "/" + id));
    // 새 비밀번호로 고치기, 같은 이름 만들기(409), 비밀번호만 틀린 만들기(400), 낡은 버전(409), 접속 시험
    String second = newPassword();
    Map<String, Object> change = body(name, second);
    change.put("version", 1);
    assertThat(exchange(put(id, change)).statusCode()).isEqualTo(200);
    String secondCiphertext = rowState(id).encrypted();
    assertThat(secondCiphertext).startsWith("qh1.").isNotEqualTo(firstCiphertext);
    SECRETS.add(secondCiphertext);
    assertThat(exchange(post(body(name, newPassword()))).statusCode()).isEqualTo(409);
    Map<String, Object> badPassword = body("api-secret-other-" + UUID.randomUUID(), "");
    assertThat(exchange(post(badPassword)).statusCode()).isEqualTo(400);
    assertThat(exchange(put(id, change)).statusCode()).as("낡은 버전").isEqualTo(409);
    Map<String, Object> wrongType = body(name, newPassword());
    wrongType.put("version", 2);
    wrongType.put("port", "x");
    assertThat(exchange(put(id, wrongType)).statusCode()).isEqualTo(400);
    assertThat(exchange(postTest(id)).statusCode()).isEqualTo(200);
    assertThat(exchange(delete(id)).statusCode()).isEqualTo(204);

    assertThat(responsesChecked - checkedBefore)
        .as("이 테스트에서 검사한 응답 수 (exchange 가 본문과 헤더를 하나씩 검사했다)")
        .isEqualTo(10);
  }

  // ---- AC5: 틀린 만들기 요청은 400/415 이고 아무것도 쓰지 않는다 ----

  static Stream<Arguments> invalidCreateBodies() {
    String settings = Kind.INVALID_SETTINGS.message() + " 필드: ";
    String unknown = ErrorCode.INVALID_REQUEST.defaultMessage();
    return Stream.of(
        // 빠진 필드
        invalid("missing type", b -> b.remove("type"), "type", settings + "type"),
        invalid("missing port", b -> b.remove("port"), "port", settings + "port"),
        invalid(
            "missing connectTimeoutSeconds",
            b -> b.remove("connectTimeoutSeconds"),
            "connectTimeoutSeconds",
            settings + "connectTimeoutSeconds"),
        invalid(
            "missing maxPoolSize",
            b -> b.remove("maxPoolSize"),
            "maxPoolSize",
            settings + "maxPoolSize"),
        invalid("missing enabled", b -> b.remove("enabled"), "enabled", settings + "enabled"),
        invalid("null enabled", b -> b.put("enabled", null), "enabled", settings + "enabled"),
        invalid("missing password", b -> b.remove("password"), "password", settings + "password"),
        invalid("missing name", b -> b.remove("name"), "name", settings + "name"),
        invalid("missing host", b -> b.remove("host"), "host", settings + "host"),
        invalid(
            "missing databaseName",
            b -> b.remove("databaseName"),
            "databaseName",
            settings + "databaseName"),
        invalid("missing username", b -> b.remove("username"), "username", settings + "username"),
        // 틀린 값 (도메인과 Provider 규칙)
        invalid("port 0", b -> b.put("port", 0), "port", settings + "port"),
        invalid("port 65536", b -> b.put("port", 65536), "port", settings + "port"),
        invalid(
            "connectTimeoutSeconds 0",
            b -> b.put("connectTimeoutSeconds", 0),
            "connectTimeoutSeconds",
            settings + "connectTimeoutSeconds"),
        invalid(
            "connectTimeoutSeconds 121",
            b -> b.put("connectTimeoutSeconds", 121),
            "connectTimeoutSeconds",
            settings + "connectTimeoutSeconds"),
        invalid(
            "maxPoolSize 21",
            b -> b.put("maxPoolSize", 21),
            "maxPoolSize",
            settings + "maxPoolSize"),
        invalid("blank name", b -> b.put("name", ""), "name", settings + "name"),
        invalid("host with a space", b -> b.put("host", "db 01"), "host", settings + "host"),
        invalid(
            "databaseName with a slash",
            b -> b.put("databaseName", "a/b"),
            "databaseName",
            settings + "databaseName"),
        invalid(
            "username with spaces around",
            b -> b.put("username", " reader "),
            "username",
            settings + "username"),
        invalid("lower-case type", b -> b.put("type", "postgresql"), "type", settings + "type"),
        invalid(
            "empty password",
            b -> b.put("password", ""),
            "password",
            Kind.INVALID_PASSWORD.message()),
        invalid(
            "option outside the allow-list",
            b -> b.put("options", Map.of("loggerLevel", "TRACE")),
            "options",
            ConnectionCatalogException.optionRejected("loggerLevel").clientMessage()),
        invalid(
            "sslmode value outside the allow-list",
            b -> b.put("options", Map.of("sslmode", "bogus-mode")),
            "options",
            ConnectionCatalogException.optionRejected("sslmode").clientMessage()),
        // 형식이 틀린 JSON 값 (D2b 의 엄격한 읽기)
        invalid("string port", b -> b.put("port", "abc"), "port", settings + "port"),
        invalid("string enabled", b -> b.put("enabled", "true"), "enabled", settings + "enabled"),
        // P1-11: DatabaseType 의 네 종류 모두 Provider 가 있어서 HTTP 로는 UNSUPPORTED_DATABASE_TYPE 에
        // 닿지 않는다. 그 경로는 application 계층 시험(ConnectionCatalogTest, TestConnectionUseCaseTest)이
        // 자기 Provider 묶음으로 확인한다.
        // 모르는 속성: INVALID_REQUEST, field 없음
        unknownProperty("jdbcUrl", "jdbc:postgresql://127.0.0.1/qh", unknown),
        unknownProperty("encryptedPassword", "qh1.k.AAAA", unknown),
        unknownProperty("version", 1, unknown),
        unknownProperty("unknownProperties", true, unknown));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidCreateBodies")
  void anInvalidCreateIsRejectedWithTheApiFieldAndWritesNothing(
      String label,
      Consumer<Map<String, Object>> breakIt,
      ErrorCode code,
      @Nullable String field,
      String message) {
    Map<String, Object> body = body("api-bad-" + UUID.randomUUID(), newPassword());
    breakIt.accept(body);
    Counts before = counts();

    HttpResponse<String> response = exchange(post(body));

    JsonNode error = LocalHttp.assertErrorEnvelope(response, 400, code, field);
    assertThat(error.path("message").stringValue()).as(label).isEqualTo(message);
    assertThat(counts()).as("저장소의 행 수 (%s)", label).isEqualTo(before);
  }

  // ---- P1-11 AC8, AC12: SQL Server. P1-10 RA2: Oracle 의 sys as sysdba ----

  /** SQL Server 연결은 만들고 고치고 시험할 수 있다. 닫힌 루프백 포트라 접속 시험은 UNREACHABLE 이다 (P1-11 AC12). */
  @Test
  void anMssqlConnectionIsCreatedUpdatedAndTestedOverHttp() {
    String name = "api-mssql-" + UUID.randomUUID();
    String id = createdId(name, newPassword(), mssql(Map.of("sslMode", "trust")));
    JsonNode created = successData(exchange(http.adminGet(CONNECTIONS + "/" + id)));
    assertThat(created.path("type").stringValue()).isEqualTo("MSSQL");
    assertThat(created.path("username").stringValue()).isEqualTo("qh_reader@corp.example.com");
    assertThat(created.path("options").path("sslMode").stringValue()).isEqualTo("trust");

    // trust -> verify-full 은 TLS 를 강화하므로 비밀번호 없이 고칠 수 있다.
    Map<String, Object> change = body(name, null);
    mssql(Map.of("sslMode", "verify-full")).accept(change);
    change.put("version", 1);
    HttpResponse<String> updated = exchange(put(id, change));
    assertThat(updated.statusCode()).as("PUT, body=%s", updated.body()).isEqualTo(200);
    assertThat(successData(updated).path("options").path("sslMode").stringValue())
        .isEqualTo("verify-full");
    assertThat(rowState(id).version()).isEqualTo(2);

    // verify-full -> trust 는 등록된 Provider 의 순서로 TLS 를 약하게 하므로 비밀번호 없이는 400 PASSWORD_REQUIRED 이고 행은
    // 그대로다 (P1-11 RB1: PasswordRebindPolicyTest 의 MSSQL_ORDER 사본이 아니라 실제 Provider 로 판단한다).
    RowState strengthened = rowState(id);
    Map<String, Object> weaker = body(name, null);
    mssql(Map.of("sslMode", "trust")).accept(weaker);
    weaker.put("version", 2);
    JsonNode refused =
        LocalHttp.assertErrorEnvelope(exchange(put(id, weaker)), 400, ErrorCode.PASSWORD_REQUIRED);
    assertThat(refused.path("message").stringValue()).isEqualTo(Kind.PASSWORD_REQUIRED.message());
    assertThat(rowState(id)).isEqualTo(strengthened);
    assertThat(
            successData(exchange(http.adminGet(CONNECTIONS + "/" + id)))
                .path("options")
                .path("sslMode")
                .stringValue())
        .isEqualTo("verify-full");

    HttpResponse<String> tested = exchange(postTest(id));
    assertThat(tested.statusCode()).as("POST /test, body=%s", tested.body()).isEqualTo(200);
    JsonNode result = successData(tested);
    assertThat(result.path("succeeded").booleanValue()).isFalse();
    assertThat(result.path("failureKind").stringValue()).isEqualTo("UNREACHABLE");
    assertThat(result.path("rejectedOption").isNull()).isTrue();

    assertThat(exchange(delete(id)).statusCode()).isEqualTo(204);
  }

  /**
   * P1-12a AC11 (BACKLOG P111-1, 사람의 결정 Q3 「trust &lt; disable로 변경 (권장)」, 2026-12-08): 등록된 SQL
   * Server Provider 의 순서 trust &lt; disable 로 판단한다. 비밀번호 없이 trust → disable 은 강해지는 쪽이라 200 이고 다시
   * 암호화한다 (REENCRYPT). 비밀번호 없이 disable → trust 는 약해지는 쪽이라 400 PASSWORD_REQUIRED 이고 행(버전, 암호문)은
   * 그대로다.
   */
  @Test
  void anMssqlDisableToTrustNeedsThePasswordAndTrustToDisableReencrypts() {
    String name = "api-mssql-order-" + UUID.randomUUID();
    String id = createdId(name, newPassword(), mssql(Map.of("sslMode", "trust")));
    RowState created = rowState(id);
    SECRETS.add(created.encrypted());
    assertThat(created.version()).isEqualTo(1);

    Map<String, Object> stronger = body(name, null);
    mssql(Map.of("sslMode", "disable")).accept(stronger);
    stronger.put("version", 1);
    HttpResponse<String> reencrypted = exchange(put(id, stronger));
    assertThat(reencrypted.statusCode())
        .as("비밀번호 없이 trust -> disable, body=%s", reencrypted.body())
        .isEqualTo(200);
    assertThat(successData(reencrypted).path("options").path("sslMode").stringValue())
        .isEqualTo("disable");
    RowState afterDisable = rowState(id);
    SECRETS.add(afterDisable.encrypted());
    assertThat(afterDisable.version()).isEqualTo(2);
    assertThat(afterDisable.encrypted())
        .as("trust -> disable 은 새 문맥으로 다시 암호화한다")
        .startsWith("qh1.")
        .isNotEqualTo(created.encrypted());

    Map<String, Object> weaker = body(name, null);
    mssql(Map.of("sslMode", "trust")).accept(weaker);
    weaker.put("version", 2);
    JsonNode refused =
        LocalHttp.assertErrorEnvelope(exchange(put(id, weaker)), 400, ErrorCode.PASSWORD_REQUIRED);
    assertThat(refused.path("message").stringValue()).isEqualTo(Kind.PASSWORD_REQUIRED.message());
    assertThat(rowState(id)).as("거부된 disable -> trust 는 버전과 암호문을 바꾸지 않는다").isEqualTo(afterDisable);
    assertThat(
            successData(exchange(http.adminGet(CONNECTIONS + "/" + id)))
                .path("options")
                .path("sslMode")
                .stringValue())
        .isEqualTo("disable");

    // 비밀번호를 함께 보내면 같은 변경이 저장된다.
    weaker.put("password", newPassword());
    HttpResponse<String> withPassword = exchange(put(id, weaker));
    assertThat(withPassword.statusCode()).as("body=%s", withPassword.body()).isEqualTo(200);
    RowState afterTrust = rowState(id);
    SECRETS.add(afterTrust.encrypted());
    assertThat(afterTrust.version()).isEqualTo(3);
    assertThat(afterTrust.encrypted()).isNotEqualTo(afterDisable.encrypted());

    assertThat(exchange(delete(id)).statusCode()).isEqualTo(204);
  }

  /**
   * Provider 의 필드 규칙과 옵션 허용 목록이 거부한 값은 만들기(POST)와 고치기(PUT, 이 API 의 고치기 동사) 모두 400 이고 필드 이름이나 옵션 이름만
   * 밝힌다. 거부된 값은 응답 본문에 없고 저장소는 그대로다. MSSQL 의 사용자 이름 규칙은 사람의 결정 (c), Oracle 은 P1-10 Q4 (RA2).
   */
  static Stream<Arguments> providerRefusals() {
    String settings = Kind.INVALID_SETTINGS.message() + " 필드: ";
    return Stream.of(
        refusal(
            "MSSQL username with a backslash",
            "MSSQL",
            "QHCORP\\qh_reader",
            Map.of("sslMode", "verify-full"),
            "QHCORP",
            "username",
            settings + "username"),
        refusal(
            "MSSQL sslMode value that is not exact",
            "MSSQL",
            "qh_reader",
            Map.of("sslMode", "Verify-Full"),
            "Verify-Full",
            "options",
            ConnectionCatalogException.optionRejected("sslMode").clientMessage()),
        refusal(
            "MSSQL driver property as an option",
            "MSSQL",
            "qh_reader",
            Map.of("hostNameInCertificate", "qh-foreign.example"),
            "qh-foreign.example",
            "options",
            ConnectionCatalogException.optionRejected("hostNameInCertificate").clientMessage()),
        refusal(
            "MSSQL with a PostgreSQL option",
            "MSSQL",
            "qh_reader",
            Map.of("sslmode", "qh-pg-value"),
            "qh-pg-value",
            "options",
            ConnectionCatalogException.optionRejected("sslmode").clientMessage()),
        refusal(
            "ORACLE username sys as sysdba",
            "ORACLE",
            "sys as sysdba",
            Map.of("sslMode", "verify-full"),
            "sysdba",
            "username",
            settings + "username"));
  }

  @ParameterizedTest(name = "POST {0}")
  @MethodSource("providerRefusals")
  void aProviderRefusalOnCreateIs400NamingOnlyTheFieldOrOptionAndWritesNothing(
      String label,
      String type,
      String username,
      Map<String, String> options,
      String hidden,
      String field,
      String message) {
    Map<String, Object> body = body("api-refused-" + UUID.randomUUID(), newPassword());
    body.put("type", type);
    body.put("username", username);
    body.put("options", options);
    Counts before = counts();

    HttpResponse<String> response = exchange(post(body));

    assertRefused(response, label, hidden, field, message);
    assertThat(counts()).as("저장소의 행 수 (%s)", label).isEqualTo(before);
  }

  @ParameterizedTest(name = "PUT {0}")
  @MethodSource("providerRefusals")
  void aProviderRefusalOnUpdateIs400NamingOnlyTheFieldOrOptionAndChangesNothing(
      String label,
      String type,
      String username,
      Map<String, String> options,
      String hidden,
      String field,
      String message) {
    String name = "api-refused-put-" + UUID.randomUUID();
    Map<String, String> valid = Map.of("sslMode", "verify-full");
    Consumer<Map<String, Object>> validBody =
        b -> {
          b.put("type", type);
          b.put("options", valid);
        };
    String id = createdId(name, newPassword(), validBody);
    String storedUsername = column(id, "username");
    Counts before = counts();

    Map<String, Object> change = body(name, newPassword());
    validBody.accept(change);
    change.put("username", username);
    change.put("options", options);
    change.put("version", 1);
    HttpResponse<String> response = exchange(put(id, change));

    assertRefused(response, label, hidden, field, message);
    assertThat(rowState(id).version()).as("행 버전 (%s)", label).isEqualTo(1);
    assertThat(column(id, "username")).isEqualTo(storedUsername);
    assertThat(counts()).as("저장소의 행 수 (%s)", label).isEqualTo(before);
    assertThat(exchange(delete(id)).statusCode()).isEqualTo(204);
  }

  private static void assertRefused(
      HttpResponse<String> response, String label, String hidden, String field, String message) {
    JsonNode error =
        LocalHttp.assertErrorEnvelope(response, 400, ErrorCode.INVALID_PARAMETER, field);
    assertThat(error.path("message").stringValue()).as(label).isEqualTo(message);
    assertThat(response.body())
        .as("거부된 값이 응답 본문에 없다 (%s)", label)
        .doesNotContainIgnoringCase(hidden);
  }

  private static Arguments refusal(
      String label,
      String type,
      String username,
      Map<String, String> options,
      String hidden,
      String field,
      String message) {
    return Arguments.of(label, type, username, options, hidden, field, message);
  }

  /** MSSQL 만들기 본문으로 바꾼다. 사용자 이름은 user@domain 형식이다 (사람의 결정 (c) 이 받는 형식). */
  private static Consumer<Map<String, Object>> mssql(Map<String, String> options) {
    return b -> {
      b.put("type", "MSSQL");
      b.put("databaseName", "qh_app");
      b.put("username", "qh_reader@corp.example.com");
      b.put("options", options);
    };
  }

  @Test
  void aBodyThatIsNotJsonIs415AndWritesNothing() {
    String json = json(body("api-media-" + UUID.randomUUID(), newPassword()));
    Counts before = counts();

    HttpResponse<String> textPlain =
        exchange(
            http.adminRequest(CONNECTIONS)
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build());
    LocalHttp.assertErrorEnvelope(textPlain, 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    HttpResponse<String> noContentType =
        exchange(
            http.adminRequest(CONNECTIONS)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build());
    LocalHttp.assertErrorEnvelope(noContentType, 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    String id = createdId("api-media-target-" + UUID.randomUUID(), newPassword());
    RowState row = rowState(id);
    HttpResponse<String> putText =
        exchange(
            http.adminRequest(CONNECTIONS + "/" + id)
                .header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                .build());
    LocalHttp.assertErrorEnvelope(putText, 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);

    assertThat(rowState(id)).isEqualTo(row);
    assertThat(counts()).isEqualTo(before.plusOne());
  }

  // ---- HTTP 규약: 메서드, 빈 본문, 깨진 JSON, ID 형식 ----

  @Test
  void emptyAndMalformedBodiesAre400InvalidRequestWithoutAField() {
    String id = createdId("api-malformed-" + UUID.randomUUID(), newPassword());
    RowState row = rowState(id);
    Counts before = counts();
    String password = newPassword();
    List<String> bodies =
        List.of(
            "",
            "   ",
            "{\"name\":\"x\",",
            "{\"password\":\"" + password + "\" " + password + "}",
            "[]",
            "null",
            "{\"name\":\"a\"} {}");

    for (String bad : bodies) {
      for (HttpResponse<String> response :
          List.of(
              exchange(http.adminPost(CONNECTIONS, bad)),
              exchange(http.adminPut(CONNECTIONS + "/" + id, bad)))) {
        JsonNode error =
            LocalHttp.assertErrorEnvelope(response, 400, ErrorCode.INVALID_REQUEST, null);
        assertThat(error.path("message").stringValue())
            .as("body [%s]", bad)
            .isEqualTo(ErrorCode.INVALID_REQUEST.defaultMessage());
      }
    }

    assertThat(counts()).isEqualTo(before);
    assertThat(rowState(id)).isEqualTo(row);
  }

  /**
   * cycle 2 RA2: 64 KiB 를 넘는 본문(공백으로 늘린 맞는 JSON)과 4096 자를 넘는 문자열 값은 실제 HTTP 에서도 400
   * INVALID_REQUEST(고정 메시지, field 없음)이고 아무것도 쓰지 않는다. 응답에 비밀번호가 없다.
   */
  @Test
  void bodiesOverTheSizeLimitsAre400InvalidRequestAndWriteNothing() {
    String id = createdId("api-oversized-" + UUID.randomUUID(), newPassword());
    RowState row = rowState(id);
    Counts before = counts();
    String password = newPassword();
    String head = "{\"name\":\"api-oversized\",\"password\":\"" + password + "\"";
    List<String> bodies =
        List.of(
            head + " ".repeat(64 * 1024) + "}",
            "{\"password\":\"" + password + "x".repeat(4097) + "\"}");

    for (String oversized : bodies) {
      for (HttpResponse<String> response :
          List.of(
              exchange(http.adminPost(CONNECTIONS, oversized)),
              exchange(http.adminPut(CONNECTIONS + "/" + id, oversized)))) {
        JsonNode error =
            LocalHttp.assertErrorEnvelope(response, 400, ErrorCode.INVALID_REQUEST, null);
        assertThat(error.path("message").stringValue())
            .isEqualTo(ErrorCode.INVALID_REQUEST.defaultMessage());
        assertThat(response.body()).doesNotContain(password);
      }
    }

    assertThat(counts()).isEqualTo(before);
    assertThat(rowState(id)).isEqualTo(row);
  }

  @Test
  void unmappedMethodsAre405WithAnAllowHeader() {
    String id = createdId("api-method-" + UUID.randomUUID(), newPassword());

    assertMethodNotAllowed(
        exchange(http.adminJson("PATCH", CONNECTIONS, "{}")), Set.of("GET", "POST"), "PATCH");
    assertMethodNotAllowed(
        exchange(http.adminJson("PATCH", CONNECTIONS + "/" + id, "{}")),
        Set.of("GET", "PUT", "DELETE"),
        "PATCH");
    assertMethodNotAllowed(
        exchange(http.adminJson("PUT", CONNECTIONS, "{}")), Set.of("GET", "POST"), "PUT");
    assertMethodNotAllowed(
        exchange(http.send(http.adminRequest(CONNECTIONS).DELETE().build())),
        Set.of("GET", "POST"),
        "DELETE");
    assertMethodNotAllowed(
        exchange(http.adminGet(CONNECTIONS + "/" + id + "/test")), Set.of("POST"), "GET");
    assertThat(rowState(id).version()).isEqualTo(1);
  }

  @Test
  void anIdInTheWrongFormatIsTheSame404AsAMissingId() {
    for (String path : List.of("/-x", "/" + "a".repeat(65), "/no-such-connection")) {
      LocalHttp.assertErrorEnvelope(
          exchange(http.adminGet(CONNECTIONS + path)), 404, ErrorCode.NOT_FOUND);
      LocalHttp.assertErrorEnvelope(exchange(delete(path.substring(1))), 404, ErrorCode.NOT_FOUND);
      LocalHttp.assertErrorEnvelope(
          exchange(postTest(path.substring(1))), 404, ErrorCode.NOT_FOUND);
    }
    Map<String, Object> change = body("api-missing-" + UUID.randomUUID(), newPassword());
    change.put("version", 1);
    Counts before = counts();
    LocalHttp.assertErrorEnvelope(exchange(put("-x", change)), 404, ErrorCode.NOT_FOUND);
    LocalHttp.assertErrorEnvelope(
        exchange(put("no-such-connection", change)), 404, ErrorCode.NOT_FOUND);
    assertThat(counts()).isEqualTo(before);
  }

  // ---- AC6: 낙관적 잠금 ----

  @Test
  void aStalePutIs409AndChangesNothing() {
    String name = "api-stale-" + UUID.randomUUID();
    String id = createdId(name, newPassword());
    Map<String, Object> first = body(name, null);
    first.put("maxPoolSize", 3);
    first.put("version", 1);
    assertThat(exchange(put(id, first)).statusCode()).isEqualTo(200);
    RowState current = rowState(id);
    assertThat(current.version()).isEqualTo(2);

    Map<String, Object> stale = body(name, newPassword());
    stale.put("maxPoolSize", 7);
    stale.put("version", 1);
    HttpResponse<String> conflict = exchange(put(id, stale));

    JsonNode error = LocalHttp.assertErrorEnvelope(conflict, 409, ErrorCode.VERSION_CONFLICT);
    assertThat(error.path("message").stringValue()).isEqualTo(Kind.VERSION_CONFLICT.message());
    assertThat(rowState(id)).as("row_version 과 encrypted_password 가 그대로다").isEqualTo(current);
    Map<String, Object> ahead = body(name, null);
    ahead.put("version", 3);
    LocalHttp.assertErrorEnvelope(exchange(put(id, ahead)), 409, ErrorCode.VERSION_CONFLICT);
    assertThat(rowState(id)).isEqualTo(current);
  }

  @Test
  void aPutWithoutAVersionOrWithABadFieldIs400AndChangesNothing() {
    String name = "api-noversion-" + UUID.randomUUID();
    String id = createdId(name, newPassword());
    RowState row = rowState(id);
    String settings = Kind.INVALID_SETTINGS.message() + " 필드: ";

    Map<String, Object> noVersion = body(name, newPassword());
    JsonNode error =
        LocalHttp.assertErrorEnvelope(
            exchange(put(id, noVersion)), 400, ErrorCode.INVALID_PARAMETER, "version");
    assertThat(error.path("message").stringValue()).isEqualTo(settings + "version");
    Map<String, Object> nullVersion = body(name, null);
    nullVersion.put("version", null);
    LocalHttp.assertErrorEnvelope(
        exchange(put(id, nullVersion)), 400, ErrorCode.INVALID_PARAMETER, "version");
    Map<String, Object> textVersion = body(name, null);
    textVersion.put("version", "1");
    LocalHttp.assertErrorEnvelope(
        exchange(put(id, textVersion)), 400, ErrorCode.INVALID_PARAMETER, "version");
    Map<String, Object> badTimeout = body(name, null);
    badTimeout.put("version", 1);
    badTimeout.put("connectTimeoutSeconds", 0);
    error =
        LocalHttp.assertErrorEnvelope(
            exchange(put(id, badTimeout)),
            400,
            ErrorCode.INVALID_PARAMETER,
            "connectTimeoutSeconds");
    assertThat(error.path("message").stringValue()).endsWith("필드: connectTimeoutSeconds");
    Map<String, Object> emptyPassword = body(name, "");
    emptyPassword.put("version", 1);
    LocalHttp.assertErrorEnvelope(
        exchange(put(id, emptyPassword)), 400, ErrorCode.INVALID_PARAMETER, "password");
    Map<String, Object> unknown = body(name, null);
    unknown.put("version", 1);
    unknown.put("encryptedPassword", "qh1.k.AAAA");
    LocalHttp.assertErrorEnvelope(exchange(put(id, unknown)), 400, ErrorCode.INVALID_REQUEST);

    assertThat(rowState(id)).isEqualTo(row);
  }

  // ---- AC7: 비밀번호 재입력과 재암호화 ----

  @Test
  void changingHostWithoutAPasswordIs400PasswordRequiredAndWritesNothing() {
    String name = "api-rebind-" + UUID.randomUUID();
    String id = createdId(name, newPassword(), b -> b.put("options", Map.of("sslmode", "require")));
    RowState row = rowState(id);

    Map<String, Object> newHost = body(name, null);
    newHost.put("options", Map.of("sslmode", "require"));
    newHost.put("host", "127.0.0.2");
    newHost.put("version", 1);
    JsonNode error =
        LocalHttp.assertErrorEnvelope(exchange(put(id, newHost)), 400, ErrorCode.PASSWORD_REQUIRED);
    assertThat(error.path("message").stringValue()).isEqualTo(Kind.PASSWORD_REQUIRED.message());
    assertThat(rowState(id)).isEqualTo(row);
    assertThat(column(id, "host")).isEqualTo("127.0.0.1");

    Map<String, Object> weakerTls = body(name, null);
    weakerTls.put("options", Map.of("sslmode", "disable"));
    weakerTls.put("version", 1);
    LocalHttp.assertErrorEnvelope(exchange(put(id, weakerTls)), 400, ErrorCode.PASSWORD_REQUIRED);
    assertThat(rowState(id)).isEqualTo(row);

    // 비밀번호를 함께 보내면 같은 변경이 저장된다
    newHost.put("password", newPassword());
    HttpResponse<String> withPassword = exchange(put(id, newHost));
    assertThat(withPassword.statusCode()).as("body=%s", withPassword.body()).isEqualTo(200);
    assertThat(column(id, "host")).isEqualTo("127.0.0.2");
    assertThat(rowState(id).encrypted()).isNotEqualTo(row.encrypted());
  }

  @Test
  void changingOnlyTheDatabaseNameReencryptsAndChangingOnlyTheNameKeepsTheCiphertext() {
    String name = "api-reencrypt-" + UUID.randomUUID();
    String id = createdId(name, newPassword());
    RowState created = rowState(id);

    Map<String, Object> newDatabase = body(name, null);
    newDatabase.put("databaseName", "qh_other");
    newDatabase.put("version", 1);
    HttpResponse<String> reencrypted = exchange(put(id, newDatabase));
    assertThat(reencrypted.statusCode()).as("body=%s", reencrypted.body()).isEqualTo(200);
    assertThat(successData(reencrypted).path("databaseName").stringValue()).isEqualTo("qh_other");
    RowState afterDatabase = rowState(id);
    assertThat(afterDatabase.version()).isEqualTo(2);
    assertThat(afterDatabase.encrypted()).startsWith("qh1.").isNotEqualTo(created.encrypted());
    SECRETS.add(afterDatabase.encrypted());
    // 다시 암호화한 값도 복호화된다: 접속 시험이 PASSWORD_DAMAGED 가 아니라 닫힌 포트의 UNREACHABLE 이다
    HttpResponse<String> tested = exchange(postTest(id));
    assertThat(tested.statusCode()).as("body=%s", tested.body()).isEqualTo(200);
    assertThat(successData(tested).path("failureKind").stringValue()).isEqualTo("UNREACHABLE");

    String renamed = "api-renamed-" + UUID.randomUUID();
    Map<String, Object> newName = body(renamed, null);
    newName.put("databaseName", "qh_other");
    newName.put("version", 2);
    assertThat(exchange(put(id, newName)).statusCode()).isEqualTo(200);
    RowState afterName = rowState(id);
    assertThat(afterName.version()).isEqualTo(3);
    assertThat(afterName.encrypted()).as("묶이지 않은 필드만 바뀌면 그대로").isEqualTo(afterDatabase.encrypted());
  }

  // ---- AC8: 이름은 대소문자를 가리지 않고 유일하다 ----

  @Test
  void aNameThatDiffersOnlyInCaseIs409NameTaken() {
    String name = "api-case-" + UUID.randomUUID();
    String id = createdId(name, newPassword());
    Counts before = counts();

    HttpResponse<String> taken = exchange(post(body(name.toUpperCase(Locale.ROOT), newPassword())));

    JsonNode error = LocalHttp.assertErrorEnvelope(taken, 409, ErrorCode.NAME_TAKEN);
    assertThat(error.path("message").stringValue()).isEqualTo(Kind.NAME_TAKEN.message());
    assertThat(counts()).isEqualTo(before);

    String otherName = "api-case-other-" + UUID.randomUUID();
    String other = createdId(otherName, newPassword());
    RowState otherRow = rowState(other);
    Map<String, Object> rename = body(name.toUpperCase(Locale.ROOT), null);
    rename.put("version", 1);
    LocalHttp.assertErrorEnvelope(exchange(put(other, rename)), 409, ErrorCode.NAME_TAKEN);
    assertThat(rowState(other)).isEqualTo(otherRow);
    assertThat(column(other, "connection_name")).isEqualTo(otherName);
    assertThat(rowState(id).version()).isEqualTo(1);
  }

  // ---- P2-06b AC17, AC18: SQL 정의가 쓰는 연결 ----

  @Test
  void deletingAUsedConnectionIs409AndIs204AfterItsDefinitionIsDeleted() {
    String id = createdId("api-used-delete-" + UUID.randomUUID(), newPassword());
    HikariConnectionPools pools = openPool(id);
    String mark = publishDefinition(id);
    Map<String, Object> row = fullRow(id);
    Counts before = counts();

    assertInUse(exchange(delete(id)), mark);

    assertThat(fullRow(id)).isEqualTo(row);
    assertThat(counts()).isEqualTo(before);
    assertThat(pools.isOpen(new ConnectionId(id))).as("풀을 닫지 않는다").isTrue();
    assertThat(exchange(http.adminGet(CONNECTIONS + "/" + id)).statusCode()).isEqualTo(200);
    assertThat(successData(exchange(postTest(id))).path("failureKind").stringValue())
        .as("저장된 비밀번호를 여전히 쓸 수 있다: 닫힌 포트까지 간다")
        .isEqualTo("UNREACHABLE");

    deleteDefinition(mark);
    assertThat(exchange(delete(id)).statusCode()).isEqualTo(204);
    assertThat(rowsWithId(id)).isZero();
    assertThat(pools.isOpen(new ConnectionId(id))).isFalse();
  }

  @Test
  void changingTheTypeOfAUsedConnectionIs409OnceThePasswordIsGiven() {
    String name = "api-used-type-" + UUID.randomUUID();
    String id = createdId(name, newPassword());
    HikariConnectionPools pools = openPool(id);
    String mark = publishDefinition(id);
    Map<String, Object> row = fullRow(id);
    Counts before = counts();

    // D8: 비밀번호가 없으면 전과 같이 400 이 먼저다. 낡은 버전도 쓰이는지보다 먼저다.
    LocalHttp.assertErrorEnvelope(
        exchange(put(id, mariadb(name, null, 1))), 400, ErrorCode.PASSWORD_REQUIRED);
    LocalHttp.assertErrorEnvelope(
        exchange(put(id, mariadb(name, newPassword(), 2))), 409, ErrorCode.VERSION_CONFLICT);
    assertInUse(exchange(put(id, mariadb(name, newPassword(), 1))), mark);
    assertThat(fullRow(id)).isEqualTo(row);
    assertThat(counts()).isEqualTo(before);
    assertThat(pools.isOpen(new ConnectionId(id))).as("풀을 닫지 않는다").isTrue();

    // 종류가 그대로면 호스트와 비밀번호까지 바꿀 수 있다.
    Map<String, Object> sameType = body(name, newPassword());
    sameType.put("host", "127.0.0.2");
    sameType.put("version", 1);
    HttpResponse<String> kept = exchange(put(id, sameType));
    assertThat(kept.statusCode()).as("body=%s", kept.body()).isEqualTo(200);
    assertThat(column(id, "host")).isEqualTo("127.0.0.2");
    assertThat(pools.isOpen(new ConnectionId(id))).isFalse();

    // 정의를 지우면 쓰이지 않는 연결이고 종류를 바꿀 수 있다.
    deleteDefinition(mark);
    HttpResponse<String> changed = exchange(put(id, mariadb(name, newPassword(), 2)));
    assertThat(changed.statusCode()).as("body=%s", changed.body()).isEqualTo(200);
    assertThat(successData(changed).path("type").stringValue()).isEqualTo("MARIADB");
  }

  /** 409 의 본문은 고정 문구뿐이다: 정의의 ID, 코드, 이름, 설명, SQL 이 모두 mark 를 담는다. */
  private static void assertInUse(HttpResponse<String> response, String mark) {
    JsonNode error = LocalHttp.assertErrorEnvelope(response, 409, ErrorCode.CONNECTION_IN_USE);
    assertThat(error.path("message").stringValue()).isEqualTo(Kind.CONNECTION_IN_USE.message());
    assertThat(response.body()).doesNotContain(mark);
    assertThat(response.headers().map().toString()).doesNotContain(mark);
  }

  // ---- AC10: 규칙을 어긴 저장 행 ----

  @Test
  void aStoredRowThatBreaksTheRulesIsListedAsInvalidAndCanBeDeletedOrRepaired() {
    String visible = createdId("api-visible-" + UUID.randomUUID(), newPassword());
    String badOption = "broken-option-" + UUID.randomUUID();
    String badHost = "broken-host-" + UUID.randomUUID();
    String badHostName = "api-broken-host-" + UUID.randomUUID();
    insertRow(badOption, "api-broken-option-" + UUID.randomUUID(), "127.0.0.1");
    insertOption(badOption, "sslmode", "bogus-mode");
    insertRow(badHost, badHostName, "db 01");

    HttpResponse<String> list = exchange(http.adminGet(CONNECTIONS));
    assertThat(list.statusCode()).isEqualTo(200);
    JsonNode items = successData(list);
    for (String broken : List.of(badOption, badHost)) {
      JsonNode item = listItem(items, broken);
      assertThat(item.propertyNames()).containsExactly("valid", "id");
      assertThat(item.path("valid").booleanValue()).isFalse();
    }
    JsonNode shown = listItem(items, visible);
    assertThat(shown.path("valid").booleanValue()).isTrue();
    assertThat(shown.propertyNames()).hasSize(CONNECTION_KEYS.size() + 1);

    String invalid = Kind.STORED_CONNECTION_INVALID.message() + " 필드: ";
    JsonNode optionError =
        LocalHttp.assertErrorEnvelope(
            exchange(http.adminGet(CONNECTIONS + "/" + badOption)),
            409,
            ErrorCode.STORED_CONNECTION_INVALID,
            "options");
    assertThat(optionError.path("message").stringValue()).isEqualTo(invalid + "options");
    JsonNode hostError =
        LocalHttp.assertErrorEnvelope(
            exchange(http.adminGet(CONNECTIONS + "/" + badHost)),
            409,
            ErrorCode.STORED_CONNECTION_INVALID,
            "host");
    assertThat(hostError.path("message").stringValue()).isEqualTo(invalid + "host");
    LocalHttp.assertErrorEnvelope(
        exchange(postTest(badOption)), 409, ErrorCode.STORED_CONNECTION_INVALID, "options");

    // 비밀번호 없이 고치면 저장된 행을 다시 읽어야 하므로 409, 그대로다
    Map<String, Object> keep = body(badHostName, null);
    keep.put("version", 1);
    LocalHttp.assertErrorEnvelope(
        exchange(put(badHost, keep)), 409, ErrorCode.STORED_CONNECTION_INVALID, "host");
    assertThat(column(badHost, "host")).isEqualTo("db 01");

    // 지우기: 204, 옵션 행도 함께 지워진다
    HttpResponse<String> deleted = exchange(delete(badOption));
    assertThat(deleted.statusCode()).isEqualTo(204);
    assertThat(rowsWithId(badOption)).isZero();
    assertThat(
            jdbc()
                .sql("SELECT COUNT(*) FROM database_connection_option WHERE connection_id = :id")
                .param("id", badOption)
                .query(Long.class)
                .single())
        .isZero();
    LocalHttp.assertErrorEnvelope(
        exchange(http.adminGet(CONNECTIONS + "/" + badOption)), 404, ErrorCode.NOT_FOUND);

    // 새 비밀번호와 함께 다시 저장하면 올바른 행이 된다
    Map<String, Object> repair = body(badHostName, newPassword());
    repair.put("version", 1);
    HttpResponse<String> repaired = exchange(put(badHost, repair));
    assertThat(repaired.statusCode()).as("body=%s", repaired.body()).isEqualTo(200);
    assertThat(successData(repaired).path("version").longValue()).isEqualTo(2);
    SECRETS.add(rowState(badHost).encrypted());
    JsonNode after = successData(exchange(http.adminGet(CONNECTIONS)));
    assertThat(ids(after)).doesNotContain(badOption);
    assertThat(listItem(after, badHost).path("valid").booleanValue()).isTrue();
    assertThat(listItem(after, visible).path("valid").booleanValue()).isTrue();
  }

  // ---- 요청 도우미: 모든 응답을 exchange 가 AC3 기준으로 검사한다 ----

  private static HttpResponse<String> exchange(HttpRequest request) {
    return exchange(http.send(request));
  }

  private static HttpResponse<String> exchange(HttpResponse<String> response) {
    assertNoSecrets(response);
    responsesChecked++;
    return response;
  }

  private static void assertNoSecrets(HttpResponse<String> response) {
    String body = response.body();
    String headers = response.headers().map().toString();
    for (String part : List.of(body, headers)) {
      assertThat(part).as("응답 (%s)", response.uri()).doesNotContain("qh1.");
      assertThat(part.toLowerCase(Locale.ROOT))
          .doesNotContain("encryptedpassword")
          .doesNotContain("encrypted_password");
      for (String secret : SECRETS) {
        assertThat(part).as("응답 (%s) 에 비밀 값", response.uri()).doesNotContain(secret);
      }
    }
    assertThat(headers.toLowerCase(Locale.ROOT)).doesNotContain("password");
    if (!body.isEmpty()) {
      assertNoForbiddenKey(LocalHttp.json(response), "$");
    }
  }

  private static void assertNoForbiddenKey(JsonNode node, String path) {
    if (node.isObject()) {
      for (String key : node.propertyNames()) {
        assertThat(FORBIDDEN_KEYS)
            .as("키 %s.%s", path, key)
            .doesNotContain(key.toLowerCase(Locale.ROOT));
        assertNoForbiddenKey(node.get(key), path + "." + key);
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        assertNoForbiddenKey(node.get(i), path + "[" + i + "]");
      }
    }
  }

  private static HttpResponse<String> post(Map<String, Object> body) {
    return http.adminPost(CONNECTIONS, json(body));
  }

  private static HttpResponse<String> put(String id, Map<String, Object> body) {
    return http.adminPut(CONNECTIONS + "/" + id, json(body));
  }

  private static HttpResponse<String> delete(String id) {
    return http.send(http.adminRequest(CONNECTIONS + "/" + id).DELETE().build());
  }

  private static HttpResponse<String> postTest(String id) {
    return http.send(
        http.adminRequest(CONNECTIONS + "/" + id + "/test")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build());
  }

  private static String createdId(String name, String password) {
    return createdId(name, password, b -> {});
  }

  private static String createdId(
      String name, String password, Consumer<Map<String, Object>> adjust) {
    Map<String, Object> body = body(name, password);
    adjust.accept(body);
    HttpResponse<String> created = exchange(post(body));
    assertThat(created.statusCode()).as("POST, body=%s", created.body()).isEqualTo(201);
    return successData(created).path("id").stringValue();
  }

  /** 성공 응답의 공통 형식({@code success, data, meta.requestId})을 검사하고 data 를 돌려준다. */
  private static JsonNode successData(HttpResponse<String> response) {
    LocalHttp.assertJsonContentType(response);
    JsonNode body = LocalHttp.json(response);
    assertThat(body.propertyNames()).containsExactlyInAnyOrder("success", "data", "meta");
    assertThat(body.path("success").booleanValue()).isTrue();
    assertThat(body.path("meta").path("requestId").stringValue())
        .isNotBlank()
        .isEqualTo(LocalHttp.requestIdHeader(response));
    return body.path("data");
  }

  private static JsonNode listItem(JsonNode items, String id) {
    assertThat(items.isArray()).isTrue();
    for (int i = 0; i < items.size(); i++) {
      if (id.equals(items.get(i).path("id").stringValue())) {
        return items.get(i);
      }
    }
    throw new AssertionError("목록에 " + id + " 가 없다: " + items);
  }

  private static List<String> ids(JsonNode items) {
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      ids.add(items.get(i).path("id").stringValue());
    }
    return ids;
  }

  private static void assertMethodNotAllowed(
      HttpResponse<String> response, Set<String> allowed, String method) {
    LocalHttp.assertErrorEnvelope(response, 405, ErrorCode.METHOD_NOT_ALLOWED);
    Set<String> allow =
        response.headers().allValues("Allow").stream()
            .flatMap(value -> Arrays.stream(value.split(",")))
            .map(String::strip)
            .filter(value -> !value.isEmpty())
            .collect(Collectors.toSet());
    assertThat(allow).as("Allow (%s %s)", method, response.uri()).containsAll(allowed);
    assertThat(allow).doesNotContain(method);
  }

  // ---- 본문 ----

  /** 올바른 만들기 본문. 접속 시험은 닫힌 루프백 포트로 간다. password 가 null 이면 키를 넣지 않는다. */
  private static Map<String, Object> body(String name, @Nullable String password) {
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
    if (password != null) {
      body.put("password", password);
    }
    return body;
  }

  /** PostgreSQL 연결을 MariaDB 로 바꾸는 PUT 본문. */
  private static Map<String, Object> mariadb(String name, @Nullable String password, long version) {
    Map<String, Object> body = body(name, password);
    body.put("type", "MARIADB");
    body.put("options", Map.of());
    body.put("version", version);
    return body;
  }

  private static String json(Map<String, Object> body) {
    return JSON.writeValueAsString(body);
  }

  /** 실행마다 새로 만드는 시험 비밀번호. 만든 값은 모든 응답에서 찾는다. */
  private static String newPassword() {
    String password = "pw-" + UUID.randomUUID();
    SECRETS.add(password);
    return password;
  }

  private static Arguments invalid(
      String label, Consumer<Map<String, Object>> breakIt, String field, String message) {
    return Arguments.of(label, breakIt, ErrorCode.INVALID_PARAMETER, field, message);
  }

  private static Arguments unknownProperty(String key, Object value, String message) {
    return Arguments.of(
        "unknown property " + key,
        (Consumer<Map<String, Object>>) b -> b.put(key, value),
        ErrorCode.INVALID_REQUEST,
        null,
        message);
  }

  // ---- 저장소 ----

  private static JdbcClient jdbc() {
    return context.getBean(JdbcClient.class);
  }

  private record Counts(long connections, long options) {
    Counts plusOne() {
      return new Counts(connections + 1, options + 1);
    }
  }

  private record RowState(long version, String encrypted) {}

  private static Counts counts() {
    return new Counts(
        jdbc().sql("SELECT COUNT(*) FROM database_connection").query(Long.class).single(),
        jdbc().sql("SELECT COUNT(*) FROM database_connection_option").query(Long.class).single());
  }

  private static long rowsWithId(String id) {
    return jdbc()
        .sql("SELECT COUNT(*) FROM database_connection WHERE connection_id = :id")
        .param("id", id)
        .query(Long.class)
        .single();
  }

  private static RowState rowState(String id) {
    return new RowState(
        jdbc()
            .sql("SELECT row_version FROM database_connection WHERE connection_id = :id")
            .param("id", id)
            .query(Long.class)
            .single(),
        column(id, "encrypted_password"));
  }

  private static String column(String id, String column) {
    return jdbc()
        .sql("SELECT " + column + " FROM database_connection WHERE connection_id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  private static Map<String, Object> fullRow(String id) {
    return jdbc()
        .sql("SELECT * FROM database_connection WHERE connection_id = :id")
        .param("id", id)
        .query()
        .singleRow();
  }

  /** 조회 경로처럼 풀을 연다. 여는 순간에는 접속하지 않는다. */
  private static HikariConnectionPools openPool(String id) {
    HikariConnectionPools pools = context.getBean(HikariConnectionPools.class);
    context
        .getBean(ConnectionCatalog.class)
        .openPoolForQuery(new ConnectionId(id), Set.of(DatabaseType.POSTGRESQL), type -> {});
    assertThat(pools.isOpen(new ConnectionId(id))).isTrue();
    return pools;
  }

  /**
   * PostgreSQL 연결을 쓰는 SQL 정의 하나를 SQL 로 공개한다 (정의 0, 버전 1, 공개의 순서).
   *
   * @return 정의의 ID, 코드, 이름, 설명, SQL 이 모두 담은 글
   */
  private static String publishDefinition(String connectionId) {
    String mark = UUID.randomUUID().toString().replace("-", "");
    context
        .getBean(TransactionTemplate.class)
        .executeWithoutResult(
            status -> {
              for (String sql :
                  List.of(
                      "INSERT INTO sql_definition (definition_id, sql_code, connection_id,"
                          + " current_version, created_at) VALUES ('def-' || :mark, 'Code' || :mark,"
                          + " :connection, 0, '2026-12-25T00:00:00.000000Z')",
                      "INSERT INTO sql_definition_version (definition_id, version, sql_code,"
                          + " sql_name, description, connection_id, database_type, enabled,"
                          + " parameter_count, saved_at, sql_content) VALUES ('def-' || :mark, 1,"
                          + " 'Code' || :mark, '이름 ' || :mark, '설명 ' || :mark, :connection,"
                          + " 'POSTGRESQL', 1, 0, '2026-12-25T00:00:00.000000Z',"
                          + " 'SELECT x FROM t_' || :mark)",
                      "UPDATE sql_definition SET current_version = 1, connection_id = :connection"
                          + " WHERE definition_id = 'def-' || :mark")) {
                assertThat(
                        jdbc()
                            .sql(sql)
                            .param("mark", mark)
                            .param("connection", connectionId)
                            .update())
                    .isEqualTo(1);
              }
            });
    return mark;
  }

  private static void deleteDefinition(String mark) {
    jdbc()
        .sql("DELETE FROM sql_definition WHERE definition_id = 'def-' || :mark")
        .param("mark", mark)
        .update();
  }

  /**
   * 런타임을 거치지 않고 행을 쓴다. 저장 형식(CHECK)은 지키지만 도메인 규칙은 어길 수 있다. 암호문 자리는 형식만 맞춘 값이다 (이 행은 새 비밀번호로 다시
   * 저장되거나 지워진다).
   */
  private static void insertRow(String id, String name, String host) {
    jdbc()
        .sql(
            "INSERT INTO database_connection (connection_id, connection_name, name_key,"
                + " database_type, host, port, database_name, username, encrypted_password,"
                + " connect_timeout_millis, max_pool_size, enabled, row_version, created_at,"
                + " updated_at) VALUES (:id, :name, :nameKey, 'POSTGRESQL', :host, :port,"
                + " 'qh_app', 'qh_reader', 'qh1.k.AAAA', 2000, 2, 1, 1, :at, :at)")
        .param("id", id)
        .param("name", name)
        .param("nameKey", new ConnectionName(name).key())
        .param("host", host)
        .param("port", closedPort)
        .param("at", "2026-12-06T00:00:00.000000Z")
        .update();
  }

  private static void insertOption(String id, String option, String value) {
    jdbc()
        .sql(
            "INSERT INTO database_connection_option (connection_id, option_name, option_value)"
                + " VALUES (:id, :name, :value)")
        .param("id", id)
        .param("name", option)
        .param("value", value)
        .update();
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
