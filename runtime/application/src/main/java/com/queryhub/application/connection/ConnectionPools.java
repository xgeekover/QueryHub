package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;

/**
 * 출력 포트: 업무 DB 접속 정보마다 하나씩 두는 읽기 전용 커넥션 풀 (구현: adapter-dbprovider 의 HikariConnectionPools).
 *
 * <p>풀을 여는 것은 조회 경로다 (P1-12b, {@link ConnectionCatalog#openPoolForQuery}, {@link #ensureOpen}).
 * 고치거나 지운 접속 정보의 풀은 카탈로그가 닫는다.
 *
 * <p>풀은 Spring 빈이 아니다. 앱이 종료될 때 {@link #closeAll()} 로 모두 닫는다. 연결을 꺼내는 방법은 JDBC 타입이 필요해서 이 포트가 아닌
 * 어댑터에 있다.
 */
public interface ConnectionPools {

  /**
   * 풀을 연다. 같은 ID 의 풀이 이미 있으면 그 풀을 먼저 닫는다. 여는 순간에는 DB 에 접속하지 않는다.
   *
   * @param password 호출한 쪽이 소유한다. 구현은 사본을 두고 풀을 닫을 때 지운다
   * @throws InvalidConnectionSettingsException 허용 목록 밖의 옵션이 있거나 이 종류의 Provider 가 없으면. 이때 기존 풀은 그대로다
   */
  void open(ConnectionId id, ConnectionSettings settings, ConnectionPassword password);

  /**
   * 조회 경로용 (P1-12b F3): 그 ID 의 풀이 이 행 버전으로 열려 있게 한다. 풀이 없거나 닫혔거나 다른 버전으로 열렸으면(또는 {@link #open} 으로
   * 버전 없이 열렸으면) 기존 풀을 닫고 새로 연다. 같은 버전으로 열린 풀이 있으면 그대로 쓴다. 이 판단과 열기는 {@link #open}, {@link #close} 와
   * 같은 잠금 안에서 하므로 같은 버전의 조회 둘이 서로의 풀을 닫지 않는다. 여는 순간에는 DB 에 접속하지 않는다.
   *
   * <p>경쟁 (리뷰 B-R2): 이 호출은 저장소 트랜잭션 밖이다. 행을 읽은 뒤 관리자가 그 접속 정보를 지우거나 끄고 풀을 닫으면, 이 호출이 지운 행의 비밀번호로 풀을
   * 다시 연다. 그래서 카탈로그는 이 호출 다음에 행을 다시 읽고, 행이 없거나 꺼졌으면 {@link #closeIfVersion} 으로 자기가 연 버전의 풀만 닫고 조회를
   * 거부한다 ({@link ConnectionCatalog#openPoolForQuery}). 행이 살아 있고 버전만 바뀌었으면(리뷰 C2-R3) 카탈로그가 옛 버전의 풀을
   * {@link #closeIfVersion} 으로 닫고 새 행으로 한 번 더 열며, 그사이 버전이 또 바뀌면 조회를 거부한다. 남는 경쟁: 옛 행을 읽은 조회와 새 행을
   * 읽은 조회가 겹치면 풀이 잠깐 옛 버전으로 다시 열려 새 행의 조회가 빌린 풀을 닫을 수 있다.
   *
   * @param version 저장된 행의 버전 (1 이상)
   * @param password 호출한 쪽이 소유한다. 새로 열 때만 구현이 사본을 두고 풀을 닫을 때 지운다
   * @return 새로 열었으면 true, 열린 풀을 그대로 쓰면 false
   * @throws IllegalArgumentException version 이 1 보다 작으면
   * @throws InvalidConnectionSettingsException 허용 목록 밖의 옵션이 있거나 이 종류의 Provider 가 없으면. 이때 기존 풀은 그대로다
   */
  boolean ensureOpen(
      ConnectionId id, long version, ConnectionSettings settings, ConnectionPassword password);

  /** 풀을 닫는다. 없으면 아무것도 하지 않는다. */
  void close(ConnectionId id);

  /**
   * 조회 경로용 (P1-12b, 리뷰 B-R2): 그 ID 의 풀이 이 행 버전으로 열려 있을 때만 닫는다. 다른 버전(살아 있는 새 행으로 다른 조회가 연 풀)이나
   * {@link #open} 으로 버전 없이 연 풀은 그대로 둔다. 판단과 닫기는 {@link #ensureOpen}, {@link #close} 와 같은 잠금 안이다.
   *
   * @return 닫았으면 true
   */
  boolean closeIfVersion(ConnectionId id, long version);

  boolean isOpen(ConnectionId id);

  /** 모든 풀을 닫는다. */
  void closeAll();
}
