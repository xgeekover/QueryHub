package com.queryhub.adapter.web.admin.connection;

import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.PropertyBindingException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

/**
 * 연결 API 의 POST·PUT 본문을 읽는다 (P1-09 F3, F4, AC4, AC5). 컨트롤러는 본문을 Spring 의 메시지 변환기가 아니라 이 클래스로 읽는다.
 *
 * <p>까닭은 로그다. Spring MVC 는 처리한 예외마다 DEBUG 로 {@code Resolved [<예외의 toString>]} 을, TRACE 로 예외 처리기의
 * 인자({@code Arguments: [<예외>]})를 남긴다. Jackson 의 오류 메시지는 요청의 문자열을 담는다(정수 칸의 문자열 값, 따옴표 없는 토큰 등). 또
 * 변환기가 읽은 본문은 DEBUG·TRACE 로 {@code Read "..." to [<본문>]} 에 남는다(byte[] 본문이면 바이트 값이 그대로 찍힌다). 이 클래스는
 * 요청 스트림에서 바로 읽고, Jackson 의 예외를 원인을 붙이지 않은 고정 메시지의 예외로 바꾼다. 그래서 요청의 값은 예외에도 로그에도 닿지 않는다.
 *
 * <p>Spring Boot 의 전역 JsonMapper 는 쓰지 않는다(모르는 속성을 무시하고 스칼라를 바꿔 읽는다). 이 클래스의 JsonMapper 는 엄격하다:
 *
 * <ul>
 *   <li>모르는 속성, 같은 속성 두 번, 객체 뒤의 토큰은 거부한다.
 *   <li>정수 칸(port, connectTimeoutSeconds, maxPoolSize, version)은 JSON 정수만 받는다. 소수, 문자열, 범위 밖의 수는
 *       거부한다.
 *   <li>enabled 는 JSON true·false 만 받는다. 문자열 칸(name, type, host, databaseName, username, options 의
 *       값)은 JSON 문자열만 받는다. password 는 JSON 문자열만 받아 char[] 로 바로 옮긴다(String 사본을 만들지 않는다).
 *   <li>null 은 어느 칸에서나 "없음"이다. 없는 필드의 규칙은 {@link ConnectionRequestMapper} 가 정한다.
 *   <li>크기 상한 (cycle 2 RA2, Jackson StreamReadConstraints): 본문 전체 {@link #MAX_BODY_BYTES}(64 KiB),
 *       문자열 값 하나 {@link #MAX_STRING_CHARS}(4096 자). 넘으면 거기서 읽기를 멈추고 400 INVALID_REQUEST(고정 메시지,
 *       field 없음)다. 필드 한도 안의 본문은 이스케이프 없는 UTF-8 로 써도 약 56 KiB 를 넘지 않고(옵션 32 개의 값 512 자가 대부분), 문자열
 *       상한은 가장 긴 필드(비밀번호 1024 자)의 네 배라서 4096 자 이하의 한도 초과는 지금처럼 그 필드의 오류다.
 *   <li>요청 스트림은 닫지 않는다({@code StreamReadFeature.AUTO_CLOSE_SOURCE} 끔). 스트림은 서블릿 컨테이너의 것이다.
 * </ul>
 *
 * <p>오류: 형식이 틀린 값의 위치가 이 본문의 필드이면 400 INVALID_PARAMETER 와 그 API 필드 이름(field 는 이 클래스의 고정 목록에서만 온다).
 * 그 밖의 모든 것(읽을 수 없는 JSON, 빈 본문, 객체가 아닌 본문, 모르는 속성, 같은 속성 두 번)은 400 INVALID_REQUEST 이고 field 가 없다.
 * 실패하면 그때까지 만든 비밀번호 배열을 0 으로 덮는다.
 */
final class ConnectionRequestReader {

  /** PUT 본문의 필드: API 필드 이름 전부. field 로 쓸 수 있는 이름은 이 목록과 {@link #CREATE_FIELDS} 뿐이다. */
  static final Set<String> UPDATE_FIELDS = ConnectionRequestMapper.API_FIELDS;

  /** POST 본문의 필드: version 을 뺀 API 필드 이름. POST 의 version 은 모르는 속성이다. */
  static final Set<String> CREATE_FIELDS = without(UPDATE_FIELDS, "version");

  /** 한 번 읽는 동안 만든 비밀번호 배열을 모으는 목록의 속성 키. */
  private static final Object PASSWORDS = new Object();

  /** 본문 전체의 상한 (RA2). */
  static final long MAX_BODY_BYTES = 64 * 1024;

  /** 문자열 값 하나의 상한 (RA2): 가장 긴 필드(비밀번호)의 네 배. */
  static final int MAX_STRING_CHARS = 4 * ConnectionPassword.MAX_LENGTH;

