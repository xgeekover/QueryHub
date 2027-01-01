package com.queryhub.adapter.dbprovider.provider.oracle;

import com.queryhub.adapter.dbprovider.JdbcProviderSpi;
import com.queryhub.adapter.dbprovider.JdbcUrls;
import com.queryhub.adapter.dbprovider.ReadOnlyMode;
import com.queryhub.adapter.dbprovider.StandardFailureClassifier;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.InvalidConnectionSettingsException.ProviderFieldRule;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;
import oracle.jdbc.OracleTypes;

/**
 * Oracle Provider (Oracle JDBC thin, ojdbc17 23.26.3.0.0). 드라이버 사실은 P1-10 run A 의 바이트코드 조사(javap)로
 * 확인했다.
 *
 * <p>URL ({@link #jdbcUrl}): {@code databaseName} 은 Oracle 서비스 이름이다 (예: FREEPDB1,
 * orclpdb1.example.com). sslMode 가 없거나 disable 이면 {@code jdbc:oracle:thin:@//<host>:<port>/<서비스>}
 * (일반 TCP), verify-ca 와 verify-full 은 {@code jdbc:oracle:thin:@tcps://<host>:<port>/<서비스>} 다. 호스트는
 * {@link JdbcUrls#host} 가 만든다 (IPv6 리터럴은 괄호 안). SID 형식, TNS 별칭, EZConnect 의 {@code ?매개변수} 는 만들지 않는다
 * (공통 필드 규칙이 ? ( ) = @ / 와 공백을 막는다).
 *
 * <p>고정 속성 ({@link #fixedProperties}). 이름은 모두 {@code oracle.jdbc.OracleConnection} 의 {@code
 * CONNECTION_PROPERTY_*} 상수 값이고 단위 시험이 리플렉션으로 확인한다. 연결 속성은 JVM 시스템 속성과 ojdbc.properties 보다 우선한다
 * ({@code GeneratedPhysicalConnection.readConnectionProperties}):
 *
 * <ul>
 *   <li>{@code oracle.net.CONNECT_TIMEOUT}, {@code oracle.jdbc.ReadTimeout}: 설정의 접속 제한 시간(밀리초).
 *       응답하지 않는 서버에서 드라이버의 읽기도 이 시간에 끝나서 접속 테스트의 작업 스레드가 남지 않는다. ojdbc17 은 로그인의 NS 협상({@code
 *       NSProtocolNIO.negotiateConnection})도 ReadTimeout 으로 기다리므로 이 값이 로그인의 끝을 정한다. 풀 연결도 이 속성으로
 *       로그인하고, 로그인 뒤에 공통 코드가 {@code setNetworkTimeout} 으로 읽기 제한을 {@link
 *       com.queryhub.adapter.dbprovider.QueryTimeouts#POOL_READ_TIMEOUT}(330 초, P1-12a, 사람의 결정
 *       Q7)으로 늘린다 (ojdbc17 은 {@code TcpNTAdapter.setTcpReadTimeout} 으로 소켓의 읽기 제한을 바꾼다). 업무 조회는
 *       {@code Statement.setQueryTimeout} 으로 끊는다.
 *   <li>{@code oracle.jdbc.fanEnabled=false}: FAN(ONS) 이벤트 구독을 끈다 (기본값 true). 서버가 알려 주는 다른 주소에 접속하지
 *       않는다.
 *   <li>{@code oracle.jdbc.config.file=""}: 드라이버는 TNS 관리 디렉터리를 알면 URL 형식과 상관없이 {@code
 *       <디렉터리>/ojdbc.properties} 를 읽는다 ({@code PhysicalConnection.readConnectionProperties} 가 연결
 *       속성, JVM 의 {@code -Doracle.net.tns_admin}, {@code -DTNS_ADMIN}, 환경 변수 TNS_ADMIN 순서로 디렉터리를
 *       찾는다). 그 파일은 QueryHub 가 고정하지 않은 속성(전자 지갑 위치, 인증 서비스, internal_logon, 액세스 토큰 등)을 넣을 수 있다. 빈
 *       파일 목록은 기본 파일 목록({@code PropertiesFileUtil} 의 {@code DEFAULT_PATH_LIST}) 대신 빈 항목 하나가 되어 아무
 *       파일도 읽지 않는다. 단위 시험이 실제 드라이버로 확인한다: {@code -Doracle.net.tns_admin} 이 가리키는 디렉터리의
 *       ojdbc.properties 가 이 값이 없으면 읽히고 있으면 읽히지 않는다 (환경 변수 TNS_ADMIN 도 같다는 것은 P1-10 run B 의 별도 JVM
 *       확인).
 *   <li>{@code oracle.net.tns_admin} 은 고정하지 않는다: 빈 값은 일반 TCP URL({@code //host:port/서비스})에서 {@code
 *       oracle.net.resolver.NameResolverFactory.getNameResolver} 가 접속 전에 드라이버 오류 17869(System
 *       property oracle.net.tns_admin was empty)로 거부한다. 사용자 옵션으로는 줄 수 없다 (허용 옵션이 아니다).
 *   <li>{@code oracle.jdbc.diagnostic.enableDiagnoseFirstFailure=false}: 첫 실패 진단(기본값 true)을 끈다.
 *       드라이버가 진단 기록을 모아 두지 않는다.
 *   <li>{@code oracle.jdbc.allowedLogonVersion=12} (기본값 8): 인증 전 TTC 협상에서 {@code
 *       T4CConnection.validateServerLogonCapability} 가 서버가 알린 로그온 능력 비트({@code T4C8TTIdty} 의 {@code
 *       ZTVOV_KPCLOG_O5L_NP}, 0x02)를 요구한다. 없으면 드라이버 오류 17292(No valid logon method found)로 인증 전에
 *       끝난다. 8 과 9 는 검사하지 않고, 12a 는 {@code KZTVOV_KPCLOG_O7L_MR}(0x20)를 요구한다. 서버가 알린 비트만 보므로 계정의
 *       검증자 종류는 서버 설정이 정한다.
 *   <li>TCPS 모드만: {@code oracle.net.ssl_server_dn_match} 는 verify-full 이 true(인증서의 CN 또는 SAN 이 호스트와
 *       맞아야 한다), verify-ca 가 false(체인만 검증한다). {@code oracle.net.ssl_allow_weak_dn_match=false}: 서비스
 *       이름으로 인증서를 맞추는 약한 일치를 끈다. 신뢰 출처는 JDK 기본 신뢰 저장소다 (전자 지갑 위치를 받지 않고, 지갑을 여는 oraclepki 도 없다:
 *       {@code oracle.net.nt.SSLConfig.readSSLConfig} 는 지갑 위치가 없으면 {@code readJavaxNetSSLConfig} 를
 *       쓴다).
 * </ul>
 *
 * <p>고정하지 않는 것: {@code oracle.net.authentication_services} 는 기본값이 없고(null) "없음" 을 뜻하는 상수도 없어서 고정하지
 * 않는다. 허용 옵션이 아니라서 사용자는 줄 수 없다 (드러내지 않는다). 남은 출처는 운영자의 JVM {@code -D} 뿐이다 (ojdbc.properties 는 위의
 * config.file 로 막았다). tnsnames.ora 는 TNS 별칭을 풀 때만 읽는데 QueryHub 는 별칭 URL 을 만들지 않는다 (통합 시험 run C 가
 * 확인한다). 같은 까닭으로 운영자가 주는 다른 {@code -Doracle.*} 시스템 속성도 QueryHub 가 고정하지 않은 이름이면 모든 Oracle 연결에 걸린다.
 *
 * <p>평문 TCP 의 남은 위험: 드라이버는 비밀번호를 평문으로 보내지 않지만, 서버가 세션 키 응답에 검증자 종류를 싣지 않으면 O5LOGON 대신 옛 O3LOGON 으로
 * DES 시대의 암호화된 비밀번호를 보낸다 ({@code T4CTTIoauthenticate.doOAUTH}, {@code doOAUTHWithO3Logon}). disable
 * (옵션이 없을 때의 기본값)은 서버를 인증하지 않으므로 중간자가 이렇게 낮출 수 있고, allowedLogonVersion 으로는 막지 못한다. 서버를 검증하는
 * verify-ca 나 verify-full 을 쓴다.
 *
 * <p>읽기 전용 (사람의 결정 Q3 A): {@code PhysicalConnection.setReadOnly} 는 클라이언트의 표시만 바꾸고 서버에 아무것도 보내지 않는다.
 * 그래서 풀의 readOnly=true 는 Oracle 에서 쓰기를 막지 않는다. 연결 초기화 훅은 두지 않고, 조회 경로(P1-12b, BACKLOG P110-1)가 모든
 * Oracle 조회를 자동 커밋을 끈 {@code SET TRANSACTION READ ONLY} 안에서 돌리고 끝에 언제나 되돌린다 ({@link
 * #readOnlyMode()}). 읽기 전용 계정을 쓰기를 권한다.
 *
 * <p>조회 경로의 오류 코드 (P1-12b F6): 제한 시간은 {@link #ORA_USER_REQUESTED_CANCEL}(1013), 읽기 전용 위반은 {@link
 * #ORA_READ_ONLY_TRANSACTION}(1456). 형식 훅({@link #valueKind}): DATE 는 시각을 담으므로 TIMESTAMP, TIMESTAMP
 * WITH TIME ZONE 은 TIMESTAMP_TZ, TIMESTAMP WITH LOCAL TIME ZONE 은 TIMESTAMP(세션 시간대), INTERVAL 두 가지와
 * UROWID 는 TEXT, BINARY_FLOAT·BINARY_DOUBLE 은 DOUBLE, FLOAT(p)(실제로는 NUMBER)는 DECIMAL,
 * BFILE·JSON·VECTOR·OPAQUE(XMLTYPE)는 UNSUPPORTED. 형식 번호는 ojdbc17 23.26.3.0.0 의 {@code
 * oracle.jdbc.OracleTypes} 상수다 (javap). 통합 시험(P1-12b AC9-AC14, gvenzl/oracle-free:23-slim)이 실제 서버로
 * 확인했다: 쓰기(INSERT, UPDATE, DELETE, MERGE)는 SQLState 72000, 오류 코드 1456, CPU 를 쓰는 SELECT 의 제한 시간은
 * 72000, 1013 이다. DBMS_SESSION.SLEEP 은 제한 시간의 취소로 끊기지 않았다 (잠을 다 잔 뒤 NOT_A_QUERY). 드라이버는 DATE 를
 * TIMESTAMP "DATE", FLOAT(p) 를 NUMERIC "NUMBER", UROWID 를 ROWID "ROWID", INTERVAL 을 -103
 * "INTERVALYM"·-104 "INTERVALDS" 로 알린다. 그래서 이름 "FLOAT" 과 "UROWID" 의 갈래는 이 드라이버에서 쓰이지 않지만 같은 뜻의 다른
 * 보고에 대비해 둔다.
 *
 * <p>사용자 이름 ({@link #checkFields}, 사람의 결정 Q4 A): 드라이버는 user 속성을 {@code
 * PhysicalConnection.parseLoginOption} 의 {@code USERNAME_PATTERN} 으로 나누어 {@code AS SYSDBA} 같은 역할과
 * {@code a[b]} 프록시 형식을 해석하고, 따옴표 없는 이름은 대문자로 바꾼다. 그래서 따옴표 없는 식별자({@link #UNQUOTED_IDENTIFIER})만 받고
 * 나머지는 {@link ProviderFieldRule#UNQUOTED_IDENTIFIER_USERNAME} 으로 거부한다 (값을 밝히지 않는다).
 *
 * <p>옵션 허용 목록은 TLS 모드({@code sslMode}) 하나다. 값은 {@link #TLS_MODE_ORDER} 의 disable, verify-ca,
 * verify-full 가운데 하나와 정확히 같아야 한다. sslMode 는 드라이버 속성이 아니라 이 Provider 가 URL 과 고정 속성을 고르는 데 쓰는 옵션이라
 * 드라이버에 넘기지 않는다 ({@link #interpretedOptions()}). 나머지 이름(oracle.net.tns_admin, TNS_ADMIN,
 * oracle.net.wallet_location, internal_logon, oracle.jdbc.accessToken, javax.net.ssl.trustStore 등)은
 * 이름을 밝혀 거부된다.
 *
 * <p>오류 분류 ({@link #classify}): 원인 사슬(최대 16 단계, 순환 방지)의 SQLException 오류 코드를 바깥부터 보고, 표에 없으면 표준 분류로
 * 넘긴다. TLS 실패는 SSLException 이 원인 사슬에 있을 때다 (thin 드라이버에는 ORA-29xxx 가 없다. 드라이버의 TLS 오류 번호 17950-17968
 * 이 {@code getErrorCode()} 에 그대로 오는지는 실행으로 확인하지 않아서 표에 넣지 않았다). 28000, 28001, 1045 의 코드는 결과에 나가지 않고
 * 공통 코드의 실패 로그(vendorCode)에만 남는다.
 */
