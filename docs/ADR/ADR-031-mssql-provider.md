# ADR-031 SQL Server Provider: 상수 URL 과 고정 속성, 해석하는 TLS 옵션 sslMode(기본 verify-full), SqlPassword 고정, 역슬래시 사용자 이름 거부, 통합 시험 없음

- 상태: 승인됨 (사람의 승인 2026-12-19, 아래 「근거」)
- 날짜: 2026-12-08
- 구현: 구현됨 (P1-11 (720bb64 (2026-12-08))). 드라이버는 Microsoft JDBC Driver for SQL Server `mssql-jdbc` 13.4.0.jre11 이다. 실행해 본 곳은 단위 시험뿐이다: macOS arm64 로컬과 CI(Linux, P1-11 코드의 실행 47959311733)에서 닫힌 루프백 포트의 실제 드라이버와 127.0.0.1 의 가짜 TDS 서버(`SqlServerWireTest`). 통합 시험은 없다(사람의 결정 2026-11-23 「Oracle만, MSSQL은 테스트 생략」). 이 Provider 로 실제 SQL Server 에 연결한 적은 없고 실제 TLS 핸드셰이크도 미검증이다(아래 「미검증」). P1-12a (c1d7884 (2026-12-08))이 TLS 순서를 trust < disable < verify-full < strict 로 바꿨고(결정 2, Q3), 풀 연결은 로그인 뒤 읽기 제한을 330 초로 올린다(결정 3, [ADR-027](ADR-027-database-provider.md) 결정 5). P1-12c (78eb16b (2026-12-11))이 늘 롤백하는 조회 경로(결정 6)와 연결 시험의 쓰기 권한 경고([ADR-033](ADR-033-connection-test-write-privilege-warning.md))를 더했다. 둘 다 단위 시험과 javap 만이고 실제 서버로는 미검증이다

## 맥락

- [ADR-027](ADR-027-database-provider.md)이 업무 DB Provider 의 틀(필드로 만든 URL, 옵션 허용 목록, 고정 속성, `Driver.connect`, 연결마다 읽기 전용 풀, 고정 메시지)을 정했고 MariaDB·PostgreSQL(P1-07)과 Oracle(P1-10, [ADR-030](ADR-030-oracle-provider.md))이 그 틀로 구현됐다. MSSQL 은 P1-11 이다. 사람의 결정(2026-11-23) 「Oracle만, MSSQL은 테스트 생략」에 따라 드라이버만 더하고 통합 시험은 만들지 않는다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-3).
- SQL Server 의 드라이버는 다른 셋과 모양이 다르다. 연결 대상은 URL 이 아니라 속성으로도 줄 수 있고 속성이 URL 의 값을 이긴다. TLS 는 `encrypt`(`true`·`false`·`strict`)와 `trustServerCertificate` 두 속성의 조합이고, 인증 방식(`authentication`)이 PRELOGIN 의 암호화 요구를 바꾼다. 사용자 이름의 `DOMAIN\user` 는 Windows 인증의 모양이다. 풀의 readOnly 가 서버에 무엇을 보내는지도 드라이버마다 다르다.
- 그래서 P1-11 도 드라이버의 사실을 코드보다 먼저 확인했다. run A 는 내려받은 JAR 를 `javap` 로 읽고 127.0.0.1 의 가짜 서버로 PRELOGIN·LOGIN7 을 관찰했고, run B 는 Provider 와 단위 시험을, run C 는 가짜 TDS 서버 시험(`SqlServerWireTest`)과 드라이버 로그 수집을, run D 는 앱 배선과 HTTP 시험을 했다(「근거」의 증거).
- P1-11 Planner 가 다섯 가지를 사람에게 물었다((a) 내려받기, (b) TLS, (c) 사용자 이름, (d)·(e) P1-10a 리뷰의 이미지 규칙). run A 가 `authentication=SqlPassword` 의 영향을 찾아 두 가지를 다시 물었다(Q-A1, Q-A2). SQL Server 의 읽기 전용 방식((f))은 묻지 않았다(결정 6).

## 결정

