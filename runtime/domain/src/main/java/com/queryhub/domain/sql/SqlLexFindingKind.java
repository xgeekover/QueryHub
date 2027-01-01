package com.queryhub.domain.sql;

/**
 * SQL 을 읽다가 찾은 것의 종류 (P2-03 F5). 찾기만 한다: 저장할 때 거부할지는 P2-06b 가, 검사기에서 거부할지는 P2-04 가 정한다.
 *
 * <p>{@link #isLexicalError()} 가 true 인 종류는 SQL 을 끝까지 읽을 수 없었거나 서버가 읽는 글과 렉서가 읽은 글이 다를 수 있다는 뜻이다
 * (닫히지 않은 문자열·주석, 서버와 드라이버가 다르게 읽는 인용, 짝이 맞지 않는 서로게이트, 서버가 끝을 다르게 읽을 수 있는 줄 주석, 뺄 수 없는 주석).
 */
public enum SqlLexFindingKind {

  /** 문자열, 따옴표 식별자, 주석 밖의 {@code ?} (PostgreSQL jsonb 의 {@code ?}, {@code ?|}, {@code ?&} 도). */
  POSITIONAL_QUESTION_MARK(false),

  /** {@code :} 뒤에 숫자 (Oracle 식 {@code :1}). 모든 방언. */
  NUMBERED_COLON_PLACEHOLDER(false),

  /** PostgreSQL 의 {@code $} 뒤에 숫자 ({@code $1}). 식별자 글자 바로 뒤의 {@code $} 는 아니다. */
  POSITIONAL_DOLLAR(false),

  /** MariaDB 의 실행되는 주석 {@code /*!} 과 {@code /*M!}. */
  EXECUTABLE_COMMENT(false),

  /**
   * 이름 규칙을 어긴 매개변수: 이름이 {@value NamedParameterSql#MAX_NAME_LENGTH} 자보다 길거나, {@code :} 바로 뒤나 이름 바로
   * 뒤에 {@code $}, 그 방언의 식별자 글자({@code #}: ORACLE·MSSQL, {@code @}: MSSQL), 공백이 아닌 ASCII 밖의
   * 글자(POSTGRESQL 은 ASCII 밖의 모든 글자)가 온다. 이름을 잘라 쓰지 않는다.
   */
  INVALID_PARAMETER_NAME(false),

  /** 닫히지 않은 문자열 (Oracle q-quote 포함). */
  UNTERMINATED_STRING(true),

  /** 닫히지 않은 따옴표 식별자 ({@code "..."}, MariaDB {@code `...`}, SQL Server {@code [...]}). */
  UNTERMINATED_QUOTED_IDENTIFIER(true),

  /** 닫히지 않은 블록 주석. */
  UNTERMINATED_COMMENT(true),

  /** 닫히지 않은 PostgreSQL 달러 인용 ({@code $$...}, {@code $tag$...}). */
  UNTERMINATED_DOLLAR_QUOTE(true),

  /** Oracle q-quote 의 구분자가 공백 문자다. */
  INVALID_QUOTE_DELIMITER(true),

  /**
   * 서버와 드라이버가 인용이나 주석의 경계를 다르게 읽거나 드라이버가 글을 고쳐 쓸 수 있는 자리. 렉서는 어느 한쪽을 고르지 않고 거부할 오류로 남긴다.
   *
   * <ul>
   *   <li>POSTGRESQL: 서버(scan.l)와 PgJDBC 42.7.14({@code org.postgresql.core.Parser})가 다를 수 있는
   *       {@code $} (달러 인용을 여는지, 태그를 어디까지 읽는지), {@code E'} (E 문자열을 여는지), {@code ''} 뒤에 따옴표를 숨기는
   *       역슬래시({@code \'})가 있는 E 문자열, 줄 바꿈을 넘어 이어지는 E 문자열, {@code /*}{@code /}.
   *   <li>ORACLE: {@code q'}, {@code nq'}, {@code N'} 바로 앞의 글자·숫자가 아닌 ASCII 밖의 글자(결합 문자, 이모지 같은 보조
   *       평면의 글자 등. 코드 포인트로 본다). 따옴표를 구분자로 쓴 {@code q''...''}. 그리고 ojdbc 가 다르게 읽는 자리 (P2-07a,
   *       {@link OracleDriverReading}): 홀로 선 콜론, JSON 의 괄호 안에서 매개변수 옆의 낱말 {@code j} 등.
   *   <li>MARIADB: 글에 <code>&#123;</code> 가 있을 때 코드의 {@code --x}, {@code //}, 남긴 힌트 바로 뒤의 {@code *}
   *       와 {@code /} (P2-07a, Connector/J 의 이스케이프 처리는 거기서 주석을 연다).
   *   <li>MSSQL: 문자열과 따옴표 식별자 안을 포함해 어디에든 있는 <code>&#123;</code>, 공백 여럿, {@code limit} (P2-07a,
   *       드라이버가 {@code TOP} 으로 고쳐 쓴다). 주석 안의 것은 주석과 함께 빠진다.
   *   <li>모든 방언: 따옴표·주석 밖의 <code>&#123;</code> (JDBC 이스케이프. POSTGRESQL 은 P2-03 부터, 나머지는 P2-07a 부터).
   * </ul>
   */
  AMBIGUOUS_QUOTE(true),