  private static final JsonMapper STRICT =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder()
                          .maxDocumentLength(MAX_BODY_BYTES)
                          .maxStringLength(MAX_STRING_CHARS)
                          .build())
                  .build())
          .disable(StreamReadFeature.AUTO_CLOSE_SOURCE)
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          // 문자열 칸에 수나 불리언이 오면 문자열로 바꾸지 않고 거부한다.
          .withCoercionConfig(
              LogicalType.Textual,
              config ->
                  config
                      .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                      .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                      .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
          .addModule(new SimpleModule().addDeserializer(char[].class, new PasswordChars()))
          .build();

  private static final ObjectReader CREATE = STRICT.readerFor(CreateConnectionRequest.class);
  private static final ObjectReader UPDATE = STRICT.readerFor(UpdateConnectionRequest.class);

  private ConnectionRequestReader() {}

  /**
   * POST 본문을 읽는다. 스트림은 닫지 않는다(요청의 것이다, AUTO_CLOSE_SOURCE 끔).
   *
   * @throws ConnectionCatalogException INVALID_SETTINGS: 필드 값의 JSON 형식이 틀렸다 (field 는 그 필드)
   * @throws QueryHubException INVALID_REQUEST: 그 밖의 읽기 실패 (field 없음)
   */
  static CreateConnectionRequest readCreate(@Nullable InputStream body) {
    return readCreate(body, new ArrayList<>());
  }

  /** {@link #readCreate(InputStream)} 와 같고, 읽는 동안 만든 비밀번호 배열을 {@code passwords} 에 모은다 (시험용). */
  static CreateConnectionRequest readCreate(@Nullable InputStream body, List<char[]> passwords) {
    return read(CREATE, body, CREATE_FIELDS, passwords);
  }

  /**
   * PUT 본문을 읽는다. 오류 규칙은 {@link #readCreate} 와 같고 version 도 필드다.
   *
   * @throws ConnectionCatalogException INVALID_SETTINGS: 필드 값의 JSON 형식이 틀렸다 (field 는 그 필드)
   * @throws QueryHubException INVALID_REQUEST: 그 밖의 읽기 실패 (field 없음)
   */
  static UpdateConnectionRequest readUpdate(@Nullable InputStream body) {
    return readUpdate(body, new ArrayList<>());
  }

  /** {@link #readUpdate(InputStream)} 와 같고, 읽는 동안 만든 비밀번호 배열을 {@code passwords} 에 모은다 (시험용). */
  static UpdateConnectionRequest readUpdate(@Nullable InputStream body, List<char[]> passwords) {
    return read(UPDATE, body, UPDATE_FIELDS, passwords);
  }

  private static <T extends ConnectionFields> T read(
      ObjectReader reader, @Nullable InputStream body, Set<String> fields, List<char[]> passwords) {
    if (body == null) {
      throw invalidRequest();
    }
    T request = null;
    try {
      request = reader.withAttribute(PASSWORDS, passwords).readValue(body);
    } catch (JacksonException e) {
      // 원인으로도 붙이지 않는다: 메시지에 요청의 값이 있을 수 있다.
      throw translate(e, fields);
    } finally {
      // 결과가 가진 배열만 남긴다(호출한 쪽이 지운다). 실패했거나 버려진 배열은 지금 지운다.
      char[] kept = request == null ? null : request.password();
      for (char[] chars : passwords) {
        if (chars != kept) {
          Arrays.fill(chars, '\0');
        }
      }
    }
    if (request == null) {
      // 본문이 JSON null 이다.
      throw invalidRequest();
    }
    return request;
  }

  /**
   * Jackson 의 예외를 응답할 예외로 바꾼다. 결과에는 원인도 요청의 값도 없다. field 는 {@code fields} 에 있는 이름일 때만 붙는다.
   *
   * <p>크기 상한을 넘은 본문({@code StreamConstraintsException})은 형식 오류가 아니라서 INVALID_REQUEST 다. 모르는
   * 속성({@link PropertyBindingException})은 그 이름이 이 본문의 필드와 같아도(예: POST 의 version) INVALID_REQUEST 다.
   * 값의 형식 오류({@link MismatchedInputException}, 범위 밖의 수 {@link InputCoercionException})만 field 를
   * 얻는다. 읽을 수 없는 JSON 은 위치가 필드 안이어도 INVALID_REQUEST 다.
   */
  static QueryHubException translate(JacksonException e, Set<String> fields) {
    if (e instanceof PropertyBindingException
        || !(e instanceof MismatchedInputException || e instanceof InputCoercionException)) {
      return invalidRequest();
    }
    List<JacksonException.Reference> path = e.getPath();
    String field = path.isEmpty() ? null : path.get(0).getPropertyName();
    if (field == null || !fields.contains(field)) {
      return invalidRequest();
    }
    return ConnectionCatalogException.invalidSettings(field);
  }

  private static QueryHubException invalidRequest() {
    return new QueryHubException(ErrorCode.INVALID_REQUEST);
  }

  private static Set<String> without(Set<String> base, String removed) {
    List<String> rest = new ArrayList<>(base);
    rest.remove(removed);
    return Set.copyOf(rest);
  }

  /**
   * 비밀번호: JSON 문자열만 받아 파서의 문자 버퍼에서 char[] 로 바로 옮긴다. 배열(한 글자 문자열의 목록), 수, 객체는 형식 오류다. 만든 배열은 읽기가
   * 실패하면 {@link #read} 가 지우도록 목록에 넣는다. null 은 Jackson 이 이 클래스를 부르기 전에 null 로 처리한다.
   */
  private static final class PasswordChars extends StdDeserializer<char[]> {

    PasswordChars() {
      super(char[].class);
    }

    @Override
    public char[] deserialize(JsonParser p, DeserializationContext ctxt) {
      if (!p.hasToken(JsonToken.VALUE_STRING)) {
        return (char[]) ctxt.handleUnexpectedToken(char[].class, p);
      }
      // 버퍼를 먼저 얻는다(아직 다 읽지 않은 문자열을 끝까지 읽는다). 그다음 위치와 길이.
      char[] buffer = p.getStringCharacters();
      int offset = p.getStringOffset();
      char[] chars = Arrays.copyOfRange(buffer, offset, offset + p.getStringLength());
      @SuppressWarnings("unchecked")
      List<char[]> passwords = (List<char[]>) ctxt.getAttribute(PASSWORDS);
      if (passwords != null) {
        passwords.add(chars);
      }
      return chars;
    }
  }
}