public final class OracleJdbcProvider implements JdbcProviderSpi {

  static final String URL_PREFIX = "jdbc:oracle:thin:@";

  /** 일반 TCP 의 EZConnect 접두어. */
  static final String TCP_ADDRESS = "//";

  /** TCPS 의 EZConnect 접두어. */
  static final String TCPS_ADDRESS = "tcps://";

  /**
   * TLS 모드 순서, 약한 것부터 강한 것 순서 (사람의 결정 Q2). 옵션이 없으면 URL 이 일반 TCP 라서 기본값은 disable 이다. 허용 값의 유일한 출처다.
   */
  static final TlsModeOrder TLS_MODE_ORDER =
      new TlsModeOrder("sslMode", List.of("disable", "verify-ca", "verify-full"), "disable");

  /** sslMode 의 허용 값: {@link #TLS_MODE_ORDER} 의 값 목록 그대로. */
  static final Set<String> SSL_MODES = Set.copyOf(TLS_MODE_ORDER.values());

  static final Map<String, Set<String>> ALLOWED_OPTIONS =
      Map.of(TLS_MODE_ORDER.optionName(), SSL_MODES);

  /** 드라이버에 넘기지 않고 이 Provider 가 해석하는 옵션: sslMode. */
  static final Set<String> INTERPRETED_OPTIONS = Set.of(TLS_MODE_ORDER.optionName());

