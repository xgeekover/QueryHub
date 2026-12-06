package com.queryhub.adapter.web.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.queryhub.adapter.web.common.requestid.RequestIds;
import com.queryhub.adapter.web.common.response.ErrorEnvelope;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.ServletWebRequest;

/** 애플리케이션 컨텍스트 없이 처리기 메서드를 직접 부르는 단위 테스트. 실제 HTTP 경로는 app 의 ErrorFormatTest 가 검증한다. */
class GlobalExceptionHandlerTest {

  private static final String SECRET = "secret-marker-7f3a";

  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
  private final MockHttpServletRequest servletRequest = new MockHttpServletRequest();
  private final ServletWebRequest request =
      new ServletWebRequest(servletRequest, new MockHttpServletResponse());

  private final Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  private Level previousLevel;

  GlobalExceptionHandlerTest() {
    servletRequest.setAttribute(RequestIds.ATTRIBUTE, "req-1");
  }

  @BeforeEach
  void captureHandlerLogger() {
    previousLevel = logger.getLevel();
    logger.setLevel(Level.INFO);
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void releaseHandlerLogger() {
    logger.detachAppender(appender);
    appender.stop();
    logger.setLevel(previousLevel);
  }

  @Test
  void methodNotAllowedKeepsTheAllowHeader() throws Exception {
    ResponseEntity<Object> response =
        handler.handleException(
            new HttpRequestMethodNotSupportedException("DELETE", List.of("GET")), request);

    assertThat(response).isNotNull();
    assertThat(response.getStatusCode().value()).isEqualTo(405);
    assertThat(response.getHeaders().getFirst(HttpHeaders.ALLOW)).contains("GET");
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertError(response.getBody(), ErrorCode.METHOD_NOT_ALLOWED);
  }

  @Test
  void unsupportedMediaTypeBecomes415() throws Exception {
    ResponseEntity<Object> response =
        handler.handleException(
            new HttpMediaTypeNotSupportedException(
                MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)),
            request);

    assertThat(response).isNotNull();
    assertThat(response.getStatusCode().value()).isEqualTo(415);
    assertError(response.getBody(), ErrorCode.UNSUPPORTED_MEDIA_TYPE);
  }

