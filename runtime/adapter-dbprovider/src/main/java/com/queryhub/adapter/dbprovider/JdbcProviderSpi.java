package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.query.ValueKind;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Provider SPI: 한 DB 종류의 JDBC 차이를 준다. provider-*
 * 모듈(com.queryhub.adapter.dbprovider.provider.&lt;db&gt;)이 구현하고, 공통 코드({@link
 * JdbcDatabaseProvider}, {@link HikariConnectionPools})는 이 인터페이스만 안다.
 *
 * <p>공통 코드가 맡는 것: 옵션 이름과 값의 허용 목록 검사, 고정 속성 우선, user/password 속성, Driver.connect 호출과 제한 시간, 오류 메시지
 * 정리 (풀 연결은 Connection 과 그것이 돌려주는 JDBC 객체 전체, P1-12a). 그래서 구현은 아래 값만 돌려주면 되고 비밀번호를 보지 않는다. Provider
 * 가 스스로 해석하는 옵션({@link #interpretedOptions()})과 Provider 의 필드 규칙({@link #checkFields})은 기본 구현이 있다
 * (P1-10).
 *
 * <p>조회 경로 (P1-12b, {@link JdbcQueryExecutor}): 읽기 전용 실행 방법({@link #readOnlyMode()}, 기본 구현이 없다), 조회
 * 실패를 분류할 DB 오류 코드({@link #queryTimeoutVendorCodes()}, {@link #readOnlyViolationVendorCodes()}), 공통
 * 형식 표가 모르는 DB 고유 형식의 값 종류({@link #valueKind}), 조회마다 세션을 되돌리는 문장({@link #sessionResetStatements()},
 * 사람의 결정 B4), 여러 결과를 보는 때({@link #moreResultsCheck()}), 드라이버가 글을 고쳐 쓰는지({@link #driverKeepsText})를
 * 준다. 뒤의 여섯은 기본 구현이 있다. 실패한 조회의 연결은 Provider 와 상관없이 실행기가 언제나 풀에서 내보낸다 (Queen 의 정함 C2-R1: cycle 2 의
 * PostgreSQL 전용 훅 {@code evictsAfterExecuteFailure} 를 이 규칙이 대신하므로 지웠다).
 */
public interface JdbcProviderSpi {

  /** 다루는 DB 종류. */
  DatabaseType type();

  /** 드라이버 인스턴스. JDBC 전역 드라이버 등록부에 올리지 않아도 된다: 공통 코드는 {@link Driver#connect} 만 부른다. */
  Driver driver();

  /**
   * 검사된 필드로 만든 JDBC URL. 사용자가 준 문자열을 URL 에 붙이지 않는다. 옵션, 사용자, 비밀번호는 URL 이 아닌 속성으로 간다.
   *
   * <p>호스트 부분은 {@link JdbcUrls#host(ConnectionSettings)} 로 만든다 (IPv6 리터럴은 괄호로 감싼다).
   */
  String jdbcUrl(ConnectionSettings settings);

  /**
   * 고정 속성 (예: 접속·소켓 제한 시간, allowLocalInfile=false, 읽기 전용 모드). 옵션보다 우선하고, 같은 이름(대소문자 무시)의 옵션은 거부된다.
   * user 와 password 는 넣지 않는다. 접속 테스트와 설정 검사({@link JdbcDatabaseProvider})와 풀 연결({@link
   * HikariConnectionPools})이 모두 이 속성으로 로그인한다.
   *
   * <p>드라이버의 접속, 로그인, 읽기(소켓) 제한은 모두 설정의 접속 제한 시간이어야 한다: 응답 없는 서버에서 로그인이 그 시간에 끝나고 작업 스레드나 풀의 연결 추가
   * 스레드가 남지 않는다. 풀 연결의 읽기 제한은 로그인이 끝난 뒤 공통 코드가 {@code Connection.setNetworkTimeout} 으로 {@link
   * QueryTimeouts#POOL_READ_TIMEOUT}(330 초, 사람의 결정 Q7)으로 늘린다 (P1-12a, BACKLOG P107-5). 그러니 Provider
   * 는 풀용 속성을 따로 두지 않는다.
   */
  Map<String, String> fixedProperties(ConnectionSettings settings);

  /**
   * 사용자가 줄 수 있는 옵션 이름과 각 옵션의 허용 값. 이름과 값 모두 대소문자를 구분해 정확히 같아야 한다 (드라이버가 받아 주는 별칭이나 대소문자 변형도 받지
   * 않는다). 목록에 없는 이름이나 허용 값이 아닌 값은 옵션 이름만 밝혀 거부되고 값은 어디에도 밝히지 않는다.
   *
   * <p>모든 옵션은 비어 있지 않은 값 집합을 가져야 한다. 값 집합이 없거나(null) 비어 있으면 공통 코드가 {@link IllegalStateException} 을
   * 던진다 (값을 검사하지 않는 옵션은 둘 수 없다). P1-12a (BACKLOG P108A-R6) 부터 {@link JdbcDatabaseProvider} 와 {@link
   * HikariConnectionPools} 의 생성자가 이 규칙, {@link #interpretedOptions()} 규칙, 고정 속성의 user/password 규칙을
   * 먼저 검사하므로 잘못 만든 Provider 는 앱이 뜰 때 멈춘다.
   *
   * <p>보안 규칙 (P1-08b 리뷰 RA3, BACKLOG P108-4): TLS 검증(인증서·호스트 이름 검사, 신뢰 출처, 소켓 팩토리 같은 것)이나 접속 대상에
   * 영향을 주는 옵션을 허용 목록에 더하려면, 그 옵션이 {@link #tlsModeOrder()} 의 TLS 모드 옵션이거나 비밀번호 없이 바꿀 때 {@code
   * PasswordRebindPolicy} 가 PASSWORD_REQUIRED 로 분류해야 한다. 정책은 TLS 모드 옵션 밖의 옵션 변경(그리고 TLS 모드 순서가 빈
   * Provider 의 모든 옵션 변경)을 다시 암호화(REENCRYPT)로 보므로, 그런 옵션을 그냥 더하면 비밀번호 없이 검증을 약하게 하거나 대상을 옮길 수 있다. 지금
   * 두 Provider 는 TLS 모드 옵션 하나만 허용한다.
   */
  Map<String, Set<String>> allowedOptions();

  /**
   * TLS 모드 옵션의 순서 (P1-08b F11): 옵션 이름, 허용 값을 가장 약한 것부터 가장 강한 것 순서로, 옵션이 없을 때 드라이버가 쓰는 값. 비밀번호 없이 접속
   * 정보를 고칠 때 TLS 모드가 약해졌는지를 application 이 이 순서로 비교한다.
   *
   * <p>기본 구현이 없다: 모든 Provider 가 정해야 한다. 빈 값은 이 Provider 에 TLS 모드 옵션이 없다는 뜻이다. 값이 있으면 그 값 목록이 {@link
   * #allowedOptions()} 의 그 옵션 값 집합과 정확히 같아야 한다 (한 목록에서 둘을 만든다). 다르면 {@link JdbcDatabaseProvider} 의
   * 생성자가 {@link IllegalStateException} 을 던진다.
   */
  Optional<TlsModeOrder> tlsModeOrder();

  /**
   * Provider 가 스스로 해석하는 옵션의 이름 (P1-10 F4a). 예: URL 의 프로토콜을 고르는 TLS 모드 옵션. 이 옵션도 {@link
   * #allowedOptions()} 에 있어야 하고 이름과 값을 다른 옵션과 똑같이 검사받지만, 드라이버에 주는 속성에는 들어가지 않는다 (드라이버가 모르는 이름이나 언젠가
   * 드라이버가 다르게 읽을 이름을 넘기지 않는다). Provider 는 {@link #jdbcUrl} 이나 {@link #fixedProperties} 에서 {@code
   * settings.options()} 의 값을 읽어 쓴다.
   *
   * <p>기본은 빈 집합이다: 허용 목록을 통과한 모든 옵션이 드라이버 속성으로 간다. {@link #allowedOptions()} 에 없는 이름이 있으면 공통 코드가
   * {@link IllegalStateException} 을 던진다 (옵션을 주지 않은 설정에서도).
   */
  default Set<String> interpretedOptions() {
    return Set.of();
  }

  /**
   * Provider 의 필드 규칙 (P1-10 F4b): 공통 규칙({@link ConnectionSettings} 의 생성자)을 통과한 필드를 이 DB 종류에 맞게 더
   * 좁힌다. 공통 코드가 옵션 검사보다 먼저, 드라이버 속성을 만드는 같은 자리에서 부르므로 {@link JdbcDatabaseProvider#checkSettings},
   * {@link JdbcDatabaseProvider#testConnection} 과 풀 열기({@link HikariConnectionPools})가 모두 이 규칙을 쓴다.
   * 드라이버를 부르지 않고 로그를 남기지 않는다.
   *
   * <p>거부는 {@link InvalidConnectionSettingsException#providerRule} 로만 한다: 필드 이름과 메시지가 고정이라 거부된 값이
   * 결과, 예외, 로그 어디에도 나가지 않는다. 기본 구현은 아무것도 거부하지 않는다.
   *
   * @throws InvalidConnectionSettingsException 필드가 이 Provider 의 규칙에 맞지 않으면
   */
  default void checkFields(ConnectionSettings settings) {}

  /** 접속 테스트의 확인 쿼리 (예: SELECT 1). */
  String validationQuery();

  /**
   * 접속 테스트의 쓰기 권한 확인 쿼리 (P1-12c F16, AR-8 Q6 「경고만 (권장)」). 기본 구현이 없다: 모든 Provider 가 정해야 한다.
   *
   * <p>Provider 가 정한 고정 글이다 (사용자 입력도 설정 값도 넣지 않는다). 행 하나에 정수 열 하나를 돌려준다: 사람의 결정 C1 「데이터·스키마 변경
   * (권장)」 이 정한 쓰기 권한(보이는 표나 뷰의 DML, 가진 표, CREATE/ALTER/DROP 계열 권한, 슈퍼유저나 관리 역할. EXECUTE 와 임시 표 권한은
   * 빼고)과, Queen 이 C1 을 "실제로 읽기 전용이 아닌 계정" 으로 읽어 더한 서버 파일 쓰기·서버 프로그램 실행 권한(P1-12c cycle 2, A-R1)의 수를
   * 서버에서 센 값이다. 권한 이름이나 권한 행은 서버 밖으로 나오지 않는다.
   *
   * <p>{@link JdbcDatabaseProvider} 는 확인 쿼리와 제품 정보 다음에 같은 테스트 연결에서 이 쿼리를 부른다 ({@code
   * setQueryTimeout}, {@code setMaxRows(1)}) 값을 {@code getBigDecimal(1)} 로 읽는다. 0 보다 크면
   * WRITE_PRIVILEGE 경고, 0 이면 경고가 없고, 실패(예외, 행 없음, NULL, 드라이버가 수로 바꾸지 못한 값, null 이나 빈 쿼리)는
   * PRIVILEGE_CHECK_FAILED 경고다. 음수는 Provider 가 "이 계정의 권한을 다 볼 수 없다" 를 알리는 값이고
   * PRIVILEGE_CHECK_FAILED 다 (예: MariaDB 에서 이 계정이 쓸 수 있는 역할이 있을 때). 어느 쪽이든 접속 테스트는 성공이다.
   */
  String writePrivilegeQuery();

  /**
   * 드라이버 예외의 분류. 메시지가 아닌 SQLState, 오류 코드, 예외 종류로만 정한다. 기본은 {@link
   * StandardFailureClassifier#classify(SQLException)}.
   */
  default ConnectionFailureKind classify(SQLException failure) {
    return StandardFailureClassifier.classify(failure);
  }

  /**
   * 조회 경로의 읽기 전용 실행 방법 (P1-12b F4, BACKLOG P110-1; P1-12c F8). 기본 구현이 없다: 모든 Provider 가 정해야 한다.
   * {@link ReadOnlyMode#READ_ONLY_TRANSACTION} (MariaDB, PostgreSQL, Oracle) 과 {@link
   * ReadOnlyMode#ROLLBACK_ONLY_TRANSACTION} (SQL Server) 이면 실행한다. {@link
   * ReadOnlyMode#NOT_AVAILABLE} 이나 null 이면 조회 경로가 연결을 빌리지 않고 거부한다.
   */
  ReadOnlyMode readOnlyMode();

  /**
   * 조회마다 세션 설정을 되돌리는 문장 (P1-12b F13, 사람의 결정 B4 「둘 다 적용 (권장)」). 조회 경로({@link JdbcQueryExecutor})는
   * 처음의 rollback 바로 뒤, ({@link ReadOnlyMode#READ_ONLY_TRANSACTION} 이면) {@code SET TRANSACTION READ
   * ONLY} 앞에 이 문장들을 차례로 실행한다. 앞의 조회나 다른 코드가 풀 연결의 세션을 바꿔 두었어도(예: MariaDB {@code SET SESSION
   * TRANSACTION READ WRITE}, SQL Server {@code SET NOCOUNT ON}) 조회마다 다시 걸린다. 기본은 빈 목록이다. 문장은
   * Provider 가 정한 고정 글이다 (사용자 입력을 넣지 않는다). 하나라도 실패하면 조회 실패다.
   */
  default List<String> sessionResetStatements() {
    return List.of();
  }

  /**
   * 드라이버가 {@code prepareStatement} 에서 {@code sql} 의 뜻을 바꾸지 않는지 (P2-07a, ADR-036 결정 13). 조회
   * 경로({@link JdbcQueryExecutor})가 글을 보내기 바로 앞에 부르고, false 면 보내지 않고 거부한다. 검사기는 {@code sql} 을 보았으므로
   * 서버도 그 글을 받아야 한다. 서버와 통신하지 않고 예외를 던지지 않는다.
   *
   * <p>기본은 {@code nativeSQL} 의 답이 보낼 글과 글자 하나까지 같은가다 (MariaDB). 자리표에 번호를 붙이는 드라이버(PostgreSQL,
   * Oracle)는 그 번호만 되돌려 견준다. {@code nativeSQL} 이 고쳐 쓴 글을 보여 주지 않는 드라이버(SQL Server 는 받은 글을 그대로 돌려주고,
   * PgJDBC 는 JDBC 이스케이프를 뺀다)는 그 부분을 Provider 가 따로 본다.
   *
   * @param sql 드라이버에 줄 글
   * @param nativeSql {@code Connection.nativeSQL(sql)} 의 답 (null 이 아니다)
   */
  default boolean driverKeepsText(String sql, String nativeSql) {
    return sql.equals(nativeSql);
  }

  /**
   * 한 호출의 여러 결과를 언제 보는가 (P1-12b F14, 사람의 결정 B5 「사후 감지+기록 (권장)」). 기본은 {@link
   * MoreResultsCheck#BEFORE_ROWS} (소비자에게 열이나 행을 주기 전). 행 전의 확인이 스트리밍을 깨는 드라이버(MariaDB)와 행 전의
   * 확인({@code getMoreResults(KEEP_CURRENT_RESULT)})을 지원하지 않는 드라이버(SQL Server)는 {@link
   * MoreResultsCheck#AFTER_ROWS} 를 돌려준다.
   */
  default MoreResultsCheck moreResultsCheck() {
    return MoreResultsCheck.BEFORE_ROWS;
  }

  /**
   * 조회 제한 시간에 걸려 서버가 문장을 끊었을 때의 DB 오류 코드 (P1-12b F6, BACKLOG P112A-8). SQLState 57014, 70100, HY008
   * (P1-12c F12) 과 정리된 실패의 분류 TIMEOUT 은 공통 분류기가 본다. 기본은 빈 집합이다. 0 은 넣지 않는다 (오류 코드가 없다는 뜻이다).
   */
  default Set<Integer> queryTimeoutVendorCodes() {
    return Set.of();
  }

  /**
   * 읽기 전용 트랜잭션에서 쓰기를 거부했을 때의 DB 오류 코드 (P1-12b F6). SQLState 25006 은 공통 분류기가 본다. 기본은 빈 집합이다. 0 은 넣지
   * 않는다.
   */
  default Set<Integer> readOnlyViolationVendorCodes() {
    return Set.of();
  }

  /**
   * DB 고유 형식의 값 종류 (P1-12b F7). 조회 경로({@link JdbcValueReader})는 이 값이 있으면 공통 형식 표 대신 이 값을 쓴다. 예:
   * Oracle 의 DATE 는 시각을 담으므로 TIMESTAMP, MariaDB 의 BIGINT UNSIGNED 는 DECIMAL, PostgreSQL 의 uuid 는
   * TEXT. {@link ValueKind#UNSUPPORTED} 를 돌려주면 그 열을 읽지 않는다. 기본은 빈 값(공통 표)이다. 드라이버를 부르지 않는다.
   *
   * @param jdbcType 드라이버가 알린 JDBC 형식 번호 ({@code ResultSetMetaData.getColumnType})
   * @param typeName 드라이버가 알린 DB 형식 이름 (null 이 아니다. 없으면 빈 문자열)
   * @param precision 드라이버가 알린 정밀도
   * @param scale 드라이버가 알린 소수 자리 수
   */
  default Optional<ValueKind> valueKind(int jdbcType, String typeName, int precision, int scale) {
    return Optional.empty();
  }
}