  /** TCPS 로 접속하는 sslMode. 서버 인증서를 검증한다 (verify-full 은 호스트 이름까지). */
  static final Set<String> TCPS_SSL_MODES = Set.of("verify-ca", "verify-full");

  /** 따옴표 없는 Oracle 식별자 (Q4): 영문자로 시작하고 영문자, 숫자, _ $ # 만 쓴 1-128 자. C## 공통 사용자도 맞는다. */
  static final Pattern UNQUOTED_IDENTIFIER = Pattern.compile("[A-Za-z][A-Za-z0-9_$#]{0,127}");

  /** {@code oracle.jdbc.allowedLogonVersion} 의 고정 값 (Queen 결정). */
  static final String ALLOWED_LOGON_VERSION = "12";

  /** ORA-01017: 사용자 이름이나 비밀번호가 틀렸다. */
  static final int ORA_INVALID_CREDENTIALS = 1017;

  /** ORA-01005: 비밀번호가 비어 있다. */
  static final int ORA_NULL_PASSWORD = 1005;

  /** ORA-12514: 리스너가 그 서비스 이름을 모른다. */
  static final int ORA_UNKNOWN_SERVICE = 12514;

  /** ORA-12541: 그 주소에 리스너가 없다. */
  static final int ORA_NO_LISTENER = 12541;

