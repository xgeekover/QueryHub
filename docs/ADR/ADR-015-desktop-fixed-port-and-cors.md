# ADR-015 Desktop 포트 18580 고정과 Tauri 출처용 관리 API CORS

- 상태: 승인됨 (사람의 승인 2026-12-19, 아래 「근거」)
- 날짜: 2026-11-19
- 구현: 구현됨 (P0-C, f84c628). 쓰기 메서드와 `Content-Type` 은 P1-09, caf7a72 (2026-12-07)

## 맥락

승인된 설계 §1.2 는 Desktop 포트를 「설정값(충돌이 적은 기본값), 기본 바인딩 127.0.0.1」로 적었다. Phase 0 에는 설정 화면이 없다. 또 WebView 의 UI 는 다른 출처(`tauri://localhost`)에서 런타임의 관리 API 를 부르므로 브라우저의 CORS 규칙에 걸린다. 설계에는 CORS 에 관한 내용이 없다.

## 결정

- Desktop 포트는 18580 으로 고정한다. `desktop` 프로파일의 기본값(`runtime/app/src/main/resources/application-desktop.yml` 의 `server.address: 127.0.0.1`, `server.port: 18580`)과 셸의 `DESKTOP_PORT`(`desktop/src-tauri/src/runtime/supervisor.rs`)가 같고, 셸은 언제나 `--server.port=18580` 을 넘긴다. 포트가 이미 쓰이고 있으면 셸은 `port_in_use` 로 실패한다.
- 관리 API(`/admin/api/v1/**`)의 CORS 는 Tauri WebView 출처 두 개만 허용한다: `tauri://localhost`(macOS·Linux)와 `http://tauri.localhost`(Windows). 메서드는 GET·POST·PUT·DELETE, 허용하는 요청 헤더는 `Authorization`(P1-03, 관리자 토큰)과 `Content-Type` 이고(P1-09, 사람의 결정 Q1. P1-08b 까지는 GET 과 `Authorization` 만), 자격 증명(쿠키)은 쓰지 않는다. 노출 헤더는 `X-Request-Id`, 사전 요청 캐시는 1800 초다. 사전 요청(OPTIONS)에는 토큰 없이 답하고, 요청한 헤더가 모두 허용될 때만 통과시킨다. PATCH, HEAD 와 다른 요청 헤더(`If-Match`, `X-Foo` 등)는 사전 요청 전체를 거부한다. 쓰기에도 관리자 토큰이 필요하다: 허용 출처의 토큰 없는 쓰기는 401 이다. 출처 값이 잘못되면 기동을 멈춘다.
- 거부된 CORS 요청(다른 출처, `Origin: null`, 허용하지 않는 메서드나 헤더의 사전 요청)의 응답은 Spring 의 403 본문 `Invalid CORS request` 그대로다(사람의 결정 Q2). 공통 오류 형식이 아니고, `X-Request-Id` 는 붙으며 `Access-Control-Allow-*` 와 `WWW-Authenticate` 는 없다. CORS 는 토큰보다 먼저 검사하므로 다른 출처의 요청은 토큰이 있어도 이 403 이다.
- CORS 설정 키(`queryhub.admin.cors.allowed-origins`)는 `application-desktop.yml` 에만 있다. `server` 프로파일에는 CORS 가 없다.
- P1-03 부터 CORS 는 `WebMvcConfigurer` 매핑이 아니라 관리 Spring Security 체인의 `cors()` 가 쓰는 `CorsConfigurationSource` 다. 그래서 401·403 응답에도 허용 출처의 `Access-Control-Allow-Origin` 이 붙는다([ADR-022](ADR-022-admin-token-implementation.md)).
- WebView 의 CSP `connect-src` 는 `http://127.0.0.1:18580` 만 런타임 주소로 허용한다(`desktop/src-tauri/tauri.conf.json`).

## 결과

