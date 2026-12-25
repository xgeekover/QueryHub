# ADR-030 Oracle Provider: 서비스 이름 URL, 해석하는 TLS 옵션 sslMode, 드라이버 파일을 막는 고정 속성, 따옴표 없는 사용자 이름, 읽기 전용은 P1-12 의 트랜잭션

- 상태: 승인됨 (사람의 승인 2026-12-19, 아래 「근거」)
- 날짜: 2026-12-07
- 구현: 구현됨 (P1-10 (a2b6c39 (2026-12-07))). 드라이버는 Oracle JDBC thin `ojdbc17` 23.26.3.0.0 이다. 실행해 본 곳은 macOS arm64 로컬뿐이다: 단위 시험(닫힌 루프백 포트에 실제 드라이버)과 로컬 이미지 `gvenzl/oracle-free:23-slim`(서버 Oracle AI Database 26ai Free Release 23.26.4.0.0)의 통합 시험. 실제 TCPS 서버, 19c·21c 서버는 미검증이다(아래 「미검증」). P1-10 코드의 CI 실행 47789847400 에서 Oracle 통합 시험은 CI 러너에 이미지가 없어 돌지 않았다(`initializationError`, `No such image`). P1-10a (1b30d29 (2026-12-07))부터 Oracle 이미지는 CI 에서만 받고(결정 10), 그 코드의 CI 실행 47817723214 에서 통합 시험 86 건이 모두 통과했다(클래스별 목록은 요약에 없다). P1-11 (720bb64 (2026-12-08))부터는 `CI` 와 `GITHUB_ACTIONS` 가 둘 다 `true` 일 때만 받는다([ADR-031](ADR-031-mssql-provider.md) 결정 10). 결정 6 의 쓰기 거부는 P1-12b (48fd558 (2026-12-09))의 조회 경로가 구현했다([ADR-032](ADR-032-read-only-query-path.md), BACKLOG P110-1 완료)

## 맥락

- [ADR-027](ADR-027-database-provider.md)이 업무 DB Provider 의 틀(필드로 만든 URL, 옵션 허용 목록, 고정 속성, `Driver.connect`, 연결마다 읽기 전용 풀, 고정 메시지)을 정했고 MariaDB 와 PostgreSQL 이 그 틀로 구현됐다. Oracle 은 P1-10 이다(사람의 결정 2026-11-23 「Oracle만, MSSQL은 테스트 생략」, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-3).
- Oracle 은 두 Provider 와 모양이 다르다. TLS 는 드라이버 속성이 아니라 URL 의 프로토콜(`tcps://`)로 고른다. 데이터베이스는 서비스 이름(또는 옛 SID)으로 가리킨다. thin 드라이버는 사용자 이름 안의 `AS SYSDBA` 와 프록시 형식을 해석하고, 연결 속성 말고도 JVM 시스템 속성과 TNS 관리 디렉터리의 파일에서 설정을 읽는다. 풀의 readOnly 가 서버에 무엇을 보내는지도 드라이버마다 다르다.
- 그래서 P1-10 은 드라이버의 사실을 코드보다 먼저 확인했다. run A 는 내려받은 JAR 를 `javap -c -p -constants` 로 읽었고(드라이버를 실행하지 않음), run B 는 닫힌 루프백 포트에 실제 드라이버를 돌렸고, run C 는 로컬 이미지로 통합 시험을 했다(「근거」의 증거).
- P1-10 Planner 가 네 가지를 사람에게 물었다(Q1 내려받기, Q2 TLS, Q3 읽기 전용, Q4 사용자 이름, 아래 「근거」).

## 결정