  /** ORA-12543: 대상 호스트에 닿지 않는다. */
  static final int ORA_DESTINATION_UNREACHABLE = 12543;

  /** ORA-12545: 대상 호스트나 객체가 없다. */
  static final int ORA_HOST_NOT_FOUND = 12545;

  /** ORA-12170: 접속 제한 시간이 지났다. */
  static final int ORA_CONNECT_TIMEOUT = 12170;

  /** ORA-12535: 작업 제한 시간이 지났다. */
  static final int ORA_OPERATION_TIMEOUT = 12535;

  /** ORA-28000: 계정이 잠겼다. */
  static final int ORA_ACCOUNT_LOCKED = 28000;

  /** ORA-28001: 비밀번호가 만료되었다. */
  static final int ORA_PASSWORD_EXPIRED = 28001;

  /** ORA-01045: CREATE SESSION 권한이 없다. */
  static final int ORA_NO_CREATE_SESSION = 1045;

  /** ORA-01013: 사용자가 요청한 취소 (조회 제한 시간의 취소, P1-12b F6). */
  static final int ORA_USER_REQUESTED_CANCEL = 1013;

  /** ORA-01456: READ ONLY 트랜잭션에서 쓰기를 할 수 없다 (P1-12b F6). */
  static final int ORA_READ_ONLY_TRANSACTION = 1456;

  /** 드라이버의 입출력 오류 (I/O error). 원인이 접속 실패일 때만 UNREACHABLE 이다. */
  static final int DRIVER_IO_ERROR = 17002;