1. **상수 URL 과 속성으로 주는 연결 대상.** `SqlServerJdbcProvider.jdbcUrl` 은 언제나 상수 `jdbc:sqlserver://` 이다. 호스트, 포트, 데이터베이스는 고정 속성 `serverName`(= 검사한 `host`, IPv6 는 대괄호 없이), `portNumber`, `databaseName` 으로 준다. 드라이버의 `acceptsURL` 과 `connect` 는 맨 접두사를 받고, 속성이 URL 의 값을 이긴다(run A 의 관찰, 키는 대소문자를 가리지 않는다). URL 의 `;키=값` 문법은 만들지 않으므로 사용자 입력이 URL 에 들어가지 않는다. URL 의 `[::1]:1433` 모양은 드라이버가 잘못 읽지만 속성 `serverName=::1` 은 된다. 코드: `runtime/provider-mssql/src/main/java/com/queryhub/adapter/dbprovider/provider/mssql/SqlServerJdbcProvider.java`.
2. **TLS 모드는 Provider 가 해석하는 옵션 `sslMode` 다 (사람의 결정 (b) 「기본 verify-full (권장)」).** 허용 값은 `disable`, `trust`, `verify-full`, `strict` 이고 순서는 trust < disable < verify-full < strict(P1-12a (c1d7884 (2026-12-08))부터, P1-12 의 사람의 결정 Q3 「trust < disable로 변경 (권장)」, 2026-12-08, BACKLOG P111-1. P1-11 의 (b) 는 disable < trust < verify-full < strict 였다. trust 는 인증서를 확인하지 않아 disable 보다 약해질 수 있기 때문이다, 결정 4. 저장된 연결은 그대로다), 옵션이 없을 때의 값은 verify-full(드라이버 기본값 `encrypt=true` 와 같다)이다(`TLS_MODE_ORDER`, 허용 값의 유일한 출처). sslMode 는 `interpretedOptions()` 로 알려 드라이버 `Properties` 에 넣지 않고(ADR-030 결정 8 의 훅), `TLS_BY_MODE` 가 두 드라이버 속성으로 바꾼다:

   | `sslMode` | `encrypt` | `trustServerCertificate` |
   |---|---|---|
   | `disable` | `false` | `false` (사람의 결정 Q-A2 「드라이버 기본값(검증)」) |
   | `trust` | `true` | `true` |
   | 없음, `verify-full` | `true` | `false` |
   | `strict` | `strict` | `false` |

   허용되지 않은 값은 공통 코드가 옵션 이름으로 거부한다. `fixedProperties` 는 옵션 검사보다 먼저 불리므로 모르는 값에는 던지지 않고 기본값(verify-full)의 속성을 둔다. 신뢰 출처는 JDK 기본 신뢰 저장소다. `hostNameInCertificate`, `trustStore*`, `serverCertificate` 같은 드라이버 속성은 옵션으로 받지 않는다.
3. **고정 속성 (삽입 순서, 옵션보다 이긴다).** 이름은 모두 드라이버의 `SQLServerDriver{String,Int,Boolean,Object}Property` 상수의 `toString()` 이고 단위 시험이 리플렉션으로 확인한다. 값은 모드마다 글자 그대로 고정한다.
   - `serverName`, `portNumber`, `databaseName`(결정 1).
   - `loginTimeout` = connectTimeout(초, 올림), `socketTimeout` = connectTimeout(밀리초). 응답 없는 서버에서 연결 시험은 `TIMEOUT` 이다(가짜 서버, 1 초 제한에 약 1.0 초). 풀 연결도 이 속성으로 로그인하고, 로그인 뒤에 공통 코드가 `setNetworkTimeout` 으로 읽기 제한을 330 초로 올린다(mssql-jdbc 는 `TDSChannel.setNetworkTimeout` 에서 `Socket.setSoTimeout` 을 바꾼다, javap. P1-12a (c1d7884 (2026-12-08)), BACKLOG P107-5 완료, [ADR-027](ADR-027-database-provider.md) 결정 5). 실제 서버로는 시험하지 않았다.
   - `encrypt`, `trustServerCertificate`(결정 2).
   - `integratedSecurity=false`, `authenticationScheme=NativeAuthentication`: Windows 통합 인증과 Kerberos 를 쓰지 않는다.
   - `authentication=SqlPassword`(사람의 결정 Q-A1 「SqlPassword 유지」): SQL 로그인만 쓴다. 이 값 때문에 `SQLServerConnection.prelogin` 이 `encrypt` 와 상관없이 PRELOGIN 에서 암호화를 요구한다(ENCRYPT_ON). 그 결과는 결정 4 다.
   - `columnEncryptionSetting=Disabled`: Always Encrypted 를 끈다(키 저장소 제공자와 Azure Key Vault 경로에 닿지 않는다).
   - `applicationIntent=ReadWrite`, `multiSubnetFailover=false`, `connectRetryCount=0`(드라이버 기본값 1. 0 이면 모든 경우에 TCP 연결이 정확히 하나였다, run A), `applicationName=QueryHub`.
   - 확인 쿼리는 `SELECT 1` 이다. 연결 초기화 훅은 없다(결정 6).
