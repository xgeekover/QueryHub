# ADR-029 관리 API 의 연결 리소스: 계약, 오류 코드 22개, PUT 본문의 version, char[] 비밀번호 입력, CORS 쓰기 메서드, Provider 인증 제한

- 상태: 승인됨 (사람의 승인 2026-12-19, 아래 「근거」)
- 날짜: 2026-12-06
- 구현: 구현됨 (P1-09, caf7a72 (2026-12-07)). 실행해 본 곳은 macOS arm64 로컬(실제 Tomcat 위의 단위·웹 시험, 로컬 컨테이너 mariadb:12.3·postgres:16-alpine 의 HTTP 끝-끝 시험)과 P1-09 코드(공개 저장소의 fdffdaa)의 CI 실행 47720014539 다: `gates (ubuntu-24.04)` 의 build, test(runtime 단위 1913), lint, integration 60 이 모두 통과했다. Windows 작업은 desktop 만 돌므로 Windows 의 런타임, Linux·Windows 의 실제 앱 실행, Windows 출처 `http://tauri.localhost`, 실제 TLS 서버는 미검증이다(PLAT-1, P107-6)

## 맥락

- P1-08b 는 연결 정보를 저장하는 카탈로그(`ConnectionCatalog`)를 만들었고 HTTP API 는 없었다([ADR-028](ADR-028-connection-storage.md)). P1-09 가 관리 API 에 연결 리소스를 연다. P1-03 의 보안 층(관리자 토큰, desktop 의 루프백·Host 검사, 체인 순서, actuator 규칙)은 그대로 둔다([ADR-021](ADR-021-admin-token-bearer.md), [ADR-022](ADR-022-admin-token-implementation.md)).
- ADR-028 결정 8 의 ErrorCode 는 임시였다: 이름 중복과 버전 충돌은 `INVALID_PARAMETER`, 저장소 실패와 저장된 행·비밀번호의 문제는 `INTERNAL_ERROR` 였다. 클라이언트가 다시 시도할지, 다시 읽을지, 비밀번호를 다시 줄지 가릴 수 없었다.
- desktop 의 CORS 는 GET 과 `Authorization` 만 허용했다([ADR-015](ADR-015-desktop-fixed-port-and-cors.md)). WebView 에서 쓰기를 부를 수 없었다.
- Spring Boot 4.1.2 의 전역 Jackson 은 `FAIL_ON_UNKNOWN_PROPERTIES` 를 끈다(`spring-boot-jackson-4.1.2.jar` 의 `JacksonAutoConfiguration$AbstractMapperBuilderCustomizer.customize` 를 javap 로 확인). 그리고 Spring MVC 의 DEBUG·TRACE 로그는 요청 본문의 조각을 적는다(결정 6).
- 검증하지 않는 TLS 모드에서는 서버인 척하는 중간자가 평문 비밀번호를 받을 수 있었고(P108-5), 서버가 GSS 를 요구하면 pgjdbc 가 JAAS 로그인을 했다(P108A-R3). MariaDB 의 기회적 TLS(`allow`)를 받을지(P108A-R5)와 원시 JDBC URL 을 받을지(P107-1)도 정하지 않았다.
- P1-09 Planner 가 이 가운데 다섯 가지를 사람에게 물었다(Q1–Q5, 아래 「근거」).

## 결정

1. **리소스와 경로.** 기본 경로는 `/admin/api/v1/connections` 다(`runtime/adapter-web/src/main/java/com/queryhub/adapter/web/admin/connection/ConnectionAdminController.java`). 모든 경로는 P1-03 의 관리 체인 뒤에 있고 순서도 그대로다: 요청 ID → 방화벽 → 네트워크 검사(루프백·Host) → CORS → 토큰.

   | 메서드·경로 | 성공 | 본문 |
   |---|---|---|
   | `GET /admin/api/v1/connections` | 200 | `SuccessEnvelope<List<ConnectionListItem>>`, 이름 키 순서 |
   | `POST /admin/api/v1/connections` | 201, `Location: /admin/api/v1/connections/{id}`(상대 경로) | `SuccessEnvelope<ConnectionResponse>`, version 1. `consumes = application/json` |
   | `GET /admin/api/v1/connections/{id}` | 200 | `SuccessEnvelope<ConnectionResponse>` |
   | `PUT /admin/api/v1/connections/{id}` | 200 | `SuccessEnvelope<ConnectionResponse>`, version + 1. `consumes = application/json` |
   | `DELETE /admin/api/v1/connections/{id}` | 204, 본문 없음(`X-Request-Id` 는 있다) | — |
   | `POST /admin/api/v1/connections/{id}/test` | 200 | `SuccessEnvelope<ConnectionTestResponse>`. 본문은 보지 않는다(없어도 된다) |

   - 매핑하지 않은 메서드(모든 PATCH, 컬렉션의 PUT·DELETE, `/{id}` 의 POST, `/{id}/test` 의 GET)는 토큰이 있으면 405 `METHOD_NOT_ALLOWED` 와 `Allow` 헤더, 토큰이 없으면 401 이다. POST·PUT 의 Content-Type 이 JSON 이 아니거나 없으면 415 다.
   - `{id}` 가 `[A-Za-z0-9][A-Za-z0-9_-]{0,63}` 에 맞지 않으면 없는 id 와 같은 404 `NOT_FOUND` 다. 방화벽이 거부하는 경로(`%20`, `%2F`, `;` 등)는 토큰 검사 전의 400 이다.
   - 컨트롤러는 카탈로그를 `ObjectProvider<ConnectionCatalog>` 로 받아 요청마다 꺼낸다. 저장소가 없는 시험 문맥(`@QueryHubWebTest`)에서도 여섯 핸들러가 등록되고, 그때 응답은 500 `INTERNAL_ERROR` 다(`AdminPathCoverageTest` 가 여섯 핸들러를 정확히 센다).
   - 검사 순서. POST: JSON 읽기(깨진 JSON, 알 수 없는 속성, 타입 오류. 여럿이면 문서 순서의 첫째) → 저장소가 있는지 → 빠진 type·port·connectTimeoutSeconds·maxPoolSize·enabled → 비밀번호 → 카탈로그(이름, 호스트 같은 도메인 규칙, 지원하는 종류, 옵션 허용 목록, 이름 중복, 저장). PUT: JSON 읽기 → 저장소 → 빠진 필드 → version → 비밀번호(있으면) → id 형식(404) → 카탈로그(입력 → 없는 id 404 → 버전 409 → 새 비밀번호 없는 수정의 정책 → 쓰기). 그래서 본문이 틀린 PUT 은 id 가 없어도 400 이다.