  /**
   * 오류 코드 표 (17002 제외). 계정 잠김, 비밀번호 만료, 권한 없음은 새 실패 종류 없이 CONNECTION_FAILED 다 (더 분명한 종류는 BACKLOG).
   */
  static final Map<Integer, ConnectionFailureKind> KIND_BY_ERROR_CODE =
      Map.ofEntries(
          Map.entry(ORA_INVALID_CREDENTIALS, ConnectionFailureKind.AUTHENTICATION_FAILED),
          Map.entry(ORA_NULL_PASSWORD, ConnectionFailureKind.AUTHENTICATION_FAILED),
          Map.entry(ORA_UNKNOWN_SERVICE, ConnectionFailureKind.DATABASE_NOT_FOUND),
          Map.entry(ORA_NO_LISTENER, ConnectionFailureKind.UNREACHABLE),
          Map.entry(ORA_DESTINATION_UNREACHABLE, ConnectionFailureKind.UNREACHABLE),
          Map.entry(ORA_HOST_NOT_FOUND, ConnectionFailureKind.UNREACHABLE),
          Map.entry(ORA_CONNECT_TIMEOUT, ConnectionFailureKind.TIMEOUT),
          Map.entry(ORA_OPERATION_TIMEOUT, ConnectionFailureKind.TIMEOUT),
          Map.entry(ORA_ACCOUNT_LOCKED, ConnectionFailureKind.CONNECTION_FAILED),
          Map.entry(ORA_PASSWORD_EXPIRED, ConnectionFailureKind.CONNECTION_FAILED),
          Map.entry(ORA_NO_CREATE_SESSION, ConnectionFailureKind.CONNECTION_FAILED));

  private static final int MAX_CAUSE_DEPTH = 16;

  /**
   * 쓰기 권한으로 세는 시스템 권한 (P1-12c F16, 사람의 결정 C1 「데이터·스키마 변경 (권장)」): 이름이 CREATE, ALTER, DROP 으로 시작하는 권한
   * (CREATE SESSION, ALTER SESSION 은 빼고), INSERT/UPDATE/DELETE ANY, GRANT ANY, BECOME USER. 세지 않는
   * 것: SELECT ANY, READ ANY, EXECUTE ANY (C1), LOCK ANY, FLASHBACK ANY, UNLIMITED TABLESPACE,
   * ANALYZE ANY, DEBUG 같은 권한.
   */
  static final String WRITE_SYSTEM_PRIVILEGE =
      "(privilege LIKE 'CREATE %' OR privilege LIKE 'ALTER %' OR privilege LIKE 'DROP %'"
          + " OR privilege LIKE 'INSERT ANY %' OR privilege LIKE 'UPDATE ANY %'"
          + " OR privilege LIKE 'DELETE ANY %' OR privilege LIKE 'GRANT ANY %'"
          + " OR privilege = 'BECOME USER')"
          + " AND privilege NOT IN ('CREATE SESSION', 'ALTER SESSION')";

  /**
   * 쓰기 권한으로 세는 객체 권한 (P1-12c): DML 과 ALTER, INDEX. SELECT, READ, REFERENCES, EXECUTE, DEBUG 는 세지
   * 않는다.
   */
  static final String WRITE_OBJECT_PRIVILEGE =
      "privilege IN ('INSERT', 'UPDATE', 'DELETE', 'ALTER', 'INDEX')";

