package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import java.util.Optional;

/**
 * 출력 포트: 한 DB 종류의 접속 기능 (REQUIREMENTS 4장의 DatabaseProvider). 구현은 adapter-dbprovider 와 provider-*
 * 모듈에 있다.
 *
 * <p>JDBC 타입을 쓰지 않는다 (ArchUnit R4). 결과와 예외에는 드라이버 메시지와 비밀번호가 없다.
 */
public interface DatabaseProvider {

  /** 이 Provider 가 다루는 DB 종류. */
  DatabaseType type();

  /**
   * 접속해 확인 쿼리를 한 번 실행하고 닫는다. 실패도 예외가 아닌 결과로 돌려준다.
   *
   * <p>설정의 접속 제한 시간에 작은 여유를 더한 시간 안에 반드시 돌아온다 (드라이버가 멈추어도).
   *
   * <p>거부된 옵션은 예외가 아닌 OPTION_REJECTED 결과다.
   *
   * @param password 호출한 쪽이 소유한다. 구현은 사본을 쓰고 원본을 지우지 않는다
   * @throws InvalidConnectionSettingsException Provider 의 필드 규칙(예: Oracle 의 따옴표 없는 사용자 이름, P1-10)이
   *     필드를 거부하면. 공통 필드 규칙과 같게 필드 이름과 고정 메시지만 있고 ({@link
   *     InvalidConnectionSettingsException#rejectedOption()} 은 null) 거부된 값은 밝히지 않는다. 드라이버를 부르지 않는다
   * @throws IllegalArgumentException settings 의 종류가 {@link #type()} 과 다르면
   */
  ConnectionTestResult testConnection(ConnectionSettings settings, ConnectionPassword password);

  /**
   * 접속하지 않고 설정을 이 Provider 의 규칙으로 검사한다 (P1-08b F4, AC6): 옵션 이름과 값의 허용 목록(대소문자 구분), 고정 속성이나 user,
   * password 와 겹치는 옵션 이름. {@link #testConnection} 과 풀이 접속 전에 하는 검사와 같다. 드라이버를 부르지 않고 아무것도 남기지 않는다.
   *
   * @throws InvalidConnectionSettingsException Provider 의 필드 규칙이 필드를 거부하면 (필드 이름과 고정 메시지,
   *     rejectedOption 은 null. 옵션보다 먼저 검사한다), 또는 거부된 옵션이 있으면. 옵션은 이름 순으로 첫 옵션의 이름만 밝히고 ({@link
   *     InvalidConnectionSettingsException#rejectedOption()}) 값은 밝히지 않는다
   * @throws IllegalArgumentException settings 의 종류가 {@link #type()} 과 다르면
   * @throws IllegalStateException Provider 가 잘못 만들어졌으면 (예: 값 집합이 없는 허용 옵션)
   */
  void checkSettings(ConnectionSettings settings);

  /**
   * 이 Provider 의 TLS 모드 순서 (P1-08b F11). 빈 값이면 이 DB 종류에는 TLS 모드 옵션이 없다. 값이 있으면 그 값 목록이 그 옵션의 허용 값과
   * 같다.
   */
  Optional<TlsModeOrder> tlsModeOrder();
}
