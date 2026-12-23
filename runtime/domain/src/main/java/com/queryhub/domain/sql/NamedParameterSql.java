package com.queryhub.domain.sql;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 이름 붙은 매개변수({@code :name})를 찾은 SQL (P2-03 F1, 사람의 결정 R2·R3). {@link #parse} 로 만들고, {@link #toJdbc}
 * 로 {@code ?} 를 쓰는 JDBC 문장으로 바꾼다. 바꿀 수 없는 값이다.
 *
 * <p>읽기: 방언({@link DatabaseType})의 문자열, 따옴표 식별자, 주석 밖에서 {@code :} 바로 뒤의 이름을 찾는다 ({@link
 * ParameterName} 규칙). {@code ::} 는 연산자다 (PostgreSQL 형 변환, SQL Server 정적 메서드). 그 밖의 매개변수 모양({@code
 * ?}, {@code :1}, {@code $1}), 규칙을 어긴 이름, 닫히지 않은 문자열·주석 같은 SQL 의 오류는 예외가 아니라 발견 사항({@link
 * SqlLexFinding})이다. 그래서 저장할 때 모든 문제를 한 번에 알릴 수 있다. 문장 구분자({@code ;})와 문장 수도 센다.
 *
 * <p>바꾸기: 하나짜리 매개변수는 {@code ?} 하나, 모음 매개변수는 원소 수만큼의 {@code ?} 를 {@code ", "} 로 이은 것이 되고 나머지 글자는 그대로
 * 옮긴다. 모음 매개변수는 {@code IN (...)} 목록의 유일한 항목으로만 쓸 수 있다 (R3). 상한: 모음 하나에 {@value
 * #MAX_COLLECTION_SIZE} 개, 한 번에 묶는 값 {@value #MAX_BINDS_PER_CALL} 개.
 *
 * <p>SQL 은 로그에 남기지 않는다: {@link #toString()} 은 길이와 개수만 보이고, 모든 예외 메시지는 SQL, 이름, 값이 없는 고정 문장이다.
 */
public final class NamedParameterSql {

  /** 매개변수 이름의 최대 길이 (R2). */
  public static final int MAX_NAME_LENGTH = 64;

  /** 모음 매개변수 하나의 최대 원소 수 (R3, Oracle 의 IN 목록 상한). */
  public static final int MAX_COLLECTION_SIZE = 1_000;

  /** 한 번의 실행에 묶는 값의 최대 수 (R3, SQL Server 의 매개변수 상한 아래). */
  public static final int MAX_BINDS_PER_CALL = 2_000;

  static final String HAS_FINDINGS = "발견 사항이 있는 SQL 은 JDBC 문장으로 바꾸지 않는다.";
  static final String NO_PARSER_VIEW = "렉서 오류나 실행되는 주석이 있는 SQL 은 파서용 글을 만들지 않는다.";
  static final String COLLECTION_ENTRY_REQUIRED = "모음 매개변수의 이름과 원소 수는 null 이 아니어야 한다.";
  static final String UNKNOWN_COLLECTION = "모음 매개변수로 준 이름이 SQL 에 없다.";
  static final String COLLECTION_TOO_SMALL = "모음 매개변수의 원소 수는 1 이상이어야 한다.";
  static final String COLLECTION_TOO_LARGE = "모음 매개변수의 원소 수는 " + MAX_COLLECTION_SIZE + " 이하여야 한다.";
  static final String COLLECTION_NOT_SOLE_IN_LIST = "모음 매개변수는 IN 목록의 유일한 항목으로만 쓸 수 있다.";
  static final String TOO_MANY_BINDS = "한 번에 묶는 값은 " + MAX_BINDS_PER_CALL + " 개 이하여야 한다.";

  private static final String COLLECTION_SEPARATOR = ", ";

  private final DatabaseType databaseType;
  private final String sql;
  private final List<ParameterOccurrence> occurrences;
  private final List<ParameterName> parameterNames;
  private final List<SqlLexFinding> findings;
  private final int separatorCount;
  private final int statementCount;

  /** 렉서가 적은 주석·문자열·따옴표 식별자의 구간 ({@link SqlLexer#SPAN_COMMENT} 등, 시작, 끝이 차례로). 밖으로 내지 않는다. */
  private final int[] spans;

  NamedParameterSql(
      DatabaseType databaseType,
      String sql,
      List<ParameterOccurrence> occurrences,
      List<SqlLexFinding> findings,
      int separatorCount,
      int statementCount,
      int[] spans) {
    this.databaseType = databaseType;
    this.sql = sql;
    this.occurrences = List.copyOf(occurrences);
    this.findings = List.copyOf(findings);
    this.separatorCount = separatorCount;
    this.statementCount = statementCount;
    this.spans = spans.clone();
    Set<ParameterName> names = new LinkedHashSet<>();
    for (ParameterOccurrence occurrence : this.occurrences) {
      names.add(occurrence.name());
    }
    this.parameterNames = List.copyOf(names);
  }

  /**
   * SQL 을 방언의 규칙으로 한 번 읽는다. SQL 의 오류는 예외가 아니라 {@link #findings()} 에 남는다.
   *
   * @throws NullPointerException type 이나 sql 이 null 이면
   */
  public static NamedParameterSql parse(DatabaseType type, String sql) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(sql, "sql");
    return new SqlLexer(type, sql).scan();
  }

  /** 읽을 때 쓴 방언. */
  public DatabaseType databaseType() {
    return databaseType;
  }

  /** 읽은 SQL 그대로. */
  public String sql() {
    return sql;
  }

  /** 매개변수가 쓰인 자리, 나오는 순서대로. 같은 이름이 여러 번 쓰이면 여러 개다. */
  public List<ParameterOccurrence> occurrences() {
    return occurrences;
  }

  /** 서로 다른 매개변수 이름, 처음 나온 순서대로. */
  public List<ParameterName> parameterNames() {
    return parameterNames;
  }

  /** 발견 사항, 나오는 순서대로. 비어 있어야 {@link #toJdbc} 를 쓸 수 있다. */
  public List<SqlLexFinding> findings() {
    return findings;
  }

  /**
   * 문자열, 따옴표 식별자, 주석 밖의 {@code ;} 의 수.
   *
   * <p>한 문장만 받는 검사에 쓰려면 {@link SqlLexFindingKind#EXECUTABLE_COMMENT} 와 렉서 오류({@link
   * #hasLexicalErrors()})도 거부해야 한다: 렉서는 MariaDB 의 실행되는 주석({@code /*!...*}{@code /}) 안을 보지 않으므로 그 안의
   * 문장은 세지 않고, 닫히지 않은 문자열·주석 뒤도 세지 않는다.
   */
  public int separatorCount() {
    return separatorCount;
  }

  /**
   * {@code ;} 로 나눈 구간 가운데 공백과 주석이 아닌 글자가 하나라도 있는 구간의 수.
   *
   * <p>{@link #separatorCount()} 와 같이, 한 문장만 받는 검사에 쓰려면 {@link
   * SqlLexFindingKind#EXECUTABLE_COMMENT} 와 렉서 오류도 거부해야 한다. 예: MARIADB {@code SELECT 1; /*!50000
   * DROP TABLE t *}{@code /} 는 문장 1 개로 세지만 서버는 주석 안의 문장도 실행한다.
   */
  public int statementCount() {
    return statementCount;
  }

  /** 발견 사항이 하나라도 있으면 true. */
  public boolean hasFindings() {
    return !findings.isEmpty();
  }

  /** 끝까지 읽을 수 없게 한 오류({@link SqlLexFindingKind#isLexicalError()})가 하나라도 있으면 true. */
  public boolean hasLexicalErrors() {
    for (SqlLexFinding finding : findings) {
      if (finding.kind().isLexicalError()) {
        return true;
      }
    }
    return false;
  }

  /**
   * SQL 파서에게 보일 글을 만든다 (P2-04 cycle 2, 사람의 결정 Q3, {@link SqlParserView}). 이 렉서가 주석으로 본 자리는 공백 하나,
   * 문자열로 본 자리는 {@link SqlParserView#LITERAL_PLACEHOLDER} 가 되고, 나머지 글자(코드, 따옴표 식별자, 매개변수)는 그대로다.
   * 실행하는 SQL 은 언제나 {@link #sql()} 이다: 이 글은 검사에만 쓴다.
   *
   * @throws IllegalStateException 렉서 오류({@link #hasLexicalErrors()})나 MariaDB 의 실행되는 주석({@link
   *     SqlLexFindingKind#EXECUTABLE_COMMENT})이 있으면. 그런 SQL 은 렉서가 DB 와 같은 경계를 보았다고 말할 수 없다. 메시지는
   *     고정이고 SQL 을 담지 않는다
   */
  public SqlParserView parserView() {
    if (hasLexicalErrors()) {
      throw new IllegalStateException(NO_PARSER_VIEW);
    }
    for (SqlLexFinding finding : findings) {
      if (finding.kind() == SqlLexFindingKind.EXECUTABLE_COMMENT) {
        throw new IllegalStateException(NO_PARSER_VIEW);
      }
    }
    return SqlParserView.build(databaseType, sql, spans);
  }

  /** 모음 매개변수가 없을 때의 {@link #toJdbc(Map)}. */
  public JdbcSql toJdbc() {
    return toJdbc(Map.of());
  }

  /**
   * 이름 붙은 매개변수를 {@code ?} 로 바꾼다 (F7). 하나짜리 매개변수는 쓰인 자리마다 {@code ?} 하나와 자리 하나가 되고, 모음 매개변수는 쓰인 자리마다
   * 원소 수만큼의 {@code ?} 와 자리가 된다.
   *
   * @param collectionSizes 모음 매개변수의 이름과 원소 수. 여기에 없는 이름은 하나짜리다
   * @throws NullPointerException collectionSizes 가 null 이면
   * @throws IllegalStateException 발견 사항이 하나라도 있으면
   * @throws IllegalArgumentException 이름이나 원소 수가 null 이면, 이름이 SQL 에 없으면, 원소 수가 1 보다 작거나 {@value
   *     #MAX_COLLECTION_SIZE} 보다 크면, 모음 매개변수가 IN 목록의 유일한 항목이 아닌 자리에 쓰였으면, 묶을 값이 {@value
   *     #MAX_BINDS_PER_CALL} 개보다 많으면. 메시지는 고정이고 SQL, 이름, 값을 담지 않는다
   */
  public JdbcSql toJdbc(Map<String, Integer> collectionSizes) {
    Objects.requireNonNull(collectionSizes, "collectionSizes");
    if (hasFindings()) {
      throw new IllegalStateException(HAS_FINDINGS);
    }
    Map<String, Integer> sizes = new HashMap<>();
    Set<String> known = new LinkedHashSet<>();
    for (ParameterName name : parameterNames) {
      known.add(name.value());
    }
    for (Map.Entry<String, Integer> entry : collectionSizes.entrySet()) {
      String name = entry.getKey();
      Integer size = entry.getValue();
      if (name == null || size == null) {
        throw new IllegalArgumentException(COLLECTION_ENTRY_REQUIRED);
      }
      if (!known.contains(name)) {
        throw new IllegalArgumentException(UNKNOWN_COLLECTION);
      }
      if (size < 1) {
        throw new IllegalArgumentException(COLLECTION_TOO_SMALL);
      }
      if (size > MAX_COLLECTION_SIZE) {
        throw new IllegalArgumentException(COLLECTION_TOO_LARGE);
      }
      sizes.put(name, size);
    }
    long bindCount = 0;
    for (ParameterOccurrence occurrence : occurrences) {
      Integer size = sizes.get(occurrence.name().value());
      if (size == null) {
        bindCount++;
      } else if (!occurrence.soleInListItem()) {
        throw new IllegalArgumentException(COLLECTION_NOT_SOLE_IN_LIST);
      } else {
        bindCount += size;
      }
    }
    if (bindCount > MAX_BINDS_PER_CALL) {
      throw new IllegalArgumentException(TOO_MANY_BINDS);
    }
    return rewrite(sizes, (int) bindCount);
  }

  /** 검사를 마친 뒤 매개변수 자리 사이의 글자를 그대로 옮기며 {@code ?} 를 넣는다. */
  private JdbcSql rewrite(Map<String, Integer> sizes, int bindCount) {
    StringBuilder out = new StringBuilder(sql.length() + bindCount * COLLECTION_SEPARATOR.length());
    List<BindSlot> slots = new ArrayList<>(bindCount);
    int copied = 0;
    for (ParameterOccurrence occurrence : occurrences) {
      out.append(sql, copied, occurrence.start());
      Integer size = sizes.get(occurrence.name().value());
      if (size == null) {
        out.append('?');
        slots.add(BindSlot.scalar(occurrence.name()));
      } else {
        for (int index = 0; index < size; index++) {
          if (index > 0) {
            out.append(COLLECTION_SEPARATOR);
          }
          out.append('?');
          slots.add(BindSlot.element(occurrence.name(), index));
        }
      }
      copied = occurrence.end();
    }
    out.append(sql, copied, sql.length());
    return new JdbcSql(out.toString(), slots);
  }

  /** SQL 과 이름은 보이지 않는다 (길이와 개수만). */
  @Override
  public String toString() {
    return "NamedParameterSql[databaseType="
        + databaseType
        + ", sqlLength="
        + sql.length()
        + ", occurrenceCount="
        + occurrences.size()
        + ", parameterNameCount="
        + parameterNames.size()
        + ", findingCount="
        + findings.size()
        + ", separatorCount="
        + separatorCount
        + ", statementCount="
        + statementCount
        + "]";
  }
}