1. **서비스 이름만, URL 두 모양.** `databaseName` 은 Oracle 서비스 이름이다(예: `FREEPDB1`, `orclpdb1.example.com`). SID 형식, TNS 별칭, EZConnect 의 `?매개변수` 는 만들지 않는다(공통 필드 규칙이 `? ( ) = @ /` 와 공백을 막는다). `OracleJdbcProvider.jdbcUrl` 은 실제 TLS 모드가 없거나 disable 이면 `jdbc:oracle:thin:@//<호스트>:<포트>/<서비스>`(일반 TCP), verify-ca·verify-full 이면 `jdbc:oracle:thin:@tcps://<호스트>:<포트>/<서비스>` 를 만든다. 호스트는 공통 `JdbcUrls.host` 가 만든다(IPv6 리터럴은 대괄호 안). 허용되지 않은 sslMode 값은 공통 코드가 URL 을 만들기 전에 거부하고, 이 메서드는 그런 값에 던지지 않고 일반 TCP 쪽으로 둔다(`anUnknownTlsModeValueNeverSelectsTcps`). 코드: `runtime/provider-oracle/src/main/java/com/queryhub/adapter/dbprovider/provider/oracle/OracleJdbcProvider.java`.
2. **TLS 모드는 Provider 가 해석하는 옵션 `sslMode` 다 (사람의 결정 Q2).** 허용 값은 `disable`, `verify-ca`, `verify-full` 이고 순서는 disable < verify-ca < verify-full, 옵션이 없을 때의 값은 disable 이다(`TLS_MODE_ORDER`, 허용 값의 유일한 출처). sslMode 는 드라이버 속성이 아니므로 `interpretedOptions()` 로 알려, 공통 코드가 다른 옵션처럼 이름과 값을 검사하되 드라이버 `Properties` 에는 넣지 않는다(드라이버가 받는 속성은 정확히 고정 속성과 `user`, `password` 다, `theTlsModeOptionNeverReachesTheDriverProperties`). disable 은 일반 TCP 라 서버를 인증하지 않는다(서버가 요구하면 Oracle 자체 암호화는 된다). verify-ca 는 TCPS 와 인증서 체인 확인, verify-full 은 거기에 호스트 확인이다. 신뢰 출처는 JDK 기본 신뢰 저장소다. 전자 지갑 위치는 받지 않고, 지갑을 여는 `oraclepki` 도 클래스패스에 없다(ojdbc17 매니페스트의 `Class-Path: oraclepki.jar` 는 비어 있는 참조다). 자체 서명 인증서는 JDK 신뢰 저장소에 넣는다(다른 DB 와 같다, P107-6).
3. **고정 속성 (삽입 순서, 옵션보다 이긴다).** 이름은 모두 `oracle.jdbc.OracleConnection` 의 `CONNECTION_PROPERTY_*` 상수 값이고 단위 시험이 리플렉션으로 확인한다(`everyFixedPropertyNameIsAnOracleConnectionConstantOfTheDriver`). 값은 모드마다 글자 그대로 고정한다(`fixedProperties*ArePinnedLiterally` 세 시험).
   - `oracle.net.CONNECT_TIMEOUT`, `oracle.jdbc.ReadTimeout` = connectTimeout(밀리초). 응답 없는 서버에서 드라이버의 읽기도 그 시간에 끝나 연결 시험의 스레드가 남지 않는다(통합 시험: 2 초 제한에 2004–2006 ms 의 `TIMEOUT`). 풀 연결도 이 속성으로 로그인하고, 로그인 뒤에 공통 코드가 `setNetworkTimeout` 으로 읽기 제한을 330 초로 올린다(ojdbc17 은 `TcpNTAdapter.setTcpReadTimeout` 까지 가서 소켓 읽기 제한을 바꾸고, null 이 아닌 실행기가 필요하다, javap. P1-12a (c1d7884 (2026-12-08)), ADR-027 결정 5, P107-5 완료).
   - `oracle.jdbc.fanEnabled=false`(드라이버 기본값 true): FAN(ONS) 이벤트 구독을 끈다. 서버가 알려 주는 다른 주소에 접속하지 않는다.
   - `oracle.jdbc.config.file=""`: 드라이버는 TNS 관리 디렉터리를 알면 URL 모양과 상관없이 `<디렉터리>/ojdbc.properties` 를 읽는다(`PhysicalConnection.readConnectionProperties` 가 연결 속성 `oracle.net.tns_admin`, JVM 의 `-Doracle.net.tns_admin`, `-DTNS_ADMIN`, 환경 변수 `TNS_ADMIN` 순서로 디렉터리를 찾고 `PropertiesFileUtil.loadDefaultFiles` 가 읽는다). 그 파일은 QueryHub 가 고정하지 않은 속성(전자 지갑 위치, 인증 서비스, `internal_logon`, 액세스 토큰 등)을 넣을 수 있다. 빈 값이면 `getFileList("")` 가 기본 파일 목록(`DEFAULT_PATH_LIST`) 대신 빈 항목 하나가 되어 아무 파일도 읽지 않는다. 단위 시험(`theEmptyConfigFileKeepsTheDriverFromReadingOjdbcPropertiesInTnsAdmin`, `-Doracle.net.tns_admin`)과 통합 시험(`aTnsAdminTrapDirectoryIsNeverUsedByTheProvider`)이 확인한다. 이 값을 지운 Provider 로는 통합 시험이 실패했다(풀 세션의 program 이 함정 파일의 `qh-trap-ojdbc`).
   - `oracle.net.tns_admin` 은 **고정하지 않는다.** 처음 계획은 `oracle.net.tns_admin=""` 도 고정하는 것이었다. 그런데 빈 값(공백만 있는 값도)은 일반 TCP URL(`//호스트:포트/서비스`)에서 `oracle.net.resolver.NameResolverFactory.getNameResolver` 가 소켓을 열기 전에 드라이버 오류 17869(「System property oracle.net.tns_admin was empty.」, SQLState 22004)로 거부한다. 고정하면 sslMode 가 없거나 disable 인 모든 연결이 실패한다(`tcps://` 는 영향이 없다). 그 목적(TNS_ADMIN 으로 ojdbc.properties 를 읽지 않기)은 위 `config.file` 하나로 이뤄진다. 단위 시험 `anEmptyTnsAdminBreaksThePlainUrlSoItIsNotAFixedProperty` 가 이 드라이버 사실을 고정한다. 사용자 옵션으로는 줄 수 없다(허용 목록 밖, 대소문자 변형도 거부).
   - `oracle.jdbc.diagnostic.enableDiagnoseFirstFailure=false`(드라이버 기본값 true): 첫 실패 진단을 끈다. 드라이버가 진단 기록을 모아 두지 않는다.
   - `oracle.jdbc.allowedLogonVersion=12`(드라이버 기본값 `8`, Queen 결정): 인증 전 TTC 협상에서 `T4CConnection.validateServerLogonCapability` 가 서버가 알린 compile-time capability 4 번째 바이트(로그온 종류)의 비트를 본다. `12` 는 0x02(`T4C8TTIdty.ZTVOV_KPCLOG_O5L_NP`), `12a` 는 0x20(`KZTVOV_KPCLOG_O7L_MR`), `10`·`11` 은 0x08(`ZTVOV_KPCLOG_O5L`)을 요구하고 `8`·`9` 는 보지 않는다. 비트가 없으면 드라이버 오류 17292(「No valid logon method found.」)로 인증 전에 끝나고, 그 밖의 값은 17293 이다. 계정의 검증자가 아니라 서버가 알린 능력만 본다. 그래서 중간자가 O5L_NP 비트를 지우는 것은 막지만 O3LOGON 으로 낮추는 것은 막지 못한다(「결과」의 남는 위험). 23.26.4 서버에는 로그인된다(`allowedLogonVersion12LogsInToThisServer`, 세션의 `AUTHENTICATION_METHOD` 는 PASSWORD, 이 이미지 계정의 `password_versions` 는 `11G 12C`).
   - TCPS 모드만: `oracle.net.ssl_server_dn_match` 는 verify-full 이 `true`(인증서의 CN 이나 SAN 이 호스트와 맞아야 한다), verify-ca 가 `false`(체인만). `oracle.net.ssl_allow_weak_dn_match=false`: 서비스 이름으로 인증서를 맞추는 약한 일치(드라이버 오류 17966 의 경로)를 끈다.
   - 우선순위는 연결 속성 > JVM 시스템 속성 > ojdbc.properties > 드라이버 기본값이다(`GeneratedPhysicalConnection.readConnectionProperties`). 그래서 운영자가 준 `-Doracle.*` 시스템 속성은 QueryHub 가 고정하지 않은 이름이면 모든 Oracle 연결에 걸린다. 사용자 입력이 아니라 운영자의 범위다([SECURITY.md](../SECURITY.md) 「Oracle 연결」).
