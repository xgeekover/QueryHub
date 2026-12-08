package com.queryhub.adapter.dbprovider;

import com.queryhub.domain.connection.ConnectionFailureKind;
import java.sql.SQLException;
import java.util.Objects;

/**
 * 정리된 드라이버 호출 실패 (P1-12a, BACKLOG P107-R3). 풀 연결(그리고 그 연결이 돌려준 Statement, ResultSet, 메타데이터 같은 JDBC
 * 객체)의 메서드가 드라이버 예외를 던지면 그 대신 던진다.
 *
 * <p>메시지는 고정 문구 {@link #MESSAGE} 이고, 원인(cause)과 덧붙은(suppressed) 예외가 없다. 분류({@link #kind()},
 * Provider 의 분류기가 원래 예외로 정한 것), SQLState(형식이 맞을 때), 오류 코드만 옮긴다. 원래 예외에 다음 예외({@code
 * getNextException()})가 이어져 있으면 같은 방식으로 정리한 사본을 같은 순서로 잇는다 (최대 {@value #MAX_CHAIN} 개, HikariCP 가
 * 연결을 버릴지 볼 때 그 사슬의 SQLState 와 오류 코드를 읽는다). 드라이버가 준 예외 클래스(예: SQLTimeoutException)는 남지 않으므로 호출한 쪽은
 * 클래스가 아니라 {@link #kind()} 를 본다.
 *
 * <p>Driver.connect 자체의 실패는 이 예외가 아니라 {@link ConnectionFailedException} 이다.
 */
public final class DriverCallFailedException extends SQLException {

  private static final long serialVersionUID = 1L;

  /** 모든 정리된 호출 실패의 메시지. */
  public static final String MESSAGE = "업무 DB 드라이버 호출이 실패했습니다.";

  /** 옮기는 예외 사슬의 길이 상한 (HikariCP 7.0.2 ProxyConnection.checkException 이 보는 길이와 같다). */
  static final int MAX_CHAIN = 10;

  private final ConnectionFailureKind kind;

  DriverCallFailedException(ConnectionFailureKind kind, String sqlState, int vendorCode) {
    super(MESSAGE, ConnectionFailedException.safeSqlState(sqlState), vendorCode);
    this.kind = Objects.requireNonNull(kind, "kind");
  }

  /** Provider 의 분류기가 원래 드라이버 예외로 정한 분류. */
  public ConnectionFailureKind kind() {
    return kind;
  }
}