2. **응답 본문.** `ConnectionResponse` 의 키는 이 순서로 정확히 열네 개다: `id`, `name`, `type`, `host`, `port`, `databaseName`, `username`, `connectTimeoutSeconds`, `maxPoolSize`, `options`, `enabled`, `version`, `createdAt`, `updatedAt`. `options` 는 늘 객체이고(이름 순서, 값 포함, 없으면 `{}`), `connectTimeoutSeconds` 는 `Duration.toSeconds()`, 시각은 `Instant.toString()` 의 ISO-8601 UTC 다. 비밀번호, 암호문, 키 id 필드는 없다(세 응답 레코드의 구성 요소 이름을 `password|secret|cipher|encrypted|key|unknown` 과 견주는 시험이 있다).
   - 목록 항목 `ConnectionListItem` 은 정상 행이면 `valid: true` 뒤에 같은 열네 키, 저장된 행이 규칙을 어기면 정확히 `{"valid":false,"id":"<id>"}` 다(ADR-028 결정 7). 그런 행이 있어도 나머지 행은 보인다.
   - `ConnectionTestResponse` 는 키 여덟 개가 null 이어도 늘 있다: `succeeded`, `outcome`, `failureKind`, `message`, `productName`, `productVersion`, `elapsedMillis`, `rejectedOption`. 시험 실패는 200 이고 `failureKind` 와 고정 메시지로 말한다.
3. **요청 본문.** POST 의 키는 `name`, `type`, `host`, `port`, `databaseName`, `username`, `connectTimeoutSeconds`, `maxPoolSize`, `options`, `enabled`, `password` 다. PUT 은 같은 키에 `version` 이 더해진다. JSON 수준에서는 모두 빠질 수 있고, 빠진 값은 웹 계층이나 도메인이 필드 이름과 함께 거부한다. `type` 은 `DatabaseType` 이름과 대소문자까지 같아야 한다(`postgresql` 은 필드 `type` 의 400, Provider 가 없는 이름(P1-09 에서는 `ORACLE`, P1-10 (a2b6c39 (2026-12-07))부터 P1-10a 까지는 `MSSQL`. P1-11 (720bb64 (2026-12-08))부터 앱에는 없다)은 필드 없는 400 `INVALID_PARAMETER` 와 `UNSUPPORTED_DATABASE_TYPE` 의 메시지). POST 의 `password` 는 반드시 있어야 하고, PUT 에서는 없거나 null 이면 「새 비밀번호 없음」(ADR-028 결정 4 의 정책)이다. 빈 문자열, 1024 자 초과, 짝 없는 서로게이트는 POST·PUT 모두 필드 `password` 의 400 이다. POST 의 `version` 은 알 수 없는 속성이다.
4. **오류 코드 22개와 상태.** `ErrorCode` 에 관리 리소스 코드 여덟 개를 더해 14개에서 22개가 됐다(P2-05 가 `SQL_REJECTED` 를, P2-06a 가 `STORED_SQL_DEFINITION_INVALID` 를 더해 지금은 24개다)(`runtime/domain/src/main/java/com/queryhub/domain/error/ErrorCode.java`, 상태는 `runtime/adapter-web/src/main/java/com/queryhub/adapter/web/common/error/ErrorHttpStatus.java` 의 switch 식이라 상태 없는 새 코드는 컴파일이 깨진다). 앞의 14개와 상태는 바뀌지 않았다: `API_NOT_FOUND` 404, `UNAUTHORIZED` 401, `FORBIDDEN` 403, `INVALID_PARAMETER` 400, `QUERY_FAILED` 500, `QUERY_TIMEOUT` 504, `RATE_LIMITED` 429, `ROW_LIMIT_EXCEEDED` 422, `SERVICE_STOPPED` 503, `INTERNAL_ERROR` 500, `NOT_FOUND` 404, `METHOD_NOT_ALLOWED` 405, `INVALID_REQUEST` 400, `UNSUPPORTED_MEDIA_TYPE` 415. 더한 여덟 개:

   | 코드 | HTTP | 카탈로그의 종류 | 클라이언트가 할 일 |
   |---|---|---|---|
   | `NAME_TAKEN` | 409 | 이름 키 중복(대소문자 무시) | 다른 이름 |
   | `VERSION_CONFLICT` | 409 | 기대한 버전과 다름 | 다시 읽고 고친다 |
   | `STORE_BUSY` | 503 | 저장소의 BUSY | 잠시 뒤 다시 |
   | `STORE_FAILED` | 500 | 그 밖의 저장소 실패 | 다시 시도, 계속되면 관리자 |
   | `PASSWORD_REQUIRED` | 400 | 새 비밀번호 없는 수정이 정책에 걸림 | 비밀번호를 함께 보낸다 |
   | `STORED_CONNECTION_INVALID` | 409 | 저장된 행이 규칙을 어김(필드 이름이 붙는다) | 고쳐 저장하거나 지운다 |
   | `PASSWORD_KEY_UNKNOWN` | 409 | 저장된 비밀번호를 암호화한 키가 없음 | 비밀번호를 다시 입력 |
   | `PASSWORD_DAMAGED` | 409 | 저장된 비밀번호를 복호화하지 못함 | 비밀번호를 다시 입력 |

   - 앞의 넷(`NAME_TAKEN`, `VERSION_CONFLICT`, `STORE_BUSY`, `STORE_FAILED`)은 다른 리소스도 쓸 수 있는 일반 이름이고 기본 메시지도 리소스를 말하지 않는다. 연결 리소스의 응답은 종류의 고정 메시지(`clientMessage()`)를 쓴다. 종류에서 코드로의 최종 대응은 ADR-028 결정 8 에 있다. `INTERNAL_ERROR` 로 가는 종류는 없다(시험이 있다).
   - **`field`.** `ErrorEnvelope.Detail` 에 선택 키 `field` 를 더했다. null 이면 키 자체가 없어 다른 응답은 그대로다. 값은 `[a-z][A-Za-z0-9]{0,63}` 만 받는다(아니면 `IllegalArgumentException`). 붙는 경우: 웹 계층의 빠진 값·타입 오류(그 필드), `INVALID_SETTINGS`·`STORED_CONNECTION_INVALID`(도메인 이름을 API 이름으로 바꾼다: `connectTimeout` → `connectTimeoutSeconds`, 메시지의 「필드: 」도 API 이름. API 필드 목록 밖의 이름은 붙이지 않는다), `OPTION_REJECTED` → `options`, `INVALID_PASSWORD` → `password`. 그 밖의 종류와 알 수 없는 속성에는 없다. 요청이 보낸 속성 이름은 `field` 에 들어가지 않는다(`jdbcUrl`, `encryptedPassword` 같은 이름을 넣는 시험이 있다).
   - **로그.** `GlobalExceptionHandler.queryHubErrorResponse` 가 상태로 수준을 정한다. 503(`STORE_BUSY`, `SERVICE_STOPPED`)은 WARN 「요청 처리 보류 (requestId=…, status=503, code=…)」 한 줄이고 스택 트레이스가 없다. 그 밖의 5xx 는 전처럼 ERROR 와 예외, 4xx 는 INFO 「요청 거부」다. 이 줄들에는 예외 메시지가 없다.