4. **`oracle.net.authentication_services` 는 드러내지 않는다.** 기본값이 없고(null), 「없음」을 뜻하는 상수도 없다(`oracle.net.ano.AnoServices` 가 아는 값은 `BEQ`, `KERBEROS5`, `RADIUS`, `TCPS`. `oracle.net.ns.ClientProfile` 의 `()`(빈 목록)가 「ANO 인증 없음」으로 안전한지는 확인하지 않았다). 그래서 고정하지 않고 사용자 옵션으로는 거부한다. 남은 출처는 운영자의 JVM `-D` 뿐이다(ojdbc.properties 는 결정 3 의 `config.file` 이 막는다). `T4CTTIoauthenticate.doOAUTH` 는 이 값이 RADIUS·KERBEROS5·BEQ 일 때만 다른 인증으로 바뀐다.
5. **사용자 이름은 따옴표 없는 식별자만 받는다 (사람의 결정 Q4).** 규칙은 `[A-Za-z][A-Za-z0-9_$#]{0,127}` 이다(`C##` 공통 사용자도 맞는다). 까닭: `PhysicalConnection.formatUserName` 이 `parseLoginOption` 으로 user 값을 `USERNAME_PATTERN`(`(?iU)(([\w$#]+)|("[^\u0000"]+"))?(\[(([\w$#]+)|("[^\u0000"]+"))\])?((\s+AS\s+)(SYSDBA|SYSOPER|SYSASM|SYSBACKUP|SYSDG|SYSKM))?`)과 맞춰, `AS SYSDBA` 같은 역할을 `internalLogon` 으로, `a[b]` 의 대괄호 안을 프록시 클라이언트 이름으로 쓰고, 따옴표 없는 이름은 대문자로 바꾼다. 공통 필드 규칙만 있으면 이름 안의 공백을 받으므로 `sys as sysdba` 가 관리자 로그온이 될 수 있다. Provider 의 `checkFields` 가 규칙 밖의 이름을 `InvalidConnectionSettingsException.providerRule(UNQUOTED_IDENTIFIER_USERNAME)`(필드 `username`, 고정 메시지, 값은 밝히지 않는다)로 거부한다. 세 경로 모두 같다: 저장 전 검사(`checkSettings`), 연결 시험(드라이버를 부르지 않고 다시 던진다), 풀 열기. 관리 API 의 만들기·고치기에서는 필드 `username` 의 400 `INVALID_PARAMETER` 다(카탈로그). 큰따옴표로 감싼 대소문자 이름은 받지 않는다(BACKLOG P110-4).
6. **읽기 전용은 P1-12 의 조회 트랜잭션이 맡는다 (사람의 결정 Q3).** P1-10 은 연결 초기화 훅을 두지 않고 드라이버 동작을 확인·기록했다.
   - `PhysicalConnection.setReadOnly` 는 클라이언트의 표시만 바꾸고 서버에 아무것도 보내지 않는다(바이트코드에 `READ ONLY` 글자가 없다). 통합 시험: Hikari 풀(readOnly=true)의 연결은 `isReadOnly()` 가 true 인데 **INSERT 를 받아들인다**(1 행). 상속한 `poolServesSelectAndRefusesWrites` 가 `poolRefusesWrites()` 훅으로 이 사실을 고정한다.
   - autoCommit 을 끄고 `SET TRANSACTION READ ONLY` 를 한 연결에서는 SELECT 가 되고 INSERT 가 **ORA-01456**(오류 코드 1456)으로 거부된다(`aReadOnlyTransactionRefusesInsertWithOra01456`).
   - autoCommit 이 켜진 채 `SET TRANSACTION READ ONLY` 뒤에 INSERT 하면 **받아들여진다**(문장의 자동 커밋이 읽기 전용 트랜잭션을 끝낸다). 그래서 P1-12b 는 모든 Oracle 조회에서 autoCommit 을 먼저 끄고 `SET TRANSACTION READ ONLY` 안에서 실행해야 한다(BACKLOG P110-1). 읽기 전용 계정을 쓰라는 권장은 그대로다([ADR-004](ADR-004-select-only-defense.md)).
   - 구현됨 (P1-12b (48fd558 (2026-12-09)), [ADR-032](ADR-032-read-only-query-path.md), P110-1 완료): 조회 경로가 모든 Oracle 조회를 `setAutoCommit(false)` → `rollback()` → `SET TRANSACTION READ ONLY` 안에서 돌리고 끝에 늘 rollback 한다(commit 없음). 통합 시험에서 INSERT·UPDATE·DELETE·MERGE 가 `READ_ONLY_VIOLATION`(SQLState 72000, 오류 코드 1456)이고 관리자의 행이 그대로였다. 성공·실패 뒤 다음 빌림은 autoCommit true, readOnly true 였고 ORA-01453 이 없었다. 조회 제한 시간은 CPU 를 쓰는 SELECT 를 72000/1013 으로 끊었지만 `DBMS_SESSION.SLEEP` 은 끊지 못했다(P112B-2). DDL(CREATE TABLE)은 `NOT_A_QUERY` 이지만 암묵 커밋으로 표가 생긴다(P112B-1. 실행기 수준의 동작이다. P2-05 (57ab428 (2026-12-24))부터 조회 유스케이스의 SQL 검사가 DDL 과 PL/SQL 블록을 실행 전에 거부한다). PL/SQL 블록 `BEGIN COMMIT; INSERT …; COMMIT; END;` 도 `NOT_A_QUERY` 이고 연결을 내보내지만 행이 커밋됐다(P112B-10, P1-12b 2회차의 통합 시험). 연결 초기화 훅은 여전히 없다(`ALTER SESSION SET READ_ONLY` 는 쓰지 않는다).
