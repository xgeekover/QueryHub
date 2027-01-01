package com.queryhub.application.sql;

import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link SqlInspector} 의 결과 (P2-04 F6): 판정, 거부 이유, 받은 SQL 의 매개변수 이름과 실행할 글. 바꿀 수 없는 값이다.
 *
 * <p>받은 결과는 실행할 글을 담는다 (P2-07a, 사람의 결정 Q11): 검사한 바로 그 글이고, 원문에서 주석만 공백으로 바뀐 것이다. 실행하는 쪽은 원문이 아니라 이
 * 글을 쓴다. {@link #toString()} 은 판정과 이유, 매개변수 이름의 수만 보인다 (SQL 과 이름은 보이지 않는다).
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
  static final String EXECUTABLE_SQL_REQUIRED = "받은 SQL 의 실행할 글은 null 이 아니어야 한다.";
  static final String REJECTED = "거부한 SQL 에는 실행할 글이 없다.";

  private final Verdict verdict;
  private final SqlRejectionReason reason;
  private final List<ParameterName> parameterNames;
  private final String executableSql;

  private SqlInspection(
      Verdict verdict,
      SqlRejectionReason reason,
      List<ParameterName> parameterNames,
      String executableSql) {
    this.verdict = verdict;
    this.reason = reason;
    this.parameterNames = parameterNames;
    this.executableSql = executableSql;
  }

  /**
   * 받는다.
   *
   * @param parameterNames 서로 다른 매개변수 이름, SQL 에 처음 나온 순서대로 ({@code
   *     NamedParameterSql.parameterNames()})
   * @param executableSql 실행할 글: 주석을 공백으로 바꾼 SQL, 매개변수의 이름은 그대로 ({@code
   *     NamedParameterSql.sqlWithoutComments()})
   * @throws NullPointerException 목록이나 이름이나 글이 null 이면
   * @throws IllegalArgumentException 같은 이름이 두 번 오면 (메시지는 고정이고 이름이 없다)
   */
  public static SqlInspection accept(List<ParameterName> parameterNames, String executableSql) {
    List<ParameterName> names = List.copyOf(parameterNames);
    Objects.requireNonNull(executableSql, EXECUTABLE_SQL_REQUIRED);
    if (new HashSet<>(names).size() != names.size()) {
      throw new IllegalArgumentException(DUPLICATE_PARAMETER_NAME);
    }
    return new SqlInspection(Verdict.ACCEPT, null, names, executableSql);
  }

  /**
   * 거부한다.
   *
   * @throws NullPointerException reason 이 null 이면
   */
  public static SqlInspection reject(SqlRejectionReason reason) {
    Objects.requireNonNull(reason, "reason");
    return new SqlInspection(Verdict.REJECT, reason, List.of(), null);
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

  /**
   * 실행할 글. 검사한 DB 종류에서만 뜻이 있다: 주석의 규칙은 종류마다 다르다.
   *
   * @throws IllegalStateException 거부했으면 (메시지는 고정)
   */
  public String executableSql() {
    if (executableSql == null) {
      throw new IllegalStateException(REJECTED);
    }
    return executableSql;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof SqlInspection that
        && verdict == that.verdict
        && reason == that.reason
        && parameterNames.equals(that.parameterNames)
        && Objects.equals(executableSql, that.executableSql);
  }

  @Override
  public int hashCode() {
    return Objects.hash(verdict, reason, parameterNames, executableSql);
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
