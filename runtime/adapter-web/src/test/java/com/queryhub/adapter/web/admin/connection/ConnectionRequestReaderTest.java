package com.queryhub.adapter.web.admin.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 연결 API 본문의 엄격한 읽기 (P1-09 F3, F4, AC4, AC5). 모든 오류는 원인이 없고, 메시지와 toString 에 요청의 값이 없다. field 는 고정된
 * API 필드 이름뿐이다. 실제 HTTP 와 TRACE 로그는 app 의 ConnectionParseErrorLeakTest 가 본다.
 */
class ConnectionRequestReaderTest {

  /** 따옴표 없이도 JSON 토큰으로 읽히는 표지. */
  private static final String MARK = "PwMarker77a1";

  /** 요청에 넣는 값. 어느 오류의 메시지에도 나오면 안 된다. */
  private static final List<String> VALUES =
      List.of(
          MARK,
          "918273645501",
          "736251409982",
          "99887766554433",
          "5519028377",
          "6617283940",
          "99999999999999999999");

  // ---- 읽을 수 없거나 객체가 아니거나 모르는 속성: INVALID_REQUEST, field 없음 ----

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"password\":\"" + MARK + "\",",
        "{\"password\": " + MARK + "}",
        "{\"name\":\"a\",\"password\":" + MARK + "}",
        "{\"name\":\"a\"} " + MARK,
        "{\"name\":\"a\"}{\"password\":\"" + MARK + "\"}",
        "{\"password\":\"" + MARK + "\",\"password\":\"x\"}",
        "{\"port\":12" + MARK + "}",
        "{\"name\":\"" + MARK + "\u0001\"}",
        "",
        "   \n",
        "[\"" + MARK + "\"]",
        "\"" + MARK + "\"",
        "918273645501",
        "true",
        "null",
        "{\"" + MARK + "\":\"" + MARK + "\"}",
        "{\"jdbcUrl\":\"jdbc:postgresql://h/" + MARK + "\"}",
        "{\"jdbcUrl\":{\"" + MARK + "\":1}}",
        "{\"encryptedPassword\":\"qh1.k." + MARK + "\"}",
        "{\"unknownProperties\":true}",
        "{\"version\":1}",
        "{\"version\":\"" + MARK + "\"}",
        "{\"name\":\"a\",\"port\":5432,\"extra\":null}"
      })
  void unreadableBodiesAndUnknownPropertiesAreAnInvalidRequestWithoutField(String json) {
    assertInvalidRequest(() -> ConnectionRequestReader.readCreate(stream(json)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"version\":1,\"password\":" + MARK + "}",
        "{\"version\":1,\"jdbcUrl\":\"" + MARK + "\"}",
        "{\"version\":1} " + MARK,
        "",
        "[]"
      })
  void updateUsesTheSameRulesForUnreadableBodies(String json) {
    assertInvalidRequest(() -> ConnectionRequestReader.readUpdate(stream(json)));
  }

  @Test
  void aMissingStreamIsAnInvalidRequest() {
    assertInvalidRequest(() -> ConnectionRequestReader.readCreate(null));
    assertInvalidRequest(() -> ConnectionRequestReader.readUpdate(null));
  }

  // ---- 형식이 틀린 값: INVALID_PARAMETER, field 는 그 API 필드 ----

  static Stream<Arguments> wrongTypes() {
    return Stream.of(
        // 정수 칸: JSON 정수만
        Arguments.of("port", "\"" + MARK + "\""),
        Arguments.of("port", "\"5432\""),
        Arguments.of("port", "\"\""),
        Arguments.of("port", "5432.7"),
        Arguments.of("port", "5432.0"),
        Arguments.of("port", "5e3"),
        Arguments.of("port", "99887766554433"),
        Arguments.of("port", "true"),
        Arguments.of("port", "{}"),
        Arguments.of("port", "[5432]"),
        Arguments.of("connectTimeoutSeconds", "\"10\""),
        Arguments.of("connectTimeoutSeconds", "10.5"),
        Arguments.of("maxPoolSize", "\"5\""),
        Arguments.of("maxPoolSize", "4.5519028377"),
        // 불리언 칸: true·false 만
        Arguments.of("enabled", "\"true\""),
        Arguments.of("enabled", "\"false\""),
        Arguments.of("enabled", "\"" + MARK + "\""),
        Arguments.of("enabled", "1"),
        Arguments.of("enabled", "0"),
        Arguments.of("enabled", "[true]"),
        // 문자열 칸: JSON 문자열만
        Arguments.of("name", "918273645501"),
        Arguments.of("name", "true"),
        Arguments.of("name", "{\"v\":\"" + MARK + "\"}"),
        Arguments.of("name", "[\"" + MARK + "\"]"),
        Arguments.of("type", "5"),
        Arguments.of("type", "false"),
        Arguments.of("host", "true"),
        Arguments.of("host", "1.5"),
        Arguments.of("host", "{\"v\":\"" + MARK + "\"}"),
        Arguments.of("databaseName", "7"),
        Arguments.of("username", "[]"),
        // 비밀번호: JSON 문자열만 (한 글자 문자열의 배열도 거부)
        Arguments.of("password", "736251409982"),
        Arguments.of("password", "1.5"),
        Arguments.of("password", "true"),
        Arguments.of("password", "{\"v\":\"" + MARK + "\"}"),
        Arguments.of("password", "[\"P\",\"w\"]"),
        Arguments.of("password", "[\"" + MARK + "\"]"),
        // 옵션: 문자열 값의 객체만
        Arguments.of("options", "\"" + MARK + "\""),
        Arguments.of("options", "5"),
        Arguments.of("options", "[]"),
        Arguments.of("options", "{\"sslmode\":6617283940}"),
        Arguments.of("options", "{\"sslmode\":true}"),
        Arguments.of("options", "{\"sslmode\":{\"v\":\"" + MARK + "\"}}"),
        Arguments.of("options", "{\"sslmode\":[\"" + MARK + "\"]}"));
  }

  @ParameterizedTest(name = "{0}={1}")
  @MethodSource("wrongTypes")
  void aWrongJsonTypeIsAFieldErrorOnCreateAndUpdate(String field, String value) {
    // 앞에 다른 필드를 하나 둔다(name 자신을 볼 때는 두 번 쓰면 중복 속성이라 빼고).
    String prefix = field.equals("name") ? "{" : "{\"name\":\"Sales\",";
    String json = prefix + "\"" + field + "\":" + value + "}";

    assertFieldError(() -> ConnectionRequestReader.readCreate(stream(json)), field);
    assertFieldError(() -> ConnectionRequestReader.readUpdate(stream(json)), field);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"" + MARK + "\"", "\"3\"", "3.5", "99999999999999999999", "true"})
  void aWrongVersionIsAFieldErrorOnUpdate(String value) {
    assertFieldError(
        () -> ConnectionRequestReader.readUpdate(stream("{\"version\":" + value + "}")), "version");
  }

  @Test
  void theFirstWrongValueDecidesTheField() {
    assertFieldError(
        () -> ConnectionRequestReader.readCreate(stream("{\"enabled\":\"x\",\"port\":\"y\"}")),
        "enabled");
  }

  // ---- 받는 본문 ----

  @Test
  void aFullBodyBindsEveryField() {
    CreateConnectionRequest request =
        ConnectionRequestReader.readCreate(
            stream(
                "{\"name\":\"Sales\",\"type\":\"POSTGRESQL\",\"host\":\"db-01\",\"port\":5432,"
                    + "\"databaseName\":\"sales\",\"username\":\"reader\",\"connectTimeoutSeconds\":10,"
                    + "\"maxPoolSize\":5,\"options\":{\"sslmode\":\"verify-full\"},\"enabled\":true,"
                    + "\"password\":\""
                    + MARK
                    + "\"}"));

    ConnectionInput input = ConnectionRequestMapper.toInput(request);
    assertThat(input)
        .isEqualTo(ConnectionRequestMapper.toInput(ConnectionRequestMapperTest.create().build()));
    assertThat(request.password()).containsExactly(MARK.toCharArray());
    assertThat(request.toString()).doesNotContain(MARK, "verify-full");
  }

  @Test
  void updateBindsTheVersionAndEveryOtherField() {
    UpdateConnectionRequest request =
        ConnectionRequestReader.readUpdate(
            stream(
                " {\"name\":\"Sales\",\"type\":\"POSTGRESQL\",\"host\":\"db-01\",\"port\":5432,"
                    + "\"databaseName\":\"sales\",\"username\":\"reader\",\"connectTimeoutSeconds\":10,"
                    + "\"maxPoolSize\":5,\"enabled\":false,\"version\":9007199254740993} \n"));

    assertThat(request.version()).isEqualTo(9007199254740993L);
    assertThat(request.enabled()).isFalse();
    assertThat(request.password()).isNull();
    assertThat(request.options()).isNull();
  }

  @Test
  void absentAndNullAreNullEverywhere() {
    CreateConnectionRequest empty = ConnectionRequestReader.readCreate(stream("{}"));
    CreateConnectionRequest nulls =
        ConnectionRequestReader.readCreate(
            stream(
                "{\"name\":null,\"type\":null,\"host\":null,\"port\":null,\"databaseName\":null,"
                    + "\"username\":null,\"connectTimeoutSeconds\":null,\"maxPoolSize\":null,"
                    + "\"options\":null,\"enabled\":null,\"password\":null}"));

    for (CreateConnectionRequest request : List.of(empty, nulls)) {
      assertThat(request.name()).isNull();
      assertThat(request.type()).isNull();
      assertThat(request.port()).isNull();
      assertThat(request.connectTimeoutSeconds()).isNull();
      assertThat(request.maxPoolSize()).isNull();
      assertThat(request.enabled()).isNull();
      assertThat(request.options()).isNull();
      assertThat(request.password()).isNull();
    }
  }

  @Test
  void rangesAreLeftToTheDomain() {
    CreateConnectionRequest request =
        ConnectionRequestReader.readCreate(
            stream("{\"port\":-1,\"connectTimeoutSeconds\":0,\"maxPoolSize\":2147483647}"));

    assertThat(request.port()).isEqualTo(-1);
    assertThat(request.connectTimeoutSeconds()).isZero();
    assertThat(request.maxPoolSize()).isEqualTo(Integer.MAX_VALUE);
  }

  @Test
  void aJsonStringBecomesThePasswordCharsAndAnEmptyStringAnEmptyArray() {
    assertThat(
            ConnectionRequestReader.readCreate(
                    stream("{\"password\":\"" + MARK + " \\u00e9\\ud83d\\ude00\\\"한\"}"))
                .password())
        .containsExactly((MARK + " é😀\"한").toCharArray());
    assertThat(ConnectionRequestReader.readUpdate(stream("{\"password\":\"\"}")).password())
        .isEmpty();
  }

  // ---- 비밀번호 배열의 수명 ----

  @Test
  void onSuccessTheOnlyPasswordArrayIsTheOneInTheRequest() {
    List<char[]> created = new ArrayList<>();

    CreateConnectionRequest request =
        ConnectionRequestReader.readCreate(
            stream("{\"password\":\"" + MARK + "\",\"port\":5432}"), created);

    assertThat(created).hasSize(1);
    assertThat(created.get(0)).isSameAs(request.password());
    assertThat(request.password()).containsExactly(MARK.toCharArray());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"password\":\"" + MARK + "\",\"port\":\"x\"}",
        "{\"password\":\"" + MARK + "\",\"jdbcUrl\":\"x\"}",
        "{\"password\":\"" + MARK + "\",\"password\":\"" + MARK + "\"}",
        "{\"password\":\"" + MARK + "\"} trailing",
        "{\"password\":\"" + MARK + "\",\"name\":"
      })
  void whenReadingFailsEveryPasswordArrayAlreadyMadeIsZeroed(String json) {
    List<char[]> created = new ArrayList<>();

    catchThrowableOfType(
        QueryHubException.class, () -> ConnectionRequestReader.readCreate(stream(json), created));

    assertThat(created).isNotEmpty();
    assertThat(created).allSatisfy(chars -> assertThat(chars).containsOnly('\0'));
  }

  // ---- 크기 상한 (cycle 2 RA2) ----

  /**
   * 본문 전체가 64 KiB 를 넘거나 문자열 값 하나가 4096 자를 넘으면 그 필드와 상관없이 400 INVALID_REQUEST(고정 메시지, field 없음, 원인
   * 없음)다. 공백으로 늘린 본문은 JSON 으로는 맞다.
   */
  @Test
  void bodiesOverTheSizeLimitsAreAnInvalidRequestWithoutField() {
    String over = "x".repeat(ConnectionRequestReader.MAX_STRING_CHARS + 1);
    List<String> bodies =
        List.of(
            "{\"password\":\"" + MARK + over + "\"}",
            "{\"name\":\"" + MARK + over + "\"}",
            "{\"host\":\"" + over + "\",\"password\":\"" + MARK + "\"}",
            "{\"options\":{\"sslmode\":\"" + MARK + over + "\"}}",
            padded("{\"password\":\"" + MARK + "\",\"name\":\"a\"", "}", 1));
    for (String json : bodies) {
      List<char[]> created = new ArrayList<>();
      assertInvalidRequest(() -> ConnectionRequestReader.readCreate(stream(json), created));
      assertThat(created).allSatisfy(chars -> assertThat(chars).containsOnly('\0'));
      assertInvalidRequest(() -> ConnectionRequestReader.readUpdate(stream(json)));
    }
  }

  /** 경계: 꼭 64 KiB 인 본문과 꼭 4096 자인 문자열 값은 읽힌다 (길이 규칙은 도메인이 정한다). */
  @Test
  void bodiesAtTheSizeLimitsAreRead() {
    String atLimit = "y".repeat(ConnectionRequestReader.MAX_STRING_CHARS);

    assertThat(ConnectionRequestReader.readCreate(stream("{\"name\":\"" + atLimit + "\"}")).name())
        .isEqualTo(atLimit);
    assertThat(
            ConnectionRequestReader.readCreate(
                    stream("{\"password\":\"" + atLimit + "\"}"), new ArrayList<>())
                .password())
        .hasSize(ConnectionRequestReader.MAX_STRING_CHARS);
    String exactly = padded("{\"name\":\"a\"", "}", 0);
    assertThat(exactly.getBytes(StandardCharsets.UTF_8))
        .hasSize((int) ConnectionRequestReader.MAX_BODY_BYTES);
    assertThat(ConnectionRequestReader.readUpdate(stream(exactly)).name()).isEqualTo("a");
  }

  /** RA3: 성공해도 실패해도 요청 스트림을 닫지 않는다 (AUTO_CLOSE_SOURCE 끔). */
  @Test
  void theRequestStreamIsNeverClosed() {
    for (String json : List.of("{\"name\":\"a\"}", "{\"name\":", "{\"port\":\"x\"}")) {
      CloseRecording body = new CloseRecording(json);
      catchThrowableOfType(QueryHubException.class, () -> ConnectionRequestReader.readCreate(body));
      assertThat(body.closed).as("%s", json).isFalse();
    }
  }

  @Test
  void theFieldListsAreTheApiFieldNames() {
    assertThat(ConnectionRequestReader.UPDATE_FIELDS)
        .containsExactlyInAnyOrderElementsOf(ConnectionRequestMapper.API_FIELDS);
    assertThat(ConnectionRequestReader.CREATE_FIELDS)
        .containsExactlyInAnyOrder(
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
            "password");
  }

  // ---- 도우미 ----

  /** head + 공백 + tail 이 꼭 MAX_BODY_BYTES + extra 바이트인 본문. */
  private static String padded(String head, String tail, int extra) {
    int spaces =
        (int) ConnectionRequestReader.MAX_BODY_BYTES
            + extra
            - head.getBytes(StandardCharsets.UTF_8).length
            - tail.getBytes(StandardCharsets.UTF_8).length;
    return head + " ".repeat(spaces) + tail;
  }

  /** close 가 불렸는지 남기는 본문. */
  private static final class CloseRecording extends ByteArrayInputStream {
    private boolean closed;

    CloseRecording(String json) {
      super(json.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
      closed = true;
    }
  }

  private static InputStream stream(String json) {
    return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
  }

  private static void assertInvalidRequest(Runnable read) {
    QueryHubException e = catchThrowableOfType(QueryHubException.class, read::run);

    assertThat(e).as("예외").isNotNull().isExactlyInstanceOf(QueryHubException.class);
    assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
    assertThat(e.clientMessage()).isEqualTo(ErrorCode.INVALID_REQUEST.defaultMessage());
    assertNoValueAndNoCause(e);
  }

  private static void assertFieldError(Runnable read, String field) {
    ConnectionCatalogException e =
        catchThrowableOfType(ConnectionCatalogException.class, read::run);

    assertThat(e).as("예외").isNotNull();
    assertThat(e.kind()).isEqualTo(Kind.INVALID_SETTINGS);
    assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    assertThat(e.field()).isEqualTo(field);
    assertThat(e.clientMessage())
        .isEqualTo(ConnectionCatalogException.invalidSettings(field).clientMessage());
    assertThat(ConnectionRequestMapper.apiError(e).field()).isEqualTo(field);
    assertNoValueAndNoCause(e);
  }

  private static void assertNoValueAndNoCause(QueryHubException e) {
    assertThat(e.getCause()).as("원인").isNull();
    assertThat(e.getSuppressed()).isEmpty();
    for (String value : VALUES) {
      assertThat(e.toString()).doesNotContain(value);
      assertThat(e.clientMessage()).doesNotContain(value);
    }
  }
}