7. **실패 분류.** `classify` 는 원인 사슬(최대 16 단계, 같은 객체를 두 번 보지 않는다)의 SQLException 을 바깥부터 보고, 오류 코드가 표에 있는 첫 예외가 정한다. 표에 없으면 공통 `StandardFailureClassifier` 다(원인 사슬의 SSLException 은 `TLS_FAILED`, SocketTimeoutException 은 `TIMEOUT` 등).

   | 오류 코드 | 종류 | 실제 서버에서 본 것 (23.26.4) |
   |---|---|---|
   | 1017 (사용자 이름·비밀번호 틀림), 1005 (빈 비밀번호) | `AUTHENTICATION_FAILED` | 1017: SQLState 72000, 원인 없는 SQLException |
   | 12514 (리스너가 모르는 서비스) | `DATABASE_NOT_FOUND` | SQLState 08006, SQLRecoverableException ← `oracle.net.ns.NetException` |
   | 12541 (리스너 없음), 12543, 12545 | `UNREACHABLE` | 닫힌 로컬 포트: 12541, SQLState 66000, NetException 12541 ← ConnectException(단위 시험) |
   | 12170, 12535 (제한 시간) | `TIMEOUT` | 응답 없는 서버는 드라이버의 읽기 제한으로 `TIMEOUT`(2 초 제한에 2004–2006 ms) |
   | 28000 (계정 잠김), 28001 (비밀번호 만료), 1045 (CREATE SESSION 권한 없음) | `CONNECTION_FAILED` | 28000: SQLState 99999, 원인 없는 SQLException(맞는 비밀번호, 잠긴 계정) |
   | 17002 (입출력 오류) | 원인 사슬에 ConnectException·NoRouteToHostException·UnknownHostException 이 있고 SSLException 이 없을 때만 `UNREACHABLE`, 아니면 표준 분류 | — |

   - 결과에는 종류의 고정 메시지만 나가고 오류 코드는 공통 실패 로그(`DriverConnectDataSource` 의 `vendorCode=`)에만 남는다(`realServerCodesAreClassifiedAndTheVendorCodeStaysInTheLog` 가 세 경우를 확인한다).
   - 28000·28001·1045 를 `AUTHENTICATION_FAILED` 로 두면 그 고정 메시지(사용자 이름 또는 비밀번호가 틀렸다)가 틀린 안내가 된다. 새 종류 없이 `CONNECTION_FAILED` 로 두고 더 분명한 종류는 BACKLOG 로 미룬다(P110-5).
   - thin 드라이버에는 ORA-29xxx 인증서 코드가 없다. TLS 실패는 `oracle.net.ns.NetException` 의 17950–17968(예: 17965 호스트 불일치, 17967 핸드셰이크 실패)이다. 이 번호가 `getErrorCode()` 에 그대로 오는지는 실행으로 보지 못해서(이미지에 TCPS 리스너가 없다) 표에 넣지 않았다(P110-3).
   - 인증 실패의 모양: MariaDB·PostgreSQL 의 인증 방식 제한([ADR-029](ADR-029-connection-admin-api.md) 결정 10)과 같은 드라이버 쪽 거부는 Oracle 에 없다(BACKLOG P109-2 의 Oracle 메모). Oracle 의 인증 실패는 서버의 1017 로 오고 `AUTHENTICATION_FAILED` 다.
