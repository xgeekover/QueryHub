package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import java.sql.Driver;
import java.sql.SQLException;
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
   * 드라이버 예외의 분류. 메시지가 아닌 SQLState, 오류 코드, 예외 종류로만 정한다. 기본은 {@link
   * StandardFailureClassifier#classify(SQLException)}.
   */
  default ConnectionFailureKind classify(SQLException failure) {
    return StandardFailureClassifier.classify(failure);
  }
}
