package com.queryhub.application.sql;

import com.queryhub.domain.connection.DatabaseType;

/**
 * 출력 포트: SQL 원문 하나가 SELECT 문장 하나뿐인지 검사한다 (P2-04 F6-F9, ADR-036. 구현은 adapter-sql 에 있다).
 *
 * <p>받는 것은 정확히 한 문장의 SELECT 다 (WITH 가 앞에 와도 되고 UNION 같은 집합 연산, 괄호로 싼 SELECT 도). 그 밖의 모든 SQL 은 고정된
 * 이유 코드 ({@link SqlRejectionReason}) 하나로 거부한다. 검사기는 SQL 을 고쳐 쓰지 않는다: 실행하는 SQL 은 원문 그대로이고, 파서가 다시 찍어
 * 낸 글이 아니다.
 *
 * <p>규칙은 다음 순서로 보고 처음 맞는 것이 이긴다.
 *
 * <ol>
 *   <li>{@code type} 이나 {@code sql} 이 null 이면 {@link NullPointerException} (메시지는 고정이고 SQL 이 없다).
 *   <li>{@value #MAX_SQL_LENGTH} 자(UTF-16 문자 수)보다 길면 {@link SqlRejectionReason#SQL_TOO_LONG}. 렉서와
 *       파서를 부르기 전이다.
 *   <li>렉서({@code NamedParameterSql.parse}, ADR-037)의 결과: 렉서 오류는 {@link
 *       SqlRejectionReason#LEXICAL_ERROR}, 실행되는 주석은 {@link SqlRejectionReason#EXECUTABLE_COMMENT},
 *       문장 0 개는 {@link SqlRejectionReason#EMPTY_SQL}, 구분자가 있거나 문장이 둘 이상이면 {@link
 *       SqlRejectionReason#MULTIPLE_STATEMENTS}, {@code ?}·{@code :1}·{@code $1} 은 {@link
 *       SqlRejectionReason#POSITIONAL_PARAMETER}, 규칙을 어긴 이름은 {@link
 *       SqlRejectionReason#INVALID_PARAMETER_NAME}.
 *   <li>파서용 글: 파서는 원문이 아니라 렉서가 만든 글(DB 의 주석은 공백, 문자열은 자리표)을 읽는다. 그 글을 만들 수 없거나 (안전하지 않은 따옴표 식별자,
 *       PostgreSQL 의 유니코드 이스케이프 인용), 그 글의 코드에 파서만 주석이나 인용의 시작으로 읽는 글자가 남았으면 {@link
 *       SqlRejectionReason#LEXICAL_ERROR}.
 *   <li>파서: 제한 시간을 넘으면 {@link SqlRejectionReason#PARSE_TIMEOUT}, 읽지 못하면 {@link
 *       SqlRejectionReason#PARSE_FAILED}, 파서가 읽은 토큰의 경계가 렉서와 어긋나면 {@link
 *       SqlRejectionReason#LEXICAL_ERROR}, 문장이 정확히 하나가 아니면 {@link
 *       SqlRejectionReason#MULTIPLE_STATEMENTS}.
 *   <li>문장의 구조: SELECT 가 아니면 {@link SqlRejectionReason#NOT_SELECT}, SELECT 가 아닌 공통 테이블 식은 {@link
 *       SqlRejectionReason#DATA_MODIFYING_CTE}, INTO 는 {@link SqlRejectionReason#SELECT_INTO}, 잠금
 *       절은 {@link SqlRejectionReason#LOCKING_CLAUSE}, 금지 함수는 {@link
 *       SqlRejectionReason#FORBIDDEN_FUNCTION}.
 * </ol>
 *
 * <p>SQL 은 어디에도 남기지 않는다: 결과({@link SqlInspection})는 SQL 을 담지 않고, 구현은 SQL 내용 때문에 예외를 던지거나 SQL 을 로그에
 * 쓰지 않는다 (파서의 예외는 이유 코드로 바꾼다). 구현은 상태가 없고 여러 스레드에서 함께 써도 된다.
 */
public interface SqlInspector {

  /** 검사하는 SQL 의 최대 길이 (UTF-16 문자 수). 저장하는 SQL 의 상한(사람의 결정 R8, 10만 자)과 같다. */
  int MAX_SQL_LENGTH = 100_000;

  /**
   * SQL 원문 하나를 검사한다.
   *
   * @param type DB 종류. 방언의 인용·주석 규칙과 금지 함수 목록을 고른다
   * @param sql 실행할 SQL 원문
   * @return 받으면 매개변수 이름을 담은 ACCEPT, 거부하면 이유 하나를 담은 REJECT
   * @throws NullPointerException type 이나 sql 이 null 이면. SQL 내용 때문에는 어떤 예외도 던지지 않는다
   */
  SqlInspection inspect(DatabaseType type, String sql);
}