8. **SPI 의 훅 (하위 호환).** P1-10 이 공통 코드에 Provider 가 쓸 수 있는 훅 셋을 더했다. 기존 Provider 는 바뀌지 않았다.
   - `JdbcProviderSpi.interpretedOptions()`(기본 빈 집합): Provider 가 스스로 해석하는 옵션 이름. 다른 옵션처럼 허용 목록과 값으로 검사하지만 드라이버 `Properties` 에 넣지 않는다. 이름은 `allowedOptions()` 의 키여야 하고 아니면 `IllegalStateException` 이다(`ConnectionProperties.build`).
   - `JdbcProviderSpi.checkFields(ConnectionSettings)`(기본 아무것도 하지 않음): 공통 필드 규칙보다 좁은 Provider 의 규칙. `ConnectionProperties.build` 가 옵션 검사 전에 부른다.
   - 도메인의 `InvalidConnectionSettingsException.providerRule(ProviderFieldRule)`: Provider 가 던지는 유일한 필드 거부. `ProviderFieldRule` 상수마다 필드 이름과 고정 한국어 메시지가 있어 Provider 가 임의의 필드나 메시지를 만들 수 없고 입력 값이 메시지에 들어가지 않는다. 지금 상수는 `UNQUOTED_IDENTIFIER_USERNAME` 하나다. `checkSettings` 와 풀 열기는 이 예외를 던지고, `JdbcDatabaseProvider.testConnection` 은 필드 거부(`rejectedOption()` 이 null)를 `OPTION_REJECTED` 결과로 바꾸지 않고 다시 던진다(드라이버를 부르지 않고 로그 줄도 없다). 옵션 거부는 그대로 `OPTION_REJECTED` 결과다. 포트 `DatabaseProvider` 의 Javadoc 이 이것을 말한다.
9. **모듈과 등록.** 드라이버는 `runtime/provider-oracle`(`implementation libs.ojdbc17`, 그 모듈에만)에 있고 `com.queryhub.adapter.dbprovider.provider.oracle.OracleJdbcProvider` 가 `JdbcProviderSpi` 를 구현한다(드라이버 `new oracle.jdbc.OracleDriver()`, 확인 쿼리 `SELECT 1 FROM DUAL`). 앱의 `DatabaseProviderConfiguration` 이 빈을 만들고 `supportedTypes()` 에 ORACLE 이 들어간다. MSSQL 은 P1-10a 까지 `UNSUPPORTED_DATABASE_TYPE` 이었다(P1-11 (720bb64 (2026-12-08))이 Provider 를 더했다, [ADR-031](ADR-031-mssql-provider.md)). ArchUnit R6 에 ojdbc17 의 최상위 패키지 `oracle.core..`, `oracle.jpub..`, `oracle.net..`, `oracle.security..`, `oracle.sql..` 을 더했다(`oracle.jdbc..` 는 있었다). ojdbc17 의 클래스는 모두 major 61 이하이고 `META-INF/versions/` 가 없다(`BootJarClassVersionIntegrationTest` 가 실행 JAR 안의 `ojdbc17-23.26.3.0.0.jar` 를 본다).
10. **통합 시험.** `OracleProviderIntegrationTest` 는 Testcontainers 2.0.5 의 `OracleContainer`(`testcontainers-oracle-free`)로 로컬 이미지 `gvenzl/oracle-free:23-slim` 을 띄운다. 끌어오기 정책은 통합 시험 도우미 `ImagePolicies.pullOnlyOnCi()` 다(P1-10a (1b30d29 (2026-12-07))): 환경 변수 `CI` 가 정확히 `true` 가 아니면(로컬) 받지 않아 이미지가 없으면 내려받는 대신 실패하고, `CI=true`(GitHub Actions 가 모든 단계에 둔다)이면 Testcontainers 의 기본 정책으로 받는다(CI 러너는 매 실행 약 715MB). P1-11 (720bb64 (2026-12-08))부터는 `CI` 와 `GITHUB_ACTIONS` 가 둘 다 정확히 `true` 일 때만 받고 MariaDB·PostgreSQL 시험도 같은 정책이다(P1-11 의 사람의 결정 (d)+(e), [ADR-031](ADR-031-mssql-provider.md) 결정 10). P1-10 은 언제나 「받지 않음」이어서 CI 실행 47789847400 에서 `No such image` 로 실패했다. 포트는 127.0.0.1 에만 묶고 Ryuk 는 끈다(ADR-027 결정 13). 시험 계정은 `FAILED_LOGIN_ATTEMPTS UNLIMITED` 프로필을 써서 반복한 틀린 비밀번호 시험에 잠기지 않는다.

## 검토한 대안

