package com.queryhub.adapter.web.admin.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.queryhub.adapter.web.common.requestid.RequestIds;
import com.queryhub.adapter.web.common.response.ErrorEnvelope;
import com.queryhub.adapter.web.common.response.SuccessEnvelope;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionPools;
import com.queryhub.application.connection.ConnectionRepository;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.DatabaseProvider;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.connection.TestConnectionUseCase;
import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.secret.SecretCipherException;
import com.queryhub.application.secret.SecretContext;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.ServletWebRequest;

/**
 * 컨트롤러 메서드를 애플리케이션 컨텍스트 없이 부른다. 카탈로그는 진짜이고 저장소, 암호기, Provider, 풀은 메모리 가짜다. 실제 HTTP 경로(보안 체인, JSON,
 * 415/405, /error)는 app 의 연결 API 테스트가 본다.
 */
class ConnectionAdminControllerTest {

  private static final String SECRET = "pw-marker-3e8b";

  private final MemoryRepository repository = new MemoryRepository();
  private final PlainCipher cipher = new PlainCipher();
  private final ConnectionAdminController controller =
      new ConnectionAdminController(
          provider(
              new ConnectionCatalog(
                  repository,
                  cipher,
                  new TestConnectionUseCase(List.of(new UnreachablePostgres())),
                  new NoPools())));
  private final MockHttpServletRequest servletRequest = new MockHttpServletRequest();

  ConnectionAdminControllerTest() {
    servletRequest.setAttribute(RequestIds.ATTRIBUTE, "req-7");
  }

  @Test
  void createIs201WithLocationAndWipesThePassword() {
    char[] password = SECRET.toCharArray();
    CreateConnectionRequest body = withPassword(password);

    ResponseEntity<SuccessEnvelope<ConnectionResponse>> response =
        controller.create(body, servletRequest);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    ConnectionResponse created = response.getBody().data();
    assertThat(response.getHeaders().getLocation())
        .hasToString("/admin/api/v1/connections/" + created.id());
    assertThat(created.version()).isEqualTo(1L);
    assertThat(response.getBody().meta().requestId()).isEqualTo("req-7");
    assertThat(cipher.lastPlaintext).isEqualTo(SECRET);
    assertThat(password).as("요청의 char[] 는 0 으로 덮였다").containsOnly('\0');
  }

  @Test
  void theHttpHandlersReadTheJsonStreamStrictly() {
    String json =
        "{\"name\":\"Sales\",\"type\":\"POSTGRESQL\",\"host\":\"db-01\",\"port\":5432,"
            + "\"databaseName\":\"sales\",\"username\":\"reader\",\"connectTimeoutSeconds\":10,"
            + "\"maxPoolSize\":5,\"enabled\":true,\"password\":\""
            + SECRET
            + "\"}";

    ResponseEntity<SuccessEnvelope<ConnectionResponse>> created =
        controller.create(stream(json), servletRequest);

    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(cipher.lastPlaintext).isEqualTo(SECRET);
    String id = created.getBody().data().id();
    String update = json.replace("\"password\":\"" + SECRET + "\"", "\"version\":1");
    assertThat(controller.update(id, stream(update), servletRequest).data().version())
        .isEqualTo(2L);
  }

  @Test
  void aBadBodyIsRejectedBeforeTheCatalogAndTheIdAreLookedAt() {
    ConnectionAdminController withoutStore =
        new ConnectionAdminController(
            new StaticListableBeanFactory().getBeanProvider(ConnectionCatalog.class));

    ConnectionCatalogException wrongType =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> withoutStore.create(stream("{\"port\":\"" + SECRET + "\"}"), servletRequest));
    assertThat(wrongType.field()).isEqualTo("port");
    assertThat(wrongType.getCause()).isNull();

    QueryHubException malformed =
        catchThrowableOfType(
            QueryHubException.class,
            () -> withoutStore.update("-not-an-id", stream("{\"version\":1,"), servletRequest));
    assertThat(malformed.errorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
    assertThat(malformed.getCause()).isNull();
    assertThat(repository.rows).isEmpty();
  }

  @Test
  void aFailedCreateStillWipesThePassword() {
    char[] password = SECRET.toCharArray();
    ConnectionRequestMapperTest.Builder builder = ConnectionRequestMapperTest.create();
    builder.password = password;
    builder.host = "bad host!";

    ConnectionCatalogException e =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> controller.create(builder.build(), servletRequest));

