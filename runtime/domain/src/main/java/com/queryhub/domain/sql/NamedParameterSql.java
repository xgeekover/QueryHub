package com.queryhub.domain.sql;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
 * <p>주석 (P2-07a, 사람의 결정 Q11 「주석을 빼고 보내기」): 원문을 읽어 주석을 찾은 다음, 주석을 같은 길이의 공백으로 바꾼 글({@link
 * #sqlWithoutComments()})을 다시 읽는다. 매개변수, 파서용 글, JDBC 문장은 모두 그 글의 것이다: <b>검사하는 글과 드라이버에 보내는 글이
 * 같다.</b> 드라이버가 주석의 경계를 다르게 읽어 주석을 코드로 만드는 일이 없다. 주석 안의 LF 와 CR 은 남기므로 위치가 원문과 같다. DB 의 힌트({@code
 * SELECT} 바로 뒤의 <code>&#47;*+ … *&#47;</code>, {@link SqlLexer})는 남긴다. 다시 읽은 글에 남긴 힌트가 아닌 주석이 있거나
 * 매개변수가 원문과 다르면 {@link SqlLexFindingKind#COMMENT_NOT_REMOVABLE} 이다. POSTGRESQL 에서 주석을 빼면 두 문자열이
 * 이어지는 글도 그렇다 (렉서가 본다). 저장하는 것은 원문({@link #sql()})이다.
 *
 * <p>바꾸기: 하나짜리 매개변수는 {@code ?} 하나, 모음 매개변수는 원소 수만큼의 {@code ?} 를 {@code ", "} 로 이은 것이 된다. 이름, 숫자,
 * 문자열, 따옴표 식별자, 다른 {@code ?} 가 {@code ?} 에 붙게 되는 자리에는 그 사이에 공백 하나를 넣는다 ({@code LIKE:p} 는 {@code
 * LIKE ?}, P2-07a). ORACLE 은 {@code ?} 마다 바로 뒤에 공백 하나를 둔다. 나머지 글자는 그대로 옮긴다. 모음 매개변수는 {@code IN
 * (...)} 목록의 유일한 항목으로만 쓸 수 있다 (R3). 상한: 모음 하나에 {@value #MAX_COLLECTION_SIZE} 개, 한 번에 묶는 값 {@value
 * #MAX_BINDS_PER_CALL} 개.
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
  static final String NOT_READABLE = "렉서 오류나 실행되는 주석이 있는 SQL 은 주석을 뺀 글도 파서용 글도 만들지 않는다.";
  static final String COLLECTION_ENTRY_REQUIRED = "모음 매개변수의 이름과 원소 수는 null 이 아니어야 한다.";
  static final String UNKNOWN_COLLECTION = "모음 매개변수로 준 이름이 SQL 에 없다.";
  static final String COLLECTION_TOO_SMALL = "모음 매개변수의 원소 수는 1 이상이어야 한다.";
  static final String COLLECTION_TOO_LARGE = "모음 매개변수의 원소 수는 " + MAX_COLLECTION_SIZE + " 이하여야 한다.";
  static final String COLLECTION_NOT_SOLE_IN_LIST = "모음 매개변수는 IN 목록의 유일한 항목으로만 쓸 수 있다.";
  static final String TOO_MANY_BINDS = "한 번에 묶는 값은 " + MAX_BINDS_PER_CALL + " 개 이하여야 한다.";

  private static final String COLLECTION_SEPARATOR = ", ";
  private static final String ORACLE_COLLECTION_SEPARATOR = " , ";

  /** {@link #rewrite} 가 묶는 값 하나마다 늘릴 수 있는 글자 수의 상한 (ORACLE 의 {@code " , ?"}). */
  private static final int MAX_GROWTH_PER_BIND = 4;

  private final DatabaseType databaseType;
  private final String sql;
  private final String sqlWithoutComments;
  private final List<ParameterOccurrence> occurrences;
  private final List<ParameterName> parameterNames;
  private final List<SqlLexFinding> findings;
  private final int separatorCount;
  private final int statementCount;

  /** 렉서가 주석을 뺀 글에서 적은 구간 ({@link SqlLexer#SPAN_HINT} 등, 시작, 끝이 차례로). 밖으로 내지 않는다. */
  private final int[] spans;

  private NamedParameterSql(
      DatabaseType databaseType,
      String sql,
      String sqlWithoutComments,
      SqlReading reading,
      List<SqlLexFinding> findings) {
    this.databaseType = databaseType;
    this.sql = sql;
    this.sqlWithoutComments = sqlWithoutComments;
    this.occurrences = List.copyOf(reading.occurrences());
    this.findings = List.copyOf(findings);
    this.separatorCount = reading.separatorCount();
    this.statementCount = reading.statementCount();
    this.spans = reading.spans();
    Set<ParameterName> names = new LinkedHashSet<>();
    for (ParameterOccurrence occurrence : this.occurrences) {
      names.add(occurrence.name());
    }
    this.parameterNames = List.copyOf(names);
  }

  /**
   * SQL 을 방언의 규칙으로 읽는다: 원문을 한 번, 주석을 공백으로 바꾼 글을 한 번. SQL 의 오류는 예외가 아니라 {@link #findings()} 에 남는다. 두
   * 읽기의 것을 모두 담는다.
   *
   * @throws NullPointerException type 이나 sql 이 null 이면
   */
  public static NamedParameterSql parse(DatabaseType type, String sql) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(sql, "sql");
    SqlReading original = SqlLexer.original(type, sql).scan();
    String text = blankComments(sql, original.spans());
    SqlReading reading = SqlLexer.withoutComments(type, text).scan();
    List<SqlLexFinding> findings = merge(original.findings(), reading.findings());
    int changedAt = readsDifferently(original, reading);
    if (changedAt >= 0) {
      findings =
          merge(
              findings,
              List.of(new SqlLexFinding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, changedAt)));
    }
    return new NamedParameterSql(type, sql, text, reading, findings);
  }

  /** 남길 힌트가 아닌 주석을 같은 길이의 공백으로 바꾼다. 그 안의 LF 와 CR 은 남긴다. 주석이 없으면 받은 글 그대로다. */
  private static String blankComments(String sql, int[] spans) {
    StringBuilder text = null;
    for (int i = 0; i < spans.length; i += 3) {
      if (spans[i] != SqlLexer.SPAN_COMMENT) {
        continue;
      }
      if (text == null) {
        text = new StringBuilder(sql);
      }
      for (int at = spans[i + 1]; at < spans[i + 2]; at++) {
        char c = sql.charAt(at);
        if (c != '\n' && c != '\r') {
          text.setCharAt(at, ' ');
        }
      }
    }
    return text == null ? sql : text.toString();
  }

  /**
   * 주석을 뺀 글이 원문과 다르게 읽히는 첫 자리, 없으면 -1: 남길 힌트가 아닌 주석이 새로 생겼거나 (MariaDB 의 {@code 1--}<code>
   * &#47;**&#47;
   * </code>{@code 2} 는 {@code 1-- 2} 가 된다), 매개변수가 다르다. 빼서 뜻이 바뀌는 주석은 빼지 않고 거부한다 (닫힌 쪽).
   */
  static int readsDifferently(SqlReading original, SqlReading withoutComments) {
    int[] spans = withoutComments.spans();
    for (int i = 0; i < spans.length; i += 3) {
      if (spans[i] == SqlLexer.SPAN_COMMENT) {
        return spans[i + 1];
      }
    }
    List<ParameterOccurrence> before = original.occurrences();
    List<ParameterOccurrence> after = withoutComments.occurrences();
    for (int i = 0; i < Math.max(before.size(), after.size()); i++) {
      if (i >= before.size()) {
        return after.get(i).start();
      }
      if (i >= after.size() || !before.get(i).equals(after.get(i))) {
        return before.get(i).start();
      }
    }
    return -1;
  }

  /** 두 목록의 발견 사항을 위치 순서로 합친다. 같은 자리의 같은 종류는 하나만 남긴다. */
  private static List<SqlLexFinding> merge(List<SqlLexFinding> first, List<SqlLexFinding> second) {
    if (first.isEmpty()) {
      return second;
    }
    List<SqlLexFinding> merged = new ArrayList<>(second);
    Set<SqlLexFinding> known = new HashSet<>(second);
    for (SqlLexFinding finding : first) {
      if (known.add(finding)) {
        merged.add(finding);
      }
    }
    if (merged.size() == second.size()) {
      return second;
    }
    merged.sort(Comparator.comparingInt(SqlLexFinding::start));
    return merged;
  }

  /** 읽을 때 쓴 방언. */
  public DatabaseType databaseType() {
    return databaseType;
  }

  /** 읽은 SQL 그대로 (주석도 있다). 저장하고 보여 주는 글이다. 실행하는 글은 {@link #sqlWithoutComments()} 다. */
  public String sql() {
    return sql;
  }

  /**
   * 실행하는 글 (P2-07a, Q11): 주석을 같은 길이의 공백으로 바꾼 {@link #sql()}. 매개변수의 이름은 그대로이고, 주석 안에 있던 글자만 다르다. 남긴
   * 힌트와 주석 안의 LF·CR 은 그대로다. 매개변수의 자리({@link #occurrences()})는 두 글에서 같다.
   *
   * @throws IllegalStateException 렉서 오류({@link #hasLexicalErrors()})나 MariaDB 의 실행되는 주석({@link
   *     SqlLexFindingKind#EXECUTABLE_COMMENT})이 있으면 (메시지는 고정이고 SQL 을 담지 않는다)
   */
  public String sqlWithoutComments() {
    requireReadable();
    return sqlWithoutComments;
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
   * SQL 파서에게 보일 글을 {@link #sqlWithoutComments()} 로 만든다 (P2-04 cycle 2, 사람의 결정 Q3, {@link
   * SqlParserView}). 남긴 힌트는 공백 하나, 문자열로 본 자리는 {@link SqlParserView#LITERAL_PLACEHOLDER} 가 되고, 나머지
   * 글자(코드, 따옴표 식별자, 매개변수)는 그대로다. 이 글은 검사에만 쓴다.
   *
   * @throws IllegalStateException {@link #sqlWithoutComments()} 와 같다. 그런 SQL 은 렉서가 DB 와 같은 경계를 보았다고
   *     말할 수 없다
   */
  public SqlParserView parserView() {
    requireReadable();
    return SqlParserView.build(databaseType, sqlWithoutComments, spans, occurrences);
  }

  private void requireReadable() {
    for (SqlLexFinding finding : findings) {
      if (finding.kind().isLexicalError()
          || finding.kind() == SqlLexFindingKind.EXECUTABLE_COMMENT) {
        throw new IllegalStateException(NOT_READABLE);
      }
    }
  }

  /** 모음 매개변수가 없을 때의 {@link #toJdbc(Map)}. */
  public JdbcSql toJdbc() {
    return toJdbc(Map.of());
  }

  /**
   * {@link #sqlWithoutComments()} 의 이름 붙은 매개변수를 {@code ?} 로 바꾼다 (F7, 붙는 자리의 공백은 클래스 설명). 하나짜리 매개변수는
   * 쓰인 자리마다 {@code ?} 하나와 자리 하나가 되고, 모음 매개변수는 쓰인 자리마다 원소 수만큼의 {@code ?} 와 자리가 된다.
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

  /**
   * 검사를 마친 뒤 매개변수 자리 사이의 글자를 그대로 옮기며 {@code ?} 를 넣는다.
   *
   * <p>공백 (P2-07a): {@code ?} 의 바로 앞이 이름이나 숫자의 글자({@link SqlLexer#isWordPart}), 문자열이나 따옴표 식별자의 끝, 앞
   * 매개변수의 {@code ?} 이면 그 앞에, 바로 뒤가 문자열이나 따옴표 식별자의 시작이면 그 뒤에 공백 하나를 넣는다. 넣지 않으면 PgJDBC 가 보내는 {@code
   * LIKE$1} 을 서버가 이름 하나로 읽는다. 다른 글자 뒤에는 넣지 않는다: {@code -} 뒤에 넣으면 MariaDB 의 {@code 1--:b} 가 주석
   * {@code -- ?} 가 된다. 이름 뒤에 이름의 글자가 오는 일은 없다 (그 글자까지 이름이거나 {@link
   * SqlLexFindingKind#INVALID_PARAMETER_NAME} 이다).
   *
   * <p>ORACLE (Q11): {@code ?} 바로 뒤가 공백({@code ' '})이 아니면 공백 하나를 넣는다. ojdbc 는 번호를 붙일 때 어차피 {@code
   * :1 } 로 쓰므로 서버가 받는 글은 같은데, 붙어 있으면 뒤의 글자를 다르게 읽는다: {@code JSON_OBJECT('k' VALUE ?)} 의 괄호를 닫는 것으로
   * 보지 않고 (B2-R5), 줄 바꿈과 탭은 연산자로 읽는다.
   *
   * <p>길이: 자리 하나는 {@code :} 와 이름 한 글자 이상(2 글자 이상)이 {@code ?} 와 많아야 공백 둘(3 글자)로 바뀌므로 많아야 1 글자 늘고,
   * 모음의 둘째 원소부터는 {@code ", ?"} 의 3 글자, ORACLE 은 {@code " , ?"} 의 4 글자씩 는다. 그래서 결과는 언제나 원문의 길이와
   * {@code bindCount * 4} 의 합 아래다.
   */
  private JdbcSql rewrite(Map<String, Integer> sizes, int bindCount) {
    String text = sqlWithoutComments;
    boolean oracle = databaseType == DatabaseType.ORACLE;
    String separator = oracle ? ORACLE_COLLECTION_SEPARATOR : COLLECTION_SEPARATOR;
    StringBuilder out = new StringBuilder(text.length() + bindCount * MAX_GROWTH_PER_BIND);
    List<BindSlot> slots = new ArrayList<>(bindCount);
    int copied = 0;
    for (ParameterOccurrence occurrence : occurrences) {
      out.append(text, copied, occurrence.start());
      // ORACLE 의 앞 자리표에 붙은 자리표 앞에는 공백이 이미 있다.
      if (touchesBefore(occurrence.start(), copied) && out.charAt(out.length() - 1) != ' ') {
        out.append(' ');
      }
      Integer size = sizes.get(occurrence.name().value());
      if (size == null) {
        out.append('?');
        slots.add(BindSlot.scalar(occurrence.name()));
      } else {
        for (int index = 0; index < size; index++) {
          if (index > 0) {
            out.append(separator);
          }
          out.append('?');
          slots.add(BindSlot.element(occurrence.name(), index));
        }
      }
      copied = occurrence.end();
      if (oracle
          ? copied == text.length() || text.charAt(copied) != ' '
          : isQuotedSpanEdge(1, copied)) {
        out.append(' ');
      }
    }
    out.append(text, copied, text.length());
    return new JdbcSql(out.toString(), slots);
  }

  /**
   * {@code start} 에 놓을 {@code ?} 가 바로 앞의 이름, 숫자, 문자열, 따옴표 식별자, 또는 앞 매개변수의 {@code ?} 에 붙는지.
   *
   * @param previousEnd 앞 매개변수의 끝 (없으면 0)
   */
  private boolean touchesBefore(int start, int previousEnd) {
    return start > 0
        && (start == previousEnd
            || isQuotedSpanEdge(2, start)
            || SqlLexer.isWordPart(databaseType, sqlWithoutComments, start - 1));
  }

  /**
   * 문자열이나 따옴표 식별자가 {@code index} 에서 시작하거나({@code edge} 1) 끝나는지({@code edge} 2). 구간은 앞에서부터 놓여 있다.
   */
  private boolean isQuotedSpanEdge(int edge, int index) {
    int low = 0;
    int high = spans.length / 3 - 1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      int value = spans[3 * middle + edge];
      if (value == index) {
        return spans[3 * middle] != SqlLexer.SPAN_HINT;
      }
      if (value < index) {
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }
    return false;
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