  /**
   * 짝이 맞지 않는 UTF-16 서로게이트 (홀로 남은 상위 또는 하위 서로게이트, P2-04 C3-R1). 모든 방언에서 자리와 관계없이(코드, 문자열, 따옴표 식별자,
   * 주석, 달러 인용 안도) 그런 글자마다 하나다. 드라이버는 SQL 을 UTF-8 바이트로 보내고({@code String.getBytes}), Java 는 이 글자를
   * {@code ?} 로 바꾸므로 서버가 읽는 글이 렉서가 읽은 글과 달라진다. 예: POSTGRESQL 에서 이 글자 바로 뒤의 {@code E'} 는 렉서와 PgJDBC
   * 에게는 식별자의 일부지만 서버에게는 {@code ?} 뒤의 E 문자열이다.
   */
  UNPAIRED_SURROGATE(true),

  /**
   * 줄 주석({@code --}, MariaDB 의 {@code #}) 안에서 서버가 주석을 끝낼 수도 있는 글자 (P2-04 D-C3-1): 홀로 선 CR({@code
   * \r} 바로 뒤가 {@code \n} 이 아닌 것), VT(U+000B), FF(U+000C), NEL(U+0085), LS(U+2028), PS(U+2029),
   * NUL(U+0000). MARIADB, ORACLE, MSSQL 에서 그런 글자마다 하나이고(여는 {@code --}·{@code #} 바로 뒤의 글자도), 시작 위치는
   * 그 글자다. CRLF 는 보통의 줄 끝이다.
   *
   * <p>왜 오류인가: 줄 주석이 끝나는 글자는 서버마다 다르다. POSTGRESQL(scan.l)은 {@code \n} 과 {@code \r}, MARIADB
   * (sql_lex.cc)는 {@code \n} 과 NUL, ORACLE(통합 시험이 23ai 에서 고정한다)은 {@code \n} 뿐이다. SQL Server 는
   * {@code \n} 과 {@code \r} 이고 나머지 여섯에서는 끝나지 않는다 (2022, 16.0.4335.5 에서 한 번 관찰했다. 되풀이하는 시험은 없다,
   * ADR-036 결정 11). 렉서가 주석이 끝났다고 본 뒤의 글을 서버는 주석으로 읽으면 (또는 그 반대이면) 렉서가 연 문자열이 서버의 코드를 숨긴다. 예:
   * MARIADB 의 {@code -- <CR>'<LF>1 FOR UPDATE #'}. 그래서 세 DB 에서는 서버의 규칙을 하나하나 따르지 않고 이 글자들을 모두
   * 거부한다(fail closed). POSTGRESQL 은 서버의 규칙대로 읽으므로 이 발견 사항이 없다.
   */
  AMBIGUOUS_COMMENT_END(true),

  /**
   * 빼고 보낼 수 없는 주석 (P2-07a, 사람의 결정 Q11). 실행하는 글은 주석을 공백으로 바꾼 글인데 ({@link
   * NamedParameterSql#sqlWithoutComments()}), 다음은 말없이 빼지도 그대로 보내지도 않는다.
   *
   * <ul>
   *   <li>공백으로 바꾸면 다르게 읽히는 글: 새 주석이 생기거나 (MARIADB 의 {@code 1--}<code>&#47;*c*&#47;</code>{@code 2}.
   *       서버는 {@code --} 뒤에 공백이 있어야 주석으로 읽는다) 매개변수가 달라진다.
   *   <li>남길 힌트({@code SELECT} 바로 뒤의 <code>&#47;*+ … *&#47;</code>)의 내용에 <code>&#47;*</code>,
   *       {@code --}, <code>&#123;</code>, <code>&#125;</code>, 백슬래시, 힌트 안에서 닫히지 않거나 서로 겹친
   *       따옴표({@code '}, {@code "}, {@code `})가 있다. 시작 위치는 힌트다.
   *   <li>POSTGRESQL 의 두 문자열 사이에 블록 주석과 줄 바꿈이 있다 ({@code 'a'}<code>&#47;*c*&#47;</code>, 다음 줄의
   *       {@code 'b'}): 서버는 줄 바꿈을 넘어 문자열을 잇지만 블록 주석이 있으면 잇지 않는다. 시작 위치는 첫 블록 주석이다.
   *   <li>ORACLE 의 {@code SELECT} 바로 뒤의 {@code --+}: 서버에게는 힌트다. <code>&#47;*+ … *&#47;</code> 로 쓰면
   *       된다.
   * </ul>
   */
  COMMENT_NOT_REMOVABLE(true);

  private final boolean lexicalError;

  SqlLexFindingKind(boolean lexicalError) {
    this.lexicalError = lexicalError;
  }

  /** SQL 을 끝까지 읽을 수 없게 한 오류이면 true. */
  public boolean isLexicalError() {
    return lexicalError;
  }
}