- 구현됨: 포트 기본값은 P0-A 부터 `application-desktop.yml` 에 있었고, 셸의 고정 전달과 CORS, CSP 는 P0-C 다. CORS 는 `runtime/adapter-web/src/main/java/com/queryhub/adapter/web/admin/cors/AdminCorsConfiguration.java` (`PATH_PATTERN`, `ALLOWED_METHODS = {"GET", "POST", "PUT", "DELETE"}`, `ALLOWED_HEADERS = {Authorization, Content-Type}`, `MAX_AGE_SECONDS = 1800`, `allowCredentials(false)`). P1-09 는 두 상수만 바꿨고 관리 보안 체인의 구성과 순서는 그대로다. 시험: `AdminCorsTest`(쓰기 사전 요청, 다른 출처, 토큰 없는 쓰기의 401, `rejectedCorsRequestsKeepSpringsInvalidCorsRequestBody` 의 여섯 가지 거부, server 프로파일), `AdminCorsConfigurationTest`.
- 치르는 값: 사용자가 포트를 바꿀 수 없다. 18580 을 다른 프로그램이 쓰면 Desktop 을 쓸 수 없다. 포트 설정은 계획 (Phase 6 설정 화면)이다. `tauri dev` 재빌드 때는 이전 런타임이 부모 감시에 걸릴 때까지 18580 을 붙잡고 있어 새 인스턴스의 자동 시작이 `port_in_use` 에 걸릴 수 있다([BACKLOG](../BACKLOG.md) P0C-R7).
- 쓰기를 허용한 값 (P1-09): CORS 허용 범위가 GET 에서 쓰기로 넓어졌다. 다른 출처는 사전 요청에서 막히고, 토큰 없는 단순 POST(`text/plain`)는 Origin 이 없거나 허용 출처이면 401, 다른 출처이면 토큰 검사 전의 403 `Invalid CORS request` 이고(`AdminCorsTest.rejectedCorsRequestsKeepSpringsInvalidCorsRequestBody`), DNS rebinding 은 Host 검사의 403 이고, 토큰이 있어도 JSON 이 아닌 본문은 415 다. 같은 PC 의 다른 Tauri 앱도 출처가 같지만 토큰이 없으면 401 이다(아래). 연결 리소스의 계약은 [ADR-029](ADR-029-connection-admin-api.md)에 있다.
- 거부된 CORS 요청의 본문은 공통 오류 형식과 다르다. 브라우저는 CORS 로 거부된 응답의 본문을 화면 코드에 보이지 않으므로 받아들였다(Q2, [SECURITY.md](../SECURITY.md)).
- 해결됨 (P1-03): 같은 PC 의 다른 Tauri 앱도 출처가 `tauri://localhost` 라 CORS 만으로는 관리 API 응답을 읽을 수 있었다. 이제 모든 관리 요청은 셸이 이 앱의 WebView 에만 주는 관리자 토큰을 요구하므로, 출처가 같아도 토큰이 없으면 401 이다([ADR-021](ADR-021-admin-token-bearer.md), [BACKLOG](../BACKLOG.md) P0A-I1 닫힘).

## 근거

- 사람의 승인 (2026-12-19, P2-02 에서 적음): Queen 이 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고 사람이 「네. 시작해주세요」라고 답했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15). 이 ADR 은 A-1 「함께 승인해도 되는 10건」에 들어 있었고 권장안은 「한꺼번에 승인」이었다.
- P0-C 계획과 구현에서 정했다. 사용자는 P0-C 의 커밋과 병합을 승인했지만(2026-11-19), 그것은 코드의 승인이고 이 결정의 승인이 아니다. 2026-12-19 에 사람이 승인했다(위 「사람의 승인」).
- 쓰기 메서드와 거부된 CORS 요청의 본문은 사람의 결정이다(2026-12-06, P1-09 Planner 질문, T-20261206-190802-7617. 원문 인용은 [ADR-029](ADR-029-connection-admin-api.md) 「근거」):
  - Q1 CORS for write methods: 「Tauri 출처에만 쓰기 허용 (권장)」. Option text: desktop 프로파일에서 Tauri 출처 두 개에만 GET·POST·PUT·DELETE와 Authorization·Content-Type 헤더를 허용합니다. 쓰기에도 관리자 토큰이 필요하고, 다른 출처는 막히며, 토큰 없는 요청은 401입니다. server 프로파일은 지금처럼 CORS가 없습니다.
  - Q2 rejected-CORS body: 「지금 본문 유지, '정함'으로 기록 (권장)」. Option text: Spring의 403 'Invalid CORS request'를 그대로 두고 시험으로 고정합니다. 브라우저는 CORS로 거부된 응답 본문을 화면 코드에 보여 주지 않고, 요청 ID 헤더는 이미 붙습니다. 보안 체인 코드를 바꾸지 않습니다.
  - 포트와 출처, 사전 요청 규칙 같은 이 ADR 의 나머지는 P0-C 에서 정했고, 2026-12-19 에 사람이 승인했다(위 「사람의 승인」).
- 설계와 다른 점은 [ARCHITECTURE.md](../ARCHITECTURE.md)의 「설계와 다른 구현」에 있다.
