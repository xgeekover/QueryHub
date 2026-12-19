package com.queryhub.domain.sql;

/**
 * SQL 을 읽다가 찾은 것의 종류 (P2-03 F5). 찾기만 한다: 저장할 때 거부할지는 P2-06 이, 검사기에서 거부할지는 P2-04 가 정한다.
 *
 * <p>{@link #isLexicalError()} 가 true 인 종류는 SQL 을 끝까지 읽을 수 없었다는 뜻이다 (닫히지 않은 문자열·주석 등).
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
   * 서버와 드라이버가 인용이나 주석의 시작을 다르게 읽을 수 있는 자리. 렉서는 어느 한쪽을 고르지 않고 거부할 오류로 남긴다.
   *
   * <ul>
   *   <li>POSTGRESQL: 서버(scan.l)와 PgJDBC 42.7.14({@code org.postgresql.core.Parser})가 다를 수 있는
   *       {@code $} (달러 인용을 여는지, 태그를 어디까지 읽는지), {@code E'} (E 문자열을 여는지), {@code ''} 뒤에 역슬래시가 있는 E
   *       문자열, 줄 바꿈을 넘어 이어지는 E 문자열, {@code /*}{@code /}.
   *   <li>ORACLE: {@code q'}, {@code nq'}, {@code N'} 바로 앞의 글자·숫자가 아닌 ASCII 밖의 글자(결합 문자 등).
   * </ul>
   */
  AMBIGUOUS_QUOTE(true);

  private final boolean lexicalError;

  SqlLexFindingKind(boolean lexicalError) {
    this.lexicalError = lexicalError;
  }

  /** SQL 을 끝까지 읽을 수 없게 한 오류이면 true. */
  public boolean isLexicalError() {
    return lexicalError;
  }
}