- **SID 형식 URL(`@host:port:SID`)과 TNS 별칭.** 옛 형식이고 모든 DB 에 서비스 이름이 있다. URL 모양을 하나로 두려고 받지 않는다. 별칭 URL 은 tnsnames.ora 를 읽는다(통합 시험의 대조: 별칭 URL 은 함정 디렉터리의 tnsnames.ora 를 썼다).
- **sslMode 를 모르는 속성으로 드라이버에 넘기기.** 공통 코드를 바꾸지 않아도 되지만 ojdbc 가 모르는 이름을 무시하는 것과, 앞으로 같은 이름의 ojdbc 속성이 생기지 않는 것에 기댄다. 해석하는 옵션 훅(결정 8)을 택했다.
- **실제 ojdbc 속성 `oracle.net.encryption_client`(REJECTED < ACCEPTED < REQUESTED < REQUIRED)를 TLS 옵션으로.** 순서는 자연스럽지만 서버 인증 없는 자체 암호화이고 TCPS 를 고르지 못한다. Q2 의 다른 선택지로만 사람에게 보였다.
- **`oracle.net.tns_admin=""` 고정(처음 계획).** 일반 TCP 가 17869 로 깨진다(결정 3). QueryHub 가 가진 빈 디렉터리로 고정하는 방법은 앱의 배선이 필요해 하지 않았다.
- **`oracle.net.authentication_services=()` 고정.** 「없음」의 뜻이 확인되지 않아 하지 않았다(결정 4).
- **`allowedLogonVersion=12a`.** O7L_MR 능력(0x20)을 더 요구한다. Queen 이 `12` 를 골랐다.
- **세션 읽기 전용 `ALTER SESSION SET READ_ONLY=TRUE`(23ai 부터).** 강하지만 19c·21c 를 막는다(Q3 의 다른 선택지).
- **모든 사용자 이름 받기(Q4 의 다른 선택지).** 드라이버가 해석하면 SYSDBA 나 프록시 세션이 될 수 있다.
- **28000·28001·1045 를 `AUTHENTICATION_FAILED` 로.** 고정 메시지가 틀린 안내가 된다(결정 7).
- **testcontainers-oracle-free 대신 `GenericContainer`.** 내려받기가 하나 줄지만 기다림 전략을 손으로 써야 한다(Q1 의 다른 선택지).
- **ADR-027 만 고치기.** Oracle 은 URL 프로토콜, 해석하는 옵션, 사용자 이름 규칙, 읽기 전용 방식에서 두 Provider 와 달라 새 ADR 로 둔다.

## 결과

- 좋아지는 점: Oracle 연결을 저장·시험하고 읽기 전용 풀을 열 수 있다(쓰기 거부는 P1-12b (48fd558 (2026-12-09))의 조회 경로, 결정 6). TNS 관리 디렉터리의 ojdbc.properties 가 Provider 연결을 바꾸지 못하고, sqlnet.ora 는 읽히지 않으며 tnsnames.ora 는 QueryHub 가 만들지 않는 별칭 URL 에만 쓰인다(통합 시험의 함정 디렉터리). 관리자 로그온(`AS SYSDBA` 등)과 프록시 로그온은 사용자 이름으로 만들 수 없다. 첫 실패 진단이 꺼져 있고, 드라이버 로그를 가장 낮은 수준까지 켜도 비밀번호가 나오지 않았다(`switchingOnTheDriverLogStillLeaksNoPassword`: `-Doracle.jdbc.diagnostic.enableLogging=true` 에서 `oracle.jdbc` 기록 202 개, 틀린·맞는 비밀번호 모두 없음).
- 치르는 값:
  - 풀의 readOnly 는 Oracle 에서 쓰기를 막지 않는다. P1-12b (48fd558 (2026-12-09))부터 조회 경로의 읽기 전용 트랜잭션이 단일 DML 을 거부하지만(결정 6) DDL 은 암묵 커밋으로 실행되고(P112B-1), PL/SQL 안의 COMMIT 뒤의 DML 도 커밋되며(P112B-10. 둘 다 P2-05 (57ab428 (2026-12-24))부터 조회 유스케이스의 SQL 검사가 먼저 거부해 닫혔다), 조회 경로 밖에서 풀 연결을 쓰는 코드에는 그 트랜잭션이 없다. 읽기 전용 계정 권장은 그대로다.
  - 큰따옴표로 감싼 대소문자 사용자 이름은 쓸 수 없고(P110-4), SID 로만 열리는 DB 에는 접속할 수 없다(서비스 이름만, 결정 1).
  - 잠긴 계정, 만료된 비밀번호, 권한 없음이 모두 `CONNECTION_FAILED` 의 한 메시지다(P110-5).
  - 운영자의 `-Doracle.*` 시스템 속성은 고정하지 않은 이름이면 모든 연결에 걸린다(결정 3).
  - CI 의 `gates` 작업이 매 실행 Oracle 이미지(약 715MB)를 받는다(P1-10a (1b30d29 (2026-12-07)), 결정 10). 로컬은 받지 않으므로 이미지가 없는 머신에서는 Oracle 통합 시험이 실패한다.