  /**
   * 쓰기 권한 확인 쿼리 (P1-12c F16). 여섯 수를 더한 정수 하나: 세션의 시스템 권한({@code SESSION_PRIVS}: 직접, 켜진 역할, PUBLIC)
   * 가운데 {@link #WRITE_SYSTEM_PRIVILEGE}, 이 사용자가 받은 역할의 시스템 권한({@code ROLE_SYS_PRIVS}) 가운데 {@link
   * #WRITE_SYSTEM_PRIVILEGE} (cycle 2, A-R2), 이 사용자가 받은 객체 권한({@code USER_TAB_PRIVS}, grantee =
   * USER) 가운데 {@link #WRITE_OBJECT_PRIVILEGE}, 이 사용자가 받은 열 권한({@code USER_COL_PRIVS})의 INSERT,
   * UPDATE, 이 사용자가 받은 역할의 객체·열 권한({@code ROLE_TAB_PRIVS}), 가진 표({@code USER_TABLES}, 임시 표 빼고). 19c
   * 부터 있는 뷰만 쓴다.
   *
   * <p>켜지 않은 역할 (cycle 2, A-R2, gvenzl/oracle-free:23-slim 관찰): {@code SESSION_PRIVS} 는 켜진 역할의 권한만
   * 보여 주지만 기본 역할이 아닌 역할도 {@code SET ROLE} (익명 블록의 DBMS_SESSION.SET_ROLE 포함) 한 번이면 켤 수 있다. {@code
   * ROLE_SYS_PRIVS} 와 {@code ROLE_TAB_PRIVS} 는 켜지 않은 역할({@code ALTER USER ... DEFAULT ROLE NONE},
   * {@code SESSION_ROLES} 가 빈 세션)의 권한도 보여 주고, {@code ROLE_SYS_PRIVS} 는 역할이 받은 역할(한 단계 안긴 역할을 관찰했다)의
   * 권한까지 보여 준다. 그래서 역할 이름으로 거르지 않고 그 뷰가 보여 주는 행을 모두 센다: 뷰가 따라가는 만큼(이 사용자가 받은 역할과 그 역할이 받은 역할) 간다.
   * SELECT 전용 계정에게 이 뷰는 행이 없었다 (PUBLIC 에 준 역할이 없는 이미지). 켜진 역할의 시스템 권한은 {@code SESSION_PRIVS} 와
   * {@code ROLE_SYS_PRIVS} 에 함께 나와 두 번 셀 수 있다 (P1-12e C2A-R4): 값의 부호만 쓰므로 결과는 같다. {@code
   * ROLE_SYS_PRIVS} 는 아마 안긴 역할의 모든 단계와 PUBLIC 에 준 역할까지 따라가겠지만, 관찰한 것은 한 단계뿐이다.
   *
   * <p>PUBLIC 이 받은 객체 권한은 세지 않는다 (관찰, gvenzl/oracle-free:23-slim, P1-12c 통합 시험): PUBLIC 은 Oracle 이
   * 관리하는 객체에 INSERT, UPDATE, DELETE 를 97 개 가진다 (SYS 60, SYSTEM 9, XDB 28. 임시 표나 뷰가 아닌 보통 표는 XDB 의
   * 내부 표 14 개뿐이다). 세면 모든 계정이 경고를 받는다. 그래서 운영자가 PUBLIC 에 직접 준 쓰기 권한도 보지 못한다. 세션의 시스템 권한에는 PUBLIC 의
   * 시스템 권한이 들어가지만 이 이미지에서는 쓰기 권한이 없었다 (SELECT 전용 계정의 값 0). Oracle 23 의 스키마 권한(GRANT ... ON SCHEMA)은
   * 19c 에 없는 뷰라 세지 않는다.
   */
  static final String WRITE_PRIVILEGE_QUERY =
      "SELECT (SELECT COUNT(*) FROM session_privs WHERE "
          + WRITE_SYSTEM_PRIVILEGE
          + ") + (SELECT COUNT(*) FROM role_sys_privs WHERE "
          + WRITE_SYSTEM_PRIVILEGE
          + ") + (SELECT COUNT(*) FROM user_tab_privs WHERE grantee = USER AND "
          + WRITE_OBJECT_PRIVILEGE
          + ") + (SELECT COUNT(*) FROM user_col_privs WHERE grantee = USER"
          + " AND privilege IN ('INSERT', 'UPDATE'))"
          + " + (SELECT COUNT(*) FROM role_tab_privs WHERE "
          + WRITE_OBJECT_PRIVILEGE
          + ") + (SELECT COUNT(*) FROM user_tables WHERE temporary = 'N')"
          + " AS write_privileges FROM DUAL";

  private final Driver driver = new oracle.jdbc.OracleDriver();

  @Override
  public DatabaseType type() {
    return DatabaseType.ORACLE;
  }

  @Override
  public Driver driver() {
    return driver;
  }

  @Override
  public String jdbcUrl(ConnectionSettings settings) {
    String address = usesTcps(settings) ? TCPS_ADDRESS : TCP_ADDRESS;
    return URL_PREFIX
        + address
        + JdbcUrls.host(settings)
        + ":"
        + settings.port()
        + "/"
        + settings.databaseName();
  }

