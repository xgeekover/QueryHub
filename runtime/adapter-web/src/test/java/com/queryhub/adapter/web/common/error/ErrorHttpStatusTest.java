package com.queryhub.adapter.web.common.error;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.query.QueryFailureKind;
import com.queryhub.domain.sqldefinition.SqlDefinitionException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatusCode;

class ErrorHttpStatusTest {

  /**
   * 계약표 (design-brief 5.2, 프로토콜 코드, 관리 API 리소스 코드 P1-09 F6, SQL 검사 코드 P2-05, SQL 정의 코드 P2-06a, 쓰이는
   * 접속 정보 P2-06b). 25개다. 코드를 더하면 여기에도 더해야 테스트가 통과한다.
   */
  private static final Map<ErrorCode, Integer> CONTRACT =
      Map.ofEntries(
          entry(ErrorCode.API_NOT_FOUND, 404),
          entry(ErrorCode.UNAUTHORIZED, 401),
          entry(ErrorCode.FORBIDDEN, 403),
          entry(ErrorCode.INVALID_PARAMETER, 400),
          entry(ErrorCode.QUERY_FAILED, 500),
          entry(ErrorCode.QUERY_TIMEOUT, 504),
          entry(ErrorCode.RATE_LIMITED, 429),
          entry(ErrorCode.ROW_LIMIT_EXCEEDED, 422),
          entry(ErrorCode.SERVICE_STOPPED, 503),
          entry(ErrorCode.INTERNAL_ERROR, 500),
          entry(ErrorCode.NOT_FOUND, 404),
          entry(ErrorCode.METHOD_NOT_ALLOWED, 405),
          entry(ErrorCode.INVALID_REQUEST, 400),
          entry(ErrorCode.UNSUPPORTED_MEDIA_TYPE, 415),
          entry(ErrorCode.NAME_TAKEN, 409),
          entry(ErrorCode.VERSION_CONFLICT, 409),
          entry(ErrorCode.CONNECTION_IN_USE, 409),
          entry(ErrorCode.PASSWORD_REQUIRED, 400),
          entry(ErrorCode.STORE_BUSY, 503),
          entry(ErrorCode.STORE_FAILED, 500),
          entry(ErrorCode.STORED_CONNECTION_INVALID, 409),
          entry(ErrorCode.PASSWORD_KEY_UNKNOWN, 409),
          entry(ErrorCode.PASSWORD_DAMAGED, 409),
          entry(ErrorCode.SQL_REJECTED, 400),
          entry(ErrorCode.STORED_SQL_DEFINITION_INVALID, 409));

  /** P1-09 F6: 접속 정보 카탈로그의 실패 분류마다 최종 오류 코드와 HTTP 상태. 테스트가 독립적으로 적은 표다. */
  private static final Map<Kind, Map.Entry<ErrorCode, Integer>> F6 =
      Map.ofEntries(
          entry(Kind.NOT_FOUND, entry(ErrorCode.NOT_FOUND, 404)),
          entry(Kind.INVALID_SETTINGS, entry(ErrorCode.INVALID_PARAMETER, 400)),
          entry(Kind.OPTION_REJECTED, entry(ErrorCode.INVALID_PARAMETER, 400)),
          entry(Kind.UNSUPPORTED_DATABASE_TYPE, entry(ErrorCode.INVALID_PARAMETER, 400)),
          entry(Kind.INVALID_PASSWORD, entry(ErrorCode.INVALID_PARAMETER, 400)),
          entry(Kind.PASSWORD_REQUIRED, entry(ErrorCode.PASSWORD_REQUIRED, 400)),
          entry(Kind.NAME_TAKEN, entry(ErrorCode.NAME_TAKEN, 409)),
          entry(Kind.VERSION_CONFLICT, entry(ErrorCode.VERSION_CONFLICT, 409)),
          entry(Kind.CONNECTION_IN_USE, entry(ErrorCode.CONNECTION_IN_USE, 409)),
          entry(Kind.STORE_BUSY, entry(ErrorCode.STORE_BUSY, 503)),
          entry(Kind.STORE_FAILED, entry(ErrorCode.STORE_FAILED, 500)),
          entry(Kind.STORED_CONNECTION_INVALID, entry(ErrorCode.STORED_CONNECTION_INVALID, 409)),
          entry(Kind.PASSWORD_KEY_UNKNOWN, entry(ErrorCode.PASSWORD_KEY_UNKNOWN, 409)),
          entry(Kind.PASSWORD_DAMAGED, entry(ErrorCode.PASSWORD_DAMAGED, 409)));

