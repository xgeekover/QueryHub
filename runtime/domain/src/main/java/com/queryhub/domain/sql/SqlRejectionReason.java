package com.queryhub.domain.sql;

/**
 * SQL 검사기(application 의 포트 {@code SqlInspector})가 SQL 을 거부한 이유 (P2-04 F7, ADR-036). 목록과 순서는 고정이다.
 * 검사의 규칙은 그 포트에 적힌 순서로 보고 처음 맞는 이유 하나만 돌려준다 (이 enum 의 순서가 아니다).
 *
 * <p>조회 실패({@link com.queryhub.domain.query.QueryFailedException})가 이 이유를 나르므로 domain 에 있다 (P2-05.
 * domain 은 application 을 모른다, ArchUnit R3).
 */
public enum SqlRejectionReason {

  /** 문장이 없다: 빈 SQL, 공백과 주석뿐인 SQL, {@code ;} 뿐인 SQL. */
  EMPTY_SQL,

  /** 검사기의 상한({@code SqlInspector.MAX_SQL_LENGTH}, UTF-16 문자 수)보다 길다. 렉서와 파서를 부르기 전에 본다. */
  SQL_TOO_LONG,

  /**
   * 렉서 오류: 닫히지 않은 문자열·따옴표 식별자·주석·달러 인용, 공백 구분자의 Oracle q-quote, 서버와 드라이버가 다르게 읽을 수 있는 인용, 짝이 맞지 않는
   * 서로게이트, 서버가 끝을 다르게 읽을 수 있는 줄 주석 ({@code SqlLexFindingKind#isLexicalError()}, ADR-037 결정 6). 파서가
   * 읽을 글(파서용 글)의 경계 문제도 여기에 든다: 안전하지 않은 따옴표 식별자, PostgreSQL 의 유니코드 이스케이프 인용, DB 는 코드로 읽지만 파서만 주석이나
   * 인용의 시작으로 읽는 글자가 남은 경우, 파서가 읽은 토큰의 경계가 렉서와 어긋난 경우, 따옴표 없는 이름에 그 DB 가 받지 않는 글자가 있는 경우, 숫자에 낱말이나
   * 이름이 붙어 있어 숫자의 끝을 DB 가 다르게 읽을 수 있는 경우 ({@code 1.5EDELETE}).
   */
  LEXICAL_ERROR,

  /** MariaDB 의 실행되는 주석 ({@code /*!}, {@code /*M!}). 렉서는 그 안을 보지 않으므로 문장 수를 믿을 수 없다. */
  EXECUTABLE_COMMENT,

  /** 문장이 둘 이상이거나 문장 구분자 {@code ;} 가 있다 (끝의 {@code ;} 하나도. 실행할 글에서 빼는 것은 주석뿐이다). */
  MULTIPLE_STATEMENTS,

  /** 이름 없는 매개변수 모양: {@code ?}, {@code :1}, PostgreSQL 의 {@code $1}. 매개변수는 {@code :name} 만 받는다. */
  POSITIONAL_PARAMETER,

  /** 이름 규칙을 어긴 매개변수 ({@code :} 뒤의 이름이 64 자를 넘거나 이름을 깨는 글자가 이어진다, ADR-037 결정 7). */
  INVALID_PARAMETER_NAME,

  /** 파서가 SQL 을 읽지 못했다 (문법 오류, 파서가 모르는 방언 문법). */
  PARSE_FAILED,

  /** 파서가 제한 시간 안에 끝나지 않았다. */
  PARSE_TIMEOUT,

  /**
   * 문장이 SELECT 가 아니다 (INSERT, UPDATE, DELETE, MERGE, DDL, CALL, EXECUTE, 블록, SET, 트랜잭션 제어 등). 검사기가
   * 끝까지 볼 수 없는 SELECT 도 닫힌 쪽으로 여기에 든다: 검사기가 모르는 구문, 식을 검사할 수 없는 날 글로만 가진 절, SQL Server 에서 구분자 없이
   * 이어진 다음 문장일 수 있는 것 (따옴표 없는 별칭 자리나 SELECT 하나에 있을 수 없는 자리의 예약어, T-SQL 에 없는 연산자와 절). 파서만 {@code
   * SELECT} 로 읽는 낱말({@code SEL})이 어디에든 있는 글도 여기에 든다.
   */
  NOT_SELECT,

  /** WITH 의 공통 테이블 식이 SELECT 가 아니다 (그 안의 INSERT, UPDATE, DELETE, MERGE. 중첩된 것도). */
  DATA_MODIFYING_CTE,

  /** SELECT ... INTO: 테이블, {@code OUTFILE}, {@code DUMPFILE}, 변수. 어디에 있든. */
  SELECT_INTO,

  /**
   * 잠금 절: {@code FOR UPDATE}, {@code FOR SHARE}, {@code FOR NO KEY UPDATE}, {@code FOR KEY SHARE},
   * {@code LOCK IN SHARE MODE}, 파서가 보여 주는 SQL Server 의 잠금 힌트. 어디에 있든.
   */
  LOCKING_CLAUSE,

  /**
   * DB 종류마다 정한 금지 함수의 호출 (ADR-036 의 목록). 어디에 있든. MariaDB 와 SQL Server 에서는 이름에 ASCII 밖의 글자가 든 함수 호출도
   * 여기에 든다. PostgreSQL 에서는 열 표기({@code x.f}, {@code (식).f})로 적은 것도 호출이다. 파서가 문장에서 빠뜨린 호출(Oracle 의
   * 괄호 없는 패키지 함수도)과 시퀀스의 다음 값도 토큰에서 찾아 여기에 넣는다.
   */
  FORBIDDEN_FUNCTION
}