    assertThat(e.field()).isEqualTo("host");
    assertThat(password).containsOnly('\0');
    assertThat(repository.rows).isEmpty();
  }

  @Test
  void getListUpdateDeleteAndTestGoThroughTheCatalog() {
    String id =
        controller.create(withPassword(SECRET.toCharArray()), servletRequest).getBody().data().id();

    assertThat(controller.get(id, servletRequest).data().name()).isEqualTo("Sales");
    assertThat(controller.list(servletRequest).data())
        .singleElement()
        .satisfies(item -> assertThat(item.valid()).isTrue());

    char[] newPassword = (SECRET + "-2").toCharArray();
    ConnectionResponse updated =
        controller.update(id, update(newPassword, 1L, "db-02"), servletRequest).data();
    assertThat(updated.version()).isEqualTo(2L);
    assertThat(updated.host()).isEqualTo("db-02");
    assertThat(cipher.lastPlaintext).isEqualTo(SECRET + "-2");
    assertThat(newPassword).containsOnly('\0');

    ConnectionTestResponse tested = controller.test(id, servletRequest).data();
    assertThat(tested.succeeded()).isFalse();
    assertThat(tested.failureKind()).isEqualTo("UNREACHABLE");
    assertThat(tested.warnings()).as("P1-12c F19: 실패의 warnings").isEmpty();

    ResponseEntity<Void> deleted = controller.delete(id);
    assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(deleted.getBody()).isNull();
    assertThat(
            catchThrowableOfType(
                    ConnectionCatalogException.class, () -> controller.get(id, servletRequest))
                .kind())
        .isEqualTo(Kind.NOT_FOUND);
  }

  @Test
  void updateWithoutANewPasswordFollowsThePolicy() {
    String id =
        controller.create(withPassword(SECRET.toCharArray()), servletRequest).getBody().data().id();

    ConnectionCatalogException hostChanged =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> controller.update(id, update(null, 1L, "db-02"), servletRequest));
    assertThat(hostChanged.kind()).isEqualTo(Kind.PASSWORD_REQUIRED);

    ConnectionCatalogException stale =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> controller.update(id, update(null, 9L, "db-01"), servletRequest));
    assertThat(stale.kind()).isEqualTo(Kind.VERSION_CONFLICT);

    assertThat(controller.update(id, update(null, 1L, "db-01"), servletRequest).data().version())
        .isEqualTo(2L);
  }

  @ParameterizedTest
  @ValueSource(strings = {"-starts-with-dash", "has space", "has.dot", "%2e", ""})
  void aMalformedIdIsTheSameNotFoundAsAMissingId(String id) {
    List<Runnable> calls =
        List.of(
            () -> controller.get(id, servletRequest),
            () -> controller.delete(id),
            () -> controller.test(id, servletRequest),
            () -> controller.update(id, update(null, 1L, "db-01"), servletRequest));

    for (Runnable call : calls) {
      ConnectionCatalogException e =
          catchThrowableOfType(ConnectionCatalogException.class, call::run);
      assertThat(e.kind()).isEqualTo(Kind.NOT_FOUND);
      assertThat(e.getMessage()).doesNotContain(id.isEmpty() ? "\0" : id);
    }
    assertThat(
            catchThrowableOfType(
                    ConnectionCatalogException.class,
                    () -> controller.get("missing-1", servletRequest))
                .kind())
        .isEqualTo(Kind.NOT_FOUND);
  }

  @Test
  void withoutACatalogEveryHandlerIsAnInternalErrorAndThePasswordIsWiped() {
    ConnectionAdminController withoutStore =
        new ConnectionAdminController(
            new StaticListableBeanFactory().getBeanProvider(ConnectionCatalog.class));
    char[] createPassword = SECRET.toCharArray();
    char[] updatePassword = SECRET.toCharArray();

    List<Runnable> calls =
        List.of(
            () -> withoutStore.list(servletRequest),
            () -> withoutStore.create(withPassword(createPassword), servletRequest),
            () -> withoutStore.get("c-1", servletRequest),
            () -> withoutStore.update("c-1", update(updatePassword, 1L, "db-01"), servletRequest),
            () -> withoutStore.delete("c-1"),
            () -> withoutStore.test("c-1", servletRequest));

    for (Runnable call : calls) {
      QueryHubException e = catchThrowableOfType(QueryHubException.class, call::run);
      assertThat(e).isNotInstanceOf(ConnectionCatalogException.class);
      assertThat(e.errorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
    assertThat(createPassword).containsOnly('\0');
    assertThat(updatePassword).containsOnly('\0');
  }

  @Test
  void theHandlerAddsTheApiFieldName() {
    ResponseEntity<ErrorEnvelope> response =
        controller.handleConnectionCatalogException(
            ConnectionCatalogException.invalidSettings("connectTimeout"), webRequest());

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    ErrorEnvelope.Detail error = response.getBody().error();
    assertThat(error.code()).isEqualTo("INVALID_PARAMETER");
    assertThat(error.field()).isEqualTo("connectTimeoutSeconds");
    assertThat(error.message()).endsWith("필드: connectTimeoutSeconds");
    assertThat(error.requestId()).isEqualTo("req-7");
  }

  @Test
  void theHandlerUsesTheF6StatusesAndAddsNoFieldForStateFailures() {
    Map<Kind, HttpStatus> expected = new LinkedHashMap<>();
    expected.put(Kind.NOT_FOUND, HttpStatus.NOT_FOUND);
    expected.put(Kind.NAME_TAKEN, HttpStatus.CONFLICT);
    expected.put(Kind.VERSION_CONFLICT, HttpStatus.CONFLICT);
    expected.put(Kind.CONNECTION_IN_USE, HttpStatus.CONFLICT);
    expected.put(Kind.STORE_BUSY, HttpStatus.SERVICE_UNAVAILABLE);
    expected.put(Kind.STORE_FAILED, HttpStatus.INTERNAL_SERVER_ERROR);
    expected.put(Kind.PASSWORD_REQUIRED, HttpStatus.BAD_REQUEST);
    expected.put(Kind.PASSWORD_KEY_UNKNOWN, HttpStatus.CONFLICT);
    expected.put(Kind.PASSWORD_DAMAGED, HttpStatus.CONFLICT);
    expected.put(Kind.UNSUPPORTED_DATABASE_TYPE, HttpStatus.BAD_REQUEST);

    expected.forEach(
        (kind, status) -> {
          ResponseEntity<ErrorEnvelope> response =
              controller.handleConnectionCatalogException(
                  ConnectionCatalogException.of(kind), webRequest());
          assertThat(response.getStatusCode()).as("%s", kind).isEqualTo(status);
          assertThat(response.getBody().error().code()).isEqualTo(kind.errorCode().name());
          assertThat(response.getBody().error().message()).isEqualTo(kind.message());
          assertThat(response.getBody().error().field()).as("%s", kind).isNull();
        });
  }

  @Test
  void theHandlerPointsStoredRowAndOptionAndPasswordFailuresAtTheirField() {
    assertThat(fieldOf(ConnectionCatalogException.storedConnectionInvalid("options")))
        .isEqualTo("options");
    assertThat(fieldOf(ConnectionCatalogException.optionRejected("socketFactory")))
        .isEqualTo("options");
    assertThat(fieldOf(ConnectionCatalogException.of(Kind.INVALID_PASSWORD))).isEqualTo("password");
  }

  // ---- 도우미 ----

  private String fieldOf(ConnectionCatalogException exception) {
    return controller
        .handleConnectionCatalogException(exception, webRequest())
        .getBody()
        .error()
        .field();
  }

  private static InputStream stream(String json) {
    return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
  }

  private ServletWebRequest webRequest() {
    return new ServletWebRequest(servletRequest, new MockHttpServletResponse());
  }

  private static ObjectProvider<ConnectionCatalog> provider(ConnectionCatalog catalog) {
    return new StaticListableBeanFactory(Map.of("connectionCatalog", catalog))
        .getBeanProvider(ConnectionCatalog.class);
  }

  private static CreateConnectionRequest withPassword(char[] password) {
    ConnectionRequestMapperTest.Builder builder = ConnectionRequestMapperTest.create();
    builder.options = null;
    builder.password = password;
    return builder.build();
  }

  private static UpdateConnectionRequest update(char[] password, Long version, String host) {
    return new UpdateConnectionRequest(
        "Sales", "POSTGRESQL", host, 5432, "sales", "reader", 10, 5, null, true, password, version);
  }

  /** 메모리 저장소. 이름 키와 버전은 카탈로그가 넘긴 그대로 둔다. */
  private static final class MemoryRepository implements ConnectionRepository {
    final Map<ConnectionId, StoredConnectionRow> rows = new LinkedHashMap<>();
    private final Instant now = Instant.parse("2026-12-06T00:00:00Z");

    @Override
    public StoredConnectionRow insert(ConnectionId id, StoredConnectionRow.Values values) {
      StoredConnectionRow row = new StoredConnectionRow(id, values, 1, now, now);
      rows.put(id, row);
      return row;
    }

    @Override
    public Optional<StoredConnectionRow> find(ConnectionId id) {
      return Optional.ofNullable(rows.get(id));
    }

    @Override
    public List<StoredConnectionRow> findAll() {
      return new ArrayList<>(rows.values());
    }

    @Override
    public StoredConnectionRow update(
        ConnectionId id, long expectedVersion, StoredConnectionRow.Values values) {
      StoredConnectionRow current = rows.get(id);
      if (current == null) {
        throw new ConnectionStoreException(ConnectionStoreException.Kind.NOT_FOUND);
      }
      if (current.version() != expectedVersion) {
        throw new ConnectionStoreException(ConnectionStoreException.Kind.VERSION_CONFLICT);
      }
      StoredConnectionRow row =
          new StoredConnectionRow(id, values, expectedVersion + 1, current.createdAt(), now);
      rows.put(id, row);
      return row;
    }

    @Override
    public boolean replaceEncryptedPassword(
        ConnectionId id, long expectedVersion, String expectedEncrypted, String newEncrypted) {
      throw new UnsupportedOperationException("관리 API 는 다시 암호화를 부르지 않는다");
    }

    @Override
    public void delete(ConnectionId id) {
      if (rows.remove(id) == null) {
        throw new ConnectionStoreException(ConnectionStoreException.Kind.NOT_FOUND);
      }
    }
  }

  /** 평문을 기억하는 가짜 암호기. 저장 값은 문맥과 평문을 이은 것이다 (테스트 밖에서 쓰지 않는다). */
  private static final class PlainCipher implements SecretCipher {
    String lastPlaintext;

    @Override
    public String encrypt(String plaintext, SecretContext context) {
      return encrypt(plaintext.toCharArray(), context);
    }

    @Override
    public String encrypt(char[] plaintext, SecretContext context) {
      lastPlaintext = new String(plaintext);
      return "qh1.test." + context.hashCode() + "." + lastPlaintext;
    }

    @Override
    public String decrypt(String stored, SecretContext context) {
      return new String(decryptChars(stored, context));
    }

    @Override
    public char[] decryptChars(String stored, SecretContext context) {
      return stored.substring(stored.indexOf('.', "qh1.test.".length()) + 1).toCharArray();
    }

    @Override
    public boolean needsReencryption(String stored) {
      keyId(stored);
      return false;
    }

    /** 이 가짜가 만든 값({@code qh1.test.…})의 키 ID 는 {@code test} 다. 다른 값은 진짜 암호기처럼 MALFORMED 다. */
    @Override
    public String keyId(String stored) {
      if (stored == null || !stored.startsWith("qh1.test.")) {
        throw new SecretCipherException(SecretCipherException.Reason.MALFORMED);
      }
      return "test";
    }

    @Override
    public String reencrypt(String stored, SecretContext context) {
      return stored;
    }
  }

  /** PostgreSQL 만 지원하고 시험은 늘 UNREACHABLE 인 Provider. TLS 순서가 없어 TLS 비교는 하지 않는다. */
  private static final class UnreachablePostgres implements DatabaseProvider {
    @Override
    public DatabaseType type() {
      return DatabaseType.POSTGRESQL;
    }

    @Override
    public ConnectionTestResult testConnection(
        ConnectionSettings settings, ConnectionPassword password) {
      return ConnectionTestResult.failure(ConnectionFailureKind.UNREACHABLE, Duration.ofMillis(5));
    }

    @Override
    public void checkSettings(ConnectionSettings settings) {}

    @Override
    public Optional<TlsModeOrder> tlsModeOrder() {
      return Optional.empty();
    }
  }

  private static final class NoPools implements ConnectionPools {
    @Override
    public void open(ConnectionId id, ConnectionSettings settings, ConnectionPassword password) {}

    @Override
    public boolean ensureOpen(
        ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password) {
      return false;
    }

    @Override
    public void close(ConnectionId id) {}

    @Override
    public boolean closeIfVersion(ConnectionId id, long version) {
      return false;
    }

    @Override
    public boolean isOpen(ConnectionId id) {
      return false;
    }

    @Override
    public void closeAll() {}
  }
}