  @Test
  void queryHubExceptionUsesTheMappedStatusAndTheClientMessage() {
    ResponseEntity<ErrorEnvelope> response =
        handler.handleQueryHubException(
            new QueryHubException(
                ErrorCode.INVALID_PARAMETER,
                "limit 은 숫자여야 합니다.",
                new IllegalStateException(SECRET)),
            request);

    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().error().code()).isEqualTo("INVALID_PARAMETER");
    assertThat(response.getBody().error().message()).isEqualTo("limit 은 숫자여야 합니다.");
    assertThat(response.getBody().toString()).doesNotContain(SECRET);
  }

  // ---- P1-09 F6, F7, AC9: 카탈로그 실패의 상태, 로그 수준, field ----

  @Test
  void storeBusyIs503WithOneWarnLineWithoutAStackTrace() {
    ResponseEntity<ErrorEnvelope> response =
        handler.handleQueryHubException(ConnectionCatalogException.of(Kind.STORE_BUSY), request);

    assertThat(response.getStatusCode().value()).isEqualTo(503);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().error().code()).isEqualTo("STORE_BUSY");
    assertThat(response.getBody().error().message()).isEqualTo(Kind.STORE_BUSY.message());
    assertThat(response.getBody().error().field()).isNull();
    assertThat(appender.list).hasSize(1);
    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.WARN);
    assertThat(event.getThrowableProxy()).as("스택 트레이스").isNull();
    assertThat(event.getFormattedMessage())
        .contains("requestId=req-1", "status=503", "code=STORE_BUSY")
        .doesNotContain(Kind.STORE_BUSY.message());
  }

  /**
   * cycle 2 RB8: 503 규칙(WARN 한 줄, 스택 없음)은 SERVICE_STOPPED 에도 적용된다 (ADR-029 결정 4). P1-09 전에는 ERROR 와
   * 스택이었다. 지금 main 코드에서 이 코드를 던지는 곳은 없다.
   */
  @Test
  void serviceStoppedIs503WithOneWarnLineWithoutAStackTrace() {
    ResponseEntity<ErrorEnvelope> response =
        handler.handleQueryHubException(new QueryHubException(ErrorCode.SERVICE_STOPPED), request);

    assertThat(response.getStatusCode().value()).isEqualTo(503);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().error().code()).isEqualTo("SERVICE_STOPPED");
    assertThat(response.getBody().error().message())
        .isEqualTo(ErrorCode.SERVICE_STOPPED.defaultMessage());
    assertThat(response.getBody().error().field()).isNull();
    assertThat(appender.list)
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLevel()).isEqualTo(Level.WARN);
              assertThat(e.getThrowableProxy()).as("스택 트레이스").isNull();
              assertThat(e.getFormattedMessage())
                  .contains("requestId=req-1", "status=503", "code=SERVICE_STOPPED");
            });
  }

  @Test
  void storeFailedIs500AndStaysAnErrorWithTheStackTrace() {
    ResponseEntity<ErrorEnvelope> response =
        handler.handleQueryHubException(ConnectionCatalogException.of(Kind.STORE_FAILED), request);

    assertThat(response.getStatusCode().value()).isEqualTo(500);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().error().code()).isEqualTo("STORE_FAILED");
    assertThat(response.getBody().error().message()).isEqualTo(Kind.STORE_FAILED.message());
    assertThat(appender.list).hasSize(1);
    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.ERROR);
    assertThat(event.getThrowableProxy()).as("스택 트레이스").isNotNull();
    assertThat(event.getFormattedMessage()).contains("requestId=req-1", "code=STORE_FAILED");
  }

  @Test
  void otherServerErrorsStayErrorsWithTheStackTrace() {
    // 503 규칙은 503 에만 적용된다: 같은 5xx 라도 INTERNAL_ERROR 는 지금처럼 ERROR 와 스택이다.
    ResponseEntity<ErrorEnvelope> response =
        handler.handleQueryHubException(
            new QueryHubException(ErrorCode.INTERNAL_ERROR, "실패"), request);

    assertThat(response.getStatusCode().value()).isEqualTo(500);
    assertThat(appender.list)
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLevel()).isEqualTo(Level.ERROR);
              assertThat(e.getThrowableProxy()).isNotNull();
            });
  }

  @ParameterizedTest
  @EnumSource(
      value = Kind.class,
      names = {
        "NAME_TAKEN",
        "VERSION_CONFLICT",
        "PASSWORD_KEY_UNKNOWN",
        "PASSWORD_DAMAGED",
        "PASSWORD_REQUIRED",
        "NOT_FOUND",
        "UNSUPPORTED_DATABASE_TYPE",
        "INVALID_PASSWORD"
      })
  void clientSideCatalogFailuresAreInfoWithoutAStackTrace(Kind kind) {
    ResponseEntity<ErrorEnvelope> response =
        handler.handleQueryHubException(ConnectionCatalogException.of(kind), request);

    int expected =
        switch (kind) {
          case NAME_TAKEN, VERSION_CONFLICT, PASSWORD_KEY_UNKNOWN, PASSWORD_DAMAGED -> 409;
          case NOT_FOUND -> 404;
          default -> 400;
        };
    assertThat(response.getStatusCode().value()).as("%s", kind).isEqualTo(expected);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().error().code()).isEqualTo(kind.errorCode().name());
    assertThat(response.getBody().error().message()).isEqualTo(kind.message());
    assertThat(response.getBody().error().field()).isNull();
    assertThat(appender.list)
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLevel()).isEqualTo(Level.INFO);
              assertThat(e.getThrowableProxy()).isNull();
            });
  }

  @Test
  void storedConnectionInvalidIs409AndCarriesTheFieldWhenGiven() {
    ConnectionCatalogException failure =
        ConnectionCatalogException.storedConnectionInvalid("connectTimeout");

    // 전역 처리기는 field 를 붙이지 않는다 (붙이는 것은 연결 컨트롤러의 처리기다).
    ResponseEntity<ErrorEnvelope> plain = handler.handleQueryHubException(failure, request);
    assertThat(plain.getStatusCode().value()).isEqualTo(409);
    assertThat(plain.getBody()).isNotNull();
    assertThat(plain.getBody().error().code()).isEqualTo("STORED_CONNECTION_INVALID");
    assertThat(plain.getBody().error().field()).isNull();

    // 공개 도우미는 같은 상태와 메시지에 field 를 붙인다.
    ResponseEntity<ErrorEnvelope> withField =
        GlobalExceptionHandler.queryHubErrorResponse(failure, "connectTimeoutSeconds", request);
    assertThat(withField.getStatusCode().value()).isEqualTo(409);
    assertThat(withField.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(withField.getBody()).isNotNull();
    assertThat(withField.getBody().error().code()).isEqualTo("STORED_CONNECTION_INVALID");
    assertThat(withField.getBody().error().message()).isEqualTo(failure.clientMessage());
    assertThat(withField.getBody().error().requestId()).isEqualTo("req-1");
    assertThat(withField.getBody().error().field()).isEqualTo("connectTimeoutSeconds");
    assertThat(appender.list)
        .hasSize(2)
        .allSatisfy(e -> assertThat(e.getLevel()).isEqualTo(Level.INFO));
  }

  @Test
  void theFieldMustBeAFieldNameNotAValue() {
    QueryHubException failure = ConnectionCatalogException.invalidSettings("host");

    for (String notAName :
        List.of("", "Port", "host=db.evil", "a b", "options.sslmode", "필드", "a".repeat(65))) {
      assertThatThrownBy(
              () -> GlobalExceptionHandler.queryHubErrorResponse(failure, notAName, request))
          .as("%s", notAName)
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("필드 이름 형식이 아니다.");
    }
    assertThat(appender.list).as("형식이 틀린 field 는 로그 전에 거부한다").isEmpty();
    assertThat(
            GlobalExceptionHandler.queryHubErrorResponse(failure, "a".repeat(64), request)
                .getBody()
                .error()
                .field())
        .hasSize(64);
  }

  @Test
  void unexpectedExceptionBecomesInternalErrorWithTheFixedMessage() {
    ResponseEntity<ErrorEnvelope> response =
        handler.handleUnexpectedException(new IllegalStateException(SECRET), request);

    assertThat(response.getStatusCode().value()).isEqualTo(500);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertError(response.getBody(), ErrorCode.INTERNAL_ERROR);
    assertThat(response.getBody().toString())
        .doesNotContain(SECRET)
        .doesNotContain("IllegalStateException");
  }

  @Test
  void generatesARequestIdWhenNoneWasStored() {
    ServletWebRequest bare =
        new ServletWebRequest(new MockHttpServletRequest(), new MockHttpServletResponse());

    ResponseEntity<ErrorEnvelope> response =
        handler.handleUnexpectedException(new IllegalStateException(SECRET), bare);

    assertThat(response.getBody()).isNotNull();
    assertThat(RequestIds.isValid(response.getBody().error().requestId())).isTrue();
  }

  private static void assertError(Object body, ErrorCode code) {
    assertThat(body).isInstanceOf(ErrorEnvelope.class);
    ErrorEnvelope envelope = (ErrorEnvelope) body;
    assertThat(envelope.success()).isFalse();
    assertThat(envelope.error().code()).isEqualTo(code.name());
    assertThat(envelope.error().message()).isEqualTo(code.defaultMessage());
    assertThat(envelope.error().requestId()).isEqualTo("req-1");
  }
}