5. **낙관적 동시성.** PUT 본문의 `version` 이 저장된 버전과 다르면 409 `VERSION_CONFLICT` 이고 아무것도 쓰지 않는다. 카탈로그가 암호 호출 전에 비교하고 저장소가 쓰기 트랜잭션 안에서 다시 확인한다(ADR-028 결정 5). 성공하면 버전이 1 오른다. `version` 이 없거나 null 이거나 정수가 아니면 필드 `version` 의 400 이다. **DELETE 는 버전을 보지 않는다.** 그래서 다른 사람이 방금 고친 연결도 지워진다(지우는 사람은 고친 내용을 보지 못한다). 카탈로그·저장소 포트에 기대 버전을 더하는 일은 이번 범위 밖이다(P109-3).
6. **비밀번호 입력: `InputStream` 과 엄격한 `ConnectionRequestReader`.** POST·PUT 핸들러는 `@RequestBody` 객체가 아니라 요청의 `InputStream` 을 받고, 같은 패키지의 `ConnectionRequestReader` 가 전용 `JsonMapper` 로 스트림에서 바로 읽는다. 전역 Jackson 설정은 바꾸지 않았다.
   - 비밀번호는 `char[]` 다. 전용 역직렬화기는 JSON 문자열(`VALUE_STRING`)만 받고 파서의 문자 버퍼에서 새 `char[]` 로 바로 복사한다(`String` 을 만들지 않는다). 읽는 동안 만든 모든 `char[]` 를 목록에 모아, 돌려주는 요청이 쥔 것 말고는 `finally` 에서 0 으로 지운다(비밀번호 뒤에서 실패한 본문, 중복 키, 뒤따르는 토큰도). 컨트롤러는 요청의 배열을 0 으로 지우고 만든 `ConnectionPassword` 를 `destroy()` 한다. 카탈로그는 자기 사본을 쓰고 지운다(ADR-028).
   - **`@RequestBody` 를 쓰지 않는 까닭.** spring-webmvc 7.0.10 을 javap 로 보고 TRACE 로그로 확인했다. (a) DEBUG `ExceptionHandlerExceptionResolver : Resolved [...]` 는 예외의 `toString()` 전체이고, `HttpMessageNotReadableException` 의 메시지는 「JSON parse error: 」 뒤에 Jackson 의 원래 메시지를 붙이며 그 메시지는 요청의 글을 담는다(예: `Cannot deserialize value of type java.lang.Integer from String "<값>"`, `Unrecognized token '<값>'`). (b) TRACE `HandlerMethod : Arguments: [...]` 는 `@ExceptionHandler` 의 인자인 그 예외를 다시 적는다. (c) TRACE `RequestResponseBodyMethodProcessor : Read "application/json" to [...]` 는 읽은 객체의 `toString` 을 적는다. P1-09 개발 중 D2a 코드(객체 `@RequestBody`)에 대해 `ConnectionParseErrorLeakTest` 를 먼저 돌려 표지 값이 출력의 32 줄에 나오는 것을 확인했고(exit 1), 지금 코드에서는 `Resolved`·`Arguments` 줄에 고정 메시지와 `CoyoteInputStream@…` 만 있고 `Read` 줄은 없다.
   - **`byte[]` 를 쓰지 않는 까닭.** `LogFormatUtils.formatValue` 는 `ObjectUtils.nullSafeToString` 으로 원시 배열을 원소마다 찍으므로 `@RequestBody byte[]` 는 TRACE `Read` 줄에 본문 바이트를 십진수로 적는다. `ByteArrayHttpMessageConverter` 는 지울 수 없는 `ByteArrayOutputStream` 버퍼도 남긴다.
   - 응답, 오류 메시지, 요청 DTO 의 `toString`(`password=******`, 옵션은 이름만)에는 비밀번호가 없다.
