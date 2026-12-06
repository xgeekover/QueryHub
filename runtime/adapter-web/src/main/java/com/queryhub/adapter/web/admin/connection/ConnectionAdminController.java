package com.queryhub.adapter.web.admin.connection;

import com.queryhub.adapter.web.common.error.GlobalExceptionHandler;
import com.queryhub.adapter.web.common.requestid.RequestIds;
import com.queryhub.adapter.web.common.response.ErrorEnvelope;
import com.queryhub.adapter.web.common.response.SuccessEnvelope;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.StoredConnection;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

/**
 * 관리 API: 업무 DB 접속 정보 (P1-09 F1–F10). {@link ConnectionCatalog} 에 위임하고 요청과 응답의 형식만 바꾼다.
 *
 * <p>P1-03 의 관리 SecurityFilterChain 이 이 경로를 지킨다. 루프백·Host 가드를 지나고 관리자 토큰이 맞는 요청만 여기에 닿는다.
 *
 * <ul>
 *   <li>GET {@value #BASE_PATH} → 200 목록, POST → 201 + Location, GET /{id} → 200, PUT /{id} → 200
 *       (version + 1), DELETE /{id} → 204, POST /{id}/test → 200 시험 결과. 다른 메서드는 Spring MVC 의 405 와
 *       Allow 헤더다.
 *   <li>본문이 있는 POST 와 PUT 은 application/json 만 받는다 (아니면 415). 본문은 {@code @RequestBody} 가 아니라 요청
 *       스트림({@link InputStream})으로 받아 {@link ConnectionRequestReader} 가 엄격하게 읽는다. Spring 의 메시지 변환기를
 *       거치면 Jackson 의 오류 메시지(요청의 값이 들어 있다)가 Spring 의 DEBUG·TRACE 로그({@code Resolved [...]}, {@code
 *       Arguments: [...]})에, 읽은 본문이 {@code Read "..." to [...]} 에 남는다. 본문 해석 오류는 카탈로그보다 먼저 400 이다.
 *   <li>{id} 가 접속 ID 형식이 아니면 없는 ID 와 같은 404 NOT_FOUND 다.
 *   <li>카탈로그는 {@link ObjectProvider} 로 받는다. Metadata 저장소가 없는 문맥(단위 웹 테스트의
 *       WithoutMetadataDatabase)에서도 이 컨트롤러가 등록되어 핸들러 열거 테스트가 모든 핸들러를 본다. 그 문맥에서 토큰을 지난 요청은 500
 *       INTERNAL_ERROR 다. 운영에서는 저장소가 필수라 빈이 늘 있다.
 *   <li>{@link ConnectionCatalogException} 은 이 컨트롤러의 처리기가 받아 오류 본문에 field 를 붙인다. 상태와 로그 규칙은 {@link
 *       GlobalExceptionHandler#queryHubErrorResponse} 그대로다. 그 밖의 예외는 GlobalExceptionHandler 가 받는다.
 *   <li>비밀번호: 요청의 char[] 와 그것으로 만든 {@link ConnectionPassword} 는 성공, 실패, 예외 어느 경우에도 finally 에서 지운다.
 *       리더가 읽다 실패하면 그때까지 만든 비밀번호 배열을 리더가 지운다. 요청 본문은 로그에 남기지 않는다.
 * </ul>
 */
@RestController
@RequestMapping(ConnectionAdminController.BASE_PATH)
public class ConnectionAdminController {

  static final String BASE_PATH = "/admin/api/v1/connections";

  private final ObjectProvider<ConnectionCatalog> catalogProvider;

  public ConnectionAdminController(ObjectProvider<ConnectionCatalog> catalogProvider) {
    this.catalogProvider = catalogProvider;
  }

  @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
  public SuccessEnvelope<List<ConnectionListItem>> list(HttpServletRequest request) {
    List<ConnectionListItem> items =
        catalog().list().stream().map(ConnectionListItem::from).toList();
    return SuccessEnvelope.of(items, RequestIds.currentOrGenerate(request));
  }

