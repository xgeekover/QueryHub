package com.queryhub.application.sql;

import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link SqlInspector} 의 결과 (P2-04 F6): 판정, 거부 이유, 받은 SQL 의 매개변수 이름. 바꿀 수 없는 값이다.
 *
 * <p>SQL 의 글은 담지 않는다. {@link #toString()} 은 판정과 이유, 매개변수 이름의 수만 보인다 (이름은 보이지 않는다).
 */
public final class SqlInspection {

  /** 판정. */
  public enum Verdict {
    /** SELECT 문장 하나다. */
    ACCEPT,
    /** 거부한다. 이유는 {@link SqlInspection#reason()} 이다. */
    REJECT
  }

  static final String DUPLICATE_PARAMETER_NAME = "매개변수 이름은 한 번씩만 와야 한다.";

  private final Verdict verdict;
  private final SqlRejectionReason reason;
  private final List<ParameterName> parameterNames;

  private SqlInspection(
      Verdict verdict, SqlRejectionReason reason, List<ParameterName> parameterNames) {
    this.verdict = verdict;
    this.reason = reason;
    this.parameterNames = parameterNames;
  }

  /**
   * 받는다.
   *
   * @param parameterNames 서로 다른 매개변수 이름, SQL 에 처음 나온 순서대로 ({@code
   *     NamedParameterSql.parameterNames()})
   * @throws NullPointerException 목록이나 이름이 null 이면
   * @throws IllegalArgumentException 같은 이름이 두 번 오면 (메시지는 고정이고 이름이 없다)
   */
  public static SqlInspection accept(List<ParameterName> parameterNames) {
    List<ParameterName> names = List.copyOf(parameterNames);
    if (new HashSet<>(names).size() != names.size()) {
      throw new IllegalArgumentException(DUPLICATE_PARAMETER_NAME);
    }
    return new SqlInspection(Verdict.ACCEPT, null, names);
  }

  /**
   * 거부한다.
   *
   * @throws NullPointerException reason 이 null 이면
   */
  public static SqlInspection reject(SqlRejectionReason reason) {
    Objects.requireNonNull(reason, "reason");
    return new SqlInspection(Verdict.REJECT, reason, List.of());
  }

  /** 판정. */
  public Verdict verdict() {
    return verdict;
  }

  /** 받았으면 true. */
  public boolean accepted() {
    return verdict == Verdict.ACCEPT;
  }

  /** 거부한 이유. 받았으면 비어 있다. */
  public Optional<SqlRejectionReason> reason() {
    return Optional.ofNullable(reason);
  }

  /** 받은 SQL 의 서로 다른 매개변수 이름, 처음 나온 순서대로. 거부했으면 비어 있다. 바꿀 수 없는 목록이다. */
  public List<ParameterName> parameterNames() {
    return parameterNames;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof SqlInspection that
        && verdict == that.verdict
        && reason == that.reason
        && parameterNames.equals(that.parameterNames);
  }

  @Override
  public int hashCode() {
    return Objects.hash(verdict, reason, parameterNames);
  }

  /** 판정, 이유, 매개변수 이름의 수만 보인다 (SQL 과 이름은 없다). */
  @Override
  public String toString() {
    if (reason == null) {
      return "SqlInspection[verdict=" + verdict + ", parameterCount=" + parameterNames.size() + "]";
    }
    return "SqlInspection[verdict=" + verdict + ", reason=" + reason + "]";
  }
}