7. **알 수 없는 속성과 엄격한 타입.** 전용 매퍼는 `FAIL_ON_UNKNOWN_PROPERTIES`, `FAIL_ON_TRAILING_TOKENS`, `STRICT_DUPLICATE_DETECTION` 을 켜고, `ACCEPT_FLOAT_AS_INT` 와 `ALLOW_COERCION_OF_SCALARS` 를 끄고, 문자열 필드에 숫자·불리언이 오는 것도 막는다. 그래서 문자열 → 숫자, 숫자·문자열 → 불리언, 소수 → 정수 같은 Jackson 기본 변환이 없다. Jackson 예외는 모두 원인 없는 새 예외로 바꾼다.
   - 알 수 없는 속성(POST 의 `version`, `jdbcUrl`, `encryptedPassword` 포함, 이름과 값과 상관없이): 400 `INVALID_REQUEST`, `field` 없음, 기본 메시지. 이름도 값도 응답과 로그에 나오지 않는다.
   - 아는 필드의 타입 오류(`"port":"abc"`, `"port":5432.7`, 범위 밖 정수, `"enabled":"true"`, 문자열 필드의 숫자, 문자열이 아닌 비밀번호, 문자열이 아닌 옵션 값, PUT 의 `"version":"3"`): 400 `INVALID_PARAMETER` 와 그 `field`, 메시지 「접속 설정이 올바르지 않습니다. 필드: <필드>」.
   - 깨진 JSON(필드 안의 깨진 숫자, 따옴표 없는 토큰 포함), 빈 본문, 객체가 아닌 최상위 값(`null` 포함), 중복 키, 뒤따르는 토큰: 400 `INVALID_REQUEST`, `field` 없음.
   - **크기 상한 (리뷰 RA2, cycle 2).** 전용 매퍼의 Jackson `StreamReadConstraints`: 본문 전체 `maxDocumentLength` 64 KiB(65,536 바이트), 문자열 값 하나 `maxStringLength` 4096 자(가장 긴 필드인 비밀번호 1024 자의 네 배). 넘으면 Jackson 이 거기서 읽기를 멈추고(`StreamConstraintsException`) 400 `INVALID_REQUEST`, `field` 없음, 기본 메시지다(값은 응답과 로그에 나오지 않는다). 필드 한도 안의 본문은 이스케이프 없는 UTF-8 로 써도 약 56 KiB 를 넘지 않는다(옵션 32 개의 값 512 자가 대부분이다). 4096 자 이하의 한도 초과(예: 비밀번호 1025 자, 호스트 254 자)는 지금처럼 그 필드의 오류다. `\uXXXX` 이스케이프로 늘린 본문은 한도 안의 값이어도 64 KiB 를 넘을 수 있고 그러면 `INVALID_REQUEST` 다. 꼭 64 KiB 인 본문과 꼭 4096 자인 값은 읽힌다(`ConnectionRequestReaderTest.bodiesAtTheSizeLimitsAreRead`, 넘는 쪽은 `bodiesOverTheSizeLimitsAreAnInvalidRequestWithoutField`, 실제 HTTP 는 `ConnectionAdminApiTest.bodiesOverTheSizeLimitsAre400InvalidRequestAndWriteNothing`).
   - **요청 스트림은 닫지 않는다 (리뷰 RA3).** `StreamReadFeature.AUTO_CLOSE_SOURCE` 를 껐다(기본값이면 파서를 닫을 때 원천 스트림도 닫는다). 스트림은 서블릿 컨테이너의 것이다(`theRequestStreamIsNeverClosed`).
   - `ConnectionRequestReaderTest`(94 건)가 이 표를 고정한다. 스칼라 변환과 소수 → 정수를 다시 켜고 엄격한 `char[]` 역직렬화기를 뺀 돌연변이에서 30 건이 실패했다.