  @PostMapping(
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<SuccessEnvelope<ConnectionResponse>> create(
      InputStream body, HttpServletRequest request) {
    return create(ConnectionRequestReader.readCreate(body), request);
  }

  /** 읽은 본문으로 만든다. 비밀번호 배열은 끝나면 0 으로 덮는다. */
  ResponseEntity<SuccessEnvelope<ConnectionResponse>> create(
      CreateConnectionRequest body, HttpServletRequest request) {
    char[] chars = body.password();
    ConnectionPassword password = null;
    try {
      ConnectionCatalog catalog = catalog();
      ConnectionInput input = ConnectionRequestMapper.toInput(body);
      password = ConnectionRequestMapper.requiredPassword(chars);
      StoredConnection created = catalog.create(input, password);
      return ResponseEntity.created(URI.create(BASE_PATH + "/" + created.id().value()))
          .body(
              SuccessEnvelope.of(
                  ConnectionResponse.from(created), RequestIds.currentOrGenerate(request)));
    } finally {
      ConnectionRequestMapper.wipe(chars);
      if (password != null) {
        password.destroy();
      }
    }
  }

  @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
  public SuccessEnvelope<ConnectionResponse> get(
      @PathVariable("id") String id, HttpServletRequest request) {
    ConnectionCatalog catalog = catalog();
    return SuccessEnvelope.of(
        ConnectionResponse.from(catalog.get(connectionId(id))),
        RequestIds.currentOrGenerate(request));
  }

  /**
   * 전체 교체. 웹 계층의 본문 검사(JSON 형식과 모르는 속성, 빠진 필드, version, 비밀번호 규칙)가 ID 보다 먼저다. 카탈로그도 입력을 먼저 검사하고 행을
   * 찾으므로, 본문이 틀린 요청은 ID 가 없어도 400 이다.
   */
  @PutMapping(
      path = "/{id}",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public SuccessEnvelope<ConnectionResponse> update(
      @PathVariable("id") String id, InputStream body, HttpServletRequest request) {
    return update(id, ConnectionRequestReader.readUpdate(body), request);
  }

  /** 읽은 본문으로 고친다. 비밀번호 배열은 끝나면 0 으로 덮는다. */
  SuccessEnvelope<ConnectionResponse> update(
      String id, UpdateConnectionRequest body, HttpServletRequest request) {
    char[] chars = body.password();
    ConnectionPassword password = null;
    try {
      ConnectionCatalog catalog = catalog();
      ConnectionInput input = ConnectionRequestMapper.toInput(body);
      long version = ConnectionRequestMapper.requiredVersion(body);
      password = ConnectionRequestMapper.optionalPassword(chars);
      StoredConnection updated = catalog.update(connectionId(id), version, input, password);
      return SuccessEnvelope.of(
          ConnectionResponse.from(updated), RequestIds.currentOrGenerate(request));
    } finally {
      ConnectionRequestMapper.wipe(chars);
      if (password != null) {
        password.destroy();
      }
    }
  }

  /** 버전 없이 지운다 (F8: 카탈로그의 delete 에 버전이 없다). 이미 없으면 404 다. */
  @DeleteMapping(path = "/{id}")
  public ResponseEntity<Void> delete(@PathVariable("id") String id) {
    ConnectionCatalog catalog = catalog();
    catalog.delete(connectionId(id));
    return ResponseEntity.noContent().build();
  }

  /** 저장된 접속 정보로 연결을 시험한다. 본문은 보지 않는다. 접속 실패도 200 결과다. */
  @PostMapping(path = "/{id}/test", produces = MediaType.APPLICATION_JSON_VALUE)
  public SuccessEnvelope<ConnectionTestResponse> test(
      @PathVariable("id") String id, HttpServletRequest request) {
    ConnectionCatalog catalog = catalog();
    return SuccessEnvelope.of(
        ConnectionTestResponse.from(catalog.testStored(connectionId(id))),
        RequestIds.currentOrGenerate(request));
  }

  /** 카탈로그 실패: F6 의 상태와 고정 메시지, 그리고 API 필드 이름의 error.field (F7). */
  @ExceptionHandler(ConnectionCatalogException.class)
  public ResponseEntity<ErrorEnvelope> handleConnectionCatalogException(
      ConnectionCatalogException exception, WebRequest request) {
    ConnectionRequestMapper.ApiError error = ConnectionRequestMapper.apiError(exception);
    return GlobalExceptionHandler.queryHubErrorResponse(error.exception(), error.field(), request);
  }

  /**
   * @throws QueryHubException INTERNAL_ERROR: 이 문맥에 카탈로그(Metadata 저장소)가 없다
   */
  private ConnectionCatalog catalog() {
    ConnectionCatalog catalog = catalogProvider.getIfAvailable();
    if (catalog == null) {
      throw new QueryHubException(ErrorCode.INTERNAL_ERROR);
    }
    return catalog;
  }

  /** 경로의 ID. 형식이 틀리면 없는 ID 와 같은 NOT_FOUND 다 (값은 어디에도 남기지 않는다). */
  static ConnectionId connectionId(String raw) {
    try {
      return new ConnectionId(raw);
    } catch (IllegalArgumentException notAnId) {
      throw ConnectionCatalogException.of(Kind.NOT_FOUND);
    }
  }
}