  @Override
  public Map<String, String> fixedProperties(ConnectionSettings settings) {
    String timeoutMillis = Long.toString(settings.connectTimeout().toMillis());
    Map<String, String> properties = new LinkedHashMap<>();
    properties.put("oracle.net.CONNECT_TIMEOUT", timeoutMillis);
    properties.put("oracle.jdbc.ReadTimeout", timeoutMillis);
    properties.put("oracle.jdbc.fanEnabled", "false");
    properties.put("oracle.jdbc.config.file", "");
    properties.put("oracle.jdbc.diagnostic.enableDiagnoseFirstFailure", "false");
    properties.put("oracle.jdbc.allowedLogonVersion", ALLOWED_LOGON_VERSION);
    if (usesTcps(settings)) {
      properties.put("oracle.net.ssl_server_dn_match", Boolean.toString(isVerifyFull(settings)));
      properties.put("oracle.net.ssl_allow_weak_dn_match", "false");
    }
    return Collections.unmodifiableMap(properties);
  }

  /**
   * 설정의 실제 TLS 모드(옵션이 없으면 기본값 disable)가 TCPS 인가. 허용 값이 아닌 sslMode 는 공통 코드가 URL 과 속성을 쓰기 전에 옵션 이름으로
   * 거부하지만, 여기서는 던지지 않고 일반 TCP 쪽으로 둔다.
   */
  private static boolean usesTcps(ConnectionSettings settings) {
    return TCPS_SSL_MODES.contains(tlsMode(settings));
  }

  private static boolean isVerifyFull(ConnectionSettings settings) {
    return "verify-full".equals(tlsMode(settings));
  }

  private static String tlsMode(ConnectionSettings settings) {
    return settings
        .options()
        .getOrDefault(TLS_MODE_ORDER.optionName(), TLS_MODE_ORDER.defaultValue());
  }

  @Override
  public Map<String, Set<String>> allowedOptions() {
    return ALLOWED_OPTIONS;
  }

  @Override
  public Optional<TlsModeOrder> tlsModeOrder() {
    return Optional.of(TLS_MODE_ORDER);
  }

  @Override
  public Set<String> interpretedOptions() {
    return INTERPRETED_OPTIONS;
  }

  /**
   * 사용자 이름은 따옴표 없는 식별자여야 한다 (Q4 A). 'sys as sysdba', 'a[b]', 공백, 큰따옴표 이름 등은 드라이버가 역할이나 프록시로 해석하므로
   * 거부한다.
   *
   * @throws InvalidConnectionSettingsException {@link
   *     ProviderFieldRule#UNQUOTED_IDENTIFIER_USERNAME} (필드 username, 고정 메시지)
   */
  @Override
  public void checkFields(ConnectionSettings settings) {
    if (!UNQUOTED_IDENTIFIER.matcher(settings.username()).matches()) {
      throw InvalidConnectionSettingsException.providerRule(
          ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME);
    }
  }

  /** 19c 이상 모든 Oracle 에서 되는 확인 쿼리. */
  @Override
  public String validationQuery() {
    return "SELECT 1 FROM DUAL";
  }

  /** {@link #WRITE_PRIVILEGE_QUERY} (P1-12c F16). */
  @Override
  public String writePrivilegeQuery() {
    return WRITE_PRIVILEGE_QUERY;
  }

  /**
   * 조회 경로 (P1-12b, BACKLOG P110-1): 자동 커밋을 끈 조회마다의 {@code SET TRANSACTION READ ONLY}, 끝은 언제나 되돌리기.
   */
  @Override
  public ReadOnlyMode readOnlyMode() {
    return ReadOnlyMode.READ_ONLY_TRANSACTION;
  }

  @Override
  public Set<Integer> queryTimeoutVendorCodes() {
    return Set.of(ORA_USER_REQUESTED_CANCEL);
  }

  @Override
  public Set<Integer> readOnlyViolationVendorCodes() {
    return Set.of(ORA_READ_ONLY_TRANSACTION);
  }