8. **원시 JDBC URL 은 받지 않는다 (Q3).** URL 은 검사한 필드와 Provider 의 허용 옵션으로만 만든다(ADR-027). `jdbcUrl` 이 든 요청은 알 수 없는 속성이라 400 `INVALID_REQUEST` 다. 드라이버 옵션이 더 필요하면 옵션을 하나씩 허용 목록에 더하고 보안 분류를 한다(P108-4).
9. **CORS 쓰기 메서드 (Q1, Q2).** desktop 프로파일의 Tauri 출처 두 개(`tauri://localhost`, `http://tauri.localhost`)에 메서드 GET·POST·PUT·DELETE 와 요청 헤더 `Authorization`·`Content-Type` 을 허용한다(`AdminCorsConfiguration` 의 `ALLOWED_METHODS`, `ALLOWED_HEADERS` 두 상수만 바꿨다). 경로 `/admin/api/v1/**`, 자격 증명 없음, 노출 헤더 `X-Request-Id`, preflight 캐시 1800 초, 요청한 헤더가 모두 허용될 때만 통과, server 프로파일에는 CORS 없음, 관리 보안 체인의 구성과 순서는 그대로다. 쓰기에도 관리자 토큰이 필요하다(preflight 는 토큰 없이 답하고, 허용 출처의 토큰 없는 쓰기는 `Access-Control-Allow-Origin` 이 한 번 붙은 401). 다른 출처의 요청은 토큰 검사 전에 막힌다. 거부된 CORS 요청의 본문은 Spring 의 403 `Invalid CORS request` 그대로이고 `X-Request-Id` 가 붙는다(Q2, `AdminCorsTest.rejectedCorsRequestsKeepSpringsInvalidCorsRequestBody` 가 여섯 가지 거부로 고정한다). 결정 전체는 ADR-015 에 있다.
10. **Provider 인증 제한 (Q4).** 두 Provider 가 고정 속성으로 드라이버가 받아들일 인증 방식을 TLS 모드에 따라 좁힌다(`PostgreSqlJdbcProvider.requireAuth`, `MariaDbJdbcProvider.restrictedAuth`). 실제 TLS 모드는 옵션 값, 없으면 드라이버 기본값(pgjdbc `prefer`, Connector/J `disable`)이다. 서버를 검증하는 모드는 verify-ca 와 verify-full 이다.

    | Provider | 속성 | TLS 모드 | 값 |
    |---|---|---|---|
    | PostgreSQL | `requireAuth`(pgjdbc 42.7.14, 거부 목록) | 없음(=prefer), disable, allow, prefer, require | `!password,!gss,!sspi` |
    | PostgreSQL | `requireAuth` | verify-ca, verify-full | `!gss,!sspi` |
    | MariaDB | `restrictedAuth`(Connector/J 3.5.11, 허용 목록) | 없음(=disable), disable, trust | `mysql_native_password,client_ed25519,parsec` |
    | MariaDB | `restrictedAuth` | verify-ca, verify-full | 위 셋과 `caching_sha2_password,mysql_clear_password,dialog` |

    - 그래서 검증하지 않는 모드에서는 평문 계열(PostgreSQL `password`, MariaDB `mysql_clear_password`·PAM `dialog`)과 MariaDB `caching_sha2_password`(trust 에서 전체 인증이면 평문을 보낸다, 아래 「Connector/J 의 사실 고침」)를 막고, GSS/SSPI(PostgreSQL `gss`·`sspi`, MariaDB `auth_gssapi_client`)는 늘 막는다. scram-sha-256, md5, mysql_native_password, client_ed25519 같은 일반 방식은 영향이 없다. `parsec` 은 비밀번호를 싣지 않는 challenge-response 플러그인이라 허용했다. MariaDB 서버는 `caching_sha2_password` 를 쓰지 않으므로(MySQL 8 의 기본 플러그인이다) MariaDB 호환성은 그대로이고, 이 플러그인을 쓰는 계정은 verify-ca·verify-full 에서만 접속된다. 허용 값이 아닌 모드 값은 좁은 값을 받고(예외 없음), 공통 코드가 그 옵션을 이름으로 거부한다. `requireAuth`·`restrictedAuth` 는 고정 속성이라 같은 이름의 사용자 옵션은 대소문자와 상관없이 `OPTION_REJECTED` 다.
    - **막힌 방식에는 아무것도 보내기 전에 거부한다.** pgjdbc: `ConnectionFactoryImpl.doAuthentication` 은 첫 서버 메시지 전에 값을 해석하고, 인증 요청마다 `AuthMethod.checkAuth` 를 비밀번호 전송 전에 부른다(평문 요청 code 3 은 바이트코드 605–608 의 `checkAuth(PASSWORD)` 뒤에 635–651 의 전송). 거부는 `PSQLException`(「Authentication method is not allowed by requireAuth」, SQLState 08004)이다. Connector/J: `StandardClient.handleAuthentication` 이 서버의 첫 핸드셰이크 플러그인에 `AuthenticationPluginLoader.get`(restrictedAuth 검사, 08004/1251)을 `sendHandshakeResponse` 전에 부르고, `authenticationHandler` 가 AuthSwitch 마다 플러그인을 돌리기 전에 다시 부른다. 단위 시험 `PostgreSqlJdbcProviderTest.cleartextPasswordRequestIsRefusedBeforeThePasswordIsSent` 는 평문 비밀번호를 요청하는 가짜 서버(SSL·GSSENC 요청에 `N`)로 sslmode 없음·disable·allow·prefer 에서 클라이언트가 PasswordMessage(`p`)와 비밀번호 바이트를 보내지 않는 것을 확인하고, 대조 시험은 requireAuth 없는 드라이버가 같은 서버에 비밀번호를 보내는 것을 보인다. MariaDB 는 드라이버의 로더 검사로 일곱 플러그인 각각을 확인하고(`restrictedAuthFollowsTheTlsMode`), 가짜 MariaDB 서버 시험 `MariaDbAuthenticationWireTest`(cycle 2, 리뷰 RB1)가 선로에서 확인한다: 옵션 없음·disable·trust(TLS 가짜 서버) 각각에서 서버가 `caching_sha2_password` 를 고르면(첫 인사의 기본 플러그인, 또는 native 로 시작한 뒤 인증 전환) 클라이언트는 그 플러그인의 응답도 비밀번호 바이트도 보내지 않는다(첫 인사의 경우 인증 응답 자체가 없다). 대조 시험은 이 플러그인을 허용한 목록(verify-ca 이상의 목록)과 trust 로 같은 TLS 가짜 서버가 전체 인증(0x04) 뒤에 평문 비밀번호를 받는 것(검사가 비밀번호를 볼 수 있다는 것)을, 두 번째 대조는 TLS 없이(disable)는 같은 목록이어도 RSA 공개 키가 없어 평문이 나가지 않는 것을 보인다. TLS 인증서는 시험마다 JDK keytool 로 임시 디렉터리에 만들고 저장소에 두지 않는다. 검증 없는 목록에 `caching_sha2_password` 를 되돌린 돌연변이에서 여섯 경우가 모두 실패했다(trust 둘은 서버가 받은 바이트에 비밀번호가 있어서). P1-10(P1-09 리뷰 C2-R2)이 인증 전환의 대상을 가짜 서버의 매개변수로 바꾸고 trust 에서 서버가 `mysql_clear_password` 를 고르는 두 길(첫 인사의 기본 플러그인이면 인증 응답이 없고, 인증 전환이면 그 응답이 없다)과 그 대조(그 플러그인을 허용한 목록과 trust 면 인증 응답이나 전환 응답에 비밀번호가 있다)를 더했다. Connector/J 의 `HandshakeResponse` 는 첫 인사의 플러그인이 `mysql_clear_password` 이면 인증 응답에 비밀번호를 싣기 때문에, 거부가 인증 응답보다 먼저라는 순서를 선로에서 고정한다. 검증 없는 목록에 `mysql_clear_password` 를 더한 돌연변이에서 새 두 행이 모두 실패했다(받은 바이트에 비밀번호).
    - **Connector/J 의 사실 고침 (P108-5).** P1-08b 문서의 「PAM dialog 플러그인에는 TLS 검사가 없다」는 틀렸다. Connector/J 3.5.11 에서 `requireSecure()` 가 참인 플러그인은 `mysql_clear_password` 와 `dialog` 둘이고, `StandardClient` 는 첫 플러그인과 AuthSwitch 의 두 곳 모두에서 TLS(CLIENT_SSL 능력)나 유닉스 소켓이 없으면 그 플러그인을 거부한다(javap, 메시지 「a clear-text password plugin requires TLS or a local unix socket」). 이 검사는 TLS 가 있는지만 보고 인증서를 검증했는지는 보지 않는다. 그래서 P1-09 전에 이 두 플러그인이 평문을 보낼 수 있던 곳은 검증 없는 TLS 인 `trust` 였다(`disable` 은 TLS 가 없어 거부되고, verify-ca·verify-full 은 서버를 검증한다).
    - **`caching_sha2_password` 의 사실 고침 (리뷰 RA1, cycle 2).** cycle 1 의 이 문서와 Javadoc 은 「`caching_sha2_password` 는 인증서를 설정하지 않으면 TLS 위에서도 평문 비밀번호를 보내지 않는다(S1010)」고 적고 이 플러그인을 검증 없는 모드에서도 허용했다. 틀렸다. Connector/J 3.5.11 의 `CachingSha2PasswordPlugin.process`(javap): 서버가 전체 인증(0x04)을 요구하면 CLIENT_SSL 능력이 있을 때 sslMode 가 `TRUST` 이면 오프셋 208 의 `if_acmpeq` 로 S1010 거부(211–227)를 건너뛰어 228–280 에서 비밀번호의 UTF-8 바이트와 NUL 을 `AuthMoreRawPacket` 으로 보낸다. S1010 은 TRUST 가 아닌 모드에서 인증서 지문 검증이 남아 있을 때(process 의 넷째 인자)만 난다. 이 팩토리는 `requireSecure()` 를 바꾸지 않는다. 그래서 trust 의 중간자는 인증 전환으로 이 플러그인을 고르고 0x04 를 보내 평문 비밀번호를 받을 수 있었다(P1-09 전부터 열려 있던 길이고, Q4 가 막으려는 바로 그 공격이다). TLS 가 없으면(disable) 283 이후의 RSA 길로 가서 공개 키 파일도 `allowPublicKeyRetrieval` 도 없어 S1009 로 끝나므로 평문은 나가지 않는다. cycle 2 는 검증 없는 세 모드(옵션 없음, disable, trust)의 목록에서 이 플러그인을 빼고 verify-ca·verify-full 에만 둔다. 허용하는 셋은 javap 로 어느 모드에서도 비밀번호를 싣지 않는 것을 확인했다: `NativePasswordPlugin.process` 는 `encryptPassword`(SHA-1 스크램블)만, `Ed25519PasswordPlugin.process` 는 `ed25519SignWithPassword`(서버 난수에 대한 Ed25519 서명)만, `ParsecPasswordPlugin.process` 는 클라이언트 난수 32 바이트와 PBKDF2 로 만든 키의 서명만 쓴다. 첫 인사의 인증 응답(`HandshakeResponse.encode`)은 플러그인이 `mysql_clear_password` 일 때만 평문을 쓰고 그 밖에는 native 스크램블을 쓴다.
    - **드라이버를 올릴 때.** `restrictedAuth` 는 허용 목록이라 새 드라이버가 가져오는 새 플러그인은 검토해서 더하기 전까지 막힌다. `theDriverShipsExactlyTheReviewedAuthenticationPlugins` 가 드라이버의 플러그인 집합(일곱 개)을 고정하므로 바뀌면 시험이 실패한다. pgjdbc 의 `requireAuth` 는 거부 목록이라 새 인증 방식은 통과하지만, `requireAuthFollowsTheTlsMode` 가 드라이버의 `AuthMethod` 목록을 고정해 바뀌면 실패한다.
    - 실제 서버에서: 컨테이너 HTTP 끝-끝 시험(`DatabaseProviderContainerTest.connectionLifecycleOverRealHttpAgainstTheRealServer`)이 제한을 건 풀로 읽기 계정의 인증 방식을 확인했다: PostgreSQL `SELECT SYSTEM_USER` 가 `scram-sha-256:qh_reader`, MariaDB `mysql.user.plugin` 이 `mysql_native_password`.
