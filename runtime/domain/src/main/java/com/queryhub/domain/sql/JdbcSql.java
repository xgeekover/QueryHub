package com.queryhub.domain.sql;

import java.util.List;
import java.util.Objects;

/**
 * 이름 붙은 매개변수를 {@code ?} 로 바꾼 JDBC 문장과, {@code ?} 의 순서대로 놓인 값의 자리 (P2-03 F7). 바꿀 수 없는 값이다.
 *
 * <p>{@link #toString()} 은 SQL 을 보이지 않는다 (길이와 자리 수만).
 *
 * @param sql {@code PreparedStatement} 에 줄 SQL
 * @param bindSlots {@code ?} 마다 하나씩, 나오는 순서대로. 1 번 {@code ?} 가 0 번 자리다
 */
public record JdbcSql(String sql, List<BindSlot> bindSlots) {

  /**
   * @throws NullPointerException sql, bindSlots 나 그 원소가 null 이면
   * @throws IllegalArgumentException 자리가 {@link NamedParameterSql#MAX_BINDS_PER_CALL} 개보다 많으면
   */
  public JdbcSql {
    Objects.requireNonNull(sql, "sql");
    bindSlots = List.copyOf(Objects.requireNonNull(bindSlots, "bindSlots"));
    if (bindSlots.size() > NamedParameterSql.MAX_BINDS_PER_CALL) {
      throw new IllegalArgumentException(NamedParameterSql.TOO_MANY_BINDS);
    }
  }

  /** SQL 은 길이만 보인다 (로그나 예외 메시지에 SQL 이 남지 않게). */
  @Override
  public String toString() {
    return "JdbcSql[sqlLength=" + sql.length() + ", bindCount=" + bindSlots.size() + "]";
  }
}
