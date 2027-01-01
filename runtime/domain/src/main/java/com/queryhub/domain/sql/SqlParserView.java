package com.queryhub.domain.sql;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * SQL 파서에게 보일 글 (P2-04 cycle 2, 사람의 결정 Q3). {@link NamedParameterSql#parserView()} 로 만든다. 바꿀 수 없는
 * 값이다.
 *
 * <p>왜 있는가: SQL 파서(검사기의 JSqlParser)는 주석과 문자열의 경계를 DB 와 다르게 읽는다 (중첩 블록 주석, MariaDB 의 {@code --x},
 * PostgreSQL 의 {@code E'\''}, Oracle 의 q-quote, 줄 주석을 끝내는 {@code \r}). 그래서 원문을 그대로 주면 DB 가 실행하는 코드가
 * 파서에게는 주석이나 문자열 안에 숨는다. 이 글은 방언을 아는 렉서({@link NamedParameterSql})가 본 경계로 만든다: 파서는 DB 가 코드로 보는 것만
 * 코드로 본다. 실행하는 글({@link NamedParameterSql#sqlWithoutComments()})로 만들므로 파서가 보는 코드는 드라이버에 보내는 코드와 같다
 * (P2-07a, 사람의 결정 Q11).
 *
 * <p>만드는 규칙 (렉서가 적은 구간을 앞에서 뒤로):
 *
 * <ul>
 *   <li>주석은 이 글을 만들기 전에 이미 같은 길이의 공백이다. 남긴 힌트(<code>&#47;*+ … *&#47;</code>) 하나 → 공백 하나.
 *   <li>문자열 하나 (보통 {@code '...'}, MariaDB 의 {@code "..."}, PostgreSQL 의 {@code E'...'}·달러 인용,
 *       Oracle 의 {@code q'...'}·{@code nq'...'}) → {@link #LITERAL_PLACEHOLDER}. 접두사 {@code E},
 *       {@code q}, {@code nq} 는 렉서의 토큰에 들어 있어 함께 바뀐다. 렉서가 따로 읽는 접두사 낱말({@code N}, {@code X}, {@code
 *       B}, {@code _utf8mb4}, {@code DATE}, {@code INTERVAL} 등)은 코드로 남는다.
 *   <li>따옴표 식별자 ({@code "..."}, MariaDB 의 {@code `...`}, SQL Server 의 {@code [...]}) → 그대로. 단 내용에
 *       따옴표·괄호 글자({@code ' " ` [ ]}), 역슬래시, 제어 문자, 주석을 여닫는 글자({@code --}, {@code /*}, <code>*&#47;
 *       </code>, {@code //})가 있으면 {@link Problem#UNSAFE_QUOTED_IDENTIFIER} (두 번 쓴 구분자도 여기에 걸린다).
 *   <li>코드의 줄 바꿈과 탭: LF, CR, 탭은 하나마다 공백 하나 (P2-06a, D-P206-4, D-P206-5). JSqlParser 5.4 는 이어진 LF
 *       셋과, 앞뒤가 LF 인 {@code GO} 와 {@code /} 를 {@code ;} 와 같은 문장 구분자로 읽는다. 네 DB 의 서버에는 그런 구분자가 없다. 또
 *       {@code NEXT VALUE FOR} 를 낱말 사이가 공백일 때만 토큰 하나로 읽어서, 탭으로 나눈 시퀀스의 다음 값을 열과 {@code FOR} 절로 읽는다.
 *       공백, 탭, LF, CR 이 이 파서가 건너뛰는 글자의 전부다. 글자 수가 같으므로 뒤의 위치는 바뀌지 않는다. 따옴표 식별자의 내용에 든 것은 바꾸지 않고 위의
 *       규칙(제어 문자)으로 거부한다.
 *   <li>그 밖의 글자 (코드, 공백, 매개변수 {@code :name}) → 그대로.
 *   <li>보호 구간(바꾼 문자열과 남긴 식별자) 두 개가 붙어 있으면 사이에 공백 하나를 넣는다: 파서가 두 토큰을 하나({@code '0''0'})로 읽지 않게.
 *   <li>POSTGRESQL 의 유니코드 이스케이프 ({@code U&"..."}, {@code U&'...'}, 코드 안의 글 {@code UESCAPE}, 대소문자
 *       무시, 낱말 경계는 보지 않는다) → {@link Problem#UNICODE_ESCAPE}. 서버는 이스케이프를 푼 이름을 쓰므로 이름 검사가 그 이름을 볼 수
 *       없다.
 * </ul>
 *
 * <p>{@link #spans()} 는 결과 글 안의 보호 구간이다: 파서 쪽은 이 구간 밖(코드)에서 자기만의 주석·인용 시작을 찾고, 파서의 토큰 경계를 이 구간과 맞춰
 * 볼 수 있다.
 *
 * <p>SQL 은 로그에 남기지 않는다: {@link #toString()} 은 길이와 개수만 보이고, 예외 메시지는 고정이다.
 */
public final class SqlParserView {

  /**
   * 문자열 하나를 바꾸는 글. 내용 {@code 0} 에는 따옴표, 역슬래시, 주석 글자가 없다. 10 진수·16 진수·2 진수 숫자 하나이므로 접두사 낱말이
   * 붙어도({@code N'0'}, {@code X'0'}, {@code B'0'}, {@code DATE '0'}) 네 방언과 파서 모두 문자열 하나로 읽는다. 빈 문자열
   * {@code ''} 는 쓰지 않는다: 파서의 Oracle q-quote 규칙은 {@code q''...''} 처럼 {@code '} 를 구분자로 받아 뒤의 코드를 삼킨다.
   */
  public static final String LITERAL_PLACEHOLDER = "'0'";

  static final String NOT_AVAILABLE = "파서용 글을 만들 수 없는 SQL 이다.";
  static final String SPAN_KIND_REQUIRED = "구간의 종류는 null 이 아니어야 한다.";
  static final String SPAN_RANGE = "구간은 0 이상에서 시작하고 시작보다 앞에서 끝나지 않아야 한다.";

  /** 파서용 글을 만들 수 없는 까닭. 검사기는 둘 다 렉서 오류로 거부한다. */
  public enum Problem {

    /**
     * POSTGRESQL 의 유니코드 이스케이프: {@code U&} 바로 뒤의 {@code "} 나 {@code '}, 또는 코드 안의 낱말 {@code UESCAPE}.
     * 서버는 {@code U&"pg_sl\0065ep"} 를 {@code pg_sleep} 으로 읽는다.
     */
    UNICODE_ESCAPE,

    /** 따옴표 식별자의 내용에 따옴표·괄호 글자, 역슬래시, 제어 문자, 주석을 여닫는 글자가 있다. */
    UNSAFE_QUOTED_IDENTIFIER
  }

  /** 보호 구간의 종류. */
  public enum SpanKind {

    /** 문자열을 바꾼 {@link #LITERAL_PLACEHOLDER}. */
    LITERAL,

    /** 그대로 남긴 따옴표 식별자 (구분자 포함). */
    QUOTED_IDENTIFIER
  }

  /**
   * 파서용 글 안의 보호 구간 하나 (UTF-16 인덱스, 끝은 포함하지 않는다).
   *
   * @param kind 종류
   * @param start 시작
   * @param end 끝
   */
  public record Span(SpanKind kind, int start, int end) {

    /**
     * @throws NullPointerException kind 가 null 이면
     * @throws IllegalArgumentException start 가 음수이거나 end 가 start 보다 작으면
     */
    public Span {
      Objects.requireNonNull(kind, SPAN_KIND_REQUIRED);
      if (start < 0 || end < start) {
        throw new IllegalArgumentException(SPAN_RANGE);
      }
    }
  }

  private final String text;
  private final Problem problem;
  private final List<Span> spans;
  private final List<ParameterOccurrence> parameters;

  private SqlParserView(
      String text, Problem problem, List<Span> spans, List<ParameterOccurrence> parameters) {
    this.text = text;
    this.problem = problem;
    this.spans = List.copyOf(spans);
    this.parameters = List.copyOf(parameters);
  }

  /**
   * 렉서가 적은 구간으로 글을 만든다.
   *
   * @param sql 주석을 공백으로 바꾼 글
   * @param lexerSpans {@link SqlLexer#SPAN_HINT} 등의 종류, 시작, 끝이 차례로 놓인 정수들 (나오는 순서)
   * @param occurrences 렉서가 찾은 매개변수, {@code sql} 의 위치로 (나오는 순서)
   */
  static SqlParserView build(
      DatabaseType type, String sql, int[] lexerSpans, List<ParameterOccurrence> occurrences) {
    boolean postgreSql = type == DatabaseType.POSTGRESQL;
    StringBuilder out = new StringBuilder(sql.length() + 16);
    List<Span> spans = new ArrayList<>();
    List<ParameterOccurrence> parameters = new ArrayList<>(occurrences.size());
    int copied = 0;
    int lastProtectedEnd = -1;
    for (int i = 0; i + 2 < lexerSpans.length; i += 3) {
      int kind = lexerSpans[i];
      int start = lexerSpans[i + 1];
      int end = lexerSpans[i + 2];
      if (postgreSql && hasUnicodeEscapeWord(sql, copied, start)) {
        return problem(Problem.UNICODE_ESCAPE);
      }
      addParameters(parameters, occurrences, start, out.length() - copied);
      appendCode(out, sql, copied, start);
      copied = end;
      if (kind == SqlLexer.SPAN_HINT) {
        out.append(' ');
        continue;
      }
      if (postgreSql && afterUnicodePrefix(sql, start)) {
        return problem(Problem.UNICODE_ESCAPE);
      }
      if (kind == SqlLexer.SPAN_QUOTED_IDENTIFIER && !isSafeIdentifierContent(sql, start, end)) {
        return problem(Problem.UNSAFE_QUOTED_IDENTIFIER);
      }
      if (out.length() == lastProtectedEnd) {
        out.append(' ');
      }
      int viewStart = out.length();
      if (kind == SqlLexer.SPAN_LITERAL) {
        out.append(LITERAL_PLACEHOLDER);
        spans.add(new Span(SpanKind.LITERAL, viewStart, out.length()));
      } else {
        out.append(sql, start, end);
        spans.add(new Span(SpanKind.QUOTED_IDENTIFIER, viewStart, out.length()));
      }
      lastProtectedEnd = out.length();
    }
    if (postgreSql && hasUnicodeEscapeWord(sql, copied, sql.length())) {
      return problem(Problem.UNICODE_ESCAPE);
    }
    addParameters(parameters, occurrences, sql.length(), out.length() - copied);
    appendCode(out, sql, copied, sql.length());
    return new SqlParserView(out.toString(), null, spans, parameters);
  }

  /** {@code codeEnd} 앞에서 시작하는 매개변수를 이 글의 위치({@code shift} 만큼 옮긴 자리)로 옮겨 적는다. 매개변수는 모두 코드에 있다. */
  private static void addParameters(
      List<ParameterOccurrence> parameters,
      List<ParameterOccurrence> occurrences,
      int codeEnd,
      int shift) {
    while (parameters.size() < occurrences.size()
        && occurrences.get(parameters.size()).start() < codeEnd) {
      ParameterOccurrence occurrence = occurrences.get(parameters.size());
      parameters.add(
          new ParameterOccurrence(
              occurrence.name(),
              occurrence.start() + shift,
              occurrence.end() + shift,
              occurrence.soleInListItem()));
    }
  }

  /** 코드 {@code [from, to)} 를 옮긴다. LF, CR, 탭은 하나마다 공백 하나로 바꾼다. */
  private static void appendCode(StringBuilder out, String sql, int from, int to) {
    for (int i = from; i < to; i++) {
      char c = sql.charAt(i);
      out.append(c == '\n' || c == '\r' || c == '\t' ? ' ' : c);
    }
  }

  private static SqlParserView problem(Problem problem) {
    return new SqlParserView(null, problem, List.of(), List.of());
  }

  /**
   * {@code quote} 의 여는 따옴표 바로 앞이 {@code U&} 나 {@code u&} 인지 (PostgreSQL 의 {@code xui}·{@code xus}).
   */
  private static boolean afterUnicodePrefix(String sql, int quote) {
    if (quote < 2 || sql.charAt(quote - 1) != '&') {
      return false;
    }
    char u = sql.charAt(quote - 2);
    return u == 'u' || u == 'U';
  }

  /** 코드 {@code [from, to)} 안에 {@code UESCAPE} 가 있는지 (대소문자 무시, 낱말 경계는 보지 않는다: 닫힌 쪽). */
  private static boolean hasUnicodeEscapeWord(String sql, int from, int to) {
    String word = "uescape";
    for (int i = from; i + word.length() <= to; i++) {
      if (sql.regionMatches(true, i, word, 0, word.length())) {
        return true;
      }
    }
    return false;
  }

  /** 따옴표 식별자 {@code [start, end)} (구분자 포함)의 내용이 파서에게 그대로 보여도 되는지. 닫히지 않은 식별자는 렉서 오류라 여기에 오지 않는다. */
  private static boolean isSafeIdentifierContent(String sql, int start, int end) {
    int contentEnd = end - 1;
    for (int i = start + 1; i < contentEnd; i++) {
      char c = sql.charAt(i);
      if (c == '\'' || c == '"' || c == '`' || c == '[' || c == ']' || c == '\\') {
        return false;
      }
      if (Character.isISOControl(c)) {
        return false;
      }
      char next = i + 1 < contentEnd ? sql.charAt(i + 1) : '\0';
      if ((c == '-' && next == '-')
          || (c == '/' && (next == '*' || next == '/'))
          || (c == '*' && next == '/')) {
        return false;
      }
    }
    return true;
  }

  /** 만들 수 없었던 까닭. 비어 있으면 {@link #text()} 를 쓸 수 있다. */
  public Optional<Problem> problem() {
    return Optional.ofNullable(problem);
  }

  /**
   * 파서에게 줄 글.
   *
   * @throws IllegalStateException {@link #problem()} 이 있으면 (메시지는 고정)
   */
  public String text() {
    if (problem != null) {
      throw new IllegalStateException(NOT_AVAILABLE);
    }
    return text;
  }

  /** {@link #text()} 안의 보호 구간, 앞에서부터. 문제가 있으면 비어 있다. */
  public List<Span> spans() {
    return spans;
  }

  /** 렉서가 찾은 매개변수, 앞에서부터. 위치는 {@link #text()} 의 것이다 (P2-07a). 문제가 있으면 비어 있다. */
  public List<ParameterOccurrence> parameters() {
    return parameters;
  }

  /** 글은 보이지 않는다 (길이와 개수, 문제만). */
  @Override
  public String toString() {
    return "SqlParserView[textLength="
        + (text == null ? 0 : text.length())
        + ", spanCount="
        + spans.size()
        + ", problem="
        + problem
        + "]";
  }
}