11. **MariaDB `allow` 는 계속 받지 않는다 (Q5).** MariaDB 의 TLS 모드는 disable, trust, verify-ca, verify-full 그대로다(ADR-028 결정 4 의 순서). 기회적 TLS 는 중간자를 막지 못한다: 암호화만 원하면 trust, 보호가 필요하면 verify-ca/verify-full 을 쓴다. PostgreSQL 의 allow·prefer 는 드라이버 기본값(prefer)과 맞추기 위해 둔다.

## 검토한 대안

- **`@RequestBody` 객체 DTO.** Spring 의 DEBUG·TRACE 로그가 타입이 틀린 값과 깨진 토큰을 적는다(결정 6). `@RequestBody byte[]` 는 본문을 바이트 값으로 적는다.
- **레코드 DTO 에 `@JsonAnySetter`.** jackson-databind 3.1.7 실험에서 구성 요소 이름과 같은 키(`unknownProperties`, `extra`)가 말없이 버려졌다. 전용 매퍼의 `FAIL_ON_UNKNOWN_PROPERTIES` 로 바꿔 any-setter 가 필요 없어졌다.
- **CORS (Q1 의 다른 선택지).** Tauri Rust 커맨드가 대신 보내기(HTTP 클라이언트 크레이트가 없어 손으로 쓰거나 새 의존성), 결정만 하고 구현은 화면 태스크로 미루기, tauri-plugin-http(새 서드파티 의존성).
- **거부된 CORS 요청을 공통 오류 형식으로 (Q2 의 다른 선택지).** 관리 보안 체인의 CorsFilter 구성을 바꾸고 시험이 늘지만 브라우저는 CORS 로 거부된 응답의 본문을 화면 코드에 보이지 않는다.
- **원시 JDBC URL 을 드라이버별 파서와 허용 목록으로 받기, 또는 GET 에 파생 URL 보이기 (Q3 의 다른 선택지).** 크고 보안에 민감하다.
- **인증 제한을 문서만 고치고 미루기, 또는 TLS 모드와 상관없이 늘 막기 (Q4 의 다른 선택지).** 앞의 것은 노출이 그대로이고, 뒤의 것은 verify-ca/verify-full 로 서버를 검증하는 PAM·평문 인증 서버도 막는다.
- **MariaDB 순서에 `allow` 를 더하기 (Q5 의 다른 선택지).** ADR-028 의 순서 표, 고정 시험, Q1 정책의 순서가 바뀐다.