  /** 형식 훅 (P1-12b F7, 클래스 설명). 형식 번호는 드라이버의 {@link OracleTypes} 상수다. */
  @Override
  public Optional<ValueKind> valueKind(int jdbcType, String typeName, int precision, int scale) {
    switch (jdbcType) {
      case OracleTypes.TIMESTAMPTZ:
        return Optional.of(ValueKind.TIMESTAMP_TZ);
      case OracleTypes.TIMESTAMPLTZ:
        return Optional.of(ValueKind.TIMESTAMP);
      case OracleTypes.INTERVALYM, OracleTypes.INTERVALDS:
        return Optional.of(ValueKind.TEXT);
      case OracleTypes.BINARY_FLOAT, OracleTypes.BINARY_DOUBLE:
        return Optional.of(ValueKind.DOUBLE);
      case OracleTypes.BFILE, OracleTypes.JSON, OracleTypes.VECTOR, OracleTypes.OPAQUE:
        return Optional.of(ValueKind.UNSUPPORTED);
      default:
        break;
    }
    return switch (typeName) {
      // DATE 는 초까지의 시각을 담는다: 드라이버가 DATE 나 TIMESTAMP 어느 번호로 알려도 LocalDateTime 으로 읽는다.
      case "DATE" -> Optional.of(ValueKind.TIMESTAMP);
      // FLOAT(p) 는 이진 정밀도의 NUMBER 다 (ojdbc17 은 NUMERIC "NUMBER" 로 알려서 공통 표가 DECIMAL 로 둔다. 이 갈래는
      // 대비).
      case "FLOAT" -> Optional.of(ValueKind.DECIMAL);
      case "ROWID", "UROWID" -> Optional.of(ValueKind.TEXT);
      default -> Optional.empty();
    };
  }

  /**
   * 오류 코드 먼저 ({@link #KIND_BY_ERROR_CODE}, 원인 사슬의 SQLException 을 바깥부터): 1017, 1005 는
   * AUTHENTICATION_FAILED, 12514 는 DATABASE_NOT_FOUND, 12541, 12543, 12545 는 UNREACHABLE, 12170,
   * 12535 는 TIMEOUT, 28000, 28001, 1045 는 CONNECTION_FAILED. 17002 는 원인 사슬에 접속 실패(ConnectException,
   * NoRouteToHostException, UnknownHostException)가 있고 SSLException 이 없을 때만 UNREACHABLE 이다. 나머지(TLS
   * 실패의 SSLException, SocketTimeoutException 포함)는 표준 분류다.
   */
  @Override
  public ConnectionFailureKind classify(SQLException failure) {
    if (failure == null) {
      return StandardFailureClassifier.classify(null);
    }
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable current = failure;
    for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH && seen.add(current); depth++) {
      if (current instanceof SQLException sql) {
        int code = sql.getErrorCode();
        ConnectionFailureKind kind = KIND_BY_ERROR_CODE.get(code);
        if (kind != null) {
          return kind;
        }
        if (code == DRIVER_IO_ERROR && isConnectFailure(failure)) {
          return ConnectionFailureKind.UNREACHABLE;
        }
      }
      current = current.getCause();
    }
    return StandardFailureClassifier.classify(failure);
  }

  /**
   * ojdbc 23.26.3 은 자리표 {@code ?} 를 {@code :1 } 처럼 번호와 공백 하나로 바꾸고 바로 뒤의 공백 글자들을 지운다. 이것만 되돌려 견준다:
   * 자리표는 코드에 있으므로 뒤의 공백이 하나로 줄어도 문장의 뜻은 같다. 드라이버는 주석의 {@code --} 나 이름의 글자를 지우는 일도 있어서 ({@code
   * com.queryhub.domain.sql} 의 렉서가 먼저 거부한다) 공백이 아닌 글자는 하나도 달라서는 안 된다.
   */
  @Override
  public boolean driverKeepsText(String sql, String nativeSql) {
    int marker = 1;
    int at = 0;
    int i = 0;
    while (i < sql.length()) {
      char c = sql.charAt(i);
      String numbered = ":" + marker + " ";
      if (at < nativeSql.length() && nativeSql.charAt(at) == c) {
        i++;
        at++;
      } else if (c == '?' && nativeSql.startsWith(numbered, at)) {
        i++;
        at += numbered.length();
        marker++;
        while (i < sql.length()
            && isBlank(sql.charAt(i))
            && (at >= nativeSql.length() || nativeSql.charAt(at) != sql.charAt(i))) {
          i++;
        }
      } else {
        return false;
      }
    }
    return at == nativeSql.length();
  }

  private static boolean isBlank(char c) {
    return Character.isWhitespace(c) || Character.isSpaceChar(c);
  }

  private static boolean isConnectFailure(SQLException failure) {
    return !StandardFailureClassifier.hasCause(failure, SSLException.class)
        && (StandardFailureClassifier.hasCause(failure, ConnectException.class)
            || StandardFailureClassifier.hasCause(failure, NoRouteToHostException.class)
            || StandardFailureClassifier.hasCause(failure, UnknownHostException.class));
  }
}