  @Test
  void mapsEveryErrorCodeToItsContractStatus() {
    for (ErrorCode code : ErrorCode.values()) {
      assertThat(CONTRACT).as("계약표에 없는 오류 코드: %s", code).containsKey(code);
      assertThat(ErrorHttpStatus.of(code)).as("상태가 정해지지 않은 오류 코드: %s", code).isNotNull();
      assertThat(ErrorHttpStatus.of(code).value()).as(code.name()).isEqualTo(CONTRACT.get(code));
    }
  }

  @Test
  void contractCoversExactlyTheDefinedCodes() {
    assertThat(ErrorCode.values()).hasSize(25);
    assertThat(CONTRACT.keySet()).containsExactlyInAnyOrder(ErrorCode.values());
  }

  @Test
  void theF6TableCoversEveryCatalogFailureKind() {
    assertThat(F6.keySet()).containsExactlyInAnyOrder(Kind.values());
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void everyCatalogFailureKindHasTheF6CodeAndStatus(Kind kind) {
    Map.Entry<ErrorCode, Integer> expected = F6.get(kind);

    assertThat(kind.errorCode()).as("%s 의 코드", kind).isEqualTo(expected.getKey());
    assertThat(ErrorHttpStatus.of(kind.errorCode()).value())
        .as("%s 의 상태", kind)
        .isEqualTo(expected.getValue());
  }

  /** P2-05 AC6: SQL 검사기의 거부는 분류에서 오류 코드 SQL_REJECTED 로, 그 코드에서 HTTP 400 으로 간다. */
  @Test
  void aSqlRejectionIsABadRequest() {
    assertThat(QueryFailureKind.SQL_REJECTED.errorCode()).isEqualTo(ErrorCode.SQL_REJECTED);
    assertThat(ErrorHttpStatus.of(QueryFailureKind.SQL_REJECTED.errorCode()).value())
        .isEqualTo(400);
  }

  /** P2-06a, P2-06b: SQL 정의의 실패 분류마다 HTTP 상태. 사용자가 고칠 수 있는 값은 400, 저장된 상태 때문이면 409 다. */
  @ParameterizedTest
  @EnumSource(SqlDefinitionException.Kind.class)
  void everySqlDefinitionFailureKindHasItsStatus(SqlDefinitionException.Kind kind) {
    int expected =
        switch (kind) {
          case INVALID_DEFINITION, INVALID_PARAMETER_DEFINITION, PARAMETER_MISMATCH, SQL_REJECTED ->
              400;
          case NOT_FOUND -> 404;
          case CODE_TAKEN, VERSION_CONFLICT, STORED_DEFINITION_INVALID -> 409;
          case STORE_FAILED -> 500;
          case STORE_BUSY -> 503;
        };

    assertThat(ErrorHttpStatus.of(kind.errorCode()).value()).isEqualTo(expected);
  }

  @Test
  void rejectsANullCode() {
    assertThatThrownBy(() -> ErrorHttpStatus.of(null)).isInstanceOf(NullPointerException.class);
  }

  @Test
  void mapsProtocolStatusesToProtocolCodes() {
    assertThat(protocolCode(404)).isEqualTo(ErrorCode.NOT_FOUND);
    assertThat(protocolCode(405)).isEqualTo(ErrorCode.METHOD_NOT_ALLOWED);
    assertThat(protocolCode(415)).isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    assertThat(protocolCode(400)).isEqualTo(ErrorCode.INVALID_REQUEST);
    assertThat(protocolCode(406)).isEqualTo(ErrorCode.INVALID_REQUEST);
    assertThat(protocolCode(413)).isEqualTo(ErrorCode.INVALID_REQUEST);
    assertThat(protocolCode(500)).isEqualTo(ErrorCode.INTERNAL_ERROR);
    assertThat(protocolCode(503)).isEqualTo(ErrorCode.INTERNAL_ERROR);
  }

  @Test
  void keepsErrorStatusesAndTurnsNonErrorStatusesInto500() {
    assertThat(ErrorHttpStatus.responseStatus(HttpStatusCode.valueOf(406)).value()).isEqualTo(406);
    assertThat(ErrorHttpStatus.responseStatus(HttpStatusCode.valueOf(503)).value()).isEqualTo(503);
    assertThat(ErrorHttpStatus.responseStatus(HttpStatusCode.valueOf(200)).value()).isEqualTo(500);
    assertThat(ErrorHttpStatus.responseStatus(HttpStatusCode.valueOf(302)).value()).isEqualTo(500);
  }

  private static ErrorCode protocolCode(int status) {
    return ErrorHttpStatus.protocolCode(HttpStatusCode.valueOf(status));
  }
}