4. **각 TLS 모드의 실제 동작 (`SqlServerWireTest` 의 관찰, mssql-jdbc 13.4.0.jre11).** 가짜 TDS 서버가 PRELOGIN 응답의 ENCRYPTION 값(ON, REQ, NOT_SUP, OFF)을 바꿔 가며 클라이언트가 보낸 바이트를 기록했다. 드라이버의 TDS.Channel 로그 줄(`SSL handshake will …`)로 고른 신뢰 관리자도 본다.

   | `sslMode` | 서버 ON·REQ | 서버 NOT_SUP·OFF |
   |---|---|---|
   | `strict` | (PRELOGIN 없이) 첫 바이트가 TLS ClientHello(`16 03`). TDS 패킷(0x12, 0x10)은 평문으로 나가지 않는다. `validate server certificate`. 서버의 TLS 경고에는 `TLS_FAILED` | 해당 없음 |
   | 없음, `verify-full` | PRELOGIN 에서 암호화 요구(ENCRYPTION=ON), 다음 패킷은 TLS ClientHello 를 담은 0x12 다. LOGIN7(0x10)은 TLS 전에 나가지 않는다. `validate server certificate` | PRELOGIN 뒤 LOGIN7 전에 포기한다. `UNREACHABLE`(08S01, 오류 코드 0, 원인 없음) |
   | `trust` | 같은 순서, 그러나 `trust any certificate` | LOGIN7 전에 포기, `UNREACHABLE` |
   | `disable` | **관찰한 길은 verify-full 과 같다:** PRELOGIN 에서 암호화를 요구하고 같은 확인하는 신뢰 관리자(`validate server certificate`)로 TLS 를 시작한다(인증서 거부는 관찰하지 않았다, 아래) | LOGIN7 전에 포기, `UNREACHABLE`. TLS 가 없는 서버에는 연결할 수 없다 |

   - 모든 모드에서 TLS 전에 비밀번호 바이트는 나가지 않았다. 시험은 날 것(UTF-8), UTF-16LE, TDS 난독화(니블 교환 뒤 XOR 0xA5)의 세 모양으로 센티넬 비밀번호를 찾는다.
   - 대조: Provider 를 거치지 않고 드라이버를 `authentication=NotSpecified`, `encrypt=false` 로 부르면 PRELOGIN 이 ENCRYPTION=OFF 이고, NOT_SUP 서버에 LOGIN7 이 평문으로 나가 난독화한 비밀번호가 센티넬로 풀린다. 시험이 비밀번호를 볼 수 있다는 증거이고 제품 속성은 아니다.
   - 관찰하지 않은 것(javap 만): disable 이 ON·REQ 서버와 맺는 TLS 가 세션 전체를 암호화하는지(협상된 ON·REQ 는 전체 암호화다), 확인하는 신뢰 관리자가 `HostNameOverrideX509TrustManager` 로 호스트 이름(`serverName`)을 맞추는지. 가짜 서버는 TLS 핸드셰이크를 끝내지 않는다. 그래서 자체 서명 인증서가 disable 에서는 거부되고 trust 에서는 받아들여진다는 것도 추론이다.
   - disable 은 「로그인만 암호화」 모드가 되지 않는다. 그 모드는 협상 결과가 OFF 일 때인데 SqlPassword 에서는 OFF 가 포기다.