## 결과

- 좋아지는 점: WebView 에서 연결을 만들고 고치고 지우고 시험할 수 있다. 오류 코드가 할 일(다시 시도, 다시 읽기, 비밀번호 다시 입력, 고치거나 지우기)을 가린다. 비밀번호는 요청 본문에서만 받고 응답, 로그, 저장소 평문 어디에도 나오지 않는다(`ConnectionAdminApiTest` 가 모든 응답을, `ConnectionPasswordLeakTest` 가 TRACE 출력·응답·저장소 파일 바이트를 본다). 검증하지 않는 TLS 모드에서 드라이버가 평문 비밀번호를 보내는 길(PostgreSQL `password`, MariaDB `mysql_clear_password`·`dialog`, cycle 2 부터 `caching_sha2_password` 의 전체 인증까지)과 서버가 이끄는 GSS/JAAS 경로가 닫혔다(P108-5, P108A-R3).
- 치르는 값:
  - 검증하지 않는 TLS 모드에서 평문·PAM 인증만 쓰는 서버, `caching_sha2_password` 계정(MySQL 8 의 기본), 그리고 GSS/Kerberos·SSPI 인증 서버는 접속할 수 없다.
  - 검증하지 않는 모드가 막는 것은 평문 비밀번호뿐이다. 그 모드의 중간자는 여전히 연결을 가로채고, 비밀번호에서 나온 값(PostgreSQL md5·SCRAM 교환, MariaDB native 스크램블 등, 난수는 중간자가 고른다)을 볼 수 있어 오프라인 추측의 재료가 된다. 보호가 필요하면 verify-ca/verify-full 을 쓴다.
  - DELETE 에 버전이 없다(결정 5, P109-3).
  - Jackson 은 인코딩을 스스로 판별하고(UTF-8/16/32) Content-Type 의 `charset` 을 보지 않는다. 본문 크기는 64 KiB, 문자열 값 하나는 4096 자로 제한한다(결정 7, 리뷰 RA2). 그보다 큰 본문은 필드 한도 안의 값을 `\uXXXX` 로만 썼어도 `INVALID_REQUEST` 다.
  - 호스트는 저장된 문자열 그대로 비교하므로 대소문자나 IPv6 표기만 달라도 비밀번호를 다시 받는다(ADR-028, P108-3).
  - 드물게 `NAME_TAKEN`·`VERSION_CONFLICT`·`NOT_FOUND` 가 503 `STORE_BUSY` 로 보일 수 있다(ADR-028 「결과」의 롤백 쪽, P108-8).
- 남는 위험:
  - **지울 수 없는 사본.** Tomcat 의 입력 버퍼와 Jackson 의 재사용 파서 버퍼에 평문 비밀번호의 사본이 남는다. 애플리케이션 코드에는 본문의 `String`·`byte[]` 사본이 없다. JDBC 가 문자열을 요구해 생기는 짧은 사본도 그대로다(ADR-027).
  - **Tomcat coyote 의 TRACE.** tomcat-embed-core 11.0.27 의 `org.apache.coyote.http11.Http11InputBuffer.fill` 은 Logback TRACE(`org.apache.coyote`, `org.apache.coyote.http11` 이나 그 클래스)에서 받은 원시 버퍼를 `Received [...]` 로 적는다. 줄의 수준 표시는 DEBUG 다(JULI 의 trace 는 JUL FINER 이고 jul-to-slf4j 가 FINER 를 DEBUG 로 옮긴다). 그 버퍼에는 요청 줄, `Authorization: Bearer <관리자 토큰>`, JSON 본문의 평문 비밀번호가 함께 들어 있다. 같은 로거의 Logback DEBUG 에서는 이 버전이 적지 않는다(javap: `isTraceEnabled` 로만 닿는다). 시험 두 개가 이것을 고정한다: `ConnectionPasswordLeakTest.residualRiskTomcatCoyoteDebugDoesNotLogTheRawRequestBody`(DEBUG 에서 없음)와 `residualRiskTomcatCoyoteTraceLogsTheRawRequestBody`(TRACE 에서 있음). Tomcat 을 올리면 두 시험이 바뀐 것을 알린다. 애플리케이션 코드로 막을 수 없으므로 실제 비밀번호나 토큰이 오가는 곳에서는 이 로거를 켜지 않는다. 그래서 누출 시험의 TRACE 범위는 `org.apache.coyote`·`org.apache.tomcat` 을 뺀다(P109-1, [SECURITY.md](../SECURITY.md)).
  - **Spring JDBC 의 TRACE.** `org.springframework.jdbc.core.StatementCreatorUtils` 의 TRACE 「Setting SQL statement parameter value: column index 9, parameter value [qh1.…]」 가 만들기(INSERT, 열 번호 9)와 고치기(UPDATE, 열 번호 8)마다 저장하는 암호문을 한 번씩 적는다. 평문은 없다. `JdbcTemplate` 의 DEBUG 는 `?` 자리만 보인다. `org.springframework.jdbc`(나 `org.springframework` 전체)를 운영에서 TRACE 로 켜지 않는다(P108-2).
  - **인증 거부가 UNREACHABLE 로 보인다.** pgjdbc 의 requireAuth 거부(08004)는 표준 분류기가 SQLState 08 로 보아 연결 시험의 `UNREACHABLE`(「DB 서버에 연결할 수 없습니다. 호스트와 포트를 확인하세요.」)이 된다. 단위 시험이 이 결과를 고정한다. Connector/J 의 restrictedAuth 거부(08004/1251)도 `UNREACHABLE` 이다: 가짜 MariaDB 서버 시험 `MariaDbAuthenticationWireTest` 가 Provider 를 거친 결과로 고정한다(P1-10, P1-09 리뷰 C2-R1. 가짜 서버이고 실제 서버로는 아직 보지 않았다, P107-6). 더 분명한 종류는 알려진 한계로 남긴다(P109-2).