- 남는 위험:
  - **평문 TCP 의 O3LOGON 낮추기.** 드라이버는 비밀번호를 평문으로 보내지 않는다(O5LOGON 은 `O5Logon.generateOAuthResponse`). 그러나 서버가 세션 키 응답에 검증자 종류를 싣지 않으면 `T4CTTIoauthenticate.doOAUTH` 가 O5LOGON 대신 옛 O3LOGON(`doOAUTHWithO3Logon`)으로 DES 시대의 암호화된 비밀번호(`O3LoginClientHelper.getEPasswd`)를 보낸다. 평문은 아니지만 오프라인 추측에 약하다. disable(옵션이 없을 때의 값)은 서버를 인증하지 않으므로 중간자가 이렇게 낮출 수 있고, `allowedLogonVersion` 은 서버가 알린 능력 비트만 보므로 막지 못한다. 이것을 막는 드라이버 속성은 찾지 못했다. 보호가 필요하면 verify-ca·verify-full 을 쓴다(P110-7).
  - **일반 TCP 는 암호화되지 않을 수 있다.** 로컬 이미지에 sslMode 없이 접속한 세션에는 자체 암호화가 없었다(`v$session_connect_info` 에 TCP/IP 어댑터 배너만). 서버가 자체 암호화를 요구하지 않으면 데이터가 평문으로 오간다.
  - **TCPS 의 실패 코드를 보지 못했다.** 신뢰하지 않는 인증서와 verify-full 의 호스트 불일치(17965)가 어떤 `getErrorCode()` 와 원인 사슬로 오는지 모른다. SSLException 원인 없이 오면 `TLS_FAILED` 가 아니라 `UNREACHABLE` 이나 `CONNECTION_FAILED` 가 된다(P110-3).
  - **`23-slim` 태그가 움직인다.** 로컬 증거는 이미지 ID `sha256:48a3d9db7fa7c2a2fdbdf5fff7502c93e807349a2d625718fe61668cc3daa844`(2026-11-17 생성, 서버 23.26.4.0.0)이다. CI 실행기는 그때 태그가 가리키는 이미지를 받으므로 다른 서버 버전으로 돌 수 있다(P110-6).
  - **orai18n 이 없다.** `orai18n.jar` 는 받지 않았고 클래스패스에 없다. Oracle 문서에 따르면 thin 드라이버는 그것 없이 일부 문자 집합(유니코드 AL32UTF8·UTF8 과 몇 서유럽 집합)만 다룬다. 비유니코드 문자 집합의 DB(예: KO16MSWIN949)에서의 문자 데이터는 확인하지 않았다(P110-2).
  - 운영자 계정이 DEFAULT 프로필이면 반복한 연결 시험의 틀린 비밀번호가 계정을 잠글 수 있다(Oracle 문서. 여기서 보지는 않았다).
- 남은 문제([BACKLOG](../BACKLOG.md)): P110-2–P110-7, P109-2(Oracle 메모), P107-6, P107-8, P112B-2, P112B-8, P205-2(Oracle 의 금지 함수 목록). P112B-1 과 P112B-10 은 P2-05 (57ab428 (2026-12-24))에서 닫혔다. P107-2(Oracle Provider 없음)는 P1-10 에서, P107-5 는 P1-12a 에서, P110-1 은 P1-12b (48fd558 (2026-12-09))에서 닫혔다.

## 미검증

- 실제 TCPS 서버: verify-ca·verify-full 의 연결, `ssl_server_dn_match`·`ssl_allow_weak_dn_match` 의 효과, TLS 실패 코드 17950–17968 과 원인 사슬(이미지에 TCPS 리스너가 없고 run C 도 만들지 않았다, P110-3, P107-6). 단위 시험은 네 모드 모두 닫힌 포트에서 `UNREACHABLE` 인 것만 본다.
- 23.26.4 밖의 서버(19c, 21c)와 `allowedLogonVersion=12` 의 효과, 10G·11G 검증자만 있는 계정. `12` 가 19c 이상을 막지 않는다는 것은 버전 대응에서 나온 추론이다(P107-8).
- 환경 변수 `TNS_ADMIN` 의 함정: 별도 JVM 의 확인(run B)뿐이다. 단위·통합 시험은 시스템 속성 `oracle.net.tns_admin`·`TNS_ADMIN` 으로 준다(시험은 환경 변수를 바꿀 수 없다).
- `oracle.net.authentication_services` 의 `()`, RADIUS 의 비밀번호 처리(따라가지 않았다).
- 비유니코드 문자 집합(orai18n 없음), 계정 잠김 정책(DEFAULT 프로필).
- CI 의 Oracle 통합 시험: P1-10 코드의 실행 47789847400 에서는 이미지가 없어 클래스 초기화에서 실패했다(`initializationError`. 같은 실행의 runtime 단위 2069 와 나머지 통합 60 건은 실패가 없었다). P1-10a (1b30d29 (2026-12-07))의 정책(CI 에서만 받음)으로는 P1-10a 코드(공개 저장소의 8a6f4fc)의 CI 실행 47817723214(2026-12-07 UTC)에서 통합 시험 86 건이 모두 통과했다(junit-check `tests=86 executed=86 skipped=0 failures=0`, `integration.sh` 147 초). 86 은 P1-10 의 76 에 `ImagePoliciesTest` 10 을 더한 수이고 건너뜀이 0 이라 Oracle 16 건도 돈 것으로 보지만, 요약에 클래스별 목록은 없다(추론). 이미지를 받은 시간은 요약에 없어 모른다. 통합 시험 단계 전체가 147 초였으므로 제한 시간(10 분) 안에 들었다. Windows 실행(PLAT-1).

## 근거