5. **사용자 이름에 역슬래시를 받지 않는다 (사람의 결정 (c) 「DOMAIN\user만 거부 (권장)」).** 공통 필드 규칙에 더해 `\` 가 든 이름을 `InvalidConnectionSettingsException.providerRule(NO_WINDOWS_DOMAIN_USERNAME)`(필드 `username`, 고정 메시지 「사용자 이름에 역슬래시를 쓸 수 없습니다 (Windows 도메인 형식의 이름과 Windows 인증은 지원하지 않습니다).」, 값은 밝히지 않는다)로 거부한다. 메시지에 예시 이름을 넣지 않는다. 세 경로가 같다: 저장 전 검사, 연결 시험(드라이버를 부르지 않고 다시 던진다), 풀 열기. 관리 API 의 POST·PUT 에서는 필드 `username` 의 400 `INVALID_PARAMETER` 다. `user@domain`(Azure SQL 의 모양), 공백, `/`, 유니코드 글자는 받는다. 드라이버는 LOGIN7 의 사용자 이름을 해석하지 않고 그대로 보낸다(run A).
6. **읽기 전용 방식: 늘 롤백하는 트랜잭션 (구현됨, P1-12c (78eb16b (2026-12-11)), 실제 서버로 미검증).** `SQLServerConnection.setReadOnly` 는 아무것도 하지 않고 `isReadOnly()` 는 언제나 false 다(javap). 그래서 풀의 readOnly 는 서버에 아무것도 보내지 않는다. SQL Server 에는 `SET TRANSACTION READ ONLY` 가 없어 Oracle 의 방식(ADR-030 결정 6)을 쓸 수 없다. P1-11 은 이 사실만 기록하고, P1-12 가 방식을 사람에게 묻는다(질문 (f) 는 P1-11 에서 묻지 않았다, BACKLOG P111-2). 사람의 결정(2026-12-08) Q2 「늘 롤백하는 트랜잭션 (권장)」: 모든 조회를 autoCommit 을 끄고 돌리고 끝에 늘 rollback 한다. P1-12c (78eb16b (2026-12-11))가 구현했다: `SqlServerJdbcProvider.readOnlyMode()` 는 `ROLLBACK_ONLY_TRANSACTION`, `moreResultsCheck()` 는 `AFTER_ROWS`(드라이버가 `KEEP_CURRENT_RESULT` 에 언제나 던진다), `sessionResetStatements()` 는 `[SET NOCOUNT OFF]`(P1-12c 의 사람의 결정 C2 「기록 + NOCOUNT 되돌리기 (권장)」), HY008 은 TIMEOUT 이다([ADR-032](ADR-032-read-only-query-path.md) 결정 8, 11, BACKLOG P111-2 완료). 서버는 쓰기를 거부하지 않고 마지막 rollback 이 되돌린다. 호출 안의 COMMIT 뒤의 쓰기, 행 뒤 확인이 보지 못하는 문장, 성공한 호출의 세션 변경, 트랜잭션 밖의 부수 효과는 남는다(P112C-1–P112C-4). 읽기 전용 계정 권장과 연결 시험의 쓰기 권한 경고([ADR-033](ADR-033-connection-test-write-privilege-warning.md), 미검증 P112C-10)가 함께 한다([ADR-004](ADR-004-select-only-defense.md)).
7. **실패 분류.** `classify` 는 원인 사슬(최대 16 단계, 같은 객체를 두 번 보지 않는다)의 SQLException 을 바깥부터 보고, 오류 코드가 표에 있는 첫 예외가 정한다. 표에 없으면 공통 `StandardFailureClassifier` 다. 메시지는 읽지 않는다.

   | 오류 코드 | 종류 | 본 것 (가짜 서버, 실제 드라이버) |
   |---|---|---|
   | 18456 (로그인 실패) | `AUTHENTICATION_FAILED` | ERROR 토큰 18456: `SQLServerException`, SQLState S0001, `getErrorCode()` 18456, 원인 없음 |
   | 4060 (데이터베이스를 열 수 없음) | `DATABASE_NOT_FOUND` | ERROR 토큰 4060: 같은 모양 |
   | 18470, 18486, 18487, 18488 (사용 안 함, 잠김, 비밀번호 만료, 비밀번호 변경 필요) | `CONNECTION_FAILED` | ERROR 토큰 18488: 같은 모양 |
   | (표에 없음) | 표준 분류 | 닫힌 포트: 08S01, 코드 0, 원인 없음 → `UNREACHABLE`. 응답 없는 서버: 08S01 ← `SocketTimeoutException` → `TIMEOUT`. strict 의 TLS 경고: 08S01 ← `SSLHandshakeException` → `TLS_FAILED`. ClientHello 뒤 끊김: 08S01 ← `SSLException` → `TLS_FAILED` |

   - 결과에는 종류의 고정 메시지만 나간다. 드라이버 메시지는 호스트와 포트를 담지만 결과로 옮기지 않는다.
   - 실제 서버의 오류 번호, SQLState, 원인 사슬은 보지 못했다(P111-5).
8. **모듈과 등록.** 드라이버는 `runtime/provider-mssql`(`implementation libs.mssql.jdbc`, 그 모듈에만)에 있고 `com.queryhub.adapter.dbprovider.provider.mssql.SqlServerJdbcProvider` 가 `JdbcProviderSpi` 를 구현한다(드라이버 `new SQLServerDriver()`). 앱의 `DatabaseProviderConfiguration` 이 빈을 만들어 `supportedTypes()` 가 네 `DatabaseType` 모두다. 그래서 배포되는 앱에서는 `UNSUPPORTED_DATABASE_TYPE` 이 생기지 않는다. 그 코드 경로(`TestConnectionUseCase`)는 남아 있고 application 시험이 자기 Provider 집합으로 다룬다. ArchUnit R6 에 mssql-jdbc 의 최상위 패키지 `microsoft.sql..`(5 클래스)와 `mssql..`(42 클래스: `mssql.googlecode..`, `mssql.security..`)를 더했다(`com.microsoft.sqlserver..` 411 클래스는 있었다). mssql-jdbc 의 클래스 458 개는 모두 major 55(Java 11)이고 `META-INF/versions/` 가 없다. JAR 는 서명돼 있다(`META-INF/MSFTSIG.SF`·`.RSA`). `BootJarClassVersionIntegrationTest` 가 실행 JAR 안의 `mssql-jdbc-13.4.0.jre11.jar` 와 `provider-mssql` 모듈 JAR 를 본다.
9. **통합 시험은 없다.** 사람의 결정 「Oracle만, MSSQL은 테스트 생략」(2026-11-23)에 따른다. 이 머신(macOS arm64)에 띄울 SQL Server 의 arm64 이미지가 없고, CI 전용 통합 시험에 쓸 `testcontainers-mssqlserver` 는 내려받기 결정 (a) 에서 고르지 않았다. 대신 단위 시험이 닫힌 루프백 포트의 실제 드라이버와 127.0.0.1 의 가짜 TDS 서버로 결정 1–5, 7 을 확인한다. 가짜 서버가 흉내 내는 것은 PRELOGIN 응답, TLS 경고, LOGIN7 과 ERROR·DONE 토큰까지다.
10. **통합 시험 이미지 규칙 (사람의 결정 (d)+(e) 「둘 다 적용 (권장)」, P1-10a 리뷰 R2·R3).** 통합 시험 도우미 `ImagePolicies.pullOnlyOnCi()` 는 환경 변수 `CI` 와 `GITHUB_ACTIONS` 가 둘 다 정확히 `"true"` 일 때만 Testcontainers 의 기본 정책이고, 그 밖에는 받지 않는다(P1-10a 는 `CI` 하나만 봤다). 읽는 변수는 이 둘뿐이다. 전역으로 `CI=true` 를 둔 로컬 셸이 약 715MB 의 Oracle 이미지를 받는 일을 막는다. Oracle 에 더해 MariaDB·PostgreSQL 통합 시험도 이 정책을 쓴다. GitHub Actions 는 모든 단계에 두 변수를 두고 `.github/workflows/ci.yml` 은 둘 다 덮어쓰지 않는다. Testcontainers 의 Ryuk 이미지는 이 정책 밖이지만 통합 시험은 `TESTCONTAINERS_RYUK_DISABLED=true`(`runtime/app/build.gradle`)로 Ryuk 를 띄우지 않는다.

## 검토한 대안

- **`authentication=NotSpecified`(run A 의 제안, Q-A1 의 다른 선택지).** disable 이 이름대로 「암호화 요청 없음」이 되어 TLS 없는 서버에 접속할 수 있다. 그 대신 NOT_SUP 서버에는 LOGIN7 이 평문으로 나가 난독화일 뿐인 비밀번호가 드러난다(대조 시험). 사람이 SqlPassword 를 유지했다.
- **disable 에 `trustServerCertificate=true`(Q-A2 의 다른 선택지).** 강제 암호화 서버의 자체 서명 인증서에서도 실패하지 않지만 보호를 주장할 수 없다. 사람이 드라이버 기본값(확인)을 골랐다.
- **기본값 trust 나 disable, 또는 disable 빼기((b) 의 다른 선택지).** trust 는 바로 붙지만 서버 인증이 없다. 사람이 드라이버 기본값과 같은 verify-full 을 골랐다.
- **`testcontainers-mssqlserver` 도 받아 CI 전용 통합 시험((a) 의 둘째 선택지), 다른 드라이버 버전이나 jre8 변형((a) 의 셋째).** 고르지 않았다.
- **사용자 이름 규칙 없음, SQL Server 일반 식별자만, `\` 와 `@` 모두 거부((c) 의 다른 선택지).** 역슬래시만 거부했다. `@` 는 Azure SQL 의 로그인 모양이다.
- **URL 에 호스트·포트를 넣기.** IPv6 의 URL 모양이 잘못 읽히고 `;키=값` 문법이 필드 값을 URL 로 끌어들일 수 있다. 상수 URL 과 속성을 택했다.
- **TDS 안에서 TLS 핸드셰이크를 끝내는 가짜 서버(규모 L).** 인증서·호스트 이름 거부와 disable 의 세션 전체 암호화를 관찰로 바꿀 수 있지만 P1-11 범위 밖이다(P111-5).
- **ADR-027 이나 ADR-030 만 고치기.** URL 모양, TLS 속성, 인증 방식의 영향, 사용자 이름 규칙, 읽기 전용 사실이 달라 새 ADR 로 둔다.

## 결과

- 좋아지는 점: SQL Server 연결을 저장·시험하고 풀을 열 수 있다(쓰기 거부는 아직 아니다, 결정 6). 네 `DatabaseType` 모두에 Provider 가 있다. 비밀번호 바이트는 모든 모드에서 TLS 안에서만 나간다(가짜 서버 관찰). Windows 인증, Always Encrypted, 연결 재시도, 다중 서브넷 장애 조치를 고정 속성으로 끈다. 드라이버 로그를 가장 낮은 수준(JUL ALL)까지 켜도 비밀번호가 나오지 않았다(전체 실행마다 기록 1490 개, 새는 것 0). 검사는 메시지·매개변수·예외 사슬의 글자와 16진수 글자, 그리고 드라이버 패킷 덤프(`TDS.DATA`)의 16진수 칸을 줄을 이어 되살린 바이트에서 세 모양을 찾는다. 이 덤프 검사가 실제 드라이버 출력을 읽는다는 것은 대조 시험이 실제 덤프 속 데이터베이스 이름(가리지 않는 LOGIN7 칸)을 찾는 것으로 보인다. 패킷 덤프에 비밀번호가 없는 것 자체는 드라이버의 가림에 기댄다: `sendLogon` 이 사용자 이름과 비밀번호를 쓰는 동안 `setDataLoggable(false)` 로 덤프를 가린다(javap). 검사는 그 가림이 없어지면 대조 시험에서 알린다(cycle 1 리뷰 RA1).
- 치르는 값:
  - TLS 를 지원하지 않거나 끈 서버에는 어떤 모드로도 연결할 수 없다(disable 포함, 결정 4).
  - 자체 서명 인증서를 쓰는 서버는 JDK 신뢰 저장소에 넣거나 trust 를 골라야 한다. disable 도 인증서를 확인한다(javap 에서 나온 추론).
  - Windows 인증(`DOMAIN\user`, 통합 인증)과 Entra ID(Azure AD) 인증은 쓸 수 없다.
  - 풀의 readOnly 는 SQL Server 에서 쓰기를 막지 않는다. P1-12c (78eb16b (2026-12-11))부터 조회 경로가 늘 롤백하는 트랜잭션으로 쓰기를 되돌리지만(사람의 결정 Q2, 결정 6) 서버가 거부하는 것은 아니고, 조회 경로 밖에서 풀 연결을 쓰는 코드에는 이 트랜잭션이 없다. 남는 길은 P112C-4 다(P112C-1–P112C-3 은 P2-05 (57ab428 (2026-12-24))부터 조회 유스케이스의 SQL 검사가 실행 전에 거부해 닫혔다. 시험은 단위 시험만이다).
  - 이 Provider 의 동작을 실제 서버로 확인한 것이 없다(통합 시험 없음, P111-5). 2026-12-24 에 SQL Server 2022 에서 한 번 본 것은 SQL 검사기가 기대는 T-SQL 의 읽기뿐이고 이 Provider 를 쓰지 않았다([ADR-036](ADR-036-sql-inspector-select-only-rules.md) 결정 11).
- 남는 위험:
  - **선언한 순서와 실제 보호 (P111-1, P1-12a (c1d7884 (2026-12-08))에서 닫음).** P1-11 의 순서 disable < trust 는 실제 보호와 달랐다: disable 은 인증서를 확인하는 신뢰 관리자를, trust 는 확인하지 않는 신뢰 관리자를 고른다(관찰. 인증서 거부 자체는 javap 추론, P111-5). 그래서 trust 는 disable 보다 약해질 수 있는데 저장한 연결을 새 비밀번호 없이 disable → trust 로 바꾸면 `PASSWORD_REQUIRED` 없이 다시 암호화됐다. 사람의 결정 Q3 「trust < disable로 변경 (권장)」(2026-12-08)에 따라 P1-12a (c1d7884 (2026-12-08))부터 순서는 trust < disable < verify-full < strict 이고 disable → trust 는 비밀번호를 다시 받는다(`PasswordRebindPolicyTest`, `ConnectionAdminApiTest`). 저장된 연결은 옮기지 않았다.
  - **trust 에서는 중간자가 비밀번호를 받을 수 있다.** 서버 인증서를 확인하지 않으므로 서버인 척하는 중간자가 TLS 를 끝내고 LOGIN7 을 받는다. LOGIN7 의 비밀번호는 난독화일 뿐이다.
  - **서버의 경로 바꾸기 (P111-3).** 서버가 보내는 로그인 경로 바꾸기(routing ENVCHANGE)를 끄는 속성은 찾지 못했다. 경로 바꾸기는 LOGIN7 뒤에 오므로 첫 서버는 이미 비밀번호를 (TLS 안에서) 받았고, 드라이버는 그 서버가 고른 호스트에 LOGIN7 을 다시 보낸다. verify-full·strict 에서는 그 호스트도 자기 이름의 유효한 인증서를 내야 한다(javap). 장애 조치 짝 캐시는 연결마다 읽히고, 서버가 알린 짝을 쓰는지는 정하지 못했다.
  - **드라이버 옆의 속성 파일 (P111-4).** `ConfigurableRetryLogic` 이 연결마다 `<JAR 경로>mssql-jdbc.properties` 를 찾고, 있으면 재시도 규칙을 읽는다. 끄는 속성은 없다.
  - **선택 의존성이 없다 (P111-6).** azure·bouncycastle·antlr·gson 은 클래스패스에 없다. LOGIN7·ERROR 까지는 필요하지 않았다.
- 남은 문제([BACKLOG](../BACKLOG.md)): P111-3–P111-6, P107-8, P112C-4, P112C-5, P112C-10. P107-3(MSSQL Provider 없음)은 P1-11 에서, P111-1(TLS 순서)과 P107-5(읽기 제한)는 P1-12a (c1d7884 (2026-12-08))에서, P111-2(쓰기 거부)와 P107-4(쓰기 권한 경고)는 P1-12c (78eb16b (2026-12-11))에서 닫혔다.

## 미검증

- 실제 로그인 성공(LOGINACK)과 SqlPassword. 가짜 서버는 로그인 응답을 보내지 않는다.
- 실제 서버의 인증서와 호스트 이름 확인(verify-full, strict, disable. IP SAN 포함). disable 의 세션 전체 암호화와 호스트 이름 확인은 javap 에서 본 것이다.
- SQL Server 2022 의 strict(TDS 8, ALPN).
- 실제 오류 번호, SQLState, 원인 사슬(18456·4060·18488 은 가짜 서버의 ERROR 토큰으로만 봤다).
- `setReadOnly` 의 효과(javap 만), Hikari 동작(`isValid`, `setNetworkTimeout`, 기본 격리 수준)과 서버의 확인 쿼리, 유휴 연결 복원.
- 경로 바꾸기, 장애 조치 짝(P111-3). Boot 실행 JAR 안에서 `mssql-jdbc.properties` 를 찾는 경로(P111-4).
- Azure SQL 의 특성, 유니코드 데이터베이스 이름과 IPv6 의 실제 서버.
- 선택 의존성 없이 로그인 뒤의 경로(P111-6).
- CI: P1-11 코드(공개 저장소의 e69810b)의 CI 실행 47959311733(2026-12-08 UTC)은 세 작업이 모두 성공했다. `gates (ubuntu-24.04)` 의 runtime 단위 junit-check `tests=2310 executed=2310 skipped=0 failures=0`(이 Provider 의 단위 시험이 든다)과 통합 junit-check `tests=95 executed=95 skipped=0 failures=0`(142 초. SQL Server 의 통합 시험은 없다)이 통과했다([TEST_PLAN.md](../TEST_PLAN.md) 「CI」). 단위 시험은 플랫폼에 기대지 않지만 Windows 의 runtime(Gradle) 단계는 CI 에서 돌지 않아 미검증이다(PLAT-1).

## 근거

- 사람의 승인 (2026-12-19, P2-02 에서 적음): Queen 이 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고 사람이 「네. 시작해주세요」라고 답했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15). 이 ADR 은 A-1 「함께 승인해도 되는 10건」에 들어 있었고 권장안은 「한꺼번에 승인」이었다. 승인 전 상태 줄의 괄호는 「(a)–(e) 는 사람의 결정 2026-12-07, Q-A1·Q-A2 는 사람의 결정 2026-12-08, 결정 2 의 순서 변경은 P1-12 의 사람의 결정 Q3 2026-12-08」였다.
- 사람의 결정 (2026-12-07, P1-11 Planner 질문, T-20261207-212402-bede). 다섯 가지 모두 권장 선택지다. 답은 사람이 고른 글자 그대로이고, 뜻은 Queen 의 기록 그대로다.
  - (a) 내려받을 파일: 「JAR+POM 두 개만 (권장)」. `com.microsoft.sqlserver:mssql-jdbc:13.4.0.jre11` 의 JAR 과 POM 만 Maven Central 에서 Gradle 로 받는다. 다른 파일(부모 POM, .module, 다른 의존성)을 요구하면 멈추고 다시 묻는다.
  - (b) TLS sslMode: 「기본 verify-full (권장)」. 순서 disable < trust < verify-full < strict, 기본(옵션 없음) verify-full = 드라이버 기본값.
  - (c) 사용자 이름: 「DOMAIN\user만 거부 (권장)」. 공통 규칙 + 역슬래시가 든 이름만 400(field username). user@domain 허용.
  - (d)+(e) P1-10a R2·R3: 「둘 다 적용 (권장)」. 이미지 받기는 CI=true 와 GITHUB_ACTIONS=true 가 둘 다일 때만; MariaDB·PostgreSQL 통합 시험에도 같은 정책.
  - 묻지 않은 것: (f) SQL Server 읽기 전용 조회 방식. P1-11 은 드라이버 사실만 기록하고(BACKLOG), 방식은 P1-12 에서 사람에게 묻는다.
- 사람의 결정 (2026-12-08, run A 조사 뒤 다시 물은 것). 답은 글자 그대로다.
  - Q-A1 인증 속성: 「SqlPassword 유지」. `authentication=SqlPassword` 를 그대로 고정한다. 그래서 `disable` 도 드라이버가 암호화를 요구한다: TLS 를 지원하지 않는 서버(NOT_SUP)에는 LOGIN7 전에 연결을 포기하고, TLS 가 없는 서버에는 연결할 수 없다.
  - Q-A2 disable 의 인증서 검증: 「드라이버 기본값(검증)」. `disable` 은 `trustServerCertificate=false`(드라이버 기본값)다.
  - 질문의 선택지 글로 사람에게 알린 결과: 실제 보호 수준은 trust 가 disable 보다 약할 수 있는데 선언한 순서는 (b) 그대로라, disable → trust 는 비밀번호 재입력을 요구하지 않는다(남는 위험, P111-1). 순서를 바꾸는 것은 사람의 결정이다.
- 사람의 결정 (2026-12-08, P1-12 Planner 질문, T-20261208-162612-c633): Q3 「trust < disable로 변경 (권장)」. SQL Server TLS 순서를 trust < disable < verify-full < strict 로 바꾼다. disable → trust 는 비밀번호를 다시 받는다. 저장된 연결은 그대로. P1-11 결정 (b) 의 순서를 바꾸는 것이다(결정 2, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-8).
- 기존 결정: 「Oracle만, MSSQL은 테스트 생략」(2026-11-23, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-3). 통합 시험 없음.
- Planner 가 제안하고 Queen 이 받아들인 것: 상수 URL 과 속성의 연결 대상, 고정 속성 목록(`connectRetryCount=0`, `multiSubnetFailover=false`, `columnEncryptionSetting=Disabled`, `applicationIntent=ReadWrite`, `applicationName`), 오류 코드 표, 가짜 TDS 서버 시험, 새 ADR-031. 사용자의 명시적 결정이 아니어서 상태는 제안이었고, 2026-12-19 에 사람이 승인했다(위 「사람의 승인」). (a)–(e), Q-A1, Q-A2 의 부분은 사람의 결정이다.
- 증거 (팩토리 보고서 `runtime/reports/T-20261207-212402-bede/`, 저장소 밖):
  - `download-record.md`: 정확히 두 파일(JAR, POM), 크기, SHA-256, 라이선스, POM 의 의존성 범위.
  - `mssql-jdbc-findings.md`(run A): 속성 이름과 기본값, URL 과 우선순위, TLS(`TDSChannel.enableSSL`), 비밀번호와 로그, 사용자 이름, `setReadOnly`, 경로 바꾸기와 장애 조치, 실행 중에 읽는 파일, 오류와 예외 사슬, 선택 의존성, JAR.
  - 개발 run B–D 의 보고: 단위 시험, 가짜 TDS 서버의 관찰 표(run C), 앱 배선과 HTTP 시험, 로컬 이미지 ID 가 실행 앞뒤로 같음(run D).
  - 시험: `runtime/provider-mssql/src/test/java/com/queryhub/adapter/dbprovider/provider/mssql/SqlServerJdbcProviderTest.java`(195), `SqlServerWireTest.java`(22)와 `FakeTdsServer.java`, `PasswordRebindPolicyTest`(SQL Server 11 행), `InvalidConnectionSettingsExceptionTest`, `ConnectionCatalogConfigurationTest.theAppsUseCaseHandlesEveryDatabaseTypeIncludingOracleAndMssql`, `ConnectionAdminApiTest`(SQL Server 의 만들기·PUT·시험·지우기와 Provider 거부 10 건), `ImagePoliciesTest`(19), `BootJarClassVersionIntegrationTest`.
