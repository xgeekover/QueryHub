# QueryHub 요구사항

이 문서는 QueryHub 요구사항의 기준이다.

- **출처:** 사용자가 2026-11-15 에 준 명세 원문이다.
- **원문 보존:** `SPEC-VERBATIM-BEGIN` 표시와 `SPEC-VERBATIM-END` 표시 사이의 글은 원문을 한 글자도 바꾸지 않고 옮긴 것이다. 이 부분은 고치지 않는다. 오타나 낡은 내용이 있어도 그대로 둔다.
- **우선순위:** 원문 뒤의 [추가 요구사항 (승인된 변경)](#추가-요구사항-승인된-변경)은 사용자가 승인한 변경이다. 추가 요구사항이 원문의 어느 부분을 대체한다고 밝힌 곳에서는 추가 요구사항이 우선한다. 그 밖에는 원문이 기준이다.
- **상태 표기:** 모든 문서는 같은 말을 쓴다. 구현됨 (P0-x), 일부 구현, 계획 (Phase n), 미실측, 미검증. 무엇이 구현됐는지는 [ARCHITECTURE.md](ARCHITECTURE.md)와 [CHANGELOG.md](../CHANGELOG.md)를 본다.

<!-- SPEC-VERBATIM-BEGIN -->
프로젝트: QueryHub

SQL 기반 API 데이터 서비스 및 데이터 추출 데스크톱 플랫폼

목표는 SQL을 데이터베이스에 저장하고, 해당 SQL을 API와 연결하여 외부 시스템에서 HTTP API로 호출할 수 있는 데이터 서비스 플랫폼을 개발하는 것입니다.

단순한 SQL 클라이언트가 아니라 데이터웨어하우스(DW)의 데이터 조회 API 서버로 활용할 수 있는 독립형 제품을 개발합니다.

---

## 1. 프로젝트 목표

사용자가 데스크톱 애플리케이션에서 다음 작업을 수행할 수 있어야 합니다.

1. MSSQL, Oracle, MariaDB, PostgreSQL 데이터베이스 연결 관리
2. SQL 쿼리 등록 및 관리
3. SQL에 사용할 파라미터 변수 정의
4. SQL과 API Endpoint 연결
5. API HTTP Method 및 응답 형식 설정
6. 등록한 API를 데스크톱에서 직접 테스트
7. 테스트 결과를 데이터 그리드로 확인
8. JSON, XML, CSV, XLSX, HTML 형식으로 데이터 추출
9. API 서버 실행 및 중지
10. 외부 시스템에서 실제 API 호출
11. API 실행 이력 및 오류 관리

프로그램 가칭은 QueryHub입니다.

## 2. 아키텍처

다음 두 가지 실행 환경을 반드시 지원합니다.

### A. Desktop Mode

- Windows / macOS / Linux 지원
- Tauri 2 기반 데스크톱 애플리케이션
- React + TypeScript + Vite 프론트엔드
- Java Spring Boot Runtime을 로컬 프로세스로 실행
- Desktop UI에서 Runtime 시작 / 중지 / 상태 확인
- 로컬 또는 원격 DB 연결 설정
- SQL 및 API 관리

### B. Server Mode

- 동일한 Spring Boot Runtime을 독립 서버로 실행
- Docker 및 독립 실행 가능한 JAR 지원
- Desktop 앱과 무관하게 API 서비스 지속 운영
- 외부 시스템에서 API 호출 가능
- API 관리용 Metadata DB와 실제 조회용 Business DB 분리

Desktop Mode와 Server Mode는 동일한 Runtime Core 및 API Contract를 사용해야 합니다.

## 3. 기술 스택

### Frontend

- React 18+
- TypeScript
- Vite
- Tauri 2
- Tailwind CSS
- shadcn/ui
- TanStack Query
- TanStack Table
- Monaco Editor (SQL Editor)
- Recharts (Dashboard)

### Backend

- Java 17 이상
- Spring Boot 3.x
- Spring Web
- Spring JDBC
- NamedParameterJdbcTemplate
- HikariCP
- Spring Security
- Springdoc OpenAPI
- Gradle

### Metadata Database

- MariaDB
- Flyway

### Data Export

- Jackson: JSON
- Jackson XML: XML
- Apache Commons CSV: CSV
- Apache POI SXSSF: Excel XLSX
- Thymeleaf 또는 안전한 HTML Template: HTML

### Testing

- JUnit 5
- Mockito
- Spring Boot Test
- Testcontainers
- Playwright

## 4. 데이터베이스 지원

다음 4개 DB를 필수 지원합니다.

1. Microsoft SQL Server
2. Oracle Database
3. MariaDB
4. PostgreSQL

각 데이터베이스는 JDBC Driver 기반으로 연결합니다.

DatabaseProvider 인터페이스를 정의하고 DB별 구현체를 분리합니다.

필요한 기능:

- Connection 생성
- Connection Test
- Connection Pool 관리
- Connection Timeout
- Query Timeout
- PreparedStatement 실행
- Named Parameter Binding
- ResultSet Metadata 조회
- JDBC 타입 변환
- 대용량 데이터 Streaming
- DB별 Pagination SQL 처리
- DB별 오류 메시지 표준화

SQL 문법은 DB별로 작성하는 것을 기본으로 합니다.

하나의 SQL이 모든 DB에서 동일하게 동작한다고 가정하지 않습니다.

## 5. 핵심 데이터 모델

다음 엔티티를 설계합니다.

### DatabaseConnection

- id
- connectionName
- databaseType
- host
- port
- databaseName
- username
- encryptedPassword
- jdbcUrl
- connectionProperties
- connectionTimeout
- enabled
- createdAt
- updatedAt

### SqlDefinition

- id
- sqlCode
- sqlName
- description
- databaseConnectionId
- sqlContent
- queryType
- version
- enabled
- createdAt
- updatedAt

### SqlParameter

- id
- sqlDefinitionId
- parameterName
- dataType
- required
- defaultValue
- description
- validationRule
- displayOrder

지원 타입:
STRING, INTEGER, LONG, DECIMAL, BOOLEAN, DATE, TIME, DATETIME, TIMESTAMP

### ApiDefinition

- id
- apiCode
- apiName
- description
- endpointPath
- httpMethod
- sqlDefinitionId
- responseType
- authenticationType
- cacheEnabled
- cacheTtlSeconds
- maxRows
- timeoutSeconds
- enabled
- version
- createdAt
- updatedAt

### ApiExecutionHistory

- id
- apiDefinitionId
- requestId
- requestedAt
- requestedBy
- executionTimeMs
- resultRowCount
- responseFormat
- status
- errorCode
- errorMessage

### ApiKey

- id
- keyName
- keyHash
- permissions
- expiresAt
- enabled
- createdAt

필요한 추가 엔티티는 아키텍처 판단에 따라 설계합니다.

ERD와 Flyway Migration을 함께 관리합니다.

## 6. API 설계

API는 등록된 API Definition을 기반으로 동적으로 실행되어야 합니다.

예시:

`POST /api/v1/orders/search`

Request:

```json
{
  "startDate": "2026-11-01",
  "endDate": "2026-11-15",
  "customerId": "CUST001"
}
```

Response JSON:

```json
{
  "success": true,
  "data": [
    {
      "orderId": 1001,
      "customerName": "Customer A",
      "orderAmount": 150000
    }
  ],
  "meta": {
    "rowCount": 1,
    "executionTimeMs": 35
  }
}
```

응답 형식은 다음을 지원합니다.

- JSON
- XML
- CSV
- XLSX
- HTML

응답 형식 선택은 Accept Header 및 명시적인 format 파라미터를 지원합니다.

예시:

- `?format=json`
- `?format=xml`
- `?format=csv`
- `?format=xlsx`
- `?format=html`

GET과 POST를 지원합니다.

GET은 Query Parameter, POST는 JSON Body를 기본 지원합니다.

필요한 경우 Form URL Encoded 요청도 확장 가능하도록 설계합니다.

API Endpoint는 SQL Definition과 API Definition을 연결하는 구조로 구현합니다.

API URL과 SQL 내용을 하드코딩하지 않습니다.

## 7. Parameter Binding

가장 중요한 기능 중 하나입니다.

SQL에 다음과 같은 Named Parameter를 사용할 수 있어야 합니다.

```sql
SELECT *
FROM TB_ORDERS
WHERE ORDER_DATE >= :startDate
AND ORDER_DATE <= :endDate
AND CUSTOMER_ID = :customerId
```

사용자는 Desktop UI에서 다음 변수를 관리할 수 있어야 합니다.

- 변수명
- 데이터 타입
- 필수 여부
- 기본값
- 입력값 검증
- 설명
- UI 표시 순서

파라미터는 반드시 PreparedStatement 기반으로 바인딩합니다.

문자열 단순 치환은 금지합니다.

IN 절 등 컬렉션 파라미터도 별도로 지원합니다.

파라미터 정의와 SQL 내 실제 변수의 일치 여부를 저장 전 검증합니다.

## 8. Desktop UI

전문적인 데이터베이스 관리 도구의 디자인을 구현합니다.

DbGate와 DBeaver의 UI/UX를 참고하되 QueryHub에 맞는 독립적인 디자인을 구현합니다.

### 메뉴 구성

1. Dashboard
2. Database Connections
3. SQL Repository
4. API Designer
5. API Tester
6. API Explorer
7. Execution History
8. Data Export
9. Security
10. Settings

### Dashboard

표시 항목:

- 전체 DB 연결 수
- 활성 API 수
- 오늘 API 호출 수
- 성공 / 실패 호출 수
- 평균 응답 시간
- 최근 실행 API
- API별 호출 통계
- 오류 발생 현황

### Database Connections

- DB 연결 등록 / 수정 / 삭제
- DB 종류 선택
- 연결 테스트
- 연결 상태 표시
- 연결별 SQL 목록
- 연결별 활성 API 목록

### SQL Repository

- SQL 목록 조회
- SQL 등록 / 수정 / 삭제
- SQL Editor
- SQL Syntax Highlighting
- SQL Formatting
- 파라미터 자동 감지
- SQL 실행 테스트
- 실행 결과 미리보기
- SQL 버전 관리
- 변경 이력 확인

SQL 편집 화면은 코드 에디터와 결과 데이터 그리드를 분할하여 구성합니다.

### API Designer

- API Name
- API Code
- HTTP Method
- Endpoint URL
- SQL Definition 연결
- Parameter Mapping
- Response Format
- Authentication
- Timeout
- Max Rows
- Cache 설정
- Enable / Disable

API 등록 시 Endpoint 중복 검사를 수행합니다.

### API Tester

Postman과 유사한 테스트 인터페이스를 구현합니다.

- HTTP Method 선택
- Endpoint 표시
- Parameters 입력
- JSON Body 편집
- API Key 설정
- Execute 버튼
- HTTP Status 확인
- Response Headers 확인
- Response Body 확인
- Execution Time 표시
- Result Grid 표시
- JSON / XML / CSV / XLSX 다운로드

### Data Export

지원 형식:

- HTML
- JSON
- XML
- CSV
- XLSX

HTML은 별도의 파일로 다운로드할 수 있도록 합니다.

CSV는 UTF-8 BOM 옵션을 지원합니다.

Excel은 대용량 데이터 처리에 SXSSF를 활용합니다.

Export 시 컬럼명과 데이터 타입을 유지합니다.

날짜, 숫자, NULL, 한글, 특수문자 처리에 주의합니다.

## 9. 보안 및 운영 정책

DW API 서버로 활용할 수 있도록 반드시 다음 정책을 적용합니다.

1. 기본적으로 SELECT 전용 SQL만 실행합니다.
2. INSERT, UPDATE, DELETE, DDL은 기본 차단합니다.
3. 허용된 SQL만 실행하는 Allowlist 정책을 구현합니다.
4. DB 계정은 읽기 전용 계정 사용을 권장합니다.
5. SQL Injection 방지
6. API Key 인증
7. API Key는 원문을 저장하지 않고 Hash 저장
8. DB 비밀번호 암호화 저장
9. API별 접근 권한 관리
10. 요청 및 응답 로그의 민감정보 마스킹
11. Query Timeout
12. API Timeout
13. 최대 조회 건수 제한
14. 동시 실행 수 제한
15. Connection Pool 제한
16. API 호출 Rate Limit
17. 오류 발생 시 DB 상세 정보 외부 노출 금지

SQL 문자열 검사만으로 SELECT 전용 정책을 완벽하게 구현할 수 있다고 가정하지 않습니다.

SQL Parser 또는 DB 권한과 읽기 전용 트랜잭션을 함께 활용하여 안전성을 확보합니다.

## 10. 성능 및 대용량 데이터

대용량 DW 조회를 고려하여 설계합니다.

- JDBC Fetch Size
- Streaming ResultSet
- CSV Streaming Response
- JSON Streaming 또는 제한된 크기의 응답 처리
- XLSX SXSSF Streaming
- 최대 Row Limit
- Pagination
- Query Timeout
- Connection Pool 관리
- API 동시 실행 제한
- 메모리 사용량 관리

대용량 결과를 List에 전부 적재한 뒤 파일로 변환하는 구조는 금지합니다.

XLSX의 최대 행 제한을 고려하고, 초과 시 명확한 오류 또는 분할 파일 정책을 적용합니다.

## 11. 개발 단계

각 Phase는 구현 → 테스트 → 코드 리뷰 → 품질 게이트 순서로 진행합니다.

### Phase 0. 프로젝트 기반 구축

- 프로젝트 초기화
- 멀티 모듈 구조
- Clean Architecture
- Gradle 설정
- Flyway 설정
- 공통 예외 및 응답 처리
- CI 빌드

### Phase 1. DB Connection Management

- 4개 DB Driver 연결
- Connection CRUD
- Connection Test
- Connection Pool
- DB별 통합 테스트

### Phase 2. SQL Repository

- SQL CRUD
- SQL Editor
- Named Parameter Parser
- Parameter Definition
- SQL Test Execution
- Query History

### Phase 3. API Management

- API Definition CRUD
- SQL Mapping
- HTTP Method
- Endpoint Router
- Parameter Binding
- API Enable / Disable

### Phase 4. API Runtime

- Dynamic API Execution
- JSON Response
- XML Response
- GET / POST
- API Key
- Error Handling
- API Integration Test

### Phase 5. Data Export

- HTML
- JSON
- XML
- CSV
- XLSX
- Streaming Export
- 한글 및 특수문자 검증

### Phase 6. Desktop Application

- Tauri 연동
- React UI
- Database UI
- SQL Repository UI
- API Designer
- API Tester
- Export UI

### Phase 7. Monitoring & Security

- Execution History
- Dashboard
- API Key Management
- Query Timeout
- Rate Limit
- Access Control
- Logging
- Audit

### Phase 8. Deployment & Stabilization

- Desktop Installer
- Windows / macOS / Linux 빌드
- Server JAR
- Docker Image
- Configuration Profile
- 운영 문서
- API 문서
- 통합 테스트
- 성능 테스트
- 보안 테스트

## 12. 테스트 기준

다음 테스트를 반드시 수행합니다.

### Database Test

- MSSQL 연결 및 SELECT
- Oracle 연결 및 SELECT
- MariaDB 연결 및 SELECT
- PostgreSQL 연결 및 SELECT

### Parameter Test

- 정상 파라미터
- 필수 파라미터 누락
- 잘못된 데이터 타입
- NULL
- 기본값
- SQL Injection 시도
- 컬렉션 파라미터

### API Test

- GET
- POST
- 잘못된 URL
- 비활성 API
- 인증 실패
- 파라미터 검증 실패
- SQL 오류
- Timeout

### Export Test

- JSON
- XML
- CSV
- XLSX
- HTML
- 한글
- NULL
- 날짜 및 숫자
- 대용량 데이터

### Performance Test

- 1,000건
- 10,000건
- 100,000건
- 동시 요청
- Connection Pool 한계
- 메모리 사용량
- 응답 시간

테스트 결과를 문서화합니다.

## 13. 프로젝트 산출물

다음 문서를 생성하고 유지 관리합니다.

- README.md
- ARCHITECTURE.md
- ADR/
- ERD.md
- API_SPECIFICATION.md
- DATABASE_SUPPORT.md
- SECURITY.md
- DEPLOYMENT.md
- TEST_PLAN.md
- CHANGELOG.md

각 Phase 완료 시 구현 기능, 테스트 결과, 남은 문제를 기록합니다.

## 14. 개발 운영 원칙

- Clean Architecture를 준수합니다.
- Controller에 비즈니스 로직을 작성하지 않습니다.
- Database별 구현체를 분리합니다.
- 공통 인터페이스를 활용합니다.
- 테스트 가능한 구조를 유지합니다.
- SOLID 원칙을 적용합니다.
- 중복 코드 생성을 최소화합니다.
- 기능 구현 후 반드시 테스트합니다.
- 테스트 실패를 무시하지 않습니다.
- Mock 테스트만으로 실제 DB 호환성을 통과 처리하지 않습니다.
- 기존 기능이 깨지는 변경을 금지합니다.
- 모든 DB 비밀번호와 API Key는 안전하게 관리합니다.
- 운영 환경에서 SQL 원문과 민감정보를 무분별하게 로그에 기록하지 않습니다.

## 15. 최초 작업 지시

지금 당장 전체 시스템을 구현하지 마십시오.

먼저 다음 작업을 수행합니다.

1. 프로젝트 전체 아키텍처 제안
2. Desktop과 Runtime 분리 구조 확정
3. Clean Architecture 모듈 설계
4. ERD 초안
5. API Contract 초안
6. DB별 Driver 및 호환성 검토
7. Phase별 작업 계획 작성
8. 각 Phase별 품질 게이트 정의
9. 위험 요소 및 기술적 의사결정 문서 작성

이후 Phase 0 구현 계획을 제시합니다.

작업 시작 전 설계 내용을 사용자에게 보여주고 승인을 받습니다.

승인 전에는 실제 파일 생성이나 대규모 코드 수정을 진행하지 않습니다.

최종 목표는 단순히 SQL을 실행하는 도구가 아니라, 여러 데이터베이스를 연결하고 SQL을 API로 서비스하며 데이터를 다양한 파일 형식으로 제공할 수 있는 독립형 DW Data API Platform을 완성하는 것입니다.
<!-- SPEC-VERBATIM-END -->

## 추가 요구사항 (승인된 변경)

원문 뒤에 사용자가 승인한 변경을 적는다. 항목마다 승인 날짜와 승인 문구를 그대로 인용한다. 결정의 이유는 링크한 ADR 에 있고, 구현 상태는 각 ADR 의 `구현` 줄과 [CHANGELOG.md](../CHANGELOG.md)를 본다.

### AR-0 설계 결정 D1–D4 (승인 2026-11-15)

사용자는 2026-11-15 에 Queen 이 제안한 설계를 다음 문구로 승인했다.

> 「1. 권장하는 방향으로 진행해줘. 2. MariaDB로 단일로 진행해줘. 3. 관리 포트와 데이터 포트는 굳이 분리하지 말고, 일단 같게 유지해줘. 나중에 필요하면 그 때 분리하자. 4. 승인할게.」

문구의 번호는 결정에 이렇게 대응한다: 1 = D1, 2 = D2, 3 = D3, 4 = D4 (설계 전체 승인, 여기에 D4 가 들어 있다).

| 결정 | 승인된 내용 | 대체하는 원문 | 문서 |
|---|---|---|---|
| D1 | Spring Boot 4.1 + Java 21. **Java 21 부분은 [AR-2](#ar-2-java-17-에서-실행-승인-2026-11-23) / [ADR-025](ADR/ADR-025-java-17-baseline.md) 가 대체했다 (2026-11-23): Spring Boot 4.1 은 그대로이고 Java 17 로 컴파일·테스트·실행한다** | 원문 3절 Backend 의 「Java 17 이상」, 「Spring Boot 3.x」 | [ADR-010](ADR/ADR-010-spring-boot-4-java-21.md), [ADR-025](ADR/ADR-025-java-17-baseline.md) |
| D2 | Metadata DB 는 Desktop Mode 와 Server Mode 모두 MariaDB 하나다. 내장 DB(H2)를 쓰자는 제안은 반려됐다. **이 결정은 [ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) 이 대체했다 (2026-11-23): 사용자가 「2. SQLite 내장」과 「3. 권장하는 반식으로 진행」으로 답해, Metadata 저장소는 두 모드 모두 내장 SQLite 이고 MariaDB 는 metadata 저장소 선택지로 남지 않는다([AR-2](#ar-2-java-17-에서-실행-승인-2026-11-23) 2·3항). 구현됨 (P1-06, 39c90e1 (2026-11-23)). MariaDB 는 업무 DB 로서 지원한다(P1-07 의 MariaDB Provider, [ADR-027](ADR/ADR-027-database-provider.md))** | 원문 3절 Metadata Database 의 「MariaDB」를 두 모드 모두에 적용한다는 확인이었다. ADR-026 부터는 원문 3절의 「MariaDB」와 다르다([ARCHITECTURE.md](ARCHITECTURE.md) 「설계와 다른 구현」 13) | [ADR-009](ADR/ADR-009-mariadb-metadata-db.md) (대체됨), [ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) |
| D3 | HTTP 포트는 하나다. 관리 API 와 데이터 API 는 경로로 나눈다. 포트 분리는 「나중에 필요하면 그 때」 정한다 | 원문에는 포트에 관한 문장이 없다. 새로 정한 것이다 | [ADR-002](ADR/ADR-002-single-http-port.md) |
| D4 | Phase 0 에 Desktop 셸 스파이크(Tauri 에서 런타임 기동·중지·헬스 표시)를 넣는다. UI 본 구현은 Phase 6 그대로다 | 원문 11절 「Phase 0. 프로젝트 기반 구축」 목록(Desktop 없음)과 「Phase 6. Desktop Application」의 「Tauri 연동」 | [ARCHITECTURE.md 의 Phase 계획](ARCHITECTURE.md#phase-계획) |

### AR-1 런타임 운영 지표 (승인 2026-11-19, 계획)

**승인.** 2026-11-19 에 사용자가 Queen 의 제안을 승인했다. 승인 문구는 사용자 답의 둘째 항목 「2. 진행해주세요」다.

**동기.** 제안은 Phase 0 Desktop 셸 화면을 본 사용자의 다음 질문에 대한 답이었다.

> 저 앱화면의 역할이 뭐야? 백엔드 데몬 서버 역할을 하는 거야? 로그 창도 없고, 요청 Queue, 레이턴시나 쿼리 조회 속도, 여러 요청으로 인한 멀티 쓰레드 수량 등에 대한 정보는 하나도 없는데, 있는게 좋지 않을까?

**승인된 제안 (원문 그대로).**

> 계획에 없어서 추가하면 좋은 것: 런타임 로그 창(셸이 이미 런타임 출력 마지막 200줄을 비밀번호를 가린 채 보관하고 있어서 붙이기 쉽습니다), 처리 중 요청 수와 대기열(DB 연결 풀(Hikari)에서 연결을 기다리는 요청 수(DB별), Phase 7의 동시 실행 제한에 걸려 기다리는 요청 수), 스레드(Tomcat 요청 스레드 사용 중/최대, DB 풀 사용 중/유휴/대기), 레이턴시(API별 p50/p95/p99, 전체 응답 시간과 그중 DB 쿼리 시간을 나눠서), JVM 힙 사용량 정도. 수치는 Spring Boot가 이미 가진 Micrometer 지표에서 가져와 관리 API로 넘기면 됩니다(actuator를 외부로 직접 여는 방식은 R1에서 막은 경로라 쓰지 않습니다). 이 항목들을 "런타임 운영 지표"로 계획에 넣는 걸 권합니다(화면은 Phase 6 Dashboard, 지표 수집은 Phase 7 모니터링 범위). 다음 문서 기준선 작업(docs/ARCHITECTURE.md, Phase 계획) 때 이 요구를 정식으로 적어 두겠습니다.

[편집자 주: 인용문의 「R1」은 P0-C 코드 리뷰 1회차의 지적 R1 이다. 셸의 환경변수(`SERVER_ADDRESS`, `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE` 같은 것)가 자식 런타임에 그대로 넘어가 바인딩 주소나 actuator 노출을 바꿀 수 있었다. 지금은 자식 환경 허용 목록으로 막혀 있다. 결정은 [ADR-013](ADR/ADR-013-desktop-child-env-allowlist.md)에 있다. 이 주는 인용문의 일부가 아니다.]

**요구사항.** 아래 OM-1..OM-7 은 모두 **계획**이다. 화면은 Phase 6 Dashboard, 지표 수집과 관리 API 엔드포인트는 Phase 7 모니터링 범위다.

| ID | 요구 | 상태 |
|---|---|---|
| OM-1 | **런타임 로그 창.** Desktop 셸이 이미 보관하는 런타임 출력을 화면에 보여 준다. 셸은 출력을 링 버퍼에 최대 200줄, 줄마다 최대 2048바이트까지 두고, Metadata DB 비밀번호는 `********` 로 가린다(`desktop/src-tauri/src/runtime/supervisor.rs` 의 `SupervisorConfig::desktop`: `output_lines: 200`, `output_line_bytes: 2048`, `status_tail_lines: 40`; 가림 문자열은 `desktop/src-tauri/src/runtime/output.rs` 의 `MASK`). 지금 화면에 나오는 것은 런타임이 실패했을 때 실패 카드의 마지막 40줄뿐이다. Server Mode 에서 로그 창을 어디까지 제공할지는 Phase 7 에서 정한다. | 계획 (화면 Phase 6, Server Mode 범위 Phase 7) |
| OM-2 | **처리 중 요청과 대기열.** 데이터 API 와 관리 API 각각의 처리 중(in-flight) 요청 수. DB 연결 풀(Hikari)에서 연결을 기다리는 스레드 수를 풀마다 보인다: 메타데이터 풀(`queryhub-metadata`, `runtime/app/src/main/resources/application.yml` 의 `pool-name`)과 Phase 1 부터 생기는 업무 DB 풀 각각. Phase 7 의 동시 실행 제한에 걸려 기다리는 요청 수. | 계획 (Phase 7) |
| OM-3 | **스레드.** Tomcat 요청 스레드의 사용 중 수와 최대 수. Hikari 풀마다 사용 중(active), 유휴(idle), 대기(pending), 최대(max). | 계획 (Phase 7) |
| OM-4 | **레이턴시.** API 마다 p50/p95/p99. 집계 단위는 원시 URI 가 아니라 API 정의다. 단일 디스패처가 `/api/v1/**` 의 모든 경로를 처리하므로([ADR-003](ADR/ADR-003-single-dispatcher-route-registry.md)) URI 로는 API 를 구분하지 못하고 태그 수만 늘어난다. 전체 응답 시간과 그중 DB 쿼리 시간을 따로 보인다. | 계획 (Phase 7) |
| OM-5 | **JVM 힙.** 사용량(used), 확보량(committed), 최대(max). | 계획 (Phase 7) |
| OM-6 | **출처와 전달.** 수치는 Spring Boot 가 이미 등록하는 Micrometer 미터에서 가져오고, 필요한 곳에는 QueryHub 타이머를 더한다. 런타임 안에서 읽어 관리 API 엔드포인트 하나가 공통 응답 형식으로 돌려준다. 경로는 Phase 7 에서 정하며 runtime 또는 dashboard 관리 리소스 아래에 둔다. 이 엔드포인트는 관리자 토큰(Phase 1)을 요구한다. actuator 의 `metrics`, `prometheus` 엔드포인트는 열지 않는다. 노출은 지금처럼 `health` 하나로 둔다(`runtime/app/src/main/resources/application.yml` 의 `management.endpoints.web.exposure.include`). 미터 이름과 Tomcat 스레드 지표를 얻는 조건(예: `server.tomcat.mbeanregistry.enabled` 가 필요한지)은 미확인이며 Phase 7 에서 확인한다. | 계획 (Phase 7) |
| OM-7 | **보안.** 지표 이름, 태그, 로그 창에 SQL 원문, 파라미터 값, 비밀 값, API Key 를 넣지 않는다. 태그 값의 종류 수(카디널리티)는 API ID 와 풀 이름처럼 개수가 정해진 것으로 제한한다. 로그 창은 계속 가린 채 보이고, Phase 7 의 마스킹 정책(원문 9절 10항 「요청 및 응답 로그의 민감정보 마스킹」)을 따른다. | 계획 (Phase 6, Phase 7) |

**Phase 배치와 순서.** 화면은 Phase 6 Dashboard 에 넣는다(OM-1..OM-5 를 보여 주는 운영 지표 화면). 지표 수집과 관리 API 엔드포인트는 Phase 7 모니터링에 넣는다(OM-1..OM-7). Phase 6 이 Phase 7 보다 먼저이므로, Phase 7 전에는 데이터가 없는 패널을 「아직 수집하지 않음」으로 보여야 한다. 이 순서는 Phase 6 을 계획할 때 다시 검토한다. 배치는 사용자가 승인한 그대로 둔다. Phase 표는 [ARCHITECTURE.md 의 Phase 계획](ARCHITECTURE.md#phase-계획)에 있다.

### AR-2 Java 17 에서 실행 (승인 2026-11-23)

**요청.** 2026-11-23 에 사용자가 다음과 같이 적었다.

> 「Java OpenJDK 17 환경에서 사용할 수 있어야 해. Metadata DB는 꼭 필요한가요? SQLLite 등의 내부DB나 설정파일 기반으로 동작할 수 있어야 할 것 같아요.」

**승인.** Queen 은 P1-04 커밋, P1-05 Java 17, P1-06 내장 metadata 저장소, 그다음 DB Provider 순서를 제안했다. 사용자는 2026-11-23 에 다음과 같이 답했다(줄바꿈과 글자를 원문 그대로 둔다).

> 「1. 진행
> 2. SQLite 내장
> 3. 권장하는 반식으로 진행
> 4. 병합 및 승인 (키ID 방식은 나중에 도입)」

**항목별 대응.**

| 항목 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| 1. 진행 | P1-05: Spring Boot 4.1 은 그대로 두고 Java 17 로 컴파일·테스트·실행한다. AR-0 D1 의 Java 21 부분을 대체한다. Gradle toolchain 은 정확히 17 이고 로컬에 설치된 JDK 17 만 쓴다(JDK 를 내려받지 않는다). desktop 셸은 Java 17 이상을 받고 16 이하는 `java_too_old` 로 거부한다. CI 는 Java 17 을 준비한다. Java 18 이상의 API 와 언어 기능은 쓰지 않는다 | 구현됨 (P1-05, 6ceef51 (2026-11-23)). 테스트는 Java 17 에서 돌았다. Java 21 이상에서는 이 변경 뒤에 다시 돌리지 않았다. CI 는 2026-11-23 부터 실행되고 Linux·macOS 작업은 통과했다. Windows 는 미검증(PLAT-1, CI-1) | [ADR-025](ADR/ADR-025-java-17-baseline.md) |
| 2. SQLite 내장 | P1-06: Metadata 저장소를 desktop·server 모두 내장 SQLite(`org.xerial:sqlite-jdbc` 3.53.4.0, BOM 관리)로 바꾼다. 데이터 디렉터리 `QUERYHUB_DATA_DIR`(환경변수, 외부 설정 파일 또는 명령행)의 `queryhub.db`. AR-0 D2(Metadata DB 는 MariaDB 하나)를 대체한다. desktop 셸은 `<앱 로컬 데이터 디렉터리>/data` 를 넘기므로 앱이 환경변수 없이 시작한다 | 구현됨 (P1-06, 39c90e1 (2026-11-23)). 로컬은 macOS arm64, CI 는 Linux x86_64 에서 실행했다. 다른 네이티브와 Windows 는 미검증(PLAT-1, CI-1) | [ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) (ADR-009 를 대체) |
| 3. 권장하는 반식으로 진행 | P1-06 을 Queen 이 권한 방식으로 진행한다: MariaDB 를 metadata 저장소 선택지로 남기지 않는다. `QUERYHUB_METADATA_DB_*`, MariaDB 드라이버와 `flyway-mysql`, Testcontainers MariaDB 시험, `deploy/compose.dev.yml` 을 지웠다. 여러 서버가 저장소 하나를 함께 써야 할 때 다시 더한다([BACKLOG.md](BACKLOG.md) P106-1) | 구현됨 (P1-06, 39c90e1 (2026-11-23)) | [ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) |
| 4. 병합 및 승인 (키ID 방식은 나중에 도입) | P1-04 커밋(037385b, 2026-11-23)을 승인했다. 「키ID 방식은 나중에 도입」은 P1-04 리뷰 지적 R7(kid 를 AES 키 자체로 만든 HMAC-SHA256 으로 얻는다)에 대한 답이다: 지금의 kid 유도를 그대로 두고 나중에 다시 본다 | P1-04 구현됨 (037385b). kid 유도 변경은 정하지 않음 | [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md), [BACKLOG.md](BACKLOG.md) P104-R7 |

[편집자 주: 3항의 「반식」은 사용자가 적은 글자 그대로다(「방식」의 오타로 읽는다). 「SQLLite」도 원문 그대로다. 이 주는 인용문의 일부가 아니다.]

**P1-05 커밋 승인.** 사용자는 2026-11-23 에 다음과 같이 답해 P1-05 의 커밋과 병합(6ceef51)을 승인하고 P1-06 을 시작하게 했다(줄바꿈과 글자를 원문 그대로 둔다).

> 「1. 커밋과 병합 승인
> 2. 다음 작업 진행」

### AR-3 P1-07 의 사람 결정 (2026-11-23)

P1-07(업무 DB Provider) 진행 중에 사람이 정한 것이다. 인용 부호 안은 사람이 적은 글자 그대로다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| PostgreSQL 드라이버와 Testcontainers PostgreSQL 모듈 내려받기 승인 | 그 둘(과 pgjdbc 의 전이 의존성 checker-qual)만 받았다 | P1-07 에서 받음 | [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) |
| 「Phase 1 마무리로 미룸」 | CI-2(Gradle 의존성 검증과 체크섬)를 P1-12 로 미룬다 | 구현됨 (P1-12g (e2a4c3f (2026-12-18))): `runtime/gradle/verification-metadata.xml`(sha256, 엄격 모드). 생성 방법은 AR-8 Q4 와 그 다시 물음인 AR-13 Q1, 그리고 Q1 을 대체한 AR-13 Q3(빈 Gradle 홈에서 생성)이다. 공개 체크섬 대조는 하지 않았다(P112G-1) | [BACKLOG.md](BACKLOG.md) CI-2(완료), P112G-1–P112G-6, [ADR-035](ADR/ADR-035-gradle-dependency-verification.md) |
| 「Oracle만, MSSQL은 테스트 생략」 | P1-10 이 Oracle Provider(ojdbc 내려받기는 그때 사람이 다시 답한다), P1-11 이 MSSQL Provider(드라이버만, arm64 이미지가 없어 통합 시험은 생략) | Oracle 은 구현됨 (P1-10 (a2b6c39 (2026-12-07))): 내려받기는 사람이 다시 답했고(AR-6 Q1), 로컬 이미지 `gvenzl/oracle-free:23-slim` 으로 통합 시험을 했다. BACKLOG P107-2 를 닫았다. MSSQL 은 구현됨 (P1-11 (720bb64 (2026-12-08))): 드라이버 `mssql-jdbc` 13.4.0.jre11 의 JAR 과 POM 만 받았고(AR-7 (a)) 통합 시험은 없다. 가짜 TDS 서버의 단위 시험이 PRELOGIN·TLS 시작·LOGIN7 앞까지를 확인한다. BACKLOG P107-3 을 닫았다 | [BACKLOG.md](BACKLOG.md) P107-2, P107-3, [ADR-030](ADR/ADR-030-oracle-provider.md), [ADR-031](ADR/ADR-031-mssql-provider.md) |
| MIT 라이선스 | 저장소 루트의 [LICENSE](../LICENSE) | 구현됨 (319c8ee) | [README.md](../README.md) |
| 「별도 작은 태스크 (권장)」 | Windows CI 의 심볼릭 링크 실패(CI-1)는 P1-07 에서 고치지 않는다. 점검기 규칙(`FORBIDDEN_ENV` 의 `MSYS*`)은 그대로다. P1-07 바로 다음의 작은 태스크가 보호 파일 `scripts/gate/selftest.sh` 의 i6 줄만 고친다: 그 `ln -s` 하나에만 `MSYS=winsymlinks:native`, 그래도 깨진 링크를 만들지 못하면 이유를 적고 i6 SKIP. 보호 파일을 바꾸는 동의는 그 태스크에만 해당한다. run 명령 안에 설정을 넣는 모양(`run: MSYS=… bash …`)은 점검기가 run 명령 안을 보지 않아 통과할 뿐이므로 쓰지 않는다 | 구현됨 (P1-07a, 1bcf01b, 2026-11-24): 그 `ln -s` 에만 설정, 못 만들면 `SKIP (i6)`. Windows CI 실행 45262721122 에서 i6 PASS 를 확인했고, 다음 막힘은 selftest d11 이었다(P1-07b) | [BACKLOG.md](BACKLOG.md) CI-1 |
| 「작은 태스크 P1-07b (권장)」 (2026-11-24) | 실행 45262721122 의 Windows CI 실패(selftest d11)와 Linux CI 에서 한 번 실패한 desktop 감독 시험을 작은 태스크 하나로 고친다. 보호 파일 `scripts/gate/selftest.sh` 는 d11 픽스처만 바꾼다(Git Bash 에서만 도구 옆에 `msys-*.dll`). 보호 파일을 바꾸는 동의는 그 태스크의 d11 픽스처에만 해당한다 | 구현됨 (P1-07b, 019a9b8, 2026-11-24). CI 실행 45291231932 의 Windows 작업에서 selftest 의 d11 이 통과했다(i6 도 통과, 건너뛴 시나리오는 i1·c-i4 둘). 그 작업의 다음 막힘은 `cargo-test-check.sh` 의 `[LIB_WITHOUT_TESTS]` 였다(사람이 「작은 태스크 P1-07c (권장)」을 골랐다, 아래 줄) | [BACKLOG.md](BACKLOG.md) CI-1 |
| 「작은 태스크 P1-07c (권장)」 (2026-11-24) | 실행 45291231932 의 Windows CI 실패(`cargo-test-check.sh --require-lib` 의 `[LIB_WITHOUT_TESTS]`, Windows 의 cargo 가 찍는 `unittests src\lib.rs`)를 작은 태스크 하나로 고친다. 보호 파일 `scripts/gate/cargo-test-check.sh` 는 lib 블록을 알아보는 줄(과 그 옆 주석 한 줄)만, `scripts/gate/selftest.sh` 는 Windows 형식 cargo 시나리오를 더하는 것만 바꾼다. 보호 파일을 바꾸는 동의는 그 태스크의 그 목적에만 해당하고, CI-3(P1-07a 리뷰 R1·R2, P1-07b 리뷰 R1)은 들지 않는다. P1-08a 리뷰의 후속(문서와 Javadoc)도 그 태스크에 넣는다 | 구현됨 (P1-07c, T-20261124-153252-6be6, e842b66 (2026-11-28). 사람이 2026-11-28 「커밋·병합·push (권장)」으로 승인): lib 블록이 `src` 와 `lib.rs` 사이의 `/` 나 `\` 한 글자를 받고 selftest 에 c-w1–c-w4 를 더했다. P1-08a 코드의 실행 45341111870 에서도 Windows 는 같은 자리에서 실패했다. P1-07c 코드(공개 저장소의 04807f1)의 실행 46079919055 에서 세 작업이 모두 성공했다: Windows 의 cargo-test-check 가 `lib=41` 로 OK 였고 `lint.sh` 가 처음 돌아 통과했다. Windows 의 runtime(Gradle) 단계는 CI 에서 돌지 않는다(PLAT-1) | [BACKLOG.md](BACKLOG.md) CI-1, PLAT-1 |
| 릴리스는 Phase 8 로 미룬다 | 버전 번호와 릴리스는 Phase 8 에서 정한다 | 계획 (Phase 8) | [CHANGELOG.md](../CHANGELOG.md) |

### AR-4 P1-08 의 사람 결정 (2026-11-24)

P1-08 Planner 의 질문(T-20261124-054704-a729)에 사람이 답한 것이다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「고른 선택지의 글」은 Queen 이 보인 선택지의 글 그대로다. P1-08 은 P1-08a(P1-07 리뷰 후속, 5bd3315)와 P1-08b(연결 저장)로 나눴다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 「계획안 + TLS 약화 시 재입력 (권장)」 | 새 비밀번호 없이 비밀번호에 묶인 필드를 고칠 때의 정책. 고른 선택지의 글: 종류·호스트·포트·사용자가 바뀌거나 TLS 모드가 약해지면(예: verify-full → disable) 비밀번호를 다시 받습니다. DB 이름만 바꾸거나 TLS를 강하게 바꾸면 자동으로 다시 암호화합니다. TLS를 끄면 네트워크 중간자가 서버인 척 평문 비밀번호를 요청할 수 있어서 계획안에 이 한 가지를 더했습니다. 「약함」의 순서는 Queen 의 제안을 P1-08b 계획에서 확인했다: PostgreSQL `sslmode` disable < allow < prefer < require < verify-ca < verify-full, MariaDB `sslMode` disable < trust < verify-ca < verify-full. 옵션을 지우면 드라이버 기본값(pgjdbc prefer, Connector/J disable)으로 옮긴 것이다 | 구현됨 (P1-08b, T-20261128-080107-692d, 1b04434 (2026-12-06)): `PasswordRebindPolicy` 와 Provider 의 `tlsModeOrder()`. 단위 시험과 MariaDB·PostgreSQL 통합 시험(같은 세기의 다시 암호화, 약한 TLS 의 `PASSWORD_REQUIRED`)이 확인한다 | [ADR-028](ADR/ADR-028-connection-storage.md) 결정 4, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「TLS 모드의 순서」 |
| Q2 「나중에 (권장)」 | 키 교체 도구(P104-4). P1-08b 는 다른 kid 의 행을 보고만 한다(행 하나마다 오류, 기동 때 개수). 이전 키 입력과 일괄 재암호화는 Phase 1 을 닫기 전의 나중 태스크(P1-12 또는 작은 P1-08c)에서 한다 | 보고만 구현됨 (P1-08b, 1b04434 (2026-12-06)): 행을 열 때 `PASSWORD_KEY_UNKNOWN`, 기동 때 키 보고 한 줄. server 의 이전 키 입력과 기동 때의 일괄 재암호화는 구현됨 (P1-08c (e8d358a (2026-12-13)), AR-8 Q5, AR-12 K1·K4). desktop 은 P104-5 | [ADR-028](ADR/ADR-028-connection-storage.md) 결정 9, [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md) 결정 8, [BACKLOG.md](BACKLOG.md) P104-4(완료), [DEPLOYMENT.md](DEPLOYMENT.md) 「키 교체」 |

### AR-5 P1-09 의 사람 결정 (2026-12-06)

P1-09 Planner 의 질문(T-20261206-190802-7617)에 사람이 답한 것이다. Queen 이 물었고 다섯 가지 모두 권장 선택지다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「고른 선택지의 글」은 Queen 이 보인 선택지의 글 그대로다. 결정의 이유와 구현은 [ADR-029](ADR/ADR-029-connection-admin-api.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 「Tauri 출처에만 쓰기 허용 (권장)」 | 관리 API CORS 의 쓰기 메서드(질문 CORS for write methods). 고른 선택지의 글: desktop 프로파일에서 Tauri 출처 두 개에만 GET·POST·PUT·DELETE와 Authorization·Content-Type 헤더를 허용합니다. 쓰기에도 관리자 토큰이 필요하고, 다른 출처는 막히며, 토큰 없는 요청은 401입니다. server 프로파일은 지금처럼 CORS가 없습니다. | 구현됨 (P1-09, caf7a72 (2026-12-07)): `AdminCorsConfiguration` 의 `ALLOWED_METHODS`·`ALLOWED_HEADERS` 두 상수. `AdminCorsTest`, `AdminCorsConfigurationTest` 가 확인한다 | [ADR-015](ADR/ADR-015-desktop-fixed-port-and-cors.md), [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 9, [API_SPECIFICATION.md](API_SPECIFICATION.md) 「CORS」 |
| Q2 「지금 본문 유지, '정함'으로 기록 (권장)」 | 거부된 CORS 요청의 본문(질문 rejected-CORS body). 고른 선택지의 글: Spring의 403 'Invalid CORS request'를 그대로 두고 시험으로 고정합니다. 브라우저는 CORS로 거부된 응답 본문을 화면 코드에 보여 주지 않고, 요청 ID 헤더는 이미 붙습니다. 보안 체인 코드를 바꾸지 않습니다. | 구현됨 (P1-09, caf7a72 (2026-12-07)): 보안 체인 코드는 그대로이고 `AdminCorsTest.rejectedCorsRequestsKeepSpringsInvalidCorsRequestBody` 가 본문과 `X-Request-Id` 를 고정한다 | [ADR-015](ADR/ADR-015-desktop-fixed-port-and-cors.md), [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 9, [SECURITY.md](SECURITY.md) 「알려진 빈 곳」 |
| Q3 「받지 않음 (권장)」 | 원시 JDBC URL(질문 raw JDBC URL, P107-1). 고른 선택지의 글: Phase 1에서는 받지 않습니다. jdbcUrl이 든 요청은 400입니다. 드라이버 옵션이 더 필요하면 옵션을 하나씩 허용 목록에 더하고 보안 분류를 합니다. | 구현됨 (P1-09, caf7a72 (2026-12-07)): `jdbcUrl` 은 알 수 없는 속성이라 400 `INVALID_REQUEST` 다. BACKLOG P107-1 을 닫았다 | [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 8, [BACKLOG.md](BACKLOG.md) P107-1, P108-4 |
| Q4 「검증 없는 TLS에서만 평문 차단 (권장)」 | Provider 의 인증 제한(질문 authentication restriction, P108-5, P108A-R3). 고른 선택지의 글: 서버를 검증하지 않는 모드(verify-ca 미만)에서만 평문 계열(PG password, MariaDB clear_password·PAM dialog)을 막고, GSS/Kerberos는 늘 막습니다. verify-ca/verify-full에서는 평문·PAM 인증이 계속 됩니다. scram-sha-256, md5, mysql_native_password 같은 일반 방식은 영향이 없습니다. | 구현됨 (P1-09, caf7a72 (2026-12-07)): 고정 속성 pgjdbc `requireAuth`, Connector/J `restrictedAuth`(값은 TLS 모드마다). 검증하지 않는 모드에서 MariaDB 는 평문 계열과 함께 `caching_sha2_password` 도 막는다(Connector/J 3.5.11 은 trust 에서 이 플러그인의 전체 인증에 평문 비밀번호를 보낸다, 리뷰 RA1 로 cycle 2 에서 고침). 두 Provider 의 단위 시험과 가짜 PostgreSQL·MariaDB 서버 시험이 확인한다. 실제 TLS 서버로는 시험하지 않았다(P107-6). 거부는 연결 시험의 `UNREACHABLE` 로 보인다(P109-2) | [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 10, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「인증 방식의 제한」, [SECURITY.md](SECURITY.md), [BACKLOG.md](BACKLOG.md) P108-5, P108A-R3 |
| Q5 「계속 받지 않음 (권장)」 | MariaDB 의 `allow`(질문 MariaDB allow, P108A-R5). 고른 선택지의 글: 지금처럼 받지 않고 까닭을 문서에 적습니다. 기회적 TLS는 중간자를 막지 못하고, 암호화만 원하면 trust, 보호가 필요하면 verify-ca/verify-full을 쓰면 됩니다. PostgreSQL의 allow·prefer는 드라이버 기본값과 맞추기 위해 둡니다. | 구현됨 (P1-09, caf7a72 (2026-12-07), 코드 변경 없음): MariaDB 의 TLS 모드는 disable, trust, verify-ca, verify-full 그대로다. 까닭을 문서에 적었다 | [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 11, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「옵션 값」, [BACKLOG.md](BACKLOG.md) P108A-R5 |

### AR-6 P1-10 의 사람 결정 (2026-12-07)

P1-10 Planner 의 질문(T-20261207-090631-62a8)에 사람이 답한 것이다. Queen 이 물었고 네 가지 모두 권장 선택지다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「고른 선택지의 글」은 Queen 이 보인 선택지의 글 그대로다. 결정의 이유와 구현은 [ADR-030](ADR/ADR-030-oracle-provider.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 「ojdbc17 + Testcontainers 모듈 (권장)」 | 의존성 내려받기(질문 dependency download). 고른 선택지의 글: 두 개를 받습니다. MariaDB·PostgreSQL과 같은 방식으로 통합 시험을 만들 수 있고, 받은 파일의 크기·SHA-256·라이선스를 문서에 남깁니다. 질문이 든 아티팩트(기록 그대로): The question named the artifacts: com.oracle.database.jdbc:ojdbc17:23.26.3.0.0 (Spring Boot BOM 버전, 약 7MB 추정, Oracle Free Use Terms) and org.testcontainers:testcontainers-oracle-free:2.0.5 (약 15-20KB, MIT); the Oracle image gvenzl/oracle-free:23-slim is already local and is not pulled; CI runners pull it themselves (약 715MB). Approval covers exactly these two artifacts (and their POM dependencies only if they are already in the local cache or are part of these artifacts; anything else must be reported to the Queen first). | 받음 (P1-10 (a2b6c39 (2026-12-07))): Gradle 캐시에 새로 생긴 파일은 두 JAR 와 두 POM 뿐이다. `ojdbc17-23.26.3.0.0.jar` 7,781,120 바이트, `testcontainers-oracle-free-2.0.5.jar` 8,177 바이트. 이미지는 받지 않았다 | [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「드라이버」, [ADR-030](ADR/ADR-030-oracle-provider.md) |
| Q2 「disable < verify-ca < verify-full (권장)」 | Oracle 의 TLS(질문 Oracle TLS). 고른 선택지의 글: 기본값 disable(일반 TCP; 서버가 요구하면 Oracle 자체 암호화는 됨, 단 서버 인증 없음). verify-ca는 TCPS + 인증서 체인 확인, verify-full은 거기에 호스트 확인까지. 자체 서명 인증서는 JDK 신뢰 저장소에 넣어야 합니다(다른 DB와 같음). | 구현됨 (P1-10 (a2b6c39 (2026-12-07))): Provider 가 해석하는 옵션 `sslMode`(드라이버에 넘기지 않는다), verify 모드는 `tcps://` URL 과 `oracle.net.ssl_server_dn_match`. 실제 TCPS 서버로는 시험하지 않았다(BACKLOG P110-3) | [ADR-030](ADR/ADR-030-oracle-provider.md) 결정 2, 3, [API_SPECIFICATION.md](API_SPECIFICATION.md) |
| Q3 「P1-12의 조회에서 트랜잭션으로 (권장)」 | Oracle 의 읽기 전용(질문 Oracle read-only). 고른 선택지의 글: P1-10에서는 드라이버 동작을 확인·기록하고, SET TRANSACTION READ ONLY가 INSERT를 거부하는 것을 통합 시험으로 증명합니다. 실제 조회를 만드는 P1-12에서 모든 Oracle 조회를 이 트랜잭션 안에서 돌립니다(19c 이상에서 동작). 읽기 전용 계정 사용 권장은 유지. | P1-10 부분 구현됨 (P1-10 (a2b6c39 (2026-12-07))): 풀의 readOnly 는 INSERT 를 막지 않고, autoCommit 을 끈 `SET TRANSACTION READ ONLY` 는 INSERT 를 ORA-01456 으로 거부하며, autoCommit 이 켜져 있으면 받아들인다(통합 시험). 적용은 구현됨 (P1-12b (48fd558 (2026-12-09))): 조회 경로가 모든 Oracle 조회를 autoCommit 을 끈 `SET TRANSACTION READ ONLY` 안에서 돌리고 끝에 늘 rollback 한다. 단일 INSERT·UPDATE·DELETE·MERGE 는 72000/1456 으로 거부된다(통합 시험, BACKLOG P110-1 완료). DDL 은 암묵 커밋으로 실행되고(P112B-1), PL/SQL 블록 안의 COMMIT 뒤의 DML 도 커밋된다(`NOT_A_QUERY`, 연결은 내보낸다, P112B-10) | [ADR-030](ADR/ADR-030-oracle-provider.md) 결정 6, [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 2, [BACKLOG.md](BACKLOG.md) P110-1, P112B-1, P112B-10 |
| Q4 「따옴표 없는 식별자만 허용 (권장)」 | Oracle 의 사용자 이름(질문 Oracle username). 고른 선택지의 글: 영문자로 시작하고 영문·숫자·_$#만(C## 공통 사용자 포함). 'sys as sysdba', 프록시, 띄어쓰기, 큰따옴표 이름은 400으로 거부. 큰따옴표 대소문자 이름은 BACKLOG로. | 구현됨 (P1-10 (a2b6c39 (2026-12-07))): `OracleJdbcProvider.checkFields` 와 `InvalidConnectionSettingsException.providerRule(UNQUOTED_IDENTIFIER_USERNAME)`, 큰따옴표 대소문자 이름은 BACKLOG P110-4 | [ADR-030](ADR/ADR-030-oracle-provider.md) 결정 5, [BACKLOG.md](BACKLOG.md) P110-4 |

### AR-7 P1-11 의 사람 결정 (2026-12-07, 2026-12-08)

P1-11 Planner 의 질문(T-20261207-212402-bede)과 개발 run A 의 조사 뒤 다시 물은 질문에 사람이 답한 것이다. Queen 이 물었다. (a)–(e) 는 권장 선택지이고, Q-A1·Q-A2 는 run A 가 고정 속성 `authentication=SqlPassword` 의 영향을 찾은 뒤(2026-12-08) 물은 것이다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「뜻」은 Queen 의 기록 그대로다. 결정의 이유와 구현은 [ADR-031](ADR/ADR-031-mssql-provider.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| (a) 「JAR+POM 두 개만 (권장)」 | 내려받을 파일. `com.microsoft.sqlserver:mssql-jdbc:13.4.0.jre11` 의 JAR 과 POM 만 Maven Central 에서 Gradle 로 받는다. 다른 파일(부모 POM, .module, 다른 의존성)을 요구하면 멈추고 다시 묻는다 | 받음 (P1-11 (720bb64 (2026-12-08))): Gradle 캐시에 새로 생긴 파일은 그 둘뿐이다. `mssql-jdbc-13.4.0.jre11.jar` 1,547,706 바이트, `mssql-jdbc-13.4.0.jre11.pom` 25,921 바이트, MIT. 다른 파일은 요청되지 않았다 | [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「드라이버」, [ADR-031](ADR/ADR-031-mssql-provider.md) |
| (b) 「기본 verify-full (권장)」 | TLS sslMode. 순서 disable < trust < verify-full < strict, 기본(옵션 없음) verify-full = 드라이버 기본값 | 구현됨 (P1-11 (720bb64 (2026-12-08))): Provider 가 해석하는 옵션 `sslMode`(`TLS_MODE_ORDER`)를 `encrypt`·`trustServerCertificate` 로 바꾼다. disable 이 고르는 길(암호화 요구, 확인하는 신뢰 관리자)은 Q-A1 때문에 verify-full 과 같다(가짜 TDS 서버 시험. 인증서 거부 자체는 관찰하지 않았다). 선언한 순서와 실제 보호의 차이는 BACKLOG P111-1. **순서는 AR-8 Q3 이 바꿨다:** P1-12a (c1d7884 (2026-12-08))부터 trust < disable < verify-full < strict(기본 verify-full 그대로)이고 새 비밀번호 없는 disable → trust 는 비밀번호를 다시 받는다. 저장된 연결은 그대로다(옮기기 없음) | [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 2, 4, [API_SPECIFICATION.md](API_SPECIFICATION.md) |
| (c) 「DOMAIN\user만 거부 (권장)」 | 사용자 이름. 공통 규칙 + 역슬래시가 든 이름만 400(field username). user@domain 허용 | 구현됨 (P1-11 (720bb64 (2026-12-08))): `SqlServerJdbcProvider.checkFields` 와 `InvalidConnectionSettingsException.providerRule(NO_WINDOWS_DOMAIN_USERNAME)`. 관리 API 의 POST·PUT 시험이 400 과 값이 응답에 없는 것을 확인한다 | [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 5 |
| (d)+(e) 「둘 다 적용 (권장)」 | P1-10a 리뷰 R2·R3. 이미지 받기는 CI=true 와 GITHUB_ACTIONS=true 가 둘 다일 때만; MariaDB·PostgreSQL 통합 시험에도 같은 정책 | 구현됨 (P1-11 (720bb64 (2026-12-08))): `ImagePolicies.pullOnlyOnCi()` 와 세 컨테이너 시험. `ImagePoliciesTest` 19 건. 로컬 이미지 ID 는 실행 앞뒤로 같았다 | [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「시험한 이미지와 메모리」, [TEST_PLAN.md](TEST_PLAN.md) 「CI」, [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 10 |
| Q-A1 「SqlPassword 유지」 (2026-12-08) | 인증 속성. `authentication=SqlPassword` 를 그대로 고정한다. 그래서 `disable` 도 드라이버가 암호화를 요구한다: TLS 를 지원하지 않는 서버(NOT_SUP)에는 LOGIN7 전에 연결을 포기하고, TLS 가 없는 서버에는 연결할 수 없다. 문서에 disable 의 실제 뜻을 적는다 | 구현됨 (P1-11 (720bb64 (2026-12-08))): 고정 속성. `SqlServerWireTest` 가 disable 의 PRELOGIN(암호화 요구), ON·REQ 서버의 TLS 시작, NOT_SUP·OFF 서버의 LOGIN7 전 포기를 관찰로 고정한다 | [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 3, 4, [SECURITY.md](SECURITY.md) 「SQL Server 연결」 |
| Q-A2 「드라이버 기본값(검증)」 (2026-12-08) | disable 의 인증서 검증. `disable` 은 `trustServerCertificate=false`(드라이버 기본값) — 계획 표와 같다 | 구현됨 (P1-11 (720bb64 (2026-12-08))): disable 은 verify-full 과 같은 확인하는 신뢰 관리자를 고른다(드라이버 로그로 관찰). 실제 인증서 거부는 보지 않았다(P111-5) | [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 2 |

- 질문 선택지의 글로 사람에게 알린 결과(Q-A1·Q-A2): 실제 보호 수준은 trust(검증 안 함)가 disable(암호화 요구 + 검증)보다 약할 수 있는데 선언한 순서는 (b) 그대로이므로, 저장된 연결을 disable → trust 로 바꾸면 실제로는 약화인데도 비밀번호 재입력을 요구하지 않는다. 남은 위험으로 적는다(BACKLOG P111-1). 순서를 바꾸는 것은 사람의 결정이다. → 사람이 AR-8 Q3(2026-12-08)으로 순서를 바꿨다.
- 묻지 않은 것: (f) SQL Server 읽기 전용 조회 방식. P1-11 은 드라이버 사실만 기록하고(BACKLOG P111-2), 방식은 P1-12 에서 사람에게 묻는다. → AR-8 Q2(늘 롤백하는 트랜잭션, 2026-12-08).
- 기존 결정: 「Oracle만, MSSQL은 테스트 생략」(2026-11-23, AR-3) — 통합 시험 없음.

### AR-8 P1-12 의 사람 결정 (2026-12-08)

P1-12(Phase 1 마무리) Planner 의 질문(T-20261208-162612-c633)에 사람이 답한 것이다. Queen 이 두 번에 나눠 물었고(2026-12-08) 여덟 가지 모두 권장 선택지다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「보인 질문」은 사람이 본 질문 글의 요약(Queen 의 기록)이다. P1-12 는 한 태스크로는 커서 하위 태스크 P1-12a → P1-12b → P1-12c → P1-12e → P1-08c → P1-12g → P1-12h 로 나눴다(Planner 제안, Q8 이 확인. Q1 이 내부 전용이라 P1-12d 는 없다). 이 절은 첫 하위 태스크 P1-12a 가 적었다. 결정의 이유와 구현은 [ADR-027](ADR/ADR-027-database-provider.md) 결정 5·9 와 [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 2 에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q7 「30초·상한 300초 (권장)」 | 업무 조회의 제한 시간(BACKLOG P107-5). 보인 질문: 조회는 Statement.setQueryTimeout 으로 끊고 기본 30초, 상한 300초. 풀 연결의 드라이버 읽기 제한은 상한에 30초를 더한 330초(응답 없는 서버를 위한 마지막 경계). | 일부 구현됨 (P1-12a (c1d7884 (2026-12-08))): 값은 `QueryTimeouts`(기본 30 초, 상한 300 초, 풀 읽기 제한 330 = 300 + 30 초). 풀 연결은 연결 시험과 같은 고정 속성(읽기 제한 = connectTimeout)으로 로그인하고, `Driver.connect` 바로 뒤에 `setNetworkTimeout(실행기, 330000)` 을 받는다(방식은 아래 Queen 의 고침). 조회의 `setQueryTimeout` 은 구현됨 (P1-12b (48fd558 (2026-12-09))): `ReadOnlyQuery` 가 기본 30 초, 1–300 초(밖은 거부, 초 단위 올림)를 검사하고 `JdbcQueryExecutor` 가 `setQueryTimeout` 과 행 사이의 전체 기한으로 끊는다(실제 서버: MariaDB 70100/1969, PostgreSQL 57014, Oracle 72000/1013. Oracle `DBMS_SESSION.SLEEP` 은 끊기지 않았다, P112B-2). `QueryTimeouts` 는 `ReadOnlyQuery` 의 값을 읽는다 | [ADR-027](ADR/ADR-027-database-provider.md) 결정 5, [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 5, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「풀 연결의 읽기 제한」, [BACKLOG.md](BACKLOG.md) P107-5 |
| Q3 「trust < disable로 변경 (권장)」 | SQL Server 의 TLS 순서(BACKLOG P111-1). 보인 질문: SQL Server TLS 순서를 trust < disable < verify-full < strict 로 바꾼다. 목록 한 줄과 시험 행만 바뀌고 disable → trust 는 비밀번호를 다시 받는다. 저장된 연결은 그대로. P1-11 결정 (b)의 순서를 바꾸는 것. | 구현됨 (P1-12a (c1d7884 (2026-12-08))): `SqlServerJdbcProvider.TLS_MODE_ORDER`(기본 verify-full 그대로). `PasswordRebindPolicyTest`(disable → trust `PASSWORD_REQUIRED`, trust → disable 다시 암호화), `ConnectionCatalogConfigurationTest`·`SqlServerJdbcProviderTest`(순서), `ConnectionAdminApiTest`(새 비밀번호 없는 PUT 의 disable → trust 는 400 `PASSWORD_REQUIRED` 이고 행이 그대로, trust → disable 은 200). 저장된 연결은 옮기지 않았다 | [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 2, [API_SPECIFICATION.md](API_SPECIFICATION.md), [SECURITY.md](SECURITY.md) 「SQL Server 연결」, AR-7 (b) |
| Q2 「늘 롤백하는 트랜잭션 (권장)」 | SQL Server 의 쓰기 거부(BACKLOG P111-2). 보인 질문: SQL Server 의 쓰기 거부: 모든 조회를 autoCommit 끔으로 돌리고 끝에 항상 rollback(Oracle 과 같은 틀). 쓰기 권한 경고와 읽기 전용 계정 권장도 함께. 트랜잭션 밖 부수 효과(xp_cmdshell, 연결된 서버, IDENTITY 증가)는 되돌리지 못한다. 실제 서버가 없어 호출 순서 단위 시험으로만 확인한다. | 구현됨 (P1-12c (78eb16b (2026-12-11))): `ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION`(autoCommit 끔, 처음과 끝의 rollback, `SET TRANSACTION READ ONLY` 없음, commit 없음), `SqlServerJdbcProvider` 의 `AFTER_ROWS` 와 `SET NOCOUNT OFF`(AR-10 C2), HY008 → TIMEOUT, 형식 표, `QUERYABLE_TYPES` 에 SQL Server. 호출 순서 단위 시험과 javap 만이고 실제 서버로 미검증이다. 남는 위험 P112C-1–P112C-5. 쓰기 권한 경고와 읽기 전용 계정 권장은 Q6 | [BACKLOG.md](BACKLOG.md) P111-2(완료), P112C-1–P112C-5, [ADR-031](ADR/ADR-031-mssql-provider.md) 결정 6, [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 8, 11 |
| Q1 「내부 전용 (권장)」 | Phase 1 의 조회 경로. 보인 질문: Phase 1 의 읽기 전용 조회 경로는 런타임 안의 포트와 어댑터만 만들고 실제 컨테이너 통합 시험으로 증명한다. HTTP 는 Phase 2 의 SQL 저장소·시험 실행과 함께. | 구현됨 (P1-12b (48fd558 (2026-12-09))): MariaDB·PostgreSQL·Oracle 의 내부 조회 경로(`RunReadOnlyQueryUseCase`, `QueryExecutor`·`RowConsumer`, `JdbcQueryExecutor`), 형식 변환, 조회 제한 시간, maxRows, fetchSize, 조회마다의 `SET TRANSACTION READ ONLY`(Oracle 은 AR-6 Q3)와 컨테이너 통합 시험. 조회의 HTTP API 는 Phase 1 에 없다. SQL Server 는 P1-12b 에서 거부했고 P1-12c (78eb16b (2026-12-11))부터 조회한다(Q2). 이 태스크의 사람의 결정은 아래 AR-9 | [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」, [ADR-032](ADR/ADR-032-read-only-query-path.md) |
| Q4 「넣음, 오프라인 생성 (권장)」 | Gradle 의존성 검증(BACKLOG CI-2). 보인 질문: 이 머신의 Gradle 캐시만 써서 --offline 으로 verification-metadata.xml(sha256)을 만든다. 빠진 파일로 실패하면 멈추고 다시 묻는다. 공개 체크섬 대조는 나중에. 이후 의존성 추가 때마다 메타데이터도 고친다. | 구현됨 (P1-12g (e2a4c3f (2026-12-18))), 생성 방법은 바뀌었다: 오프라인 생성은 캐시에 원래 메타데이터 파일(플러그인 마커 POM, POM, `.module`)이 없어 실패했고, 멈춤 규칙대로 Queen 이 다시 물었다. 사람의 답 AR-13 Q1 「빠진 메타데이터만 받기 (권장)」에 따라 이 머신의 캐시로 만든 파일(run A)은 테스터 1회차에서 빈 캐시가 읽는 메타데이터가 빠졌음이 드러나, AR-13 Q3 「빈 홈에서 다시 생성 (권장)」(2026-12-18)에 따라 빈 Gradle 홈에서 `--offline` 없이 다시 만들었다(받은 것은 파일 587 개, 약 124 MB, Maven Central 과 Gradle Plugin Portal 에서만). sha256 만이고, 공개 체크섬 대조는 하지 않았다(P112G-1). 의존성을 바꿀 때마다 문서의 명령으로 다시 만든다([TEST_PLAN.md](TEST_PLAN.md) 「Gradle 의존성 검증」, P112G-4) | [BACKLOG.md](BACKLOG.md) CI-2(완료), P112G-1–P112G-6, [ADR-020](ADR/ADR-020-ci-runs-gate-scripts.md), [ADR-035](ADR/ADR-035-gradle-dependency-verification.md), AR-13 |
| Q5 「별도 태스크 P1-08c (권장)」 | 마스터 키 교체(BACKLOG P104-4, P108-7). 보인 질문: 마스터 키 교체(이전 키 입력, 일괄 재암호화)는 Phase 1 안의 별도 태스크 P1-08c. 기동 때 자동인지 관리 명령인지는 그 계획에서 다시 묻는다. | 구현됨 (P1-08c (e8d358a (2026-12-13))): server 의 복호화 전용 이전 키 `QUERYHUB_MASTER_KEY_PREVIOUS`·`_FILE`, 이전 키가 있는 기동에서 포트를 열기 전의 자동 재암호화(아래 AR-12 K1 「기동 때 자동 (권장)」, 관리 명령 없음), 기동을 막지 않는 결과(K4 「기동은 막지 않음 (권장)」), `SecretCipher.keyId`(P108-7). desktop 의 교체는 P104-5 | [BACKLOG.md](BACKLOG.md) P104-4·P108-7(완료), P108C-1, P108C-2, AR-4 Q2, AR-12, [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md) 결정 8 |
| Q6 「경고만 (권장)」 | 쓰기 권한 경고(BACKLOG P107-4). 보인 질문: 연결 시험 응답에 경고 항목을 더하고 시험을 실패시키지 않는다. DB 마다 가능한 범위에서 권한을 조회한다. 응답 형식이 바뀌고, SQL Server 쪽은 실제 서버가 없어 검증하지 못한다. | 구현됨 (P1-12c (78eb16b (2026-12-11))): 연결 시험이 Provider 의 고정 쿼리로 쓰기 가능한 권한을 센다(기준은 AR-10 C1). 응답 `data.warnings`(`WRITE_PRIVILEGE`, `PRIVILEGE_CHECK_FAILED`, 코드와 고정 메시지), 시험은 성공 그대로. MariaDB·PostgreSQL·Oracle 은 통합 시험(쓰기 가능한 계정은 경고, SELECT 만 있는 계정은 경고 없음), SQL Server 는 미검증. 리뷰 1회차 뒤 서버 프로그램·서버 파일의 권한도 센다(AR-10 의 Queen 의 정함). 보지 못하는 권한 P112C-6–P112C-10, 조회 경로의 COPY·INTO OUTFILE 은 P112C-11, P112C-12 | [BACKLOG.md](BACKLOG.md) P107-4(완료), P112C-6–P112C-10, P112C-11, P112C-12, [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md), [API_SPECIFICATION.md](API_SPECIFICATION.md) |
| Q8 「권장안대로 (권장)」 | 남은 항목의 목표와 분할. 보인 질문: P108-1 은 「받아들임」으로 기록(데이터 디렉터리를 쓸 수 있는 사람은 신뢰 경계 안). P108-8 (6), P109-2, P110-5 는 Phase 6 연결 화면으로. P0B-R3 는 그 값을 처음 쓰는 기능과 함께. P0B-H1·R14·R15·P103-1 은 Phase 1 의 P1-12e 에 남김. 분할 순서 P1-12a → b → c → e → P1-08c → g → h 를 그대로 진행. | 기록됨 (P1-12a (c1d7884 (2026-12-08))): BACKLOG 의 목표를 그대로 바꿨고, P108-1 은 완료 표에 「받아들임」으로 옮겼다(코드 변경 없음). P108-8 은 (6) 만 Phase 6 으로 옮겼고 (1)–(5) 는 P1-12 에 남겼다. P1-12h (c1fc824 (2026-12-19))가 사람의 결정 AR-14 Q1 「받아들이고 기록 (권장)」(2026-12-18)에 따라 (1)–(5) 를 완료 표에 「받아들임」으로 옮겼다(코드 변경 없음). 분할은 P1-12h 로 끝난다(2026-12-13 에 P1-12e 와 P1-08c 사이에 P1-12f 가 들어갔다). P0B-H1·R14·R15·P103-1 은 P1-12e (4904c35 (2026-12-11))가 구현했다(아래 AR-11) | [BACKLOG.md](BACKLOG.md) P108-1, P108-8, P109-2, P110-5, P0B-R3, P0B-H1, P0B-R14, P0B-R15, P103-1, [SECURITY.md](SECURITY.md) 「알려진 빈 곳」, [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」 |

- Queen 의 방식 고침 (Q7, 2026-12-08, 개발 중): 개발 run B 가 330 초의 읽기 제한을 풀 연결의 연결 **속성**에 넣으면 로그인까지 묶는 것을 관찰했다. 응답 없는 서버에서 Oracle 풀의 로그인(ojdbc17 의 `NSProtocolNIO.negotiateConnection` 이 `oracle.jdbc.ReadTimeout` 으로 읽는다)이 Hikari 의 연결 추가 스레드와 그 소켓을 closeAll 뒤에도 붙잡았고, pgjdbc 는 로그인 스레드가 socketTimeout 에 묶인 소켓 읽기에 남았다. 이것은 「접속·로그인 제한은 connectTimeout 기준」이라는 요구와 어긋난다. Queen 은 결정이 아니라 방식을 바꿨다: 풀 연결은 연결 시험의 속성으로 로그인하고 로그인 바로 뒤에 `setNetworkTimeout(330 초)` 를 받는다. 사람의 결정 Q7 의 값(기본 30 초, 상한 300 초, 풀 연결의 읽기 제한 330 초)은 그대로다.
- 질문의 요약과 답은 팩토리 보고서 `runtime/reports/T-20261208-162612-c633/p1-12-decisions.md`(저장소 밖)에 있다.

### AR-9 P1-12b 의 사람 결정 (2026-12-09)

P1-12b(내부 읽기 전용 조회 경로) Planner 의 질문(T-20261209-051001-b4c8), 개발 run B 의 관찰 뒤 다시 물은 질문(B4), 리뷰 1회차 뒤의 질문(B5), 개발 2회차 run 1 의 관찰 뒤의 질문(B6)에 사람이 답한 것이다. Queen 이 AskUserQuestion 으로 물었고 여섯 가지 모두 권장 선택지다. AR-8 의 Q1–Q8 과 겹치지 않게 B1–B6 으로 부른다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「보인 질문」은 사람이 본 질문 글의 요약(Queen 의 기록)이다. 결정의 이유와 구현은 [ADR-032](ADR/ADR-032-read-only-query-path.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| B1 「자리표시, LOB은 읽음 (권장)」 | 바꾸지 않는 열 형식과 LOB. 보인 질문: 바꾸지 않는 형식(Oracle BFILE·XMLTYPE·VECTOR, PostgreSQL 배열·기하, MariaDB GEOMETRY 등)의 열이 있어도 조회는 돌고, 그 열은 「지원 안 함」으로 표시하며 값을 읽지 않는다(드라이버 객체가 새지 않는다). 그 열에서는 NULL 과 값을 구별하지 못한다. CLOB·BLOB 은 칸 한도까지 읽는다. 고르지 않은 것: 조회 전체 실패, LOB 도 자리 표시, 모르는 형식은 getString | 구현됨 (P1-12b (48fd558 (2026-12-09))): `JdbcValueReader`, `ValueKind.UNSUPPORTED`, `QueryValue.Unsupported`. 세 DB 의 관찰 표 | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 4, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「조회 경로와 형식 변환」, [BACKLOG.md](BACKLOG.md) P112A-7 |
| B2 「1천/10만 행, 넘으면 잘림 (권장)」 | 한도. 보인 질문: 행은 기본 1,000, 최대 100,000. 더 많으면 앞의 N 행과 「잘림」(오류가 아니다). fetchSize 기본 500(1–5,000). 칸마다 1,048,576 자 / 1 MiB 까지, 더 긴 값은 자르고 「잘림」. 고르지 않은 것: 같은 수의 오류(ROW_LIMIT_EXCEEDED, VALUE_TOO_LARGE), 더 큰 한도(10,000 / 1,000,000 행, 16 MiB) | 구현됨 (P1-12b (48fd558 (2026-12-09))): `ReadOnlyQuery` 의 검사, `setMaxRows(maxRows + 1)`, `QueryResultSummary.truncated`, `QueryValue.Text`·`Binary` 의 잘림 | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 5, [SECURITY.md](SECURITY.md) 명세 9절 13 |
| B3 「조회당 INFO 한 줄 (권장)」 | 로그 수준(BACKLOG P112A-3). 보인 질문: 실패한 조회마다 INFO 한 줄(DB 종류, 실패 분류, SQLState, 벤더 코드, 걸린 시간. SQL 과 값은 없다). Statement·ResultSet 의 호출마다의 줄은 DEBUG 로 내리고 연결과 풀의 실패는 WARN 그대로. 고르지 않은 것: 모두 WARN 유지, TIMEOUT 과 CONNECTION_FAILED 만 WARN | 구현됨 (P1-12b (48fd558 (2026-12-09))): `JdbcQueryExecutor` 의 INFO 줄, `DriverConnectDataSource.PER_CALL_DEBUG_OWNERS` | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 7, [ADR-027](ADR/ADR-027-database-provider.md) 결정 9, [BACKLOG.md](BACKLOG.md) P112A-3 |
| B4 「둘 다 적용 (권장)」 (개발 중, run B 뒤) | MariaDB 의 세션 전환. run B 가 MariaDB 12.3 에서 조회 경로의 `SET SESSION TRANSACTION READ WRITE` 가 NOT_A_QUERY 전에 실행되어 풀 연결에 남고 다음 조회 경로의 CREATE TABLE 이 커밋되는 것을 관찰했다. 보인 질문: (1) MariaDB 는 조회마다 처음에 `SET SESSION TRANSACTION READ ONLY` 를 다시 보낸다(조회마다 왕복 하나). (2) 모든 DB 에서 조회가 아닌 문장(NOT_A_QUERY)을 실행한 연결은 풀로 돌려주지 않고 내보내 세션 설정이 다음 조회로 넘어가지 않게 한다. 고친 뒤의 거부를 통합 시험으로 증명한다. 고르지 않은 것: (1) 만, (2) 만(결과 집합을 돌려주며 세션을 바꾸는 저장 프로시저를 놓친다), 남는 위험으로만 기록 | 구현됨 (P1-12b (48fd558 (2026-12-09))): `JdbcProviderSpi.sessionResetStatements()`(MariaDB 만), `HikariConnectionPools.lease` 와 `Lease.evict()`. 그 뒤 MariaDB 의 CREATE TABLE 은 25006/1792 로 거부되고, 세 DB 모두 다음 조회가 새 물리 연결이다 | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 3, [BACKLOG.md](BACKLOG.md) P112B-4, P112B-5 |
| B5 「사후 감지+기록 (권장)」 (리뷰 1회차 뒤, 2026-12-09) | 한 호출의 여러 문장과 호출 안의 COMMIT. 두 리뷰어가 모두 승인했지만(보안 PASS) 드라이버 바이트코드와 코드를 읽어(시험 전) 한 조회 경로 호출이 여러 문장을 실을 수 있음을 찾았다: pgjdbc 42.7.14 는 여러 문장의 PreparedStatement 를 나누므로 `SELECT 1; COMMIT; BEGIN READ WRITE; INSERT …; COMMIT` 이 성공으로 보이며 쓰기를 커밋하고, `SELECT 1; COMMIT; SET ROLE …` 은 세션 변경을 풀 연결에 남긴다(리뷰어 A, A-R1). Oracle 의 PL/SQL 블록 `BEGIN COMMIT; DELETE …; COMMIT; END;` 는 읽기 전용 트랜잭션을 끝낸 뒤 DML 을 커밋한다(리뷰어 B, B-R1. 연결은 NOT_A_QUERY 로 이미 내보낸다). 보인 질문: 실행 뒤 한 호출이 둘 이상의 결과(여러 문장)를 냈으면 rollback, 연결 내보내기, 조회 실패로 해서 성공으로 보이지 않고 세션 변경이 넘어가지 않게 한다. 이미 커밋된 쓰기는 되돌릴 수 없으므로 남는 위험으로 정직하게 적고 통합 시험으로 고정한다. 실행 전의 차단은 계획대로 Phase 2 의 SQL 검사기에 남긴다. 고르지 않은 것: 실행 전의 간단한 차단도 더하기(따옴표·주석 밖의 ';', Oracle 의 BEGIN/DECLARE, CALL), 문서와 고정 시험만 | 구현됨 (P1-12b (48fd558 (2026-12-09)), 개발 2회차): `QueryFailureKind.MULTIPLE_STATEMENTS`(고정 메시지), `JdbcProviderSpi.moreResultsCheck()`(MariaDB `AFTER_ROWS`, 나머지 `BEFORE_ROWS`, Queen 의 정함), MariaDB 의 고정 속성 `allowMultiQueries=false`. 이 결정의 목표(세션 변경이 남지 않는다)는 3회차부터 Queen 의 정함 C2-R1 이 모든 DB 에서 구현한다: 성공한 조회만 연결을 풀에 돌려주고 실패는 모두 rollback 다음 내보내기다. 관찰: PostgreSQL 은 `MULTIPLE_STATEMENTS`·내보냄·행은 커밋됨, Oracle 은 `NOT_A_QUERY`·내보냄·커밋됨, MariaDB 의 여러 문장은 드라이버가 42000/1064 로 거부 | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 9, [BACKLOG.md](BACKLOG.md) P112B-10, P112B-11, P112B-14, P112B-15, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「조회 경로와 형식 변환」 |
| B6 「남은 위험으로 기록 (권장)」 (개발 2회차 run 1 뒤, 2026-12-09) | MariaDB 의 겹친 SET STATEMENT DDL. 2회차 run 1 이 mariadb:12.3 에서 리뷰어 A 의 A-R2 를 확인했다: 조회 경로의 `SET STATEMENT transaction_read_only=0 FOR CREATE TABLE qh_ddl_probe (id INT)` 는 NOT_A_QUERY 이고 표가 생긴다(DDL 의 암묵 커밋). INSERT 꼴은 실행되지만 실행 틀의 마지막 rollback 이 행을 지운다. 보인 질문: 고정한 동작을 남는 위험으로 정직하게 적고 Oracle 의 DDL 암묵 커밋과 같은 묶음에 둔다. CREATE 권한이 필요하고, 방어는 읽기 전용 계정 권장과 Phase 2 의 SQL 검사기(단일 SELECT 만)이며, Phase 1 의 경로는 내부 전용이다. 고르지 않은 것: MariaDB 에서 SET 으로 시작하는 문장을 실행 전에 거부, 모든 DB 에서 SELECT/WITH 로 시작하지 않는 것을 거부 | 기록됨 (P1-12b (48fd558 (2026-12-09))): 코드 변경 없음. 통합 시험 `aNestedSetStatementForCreateTableHasThePinnedOutcome` 이 고정한다 | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 10, [BACKLOG.md](BACKLOG.md) P112B-12 |

- 다시 묻지 않은 것(기록된 결정이 정한다): P1-12b 에서는 SQL Server 의 조회를 복호화 전에 거부한다(AR-8 Q2 와 분할 Q8. P1-12c (78eb16b (2026-12-11))에서 구현해 거부가 없어졌다, AR-10). MariaDB 와 PostgreSQL 도 조회마다 늘 rollback 으로 끝나는 `SET TRANSACTION READ ONLY` 트랜잭션에서 돈다([ADR-004](ADR/ADR-004-select-only-defense.md) 결정 2).
- 같은 때의 Queen 결정(설계 방향이 아니다): Oracle 의 `BEGIN DBMS_SESSION.SLEEP(5); END;` 가 이 머신에서 제한 시간으로 끊기지 않아 제한 시간 시험은 CPU 를 쓰는 SELECT 로 하고 잠은 따로 고정한다(BACKLOG P112B-2). 조회 유스케이스 빈은 `ConnectionCatalogConfiguration` 에 둔다(카탈로그가 Metadata 저장소와 함께만 있다).
- B6 과 같은 때의 Queen 결정(B5 를 ADR-005 안에서 구현하는 방법, 설계 방향이 아니다): (1) MariaDB 의 스트리밍. Connector/J 3.5.11 은 `getMoreResults(KEEP_CURRENT_RESULT)` 에 `Result.fetchRemaining()` 으로 답해 첫 결과 전체(최대 maxRows + 1 행)를 첫 행 전에 버퍼에 올려 ADR-005 의 스트리밍을 깬다. MariaDB 는 한 호출에 여러 문장을 실을 수 없으므로(드라이버가 거부, allowMultiQueries 꺼짐에서 42000/1064 관찰) MariaDB 는 Provider 훅으로 행 뒤에(CLOSE_CURRENT_RESULT) 여러 결과를 확인하고, Provider 가 `allowMultiQueries=false` 를 명시적으로 고정한다. 남는 MariaDB 의 여러 결과는 결과 집합을 돌려주는 CALL 뿐이고, 그 행 뒤에 MULTIPLE_STATEMENTS 로 실패하고 내보낸다(BACKLOG P112B-14). PostgreSQL 과 Oracle 은 행 전에 확인한다. (2) PostgreSQL 의 실패한 꼬리. pgjdbc 는 나눈 문장을 차례로 모두 실행하므로 마지막 문장이 실패하는 여러 문장의 호출(예: `SELECT 1; COMMIT; SET search_path …; COMMIT; SELECT 1/0`)은 커밋된 세션 변경 뒤에 execute() 에서 던진다. B5 의 목표(세션 변경이 넘어가지 않는다)를 지키려고 Provider 훅으로 PostgreSQL 은 execute() 자체가 던진 모든 실패 뒤에 연결을 내보낸다. 통합 시험으로 확인했다(P112B-15). 이 (2) 는 3회차에 아래 C2-R1 규칙으로 바뀌었다(훅은 지웠다).
- 리뷰 2회차 뒤의 바로잡음과 Queen 결정(2026-12-09, 설계 방향이 아니다. 사람의 결정은 B5 이고 아래는 그 구현이다):
  - 바로잡음(B2-R1): Queen 의 기록은 실패한 꼬리의 예를 `SELECT 1; COMMIT; SET search_path …; SELECT 1/0` 으로 적었지만, 2회차 run 1b 의 날것 대조에서 이 꼴은 실패한 문장이 암묵 트랜잭션을 버려 SET 도 되돌려졌다. 세션 변경이 남는 것은 `SELECT 1; COMMIT; SET search_path …; COMMIT; SELECT 1/0` 이다. 결정 자체는 그대로다.
  - Queen 의 정함 C2-R1(B5 가 밝힌 목표 「…세션 변경이 남는 일을 막습니다」의 구현): Oracle 의 PL/SQL 블록(`EXECUTE IMMEDIATE 'ALTER SESSION …'` 다음 RAISE)과 MariaDB 의 CALL(세션 변수를 바꾼 뒤 SIGNAL)도 실패 뒤 풀로 돌아간 연결에 세션 변경을 남긴다. 3회차부터 모든 DB 에서 성공한 조회만 연결을 풀에 돌려주고, 빌린 연결에서 실행 틀이 시작된 뒤의 실패는 모두 rollback 다음 내보내기다(내보낼 수 없을 때만 닫는다). PostgreSQL 만의 훅을 대신한다. 값: 실패한 조회마다(모든 DB) 새 물리 연결. 빌리기 실패는 아무것도 내보내지 않는다([ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 3, BACKLOG P112B-15).
  - Queen 의 정함 C2-R3: `ensureOpen` 뒤 다시 읽은 행의 버전이 다르면 옛 버전의 풀을 닫고(`closeIfVersion`) 다시 읽은 행으로 한 번 다시 열며, 버전이 또 바뀌면 STORE_BUSY(다시 해 볼 수 있다)로 거부한다. Provider 틀과 풀의 설정이 같은 버전이 된다([ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 1, BACKLOG P112B-16).
  - Queen 의 정함(3회차 run 1 의 발견): Connector/J 3.5.11 은 아는 분류 밖의 사용자 SQLState(예: `SIGNAL SQLSTATE '45000'`)를 `SQLTransientConnectionException` 으로 만들어 조회 경로가 `QUERY_FAILED` 대신 `CONNECTION_FAILED` 45000/1644 를 알린다. P1-12b 전부터 있었고 연결 시험의 분류와 같으며 닫힌 쪽으로 실패한다(연결은 내보낸다). P1-12b 에서는 고치지 않고 BACKLOG P112B-17 로 기록한다(목표: 사용자 SQL 의 오류를 보일 때, Phase 2).
- 리뷰 1회차의 B-R2(지운·끈 연결의 풀이 비밀번호 사본을 쥔 채 남는다)는 Queen 이 고치라고 되돌린 것이고 사람의 결정이 아니다: 카탈로그의 다시 읽기와 `ConnectionPools.closeIfVersion`([ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 1, BACKLOG P112B-16). 리뷰 2회차 C2-R2 의 시험(관리자의 지우기·끄기가 `ensureOpen` 앞에 오는 경우)도 Queen 이 되돌린 것이다.
- 질문의 요약과 답은 팩토리 보고서 `runtime/reports/T-20261209-051001-b4c8/p1-12b-decisions.md`(저장소 밖)에 있다.

### AR-10 P1-12c 의 사람 결정 (2026-12-09)

P1-12c(SQL Server 의 늘 롤백하는 조회와 쓰기 권한 경고) Planner 의 질문(T-20261209-130945-1253)에 사람이 답한 것이다. Queen 이 AskUserQuestion 으로 물었고 두 가지 모두 권장 선택지다. AR-8 의 Q1–Q8 과 겹치지 않게 C1–C2 로 부른다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「보인 질문」은 사람이 본 질문 글의 요약(Queen 의 기록)이다. 구현은 AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」과 Q6 「경고만 (권장)」을 따른다. 결정의 이유와 구현은 [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 8, 11 과 [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| C1 「데이터·스키마 변경 (권장)」 | 쓰기 권한 경고의 기준. 보인 질문: 계정이 아무 표에 INSERT·UPDATE·DELETE 를 가지거나, 표를 가지거나, CREATE·ALTER·DROP 류의 권한이나 관리 역할이 있으면 경고한다. EXECUTE 와 임시 표의 권한은 세지 않는다. CREATE 가 필요한 남는 위험(Oracle 의 DDL, MariaDB 의 SET STATEMENT)과 맞는다. 만들기만 하는 계정도 경고를 받는다. 고르지 않은 것: DML 만, EXECUTE 를 포함한 SELECT 밖의 모든 권한 | 구현됨 (P1-12c (78eb16b (2026-12-11))): 네 Provider 의 `writePrivilegeQuery()`. MariaDB·PostgreSQL·Oracle 은 통합 시험, SQL Server 는 미검증. 리뷰 1회차 뒤 Queen 이 범위를 읽어 서버 프로그램·서버 파일의 권한도 센다(아래, 사람의 결정이 아니다) | [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md) 결정 2, 4, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「연결 시험의 쓰기 권한 경고」, [BACKLOG.md](BACKLOG.md) P107-4, P112C-6–P112C-10, P112C-11, P112C-12 |
| C2 「기록 + NOCOUNT 되돌리기 (권장)」 | SQL Server 의 한 호출의 여러 문장. 보인 질문: T-SQL 의 한 호출은 구분자 없이 여러 문장을 실을 수 있고 SET NOCOUNT ON 이 뒤의 문장을 여러 결과 확인에서 숨기므로, 호출 안의 COMMIT·SET IMPLICIT_TRANSACTIONS OFF 뒤의 쓰기가 커밋된 채 조회가 성공으로 보일 수 있다는 것을 남는 위험으로 기록한다. SQL Server 의 틀은 조회마다 처음에 `SET NOCOUNT OFF` 를 다시 보낸다(MariaDB 의 B4 와 같은 꼴, 조회마다 왕복 하나). 같은 호출 안의 NOCOUNT 는 남는 위험이다. 고르지 않은 것: 기록만, SQL Server 연결을 조회마다 내보내기도 더하기, 여러 문장의 글을 실행 전에 거부하기 | 구현됨 (P1-12c (78eb16b (2026-12-11))): `SqlServerJdbcProvider.sessionResetStatements()` = `[SET NOCOUNT OFF]`. 남는 위험 P112C-1, P112C-2(미검증) | [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 11, [BACKLOG.md](BACKLOG.md) P112C-1, P112C-2 |

- Planner 가 제안하고 Queen 이 받아들인 것(설계 방향이 아니다): 경고는 한 표지가 아니라 코드의 목록과 고정 메시지다. SQL Server 의 json·vector 열은 자리 표시다. `ReadOnlyMode.NOT_AVAILABLE` 은 남긴다. 경고는 새 ADR-033 이다.
- 개발 중의 Queen 의 정함(2026-12-09, Q6 「경고만 (권장)」 의 「시험은 성공을 실패로 바꾸지 않는다」와 C1 안): (1) Provider 의 쿼리가 음수를 돌려주면 「알 수 없음」이고 `PRIVILEGE_CHECK_FAILED` 다(Provider 가 계정의 모든 권한을 볼 수 없다. MariaDB 의 역할로만 받은 권한). (2) 확인 전 성공의 대체는 바깥 기한에 더해 확인 중의 `Error` 와 부르는 스레드의 인터럽트도 덮는다: SUCCESS + `PRIVILEGE_CHECK_FAILED`. (3) 대체의 걸린 시간은 전체 시간이다. (4) 도메인의 경고는 엄격하다: null 목록·null 원소·중복이 없고, 실패 결과에는 경고가 없다.
- 관찰한 제외(개발 run B, 실제 컨테이너): MariaDB 는 GRANTEE 로 거른다(전역 SELECT 가 있는 계정은 모든 계정의 행을 본다). PostgreSQL 은 pg_catalog 를 뺀다(`pg_settings` 에 UPDATE 가 PUBLIC 으로 있다). Oracle 은 PUBLIC 의 객체 권한을 세지 않는다(Oracle 이 관리하는 97 개).
- 같은 태스크의 Queen 후속(설계 방향이 아니다): P1-12b 리뷰 3회차의 low·info C3A-R1(실패 길의 rollback 이 `Error` 를 던지거나 소비자가 검사 예외를 몰래 던져도 rollback 다음 내보내기), C3A-R2(`closePoolAt` 의 중립 WARN 글: id, 버전, 예외 클래스만), C3A-R3(BACKLOG P112B-16 에 기록, 리스의 버전 묶기는 하지 않음), C3B-R1·C3B-R2(문서). 개발 run B2 는 풀 시험의 기록 목록을 스냅숏으로 읽게 고쳤다(가끔 난 `ConcurrentModificationException`, 단언은 그대로).
- 리뷰 1회차 뒤 Queen 의 정함 — C1 의 범위(2026-12-09, 사람의 결정이 아니라 Queen 의 읽기다. 사람이 고른 것은 C1 「데이터·스키마 변경 (권장)」 그대로다): 리뷰어 A 가 서버 프로그램을 돌리거나 서버 파일을 쓸 수 있는 계정이 경고를 받지 않는 것을 찾았다(A-R1, medium). PostgreSQL 의 `COPY … TO PROGRAM`·`COPY … TO '<file>'` 과 MariaDB 의 `SELECT … INTO OUTFILE` 은 읽기 전용 트랜잭션이 거부하지 않는다. Queen 은 C1 을 「계정이 사실상 읽기 전용이 아니면 경고한다」로 읽어 이 권한들도 C1 에 든다고 정했다: 데이터·스키마 변경보다 강하고 기본으로 주어지지 않으므로, 사람이 「SELECT 밖의 모든 권한」을 고르지 않은 까닭인 소음을 더하지 않는다. 세는 것: PostgreSQL 의 `pg_execute_server_program`·`pg_write_server_files` 구성원(`pg_has_role … 'MEMBER'`. USAGE 는 INHERIT FALSE 구성원의 `SET ROLE` 을 놓친다), MariaDB 의 `FILE`. 세지 않는 것: `pg_read_server_files`(읽기만), EXECUTE(그대로). 조회 경로 자체의 남는 위험은 BACKLOG P112C-11, P112C-12 이다([ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md) 결정 2).
- 리뷰 이력: 1회차에서 두 리뷰어가 모두 APPROVE(보안 PASS, 아키텍처 PASS, critical·high 없음)했지만 medium 하나(A-R1, 위)를 냈고, Queen 은 경고의 목적에 닿는 빈틈이라 한 번 개발로 되돌렸다. 같은 회차에 low 를 함께 고쳤다: A-R2(Oracle 의 켜지지 않은 역할의 시스템 권한, `role_sys_privs`), B-R1(MariaDB 의 받았지만 켜지지 않은 역할, `APPLICABLE_ROLES` 로 -1), A-R3·B-R2(수를 원시 `getObject` 가 아니라 `getBigDecimal` 로 읽기, SECURITY 의 P112A-7 이 그대로 맞다), A-R4(실패 길의 `evict()`·`close()` 의 `Error` 가 먼저 난 실패를 가리지 않는다). B-R3(info, AC4 의 글자 그대로의 grep)은 고칠 것이 없다.
- 질문의 요약과 답은 팩토리 보고서 `runtime/reports/T-20261209-130945-1253/p1-12c-decisions.md`(저장소 밖)에 있다. 리뷰 1회차의 지적과 Queen 의 결정은 같은 곳의 `review-combined.json` 과 `failure-1.md` 에 있다.

### AR-11 P1-12e 의 사람 결정 (2026-12-11)

P1-12e(설정 경화) Planner 의 질문(T-20261211-171232-8d06)에 사람이 답한 것이다. Queen 이 AskUserQuestion 으로 물었고 네 가지 모두 권장 선택지다. AR-8 의 Q1–Q8 과 겹치지 않게 E1–E4 로 부른다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「보인 질문」은 사람이 본 질문 글의 요약(Queen 의 기록)이다. 네 항목은 AR-8 Q8 「권장안대로 (권장)」이 P1-12e 에 남긴 것이다. 결정의 이유와 구현은 [ADR-034](ADR/ADR-034-startup-configuration-guard.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| E1 「운영 설정에서 오면 거부 (권장)」 | `spring.autoconfigure.exclude`(BACKLOG P0B-R14). 보인 질문: 운영자가 정할 수 있는 출처(명령행, -D, 환경변수, SPRING_APPLICATION_JSON, 설정 파일)에서 비어 있지 않은 값이 오면 어느 자동 구성을 말하든 기동을 거부한다. 코드만 만들 수 있는 출처(기본 속성, 테스트 속성)는 받는다. 기존 테스트 도우미는 그대로 동작한다. 고르지 않은 것: QueryHub 의 두 자동 구성을 테스트까지 어디서든 거부(약 20 개 시험이 실제 저장소를 써야 한다), QueryHub 의 두 자동 구성만 운영 출처에서 거부(Boot 의 Flyway 를 빼면 여전히 마이그레이션을 조용히 건너뛴다) | 구현됨 (P1-12e (4904c35 (2026-12-11))): `spring.factories` 에 등록한 EnvironmentPostProcessor `StartupConfigurationGuard` 의 `AutoConfigurationExcludeRule`. 받는 소스는 `defaultProperties` 와 「Inlined Test Properties」. 실행 JAR 의 거부를 통합 시험이 확인한다 | [ADR-034](ADR/ADR-034-startup-configuration-guard.md) 결정 1–3, [BACKLOG.md](BACKLOG.md) P0B-R14(완료) |
| E2 「출처와 상관없이 기동 거부 (권장)」 | 무시되는 접속 설정(BACKLOG P0B-R15). 보인 질문: spring.datasource.url/username/password 나 spring.flyway.url/user/password 가 어느 출처에든 있으면 기동을 거부한다. 메시지는 설정과 출처를 말하고 값은 말하지 않는다. 고르지 않은 것: 계속 무시하고 설정마다 경고 한 줄, 명령행과 -D 만 거부하고 환경변수와 파일은 경고 | 구현됨 (P1-12e (4904c35 (2026-12-11))): `IgnoredConnectionKeyRule`. 2회차부터 `server.servlet.context-parameters` 로 넘긴 같은 키도 거부하고 풀을 쓰기 전의 다시 보기(`MetadataPoolCheck`)가 두 번째 방어선, Flyway 고정(ADR-012)과 검사한 접속 정보는 세 번째 방어선 | [ADR-034](ADR/ADR-034-startup-configuration-guard.md) 결정 4, [ADR-012](ADR/ADR-012-flyway-connection-pin.md), [BACKLOG.md](BACKLOG.md) P0B-R15(완료) |
| E3 「허용 목록 (권장)」 | `spring.datasource.hikari.*`(BACKLOG P0B-H1). 보인 질문: 풀 조정 키(이름, 크기, 제한 시간, 누수 감지)와 기존의 data-source-properties 규칙만 받는다. 다른 키는 이름으로 거부하고, sqlite-jdbc 3.53.4.0 에서 효과가 없는 catalog·schema(javap)도 거부한다. 앞으로의 키는 저절로 거부된다. 고르지 않은 것: 위험한 키의 거부 목록, 검사 없이 catalog·schema 를 효과 없음으로 문서에만 | 구현됨 (P1-12e (4904c35 (2026-12-11))): `HikariPoolKeyRule`(값 하나의 키 열 개와 `data-source-properties`). 밑줄로 대시를 쓴 환경변수와 셀 수 없는 소스는 아래 Queen 의 정함. 2회차부터 `server.servlet.context-parameters` 로 넘긴 키도 거부하고 풀을 쓰기 전에 다시 본다(리뷰 1회차 A-R1, 아래) | [ADR-034](ADR/ADR-034-startup-configuration-guard.md) 결정 5, 11, 12, [BACKLOG.md](BACKLOG.md) P0B-H1(완료), P112E-2 |
| E4 「데스크톱만 (권장)」 | 바인딩 가드(BACKLOG P103-1). 보인 질문: desktop 프로파일은 루프백이 아닌 server.address 를 거부한다. 받는 것: 127.0.0.0/8, ::1, 루프백으로 풀리는 localhost. 설정이 없으면 거부한다. server 프로파일은 설계대로 모든 인터페이스에 바인딩하고 데이터 API 의 키가 들어올 때(Phase 4) 다시 본다. 고르지 않은 것: server 프로파일도 모든 인터페이스 주소를 거부, server 프로파일은 경고 한 줄 | 구현됨 (P1-12e (4904c35 (2026-12-11))): `DesktopBindAddressRule`(첫 번째 방어선)과 `TomcatBindAddressGuard`(커넥터, 두 번째 방어선). server 프로파일은 그대로 | [ADR-034](ADR/ADR-034-startup-configuration-guard.md) 결정 7–9, [BACKLOG.md](BACKLOG.md) P103-1(완료), P112E-3, P112E-4 |

- Planner 가 제안하고 Queen 이 받아들인 것(설계 방향이 아니다): 등록 방법(spring.factories 의 EnvironmentPostProcessor, ConfigData 뒤의 순서), 코드만 만들 수 있는 소스의 규칙, 바인딩 주소의 이중 방어선, 값 없는 메시지, 새 ADR-034. 범위 밖으로 둔 `spring.datasource.type`·`jndi-name`·`driver-class-name` 과 다른 풀 접두사는 BACKLOG P112E-1 이다.
- 개발 중 Queen 의 정함(2026-12-11, E3·E4 안): (1) 대시 자리에 밑줄을 쓴 Hikari 환경변수(`SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE`)는 어느 키인지 가를 수 없어 거부한다(E3 의 실패 닫힘 쪽, 메시지가 대시를 뺀 이름을 안내한다). (2) 셀 수 없는 속성 소스는 알려진 Hikari 키 30 개만 찾는다(한계, P112E-2). (3) 요구사항 AC8 의 실행 JAR 경로는 Planner 의 확인하지 않은 가정이었다: Spring Boot 4.1.2 의 bootJar 는 `spring.factories` 를 JAR 맨 위의 `META-INF/` 에 둔다. Queen 은 AC8 을 뜻대로 읽었다. (4) desktop 과 server 를 함께 켜면 이긴 값이 server 파일의 0.0.0.0 일 때 이 검사가 전보다 이른 단계에서 거부한다(잘못된 조합은 어느 쪽이든 기동하지 않는다). (5) 커넥터 검사는 Boot 의 떼어 둔 커넥터를 리플렉션으로 읽는다(알려진 결합, P112E-3). (6) 바인딩 주소의 메시지만 값을 말한다(비밀이 아니다).
- 리뷰 1회차 뒤 Queen 의 정함(2026-12-11, E3 안, 설계 방향의 사람의 결정이 아니다): 리뷰어 A 가 `server.servlet.context-parameters.<Hikari 키>` 로 넘긴 키가 검사를 지나 풀에 닿는 것을 실행 JAR 로 재현했다(A-R1, medium, REQUEST_CHANGES). E3 의 「어느 소스에서든 거부」를 어긴 것이라 개발로 되돌렸다. (7) 소스마다의 그 매개변수 키에 세 규칙을 적용하고 다른 `spring.*` 매개변수는 거부하지 않는다. (8) 풀을 쓰기 전에 `MetadataPoolCheck` 가 R15·H1 을 지금의 환경에 다시 적용한다. (9) 검사의 위협 모델은 잘못된 설정이고 악의적인 운영자가 아니다. `spring.main.sources`·`spring.main.allow-bean-definition-overriding` 은 거부하지 않고 BACKLOG P112E-5 에 둔다(E1 은 `spring.autoconfigure.exclude` 만 다룬다). ADR-034 결정 11–14.
- P1-12e 코드의 CI 실행 48787264910(2026-12-11)에서 Windows 작업이 selftest d11 에서 실패한 뒤의 사람의 결정(2026-12-11) 「작은 태스크 P1-12e1 (권장)」: 작은 태스크 P1-12e1 이 보호 파일 `scripts/gate/selftest.sh` 의 d11 픽스처(`NO_SHA_BIN` 준비, MSYS 분기, `docs_without_sha`, 진단 함수 `d11_diag`, 그리고 그 주석, 많아야 d11 의 `expect_run` 줄. 진단 함수를 넣는 것은 리뷰 1회차 뒤 Queen 의 정함)만 고치고, P1-12e 의 커밋 표시와 그 CI 실행을 문서에 적는다. 보호 파일을 바꾸는 동의는 그 태스크의 d11 픽스처에만 해당한다. 상태: 구현됨 (P1-12e1 (7ba3e45 (2026-12-12))). 그 코드의 CI 실행 48815485289 의 Windows 에서 d11 은 함수 심으로 통과했다(selftest 는 PASS 뒤 exit 1, 원인은 추론, 아래 P1-12e2 의 결정, [BACKLOG.md](BACKLOG.md) CI-1, [CHANGELOG.md](../CHANGELOG.md) P1-12e1). 이것은 위 E1–E4 의 질문(P1-12e Planner) 밖의 나중 결정이다(CI 실행 48787264910 뒤). 그 기록은 팩토리 보고서 `runtime/reports/T-20261211-221806-938a/`(저장소 밖)와 CHANGELOG 의 P1-12e1 항목에 있다.
- P1-12e1 코드의 CI 실행 48815485289(2026-12-11)에서 Windows 의 d11 은 함수 심으로 통과했지만 selftest 가 PASS 뒤 exit 1 로 끝난 뒤의 사람의 결정(2026-12-12) 「P1-12e2: 진단 빼기 (권장)」: 작은 태스크 P1-12e2 가 보호 파일 `scripts/gate/selftest.sh` 에서 d11 의 진단(진단 함수 `d11_diag`, 그 호출, 그 주석)만 빼고 같은 블록의 d11 주석을 고치며, P1-12e1 의 커밋 표시와 그 CI 실행을 문서에 적는다. 보호 파일을 바꾸는 동의는 그 태스크의 d11 진단에만 해당한다. 상태: 구현됨 (P1-12e2 (86d33d4 (2026-12-12))). 그 코드의 CI 실행 48908786281 의 Windows 에서도 selftest 는 PASS 뒤 exit 1 로 끝났다(진단은 원인에서 빠진다. 원인은 추론, 아래 P1-12e3 의 결정, [BACKLOG.md](BACKLOG.md) CI-1, [CHANGELOG.md](../CHANGELOG.md) P1-12e2). 그 기록은 팩토리 보고서 `runtime/reports/T-20261212-063136-a7a1/`(저장소 밖)와 CHANGELOG 의 P1-12e2 항목에 있다.
- P1-12e2 코드의 CI 실행 48908786281(2026-12-12)에서 Windows 의 selftest 가 d11 진단 없이도 PASS 뒤 exit 1 로 끝난 뒤의 사람의 결정(2026-12-12) 「P1-12e3: 정리 단계 보강 (권장)」: 작은 태스크 P1-12e3 이 보호 파일 `scripts/gate/selftest.sh` 의 EXIT trap 줄(과 그 바로 위의 주석)만 고쳐 chmod 를 돕는 단계로 두고(실패하면 그 오류와 경고 한 줄을 남기고 정리를 계속한다) `rm -rf` 의 실패는 그대로 selftest 의 실패로 두며, P1-12e2 의 커밋 표시와 그 CI 실행을 문서에 적는다. 보호 파일을 바꾸는 동의는 그 태스크의 EXIT trap 줄과 그 바로 위의 주석에만 해당한다. 상태: 구현됨 (P1-12e3 (0210516 (2026-12-12))). 그 코드의 CI 실행 48926434405(2026-12-12)는 Windows 까지 세 작업이 모두 성공했다(chmod 는 실패하고 `rm -rf` 는 성공했다. 실패하는 픽스처는 미검증, [BACKLOG.md](BACKLOG.md) CI-1, [CHANGELOG.md](../CHANGELOG.md) P1-12e3). 그 기록은 팩토리 보고서 `runtime/reports/T-20261212-101444-2ecc/`(저장소 밖)와 CHANGELOG 의 P1-12e3 항목에 있다.
- P1-08c(T-20261212-171619-e389)의 질문에 대한 사람의 결정 K2(2026-12-13) 「주석만 고치도록 동의 (권장)」: P1-08c 가 보호 파일 `scripts/gate/selftest.sh` 에서 EXIT trap 위의 주석(실행마다의 사실을 빼고 까닭만)과 d11 블록의 주석(실행 48908786281 이 반박한 P1-12e2 의 추론을 뺀다)만 고친다. 코드 줄은 바꾸지 않고 selftest 의 출력은 그대로다(283 시나리오). 동의는 이 태스크의 그 주석 줄에만 해당하고 CI-3 의 (1)–(4) 는 그대로다(그 네 가지는 P2-02 가 사람의 동의 B-3 으로 고쳤다, 아래 AR-15). 상태: 구현됨 (P1-08c (e8d358a (2026-12-13)), 출력은 10144eb 와 바이트까지 같다, [BACKLOG.md](BACKLOG.md) CI-3).
- 질문의 요약과 답은 팩토리 보고서 `runtime/reports/T-20261211-171232-8d06/p1-12e-decisions.md`(저장소 밖)에 있다. 리뷰 1회차의 지적과 Queen 의 정함은 같은 곳의 `review-combined.json` 과 `failure-1.md` 에 있다.

### AR-12 P1-08c 의 사람 결정 (2026-12-13)

P1-08c(마스터 키 교체) Planner 의 질문(T-20261212-171619-e389)에 사람이 답한 것이다. Planner 가 네 가지를 물었고(NEEDS_CLARIFICATION) Queen 이 AskUserQuestion 으로 물었다(2026-12-13). K1, K2, K4 는 권장 선택지이고 K3 는 권장안이 아니었다. 앞 태스크의 결정 이름과 겹치지 않게 K1–K4 로 부른다. 인용 부호 안은 사람이 고른 글자 그대로이고, 「보인 질문」은 사람이 본 질문 글의 요약(Queen 의 기록)이다. K1 은 AR-8 Q5 가 「그 계획에서 다시 묻는다」고 남긴 질문이다. 결정의 이유와 구현은 [ADR-023](ADR/ADR-023-master-key-delivery.md) 결정 2, [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md) 결정 8, [ADR-028](ADR/ADR-028-connection-storage.md) 결정 9 에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| K1 「기동 때 자동 (권장)」 | 재암호화를 언제 하는가(AR-8 Q5, BACKLOG P104-4). 보인 질문: QUERYHUB_MASTER_KEY_PREVIOUS(또는 _FILE)가 있으면 기동 때 포트를 열기 전에 자동으로 다시 암호화한다. 수 줄이 결과를 보인다. 절차는 새 키와 이전 키를 두고 재시작, 로그 확인, 이전 키를 지우고 재시작이다. 새 API 면은 없다. 이전 키를 둔 기동마다 저장소에 쓸 수 있으므로 먼저 백업한다. 고르지 않은 것: 관리 API 명령 `POST /admin/api/v1/connections/password-reencryption`, 둘 다 | 구현됨 (P1-08c (e8d358a (2026-12-13))): `StoredPasswordKeyReport`(`@Lazy(false)` SmartInitializingSingleton 하나)가 `MasterKeyRing.hasPreviousKey()` 일 때 포트를 열기 전에 `ConnectionCatalog.reencryptStoredPasswords()` 를 부르고 그다음 키 보고를 한다. 행마다 `row_version` 과 저장 값을 확인하는 UPDATE 하나(버전 + 1, `updated_at` 그대로). 수와 두 kid 만의 줄 하나. 관리 엔드포인트는 없다(`StoredPasswordReencryptionStartupTest` 가 요청 매핑 목록으로 확인). 실행 JAR 시험 `MasterKeyRotationIntegrationTest` | [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md) 결정 8, [ADR-028](ADR/ADR-028-connection-storage.md) 결정 9, [DEPLOYMENT.md](DEPLOYMENT.md) 「키 교체」, [BACKLOG.md](BACKLOG.md) P104-4(완료), P108C-1 |
| K2 「주석만 고치도록 동의 (권장)」 | 보호 파일 `scripts/gate/selftest.sh` 의 낡은 주석(selftest EXIT trap 연쇄의 후속 CH-3·CH-4). 보인 질문: 이 태스크에서만의 동의다. trap 블록(selftest.sh:28-32)과 d11 블록(:571-575)의 주석 줄만 고친다. 코드 줄은 바꾸지 않고 selftest 의 출력은 그대로다(283 시나리오). 고르지 않은 것: 동의하지 않음(BACKLOG CI-3 에만 기록), CI-3 의 (1)–(4) 도 고치는 넓은 동의 | 구현됨 (P1-08c (e8d358a (2026-12-13))): 두 주석 블록만 바뀌었고 코드 줄의 변경은 0 이다. 출력은 인자 없이와 `--no-skip` 모두 10144eb 와 바이트까지 같다(위 AR-11 의 K2 항목) | [BACKLOG.md](BACKLOG.md) CI-3, AR-11 |
| K3 「서버 LAN 주소로 열기」 | 원격 Docker 데몬의 통합 시험. 보인 질문: DB 컨테이너의 포트를 서버의 LAN 주소(`<서버 LAN 주소>:18xxx`)에 열고 시험이 그리로 접속한다. 가장 간단한 선택지다. 시험이 도는 동안 버리는 비밀번호의 시험 DB 가 LAN 전체에서 닿으므로 앞의 보안 기준(127.0.0.1 에만, P1-07 AC19, BACKLOG P0B-R6)이 바뀐다. 권장안이 아니었다. 고르지 않은 것: 127.0.0.1 을 지키는 SSH 터널(권장), 컨테이너 클래스는 CI 에서만. 질문에 적은 그 공용 서버의 주소와 운영 사정은 이 공개 저장소에 옮기지 않는다 | 구현됨 (P1-12f (10144eb (2026-12-13))): Queen 이 형제 태스크 P1-12f 로 떼었다(아래). 사설 IPv4 리터럴의 호스트 주소면 원격 방식(그 LAN 주소의 18000-18999), 그 밖에는 127.0.0.1. 두 방식 모두 샌드박스 이름·라벨·한도·예산·시작 청소. 로컬 방식은 그 코드의 CI 실행 49053275598 에서 처음 실제로 돌았다(BACKLOG P112F-4) | [TEST_PLAN.md](TEST_PLAN.md) 「integration.sh」의 「원격 Docker 데몬」, [SECURITY.md](SECURITY.md) 「시험 컨테이너」, [BACKLOG.md](BACKLOG.md) P112F-1–P112F-7 |
| K4 「기동은 막지 않음 (권장)」 | 재암호화 뒤에도 풀지 못한 행과, 어느 행과도 맞지 않는 이전 키. 보인 질문: 기동을 실패시키지 않는다. 수는 WARN 줄에 있다. 풀지 못한 채 남은 행은 비밀번호를 다시 입력할 때까지 PASSWORD_KEY_UNKNOWN 이나 PASSWORD_DAMAGED 다. 어느 행과도 맞지 않는 이전 키는 INFO 뿐이다. 고르지 않은 것: 이전 키가 어느 행과도 맞지 않으면 기동 거부, 복호화하지 못하는 행이 하나라도 있으면 기동 거부 | 구현됨 (P1-08c (e8d358a (2026-12-13))): 재암호화 줄은 현재 키로 옮기지 못한 행이 없으면 INFO, 있으면 WARN(다시 입력하라는 안내)이고, 재암호화나 키 보고가 실패해도 WARN 한 줄만 남기고 기동을 계속한다(`StoredPasswordKeyReportTest`, `StoredPasswordReencryptionStartupTest` 의 실제 SQLITE_BUSY·손상·세 번째 키 행) | [ADR-028](ADR/ADR-028-connection-storage.md) 결정 9, [DEPLOYMENT.md](DEPLOYMENT.md) 「키 교체」, [BACKLOG.md](BACKLOG.md) P108C-2 |

- Queen 의 정함 — 순서(2026-12-13, 설계 방향이 아니다): K3 는 그 뒤의 모든 태스크의 통합 게이트가 기대는 시험 기반을 바꾸고 파일이 겹치지 않으므로 형제 태스크 P1-12f 로 떼었다. P1-12f 의 통합 게이트가 P1-08c 의 품질 게이트의 전제다. 두 태스크가 같은 문서(BACKLOG, TEST_PLAN, CHANGELOG)를 바꾸므로 병합 충돌을 피하려고 P1-12f 를 먼저 개발해 커밋하고(10144eb), P1-08c 의 작업 트리는 그 뒤의 main 에서 만들었다. P1-08c 는 그동안 기록한 요구사항과 계획을 그대로 썼다.
- Queen 의 확인 — 이미 끝난 것(2026-12-13): Planner 는 P1-12e 의 다른 후속(P1-12e 의 커밋 표시, ARCHITECTURE 의 Phase 표, P1-12e 의 CI 실행)이 끝난 것 같다고 보고했다. Queen 이 0210516 에서 확인했다: P1-12e 계열 이름 옆에 남은 미커밋 표시는 모두 EXIT trap 작은 태스크(0210516)의 것이었고(이 태스크의 CH-1 이 고쳤다), 표시가 남은 P1-12e 는 없었다.
- 개발 중에 정한 구현 세부(사람의 결정이 아니다. 개발 run C 가 정했고 리뷰가 본다): (1) 클래스 이름 `StoredPasswordKeyReport` 는 그대로 두고 두 단계를 맡긴다. (2) 복호화는 되지만 올바른 비밀번호가 아닌 값은 그대로 다시 암호화한다(`PASSWORD_DAMAGED` 그대로이고, 손상 수는 암호 실패만 센다). (3) 동시 변경으로 건너뛴 행과 저장소 실패 행은 남은 행으로 세므로 WARN 이고, 이전 키를 둔 채 다시 시작하면 다시 시도한다. 리뷰 1회차 뒤 개발 2회차가 더했다(Queen 이 보낸 리뷰 후속이고 사람의 결정이 아니다): (4) 쓰기가 처음 `STORE_BUSY` 로 끝나면 그 뒤로는 쓰지 않고, 옮길 수 있었던 나머지 행은 암호화하지도 않고 저장소 실패로 센다. 현재 키, 모르는 키, 손상, 규칙 위반의 행은 그대로 센다. `STORE_BUSY` 가 아닌 행마다의 `STORE_FAILED` 는 보통 기다림 없이 끝나므로 전처럼 다음 행으로 계속 간다(개발 2회차가 고른 쪽, 리뷰 A-R1). (5) 이전 키가 있는 기동의 키 보고 WARN 안내는 다시 시작하라고 하지 않고 바로 앞 재암호화 줄의 수를 가리킨다(리뷰 A-R2).
- 질문의 요약과 답은 팩토리 보고서 `runtime/reports/T-20261212-171619-e389/p1-08c-decisions.md`(저장소 밖)에 있다.

### AR-13 P1-12g 의 사람 결정 (2026-12-13, 2026-12-18)

P1-12g(Gradle 의존성 검증, BACKLOG CI-2) Planner 의 질문(T-20261213-153929-2adf)에 사람이 답한 것이다. Planner 의 오프라인 생성 시험이 AR-8 Q4 의 멈춤 규칙(빠진 파일로 실패하면 멈추고 다시 묻는다)에 걸려 Planner 가 두 가지를 물었고(NEEDS_CLARIFICATION) Queen 이 AskUserQuestion 으로 물었다(2026-12-13). 테스터 1회차가 Q1 로 만든 파일이 모자람을 찾은 뒤 Queen 이 Q3 을 물었다(2026-12-18). 셋 다 권장 선택지다. 인용 부호 안은 사람이 고른 글자와 사람에게 보인 선택지 글자 그대로이고, 「보인 질문」은 그 선택지의 뜻을 적은 Queen 의 기록이다. 「고르지 않은 것」은 사람에게 보인 다른 선택지다(Queen 의 기록, 보인 순서). 결정의 이유와 구현은 [ADR-035](ADR/ADR-035-gradle-dependency-verification.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 「빠진 메타데이터만 받기 (권장)」 | 오프라인 생성이 실패한 뒤의 생성 방법(AR-8 Q4 의 다시 물음). 보인 질문: 이 머신에서 지금의 캐시로 `--offline` 없이 한 번 만든다. 빠진 작은 POM 과 `.module` 텍스트 파일만 받는다. jar 의 체크섬은 캐시에 이미 있는 jar 에서 온다. 받은 파일은 모두 기록한다. 고르지 않은 것: 「깨끗한 홈에 전부 새로 받기」(새 격리 Gradle 홈에 모든 의존성을 받는다, 약 140 MB), 「CI-2 다시 미룸」(P1-12g 는 P1-08c 의 문서 후속만 하고 이 발견을 CI-2 에 적는다). Planner 의 다른 선택지(손으로 쓴 jar 만의 체크섬, 권장하지 않음)는 사람에게 보이지 않았다 | 대체됨 (Q3, 2026-12-18). 기록으로 남긴다: 개발 run A(2026-12-13)가 이 머신의 캐시로 `sh runtime/gradlew -p runtime --no-daemon --console=plain --write-verification-metadata sha256 help spotlessCheck` 를 `--offline` 없이 한 번 돌렸다(exit 0. 새로 받은 것은 jar 0 개, POM 47 개, `.module` 95 개, 모두 1,220,646 바이트). 테스터 1회차(2026-12-18)에서 그 파일이 모자랐다: 캐시 정리 뒤 다시 받은 `junit-bom-5.14.3.module` 과 `guava-parent-32.1.3-jre.pom` 의 항목이 없어 온라인 빌드가 실패했다. run A 의 파일은 Q3 의 파일로 바꿨다 | [ADR-035](ADR/ADR-035-gradle-dependency-verification.md) 「맥락」·「검토한 대안」, [BACKLOG.md](BACKLOG.md) CI-2(완료) |
| Q2 「주석만 고침 (권장)」 | `.github/workflows/ci.yml` 의 머리 주석(55–58 줄)은 복원한 Gradle 캐시를 검증하지 않는다(CI-2)고 적어 이 태스크 뒤에 틀리게 된다. 보인 질문: 틀리게 되는 주석 줄(55–58)만 고친다. CI 단계와 캐시 설정은 그대로다. lint 의 workflow-check 가 파일을 다시 점검한다. 고르지 않은 것: 「.github 손대지 않음」(`ci.yml` 을 그대로 두고 낡은 주석을 BACKLOG 에 적는다) | 구현됨 (P1-12g (e2a4c3f (2026-12-18))): 머리 주석의 캐시 항목만 바꿨다(`git diff -U0 e8d358a -- .github` 의 바뀐 줄은 모두 `#` 로 시작한다). `workflow-check.sh` 가 통과했다 | [ADR-035](ADR/ADR-035-gradle-dependency-verification.md) 결정 9, [ADR-020](ADR/ADR-020-ci-runs-gate-scripts.md) |
| Q3 「빈 홈에서 다시 생성 (권장)」 | 테스터 1회차의 발견 뒤 다시 만드는 방법(2026-12-18). 보인 질문: Q1 로 만든 파일은 반쯤 채워진 캐시에서 만들어, 빈 캐시가 받는 파일(junit-bom 5.14.3 의 .module, guava-parent 32.1.3-jre 의 POM)이 빠졌다. 어떻게 다시 만들까. 이 선택지의 뜻: 격리한 빈 Gradle 홈에서 한 번 만들고 약 140 MB 를 받는다. CI 의 빈 캐시와 같은 조건이라 빠지는 것이 없다. 받은 목록을 기록한다. 체크섬은 그날 받은 것의 처음 쓸 때 믿기다. 홈은 뒤에 지운다. 고르지 않은 것: 「기존 캐시 + 메타데이터 새로고침」(지금 캐시에서 `--refresh-dependencies` 로 만든다. 받는 양은 작을 수 있지만 결과가 빈 캐시와 같다는 보장이 없다, 미검증), 「CI-2 다시 미룸」(검증 파일과 그 문서를 빼고 P1-08c 의 문서 후속만 남기며 이 발견을 CI-2 에 적는다). 이 답이 Q1 의 생성 방법을 대체했다 | 구현됨 (P1-12g (e2a4c3f (2026-12-18))): run A 의 파일을 치우고, 새로 만든 빈 Gradle 홈에서 설치된 Gradle 9.7.1 로 `gradle -p runtime -g <빈 홈> --no-daemon --console=plain --write-verification-metadata sha256 help spotlessCheck` 를 `--offline` 없이 한 번 돌렸다(exit 0, 배포판은 받지 않았다). 받은 것은 파일 587 개(jar 174, POM 306, `.module` 107), 124,366,281 바이트이고 호스트는 `repo.maven.apache.org` 와 `plugins.gradle.org` 뿐이다. 파일은 구성요소 306 개, 항목 572 개다. run A 의 파일보다 위의 두 항목이 더 있고 뺀 항목은 없으며, 같은 항목 570 개의 체크섬은 모두 같다. 그 홈에서 검증을 켠 오프라인 `help spotlessCheck compileJava compileTestJava compileIntegrationTestJava` 가 통과했고, 지운 junit-bom 5.14.3 파일을 온라인으로 다시 받은 빌드도 검증을 통과했다. 홈은 증명 뒤에 지웠다 | [ADR-035](ADR/ADR-035-gradle-dependency-verification.md) 결정 3·5·6, [BACKLOG.md](BACKLOG.md) CI-2(완료), P112G-1, P112G-3 |

- Queen 의 기록 — 배경(2026-12-13): Planner 가 AR-8 Q4 「넣음, 오프라인 생성 (권장)」을 버리는 사본과 Gradle 캐시의 격리 사본으로 `--offline` 시험했고, 생성은 `Plugin [id: 'org.springframework.boot', version: '4.1.2'] was not found` 로 실패했다. 캐시에 jar 는 있지만 원래 메타데이터 파일이 없었다: spring-boot 4.1.2 와 dependency-management 1.1.7 의 플러그인 마커 POM, POM 31 개, `.module` 109 개. Q4 의 멈춤 규칙에 따라 Queen 이 다시 물었다.
- Queen 의 기록 — Q3 의 배경(2026-12-18): 테스터 1회차는 네 게이트가 통과한 뒤, Gradle 의 캐시 정리가 이 머신의 캐시에서 파일을 지운 상태에서 온라인 `help spotlessCheck` 가 「Dependency verification failed」로 실패하는 것을 보았다(`junit-bom-5.14.3.module`, 다음 실행은 `guava-parent-32.1.3-jre.pom`, 「Checksums are missing from verification metadata」). 같은 까닭으로 오프라인 `help spotlessCheck` 도 실패했다(BACKLOG P112G-3). Q1 의 결과를 고치는 방법이 바뀌므로 Queen 이 다시 물었다.
- Queen 의 정함(설계 방향이 아니다): 문서 밖의 두 파일은 범위를 좁혀 바꾼다. `ConnectionCatalog.java` 는 P1-08c 리뷰 C2-R2 의 Javadoc 줄만, `ci.yml` 은 Q2 의 주석 줄만이다. 개발은 run A(파일 생성과 증명)와 run B(문서와 P1-08c 의 문서 후속)로 나눠 같은 작업 트리에서 차례로 했다. 개발 2회차(Q3 뒤)가 같은 작업 트리에서 파일을 빈 홈으로 다시 만들고 문서를 고쳤다. P1-08c 테스터 2회차에서 한 번 본 Oracle 제한 시간의 분류(OR-1)는 BACKLOG P108C-3(info)로 적기만 하고 고치지 않는다(사람이 세 길 가운데 고른다. 2026-12-19 에 사람이 B-1 「다시 일어나면 예외 연쇄 전체를 남긴다 (권장)」를 골랐다, 아래 AR-15).
- 질문의 요약과 답은 팩토리 보고서(저장소 밖)에 있다.

### AR-14 P1-12h 의 사람 결정 (2026-12-18, 2026-12-19)

P1-12h(Phase 1 보고와 마무리) Planner 의 질문(T-20261218-211004-8ecb)에 사람이 답한 것이다. Queen 이 Q1, Q2, Q3 을 물었고, Q3a 는 같은 날 뒤따른 질문이다(2026-12-18). E1 은 품질 게이트 3회차의 실패로 태스크가 ESCALATED 된 뒤의 질문이고, A1 은 커밋 때의 질문이다(둘 다 2026-12-19, P2-01 에서 적음). 여섯 다 권장 선택지다. 인용 부호 안은 사람이 고른 글자와 사람에게 보인 선택지 글자 그대로이고, 「보인 질문」은 그 선택지의 뜻을 적은 Queen 의 기록이다. 「고르지 않은 것」은 사람에게 보인 다른 선택지다(Queen 의 기록, 보인 순서). Phase 1 의 결과는 [PHASE1-REPORT.md](PHASE1-REPORT.md)에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 「받아들이고 기록 (권장)」 | 저장소 어댑터의 남은 한계 BACKLOG P108-8 (1)–(5). 보인 질문: 코드를 바꾸지 않는다. (1)–(5) 를 P108-1 처럼 완료 표에 받아들임으로 옮기고, sqlite-jdbc 를 올릴 때 다시 본다고 적는다. P1-12h 가 Phase 1 을 닫는다. 고르지 않은 것: 「Phase 6 연결 화면으로」((1)–(5) 를 (6) 과 같은 Phase 6 목표로 열어 둔다), 「작은 태스크 P1-12i」(Phase 1 을 닫기 전에 코드로 고친다: SQL 문으로 트랜잭션 열기, 엄격한 날짜 해석, 넘침 시험. 규모 M, ADR-028 결정 5 가 바뀌고 Phase 1 은 P1-12i 로 닫힌다) | 기록됨 (P1-12h (c1fc824 (2026-12-19))): BACKLOG 완료 표의 P108-8 (1)–(5)(받아들임, 코드 변경 없음). 열린 P108-8 에는 (6) 만 남는다(Phase 6 연결 화면). P108-6 에 드라이버를 올릴 때 다시 본다고 적었다. 위 AR-8 Q8 의 상태도 고쳤다 | [BACKLOG.md](BACKLOG.md) P108-8, P108-6, [ADR-028](ADR/ADR-028-connection-storage.md) |
| Q2 「조건만 남김 (권장)」 | 목표가 Phase 1 인데 조건이 일어나지 않은 BACKLOG 네 행(P0A-N2, P0A-N3, P0A-N4, P110-6). 보인 질문: 「Phase 1」을 지우고 걸리는 조건만 남긴다. P110-6 은 그 조건이 지났다고 적고 목표를 「정하지 않음」으로 둔다. 어느 Phase 도 범위가 늘지 않는다. 고르지 않은 것: 「Phase 8로」(넷 다 Phase 8 로 옮긴다), 「Phase 2 첫 태스크에서」(Phase 2 의 첫 태스크에서 다룬다) | 기록됨 (P1-12h (c1fc824 (2026-12-19))): 네 행의 목표를 그렇게 바꿨다. 열린 BACKLOG 행의 목표에 「Phase 1」은 남지 않는다 | [BACKLOG.md](BACKLOG.md) P0A-N2, P0A-N3, P0A-N4, P110-6 |
| Q3 「이름만 빼고 고침 (권장)」 | 공개 README 의 저장소 구조가 `Cargo.lock` 을 복사해 온 다른 프로젝트의 이름을 적고 있었다. 보인 질문: `Cargo.lock` 만 남기거나 이름 없이 고쳐 쓴다(예: 다른 Tauri 프로젝트에서 복사). 이미 공개한 이력은 그대로 둔다. 고르지 않은 것: 「그대로 둠」(P1-12h 의 범위 밖으로 둔다) | 구현됨 (P1-12h (c1fc824 (2026-12-19))): README 의 그 줄을 「검증된 다른 Tauri 프로젝트에서 복사」로 고쳤다. 공개한 이력은 다시 쓰지 않았다 | [README.md](../README.md) 「저장소 구조」 |
| Q3a 「5곳 모두 (권장)」 | 같은 이름이 네 곳에 더 있었다: `docs/TEST_PLAN.md` 의 한 줄, `.github/workflows/ci.yml` 의 주석 두 줄, `desktop/src-tauri/Cargo.toml` 의 주석 한 줄. 보인 질문: 문서와 주석 모두를 「검증된 다른 Tauri 프로젝트」 꼴로 고친다. 테스터가 주석만 바뀌었는지 확인한다. 고르지 않은 것: 「문서 2곳만」(README 와 TEST_PLAN 만 고치고 `ci.yml`·`Cargo.toml` 의 주석은 둔다. 태스크는 문서만 바꾼다), 「README만」(README 한 곳만) | 구현됨 (P1-12h (c1fc824 (2026-12-19))): 다섯 곳 모두 이름 없이 고쳤다. `ci.yml` 과 `Cargo.toml` 은 `#` 주석 줄만 바뀌었고 `Cargo.lock` 과 단계·설정 줄은 그대로다(`workflow-check.sh` 통과). 그 이름은 저장소의 파일에 남지 않는다 | [TEST_PLAN.md](TEST_PLAN.md) 「게이트의 desktop 단계」, [README.md](../README.md) |
| E1 「변경 없이 다시 (권장)」 | 품질 게이트 3회차가 실패해 태스크가 ESCALATED 된 뒤의 길(2026-12-19). 그 게이트에서 실패한 것은 단위 시험 게이트 하나였다: 이 태스크가 바꾸지 않은 desktop 시험 `java_17_passes_the_version_check_and_spawns_the_runtime` 이 부하 아래에서 한 번 실패했고, 따로 돌리면 25 번 모두 통과했다. 보인 질문: 승인을 받아 개발로 돌아가되 아무것도 바꾸지 않는다. 시험, 리뷰, 통합, 게이트를 다시 돌리고, 게이트는 다른 시험 묶음이 돌지 않을 때 돌린다. 경쟁은 후속 목록에 적고 다음 태스크가 BACKLOG 에 더하고 고친다. 고르지 않은 것: 「BACKLOG에 적고 다시」(지금 BACKLOG 항목을 더하고 보고의 열린 수를 121 에서 122 로 고친다), 「이 태스크에서 시험을 고침」(P1-12h 안에서 `tests.rs` 의 경쟁을 고친다), 「P1-12h 중단」(태스크를 FAILED 로 둔다) | 구현됨: P1-12h 는 아무것도 바꾸지 않고 다시 돌았고 4회차의 품질 게이트가 통과했다(2026-12-19). 경쟁은 P2-01 (caf7407 (2026-12-19))이 BACKLOG P112H-T1 로 적고 `tests.rs` 에서 고쳤다(상태를 기다린 뒤에도 자식의 표식과 출력 줄을 제한 시간 안에서 기다린다). 그래서 Phase 1 보고의 열린 항목 121 개에 들지 않는다 | [BACKLOG.md](BACKLOG.md) P112H-T1, [TEST_PLAN.md](TEST_PLAN.md) 「게이트의 desktop 단계」, [PHASE1-REPORT.md](PHASE1-REPORT.md) 「남은 문제」 |
| A1 「받아들이고 커밋·병합·push (권장)」 | 커밋 때의 질문(2026-12-19). 보인 질문: SQL Server 의 줄, 쓰기 거부(d), 로그의 비밀번호 평문(f) 세 기준이 부분 충족인 채로 Phase 1 을 닫는 것을 받아들이고, 커밋·병합·push 를 승인한다. 고르지 않은 것: 「받아들이고 커밋·병합만」(받아들이고 커밋과 병합은 하되 push 는 하지 않는다), 「받아들이지 않음」(부분 충족인 채로 닫는 것을 받아들이지 않는다) | 구현됨: P1-12h 는 c1fc824 (2026-12-19)로 커밋·병합되고 공개 저장소에 push 됐다(공개 커밋 e96f53e). Phase 1 이 끝났다. 커밋 표시와 그 push 의 CI 실행 50378650705 은 P2-01 (caf7407 (2026-12-19))이 적었다. 커밋의 승인은 ADR 의 승인이 아니므로 제안 상태의 ADR 15 건은 그대로였다(그 15 건은 뒤에 AR-15 에서 승인됐다, 2026-12-19) | [PHASE1-REPORT.md](PHASE1-REPORT.md) 「요약」·「사람의 결정」·「다음 단계」, [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」 |

- Queen 의 기록 — 배경: Planner 가 Phase 1 을 닫으며 목표가 「Phase 1」이나 「P1-12 (하위 태스크는 P1-12h 에서 정한다)」로 남은 BACKLOG 행을 찾았고(Q1, Q2), README 의 저장소 구조에서 다른 프로젝트의 이름을 범위 밖의 관찰로 적었다(Q3). Q3a 는 Q3 의 답 뒤에 같은 이름을 저장소 전체에서 찾은 결과다.
- Queen 의 정함(설계 방향이 아니다): Phase 1 의 통과 기준 「4개 DB 실제 컨테이너」를 SQL Server 에 대해 다시 묻지 않았다. AR-3 「Oracle만, MSSQL은 테스트 생략」(2026-11-23)을 SQL Server 가 단위 시험과 가짜 TDS 서버 수준에서만 기준을 채운다는 사람의 받아들임으로 읽고, Phase 1 보고는 그 기준을 「부분 충족」으로 적는다(Planner 의 가정). 이 읽기는 추론이고 사람이 정한 것이 아니다. 부분 충족인 기준(SQL Server, 쓰기 거부 d, 로그의 비밀번호 평문 f)을 받아들이고 Phase 1 을 닫는 것은 사람이 P1-12h 를 커밋하며 받아들였다(위 A1 「받아들이고 커밋·병합·push (권장)」, 2026-12-19, P2-01 에서 적음, [PHASE1-REPORT.md](PHASE1-REPORT.md) 「다음 단계」 1). A1 은 세 부분 충족의 받아들임이고, 위 AR-3 의 읽기는 그대로 Queen 의 추론이다.

### AR-15 Phase 2 전의 사람 결정 (2026-12-19)

Phase 1 보고의 「다음 단계」 3 이 사람에게 맡긴 두 가지에 대한 답이다: 제안 상태였던 ADR 15 건의 검토와 「사람이 고를 것」 다섯 가지(BACKLOG P108C-3, P112G-6, CI-3, P112F-1, P108A-R2). Queen 이 항목마다 권장안을 정리해 보인 뒤 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고, 사람이 「네. 시작해주세요」라고 답했다(2026-12-19). 그래서 아래 아홉 결정은 모두 권장안이다. 결정 칸의 인용 부호 안은 사람에게 보인 권장 선택지의 글자다. 다만 A-3 「후속 태스크에서 고침」은 요약의 한 절의 제목에서 따온 이름이고 C 「P2-02 를 시작한다」는 Queen 이 제안한 다음 순서에 붙인 이름이다. 둘 다 Queen 이 붙인 이름이고, 사람이 그 가운데서 고른 선택지가 아니다. 「뜻」은 그 결정의 뜻을 적은 Queen 의 기록이다. 「고르지 않은 것」은 사람에게 보인 다른 선택지다(Queen 의 기록, 보인 순서): 인용 부호 안은 그 선택지의 머리 글이고 괄호 안은 설명을 줄인 것이다. B-4·B-5 의 고르지 않은 선택지는 인용 부호 안도 줄였고, 호스트를 가리키는 말을 공개 저장소에 맞게 일반화했다. 이 결정들은 P2-02 에서 적었다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| A-1 「한꺼번에 승인」 | 핵심 선택을 이미 사람이 했거나 작은 구현 세부인 ADR 10 건을 함께 승인한다: ADR-015(데스크톱 고정 포트와 CORS), ADR-018(MariaDB 드라이버 3.5.11 덮어쓰기), ADR-020(CI 가 게이트 스크립트를 돌린다. B-2 에서 「받아들인다」를 고를 때만 이 묶음에 넣는다), ADR-024(비밀 값 암호 형식과 키 교체), ADR-027(업무 DB Provider), ADR-028(연결 정보 저장), ADR-030(Oracle Provider), ADR-031(SQL Server Provider), ADR-034(기동 설정 검사), ADR-035(Gradle 의존성 검증). 남은 위험은 모두 BACKLOG 에 있다. 고르지 않은 것: 다른 선택지는 보이지 않았다 | 기록됨 (P2-02 (1441bba (2026-12-19))): 10 건의 상태를 「승인됨 (사람의 승인 2026-12-19, 아래 「근거」)」로 바꾸고 「근거」에 물음과 답을 적었다. 제안으로 남아 있다고 적던 문장은 지난 일로 고쳤다 | [ADR 목록](ADR/README.md), [ADR-015](ADR/ADR-015-desktop-fixed-port-and-cors.md), [ADR-020](ADR/ADR-020-ci-runs-gate-scripts.md), [ADR-035](ADR/ADR-035-gradle-dependency-verification.md) |
| A-2 ADR-022 「글을 고친 뒤 승인」, ADR-023·ADR-029·ADR-032 「승인」, ADR-033 「승인 (확장도 함께 받아들임)」 | 따로 본 5 건. ADR-022 는 결정 8 의 CORS 값(메서드 GET, 헤더 `Authorization` 하나)이 P1-09 부터의 코드와 달랐다. ADR-023 은 설계 §1.2·§7 의 키체인보다 보호가 약한 키 파일이다(키체인을 빼기로 한 것은 사람이 2026-11-23 에 정했다). ADR-029 는 Q4 선택지의 글보다 더 막는다. ADR-032 는 한 호출이 쓰기를 커밋하는 길(모두 medium)을 Phase 2 SQL 검사기에 맡긴다. ADR-033 은 Queen 이 사람의 결정 C1 의 범위를 넓혔다(PostgreSQL 의 서버 프로그램 실행·서버 파일 쓰기 역할, MariaDB 의 FILE 권한). 고르지 않은 것: 다른 선택지는 보이지 않았다 | 기록됨 (P2-02 (1441bba (2026-12-19))): ADR-022 결정 8 에 P1-09 (caf7a72 (2026-12-07))의 변경(메서드 GET·POST·PUT·DELETE, 요청 헤더 `Authorization`·`Content-Type`)을 적은 뒤 승인됨으로 바꿨다. 023·029·032·033 은 승인됨으로 바꿨고, ADR-033 에는 넓힌 범위의 승인도 적었다 | [ADR-022](ADR/ADR-022-admin-token-implementation.md), [ADR-023](ADR/ADR-023-master-key-delivery.md), [ADR-029](ADR/ADR-029-connection-admin-api.md), [ADR-032](ADR/ADR-032-read-only-query-path.md), [ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md) |
| A-3 「후속 태스크에서 고침」 | 승인과 상관없이 문서 사이의 어긋남 7 건을 고친다: (1) ADR-022 결정 8 의 CORS 값, (2) ADR-022·ADR-023 이 P1-06 에서 없어진 Metadata DB 비밀번호를 아직 말함, (3) ADR-023 의 「여러 데스크톱이 Metadata DB 를 같이 쓴다」, (4) ADR-018 의 「URL 에 allowLocalInfile=false」, (5) ADR-028 이 받아들임으로 닫힌 P108-1 을 남은 문제로 적고 P108-8 (1)–(5) 의 받아들임이 빠짐, (6) ADR-024 가 이미 구현된 접속 대상 묶기를 「나중 태스크」로 적음, (7) ADR 목록의 상태 칸 표기가 섞임. 고르지 않은 것: 다른 선택지는 보이지 않았다 | 구현됨 (P2-02 (1441bba (2026-12-19))): 일곱 곳을 고쳤다. ADR 목록의 15 행은 「승인됨 (2026-12-19)」로 같게 적는다 | [ADR 목록](ADR/README.md), [ADR-018](ADR/ADR-018-mariadb-connector-j-override.md), [ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md), [ADR-028](ADR/ADR-028-connection-storage.md) |
| B-1 「다시 일어나면 예외 연쇄 전체를 남긴다 (권장)」 | BACKLOG P108C-3(info): Oracle 조회의 제한 시간이 한 번 `TIMEOUT` 이 아니라 `QUERY_FAILED` 로 분류됐다. 원인을 모르므로 먼저 증거를 모은다. Phase 2 의 SQL 시험 실행에서 사용자에게 보이게 되므로 그때 다시 본다. 고르지 않은 것: 「걸린 시간이 제한 시간 이상이면 `TIMEOUT` 으로 보거나, Oracle 코드를 더 넣는다」(원인을 모르는 채라 다른 실패까지 시간 초과로 보일 수 있다), 「받아들이고 시험을 너그럽게 한다」(제품 문제일 수 있는 것을 가린다) | 기록됨 (P2-02 (1441bba (2026-12-19))): P108C-3 은 열린 채 결정을 적었다. 지금 코드는 예외 연쇄를 남기지 않는다는 것도 적었다. 연쇄를 남기는 진단은 Phase 2 계획에서 정한다 | [BACKLOG.md](BACKLOG.md) P108C-3 |
| B-2 「받아들인다 (권장)」 | BACKLOG P112G-6(info): CI 가 복원한 Gradle 캐시 안의 Gradle 이 만든 데이터는 검증하지 않는다. 이 저장소의 CI 는 main push 와 PR 에서만 돌고 GitHub 캐시는 브랜치 범위로 나뉘므로, main 실행이 복원하는 캐시를 오염시키려면 main 에 push 할 수 있어야 한다(GitHub 의 일반적인 캐시 범위 규칙에서 한 추론이고, 이 저장소에서 따로 확인하지 않았다). 1 인 저장소라 위험이 낮다. 고르지 않은 것: 「`gates` 의 Gradle 캐시를 끈다」(매번 모든 의존성을 받는다. CI 가 느려지고 ADR-020 의 캐시 결정이 바뀐다), 「기본 브랜치에서 저장한 캐시만 읽기 전용으로 복원한다」(워크플로를 바꿔야 한다) | 기록됨 (P2-02 (1441bba (2026-12-19))): P112G-6 을 완료 표에 받아들임으로 옮겼다. 코드와 `ci.yml` 은 바뀌지 않는다 | [BACKLOG.md](BACKLOG.md) P112G-6, [ADR-020](ADR/ADR-020-ci-runs-gate-scripts.md), [ADR-035](ADR/ADR-035-gradle-dependency-verification.md) |
| B-3 「동의 (권장)」 | BACKLOG CI-3(low): 보호 파일 `scripts/gate/selftest.sh` 에 남은 네 가지((1) `--no-skip` 실패 안내, (2) `SKIP (i6)` 의 이유와 낡은 주석, (3) d11 의 MSYS 감지가 UCRT64·CLANG 셸을 잡지 못함, (4) cargo lib 블록의 닮은꼴 시나리오)를 고친다. 동의는 다음 후속 태스크 하나에만, 그 네 가지에만 적용되고 selftest 시나리오로 확인한다. 고르지 않은 것: 「글만 고침」((1)(2)만 고친다), 「동의하지 않음」(그대로 둔다) | 구현됨 (P2-02 (1441bba (2026-12-19))): `selftest.sh` 에서 네 가지만 고쳤다. d11 의 감지는 함수 `d11_uses_shims` 가 되었고 시나리오 (d11-os1)–(d11-os8) 이 판정을 고정한다. 닮은꼴 시나리오는 (c-w5), (c-w6) 이다. 다른 게이트 스크립트는 바뀌지 않았다. CI-3 을 완료로 옮겼다 | [BACKLOG.md](BACKLOG.md) CI-3, [TEST_PLAN.md](TEST_PLAN.md) |
| B-4 「그대로 둠, K3 유지 (권장)」 | BACKLOG P112F-1(info, 사람의 결정 K3 에서 생긴 것): 원격 Docker 로 통합 시험을 하는 동안 버리는 비밀번호의 시험 DB 가 원격 호스트의 LAN 쪽 포트에 열린다. 노출은 짧고 시험 DB 에 실제 데이터가 없다. CI 는 로컬 방식이다. 고르지 않은 것: 「SSH 터널로 바꾼다」(127.0.0.1 을 지킨다. 시험 기반을 바꾸는 QueryHub 태스크가 필요하고 중간 규모다), 「원격 호스트의 방화벽으로 그 포트 대역을 개발 머신에서만 받는다」(저장소 밖의 일이다) | 기록됨 (P2-02 (1441bba (2026-12-19))): P112F-1 은 열린 채 결정을 적었다. 저장소와 시험 기반은 바뀌지 않는다 | [BACKLOG.md](BACKLOG.md) P112F-1, [TEST_PLAN.md](TEST_PLAN.md) |
| B-5 「프로젝트 밖의 일로 기록만 유지 (권장)」 | BACKLOG P108A-R2(low, 프로젝트 밖): 같은 Docker 데몬에서 Testcontainers 를 쓰는 다른 프로젝트의 실행은 Ryuk 를 모든 인터페이스에 연다. QueryHub 는 Ryuk 를 껐다. 고르지 않은 것: 「개발 머신의 `~/.testcontainers.properties` 에 `ryuk.disabled=true` 를 둔다」(모든 프로젝트가 영향을 받고, 중단된 실행의 컨테이너를 손으로 치워야 한다), 「원격 호스트의 방화벽으로 막는다」(B-4 의 셋째 선택지와 같다) | 기록됨 (P2-02 (1441bba (2026-12-19))): P108A-R2 는 열린 채 결정을 적었다. 저장소는 바뀌지 않는다 | [BACKLOG.md](BACKLOG.md) P108A-R2 |
| C 「P2-02 를 시작한다」 | 권장안대로 고르면 할 순서: 먼저 후속 태스크 P2-02(문서 중심, 작음)가 위 결정을 적고 A-3 과 B-3 을 고치며, P2-01 의 커밋 표시와 그 push 의 CI 실행을 적고 P2-01 리뷰의 R1·R2 를 고친다. 그다음 Phase 2(SQL 저장소)를 계획하고, 계획안과 질문은 사람에게 먼저 보인다. 고르지 않은 것: 다른 선택지는 보이지 않았다 | 기록됨 (P2-02 (1441bba (2026-12-19))): 이 태스크가 P2-02 다. Phase 2 계획은 P2-02 다음이고 사람에게 먼저 보인다 | [CHANGELOG.md](../CHANGELOG.md), [PHASE1-REPORT.md](PHASE1-REPORT.md) 「다음 단계」 |

- Queen 의 정함(설계 방향이 아니다): B-1 의 진단(예외 연쇄 전체를 남기는 코드나 시험)은 P2-02 에 넣지 않고 Phase 2 계획으로 넘겼다. 사람이 승인한 P2-02 의 범위(C)가 B-1 의 결정을 BACKLOG 에 기록하는 것이었기 때문이다. [ARCHITECTURE.md](ARCHITECTURE.md), [TEST_PLAN.md](TEST_PLAN.md), [API_SPECIFICATION.md](API_SPECIFICATION.md), [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md), [SECURITY.md](SECURITY.md), [ADR-019](ADR/ADR-019-gate-scripts-judge-results.md), [ADR-021](ADR/ADR-021-admin-token-bearer.md) 가 ADR 링크 옆에 적던 「(제안)」을 「(승인됨)」으로 바꾸고, 사람의 결정을 덧붙인 「(제안. …)」·「(제안, …)」·「, 제안)」(SECURITY 6 곳, API_SPECIFICATION 1 곳, ARCHITECTURE 2 곳)을 덧붙인 글은 그대로 둔 채 「승인됨」으로 바꾼 것, 그리고 [ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) 의 「ADR-018 은 제안 그대로다」를 고친 것은 A-1·A-2 의 승인에 따른 표시만의 변경이다([CHANGELOG.md](../CHANGELOG.md) P2-02 의 「(제안)」 표시 항목과 같다. ADR-026 의 문장은 P2-03 이 리뷰 C2-R1 에 따라 다시 고쳤다).
- 질문의 요약과 답은 팩토리 보고서(저장소 밖)에 있다.

### AR-16 Phase 2 의 사람 결정 (2026-12-19)

Phase 2(SQL 저장소)의 계획에 대한 답이다. Queen 이 Planner 의 Phase 2 계획 초안을 저장소의 원문과 대조해 요약한 뒤, 태스크 분할(P2-03–P2-11)과 정할 것 열여섯 가지(R0–R15)를 권장안과 함께 보이고 R0–R15 를 권장안대로 정하는지 물었다. 답하기 전에 Queen 은 「권장안대로」가 R1 의 JSqlParser 내려받기(P2-04, Maven Central)와 Gradle 의존성 검증 파일의 재생성 승인을 포함한다고 밝혔다. 사람은 「권장안대로 진행해줘.」라고 답했다(2026-12-19). 답의 나머지 부분은 답글의 언어에 대한 부탁이고 결정이 아니므로 옮기지 않았다. 그래서 아래 열여섯 결정은 모두 권장안이다. 머리글의 인용 부호 안은 사람의 답 글자 그대로이고, 결정 칸의 인용 부호 안은 사람에게 보인 권장안의 굵은 글자 그대로다(끝의 마침표는 뺐다). 결정 칸의 앞쪽 이름(예: 「파라미터 문법」)과 「뜻」은 사람에게 보인 권장안의 설명을 줄인 Queen 의 기록이다. 「고르지 않은 것」은 사람에게 보인 요약에 있던 다른 선택지이고(Queen 의 기록, 보인 순서) 괄호 안은 설명을 줄인 것이다. 요약에 다른 선택지가 없던 결정은 그렇게 적었고, Planner 의 초안에만 있던 대안은 적지 않았다. 인프라를 가리키는 말은 공개 저장소에 맞게 일반화했다. 이후 태스크의 커밋·병합·push 는 지금처럼 태스크마다 사람에게 따로 묻는다. 이 결정들은 P2-03 에서 적었다. Phase 2 의 태스크 표는 [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 2 태스크」에 있다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| R0 계획 승인 「위 분할과 순서대로 진행」 | 태스크 분할 P2-03–P2-11 을 그 순서대로 진행한다(P2-03 파라미터 렉서, P2-04 SQL 검사기, P2-05 검사기를 조회 경로에 연결, P2-06 SQL 정의 저장, P2-07 값의 검증·바인딩, P2-08 관리 API, P2-09 시험 실행, P2-10 Query History, P2-11 마무리). 모두 standard 트랙이고 차례로 진행한다. 큰 태스크는 리뷰가 한 번에 어려우면 Queen 이 그때 더 나눈다. P2-03 에는 P2-02 리뷰의 low 두 건과 커밋 표시, CI 실행 50442509840 을 넣는다. `ci.yml` 머리 주석 정리(C2-R5)는 이번에도 넣지 않는다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 기록됨 (P2-03 (dd24487 (2026-12-19))): 분할을 ARCHITECTURE 의 「Phase 2 태스크」 표에 적었다. P2-03 이 첫 태스크이고 P2-02 의 후속 항목(C2-R1, C2-R2, 커밋 표시, CI 실행)과 P2-01 에서 넘어온 문구도 함께 했다 | [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 2 태스크」, [CHANGELOG.md](../CHANGELOG.md) |
| R1 SQL 파서 「ADR-004 대로 JSqlParser 와 자체 렉서를 함께 쓴다」 | 실행하는 SQL 은 원문이다(이 문장은 2026-12-27 의 Q11 이 바꿨다: 주석은 빼고 보낸다, AR-20). JSqlParser 는 Apache-2.0 으로 쓴다(LGPL·Apache 이중 라이선스). 사람은 이 권장안으로 P2-04 에서 Maven Central 로부터 JSqlParser 를 내려받는 것과 Gradle 의존성 검증 파일(`runtime/gradle/verification-metadata.xml`)을 다시 만드는 것까지 승인했다(답 전에 Queen 이 그렇게 밝혔다). 고르지 않은 것: 자체 렉서만(구조 규칙이 약함), DB 쪽 검사(Oracle 은 DDL 을 바로 실행하므로 권장하지 않음) | 일부 구현 (P2-04 (927352a (2026-12-23))). 기록은 P2-03 (dd24487 (2026-12-19))이고 자체 렉서도 P2-03 에서 만들었다([ADR-037](ADR/ADR-037-named-parameters-and-binding.md)). P2-04 는 JSqlParser 5.4 를 Maven Central 에서 받고, 검증 파일을 빈 Gradle 홈에서 다시 만들고(ADR-035 결정 3), 렉서와 JSqlParser 를 함께 쓰는 SQL 검사기를 더했다([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md)). JSqlParser 는 렉서가 만든 파서용 글을 읽는다(아래 AR-17 Q3). P2-05 (57ab428 (2026-12-24))가 조회 경로에, P2-06b (b6cd4f6 (2026-12-26))가 SQL 정의의 저장에 연결했다 | [ADR-004](ADR/ADR-004-select-only-defense.md) 결정 1, [ADR-035](ADR/ADR-035-gradle-dependency-verification.md), [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md), [ADR-037](ADR/ADR-037-named-parameters-and-binding.md) |
| R2 파라미터 문법 「`:name` 만 받는다」 | 영문·숫자·밑줄 64자, 대소문자 구분, 같은 이름 반복 허용. `::` 는 캐스트로 본다. 따옴표·주석 안의 `:` 는 무시한다. 위치 `?` 와 Oracle `:1` 은 저장할 때 거부한다. PostgreSQL jsonb 의 `?` 연산자는 함수로 쓰게 한다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 일부 구현 (P2-03 (dd24487 (2026-12-19))): domain `com.queryhub.domain.sql` 의 렉서가 `:name` 을 찾고 위치 `?`, `:1` 꼴 등을 발견 사항으로 알린다. P2-06b (b6cd4f6 (2026-12-26))가 저장할 때 SQL 검사기로 거부한다(`SQL_REJECTED`, 이유 `POSITIONAL_PARAMETER`). 렉서의 세부 규칙은 사람의 결정이 아니라 P2-03 의 구현 세부다(ADR-037 결정 3–11) | [ADR-037](ADR/ADR-037-named-parameters-and-binding.md) 결정 1 |
| R3 컬렉션 파라미터 「`IN (:ids)`·`NOT IN (:ids)` 안에서만 쓴다」 | 실행할 때 `?, ?, …` 로 펼친다. 빈 목록과 NULL 원소는 400 이다. 상한은 컬렉션마다 1,000 개, 한 호출에 2,000 개다(Oracle 과 SQL Server 의 한도). 고르지 않은 것: 다른 선택지는 요약에 없었다 | 일부 구현 (P2-03 (dd24487 (2026-12-19))): IN 목록의 유일한 항목 판정, `?, ?, …` 펼침과 바인딩 순서, 두 상한(공개 상수 `MAX_COLLECTION_SIZE`, `MAX_BINDS_PER_CALL`). P2-06a (361b21b (2026-12-25)): domain 의 `SqlParameterMatch` 가 다른 자리에 쓴 목록 파라미터를 찾는다. P2-06b (b6cd4f6 (2026-12-26)): 저장 유스케이스가 그것으로 거부한다. P2-07a (커밋 전): 빈 목록, NULL 원소, 두 상한을 넘는 목록을 `ParameterResolver` 가 `INVALID_PARAMETER` 로 거부한다(아직 부르는 유스케이스가 없다). 값의 바인딩은 P2-07b 다 | [ADR-037](ADR/ADR-037-named-parameters-and-binding.md) 결정 2, [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 9 |
| R4 값의 의미 「누락이면 기본값을 쓰고, 기본값이 없으면 필수는 400, 아니면 NULL 이다」 | 명시적 null 은 기본값을 쓰지 않는다. DATETIME 은 오프셋 없는 값이고 TIMESTAMP 는 오프셋이 필수다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 일부 구현 (P2-06a (361b21b (2026-12-25))): domain 의 `ParameterDataType` 이 두 형식의 오프셋을 지키고, `SqlParameterDefinition` 이 필수와 기본값을 가진다. 필수인 파라미터도 기본값을 가질 수 있다(사람의 결정, 아래 AR-19 의 Q5). 기록은 P2-03 (dd24487 (2026-12-19))이다. 저장은 P2-06b (b6cd4f6 (2026-12-26))다. 빠진 값과 명시적 null 의 처리는 P2-07a (커밋 전)의 `ParameterResolver` 다(아직 부르는 유스케이스가 없다). DB 로 보내는 것은 P2-07b 다 | [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 1·8, [ADR-040](ADR/ADR-040-parameter-values-and-binding.md) 결정 4 |
| R5 입력값 검증 규칙 「형식별 JSON 어휘」 | minLength·maxLength·pattern·allowedValues·min·max. 정규식은 200자 이하, 입력은 4,096자 이하로 제한해 ReDoS 를 줄인다. 고르지 않은 것: 정규식 없이 | 일부 구현 (P2-06a (361b21b (2026-12-25))): domain 의 `ValidationRule` 이 형식마다의 키와 상한을 지키고 값을 검사한다. 정규식은 자체 검사기 `BoundedPattern` 이 돌린다(사람의 결정 AR-19 Q4). 200자와 4,096자는 코드 포인트로 센다. 4,096자는 패턴이 없는 값에도 댄다(사람의 문장은 ReDoS 를 줄이는 상한이라고 했고, 모든 값에 대는 것은 구현이 읽은 것이다. Queen 이 확인했고 나중에 넓힐 수 있다). 기록은 P2-03 (dd24487 (2026-12-19))이다. 저장은 P2-06b (b6cd4f6 (2026-12-26))이고 규칙은 있는 키만 담은 JSON 이다. 사람의 결정에 없던 구현의 상한이 하나 더 있다: 정의 하나의 기본값, 패턴, 경계, 허용 값은 합쳐서 65,536자(코드 포인트)까지다. 저장된 정의를 읽을 때마다 규칙을 다시 만들기 때문이다. 사람에게 알렸고 나중에 넓힐 수 있다(ADR-038 결정 12). 부를 때 준 값에 대는 것은 P2-07a (커밋 전)의 `ParameterResolver` 다(아직 부르는 유스케이스가 없다). 여기에도 구현의 상한이 하나 있다: 한 호출에 준 글자는 합쳐서 131,072자(코드 포인트)까지다(ADR-040 결정 3) | 아래 AR-19 의 Q4, [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 2–6 |
| R6 SQL 시험 실행 「관리 HTTP 로 연다(AR-8 Q1)」 | 저장본과 초안 둘 다 받고, 같은 검사와 읽기 전용 경로를 쓴다. 미리보기는 기본 100 행, 최대 1,000 행이다. 제한 시간은 기본 30 초다. 동시에 4 개까지 돌고, 넘으면 429 다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 기록됨 (P2-03 (dd24487 (2026-12-19))). 구현은 P2-09 다 | 위 AR-8 Q1, [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 2 태스크」 |
| R7 버전 이력 「저장할 때마다 불변 스냅샷 한 행을 쓴다」 | 메타데이터만 바뀌어도 버전이 오른다. 복원 엔드포인트는 두지 않는다(옛 내용을 다시 저장하면 새 버전이 된다). 고르지 않은 것: 다른 선택지는 요약에 없었다 | 일부 구현 (P2-06b (b6cd4f6 (2026-12-26))): 저장마다 `sql_definition_version` 에 한 행이 늘고, 설명만 바뀌거나 아무것도 바뀌지 않아도 는다. 저장된 버전은 데이터베이스의 트리거가 바꾸지 못하게 한다. 기록은 P2-03 (dd24487 (2026-12-19))이다. API 는 P2-08 이다 | [ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 2·3·6 |
| R8 저장 세부와 연결 삭제 「sqlCode 는 영문 시작 64자이고 대소문자를 가리지 않는 유일 값이다」, 「SQL 정의가 쓰는 연결은 지울 수 없다(409 `CONNECTION_IN_USE`)」 | SQL 은 10만 자 이하, 파라미터는 100 개 이하다. Phase 1 의 연결 DELETE 의 동작이 바뀐다(ADR-029 에 덧붙인다). 고르지 않은 것: CASCADE(SQL 이 조용히 사라짐), SET NULL(고아 정의가 남음) | 일부 구현 (P2-06a (361b21b (2026-12-25))): domain 의 `SqlCode` 와 `SqlDefinitionContent` 가 코드의 규칙, SQL 10만 자, 파라미터 100 개를 지킨다. 기록은 P2-03 (dd24487 (2026-12-19))이다. P2-06b (b6cd4f6 (2026-12-26)): 저장소가 대소문자를 가리지 않고 유일한 코드를 지키고, 정의가 쓰는 연결의 DELETE 는 409 `CONNECTION_IN_USE` 다(ADR-029 결정 12 로 덧붙임). 쓰는 연결은 지금 버전이 쓰는 연결이다(사람의 결정, 아래 AR-19 의 Q6). 정의 하나의 규칙의 글은 합쳐서 65,536자까지다(구현의 상한, 위 R5). SQL 정의의 API 는 P2-08 이다 | [ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 5·7, [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 7, [ADR-029](ADR/ADR-029-connection-admin-api.md) |
| R9 medium 7 건 「파서 규칙으로 모두 막는다」 | 조회 경로의 한 호출이 쓰기를 커밋하거나 부수 효과를 남기는 BACKLOG 의 medium 7 건을 SQL 검사기의 규칙으로 막는다. 검사는 저장할 때와 모든 실행 전에 한다. Phase 1 의 고정 시험은 실행기 수준의 증거로 남긴다. 고르지 않은 것: 저장할 때만 검사, 또는 기록만(둘 다 Phase 2 의 통과 기준 「DML·DDL·다중문 거부」를 채우지 못한다) | 일부 구현 (P2-04 (927352a (2026-12-23)), P2-05 (57ab428 (2026-12-24))): 검사기가 일곱 행의 SQL 원문을 모두 거부한다(`MediumWritePathsCorpusTest`, [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 「결과」). 기록은 P2-03 (dd24487 (2026-12-19))이다. P2-05 가 조회 유스케이스에서 모든 실행 전에 검사하게 했고, 일곱 행을 닫았다: 여섯 행은 MariaDB·PostgreSQL·Oracle 의 통합 시험이 부수 효과가 없음을 보았고, P112C-1 은 복호화와 풀에 닿지 않고 거부되는 것을 단위 시험으로만 보았다(R11. SQL Server 에 부수 효과가 없다는 것은 여기서 따라 나오는 추론이고 이 경로를 서버로 보지 않았다). 두 번째 코드 리뷰는 P112C-1 의 구분자 없는 문장이 `DIV`, `LIMIT` 같은 낱말 뒤에 있으면 검사기가 받는 것을, 세 번째는 숫자에 붙어 있으면(`1.5EDELETE`) 받는 것을 찾았다. SQL Server 에서 T-SQL 의 SELECT 하나에 있는 낱말과 모양만 받고(ADR-036 결정 12) 네 DB 모두 숫자에 붙은 낱말을 거부해서(결정 10) 닫았다. 그 글들이 SQL Server 에서 실제로 둘째 문장을 실행한다는 것은 한 번 보았다(AR-18). Phase 1 의 고정 시험은 실행기 수준에 남겼다. 저장할 때는 P2-06b (b6cd4f6 (2026-12-26))가 만들기와 고치기마다 같은 검사기로 본다. 저장된 정의를 읽을 때는 다시 검사하지 않는다: 실행 전에 검사하기 때문이다([ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 8·10) | [BACKLOG.md](BACKLOG.md) P112B-1, P112B-10, P112B-11, P112B-12, P112C-1, P112C-11, P112C-12, [ADR-004](ADR/ADR-004-select-only-defense.md) |
| R10 SELECT 안의 부수 효과 함수 「DB 별 금지 목록을 둔다」 | 금지 예: PostgreSQL `pg_read_file`·`nextval`·`dblink`, Oracle `UTL_*`·`DBMS_*`, SQL Server `OPENROWSET`·`xp_*`, MariaDB `LOAD_FILE`·`SLEEP`. 사용자 정의 함수는 남는 위험으로 적는다. 고르지 않은 것: 기록만, 또는 허용 목록(DW 쿼리를 많이 거부함) | 구현됨 (P2-04 (927352a (2026-12-23)), P2-05 (57ab428 (2026-12-24))): DB 별 금지 함수 목록과 이유 `FORBIDDEN_FUNCTION`([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 6, `ForbiddenFunctionCorpusTest`). 사용자 정의 함수는 ADR-036 「결과」의 남는 위험이다. 기록은 P2-03 (dd24487 (2026-12-19))이다. P2-05 가 조회 경로에 연결하고, 목록을 늘리고(PostgreSQL 74, Oracle 11, SQL Server 8, MariaDB 14 항목), PostgreSQL 의 목록을 실제 서버의 `pg_proc` 와 대조했다. PostgreSQL 이 함수를 열 표기(`x.f`, `(식).f`)로도 부르는 것을 첫 코드 리뷰가 찾아, 점 뒤의 이름도 목록과 맞춘다(목록에 맞는 이름의 진짜 열을 한정해서 쓰면 거부된다). P112C-2·P112C-3 은 닫았고 P112B-4·P112B-6 은 사용자 정의 함수 등으로 좁혀 열어 두었다. 파서가 구문 트리에서 빠뜨리는 `이름(` 꼴의 호출, 시퀀스의 다음 값, Oracle 의 괄호 없는 패키지 호출(`dbms_random.value`)은 토큰에서 찾는다. 나머지 세 목록의 대조는 P205-2 다 | [BACKLOG.md](BACKLOG.md) P112B-4, P112B-6, P112C-2, P112C-3 |
| R11 SQL Server 「AR-3 을 유지한다(실제 서버 시험 없음)」 | 「값으로만 바인딩」은 JDBC 기록 프록시 시험으로 증명하고, 4개 DB 기준에서 SQL Server 만 부분 충족으로 적는다(Phase 1 의 A1 과 같다). 고르지 않은 것: 원격 Docker 와 CI 에 SQL Server 컨테이너 시험을 넣는다(이미지의 사용권 동의가 필요하고, 컨테이너가 크며, 통합 게이트 시간이 한도에 가깝다. 중간 규모 태스크가 하나 더 든다) | 기록됨 (P2-03 (dd24487 (2026-12-19))). 기록 프록시 시험은 P2-07b, 부분 충족의 기록은 P2-11 이다. 이 결정은 그대로다: 저장소와 CI 에 SQL Server 의 통합 시험은 없다. 다만 2026-12-24 에 사람이 「임시로 띄워 확인 (권장)」을 골라 SQL Server 2022 에서 한 번만 확인했다(P2-05 (57ab428 (2026-12-24)), 아래 AR-18 의 세 번째 코드 리뷰 뒤의 결정) | 위 AR-3 「Oracle만, MSSQL은 테스트 생략」, 위 AR-14 A1, [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 2 태스크」 |
| R12 B-1 진단 「제품 코드가 예외 연쇄의 구조를 남긴다」 | 원인마다 클래스·SQLState·벤더 코드를 깊이 8 까지 남기고 메시지는 남기지 않는다. 로그와 예외에만 두고 HTTP 응답에는 넣지 않는다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 기록됨 (P2-03 (dd24487 (2026-12-19))). 구현은 P2-09 다. P108C-3 은 열린 채다 | 위 AR-15 B-1, [BACKLOG.md](BACKLOG.md) P108C-3 |
| R13 SQL 오류 노출 「관리자의 시험 실행 응답에만」 | 정리한 DB 오류 글을 보인다(500자, 제어 문자 제거). 데이터 API, 로그, 이력에는 넣지 않는다. 고르지 않은 것: 코드와 고정 문구만(안전하지만 SQL 작성자가 원인을 못 봄) | 기록됨 (P2-03 (dd24487 (2026-12-19))). 구현은 P2-09 다 | [BACKLOG.md](BACKLOG.md) P112A-4, P112B-17 |
| R14 SQL Editor 「편집기 화면은 Phase 6(데스크톱 UI)로 미룬다」 | Phase 2 는 편집기가 쓸 런타임 API 만 만든다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 기록됨 (P2-03 (dd24487 (2026-12-19))). 편집기 화면은 Phase 6 이다 | [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」 |
| R15 Query History 「메타데이터만 남긴다」 | 정의·버전, 연결, 시각, 걸린 시간, 행 수, 상태, SQLState 를 남긴다. SQL 원문과 파라미터 값은 남기지 않는다. 최신 10,000 행을 보존한다. 고르지 않은 것: 다른 선택지는 요약에 없었다 | 기록됨 (P2-03 (dd24487 (2026-12-19))). 구현은 P2-10 이다 | [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 2 태스크」 |

- Queen 의 기록 — 배경: Planner 가 Phase 2 계획의 초안(태스크 분할, 새 ADR, 질문 R0–R15)을 썼고, Queen 이 그 근거를 저장소의 원문(ADR-004 의 JSqlParser, ERD 의 Phase 2 이력 표, 명세 7절, 위 AR-8 Q1, AR-3)과 대조한 뒤 요약해 물었다.
- Queen 의 정함(설계 방향이 아니다): [ADR-037](ADR/ADR-037-named-parameters-and-binding.md)은 P2-03 에서 렉서와 변환 부분만 썼다. R4·R5·R11 의 값과 바인딩 부분은 P2-07 이 더한다(그 가운데 데이터 형식과 검증 규칙은 P2-06a 의 [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md)이, 부를 때 준 값의 검사는 P2-07a 의 [ADR-040](ADR/ADR-040-parameter-values-and-binding.md)이 됐다. 바인딩은 P2-07b 가 ADR-040 에 더한다). 렉서의 세부 규칙(DB 종류마다 숨기는 곳, 발견 사항의 모델, IN 목록 판정, 변환의 거부)은 사람에게 보인 권장안에 없던 구현 세부이고 ADR-037 이 그렇게 적는다. 서버의 기본 따옴표 모드를 가정하는 위험은 새 BACKLOG 행 없이 ADR-037 「결과」에 적고 P2-04 의 계획에서 다시 본다(열린 항목은 119 그대로다). P2-04 의 계획에서 사람은 그것을 P2-05 로 미뤘다(아래 AR-17 Q1).
- 질문의 요약과 답은 팩토리 보고서(저장소 밖)에 있다.

### AR-17 P2-04 의 사람 결정 (2026-12-20, 2026-12-23)

P2-04(SQL 검사기)의 계획(Q1·Q2), 첫 코드 리뷰 뒤(Q3), 세 번째 코드 리뷰 뒤(2026-12-23)의 물음에 대한 답이다. Queen 이 물었다. 결정 칸의 인용 부호 안은 물음의 문장과 사람이 고른 답의 글자 그대로이고(물음 앞뒤의 설명은 옮기지 않았다), 「뜻」은 Queen 의 기록이다. 2026-12-23 의 행은 물음의 요지만 적고(인용 부호 밖), 답과 선택지는 글자 그대로다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 「서버의 세션 따옴표 모드를 P2-04 에서 고정할까요?」: 「P2-05 로 미룸 (권장)」 | P2-04 는 MariaDB 의 `sql_mode`, PostgreSQL 의 `standard_conforming_strings`, SQL Server 의 `QUOTED_IDENTIFIER` 를 고정하지 않는다. 렉서와 SQL 검사기는 서버의 기본값을 가정한다. 고정할지는 P2-05 의 계획에서 다시 본다 | 기록됨 (P2-04 (927352a (2026-12-23))). P2-05 에서 사람이 「조회마다 고정 (권장)」으로 정했다(아래 AR-18) | [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 7, [ADR-037](ADR/ADR-037-named-parameters-and-binding.md) 「결과」 |
| Q2 「SQL 끝의 세미콜론(예: 'SELECT 1;')을 어떻게 할까요?」: 「거부 (권장)」 | 끝의 `;` 하나도 `MULTIPLE_STATEMENTS` 로 거부한다. 실행하는 SQL 은 원문이고, Oracle 의 JDBC 드라이버는 끝의 `;` 를 거부한다 | 구현됨 (P2-04 (927352a (2026-12-23))) | [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 8 |
| Q3 「고치는 방식이 계획(원문을 그대로 JSqlParser 에 넣음)과 달라지므로 여쭙니다. 어떻게 고칠까요?」: 「렉서로 정규화 (권장)」 | P2-04 의 첫 코드 리뷰(보안)가 우회를 찾았다: JSqlParser 가 주석·문자열의 경계를 DB 와 다르게 읽어서 DB 가 실행하는 코드가 검사에서 빠진다. Queen 이 그 가운데 7 건을 재현한 뒤 물었다. JSqlParser 에는 원문 대신 P2-03 렉서의 경계로 만든 파서용 글을 준다(DB 의 주석은 공백, 문자열은 중립 자리표, PostgreSQL 의 `U&"…"` 는 거부). JSqlParser 는 DB 가 코드로 보는 것만 본다. 실행하는 SQL 은 원문이다. ADR-036 을 고친다. 고르지 않은 것: 「경계 대조 후 거부」, 「정규화 + 대조 둘 다」, 「다시 계획」 | 구현됨 (P2-04 (927352a (2026-12-23))) | [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10 |
| 세 번째 코드 리뷰 뒤(2026-12-23), 보안 리뷰를 세 번 거친 뒤 어떻게 이어 갈지(물음의 요지): 「개발 계속 (권장)」 | P2-04 의 세 번째 코드 리뷰(보안)도 우회를 찾았다: PostgreSQL 의 `ts_stat`·`ts_rewrite` 는 인자의 SQL 글을 실행하고(F1), JSqlParser 는 PostgreSQL 의 `#`·`@` 와 Oracle·SQL Server 이름 안의 서식 문자를 이름의 글자로 읽는다(F2, F3). 보안 리뷰가 세 번 거듭 통과하지 못한 뒤 Queen 이 물었다. 같은 계획으로 개발을 이어 가 네 번째 개발에서 F1–F3 와 리뷰 B 의 low 를 고친다(아래 Queen 의 정함 D-C4-1·D-C4-2). 고르지 않은 것: 「다시 계획」, 「P2-04 보류」 | 구현됨 (P2-04 (927352a (2026-12-23))) | [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 6·10, 「근거」 |

- R1·R9·R10 과 Q3 의 규칙과 목록의 세부(규칙의 순서, 파서의 제한 시간과 스레드 상한, 구조 규칙, 금지 함수 목록, 파서용 글을 만드는 규칙과 경계 검사)는 사람에게 보인 권장안에 없던 구현 세부이고, ADR-036 이 P2-04 에서 정한 것으로 적는다.
- Queen 의 정함(설계 방향이 아니다, 2026-12-20, Q3 과 R9·R10 안의 구현 세부): MariaDB 와 SQL Server 에서 이름의 한 부분에 ASCII 밖의 글자가 든 함수 호출은 `FORBIDDEN_FUNCTION` 으로 거부한다. 두 서버는 악센트를 가리지 않는 정렬 규칙으로 이름을 찾을 수 있기 때문이다(실제 서버로는 확인하지 않았다). PostgreSQL 의 금지 목록에 옛 버전의 이름 다섯(`pg_start_backup`, `pg_stop_backup`, `pg_switch_xlog`, `pg_wal_replay_*`, `pg_xlog_replay_*`)을 더한다. 첫 코드 리뷰의 Oracle `q'['] … q'[']'` 줄 셋(`Q'`, `nq'` 꼴 포함)은 Oracle 의 첫 닫는 글자 규칙으로 문자열 하나이므로 ACCEPT 로 둔다. [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 6 과 「결과」가 그렇게 적는다.
- Queen 의 정함(설계 방향이 아니다, 2026-12-23, P2-04 의 두 번째 코드 리뷰 뒤, Q3 「렉서로 정규화」 안의 구현 세부): 렉서는 DB 마다 그 DB 가 주석으로 보는 것과 같아야 한다. D-C3-1 — MariaDB·Oracle·SQL Server 에서 줄 주석(`--`, MariaDB 의 `#`) 안의 홀로 선 CR(바로 뒤가 LF 가 아닌 CR), VT, FF, NEL, LS, PS, NUL 은 렉서 오류(`AMBIGUOUS_COMMENT_END`)이고 검사기는 `LEXICAL_ERROR` 로 거부한다(이유 코드는 열넷 그대로, CRLF 는 보통의 줄 끝). NUL 은 같은 날 D-C3-1 에 더했다(여는 `--`·`#` 바로 뒤의 NUL 도): MariaDB 의 줄 주석 고리(`sql_lex.cc`)는 NUL 에서도 끝나지만 렉서는 주석의 글로 읽었고, SQL Server·Oracle 은 모른다. PostgreSQL 은 확인한 규칙(`\n` 이나 `\r` 에서 끝남) 그대로다. D-C3-2 — MariaDB 의 `--` 는 뒤가 입력 끝, U+0000–U+0020, U+007F 일 때만 주석이고, 그 밖에는 코드로 남아 `LEXICAL_ERROR` 로 거부된다. 두 선택 모두 닫힌 쪽으로 실패하므로 서버로 확인하지 않았다. 서버의 소스로 확인한 규칙(PostgreSQL `scan.l`, MariaDB `sql_lex.cc`)과 닫힌 쪽의 가정(SQL Server, Oracle)은 [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10 이 적는다.
- Queen 의 정함(설계 방향이 아니다, 2026-12-23, P2-04 의 세 번째 코드 리뷰 뒤, 사람의 「개발 계속 (권장)」 아래에서 Q3 「렉서로 정규화」와 R10 안의 구현 세부): D-C4-1 — 파싱 뒤, 보호 구간 밖에서 JSqlParser 가 이름으로 읽은 토큰은 그 DB 가 따옴표 없는 이름에 받는 글자만 담아야 하고, 아니면 `LEXICAL_ERROR` 로 거부한다. POSTGRESQL 과 MARIADB 는 ASCII 글자·숫자, `_`, `$`, U+0080 이상의 모든 글자, ORACLE 은 ASCII 글자·숫자, `_`, `$`, `#` 와 ASCII 밖에서 글자·숫자인 글자, MSSQL 은 ORACLE 의 집합에 `@` 를 더한 것이다(F2, F3). D-C4-2 — 같은 규칙의 첫 글자 쪽: POSTGRESQL·ORACLE·MSSQL 에서 이름 토큰은 ASCII 숫자로 시작하지 않아야 하고, MARIADB 에서는 `<숫자들>[eE]<숫자>` 로 시작하지 않아야 하며, MSSQL 에서는 `$` 로 시작하지 않아야 한다. 네 번째 개발이 SQL Server 의 `SELECT 1DELETE FROM t` 와 `SELECT 1SHUTDOWN` 이 ACCEPT 임을 찾았기 때문이다(SQL Server 는 `1` 과 `DELETE …` 로 나눠 읽는다). 두 정함 모두 이유 코드는 열넷 그대로이고 닫힌 쪽으로 실패하므로 서버로 확인하지 않았다. F1 — PostgreSQL 의 금지 목록에 SQL 글을 실행하는 `ts_stat`, `ts_rewrite` 와 같은 부류의 contrib 함수 `crosstab*`, `connectby`, `xpath_table` 을 더한다(찾은 방법은 실제 서버의 `pg_proc` 가 아니라 PostgreSQL 의 소스와 contrib 모듈이다). 새 잘못된 거부(Oracle 의 DB 링크, PostgreSQL 에서 이름에 붙여 쓴 `#`·`@` 연산자 등)는 받아들였다. [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 6·10 과 「결과」가 그렇게 적는다.
- 질문의 요약은 저장소 밖의 태스크 기록에 있다.

### AR-18 P2-05 의 사람 결정 (2026-12-23, 2026-12-24)

P2-05(SQL 검사기를 조회 경로에 연결)의 계획에서 Queen 이 물은 하나에 대한 답이다. 물음은 요지만 적고, 답과 선택지의 인용 부호 안은 글자 그대로다. 「뜻」은 Queen 의 기록이다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| 세션 따옴표 모드(물음의 요지: DB 서버의 따옴표 설정(PostgreSQL 의 `standard_conforming_strings`, MariaDB 의 `sql_mode`)이 검사기가 가정하는 기본값과 다를 때 어떻게 할까. AR-17 Q1 이 P2-05 로 미룬 것이다): 「조회마다 고정 (권장)」 | 조회 경로가 조회마다 사용자 SQL 앞에서 PostgreSQL 의 `standard_conforming_strings` 를 켜고, MariaDB 의 세션 `sql_mode` 에서 따옴표를 바꾸는 모드(묶음 모드 포함)만 뺀다. 실패하면 조회 실패다. SQL Server 의 `QUOTED_IDENTIFIER` 는 기록만 하고, Oracle 에는 해당 모드가 없다. 치르는 값은 두 DB 에서 조회마다 왕복 하나이고, 모드를 일부러 바꾼 서버에서는 `"열"` 이 문자열로 읽히는 등 결과가 조용히 달라질 수 있다. 고르지 않은 것: 「확인하고 거부」(모드가 다르면 조회를 거부한다), 「기록만」(우회가 남는다) | 구현됨 (P2-05 (57ab428 (2026-12-24))). 통합 시험이 고정을 뺀 대조에서 우회가 일어나고 고정하면 글로 읽힌다는 것을 PostgreSQL 과 MariaDB 에서 본다 | [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 7, [ADR-032](ADR/ADR-032-read-only-query-path.md) 결정 12, [ADR-037](ADR/ADR-037-named-parameters-and-binding.md) 「결과」 |

- 연결 자체(검사를 모든 실행 전에 하고, medium 7 건을 파서 규칙으로 막고, Phase 1 의 고정 시험을 실행기 수준의 증거로 남기는 것)는 앞선 사람의 결정 R9 이고, 금지 함수 목록은 R10, SQL Server 의 실제 서버 시험이 없는 것은 R11 이다(위 AR-16). 새로 묻지 않았다.
- 사람의 결정(2026-12-24, P2-05 의 세 번째 코드 리뷰 뒤. 보안 리뷰가 세 번 거듭 통과하지 못해 Queen 이 물었다. 물음은 요지만, 답은 글자 그대로 적는다):
  - 어떻게 이어 갈까: 「고치고 계속 (권장)」. 네 번째 회차에서 지적을 모두 고치고 전체 시험과 새 리뷰를 한다. 심각한 지적이 또 나오면 멈추고 다시 묻는다.
  - SQL Server 를 실제 서버에서 볼까: 「임시로 띄워 확인 (권장)」. Microsoft 의 이미지(Developer 에디션)를 임시 컨테이너로 띄워 보고, 확인이 끝나면 지운다. 사람은 이 확인을 위한 Microsoft 의 사용권에 동의했다. R11 을 한 번의 확인에 한해 달리한 것이고, 저장소나 CI 의 SQL Server 통합 시험은 포함하지 않는다. 결과: 두 번째와 세 번째 리뷰가 추론한 SQL Server 의 우회는 시험한 꼴에서 모두 사실이었고 지금은 거부된다. 본 것과 보지 않은 것은 [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 11 의 끝에 있다.
- 사람의 결정(2026-12-24, P2-05 가 끝난 뒤. 물음은 요지만, 답은 글자 그대로 적는다):
  - SQL Server 를 실제 서버에서 보는 시험을 저장소에 늘 둘까: 「넣지 않기」. R11 은 그대로다. SQL Server 는 단위 시험과 한 번의 확인(위)에 기댄다.
  - 금지 함수를 막는 목록을 허용 목록으로 바꿀까: 「금지 목록 유지 (권장)」. R10 은 그대로다. Oracle·MariaDB·SQL Server 의 목록을 서버의 카탈로그와 견주는 일(BACKLOG P205-2)은 나중에 한다.
- Queen 의 정함(사람의 결정이 아니다, 2026-12-23, 구현 세부): 검사는 `ConnectionCatalog.openPoolForQuery` 안에서 행 검사 뒤, 복호화 앞에 하고 버전이 바뀐 다시 하기에서도 한다. 거부는 분류 `SQL_REJECTED` 하나와 이유 코드 열넷이고 HTTP 400 에 대응한다. ArchUnit R13 을 더한다. P2-04 의 네 번째 코드 리뷰가 남긴 C4A-1–C4A-4 를 연결 전에 고친다.
- Queen 의 정함(사람의 결정이 아니다, 2026-12-24, R10 안의 구현 세부, 모두 닫힌 쪽): D-P205-1 — Oracle 의 금지 목록에 `bfilename` 을 더한다(서버 파일을 읽는 함수는 다른 세 DB 의 목록에 이미 있다). D-P205-2 — PostgreSQL 의 목록에 `setseed`, `set_limit`, `bt_index_parent_check` 를 둔다. Oracle·MariaDB·SQL Server 의 목록을 서버의 카탈로그와 견주는 일은 이번 범위 밖의 후속으로 남긴다(BACKLOG P205-2).
- Queen 의 정함(사람의 결정이 아니다, 2026-12-24, P2-05 의 첫 코드 리뷰 뒤, R9·R10 안의 구현 세부, 모두 닫힌 쪽): 리뷰는 PostgreSQL 의 열 표기로 금지 함수를 부르는 우회를 찾았고, Queen 이 `postgres:16` 에서 확인한 뒤 개발로 되돌렸다. D-P205-3 — PostgreSQL 에서 한정한 열의 마지막 이름과 필드 접근의 이름이 목록에 맞으면 거부하고, 한정하지 않은 열은 받는다. D-P205-4 — 실행기는 SQL 을 검사한 DB 종류의 풀에서만 연결을 빌린다. D-P205-5 — ArchUnit R13 이 `HikariConnectionPools.getConnection` 도 보고, JDBC 드라이버의 로거를 SQL 을 남기지 않는 수준으로 고정한다. D-P205-6 — 파서가 읽은 토큰에서 목록의 이름 바로 뒤에 `(` 가 오면 네 DB 모두 거부한다([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 2, 6, 9).
- Queen 의 정함(사람의 결정이 아니다, 2026-12-24, P2-05 의 두 번째 코드 리뷰 뒤, R9·R10·R11 안의 구현 세부, 모두 닫힌 쪽): 리뷰는 SQL Server 에서 구분자 없는 둘째 문장이 JSqlParser 만 연산자로 읽는 낱말 뒤에 숨는 우회를 찾았다. 검사기가 받는 것은 Queen 이 다시 확인했고, 서버가 실행한다는 것은 그때 문서에서 추론했다(그 뒤 한 번 보았다, 위). D-P205-7 — SQL Server 에서는 T-SQL 예약어를 SELECT 하나에 필요한 것만 그 자리에서 받고, 연산자와 절은 T-SQL 에 있는 것만 받는다(막는 목록이 아니라 허용 목록). D-P205-8 — 파서가 빠뜨리는 시퀀스의 다음 값을 토큰에서 찾는다. 네 DB 에서 `FOR` 가 붙은 꼴, Oracle 에서는 점으로 이은 `nextval` 이고, 홀로 선 이름 `nextval` 은 받는다. D-P205-9 — 금지 목록에 여섯을 더한다(MariaDB 하나, Oracle 셋, PostgreSQL 둘. 하는 일은 일반 지식이고 관찰하지 않았다). D-P205-10 — MariaDB 에서 이어진 네 낱말 `LOCK IN SHARE MODE` 는 파서가 식으로 읽어도 잠금 절로 거부한다(`mariadb:12.3` 에서 잠금을 한 번 보았고 시험은 단위 시험만이다). D-P205-11 — Oracle 에서는 파서가 빠뜨리는 괄호 없는 패키지 호출(`dbms_random.value`)도 토큰에서 찾는다. 점으로 이은 이름의 어느 부분이든 `dbms_`·`utl_` 로 시작하면 거부하므로 그런 표나 스키마의 이름도 걸린다. 정할 때는 서버로 보지 않았고, 그 뒤 Oracle 23ai 가 그 두 글을 거부하는 것을 한 번 보았다([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 2, 6, 12).
- Queen 의 정함(사람의 결정이 아니다, 2026-12-24, P2-05 의 세 번째 코드 리뷰 뒤, 위 두 결정과 R9·R10·R11 안의 구현 세부, 모두 닫힌 쪽): D-P205-12 — 숫자에 빈틈없이 붙은 낱말이나 이름은 네 DB 모두 `LEXICAL_ERROR` 다. 붙여 쓴 별칭(`1.5a`)과 Oracle 의 접미사(`1.5f`)도 거부된다. D-P205-13 — 파서가 `SELECT` 로 읽은 낱말의 글이 `SELECT` 가 아니면(`SEL`) 네 DB 모두 `NOT_SELECT` 다. D-P205-14 — 그 리뷰의 나머지 지적도 함께 고치고, 자동으로 만든 글을 서버와 견주는 확인은 저장소 밖의 한 번으로 둔다. D-P205-15 — MariaDB 에서는 낱말 바로 뒤의 `.5` 도 `LEXICAL_ERROR` 다([ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 2, 10, 11, 12).
- 질문의 요약은 저장소 밖의 태스크 기록에 있다.

### AR-19 P2-06 의 사람 결정 (2026-12-24–2026-12-26)

P2-06(SQL 정의의 저장)의 계획에서 Queen 이 물은 셋(Q1–Q3, 2026-12-24), P2-06a 의 개발 중에 물은 하나(Q4, 2026-12-25), P2-06a 의 코드 리뷰 뒤 첫 정의를 저장하기 전에 물은 하나(Q5, 2026-12-25), P2-06b 의 코드 리뷰 뒤에 물은 둘(Q6, 2026-12-25, Q7, 2026-12-26)에 대한 답이다. 물음은 요지만 적고, 답의 인용 부호 안은 글자 그대로다. 「뜻」은 Queen 의 기록이다.

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q1 SQL 정의를 지우면 그 버전들은 어떻게 할까(R7·R8 은 말하지 않는다): 「이력도 함께 삭제 (권장)」 | 정의를 지우면 그 정의의 모든 버전이 함께 없어지고, 정의의 코드는 다시 쓸 수 있다. 연결을 지우는 것과 같은 방식이다. 되돌리는 길은 Metadata 파일의 백업뿐이다. 고르지 않은 안: 지우지 않고 끄기만 하기, 지운 표시를 하고 버전을 남기기 | 구현됨 (P2-06b (b6cd4f6 (2026-12-26))): 저장소와 유스케이스. API 는 P2-08 이다 | 위 AR-16 의 R7·R8, [ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 6 |
| Q2 SQL 정의가 쓰는 연결의 DB 종류를 바꿀 수 있을까(지금은 바꿀 수 있고, 저장한 SQL 은 예전 종류의 규칙으로 검사한 것이다): 「바꾸지 못하게 (권장)」 | 쓰이는 연결의 종류를 바꾸는 요청은 409 `CONNECTION_IN_USE` 로 거부한다. 연결의 다른 값은 그대로 바꿀 수 있다. 다른 종류로 옮기려면 연결을 새로 만들고 정의를 옮긴다. Phase 1 의 연결 수정 API 가 이 한 경우에 달라진다. 고르지 않은 안: 허용하고 실행 전의 검사에만 맡기기, 모든 정의가 새 검사를 지날 때만 허용하기 | 구현됨 (P2-06b (b6cd4f6 (2026-12-26))): 연결 수정 API 의 409 와 데이터베이스의 트리거 | [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 12, [ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 7 |
| Q3 목록 파라미터(`IN (:ids)`)가 선택이거나 기본값을 가질 수 있을까(R4 는 빠진 값을 기본값이나 NULL 로 보고, R3 은 빈 목록과 NULL 원소를 오류로 본다): 「항상 필수로 (권장)」 | 목록 파라미터는 늘 필수이고 기본값이 없다. 정의를 저장할 때 선택이거나 기본값이 있는 목록 파라미터를 거부한다. 나중에 느슨하게 바꿀 수 있다. 고르지 않은 안: 기본 목록만 허용하기, 선택을 허용하고 NULL 로 보기(`IN` 과 `NOT IN` 이 조용히 행을 돌려주지 않는다) | 일부 구현 (P2-06a (361b21b (2026-12-25))): domain 의 `SqlParameterDefinition` 이 거부한다. 저장은 P2-06b (b6cd4f6 (2026-12-26))다 | 위 AR-16 의 R3·R4, [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 8 |
| Q4 검증 규칙의 정규식(R5)을 무엇으로 돌릴까(2026-12-25): 「작은 검사기를 직접 만들기 (권장)」 | 흔한 문법(글자의 집합, 되풀이, 갈래, 묶음)만 받는 자체 검사기를 domain 에 둔다. 모든 규칙이 정해진 걸음 안에 반드시 끝나고, 앞뒤 보기와 역참조는 저장할 때 거부한다. 새 라이브러리가 없고, 받는 문법은 나중에 넓힐 수 있고, 답은 자바의 정규식과 견준다. 물은 까닭은 잰 것이다: 계획은 `java.util.regex` 가 읽는 글자의 수에 상한을 두는 것이었는데, `(\|)` 를 26 번 거듭한 것 뒤에 `x` 를 쓴 패턴은 빈 입력에서 글자를 하나도 읽지 않고 0.8 초를 쓰고 `(\|)` 하나마다 두 배가 된다(200 자에는 66 번이 들어간다). `(?:){1000000000}` 도 글자를 읽지 않고 1.3 초를 썼다. 그래서 계획의 방법으로는 끝남을 약속할 수 없었다. 고르지 않은 안: 「계획대로 자바 정규식 쓰기」(이상한 모양이 문서에 적은 한계로 남는다), 「RE2/J 라이브러리 쓰기」(새 의존성이 생긴다) | 일부 구현 (P2-06a (361b21b (2026-12-25))): domain 의 `BoundedPattern` 과 그것을 쓰는 `ValidationRule`. 저장은 P2-06b (b6cd4f6 (2026-12-26)), 부를 때 준 값에 대는 것은 P2-07a (커밋 전)다 | 위 AR-16 의 R5, [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 4–6 |
| Q5 필수인 파라미터가 기본값을 가질 수 있을까(R4 는 빠진 값에 기본값을 먼저 쓴다고만 적었고, P2-06a 는 가질 수 있다고 읽었다)(2026-12-25): 「허용하기 (권장)」 | 필수인 파라미터도 기본값을 가질 수 있다. 부를 때 값을 빼면 기본값을 쓰고, 명시적 null 은 거부한다. 목록 파라미터는 그대로 기본값이 없다(Q3). 물은 까닭: 받는 쪽의 규칙이라 정의가 저장된 뒤에 좁히면 저장된 정의가 깨진다. 고르지 않은 안: 「막기」(필수인 파라미터는 부를 때마다 보내야 하고, 기본값은 선택인 파라미터만 가질 수 있다) | 일부 구현 (P2-06a (361b21b (2026-12-25))): domain 의 `SqlParameterDefinition` 이 받는다. 저장은 P2-06b (b6cd4f6 (2026-12-26)), 빠진 값과 명시적 null 의 처리는 P2-07a (커밋 전)다 | 위 AR-16 의 R4, [ADR-038](ADR/ADR-038-sql-definition-domain-rules.md) 결정 8, [ADR-040](ADR/ADR-040-parameter-values-and-binding.md) 결정 4 |
| Q6 지난 버전만 쓰던 연결을 지울 수 있을까(R8 은 「SQL 정의가 쓰는 연결은 지울 수 없다」고만 적었고, P2-06b 는 지금 버전이 쓰는 연결로 읽었다)(2026-12-25): 「지울 수 있게 (권장)」 | 정의의 지금 버전이 쓰지 않는 연결은 지울 수 있다. 이력에는 그 연결의 ID 만 남는다. 물은 까닭: 지운 연결은 나중에 규칙을 좁혀도 돌아오지 않는다. 고르지 않은 안: 「이력에 있어도 막기」 | 구현됨 (P2-06b (b6cd4f6 (2026-12-26))): 연결 삭제 API 와 데이터베이스의 트리거 | 위 AR-16 의 R8, [ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 7, [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 12 |
| Q7 지난 버전만 쓰는 연결의 DB 종류를 바꿀 수 있을까(Q2 는 「SQL 정의가 쓰는 연결」이라고만 물었고, P2-06b 는 여기서도 지금 버전이 쓰는 연결로 읽었다. Q6 은 삭제만 물은 것이다)(2026-12-26): 「바꿀 수 있게 (권장)」 | 정의의 지금 버전이 쓰지 않는 연결은 DB 종류를 바꿀 수 있다. 그 뒤에 지난 버전은 검사받은 종류와 다른 종류의 연결을 가리킨다. 버전에는 검사한 종류가 따로 적혀 있다. 고르지 않은 안: 「바꾸지 못하게」 | 구현됨 (P2-06b (b6cd4f6 (2026-12-26))): 연결 수정 API 와 데이터베이스의 트리거. 코드는 이미 그랬고 P2-07a (커밋 전)가 답을 적었다 | 위 Q2·Q6, [ADR-039](ADR/ADR-039-sql-definition-storage.md) 결정 7, [ADR-029](ADR/ADR-029-connection-admin-api.md) 결정 12 |

- P2-06 은 둘로 나눈다(R0 이 허용한다. Queen 의 정함이고 사람의 결정이 아니다): P2-06a 는 P2-05 의 후속과 도메인 모델, P2-06b 는 Flyway V3, 저장소, 저장 유스케이스, 409 다. V3 은 병합한 뒤에 고칠 수 없으므로 그것을 처음 쓰는 코드와 함께 넣는다.

### AR-20 P2-07 의 사람 결정 (2026-12-27)

P2-07(파라미터 값의 검증과 바인딩)에서 Queen 이 물은 넷(Q8–Q11)에 대한 답이다. Q8–Q10 은 계획의 물음이고, Q11 은 계획이 아니라 P2-07a 의 둘째 코드 리뷰에서 나온 물음이다. 물음은 요지만 적고, 답과 고르지 않은 안의 인용 부호 안은 글자 그대로다. 「뜻」은 Queen 의 기록이다. Q8–Q10 의 답이 기댄 것은 MariaDB 12.3.4, PostgreSQL 16, Oracle 23ai Free 에서 한 번 해 본 것이고(되풀이하는 시험은 P2-07b), SQL Server 는 일반 지식이다(R11).

| 결정 | 뜻 | 상태 | 문서 |
|---|---|---|---|
| Q8 부를 때 준 값이 DB 가 담을 수 있는 것보다 정밀하면 어떻게 할까(보기로 든 것은 초의 소수가 일곱 자리인 시각과 자리수가 아주 많은 수다): 「오류로 알리기 (권장)」 | 부른 쪽은 파라미터의 이름이 있는 오류를 받는다. 초의 소수와 수의 자리수에서는 값이 말없이 바뀌지 않는다. 답은 이 둘에 대한 것이다. 묻지 않은 것은 표 아래에 적는다. 나중에 느슨하게 바꿀 수 있다. 물은 까닭: DB 와 드라이버는 이런 값을 오류 없이 자르거나 올린다. PostgreSQL 의 드라이버는 `23:59:59.9999999` 를 `24:00:00` 으로 올렸다. 고르지 않은 안: 「알아서 맞추기」(모든 호출이 되지만 값이 달라질 수 있다) | 일부 구현 (P2-07a (커밋 전)): `DatabaseValueLimits` 의 까닭 `NOT_SUPPORTED_BY_DATABASE`. 부르는 유스케이스는 P2-07b 다 | [ADR-040](ADR/ADR-040-parameter-values-and-binding.md) 결정 5, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「파라미터 값의 한계」 |
| Q9 Oracle 에서 BOOLEAN 파라미터를 무엇으로 보낼까(Oracle 23ai 전에는 그런 형식이 없다): 「1과 0으로 보내기 (권장)」 | 참은 1, 거짓은 0 이다. 흔한 `NUMBER(1)` 표시 열과 맞고, `SELECT :flag` 는 1 을 보인다. `'Y'`·`'N'` 같은 글의 열과는 맞지 않는다(해 보면 ORA-01722). 고르지 않은 안: 「참/거짓 그대로」, 「Oracle에서는 받지 않기」 | 계획 (P2-07b) | ADR-040 「P2-07b 가 더할 것」 |
| Q10 MariaDB 에서 TIMESTAMP 파라미터(오프셋이 있는 순간)를 어떻게 견줄까(Phase 2 계획의 초안은 「MariaDB 는 UTC 로 바꿔 바인딩한다고 문서화한다」였다. 그러면 한국 시간으로 도는 서버에서는 오류 없이 9 시간 어긋난다): 「서버 시간대로 바꾸기 (권장)」 | 서버가 그 순간을 먼저 자기 시간대로 바꾸고 그 값으로 견준다. 견줌이 맞고, 결과에 보이는 시각은 그대로다. 이런 파라미터가 있는 조회는 서버를 한 번 더 다녀온다. MariaDB 의 TIMESTAMP 가 담지 못하는 순간은 거부한다. 이 답이 그 문장을 대신한다. 고르지 않은 안: 「조회 전체를 UTC로」(견줌은 맞지만 TIMESTAMP 열과 `NOW()` 가 UTC 로 보인다), 「처음 계획대로 UTC로 보내기」 | 계획 (P2-07b) | ADR-040 「P2-07b 가 더할 것」 |
| Q11 JDBC 드라이버가 주석을 코드로 만드는 글을 검사기가 받은 일이 세 번 있었다. 이것을 어떻게 닫을까: 「주석을 빼고 보내기 (권장)」 | 저장한 SQL 은 그대로 두고, 보낼 때만 주석을 공백으로 바꾼다. 그러면 드라이버는 주석을 보지 못한다. 보인 뜻: 주석 때문에 거부되던 맞는 SQL 은 대부분 다시 받게 된다. 성능 힌트(`/*+ … */`)는 남긴다. 대신 DB 의 로그에서 주석을 볼 수 없고, 「다른 글자는 그대로 보낸다」는 설계 규칙([ADR-037](ADR/ADR-037-named-parameters-and-binding.md) 결정 9)이 바뀐다. 고르지 않은 안: 「검사 규칙만 더 정밀하게」(보내는 글은 원문 그대로다. 파라미터 뒤에 `-- ` 가 있는 맞는 Oracle SQL 일부는 계속 거부되고, 틈이 또 나올 수 있다) | 구현됨 (P2-07a (커밋 전)): 검사기가 돌려준 글(`SqlInspection.executableSql()`)만 실행한다. 저장하는 것은 원문이다 | [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13, ADR-037 결정 4·9, [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「주석과 힌트」 |

- Q8 에서 묻지 않은 것(계획과 Queen 의 정함이고 사람의 결정이 아니다. 사람에게 알린다): UTC 로 바꾸면 1–9999 년을 벗어나는 TIMESTAMP 의 거부(까닭은 Q8 과 같지만 물음에 없었다), Oracle 의 TIME 은 NULL 까지 거부, Oracle 이 NULL 로 읽는 빈 글은 거부하지 않음, 아주 이른 날짜는 보지 않음(값이 달라질 수 있다, BACKLOG P207A-2). [ADR-040](ADR/ADR-040-parameter-values-and-binding.md) 결정 5 와 「결과」에 있다.
- Q11 이 바꾼 것: R1(위 AR-16)의 「실행하는 SQL 은 원문이다」와, AR-17 의 Q2·Q3 의 뜻에 있는 같은 문장이다. 이제 실행하는 SQL 은 원문에서 주석만 공백으로 바꾼 글이다. 앞의 답은 그때의 기록이라 고쳐 쓰지 않는다. R1 의 나머지(JSqlParser 와 자체 렉서를 함께 쓴다)와 Q2(끝의 `;` 는 거부), Q3(파서는 렉서가 만든 글을 읽는다)은 그대로다. ADR-032 와 ADR-036 은 드라이버가 글을 바꾸지 않는다고 가정하고 원문을 보냈다. 그 가정은 틀렸고, 지금은 주석이 없는 글을 보내고 드라이버의 답을 확인한다.
- Q11 안에서 묻지 않은 것(Queen 의 정함이고 사람의 결정이 아니다. 사람에게 알린다): Oracle 에서 `SELECT` 바로 뒤의 줄 힌트 `--+` 는 말없이 빼지 않고 거부한다. 내용에 `--`, `/*`, `{`, `}` 가 있는 힌트를 거부한다. Oracle 에서는 `?` 마다 바로 뒤에 공백 하나를 둔다(드라이버가 번호를 붙일 때 어차피 넣는 공백이다). 넷째 회차의 코드 리뷰 뒤에 더한 둘(2026-12-28): 내용에 백슬래시나, 힌트 안에서 닫히지 않거나 서로 겹친 따옴표(`'`, `"`, `` ` ``)가 있는 힌트를 거부한다. PostgreSQL 에서 블록 주석을 빼면 줄 바꿈을 넘어 이어지는 두 문자열을 거부한다(DB 에는 구문 오류인 글이다).
- P2-07 은 둘로 나눈다(R0 이 허용한다. Queen 의 정함이고 사람의 결정이 아니다): P2-07a 는 P2-06b 의 후속, 검사한 글과 드라이버가 읽는 글을 같게 하기, 준 값의 검사다. P2-07b 는 바인딩과 네 DB 의 시험이다. P2-07a 에서는 값이 DB 에 가지 않는다.
- 사람의 결정(2027-01-01, 제품이 아니라 통합 시험의 환경에 대한 것이다): 이 저장소의 시험이 세는 샌드박스 컨테이너의 메모리 예산을 4 GiB 에서 12 GiB 로 P2-07a 안에서 올릴까: 「지금 12GiB로 올리기 (권장)」. 까닭: 데몬을 함께 쓰는 작업들의 공동 한도가 12 GiB 로 늘었는데 시험은 4 GiB 로 세어, 한도 안에 있는 다른 작업의 컨테이너가 통합 게이트를 막았다. 컨테이너 하나의 한도(2 GiB, CPU 2 개)와 기다리는 시간(3 분)은 그대로다([TEST_PLAN.md](TEST_PLAN.md) 「integration.sh」의 「메모리 예산」).
- Queen 의 정함(사람에게 알린다): 네 DB 모두에서 코드의 JDBC 이스케이프 `{…}` 를 거부한다. [ADR-036](ADR/ADR-036-sql-inspector-select-only-rules.md) 은 PostgreSQL 밖에서 `{fn NOW()}` 를 받았다. 닫힌 쪽이고, 이스케이프 없이 같은 SQL 을 쓸 수 있다(ADR-036 결정 13, 피하는 법은 「결과」).
