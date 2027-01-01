package com.queryhub.domain.sql;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 방언을 아는 이름 붙은 매개변수 스캐너 (P2-03 F1-F6). {@link NamedParameterSql#parse} 만 쓴다. 한 번 쓰고 버린다.
 *
 * <p>입력을 앞에서 뒤로 한 번만 읽는다 (O(n)). 정규식과 재귀를 쓰지 않는다: 중첩 블록 주석의 깊이는 정수 하나로 센다. 문자열, 따옴표 식별자, 주석, 달러 인용,
 * q-quote 안의 {@code :}, {@code ?}, {@code ;} 는 보지 않는다. SQL 의 오류는 발견 사항으로 남기고 예외를 던지지 않는다.
 *
 * <p>방언별 규칙 (각 서버의 기본 인용 모드를 가정한다):
 *
 * <ul>
 *   <li>모든 방언: {@code '...'} 문자열({@code ''} 는 따옴표 하나), {@code "..."} 따옴표 식별자({@code ""}), {@code
 *       --} 줄 주석, {@code /* *}{@code /} 블록 주석, {@code ::} 연산자.
 *   <li>MARIADB: {@code '...'} 와 {@code "..."} 는 백슬래시 이스케이프가 있는 문자열이다. {@code `...`} 식별자({@code
 *       ``}), {@code #} 줄 주석. {@code --} 는 뒤에 입력 끝이나 U+0000–U+0020, U+007F 가 올 때만 주석이다. {@code /*!}
 *       와 {@code /*M!} 은 실행되는 주석으로 표시한다.
 *   <li>POSTGRESQL: {@code E'...'} 는 백슬래시 이스케이프가 있고 표준 {@code '...'} 에서 백슬래시는 그냥 글자다. 달러 인용 {@code
 *       $$...$$}, {@code $tag$...$tag$} (식별자 글자 바로 뒤의 {@code $} 는 달러 인용을 열지 않는다). 블록 주석은 중첩된다. 식별자
 *       글자는 서버의 렉서(scan.l 의 {@code ident_cont})와 같이 ASCII 글자·숫자, {@code _}, {@code $} 와 ASCII 밖의 모든
 *       글자다. 그래서 ASCII 밖의 글자는 공백이 아니고, 그 바로 뒤의 {@code $tag$} 와 {@code E'} 는 달러 인용이나 {@code E} 문자열을
 *       열지 않는다. 문장을 나누고 {@code ?} 를 자리표로 바꾸는 것은 PgJDBC 42.7.14 ({@code org.postgresql.core.Parser})
 *       이고 그 규칙은 서버와 다르다({@code $} 앞과 태그 글자는 {@code Character.isJavaIdentifierPart/Start}, {@code
 *       E'} 는 {@code E} 앞이 {@code "}·ASCII 공백 다섯·연산자 글자일 때만, {@code /*}{@code /} 는 바로 닫힘, {@code
 *       {...}} 는 JDBC 이스케이프로 고쳐 씀). 렉서는 두 규칙을 모두 보고 다를 수 있는 자리에 {@code AMBIGUOUS_QUOTE} 를 남긴다:
 *       {@code $} 앞 글자나 태그 글자를 두 쪽이 다르게 읽을 때, 숫자·{@code $n}·닫힌 달러 인용 바로 뒤의 {@code $tag$}, 두 쪽이 다르게
 *       여는 {@code E'}, 숫자 바로 뒤의 {@code E'}, {@code ''} 뒤에 따옴표를 숨기는 역슬래시({@code \'})가 있는 E 문자열, 공백·줄
 *       주석만 지나 {@code '} 가 이어지는 E 문자열, {@code /*}{@code /}, 따옴표·주석 밖의 <code>&#123;</code>.
 *   <li>ORACLE: {@code q'X...X'}, {@code Q'}, {@code nq'}, {@code NQ'} (짝 구분자 {@code [] {} () <>} 나
 *       같은 글자). 블록 주석은 중첩되지 않는다. {@code q'}·{@code nq'}·{@code N'} 바로 앞이 글자·숫자가 아닌 ASCII 밖의 글자이면
 *       {@code AMBIGUOUS_QUOTE} 를 남긴다 (렉서는 식별자 글자로 보지 않지만 Oracle 은 볼 수 있다). 앞 글자는 코드 포인트로 본다(이모지 같은
 *       보조 평면의 글자 포함).
 *   <li>MSSQL: {@code [식별자]} ({@code ]]} 는 {@code ]} 하나). 블록 주석은 중첩된다.
 * </ul>
 *
 * <p>줄 주석의 끝 (P2-04 D-C3-1): POSTGRESQL 은 서버와 같이 {@code \n} 이나 {@code \r} 에서 끝난다. 다른 방언은 {@code \n}
 * 이나 CRLF 에서 끝나고, 그 안의 홀로 선 CR, VT, FF, NEL, LS, PS, NUL 마다 {@code AMBIGUOUS_COMMENT_END} 를 남긴다
 * (서버의 규칙은 MariaDB 가 {@code \n} 과 NUL, Oracle 이 {@code \n}, SQL Server 가 {@code \n} 과 {@code \r}
 * 이다. SQL Server 는 2022 에서 한 번 관찰했다, ADR-036 결정 11).
 *
 * <p>짝이 맞지 않는 서로게이트 (P2-04 C3-R1): 모든 방언에서 본 읽기와 따로 한 번 더 훑어, 문자열·주석 안을 포함해 그런 글자마다 {@code
 * UNPAIRED_SURROGATE} 를 남긴다. 드라이버는 SQL 을 UTF-8 바이트로 보내고 Java 는 그 글자를 {@code ?} 로 바꾸므로, 서버가 읽는 글이
 * 렉서가 읽은 글과 다르다.
 *
 * <p>두 번 읽는다 (P2-07a, 사람의 결정 Q11, {@link NamedParameterSql#parse}). 첫 읽기({@link #original})는 받은
 * 원문에서 주석을 찾고 위의 규칙을 본다. 둘째 읽기({@link #withoutComments})는 주석을 공백으로 바꾼 글, 곧 드라이버에 보낼 글에서 매개변수와 구간을
 * 찾고, JDBC 드라이버가 다르게 읽거나 고쳐 쓰는 자리(ADR-036 결정 13)마다 {@code AMBIGUOUS_QUOTE} 를 남긴다:
 *
 * <ul>
 *   <li>모든 방언: 따옴표·주석 밖의 <code>&#123;</code> (JDBC 이스케이프, 첫 읽기도 본다).
 *   <li>MSSQL: 문자열과 따옴표 식별자 안을 포함해 어디에든 있는 <code>&#123;</code>, 공백 여럿, {@code limit}(대소문자 무시).
 *       mssql-jdbc 는 그것을 {@code TOP} 으로 고쳐 쓰며 바로 앞의 글자를 지운다.
 *   <li>MARIADB: 글에 <code>&#123;</code> 가 있으면 코드의 {@code --x}, {@code //}, 남긴 힌트 바로 뒤의 {@code *} 와
 *       {@code /} ({@code NativeSql} 은 그것을 주석의 시작으로 읽는다).
 *   <li>ORACLE: {@link OracleDriverReading}.
 * </ul>
 *
 * <p>힌트 (Q11): 따옴표 없는 낱말 {@code SELECT} 바로 뒤(사이에 공백과 주석만)의 <code>&#47;*+ … *&#47;</code> 는 주석이지만
 * 남긴다 ({@link #SPAN_HINT}). POSTGRESQL 은 글의 맨 앞의 것도 남기고, MSSQL 에는 주석으로 쓰는 힌트가 없다. 내용에 주석을 여는 글자,
 * 중괄호, 백슬래시, 힌트 안에서 닫히지 않거나 서로 겹친 따옴표가 있는 힌트({@link #isKeptHintContent})와 ORACLE 의 그 자리의 {@code
 * --+} 에는 {@code COMMENT_NOT_REMOVABLE} 을 남긴다. 다른 자리의 <code>&#47;*+</code> 는 보통의 주석이다.
 *
 * <p>이어지는 문자열: POSTGRESQL 의 서버는 줄 바꿈을 넘어 놓인 두 문자열을 하나로 잇고, 사이에 블록 주석이 있으면 잇지 않는다. 그 주석을 빼면 이어지므로
 * {@code COMMENT_NOT_REMOVABLE} 을 남긴다 ({@link #joiningBlockComment}). {@code E'...'} 는 공백만 있어도 거부한다
 * ({@link #escapeString}).
 *
 * <p>매개변수 이름의 경계: {@code :} 바로 뒤나 이름 바로 뒤에 {@code $}, 그 방언의 식별자 글자({@code #}: ORACLE·MSSQL,
 * {@code @}: MSSQL), 공백이 아닌 ASCII 밖의 글자(POSTGRESQL 은 ASCII 밖의 모든 글자)가 오면 이름을 자르지 않고 {@code
 * INVALID_PARAMETER_NAME} 을 남긴다.
 *
 * <p>IN 목록 판정(R3): 주석과 공백을 빼고 본 토큰 두 개(바로 앞과 그 앞)를 기억한다. 매개변수의 바로 앞 토큰이 {@code (} 이고 그 앞이 따옴표 없는 낱말
 * {@code IN} (대소문자 무시)이면 후보로 두고, 다음 토큰이 {@code )} 이면 목록의 유일한 항목으로 표시한다.
 *
 * <p>구간 (P2-04 cycle 2, {@link SqlParserView}): 읽으면서 주석, 문자열(접두사 {@code E}·{@code q}·{@code nq} 와
 * 달러 인용 포함), 따옴표 식별자의 자리를 나오는 순서대로 적는다. 파서용 글은 이 구간으로 만든다: 렉서가 주석과 문자열로 본 자리가 DB 가 주석과 문자열로 보는 자리다.
 */
final class SqlLexer {

  /** 구간의 종류: 주석 (줄 주석은 줄 바꿈 앞까지). */
  static final int SPAN_COMMENT = 0;

  /** 구간의 종류: 문자열 (접두사 {@code E}, {@code q}, {@code nq} 를 포함한 렉서의 토큰 하나). */
  static final int SPAN_LITERAL = 1;

  /** 구간의 종류: 따옴표 식별자 ({@code "..."}, MariaDB {@code `...`}, SQL Server {@code [...]}). */
  static final int SPAN_QUOTED_IDENTIFIER = 2;

  /** 구간의 종류: 남기는 힌트 주석. */
  static final int SPAN_HINT = 3;

  // IN 목록과 힌트의 자리를 판정하는 토큰 종류.
  private static final int NONE = 0;
  private static final int OPEN_PAREN = 1;
  private static final int CLOSE_PAREN = 2;
  private static final int IN_KEYWORD = 3;
  private static final int SELECT_KEYWORD = 4;
  private static final int OTHER = 5;

  /**
   * PgJDBC 42.7.14 ({@code Parser.charTerminatesIdentifier}) 가 {@code E} 앞에서 식별자를 끝낸다고 보는 연산자 글자.
   */
  private static final String DRIVER_OPERATOR_CHARS = ",()[].;:+-*/%^<>=~!@#&|`?";

  private final DatabaseType type;
  private final String sql;
  private final int length;

  private final boolean mariaDb;
  private final boolean postgreSql;
  private final boolean oracle;
  private final boolean sqlServer;
  private final boolean nestedComments;

  /** 주석을 공백으로 바꾼 글을 읽는다: 드라이버의 규칙도 본다. */
  private final boolean driverText;

  /** ojdbc 가 다르게 읽는 자리를 본다. ORACLE 의 둘째 읽기가 아니면 null. */
  private final OracleDriverReading oracleDriver;

  /**
   * MARIADB 의 둘째 읽기이고 글에 <code>&#123;</code> 가 있다: Connector/J 의 {@code NativeSql} 은 그때만 글을 읽고 고친다.
   */
  private final boolean nativeSqlReads;

  private final List<ParameterOccurrence> occurrences = new ArrayList<>();
  private final List<SqlLexFinding> findings = new ArrayList<>();

  /** 구간: 종류, 시작, 끝(포함하지 않음)이 차례로 놓인 정수들. */
  private int[] spans = new int[3 * 8];

  private int spanCount;
  private int pos;

  /** {@link #step} 이 읽는 토큰의 시작. */
  private int stepStart;

  private int separatorCount;
  private int statementCount;
  private boolean segmentHasContent;
  private int previousToken = NONE;
  private int tokenBeforePrevious = NONE;
  private boolean lastOccurrenceIsListCandidate;

  /** 받은 원문을 읽는다. */
  static SqlLexer original(DatabaseType type, String sql) {
    return new SqlLexer(type, sql, false);
  }

  /** 주석을 공백으로 바꾼 글, 곧 드라이버에 보낼 글을 읽는다. */
  static SqlLexer withoutComments(DatabaseType type, String text) {
    return new SqlLexer(type, text, true);
  }

  private SqlLexer(DatabaseType type, String sql, boolean driverText) {
    this.type = type;
    this.sql = sql;
    this.length = sql.length();
    this.mariaDb = type == DatabaseType.MARIADB;
    this.postgreSql = type == DatabaseType.POSTGRESQL;
    this.oracle = type == DatabaseType.ORACLE;
    this.sqlServer = type == DatabaseType.MSSQL;
    this.nestedComments = postgreSql || sqlServer;
    this.driverText = driverText;
    this.oracleDriver = oracle && driverText ? new OracleDriverReading(sql) : null;
    this.nativeSqlReads = mariaDb && driverText && sql.indexOf('{') >= 0;
  }

  /** 입력 끝까지 읽고 결과를 만든다. */
  SqlReading scan() {
    List<SqlLexFinding> wholeTextFindings = wholeTextFindings();
    while (pos < length) {
      step();
    }
    shiftToken(NONE);
    if (segmentHasContent) {
      statementCount++;
    }
    return new SqlReading(
        occurrences,
        withWholeTextFindings(wholeTextFindings),
        separatorCount,
        statementCount,
        Arrays.copyOf(spans, 3 * spanCount));
  }

  /** 구간 하나를 적는다 (나오는 순서대로). */
  private void span(int kind, int start, int end) {
    if (3 * spanCount + 3 > spans.length) {
      spans = Arrays.copyOf(spans, spans.length * 2);
    }
    spans[3 * spanCount] = kind;
    spans[3 * spanCount + 1] = start;
    spans[3 * spanCount + 2] = end;
    spanCount++;
  }

  /**
   * 자리와 관계없이 글 전체에서 찾는 것, 앞에서부터: 짝이 맞지 않는 서로게이트 (P2-04 C3-R1)와, 둘째 읽기에서 MSSQL 의 limit 이스케이프
   * (P2-07a, {@link #opensLimitEscape}). 따로 한 번 훑으므로 문자열, 주석, 달러 인용 안의 것도 빠지지 않는다. 서로게이트는 {@code
   * ConnectionFieldRules.hasNoUnpairedSurrogates} 와 같은 규칙이다: 상위 서로게이트 바로 뒤의 하위 서로게이트만 짝이다.
   */
  private List<SqlLexFinding> wholeTextFindings() {
    List<SqlLexFinding> found = new ArrayList<>();
    for (int i = 0; i < length; i++) {
      char c = sql.charAt(i);
      if (Character.isHighSurrogate(c) && Character.isLowSurrogate(charAt(i + 1))) {
        i++;
      } else if (Character.isSurrogate(c)) {
        found.add(new SqlLexFinding(SqlLexFindingKind.UNPAIRED_SURROGATE, i));
      } else if (driverText && opensLimitEscape(i)) {
        found.add(new SqlLexFinding(SqlLexFindingKind.AMBIGUOUS_QUOTE, i));
      }
    }
    return found;
  }

  /**
   * MSSQL 의 {@code index} 에서 <code>&#123;</code>, 공백 여럿, {@code limit}(대소문자 무시)이 시작하는지 (P2-07a).
   * mssql-jdbc 13.4.0 ({@code JDBCSyntaxTranslator.translate}) 은 정규식 <code>
   * \{\s*[lL][iI][mM][iI][tT]\s+…\}</code> 를 글 전체에서 찾고, 있으면 {@code '...'} 밖의 모든 자리(따옴표 식별자도)에서 고쳐
   * 쓴다. 공백은 그 정규식의 {@code \s} 여섯 글자다. 뒤의 공백과 닫는 괄호는 보지 않는다 (닫힌 쪽).
   */
  private boolean opensLimitEscape(int index) {
    if (!sqlServer || sql.charAt(index) != '{') {
      return false;
    }
    int i = index + 1;
    while (i < length && isRegexSpace(sql.charAt(i))) {
      i++;
    }
    String word = "limit";
    return i + word.length() <= length && isWord(i, i + word.length(), word);
  }

  /** {@code java.util.regex} 의 {@code \s} (유니코드 표시가 없는 기본): 공백, 탭, LF, VT, FF, CR. */
  private static boolean isRegexSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  /** 본 읽기의 발견 사항 사이에 {@link #wholeTextFindings()} 를 위치 순서로 끼운다. 본 읽기의 발견 사항끼리의 순서는 그대로다. */
  private List<SqlLexFinding> withWholeTextFindings(List<SqlLexFinding> wholeText) {
    if (wholeText.isEmpty()) {
      return findings;
    }
    List<SqlLexFinding> merged = new ArrayList<>(findings.size() + wholeText.size());
    int next = 0;
    for (SqlLexFinding finding : findings) {
      while (next < wholeText.size() && wholeText.get(next).start() < finding.start()) {
        merged.add(wholeText.get(next++));
      }
      merged.add(finding);
    }
    merged.addAll(wholeText.subList(next, wholeText.size()));
    return merged;
  }

  /** 지금 위치에서 토큰 하나(또는 공백 한 글자, 주석 하나)를 먹는다. */
  private void step() {
    char c = sql.charAt(pos);
    char next = charAt(pos + 1);
    int start = pos;
    stepStart = start;
    if (isSpace(c)) {
      pos++;
      if (oracleDriver != null && !OracleDriverReading.isBlank(c)) {
        readByOracleDriver(OracleDriverReading.Kind.OPERATOR);
      }
    } else if (c == '\'') {
      if (postgreSql) {
        checkPlainQuoteAfterE(pos);
      }
      delimited(pos, '\'', mariaDb, SqlLexFindingKind.UNTERMINATED_STRING);
      span(SPAN_LITERAL, start, pos);
      int joining = postgreSql ? joiningBlockComment(pos) : -1;
      if (joining >= 0) {
        finding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, joining);
      }
      if (oracleDriver != null && oracleDriver.literalClosed(start, pos)) {
        finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, pos);
      }
      token(
          OTHER,
          oracleDriver != null && oracleDriver.endsNationalLiteral(pos)
              ? OracleDriverReading.Kind.PREFIXED_LITERAL
              : OracleDriverReading.Kind.QUOTED);
    } else if (c == '"') {
      if (mariaDb) {
        delimited(pos, '"', true, SqlLexFindingKind.UNTERMINATED_STRING);
        span(SPAN_LITERAL, start, pos);
      } else {
        delimited(pos, '"', false, SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER);
        span(SPAN_QUOTED_IDENTIFIER, start, pos);
      }
      token(OTHER, OracleDriverReading.Kind.QUOTED);
    } else if (c == '`' && mariaDb) {
      delimited(pos, '`', false, SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER);
      span(SPAN_QUOTED_IDENTIFIER, start, pos);
      token(OTHER);
    } else if (c == '[' && sqlServer) {
      delimited(pos, ']', false, SqlLexFindingKind.UNTERMINATED_QUOTED_IDENTIFIER);
      span(SPAN_QUOTED_IDENTIFIER, start, pos);
      token(OTHER);
    } else if (c == '-' && next == '-' && (!mariaDb || endsMariaDbDashes(pos + 2))) {
      lineComment();
    } else if (c == '#' && mariaDb) {
      lineComment();
    } else if (c == '/' && next == '*') {
      blockComment();
    } else if (nativeSqlReads && ((c == '-' && next == '-') || (c == '/' && next == '/'))) {
      // 서버에게는 코드인 --x 와 // 를 NativeSql 은 줄 주석으로 읽는다 (P2-07a).
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, pos);
      pos++;
      token(OTHER);
    } else if (c == ':') {
      colon();
    } else if (c == '?') {
      finding(SqlLexFindingKind.POSITIONAL_QUESTION_MARK, pos);
      pos++;
      token(OTHER);
    } else if (c == ';') {
      pos++;
      separator();
    } else if (c == '(') {
      pos++;
      token(OPEN_PAREN, OracleDriverReading.Kind.OPEN_PAREN);
    } else if (c == ')') {
      pos++;
      token(CLOSE_PAREN, OracleDriverReading.Kind.CLOSE_PAREN);
    } else if (c == '[') {
      pos++;
      token(OTHER, OracleDriverReading.Kind.OPEN_SQUARE);
    } else if (c == ']') {
      pos++;
      token(OTHER, OracleDriverReading.Kind.CLOSE_SQUARE);
    } else if (c == '$' && postgreSql) {
      dollar();
    } else if (c == ',') {
      pos++;
      token(OTHER, OracleDriverReading.Kind.COMMA);
    } else if (c == '{') {
      // JDBC 이스케이프({fn ...}, {d ...}): 네 드라이버가 실행 전에 고쳐 쓰며 따옴표를 지울 수도 있다 (P2-07a 부터 네 방언 모두).
      if (!opensLimitEscape(pos)) {
        finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, pos);
      }
      pos++;
      token(OTHER);
    } else if (wordPartLength(pos) > 0) {
      word();
    } else {
      // 보조 평면의 글자(서로게이트 쌍)는 한 번에 건너뛴다: 하위 서로게이트에서 낱말을 시작하지 않는다.
      pos += Character.charCount(sql.codePointAt(pos));
      token(OTHER, OracleDriverReading.symbolKind(c));
    }
  }

  /** 공백 글자. POSTGRESQL 에서 ASCII 밖의 글자는 공백이 아니라 식별자 글자다. */
  private boolean isSpace(char c) {
    return Character.isWhitespace(c) && (c < 0x80 || !postgreSql);
  }

  /** 범위 밖이면 0 (어떤 규칙에도 맞지 않는 글자). */
  private char charAt(int index) {
    return index < length ? sql.charAt(index) : '\0';
  }

  /**
   * MariaDB 의 {@code --} 바로 뒤가 주석을 여는 글자인지: 입력 끝, U+0000–U+0020, U+007F (P2-04 D-C3-2).
   * 서버(sql_lex.cc)는 다음 바이트 하나를 연결 문자 집합의 {@code my_isspace || my_iscntrl} 로 보고, utf8mb4 에서 ASCII 밖
   * 글자의 첫 바이트(0xC2 이상)는 둘 다 아니다. 그래서 U+0085, U+00A0, U+2028, U+3000 같은 글자 앞의 {@code --} 는 코드에 남는다.
   */
  private boolean endsMariaDbDashes(int index) {
    if (index >= length) {
      return true;
    }
    char c = sql.charAt(index);
    return c <= 0x20 || c == 0x7F;
  }

  /**
   * POSTGRESQL 밖의 줄 주석 안에서 주석의 끝을 서버와 다르게 읽을 수 있는 글자인지 (P2-04 D-C3-1): 홀로 선 CR(바로 뒤가 LF 가 아닌 {@code
   * \r}), VT, FF, NEL, LS, PS, NUL (MariaDB 의 sql_lex.cc 는 NUL 에서도 줄 주석을 끝낸다).
   */
  private boolean isAmbiguousCommentEnd(int index) {
    char c = sql.charAt(index);
    return (c == '\r' && charAt(index + 1) != '\n')
        || c == 0x0B
        || c == '\f'
        || c == 0x85
        || c == 0x2028
        || c == 0x2029
        || c == 0x00;
  }

  // ---- 토큰과 문장 ----

  /** 주석이 아닌 토큰 하나. 문장에 내용이 있다고 표시한다. */
  private void token(int kind) {
    token(kind, OracleDriverReading.Kind.OPERATOR);
  }

  /**
   * {@link #token(int)} 과 같고, ORACLE 의 둘째 읽기이면 드라이버의 읽기에도 토큰 {@code [stepStart, pos)} 의 종류를 알린다.
   */
  private void token(int kind, OracleDriverReading.Kind oracleKind) {
    shiftToken(kind);
    segmentHasContent = true;
    readByOracleDriver(oracleKind);
  }

  private void readByOracleDriver(OracleDriverReading.Kind kind) {
    if (oracleDriver != null && oracleDriver.token(kind, stepStart, pos)) {
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, stepStart);
    }
  }

  /** 앞 토큰 두 개를 밀고, 앞의 매개변수가 IN 목록 후보였으면 이 토큰이 {@code )} 인지로 판정한다. */
  private void shiftToken(int kind) {
    if (lastOccurrenceIsListCandidate) {
      lastOccurrenceIsListCandidate = false;
      if (kind == CLOSE_PAREN) {
        int last = occurrences.size() - 1;
        ParameterOccurrence occurrence = occurrences.get(last);
        occurrences.set(
            last,
            new ParameterOccurrence(occurrence.name(), occurrence.start(), occurrence.end(), true));
      }
    }
    tokenBeforePrevious = previousToken;
    previousToken = kind;
  }

  /** {@code ;} 하나: 앞 구간에 내용이 있었으면 문장 하나다. */
  private void separator() {
    shiftToken(OTHER);
    readByOracleDriver(OracleDriverReading.Kind.OPERATOR);
    separatorCount++;
    if (segmentHasContent) {
      statementCount++;
    }
    segmentHasContent = false;
  }

  private void finding(SqlLexFindingKind kind, int start) {
    findings.add(new SqlLexFinding(kind, start));
  }

  // ---- 문자열, 따옴표 식별자, 주석 ----

  /**
   * {@code open} 의 여는 글자부터 {@code close} 로 닫힐 때까지 먹는다. {@code close} 두 개는 글자 하나다. 닫히지 않으면 입력 끝까지 먹고
   * {@code unterminated} 를 남긴다.
   */
  private void delimited(
      int open, char close, boolean backslashEscapes, SqlLexFindingKind unterminated) {
    int i = open + 1;
    while (i < length) {
      char c = sql.charAt(i);
      if (backslashEscapes && c == '\\') {
        i += 2;
      } else if (c != close) {
        i++;
      } else if (i + 1 < length && sql.charAt(i + 1) == close) {
        i += 2;
      } else {
        pos = i + 1;
        return;
      }
    }
    finding(unterminated, open);
    pos = length;
  }

  /**
   * 줄 끝까지 먹는다 (줄 바꿈은 남긴다). POSTGRESQL 은 서버(scan.l 의 {@code non_newline})와 같이 {@code \n} 이나 {@code
   * \r} 앞까지다. 다른 방언은 {@code \n} 이나 CRLF 앞까지이고, 그 사이의 홀로 선 CR, VT, FF, NEL, LS, PS, NUL 마다 {@code
   * AMBIGUOUS_COMMENT_END} 를 남긴다 (P2-04 D-C3-1). 여는 {@code --}·{@code #} 바로 뒤의 글자도 포함한다.
   */
  private void lineComment() {
    int i = pos;
    if (postgreSql) {
      while (i < length && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
        i++;
      }
    } else {
      while (i < length && sql.charAt(i) != '\n' && !isCrLf(i)) {
        if (isAmbiguousCommentEnd(i)) {
          finding(SqlLexFindingKind.AMBIGUOUS_COMMENT_END, i);
        }
        i++;
      }
    }
    if (oracle && charAt(pos + 2) == '+' && previousToken == SELECT_KEYWORD) {
      // 서버에게는 힌트다. 줄 끝까지라서 남길 수 없고, 말없이 빼지도 않는다 (Q11).
      finding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, pos);
    }
    span(SPAN_COMMENT, pos, i);
    pos = i;
  }

  /** {@code index} 에 CRLF 가 있는지. */
  private boolean isCrLf(int index) {
    return sql.charAt(index) == '\r' && charAt(index + 1) == '\n';
  }

  /** 블록 주석 하나. PostgreSQL 과 SQL Server 는 중첩을 깊이 하나로 센다. 남길 힌트이면 {@link #SPAN_HINT} 로 적는다. */
  private void blockComment() {
    int start = pos;
    boolean hint = opensHint(start);
    if (postgreSql && charAt(start + 2) == '/') {
      // 서버는 /*/ 를 여는 것으로만 읽고, PgJDBC 는 여는 * 를 다시 써서 */ 로 닫는다.
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
    }
    if (mariaDb
        && (charAt(start + 2) == '!' || (charAt(start + 2) == 'M' && charAt(start + 3) == '!'))) {
      finding(SqlLexFindingKind.EXECUTABLE_COMMENT, start);
    }
    int depth = 1;
    int i = start + 2;
    while (i < length) {
      char c = sql.charAt(i);
      if (c == '*' && charAt(i + 1) == '/') {
        i += 2;
        depth--;
        if (depth == 0) {
          span(hint ? SPAN_HINT : SPAN_COMMENT, start, i);
          if (hint) {
            checkHint(start, i);
          }
          pos = i;
          return;
        }
      } else if (nestedComments && c == '/' && charAt(i + 1) == '*') {
        i += 2;
        depth++;
      } else {
        i++;
      }
    }
    finding(SqlLexFindingKind.UNTERMINATED_COMMENT, start);
    span(SPAN_COMMENT, start, length);
    pos = length;
  }

  /** {@code start} 의 블록 주석이 남길 힌트인지 (Q11): 앞의 토큰이 {@code SELECT} 이거나, POSTGRESQL 에서 앞에 토큰이 없다. */
  private boolean opensHint(int start) {
    return !sqlServer
        && charAt(start + 2) == '+'
        && (previousToken == SELECT_KEYWORD || (postgreSql && previousToken == NONE));
  }

  /** 남길 힌트 {@code [start, end)} 의 내용과 바로 뒤를 본다: 드라이버와 서버가 끝을 다르게 읽거나 드라이버가 고쳐 쓸 수 있으면 남기지 않는다. */
  private void checkHint(int start, int end) {
    if (!isKeptHintContent(start + 3, end - 2)) {
      finding(SqlLexFindingKind.COMMENT_NOT_REMOVABLE, start);
      return;
    }
    if (nativeSqlReads && (charAt(end) == '*' || charAt(end) == '/')) {
      // NativeSql 은 닫는 / 를 다시 써서 뒤의 * 나 / 와 함께 새 주석을 연다 (P2-07a).
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, end - 1);
    }
  }

  /**
   * 힌트의 내용 {@code [from, to)} 를 남겨도 되는지. 주석을 여는 글자와 중괄호가 없어야 한다. 백슬래시도, 닫히지 않은 따옴표({@code '},
   * {@code "}, {@code `})도, 따옴표 안의 다른 따옴표도 없어야 한다 (review A3-R2): 그러면 어떤 따옴표 안의 닫는 표시를 건너뛰는 서버에게도
   * 힌트의 끝은 우리가 본 자리다. {@code INDEX("T" "I")} 는 남긴다.
   */
  private boolean isKeptHintContent(int from, int to) {
    char open = 0;
    for (int i = from; i < to; i++) {
      char c = sql.charAt(i);
      if (c == '{'
          || c == '}'
          || c == '\\'
          || (c == '-' && sql.charAt(i + 1) == '-')
          || (c == '/' && sql.charAt(i + 1) == '*')) {
        return false;
      }
      if (c == '\'' || c == '"' || c == '`') {
        if (open != 0 && open != c) {
          return false;
        }
        open = open == 0 ? c : 0;
      }
    }
    return open == 0;
  }

  // ---- 콜론: 매개변수, ::, :1 ----

  private void colon() {
    int start = pos;
    int next = start + 1;
    char c = charAt(next);
    if (c == ':') {
      if (oracleDriver != null && oracleDriver.doubleColon()) {
        finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
      }
      pos = next + 1;
      token(OTHER);
    } else if (next < length && ParameterName.isNameStart(c)) {
      int end = next + 1;
      while (end < length && ParameterName.isNamePart(sql.charAt(end))) {
        end++;
      }
      if (end < length && breaksName(sql.codePointAt(end))) {
        invalidName(start, end);
      } else if (end - next > NamedParameterSql.MAX_NAME_LENGTH) {
        invalidName(start, end);
      } else {
        parameter(start, end);
      }
    } else if (isAsciiDigit(c)) {
      int end = next + 1;
      while (end < length && isAsciiDigit(sql.charAt(end))) {
        end++;
      }
      finding(SqlLexFindingKind.NUMBERED_COLON_PLACEHOLDER, start);
      pos = end;
      token(OTHER);
    } else if (next < length && breaksName(sql.codePointAt(next))) {
      invalidName(start, next);
    } else {
      if (oracleDriver != null && oracleDriver.colon(start)) {
        finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
      }
      pos = next;
      token(OTHER, OracleDriverReading.Kind.COLON);
    }
  }

  /** 매개변수 하나. 앞 토큰이 {@code IN (} 이면 IN 목록 후보로 둔다. */
  private void parameter(int start, int end) {
    boolean candidate = previousToken == OPEN_PAREN && tokenBeforePrevious == IN_KEYWORD;
    if (oracleDriver != null && oracleDriver.parameter(end)) {
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
    }
    shiftToken(OTHER);
    segmentHasContent = true;
    ParameterName name = new ParameterName(sql.substring(start + 1, end));
    occurrences.add(new ParameterOccurrence(name, start, end, false));
    lastOccurrenceIsListCandidate = candidate;
    pos = end;
  }

  /** 규칙을 어긴 이름: 이어지는 이름 글자를 모두 먹고 발견 사항 하나를 남긴다 (이름을 잘라 쓰지 않는다). */
  private void invalidName(int start, int from) {
    int end = from;
    while (end < length) {
      int codePoint = sql.codePointAt(end);
      boolean namePart =
          (codePoint < 0x80 && ParameterName.isNamePart((char) codePoint)) || breaksName(codePoint);
      if (!namePart) {
        break;
      }
      if (postgreSql && codePoint == '$') {
        checkDollar(end, false, false, false);
      }
      end += Character.charCount(codePoint);
    }
    finding(SqlLexFindingKind.INVALID_PARAMETER_NAME, start);
    pos = end;
    token(OTHER);
  }

  /**
   * {@code :} 바로 뒤나 이름 바로 뒤에 오면 이름을 무효로 만드는 글자: {@code $}, 그 방언의 식별자 글자({@code #}: ORACLE·MSSQL,
   * {@code @}: MSSQL), 공백이 아닌 ASCII 밖의 글자(결합 문자 포함). POSTGRESQL 은 ASCII 밖의 모든 글자가 식별자 글자이므로 모두 깬다.
   */
  private boolean breaksName(int codePoint) {
    if (codePoint < 0x80) {
      return codePoint == '$'
          || (codePoint == '#' && (oracle || sqlServer))
          || (codePoint == '@' && sqlServer);
    }
    return postgreSql || !Character.isWhitespace(codePoint);
  }

  private static boolean isAsciiDigit(char c) {
    return c >= '0' && c <= '9';
  }

  // ---- 낱말: 식별자, 키워드, 숫자, 접두사가 붙은 문자열 ----

  /**
   * {@code index} 의 글자가 따옴표 없는 식별자·키워드·숫자의 글자이면 그 글자의 UTF-16 길이(1 이나 2), 아니면 0.
   *
   * <p>POSTGRESQL 은 서버(scan.l 의 {@code ident_cont})와 같이 ASCII 밖의 모든 글자이고 한 글자(UTF-16 단위)씩 본다. 다른
   * 방언은 ASCII 밖에서 코드 포인트로 본 글자·숫자다 (P2-04 C3-R3): 이모지 같은 보조 평면의 글자·숫자가 아닌 글자는 낱말을 끊고, U+20000 같은 보조
   * 평면의 글자는 서로게이트 둘을 한 번에 먹는다. 짝이 맞지 않는 서로게이트는 한 글자짜리 낱말 글자로 둔다 ({@link
   * SqlLexFindingKind#UNPAIRED_SURROGATE} 로 따로 거부된다).
   */
  private int wordPartLength(int index) {
    return wordPartLength(type, sql, index);
  }

  /**
   * {@code index} 의 글자가 {@code type} 의 따옴표 없는 식별자·키워드·숫자의 글자인지 ({@link #wordPartLength(int)}). 하위
   * 서로게이트이면 짝을 이룬 코드 포인트로 본다.
   */
  static boolean isWordPart(DatabaseType type, String sql, int index) {
    boolean secondHalf =
        index > 0
            && Character.isLowSurrogate(sql.charAt(index))
            && Character.isHighSurrogate(sql.charAt(index - 1));
    return wordPartLength(type, sql, secondHalf ? index - 1 : index) > 0;
  }

  private static int wordPartLength(DatabaseType type, String sql, int index) {
    boolean oracle = type == DatabaseType.ORACLE;
    boolean sqlServer = type == DatabaseType.MSSQL;
    char c = sql.charAt(index);
    if (c < 0x80) {
      boolean wordPart =
          (c >= 'a' && c <= 'z')
              || (c >= 'A' && c <= 'Z')
              || isAsciiDigit(c)
              || c == '_'
              || c == '$'
              || (c == '#' && (oracle || sqlServer))
              || (c == '@' && sqlServer);
      return wordPart ? 1 : 0;
    }
    if (type == DatabaseType.POSTGRESQL) {
      return 1;
    }
    int codePoint = sql.codePointAt(index);
    if (codePoint == c && Character.isSurrogate(c)) {
      return 1;
    }
    return Character.isLetterOrDigit(codePoint) ? Character.charCount(codePoint) : 0;
  }

  private void word() {
    int start = pos;
    boolean numeric = isAsciiDigit(sql.charAt(start));
    int end = start + wordPartLength(start);
    int partLength;
    while (end < length && (partLength = wordPartLength(end)) > 0) {
      if (postgreSql && sql.charAt(end) == '$') {
        checkDollar(end, false, false, numeric);
      }
      end += partLength;
    }
    pos = end;
    int wordLength = end - start;
    if (charAt(end) == '\'') {
      if (postgreSql && wordLength == 1 && isAsciiLetter(sql.charAt(start), 'e')) {
        escapeString(start, end);
        span(SPAN_LITERAL, start, pos);
        token(OTHER);
        return;
      }
      if (oracleDriver != null && oracleDriver.opensQuoteInsideWord(start, end)) {
        finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
      }
      if (oracle && isOracleQuotePrefix(start, wordLength) && start > 0) {
        // 코드 포인트로 본다 (C3-R3): 이모지 같은 보조 평면의 글자도 글자·숫자가 아니면 여기에 온다.
        int before = sql.codePointBefore(start);
        if (before >= 0x80 && !Character.isLetterOrDigit(before)) {
          // 렉서는 이 글자를 식별자 글자로 보지 않지만 Oracle 은 볼 수 있다 (WITH FUNCTION 의 ; 를 숨길 수 있다).
          finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
        }
      }
      if (oracle && isQQuotePrefix(start, wordLength)) {
        qQuoted(end);
        span(SPAN_LITERAL, start, pos);
        token(OTHER, OracleDriverReading.Kind.PREFIXED_LITERAL);
        return;
      }
    }
    shiftToken(
        isWord(start, end, "in")
            ? IN_KEYWORD
            : isWord(start, end, "select") ? SELECT_KEYWORD : OTHER);
    segmentHasContent = true;
    if (oracleDriver != null && oracleDriver.word(start, end)) {
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, start);
    }
  }

  /** {@code [start, end)} 가 ASCII 소문자로 쓴 {@code word} 인지 (대소문자 무시). */
  private boolean isWord(int start, int end, String word) {
    if (end - start != word.length()) {
      return false;
    }
    for (int i = 0; i < word.length(); i++) {
      if (!isAsciiLetter(sql.charAt(start + i), word.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** {@code c} 가 ASCII 소문자 {@code lower} 나 그 대문자인지. */
  private static boolean isAsciiLetter(char c, char lower) {
    return c == lower || c == (char) (lower - ('a' - 'A'));
  }

  /** Oracle q-quote 접두사: {@code q}, {@code Q}, {@code nq}, {@code nQ}, {@code Nq}, {@code NQ}. */
  private boolean isQQuotePrefix(int start, int wordLength) {
    if (wordLength == 1) {
      return isAsciiLetter(sql.charAt(start), 'q');
    }
    return wordLength == 2
        && isAsciiLetter(sql.charAt(start), 'n')
        && isAsciiLetter(sql.charAt(start + 1), 'q');
  }

  /** Oracle 에서 뒤의 {@code '} 와 함께 인용을 여는 접두사: q-quote 접두사와 {@code N}, {@code n}. */
  private boolean isOracleQuotePrefix(int start, int wordLength) {
    return isQQuotePrefix(start, wordLength)
        || (wordLength == 1 && isAsciiLetter(sql.charAt(start), 'n'));
  }

  /**
   * Oracle q-quote: {@code quote} 는 여는 {@code '} 의 위치다. 구분자가 공백 문자이면 INVALID_QUOTE_DELIMITER 를 남기고
   * 나머지를 보통 문자열로 읽는다.
   */
  private void qQuoted(int quote) {
    int delimiterAt = quote + 1;
    if (delimiterAt >= length) {
      finding(SqlLexFindingKind.UNTERMINATED_STRING, quote);
      pos = length;
      return;
    }
    char open = sql.charAt(delimiterAt);
    if (open == '\'') {
      // Oracle 은 구분자로 받지만 ojdbc 는 빈 문자열로 읽고 뒤를 버린다 (P2-07a).
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, quote);
    }
    if (Character.isWhitespace(open)) {
      finding(SqlLexFindingKind.INVALID_QUOTE_DELIMITER, quote);
      delimited(quote, '\'', false, SqlLexFindingKind.UNTERMINATED_STRING);
      return;
    }
    char close = closingDelimiter(open);
    for (int i = delimiterAt + 1; i + 1 < length; i++) {
      if (sql.charAt(i) == close && sql.charAt(i + 1) == '\'') {
        pos = i + 2;
        return;
      }
    }
    finding(SqlLexFindingKind.UNTERMINATED_STRING, quote);
    pos = length;
  }

  private static char closingDelimiter(char open) {
    return switch (open) {
      case '[' -> ']';
      case '{' -> '}';
      case '(' -> ')';
      case '<' -> '>';
      default -> open;
    };
  }

  // ---- PostgreSQL 의 $ ----

  /** {@code $1}, 달러 인용, 그 밖의 {@code $}. */
  private void dollar() {
    int start = pos;
    int next = start + 1;
    boolean afterWordPart = start > 0 && wordPartLength(start - 1) > 0;
    int delimiterEnd = afterWordPart ? -1 : serverDelimiterEnd(start);
    checkDollar(start, delimiterEnd >= 0, true, false);
    if (afterWordPart) {
      pos = next;
      token(OTHER);
      return;
    }
    if (isAsciiDigit(charAt(next))) {
      int end = next + 1;
      while (end < length && isAsciiDigit(sql.charAt(end))) {
        end++;
      }
      finding(SqlLexFindingKind.POSITIONAL_DOLLAR, start);
      pos = end;
      token(OTHER);
      return;
    }
    if (delimiterEnd >= 0) {
      dollarQuoted(start, delimiterEnd + 1);
      span(SPAN_LITERAL, start, pos);
      token(OTHER);
      return;
    }
    pos = next;
    token(OTHER);
  }

  /** 달러 인용 태그의 첫 글자 (PostgreSQL 과 같이 ASCII 밖의 글자는 모두 글자로 본다). */
  private static boolean isTagStart(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c >= 0x80;
  }

  /**
   * 서버(scan.l 의 {@code dolqdelim}: {@code $} 다음 [A-Za-z_\200-\377] 하나와 [A-Za-z_0-9\200-\377] 여럿,
   * 그리고 {@code $})가 {@code dollar} 의 {@code $} 에서 읽는 구분자의 닫는 {@code $} 위치. 없으면 -1.
   */
  private int serverDelimiterEnd(int dollar) {
    int i = dollar + 1;
    if (i < length && isTagStart(sql.charAt(i))) {
      i++;
      while (i < length && (isTagStart(sql.charAt(i)) || isAsciiDigit(sql.charAt(i)))) {
        i++;
      }
    }
    return charAt(i) == '$' && i < length ? i : -1;
  }

  /**
   * PgJDBC 42.7.14 ({@code Parser.parseDollarQuotes}) 가 {@code dollar} 의 {@code $} 에서 달러 인용을 여는지: 앞
   * 글자가 없거나 {@link Character#isJavaIdentifierPart(char)} 가 아니고, 뒤가 {@code $} 이거나 {@link
   * Character#isJavaIdentifierStart(char)} 인 글자 하나와 {@code isJavaIdentifierPart} 인 글자 여럿, 그리고
   * {@code $} 이다 ({@code $} 는 태그 글자가 아니다).
   */
  private boolean driverOpensDollarQuote(int dollar) {
    if (dollar + 1 >= length
        || (dollar > 0 && Character.isJavaIdentifierPart(sql.charAt(dollar - 1)))) {
      return false;
    }
    char first = sql.charAt(dollar + 1);
    if (first == '$') {
      return true;
    }
    if (!Character.isJavaIdentifierStart(first)) {
      return false;
    }
    for (int i = dollar + 2; i < length; i++) {
      char c = sql.charAt(i);
      if (c == '$') {
        return true;
      }
      if (!Character.isJavaIdentifierPart(c)) {
        return false;
      }
    }
    return false;
  }

  /**
   * POSTGRESQL 의 {@code $} 하나를 서버와 PgJDBC 가 다르게 읽을 수 있으면 {@code AMBIGUOUS_QUOTE} 를 남긴다 (리뷰 R1).
   *
   * @param dollar {@code $} 의 위치. 따옴표와 주석 밖이다.
   * @param lexerOpens 렉서(서버 규칙)가 여기서 달러 인용을 여는지
   * @param tokenStart 렉서가 여기서 토큰을 시작하는지 (낱말이나 무효 이름 안이 아닌지)
   * @param numericWord 숫자로 시작한 낱말 안인지 (서버는 숫자 뒤에서 토큰을 끊는다: {@code 0x1F$a$})
   */
  private void checkDollar(
      int dollar, boolean lexerOpens, boolean tokenStart, boolean numericWord) {
    boolean ambiguous = driverOpensDollarQuote(dollar) != lexerOpens;
    if (!ambiguous && !lexerOpens && dollar > 0 && serverDelimiterEnd(dollar) >= 0) {
      // 렉서와 드라이버는 열지 않지만 서버는 숫자·$n·닫힌 달러 인용 바로 뒤의 $tag$ 를 연다.
      char before = sql.charAt(dollar - 1);
      ambiguous = numericWord || isAsciiDigit(before) || (tokenStart && before == '$');
    }
    if (ambiguous) {
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, dollar);
    }
  }

  // ---- PostgreSQL 의 E 문자열 ----

  /**
   * PgJDBC 42.7.14 ({@code Parser.parseSingleQuotes}) 가 {@code quote} 의 {@code '} 에서 E 문자열을 여는지: 앞이
   * {@code e}/{@code E} 이고 그 앞 글자(입력의 첫 글자가 아니어야 한다)가 {@code "}, ASCII 공백 다섯(공백, \t, \n, \r, \f),
   * 연산자 글자 중 하나다.
   */
  private boolean driverOpensEscapeString(int quote) {
    if (quote < 2 || !isAsciiLetter(sql.charAt(quote - 1), 'e')) {
      return false;
    }
    char c = sql.charAt(quote - 2);
    return c == '"'
        || c == ' '
        || c == '\t'
        || c == '\n'
        || c == '\r'
        || c == '\f'
        || DRIVER_OPERATOR_CHARS.indexOf(c) >= 0;
  }

  /**
   * 렉서가 표준 문자열로 여는 {@code '} 가 {@code E} 바로 뒤이면, 드라이버가 E 문자열로 열거나 서버가 숫자 뒤의 {@code E'} 를 E 문자열로 읽을
   * 수 있는지 본다 ({@code :E'}, {@code 1E'}).
   */
  private void checkPlainQuoteAfterE(int quote) {
    if (quote > 0
        && isAsciiLetter(sql.charAt(quote - 1), 'e')
        && (driverOpensEscapeString(quote)
            || (quote >= 2 && isAsciiDigit(sql.charAt(quote - 2))))) {
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, quote - 1);
    }
  }

  /**
   * PostgreSQL E 문자열: {@code prefix} 는 {@code E} 의 위치, {@code quote} 는 여는 {@code '} 의 위치다. 서버와 같이
   * 역슬래시는 다음 글자를 숨기고 {@code ''} 는 따옴표 하나다. 다음 경우 {@code AMBIGUOUS_QUOTE} 하나를 남긴다: 드라이버가 E 문자열로 열지
   * 않는다, {@code ''} 뒤에 따옴표를 숨기는 역슬래시({@code \'})가 있다(드라이버는 {@code ''} 에서 닫고 표준 문자열로 다시 열므로 그 {@code
   * '} 에서 닫는다. {@code \n}, {@code \\} 같은 다른 역슬래시는 경계를 바꾸지 않는다, C3-R2), 닫힌 뒤 공백과 줄 주석만 지나 {@code '}
   * 가 온다(서버는 줄 바꿈을 넘어 E 문자열을 잇는다).
   */
  private void escapeString(int prefix, int quote) {
    boolean ambiguous = !driverOpensEscapeString(quote);
    boolean doubled = false;
    int i = quote + 1;
    while (i < length) {
      char c = sql.charAt(i);
      if (c == '\\') {
        // C3-R2: 드라이버는 '' 뒤를 표준 문자열로 읽으므로 따옴표를 숨기는 \' 만 경계가 달라진다 (\n, \\ 는 같다).
        ambiguous |= doubled && charAt(i + 1) == '\'';
        i += 2;
      } else if (c != '\'') {
        i++;
      } else if (i + 1 < length && sql.charAt(i + 1) == '\'') {
        doubled = true;
        i += 2;
      } else {
        pos = i + 1;
        if (ambiguous || continuesString(pos)) {
          finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, prefix);
        }
        return;
      }
    }
    if (ambiguous) {
      finding(SqlLexFindingKind.AMBIGUOUS_QUOTE, prefix);
    }
    finding(SqlLexFindingKind.UNTERMINATED_STRING, quote);
    pos = length;
  }

  /**
   * POSTGRESQL 의 문자열이 끝난 {@code from} 부터 공백과 주석만 지나 {@code '} 가 오고, 그 사이에 줄 바꿈과 블록 주석이 있으면 첫 블록 주석의
   * 자리, 아니면 -1 (review A3-R1). 원문에서는 서버가 두 문자열을 잇지 않고, 주석을 뺀 글에서는 잇는다. 문자열 사이의 글은 그 앞의 문자열에서 한 번만
   * 읽으므로 전체가 O(n) 이다.
   */
  private int joiningBlockComment(int from) {
    int first = -1;
    boolean lineBreak = false;
    int depth = 0;
    int i = from;
    while (i < length) {
      char c = sql.charAt(i);
      if (c == '\n' || c == '\r') {
        lineBreak = true;
        i++;
      } else if (c == '/' && charAt(i + 1) == '*') {
        first = first < 0 ? i : first;
        depth++;
        i += 2;
      } else if (depth > 0) {
        boolean closes = c == '*' && charAt(i + 1) == '/';
        depth -= closes ? 1 : 0;
        i += closes ? 2 : 1;
      } else if (c == '-' && charAt(i + 1) == '-') {
        while (i < length && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
          i++;
        }
      } else if (isServerSpace(c)) {
        i++;
      } else {
        return c == '\'' && lineBreak ? first : -1;
      }
    }
    return -1;
  }

  /** PostgreSQL 의 서버(scan.l 의 {@code space})가 공백으로 읽는 글자. */
  private static boolean isServerSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  /** {@code from} 부터 ASCII 공백과 {@code --} 줄 주석만 지나 {@code '} 가 오는지 (서버의 문자열 이음). */
  private boolean continuesString(int from) {
    int i = from;
    while (i < length) {
      char c = sql.charAt(i);
      if (isServerSpace(c)) {
        i++;
      } else if (c == '-' && charAt(i + 1) == '-') {
        while (i < length && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
          i++;
        }
      } else {
        return c == '\'';
      }
    }
    return false;
  }

  /**
   * 달러 인용의 본문: {@code start} 부터 {@code bodyStart} 앞까지가 구분자({@code $tag$})다. 같은 구분자가 다시 나올 때까지 먹는다.
   * 태그에는 {@code $} 가 없으므로 {@code $} 마다 비교해도 전체가 O(n) 이다.
   */
  private void dollarQuoted(int start, int bodyStart) {
    int delimiterLength = bodyStart - start;
    for (int i = bodyStart; i < length; i++) {
      if (sql.charAt(i) == '$' && sql.regionMatches(i, sql, start, delimiterLength)) {
        pos = i + delimiterLength;
        return;
      }
    }
    finding(SqlLexFindingKind.UNTERMINATED_DOLLAR_QUOTE, start);
    pos = length;
  }
}