- 사람의 승인 (2026-12-19, P2-02 에서 적음): Queen 이 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고 사람이 「네. 시작해주세요」라고 답했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15). 이 ADR 은 A-1 「함께 승인해도 되는 10건」에 들어 있었고 권장안은 「한꺼번에 승인」이었다. 승인 전 상태 줄의 괄호는 「Q1–Q4 는 사람의 결정, 2026-12-07」였다.
- 사람의 결정 (2026-12-07, P1-10 Planner 질문, T-20261207-090631-62a8). 네 가지 모두 권장 선택지다. 선택지의 글을 그대로 옮긴다.
  - Q1 dependency download: 「ojdbc17 + Testcontainers 모듈 (권장)」. Option text: 두 개를 받습니다. MariaDB·PostgreSQL과 같은 방식으로 통합 시험을 만들 수 있고, 받은 파일의 크기·SHA-256·라이선스를 문서에 남깁니다. The question named the artifacts: com.oracle.database.jdbc:ojdbc17:23.26.3.0.0 (Spring Boot BOM 버전, 약 7MB 추정, Oracle Free Use Terms) and org.testcontainers:testcontainers-oracle-free:2.0.5 (약 15-20KB, MIT); the Oracle image gvenzl/oracle-free:23-slim is already local and is not pulled; CI runners pull it themselves (약 715MB). Approval covers exactly these two artifacts (and their POM dependencies only if they are already in the local cache or are part of these artifacts; anything else must be reported to the Queen first).
  - Q2 Oracle TLS: 「disable < verify-ca < verify-full (권장)」. Option text: 기본값 disable(일반 TCP; 서버가 요구하면 Oracle 자체 암호화는 됨, 단 서버 인증 없음). verify-ca는 TCPS + 인증서 체인 확인, verify-full은 거기에 호스트 확인까지. 자체 서명 인증서는 JDK 신뢰 저장소에 넣어야 합니다(다른 DB와 같음).
  - Q3 Oracle read-only: 「P1-12의 조회에서 트랜잭션으로 (권장)」. Option text: P1-10에서는 드라이버 동작을 확인·기록하고, SET TRANSACTION READ ONLY가 INSERT를 거부하는 것을 통합 시험으로 증명합니다. 실제 조회를 만드는 P1-12에서 모든 Oracle 조회를 이 트랜잭션 안에서 돌립니다(19c 이상에서 동작). 읽기 전용 계정 사용 권장은 유지.
  - Q4 Oracle username: 「따옴표 없는 식별자만 허용 (권장)」. Option text: 영문자로 시작하고 영문·숫자·_$#만(C## 공통 사용자 포함). 'sys as sysdba', 프록시, 띄어쓰기, 큰따옴표 이름은 400으로 거부. 큰따옴표 대소문자 이름은 BACKLOG로.
- Planner 가 제안하고 Queen 이 받아들인 것: 서비스 이름만(SID 없음), 해석하는 옵션의 SPI 훅, Provider 필드 검사 훅과 공개 도메인 팩토리, ORA-28000·28001·1045 → `CONNECTION_FAILED`, 새 ADR-030. 개발 중에 Queen 이 정한 것: `oracle.net.tns_admin` 과 `oracle.jdbc.config.file` 의 고정(run A 의 발견. run B 가 `tns_admin` 은 17869 로 불가능함을 보였고 Queen 이 `config.file` 만 고정하는 것을 받아들였다), `allowedLogonVersion=12`, TLS 오류 번호를 표에 넣지 않는 것, 통합 시험의 함정 디렉터리. 사용자의 명시적 결정이 아니어서 상태는 제안이었고, 2026-12-19 에 사람이 승인했다(위 「사람의 승인」). Q1–Q4 의 부분은 사람의 결정이다.
- 증거 (팩토리 보고서 `runtime/reports/T-20261207-090631-62a8/ojdbc-findings.md`, 저장소 밖):
  - run A(바이트코드): 「Changes to the design」 1–6, 「F3 answers」 (a)–(f), 「TLS error numbers」, 「Property names」, 「Jar facts」.
  - run B(닫힌 포트의 실제 드라이버): B1 allowedLogonVersion, B2 빈 tns_admin 의 17869, B3 `config.file=""` 의 함정, B4 TLS 오류 코드, B5 닫힌 포트.
  - run C(로컬 이미지): C1 함정 디렉터리, C2 allowedLogonVersion=12, C3 실제 오류 코드, C4 읽기 전용, C5 로그, C6 자원, C7 실행하지 않은 것.
  - 내려받기 기록 `download-record.md`(같은 디렉터리): 정확히 네 파일(두 JAR 와 두 POM), 크기, SHA-256, Maven Central 의 SHA-1 과 같음.
  - 시험: `runtime/provider-oracle/src/test/java/com/queryhub/adapter/dbprovider/provider/oracle/OracleJdbcProviderTest.java`(132), `runtime/app/src/integrationTest/java/com/queryhub/app/it/dbprovider/OracleProviderIntegrationTest.java`(16: 상속 11, Oracle 5), `BootJarClassVersionIntegrationTest`, `ConnectionCatalogConfigurationTest.theAppsUseCaseHandlesOracleAndStillAnswersUnsupportedForMssql`, 공통 훅의 `ConnectionPropertiesTest`·`JdbcDatabaseProviderTest`·`InvalidConnectionSettingsExceptionTest`.