- 미검증: Windows 의 런타임과 Linux·Windows 의 실제 앱 실행(PLAT-1. Linux 의 runtime 단위·통합 시험은 CI 실행 47720014539 에서 통과했다), Windows 출처 `http://tauri.localhost` 의 실제 WebView, 실제 TLS 서버(require·verify-ca·verify-full 은 속성과 드라이버 해석으로만 고정했다, P107-6), 실제 MariaDB 서버의 인증 거부(가짜 서버 시험 `MariaDbAuthenticationWireTest` 만 있다, P109-2).
- 남은 문제([BACKLOG](../BACKLOG.md)): P107-6, P108-2(확인됨, 안내), P108-4, P108-8, P109-1–P109-3. P1-09 에서 닫은 것: P107-1(Q3), P108-3(안내), P108-5·P108A-R3(Q4), P108A-R5(Q5).

## 근거

- 사람의 승인 (2026-12-19, P2-02 에서 적음): Queen 이 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고 사람이 「네. 시작해주세요」라고 답했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15). 이 ADR 은 A-2 에서 따로 봤고(Q4 선택지의 글보다 더 막는다) 권장안은 「승인」이었다. 승인 전 상태 줄의 괄호는 「Q1–Q5 는 사람의 결정, 2026-12-06」였다.
- 사람의 결정 (2026-12-06, P1-09 Planner 질문, T-20261206-190802-7617). 다섯 가지 모두 권장 선택지다. 선택지의 글을 그대로 옮긴다.
  - Q1 CORS for write methods: 「Tauri 출처에만 쓰기 허용 (권장)」. Option text: desktop 프로파일에서 Tauri 출처 두 개에만 GET·POST·PUT·DELETE와 Authorization·Content-Type 헤더를 허용합니다. 쓰기에도 관리자 토큰이 필요하고, 다른 출처는 막히며, 토큰 없는 요청은 401입니다. server 프로파일은 지금처럼 CORS가 없습니다.
  - Q2 rejected-CORS body: 「지금 본문 유지, '정함'으로 기록 (권장)」. Option text: Spring의 403 'Invalid CORS request'를 그대로 두고 시험으로 고정합니다. 브라우저는 CORS로 거부된 응답 본문을 화면 코드에 보여 주지 않고, 요청 ID 헤더는 이미 붙습니다. 보안 체인 코드를 바꾸지 않습니다.
  - Q3 raw JDBC URL (P107-1): 「받지 않음 (권장)」. Option text: Phase 1에서는 받지 않습니다. jdbcUrl이 든 요청은 400입니다. 드라이버 옵션이 더 필요하면 옵션을 하나씩 허용 목록에 더하고 보안 분류를 합니다.
  - Q4 authentication restriction (P108-5, P108A-R3): 「검증 없는 TLS에서만 평문 차단 (권장)」. Option text: 서버를 검증하지 않는 모드(verify-ca 미만)에서만 평문 계열(PG password, MariaDB clear_password·PAM dialog)을 막고, GSS/Kerberos는 늘 막습니다. verify-ca/verify-full에서는 평문·PAM 인증이 계속 됩니다. scram-sha-256, md5, mysql_native_password 같은 일반 방식은 영향이 없습니다.
  - Q5 MariaDB allow (P108A-R5): 「계속 받지 않음 (권장)」. Option text: 지금처럼 받지 않고 까닭을 문서에 적습니다. 기회적 TLS는 중간자를 막지 못하고, 암호화만 원하면 trust, 보호가 필요하면 verify-ca/verify-full을 쓰면 됩니다. PostgreSQL의 allow·prefer는 드라이버 기본값과 맞추기 위해 둡니다.
- 오류 코드의 이름과 HTTP 상태, PUT 본문의 `version` 과 409 `VERSION_CONFLICT`, 버전 없는 DELETE, 요청 DTO 의 `char[]` 비밀번호, `ObjectProvider<ConnectionCatalog>` 는 P1-09 Planner 가 제안하고 Queen 이 받아들였다. `InputStream` 과 전용 매퍼(결정 6, 7), `field` 의 형식, 503 의 WARN 규칙, `parsec` 의 허용은 P1-09 개발 중에 개발자와 Queen 이 정했다. 사용자의 명시적 결정이 아니어서 상태는 제안이었고, 2026-12-19 에 사람이 승인했다(위 「사람의 승인」). Q1–Q5 의 부분은 사람의 결정이다.
