package com.queryhub.adapter.web.common.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.queryhub.domain.error.ErrorCode;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 공통 오류 응답 형식: {@code {"success": false, "error": {"code", "message", "requestId"}}}. 요청의 어느 필드가
 * 틀렸는지 알릴 때만 error 에 {@code "field"} 가 더 붙는다 (P1-09 F7). field 가 없으면 JSON 에 그 키가 없으므로 field 를 쓰지 않는
 * 오류 응답은 전과 바이트까지 같다.
 *
 * <p>message 에는 {@link ErrorCode} 의 고정 메시지나 QueryHubException 의 클라이언트 메시지만 넣는다. 예외 메시지, 클래스 이름, 스택
 * 트레이스, SQL, DB 정보는 절대 넣지 않는다. 상세 내용은 requestId 로 서버 로그에서 찾는다.
 */
public record ErrorEnvelope(boolean success, Detail error) {

  public ErrorEnvelope {
    if (success) {
      throw new IllegalArgumentException("ErrorEnvelope.success must be false");
    }
    Objects.requireNonNull(error, "error");
  }

  public static ErrorEnvelope of(ErrorCode code, String message, String requestId) {
    return of(code, message, requestId, null);
  }

  /**
   * field 가 붙을 수 있는 오류 응답.
   *
   * @param field API 필드 이름 (예: port, connectTimeoutSeconds, options). null 이면 붙이지 않는다
   * @throws IllegalArgumentException field 가 필드 이름 형식이 아니면 ({@link Detail})
   */
  public static ErrorEnvelope of(
      ErrorCode code, String message, String requestId, @Nullable String field) {
    return new ErrorEnvelope(false, new Detail(code.name(), message, requestId, field));
  }

  /**
   * 오류 내용. code 는 ErrorCode 이름이다.
   *
   * <p>field 는 API 필드 이름 하나이고 요청 값이 아니다. 값이 끼어들 수 없도록 {@code [a-z][A-Za-z0-9]{0,63}} 형식만 받는다
   * (ConnectionCatalogException 의 필드 이름과 같은 형식). null 이면 JSON 에서 뺀다.
   */
  public record Detail(
      String code,
      String message,
      String requestId,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String field) {

    private static final Pattern FIELD_NAME = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");

    /**
     * @throws IllegalArgumentException field 가 null 이 아니고 필드 이름 형식이 아니면. 메시지에 값은 없다.
     */
    public Detail {
      if (field != null && !FIELD_NAME.matcher(field).matches()) {
        throw new IllegalArgumentException("필드 이름 형식이 아니다.");
      }
    }

    /** field 가 없는 오류 내용. */
    public Detail(String code, String message, String requestId) {
      this(code, message, requestId, null);
    }
  }
}
