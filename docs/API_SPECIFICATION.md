# QueryHub API 명세

런타임은 HTTP 포트 하나에서 관리 API(`/admin/api/v1/**`)와 데이터 API(`/api/v1/**`)를 경로로 나눈다([ADR-002](ADR/ADR-002-single-http-port.md)). 앞부분은 **구현된** 것이고(절마다 태스크와 커밋을 적는다), 「계획」 절은 설계 §5 의 초안이다. 포트와 바인딩은 [ARCHITECTURE.md](ARCHITECTURE.md), 보안 통제는 [SECURITY.md](SECURITY.md)에 있다.

## 구현된 API (P0-A, P0-B, P1-03, P1-09)

### 엔드포인트

| 메서드·경로 | 응답 |
|---|---|
| `GET /actuator/health` | 200 `{"status":"UP", ...}` (인증 없음, 상세 정보 없음). P0-B 부터 Metadata 저장소(`db`) 상태를 포함한다. 저장소에 닿지 않으면 503 `DOWN` 이다. P1-06 부터 저장소는 내장 SQLite 다([ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md)) |
| `GET /actuator/health/liveness` | 200 `{"status":"UP"}` |
| `GET /actuator/health/readiness` | 200 `{"status":"UP"}`. Metadata 저장소를 포함하지 않는다(넣을지는 계획) |
| `GET /admin/api/v1/runtime` | 200 런타임 상태 (아래 예) |
| `GET`·`POST /admin/api/v1/connections`, `GET`·`PUT`·`DELETE /admin/api/v1/connections/{id}`, `POST /admin/api/v1/connections/{id}/test` | 연결 리소스 (P1-09, caf7a72 (2026-12-07), 아래 「연결 리소스」) |
| 그 밖의 모든 경로 (다른 actuator 엔드포인트, `/api/v1/**` 포함) | 404 `NOT_FOUND` |

- actuator 는 `health` 만 공개한다(`runtime/app/src/main/resources/application.yml` 의 `management.endpoints.web.exposure.include: health`, `show-details: never`, `probes.enabled: true`).
- 정적 리소스를 제공하지 않는다(`spring.web.resources.add-mappings: false`). 없는 경로는 공통 404 다.
- 데이터 API(`/api/v1/{endpointPath}`)의 디스패처는 계획(Phase 3·4)이다. 지금은 공통 404 를 돌려준다.
- 관리 API(`/admin/**`)와 health 세 경로 밖의 `/actuator/**` 는 관리자 토큰을 요구한다(구현됨, P1-03, 아래 「관리자 토큰 인증」). health 세 경로와 데이터 API 는 이 토큰이 필요 없다. API Key 는 Phase 4 다(아래 「계획」).

`GET /admin/api/v1/runtime` 의 성공 응답 (`runtime/adapter-web/src/main/java/com/queryhub/adapter/web/admin/runtime/RuntimeInfoController.java`, `RuntimeInfoResponse.java`):

```json
{
  "success": true,
  "data": {
    "name": "queryhub-runtime",
    "version": "0.1.0-SNAPSHOT",
    "mode": "desktop",
    "startedAt": "2026-11-16T01:23:45.678Z",
    "uptimeSeconds": 42
  },
  "meta": { "requestId": "3f2b0c1e-7a8d-4c55-9e1f-2a6b8d0c4e71" }
}
```

`name` 은 `spring.application.name`, `version` 은 빌드 정보(`runtime/gradle.properties` 의 `version`)이고, `mode` 는 `desktop` 또는 `server` 다.

### 공통 응답 형식

성공은 `SuccessEnvelope`, 오류는 `ErrorEnvelope` 이다(`runtime/adapter-web/src/main/java/com/queryhub/adapter/web/common/response/`). 모든 오류가 같은 형식이며 Content-Type 은 `application/json` 이다.

```json
{
  "success": false,
  "error": {
    "code": "NOT_FOUND",
    "message": "요청한 리소스를 찾을 수 없습니다.",
    "requestId": "3f2b0c1e-7a8d-4c55-9e1f-2a6b8d0c4e71"
  }
}
```

- 선택 키 `field` (P1-09, caf7a72 (2026-12-07)): 요청의 어느 필드가 틀렸는지 API 필드 이름으로 말한다(예: `"field": "port"`). 값은 `[a-z][A-Za-z0-9]{0,63}` 만이고 요청이 보낸 속성 이름은 들어가지 않는다. 필드가 없는 오류에는 키 자체가 없으므로 다른 응답은 P1-08b 까지와 같다. 지금은 연결 리소스만 쓴다(아래 「연결 리소스」의 오류 표).
- 응답에는 예외 메시지, 클래스 이름, 스택 트레이스, SQL, DB 정보를 넣지 않는다. 500 의 상세 내용은 서버 로그에 `requestId` 와 함께 ERROR 로 남는다(`GlobalExceptionHandler`, `QueryHubErrorController`; Boot 기본 오류 속성도 `application.yml` 의 `spring.web.error.include-*` 로 막는다).
- 없는 경로(404), 지원하지 않는 메서드(405, `Allow` 헤더 포함), 지원하지 않는 Content-Type(415), 깨진 요청(400)도 같은 형식이다.

### 오류 코드

`ErrorCode`(`runtime/domain/src/main/java/com/queryhub/domain/error/ErrorCode.java`)의 25개 값과 HTTP 상태(`runtime/adapter-web/src/main/java/com/queryhub/adapter/web/common/error/ErrorHttpStatus.java`)다. 메시지는 `ErrorCode` 의 한국어 기본 문구다.

| 코드 | HTTP | 쓰임 |
|---|---|---|
| `INVALID_REQUEST` | 400 | 깨진 요청 (구현됨). 연결 리소스에서는 깨진 JSON, 빈 본문, 알 수 없는 속성, 크기 상한(본문 64 KiB, 문자열 값 4096 자)을 넘은 본문(P1-09) |
| `INVALID_PARAMETER` | 400 | 값의 누락·타입·규칙 오류. 연결 리소스에서 구현됨(P1-09, `field` 가 붙는다). 데이터 API 는 계획 |
| `PASSWORD_REQUIRED` | 400 | 새 비밀번호 없는 연결 수정이 정책에 걸렸다 (구현됨, P1-09) |
| `SQL_REJECTED` | 400 | SQL 이 조회 전용 검사를 통과하지 못했다: SELECT 문장 하나가 아니거나 금지 함수를 부른다 (P2-05 (57ab428 (2026-12-24))). 지금은 내부 조회 유스케이스와 저장 유스케이스(P2-06b (b6cd4f6 (2026-12-26)))의 실패 분류에만 대응하고, SQL 을 저장하거나 실행하는 엔드포인트가 아직 없어 이 코드를 내는 HTTP 요청도 없다 (관리 API 의 저장·시험 실행은 계획, P2-08·P2-09). 고정된 이유 코드 14개([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 1)를 응답에 어떻게 보일지도 그때 정한다 |
| `UNAUTHORIZED` | 401 | 관리자 토큰이 없거나 틀리다 (구현됨, P1-03). 데이터 API 의 API Key 실패는 계획 |
| `FORBIDDEN` | 403 | desktop 관리 요청의 루프백·Host 검사 실패 (구현됨, P1-03). API 별 권한은 계획 |
| `NOT_FOUND` | 404 | 없는 경로, 없는 연결 (구현됨) |
| `API_NOT_FOUND` | 404 | 없는 URL, 비활성 API (데이터 API, 계획) |
| `METHOD_NOT_ALLOWED` | 405 | 지원하지 않는 메서드, `Allow` 헤더 포함 (구현됨) |
| `NAME_TAKEN` | 409 | 같은 이름이 이미 있다 (구현됨, P1-09: 연결 이름, 대소문자 무시) |
| `VERSION_CONFLICT` | 409 | 다른 곳에서 먼저 고쳤다. 다시 읽고 고친다 (구현됨, P1-09) |
| `STORED_CONNECTION_INVALID` | 409 | 저장된 접속 정보가 규칙에 맞지 않는다 (구현됨, P1-09, `field` 가 붙는다) |
| `STORED_SQL_DEFINITION_INVALID` | 409 | 저장된 SQL 정의가 규칙에 맞지 않는다 (코드는 P2-06a (361b21b (2026-12-25))). P2-06b (b6cd4f6 (2026-12-26))부터 저장 유스케이스가 저장된 정의나 버전을 읽을 때, 그리고 만든 시각을 읽지 못하는 정의를 고칠 때 낸다. 관리 API(P2-08)가 아직 없어 이 코드를 받는 요청은 없다 |
| `CONNECTION_IN_USE` | 409 | SQL 정의가 쓰는 연결을 지우거나 DB 종류를 바꾸려 했다 (구현됨, P2-06b (b6cd4f6 (2026-12-26)), 아래 「연결 리소스」) |
| `PASSWORD_KEY_UNKNOWN` | 409 | 저장된 비밀번호를 암호화한 마스터 키가 없다 (구현됨, P1-09) |
| `PASSWORD_DAMAGED` | 409 | 저장된 비밀번호를 복호화하지 못했다 (구현됨, P1-09) |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | 지원하지 않는 Content-Type (구현됨) |
| `ROW_LIMIT_EXCEEDED` | 422 | XLSX 행 한도 초과 (계획) |
| `RATE_LIMITED` | 429 | 속도·동시 실행 한도 초과 (계획) |
| `INTERNAL_ERROR` | 500 | 그 밖의 서버 오류 (구현됨) |
| `QUERY_FAILED` | 500 | SQL 실행 오류 (계획) |
| `STORE_FAILED` | 500 | 저장소 작업 실패 (구현됨, P1-09) |
| `SERVICE_STOPPED` | 503 | API 서비스 중지 (계획) |
| `STORE_BUSY` | 503 | 저장소가 사용 중이다. 잠시 뒤 다시 시도한다 (구현됨, P1-09) |
| `QUERY_TIMEOUT` | 504 | 쿼리·API timeout (계획) |

코드와 상태의 대응은 25개 모두 구현됐다(P2-06b 에서 `CONNECTION_IN_USE` 를, P2-06a 에서 `STORED_SQL_DEFINITION_INVALID` 를, P2-05 에서 `SQL_REJECTED` 를, P1-09 에서 관리 리소스 코드 여덟 개 `NAME_TAKEN`, `VERSION_CONFLICT`, `STORE_BUSY`, `STORE_FAILED`, `PASSWORD_REQUIRED`, `STORED_CONNECTION_INVALID`, `PASSWORD_KEY_UNKNOWN`, `PASSWORD_DAMAGED` 를 더했다, [ADR-029](ADR/ADR-029-connection-admin-api.md)). 「계획」은 그 코드를 내는 기능이 아직 없다는 뜻이다. 앞의 넷은 다른 리소스도 쓸 수 있는 일반 이름이고, 연결 리소스의 응답 메시지는 표의 기본 문구가 아니라 연결용 고정 문구다. 503 은 WARN 한 줄(스택 트레이스 없음), 그 밖의 5xx 는 ERROR 와 예외, 4xx 는 INFO 로 남는다(`GlobalExceptionHandler`). 컨테이너 오류의 HTTP 상태를 코드로 바꿀 때는 404, 405, 415 가 각자의 코드가 되고, 그 밖의 4xx 는 `INVALID_REQUEST`, 나머지는 `INTERNAL_ERROR` 가 된다(`ErrorHttpStatus`).

### X-Request-Id

- 요청 헤더가 `^[A-Za-z0-9._-]{1,64}$` 에 맞으면 그 값을, 아니면 새 UUID 를 쓴다(`runtime/adapter-web/src/main/java/com/queryhub/adapter/web/common/requestid/RequestIds.java` 의 `VALID_PATTERN`).
- 모든 응답(actuator 와 오류 포함)의 `X-Request-Id` 헤더와 `meta.requestId`/`error.requestId` 가 같은 값이다. 필터(`RequestIdFilter`)는 가장 먼저 실행된다.
- **로그의 요청 ID:** 오류 응답을 만들 때 오류 처리기(`GlobalExceptionHandler`, `QueryHubErrorController`)가 남기는 로그는 메시지 본문에 `requestId=<값>` 을 넣는다(예: `처리하지 못한 예외 (requestId=..., ...)`). 그 밖의 로그 줄에는 요청 ID 가 찍히지 않는다. 필터가 요청 처리 중에 MDC 키 `requestId` 에도 같은 값을 넣지만, 지금의 로그 패턴(Boot 기본값)은 MDC 를 출력하지 않는다. 필터에서 던진 예외의 `/error` 처리 로그는 필터가 MDC 를 지운 뒤에 남으므로, 그 요청 ID 는 요청 속성에서 읽어 메시지에 넣는다.

### 관리자 토큰 인증 (구현됨, P1-03, 2698115)

결정은 [ADR-021](ADR/ADR-021-admin-token-bearer.md)(승인됨)과 [ADR-022](ADR/ADR-022-admin-token-implementation.md)(승인됨)에 있다. 코드: `runtime/adapter-web/src/main/java/com/queryhub/adapter/web/admin/security/`.

- **대상:** `/admin` 과 `/admin/` 아래의 모든 경로(대소문자 무관)와 `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness` 밖의 모든 `/actuator/**`. health 세 경로, `/api/v1/**`, 그 밖의 경로는 토큰을 보지 않는다.
- **헤더:** `Authorization: Bearer <토큰>` 하나. scheme 은 대소문자를 가리지 않고 토큰 앞 공백은 하나다. 헤더가 없거나 둘 이상이거나, 토큰이 비었거나, Basic 이거나, 토큰을 쿼리 파라미터로 보내면 401 이다.
- **401:** 공통 오류 형식 `UNAUTHORIZED`(메시지 「인증이 필요합니다.」), `WWW-Authenticate: Bearer`, `X-Request-Id`. 없는 토큰과 틀린 토큰의 응답은 `requestId` 말고 같다.
- **403:** 공통 오류 형식 `FORBIDDEN`(메시지 「요청한 작업에 대한 권한이 없습니다.」). desktop 프로파일에서 소켓 원격 주소가 루프백이 아니거나(`queryhub.admin.allow-remote=false`. 이때 런타임은 RemoteIpValve 를 켜는 설정 — `server.forward-headers-strategy` 가 none 이 아닌 값, `server.tomcat.remoteip.*` — 이 있으면 기동하지 않으므로 `X-Forwarded-For` 와 `Forwarded` 는 판정에 쓰이지 않는다) `Host` 가 허용 목록에 없을 때다. 형식이 깨진 Host(대괄호 없는 IPv6(`::1`), zone id(`[::1%25lo0]`), userinfo(`user@localhost`), 숫자가 아닌 포트(`localhost:abc`), Host 헤더 둘, HTTP/1.1 의 Host 없음)는 애플리케이션 전에 Tomcat 의 평문 400 이 될 수 있다. 토큰보다 먼저 검사하고 CORS 사전 요청에도 적용한다. 허용 Host: `localhost`, `127.0.0.1`, `[::1]` 과 `queryhub.admin.allowed-hosts` 의 이름, 포트는 있으면 1-65535(로컬 포트와 비교하지 않는다). server 프로파일은 원격 요청을 받고 `allowed-hosts` 를 설정할 때만 Host 를 검사한다.
- **actuator:** 토큰을 보낸 `/actuator`, `/actuator/env`, `/actuator/beans`, `/actuator/info`, `/actuator/health/<그 밖>` 은 404 `NOT_FOUND` 다(토큰이 없으면 401). `/actuator` 탐색(discovery)과 health 의 하위 경로(구성 요소, 그룹)는 P1-03 부터 제공하지 않는다.
- **깨진 경로 (P1-03 부터):** Spring Security 의 StrictHttpFirewall 이 `;`, `//`, `/./` 같은 경로를 모든 경로에서 400 `INVALID_REQUEST` 로 거부한다. 관리 체인 경로(`/admin/**`, `/actuator/**`)에서는 모든 퍼센트 인코딩이 400 이다. 일부 깨진 요청 대상(예: `/admin%2Fapi/v1/runtime`, `/admin/api/v1/runtime%00`, `{` 나 `}` 가 들어간 대상, 절대 형식 대상)과 위의 깨진 Host 는 서블릿 컨테이너(Tomcat)가 애플리케이션보다 먼저 400 으로 거부한다. 그 응답은 공통 오류 형식이 아닌 평문 400 이고 `X-Request-Id` 가 없으며 애플리케이션 코드는 실행되지 않는다([BACKLOG.md](BACKLOG.md) P103-4).
- **기동 검사 (P1-03):** 관리 체인을 끄거나 관리·actuator 핸들러를 체인 밖이나 열린 health 경로로 옮기는 설정이면 런타임이 기동을 거부한다(목록은 [SECURITY.md](SECURITY.md) 「관리 체인의 기동 검사」). 기동 직후 자기 점검에서 토큰 없는 `/admin/api/v1/runtime` 이 401 이나 403 이 아니면 런타임이 멈춘다. 토큰 없이 여는 경로는 health 세 경로다. `/livez`, `/readyz` 같은 health 추가 경로를 켜는 설정은 기동 거부다.
- **토큰 설정:** desktop 은 셸이 실행마다 만든다. server 와 손으로 실행한 JAR 은 [DEPLOYMENT.md](DEPLOYMENT.md)의 「관리자 토큰」을 본다. 토큰이 없으면 런타임은 기동을 거부한다.

### 관리 API CORS (desktop 프로파일, 구현됨 P0-C, P1-03·P1-09 변경)

결정과 이유는 [ADR-015](ADR/ADR-015-desktop-fixed-port-and-cors.md)(승인됨)에 있다. 코드: `runtime/adapter-web/src/main/java/com/queryhub/adapter/web/admin/cors/AdminCorsConfiguration.java`, `AdminCorsProperties.java`, 설정 `runtime/app/src/main/resources/application-desktop.yml` 의 `queryhub.admin.cors.allowed-origins`.

- 허용 출처: `tauri://localhost`(macOS·Linux 의 WebView), `http://tauri.localhost`(Windows, 미검증) 두 개뿐이다.
- 범위: `/admin/api/v1/**` 만(`PATH_PATTERN`). 메서드는 GET, POST, PUT, DELETE(`ALLOWED_METHODS`, P1-09, caf7a72 (2026-12-07), 사람의 결정 Q1. P1-08b 까지는 GET 만). 사전 요청의 `Access-Control-Allow-Methods` 는 `GET,POST,PUT,DELETE` 한 줄이다. PATCH 와 HEAD 의 사전 요청은 거부된다.
- 요청 헤더는 `Authorization` 과 `Content-Type` 만(`ALLOWED_HEADERS`. `Content-Type` 은 P1-09). 요청한 헤더가 모두 허용될 때만 사전 요청이 통과하고, `Access-Control-Allow-Headers` 는 허용된 요청 헤더를 되돌려준다. 다른 헤더(`If-Match`, `X-Foo` 등)가 하나라도 있으면 사전 요청 전체가 거부된다.
- 자격 증명 없음(`Access-Control-Allow-Credentials` 없음), 노출 헤더 `X-Request-Id`, 사전 요청 캐시 1800 초(`MAX_AGE_SECONDS`), `Vary: Origin`.
- 토큰: 사전 요청(OPTIONS)에는 토큰 없이 답한다. 실제 요청은 쓰기를 포함해 모두 관리자 토큰이 필요하다. 허용 출처의 토큰 없는 요청은 401 `UNAUTHORIZED` 와 `WWW-Authenticate: Bearer` 이고 `Access-Control-Allow-Origin` 이 한 번 붙는다. P1-03 부터 CORS 는 관리 보안 체인 안에서 처리하므로 허용 출처의 401·403 에도 그 헤더가 붙는다. Origin 없는 토큰 없는 `text/plain` 단순 POST 도 401 이다.
- 거부: 다른 출처(`http://localhost:1420`, `null`, `tauri://localhost.evil.example`, `https://tauri.localhost` 등)의 요청과 허용하지 않는 메서드·헤더의 사전 요청은 토큰 검사 전에 403 이다. 본문은 공통 오류 형식이 아니라 Spring 의 `Invalid CORS request` 그대로이고(사람의 결정 Q2, `AdminCorsTest.rejectedCorsRequestsKeepSpringsInvalidCorsRequestBody`), `X-Request-Id` 는 붙고 `Access-Control-Allow-*` 와 `WWW-Authenticate` 는 없다. 토큰이 있어도 같다. 브라우저는 이 본문을 화면 코드에 보이지 않는다.
- server 프로파일과 기본 설정에는 CORS 가 없다(Tauri 출처의 사전 요청에도 `Access-Control-*` 헤더가 없다).
- 출처 값은 `scheme://host[:port]`(http, https, tauri)만 받는다. `*`, `null`, 경로가 있는 값은 기동을 실패시킨다.
- 개발 서버(`http://localhost:1420`)의 UI 는 같은 출처의 `/admin/api` 로 요청하고, Vite 프록시가 Origin 헤더를 지워 `http://127.0.0.1:18580` 으로 넘긴다(`desktop/vite.config.ts`). 그래서 런타임은 개발 출처를 허용하지 않는다.

### 연결 리소스 (구현됨, P1-09, caf7a72 (2026-12-07))

결정은 [ADR-029](ADR/ADR-029-connection-admin-api.md)(승인됨. CORS, JDBC URL, 인증 제한은 사람의 결정 Q1–Q5)에 있고, 저장 규칙과 새 비밀번호 없는 수정의 정책은 [ADR-028](ADR/ADR-028-connection-storage.md)에 있다. 코드: `runtime/adapter-web/src/main/java/com/queryhub/adapter/web/admin/connection/`. 모든 경로는 위 「관리자 토큰 인증」의 토큰과 desktop 의 루프백·Host 검사를 거친다(토큰이 없으면 매핑하지 않은 메서드도 401). 응답 본문과 헤더, 로그에는 비밀번호와 암호문이 나오지 않는다([SECURITY.md](SECURITY.md) 「연결 관리 API」).

| 메서드·경로 | 성공 | 본문 |
|---|---|---|
| `GET /admin/api/v1/connections` | 200 | `data`: 목록 항목의 배열(이름 키 순서) |
| `POST /admin/api/v1/connections` | 201, `Location: /admin/api/v1/connections/{id}` | `data`: 연결(version 1) |
| `GET /admin/api/v1/connections/{id}` | 200 | `data`: 연결 |
| `PUT /admin/api/v1/connections/{id}` | 200 | `data`: 연결(version + 1) |
| `DELETE /admin/api/v1/connections/{id}` | 204 | 없음 (`X-Request-Id` 헤더는 있다) |
| `POST /admin/api/v1/connections/{id}/test` | 200 | `data`: 시험 결과. 요청 본문은 보지 않는다 |

- POST 와 PUT 은 `Content-Type: application/json` 만 받는다(아니거나 없으면 415). 매핑하지 않은 메서드(모든 PATCH, 컬렉션의 PUT·DELETE, `/{id}` 의 POST, `/{id}/test` 의 GET)는 405 와 `Allow` 다.
- `{id}` 가 `[A-Za-z0-9][A-Za-z0-9_-]{0,63}` 에 맞지 않으면 없는 id 와 같은 404 `NOT_FOUND` 다. 방화벽이 거부하는 경로(`%20` 등)는 400 이다(위 「깨진 경로」).

연결 (`POST`·`GET`·`PUT` 의 `data`). 키는 이 순서로 정확히 열네 개다.

```json
{
  "id": "6f1c2d3e-4b5a-4c7d-8e9f-0a1b2c3d4e5f",
  "name": "Sales",
  "type": "POSTGRESQL",
  "host": "db-01",
  "port": 5432,
  "databaseName": "sales",
  "username": "reader",
  "connectTimeoutSeconds": 15,
  "maxPoolSize": 4,
  "options": { "sslmode": "verify-full" },
  "enabled": true,
  "version": 3,
  "createdAt": "2026-12-06T01:02:03Z",
  "updatedAt": "2026-12-06T04:05:06.789Z"
}
```

- `options` 는 늘 객체다(이름 순서, 없으면 `{}`). 시각은 ISO-8601 UTC 다. 비밀번호, 암호문, 키 id 는 어떤 응답에도 없다.
- 목록 항목: 정상 행은 `"valid": true` 뒤에 위의 열네 키, 저장된 행이 규칙을 어기면 정확히 `{"valid": false, "id": "<id>"}` 다. 그런 행이 있어도 나머지는 보이고, 그 행의 GET·새 비밀번호 없는 PUT·시험은 409 `STORED_CONNECTION_INVALID`(field 있음), DELETE 는 204 다. 새 비밀번호를 담은 PUT(규칙에 맞는 값)은 그 행을 고치고 200 이다.
- 시험 결과: 키 아홉 개가 null 이어도 늘 있다(P1-12c (78eb16b (2026-12-11))부터 아홉째 `warnings`, 앞의 여덟 키는 그대로라 기존 클라이언트는 영향이 없다). 연결하지 못해도 200 이고 `succeeded` 와 `failureKind`, 고정 메시지로 말한다.

```json
{
  "succeeded": false,
  "outcome": "FAILURE",
  "failureKind": "UNREACHABLE",
  "message": "DB 서버에 연결할 수 없습니다. 호스트와 포트를 확인하세요.",
  "productName": null,
  "productVersion": null,
  "elapsedMillis": 2000,
  "rejectedOption": null,
  "warnings": []
}
```

성공이면 `outcome` 은 `SUCCESS`, `failureKind` 는 null 이다. `rejectedOption` 은 옵션 거부일 때만 이름이 붙는다. 드라이버가 인증 방식을 거부한 경우(아래 「인증 방식의 제한」)도 지금은 `UNREACHABLE` 로 보인다.

`warnings` 는 늘 배열이다(P1-12c (78eb16b (2026-12-11)), 사람의 결정 AR-8 Q6 「경고만 (권장)」, [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md)). 실패면 언제나 `[]` 이고, 성공에서도 경고가 없으면 `[]` 다. 항목은 정확히 두 키 `{code, message}` 이고 메시지는 고정 글이다. 경고는 시험을 실패시키지 않는다(`succeeded` 는 true 그대로).

| `code` | `message` | 뜻 |
|---|---|---|
| `WRITE_PRIVILEGE` | 이 계정에는 쓰기 권한이 있습니다. 읽기 전용 계정을 쓰기를 권장합니다. | 데이터나 스키마를 바꿀 수 있는 권한이 하나 이상 있다(사람의 결정 C1 「데이터·스키마 변경 (권장)」). 서버 프로그램을 돌리거나 서버 파일을 쓰는 권한도 센다: MariaDB 의 `FILE`, PostgreSQL 의 `pg_execute_server_program`·`pg_write_server_files` 의 구성원(리뷰 1회차 뒤 Queen 의 정함, 사람의 결정이 아니다, [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md) 결정 2) |
| `PRIVILEGE_CHECK_FAILED` | 계정의 쓰기 권한을 확인하지 못했습니다. 읽기 전용 계정을 쓰기를 권장합니다. | 권한 확인 쿼리가 실패했거나, 행이 없거나 값이 null 이거나 드라이버가 수로 바꾸지 못했거나, Provider 가 모든 권한을 볼 수 없다고 알렸거나(MariaDB 의 역할), 시험의 기한이 지났다 |

```json
{
  "succeeded": true,
  "outcome": "SUCCESS",
  "failureKind": null,
  "message": "연결에 성공했습니다.",
  "productName": "PostgreSQL",
  "productVersion": "16.15",
  "elapsedMillis": 120,
  "rejectedOption": null,
  "warnings": [
    { "code": "WRITE_PRIVILEGE", "message": "이 계정에는 쓰기 권한이 있습니다. 읽기 전용 계정을 쓰기를 권장합니다." }
  ]
}
```

어떤 권한이 있는지(권한 이름, 표 이름, 개수)는 응답과 로그에 나가지 않는다. 연결 시험의 INFO 로그 줄에는 경고 코드만 붙는다.

요청 (`POST`). PUT 은 같은 키에 `version` 이 더해진다.

```json
{
  "name": "Sales",
  "type": "POSTGRESQL",
  "host": "db-01",
  "port": 5432,
  "databaseName": "sales",
  "username": "reader",
  "connectTimeoutSeconds": 10,
  "maxPoolSize": 5,
  "options": { "sslmode": "verify-full" },
  "enabled": true,
  "password": "<비밀번호>"
}
```

| 필드 | 타입 | 규칙 |
|---|---|---|
| `name` | 문자열 | NFC 로 정규화한 뒤 1–100 코드 포인트, 제어·서식 문자와 앞뒤 공백 없음. 대소문자를 무시하고 유일하다(아니면 409 `NAME_TAKEN`) |
| `type` | 문자열 | `POSTGRESQL`, `MARIADB`, `ORACLE`(P1-10 (a2b6c39 (2026-12-07))), `MSSQL`(P1-11 (720bb64 (2026-12-08))) 가운데 하나, 대소문자까지 정확히. P1-11 부터 네 `DatabaseType` 이름 모두에 Provider 가 있다(Provider 가 없는 이름은 field 없는 400 `INVALID_PARAMETER` 이고, P1-10a 까지는 `MSSQL` 이 그랬다) |
| `host` | 문자열 | 호스트 이름이나 IP 주소(IPv6 는 대괄호 없이). 공백 없음. 저장한 문자열 그대로 비교한다(아래) |
| `port` | 정수 | 1–65535 |
| `databaseName` | 문자열 | 1–128 자의 글자, 숫자, `_ $ - .`. Oracle 에서는 서비스 이름이다(예: `FREEPDB1`, `orclpdb1.example.com`. SID 와 TNS 별칭은 받지 않는다, [ADR-030](ADR/ADR-030-oracle-provider.md) 결정 1) |
| `username` | 문자열 | 1–128 자, 제어 문자와 앞뒤 공백 없음. Oracle 은 따옴표 없는 식별자 `[A-Za-z][A-Za-z0-9_$#]{0,127}` 만 받는다(P1-10 의 사람의 결정 Q4, `C##` 공통 사용자 포함). `sys as sysdba`, 프록시 `a[b]`, 공백, 큰따옴표 이름은 field `username` 의 400 이다. SQL Server 는 역슬래시(`\`)가 든 이름(Windows 도메인 형식)을 field `username` 의 400 으로 거부하고 값은 응답에 나오지 않는다(P1-11 의 사람의 결정 (c)). `user@domain` 은 받는다 |
| `connectTimeoutSeconds` | 정수 | 1–120 |
| `maxPoolSize` | 정수 | 1–20 |
| `options` | 객체(문자열 → 문자열) | Provider 의 허용 목록만: PostgreSQL `sslmode`(disable, allow, prefer, require, verify-ca, verify-full), MariaDB `sslMode`(disable, trust, verify-ca, verify-full), Oracle `sslMode`(disable, verify-ca, verify-full. P1-10 (a2b6c39 (2026-12-07)), 아래), SQL Server `sslMode`(disable, trust, verify-full, strict. P1-11 (720bb64 (2026-12-08)), 아래). 그 밖의 이름과 값은 field `options` 의 400 |
| `enabled` | 불리언 | 필수 |
| `password` | 문자열 | POST 는 필수. PUT 은 없거나 null 이면 새 비밀번호 없음. 1–1024 자, 짝 없는 서로게이트 없음 |
| `version` | 정수 | PUT 만, 필수. 마지막으로 읽은 `version`. POST 에 있으면 알 수 없는 속성이다 |

- 타입은 엄격하다: `"5432"`, `5432.7`, `"true"`, `1`(불리언 자리), 문자열 자리의 숫자는 모두 그 필드의 400 이다. 여러 오류가 있으면 문서 순서의 첫째가 답이 된다.
- 원시 JDBC URL 은 받지 않는다(사람의 결정 Q3). `jdbcUrl` 을 포함해 위 표에 없는 속성은 모두 field 없는 400 `INVALID_REQUEST` 이고, 이름도 값도 응답에 나오지 않는다.
- **새 비밀번호 없는 PUT (ADR-028 결정 4).** 종류·호스트·포트·사용자가 바뀌거나 TLS 모드가 약해지면 400 `PASSWORD_REQUIRED` 이고 아무것도 쓰지 않는다. 옵션을 지우면 드라이버 기본값(PostgreSQL `prefer`, MariaDB `disable`, Oracle `disable`, SQL Server `verify-full`)으로 옮긴 것으로 본다. 데이터베이스 이름, TLS 가 아닌 옵션, 같거나 강한 TLS 모드만 바꾸면 200 이다(비밀번호를 다시 암호화한다). 이름, 접속 제한 시간, 풀 크기, 사용 여부만 바꾸면 저장된 암호문이 그대로다.
- **호스트는 문자열로 비교한다 (P108-3).** 대소문자(`DB-01` 과 `db-01`), IPv6 표기(`::1` 과 `0:0:0:0:0:0:0:1`), 같은 서버의 다른 이름이나 주소로만 바꿔도 「호스트가 바뀐 것」이라 비밀번호를 함께 보내야 한다. 실패 닫힘이고 설계대로다. 반대로 같은 이름이 DNS 에서 다른 주소로 풀리는 것은 이 비교로 막지 못한다.
- **동시성.** PUT 의 `version` 이 저장된 버전과 다르면 409 `VERSION_CONFLICT` 이고 아무것도 쓰지 않는다. 다시 GET 한 뒤 고친다. DELETE 는 버전을 보지 않으므로 다른 사람이 방금 고친 연결도 지운다.
- **SQL 정의가 쓰는 연결 (P2-06b (b6cd4f6 (2026-12-26)), 사람의 결정 R8·Q2·Q6·Q7).** 지금 버전이 이 연결을 쓰는 SQL 정의가 하나라도 있으면 DELETE 와 `type` 을 바꾸는 PUT 은 409 `CONNECTION_IN_USE` 이고 아무것도 쓰지 않는다. 열린 접속 풀도 그대로다.
  - 응답은 고정 문구뿐이다: 「SQL 정의가 이 접속 정보를 쓰고 있어서 삭제하거나 DB 종류를 바꿀 수 없습니다. 먼저 그 SQL 정의를 삭제하거나 다른 접속 정보를 쓰도록 고치세요.」 어느 정의가 쓰는지는 말하지 않는다. `field` 도 없다.
  - `type` 이 그대로인 PUT 은 전과 같다. 쓰이지 않는 연결은 지울 수 있고 종류도 바꿀 수 있다.
  - DELETE 의 답의 순서: 없는 id 404 → 409 `CONNECTION_IN_USE`.
  - PUT 의 답의 순서: 없는 id 404 → 버전 409 `VERSION_CONFLICT` → 새 비밀번호가 없으면 400 `PASSWORD_REQUIRED` → 409 `CONNECTION_IN_USE` → 이름 409 `NAME_TAKEN`. 종류가 바뀌면 비밀번호가 필요하므로, 쓰이는 연결의 종류를 비밀번호 없이 바꾸는 PUT 은 400 이 먼저다. 409 는 비밀번호를 함께 보낸 다음에 나온다.
  - 검사는 구현됐지만(P2-06b (b6cd4f6 (2026-12-26))) SQL 정의를 만드는 API(P2-08)가 아직 없다. 그 전에는 정의가 생기지 않으므로 이 답을 받는 요청이 없다.
- **드문 503.** 쓰기 중의 `NAME_TAKEN`, `VERSION_CONFLICT`, `NOT_FOUND`, `CONNECTION_IN_USE` 가 드물게 503 `STORE_BUSY` 로 보일 수 있다. 롤백 순간에 다른 프로세스(예: 저장소 파일을 연 `sqlite3`)가 쓰기 잠금을 5 초보다 오래 쥐었을 때이고 아무것도 쓰이지 않았다(ADR-028 「결과」, P108-8). 커밋된 쓰기가 같은 창에서 503 으로 보고될 수도 있으므로 503 뒤에는 GET 으로 상태를 확인한다.

오류 (모두 공통 오류 형식):

| 상황 | HTTP | code | field |
|---|---|---|---|
| 깨진 JSON, 빈 본문, 객체가 아닌 최상위 값, 중복 키, 뒤따르는 토큰 | 400 | `INVALID_REQUEST` | 없음 |
| 알 수 없는 속성(`jdbcUrl`, `encryptedPassword`, POST 의 `version` 등) | 400 | `INVALID_REQUEST` | 없음 |
| 본문이 64 KiB(65,536 바이트)를 넘거나 문자열 값 하나가 4096 자를 넘음(그 필드와 상관없이, 읽기는 거기서 멈춘다) | 400 | `INVALID_REQUEST` | 없음 |
| 빠진 필수 값, 타입 오류, 범위·형식 오류 | 400 | `INVALID_PARAMETER` | 그 필드 |
| PUT 의 `version` 이 없거나 null 이거나 정수가 아님 | 400 | `INVALID_PARAMETER` | `version` |
| 빈 비밀번호, 1024 자 초과, 짝 없는 서로게이트 | 400 | `INVALID_PARAMETER` | `password` |
| 허용하지 않는 옵션 이름이나 값 | 400 | `INVALID_PARAMETER` | `options` (메시지 끝의 「옵션: <이름>」은 요청의 옵션 이름을 그대로 돌려준다. 이름은 `[A-Za-z][A-Za-z0-9_.-]{0,63}` 만 받고, 값은 어디에도 나오지 않는다) |
| 저장하지 못하는 DB 종류(Provider 가 없는 `DatabaseType`. P1-11 (720bb64 (2026-12-08))부터 배포되는 앱에서는 생기지 않는다. P1-09 까지는 `ORACLE`·`MSSQL`, P1-10a 까지는 `MSSQL` 이 이 답이었다. 코드 경로 `UNSUPPORTED_DATABASE_TYPE` 은 남아 있고 application 시험이 다룬다) | 400 | `INVALID_PARAMETER` | 없음 |
| 새 비밀번호 없는 수정이 정책에 걸림 | 400 | `PASSWORD_REQUIRED` | 없음 |
| 토큰 없음·틀림 | 401 | `UNAUTHORIZED` | 없음 |
| desktop 의 루프백·Host 검사 실패 | 403 | `FORBIDDEN` | 없음 |
| 없는 id, 형식이 틀린 id | 404 | `NOT_FOUND` | 없음 |
| 매핑하지 않은 메서드 | 405 | `METHOD_NOT_ALLOWED` | 없음 |
| 같은 이름(대소문자 무시) | 409 | `NAME_TAKEN` | 없음 |
| 버전이 다름 | 409 | `VERSION_CONFLICT` | 없음 |
| SQL 정의가 쓰는 연결의 DELETE, 그 연결의 `type` 을 바꾸는 PUT | 409 | `CONNECTION_IN_USE` | 없음 |
| 저장된 행이 규칙을 어김 | 409 | `STORED_CONNECTION_INVALID` | 어긴 필드 |
| 저장된 비밀번호의 키가 없음 | 409 | `PASSWORD_KEY_UNKNOWN` | 없음 |
| 저장된 비밀번호를 복호화하지 못함 | 409 | `PASSWORD_DAMAGED` | 없음 |
| JSON 이 아닌 Content-Type | 415 | `UNSUPPORTED_MEDIA_TYPE` | 없음 |
| 저장소 실패 | 500 | `STORE_FAILED` | 없음 |
| 저장소를 쓸 수 없는 문맥(저장소를 뺀 시험 구성) | 500 | `INTERNAL_ERROR` | 없음 |
| 저장소 사용 중 | 503 | `STORE_BUSY` | 없음 |

- 값 오류의 메시지는 「접속 설정이 올바르지 않습니다. 필드: <필드>」처럼 필드 이름만 말한다(`connectTimeoutSeconds` 는 API 이름 그대로). 거부된 값은 메시지에 없다.
- 검사 순서: JSON 읽기 → 빠진 값 → (PUT) `version` → 비밀번호 → (PUT) id 형식 → 도메인 규칙과 저장. 그래서 본문이 틀린 PUT 은 id 가 없어도 400 이다.

#### 인증 방식의 제한 (P1-09, 사람의 결정 Q4)

연결 시험과 풀은 TLS 모드에 따라 드라이버가 받아들일 인증 방식을 좁힌다([ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 10). 서버를 검증하지 않는 모드(PostgreSQL 은 옵션 없음·disable·allow·prefer·require, MariaDB 는 옵션 없음·disable·trust)에서는 평문 계열 인증(PostgreSQL `password`, MariaDB `mysql_clear_password`·PAM `dialog`)과 MariaDB `caching_sha2_password`(Connector/J 3.5.11 은 trust 에서 전체 인증이면 평문 비밀번호를 보낸다)를 쓰는 서버에 접속할 수 없다. GSS/Kerberos·SSPI 는 모든 모드에서 막힌다. verify-ca·verify-full 에서는 평문·PAM 인증과 `caching_sha2_password` 가 된다. scram-sha-256, md5, mysql_native_password, client_ed25519, parsec 은 영향이 없다. 거부는 막힌 방식에 아무것도 보내기 전에 일어나고, 시험 결과로는 `UNREACHABLE` 이다.

Oracle(P1-10 (a2b6c39 (2026-12-07)))에는 이런 인증 방식 목록이 없다. 사용자 이름 규칙(위 표)과 고정 속성 `oracle.jdbc.allowedLogonVersion=12` 만 강제하고, 인증 실패는 서버의 ORA-01017 로 `AUTHENTICATION_FAILED` 다. 잠긴 계정(ORA-28000), 만료된 비밀번호(28001), CREATE SESSION 권한 없음(1045)은 `CONNECTION_FAILED` 다. 강제하는 것과 하지 않는 것은 [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「인증 방식의 제한」이다.

#### Oracle 의 `sslMode` 와 `databaseName` (P1-10 (a2b6c39 (2026-12-07)))

Oracle 의 TLS 는 드라이버 속성이 아니라 URL 의 프로토콜로 고른다. 그래서 `sslMode` 는 Provider 가 해석하는 옵션이고 드라이버에 넘기지 않는다([ADR-030](ADR/ADR-030-oracle-provider.md) 결정 2, P1-10 의 사람의 결정 Q2 「disable < verify-ca < verify-full (권장)」).

| `sslMode` | URL | 서버 확인 |
|---|---|---|
| 없음, `disable` | `jdbc:oracle:thin:@//<host>:<port>/<databaseName>` (일반 TCP) | 없음. 서버가 요구하면 Oracle 자체 암호화는 된다 |
| `verify-ca` | `jdbc:oracle:thin:@tcps://<host>:<port>/<databaseName>` | 인증서 체인(JDK 기본 신뢰 저장소) |
| `verify-full` | 같은 `tcps://` | 체인과 호스트(인증서의 CN 또는 SAN) |

- 순서는 disable < verify-ca < verify-full 이고 옵션이 없으면 disable 이다. 새 비밀번호 없는 PUT 에서 이 순서로 약해지면 400 `PASSWORD_REQUIRED` 다(위).
- 값은 위 셋과 대소문자까지 정확히 같아야 한다(`Disable`, `require`, `trust` 등은 field `options` 의 400). 자체 서명 인증서는 JDK 신뢰 저장소에 넣는다. 전자 지갑은 받지 않는다.
- `databaseName` 은 리스너가 아는 서비스 이름이다. 모르는 서비스는 연결 시험에서 `DATABASE_NOT_FOUND`(ORA-12514)다.
- 실제 TCPS 서버로는 시험하지 않았다(BACKLOG P110-3).

#### SQL Server 의 `sslMode` 와 `username` (P1-11 (720bb64 (2026-12-08)))

SQL Server 의 `sslMode` 도 Provider 가 해석하는 옵션이고 드라이버에 넘기지 않는다. Provider 가 드라이버 속성 `encrypt`·`trustServerCertificate` 로 바꾼다([ADR-031](ADR/ADR-031-mssql-provider.md) 결정 2–4, P1-11 의 사람의 결정 (b) 「기본 verify-full (권장)」). URL 은 상수 `jdbc:sqlserver://` 이고 호스트·포트·`databaseName` 은 드라이버 속성으로 준다. 고정 속성 `authentication=SqlPassword`(사람의 결정 Q-A1 「SqlPassword 유지」) 때문에 드라이버는 모든 모드에서 암호화를 요구한다.

| `sslMode` | 드라이버 속성 | 실제 동작 (가짜 TDS 서버 시험 `SqlServerWireTest` 의 관찰) |
|---|---|---|
| `disable` | `encrypt=false`, `trustServerCertificate=false`(사람의 결정 Q-A2) | 관찰한 길은 verify-full 과 같다: PRELOGIN 에서 암호화를 요구하고, 서버가 받으면 인증서를 확인하는 신뢰 관리자로 TLS 를 시작한다(인증서 거부 자체는 관찰하지 않았다). TLS 를 지원하지 않거나 끈 서버에는 LOGIN7 전에 포기한다(`UNREACHABLE`). TLS 가 없는 서버에는 연결할 수 없다 |
| `trust` | `encrypt=true`, `trustServerCertificate=true` | TLS 이지만 서버 인증서를 확인하지 않는다. TLS 가 없는 서버에는 LOGIN7 전에 포기한다 |
| 없음, `verify-full` | `encrypt=true`, `trustServerCertificate=false` | TLS 와 인증서 확인(JDK 기본 신뢰 저장소). TLS 가 없는 서버에는 LOGIN7 전에 포기한다 |
| `strict` | `encrypt=strict`, `trustServerCertificate=false` | TDS 8: 첫 바이트부터 TLS 이고 인증서를 확인한다. SQL Server 2022 이상이 필요하다(실제 서버로는 시험하지 않았다) |

- 순서는 trust < disable < verify-full < strict 이고 옵션이 없으면 verify-full 이다(P1-12a (c1d7884 (2026-12-08))부터, P1-12 의 사람의 결정 Q3 「trust < disable로 변경 (권장)」, BACKLOG P111-1 완료. P1-11 의 순서는 disable < trust < verify-full < strict 였다). 새 비밀번호 없는 PUT 에서 이 순서로 약해지면 400 `PASSWORD_REQUIRED` 이고 아무것도 쓰지 않는다(위): disable → trust 는 400 `PASSWORD_REQUIRED`(행의 버전과 암호문이 그대로)이고, trust → disable 은 200 이며 비밀번호를 다시 암호화한다(`ConnectionAdminApiTest`). 위 표처럼 trust 는 인증서를 확인하지 않아 disable 보다 약해질 수 있기 때문이다(인증서 거부 자체는 관찰하지 않았다, BACKLOG P111-5). 이미 저장된 연결은 바뀌지 않는다.
- 세션 전체의 암호화와 호스트 이름 확인은 드라이버 바이트코드에서 본 것이고 실제 TLS 핸드셰이크로는 보지 않았다(BACKLOG P111-5).
- 값은 위 넷과 대소문자까지 정확히 같아야 한다(`Verify-Full`, `true`, `mandatory`, `verify-ca` 등은 field `options` 의 400). 드라이버 속성 이름(`encrypt`, `trustServerCertificate`, `hostNameInCertificate` 등)과 PostgreSQL 의 `sslmode` 도 field `options` 의 400 이고, 메시지는 옵션 이름만 말한다. 자체 서명 인증서는 JDK 신뢰 저장소에 넣거나 `trust` 를 고른다.
- `username`: 역슬래시가 든 이름은 field `username` 의 400 이고 메시지는 고정이다(값은 응답에 없다). Windows 인증과 Entra ID 인증은 지원하지 않는다(고정 속성 `integratedSecurity=false`, `authentication=SqlPassword`). `user@domain` 은 받는다.
- 연결 시험: 인증 실패는 오류 18456 의 `AUTHENTICATION_FAILED`, 열 수 없는 데이터베이스는 4060 의 `DATABASE_NOT_FOUND`, 잠긴·사용 안 함·만료된 로그인(18470, 18486, 18487, 18488)은 `CONNECTION_FAILED` 다. 가짜 서버의 오류 토큰으로 고정했고 실제 서버로는 시험하지 않았다.
- 통합 시험은 없다(사람의 결정 「Oracle만, MSSQL은 테스트 생략」). 실제 HTTP 시험(`ConnectionAdminApiTest`)이 만들기, PUT(trust → verify-full 은 새 비밀번호 없이 200), 저장된 연결의 시험(닫힌 루프백 포트의 `UNREACHABLE`), 지우기를 확인한다.

## 계획

### 데이터 API — `GET|POST /api/v1/{endpointPath}` (계획, Phase 3·4)

설계 §5.2. 결정은 [ADR-003](ADR/ADR-003-single-dispatcher-route-registry.md)과 [ADR-005](ADR/ADR-005-streaming-single-path.md)에 있다.

- 디스패처 컨트롤러 하나가 `RouteRegistry` 에서 API Definition 을 찾는다. URL 과 SQL 을 하드코딩하지 않는다.
- 파라미터: GET 은 query string, POST 는 JSON body. form-urlencoded 는 확장 지점으로 남긴다.
- 형식 선택: `?format=` → `Accept` → API 기본 `responseType` 순. CSV·XLSX·HTML 은 첨부 파일로 내려준다(Phase 5).
- 인증: `X-API-Key` 헤더(Phase 4).
- 성공 응답의 `meta` 는 `rowCount`, `executionTimeMs`, `truncated`, `requestId` 를 담는다.

| 상황 | HTTP | code |
|---|---|---|
| 없는 URL, 비활성 API | 404 | `API_NOT_FOUND` |
| 인증 실패 | 401 | `UNAUTHORIZED` |
| 권한 없음 | 403 | `FORBIDDEN` |
| 파라미터 누락·타입 오류 | 400 | `INVALID_PARAMETER` |
| SQL 실행 오류 | 500 | `QUERY_FAILED` |
| 쿼리·API timeout | 504 | `QUERY_TIMEOUT` |
| 속도·동시 실행 한도 초과 | 429 | `RATE_LIMITED` |
| XLSX 행 한도 초과 | 422 | `ROW_LIMIT_EXCEEDED` |
| API 서비스 중지 | 503 | `SERVICE_STOPPED` |
| 그 밖의 서버 오류 | 500 | `INTERNAL_ERROR` |

- **스트리밍 도중 오류:** 첫 행을 받은 뒤에 응답을 시작하므로 실행 전 오류는 정상적인 오류 응답이 된다. 도중 실패는 HTTP 상태를 바꿀 수 없으므로 연결을 끊고 이력에 실패로 남긴다.

### 관리 API — `/admin/api/v1` (계획, Phase 1-7)

설계 §5.3.

- 리소스: `connections`(구현됨, P1-09, caf7a72 (2026-12-07): 목록·만들기·읽기·고치기·지우기와 저장된 연결의 시험, 위 「연결 리소스」), `sql-definitions`, `api-definitions`, `api-keys`, `executions`, `dashboard`, `exports`, `runtime`(구현됨: `GET` 하나), `settings`.
- 주요 동작: 연결 테스트(저장된 연결은 구현됨. 저장하지 않은 초안의 시험 `POST /admin/api/v1/connections/test` 는 연결 화면과 함께 검토한다, Phase 6), SQL 파라미터 감지·테스트 실행·이력, 엔드포인트 중복 검사, API 활성·비활성, API 서비스 시작·중지, 런타임 상태.
- API Key 원문은 생성 응답에서 한 번만 내려간다([ADR-006](ADR/ADR-006-password-aes-gcm-api-key-hmac.md), Phase 4).
- 헬스 체크는 인증 없이 접근할 수 있어야 한다(Tauri 감독, Docker healthcheck).

### 인증 (계획)

- **관리자 토큰:** 구현됨 (P1-03). 위 「관리자 토큰 인증」을 본다.
- **API Key (Phase 4):** `X-API-Key` 헤더. HMAC-SHA-256 해시와 prefix 만 저장하고, API 별 권한은 `api_key_permission` 이다([ERD.md](ERD.md)).

### OpenAPI 계약 (계획, Phase 1·6)

관리 API 의 OpenAPI 문서(springdoc)를 `contracts/` 에 고정하고 TS 클라이언트를 생성한다([ADR-008](ADR/ADR-008-openapi-ts-client.md)). 저장소에는 아직 `contracts/` 가 없다. 데이터 API 의 OpenAPI 문서는 API Definition 에서 동적으로 만들고 API Explorer 메뉴가 쓴다.

### 운영 지표 엔드포인트 (계획, Phase 7)

[REQUIREMENTS.md](REQUIREMENTS.md) AR-1 OM-6. 런타임 안에서 Micrometer 미터를 읽어 관리 API 엔드포인트 하나가 공통 응답 형식으로 돌려준다. 경로는 Phase 7 에서 정하며 `runtime` 또는 `dashboard` 리소스 아래에 둔다. 관리자 토큰을 요구한다. actuator 의 `metrics`, `prometheus` 는 열지 않고 노출은 `health` 하나로 둔다. 보안 제약(OM-7)은 [SECURITY.md](SECURITY.md)에 있다.
