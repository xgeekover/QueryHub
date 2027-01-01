package com.queryhub.application.sql;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlRejectionReason;

/**
 * 출력 포트: SQL 원문 하나가 SELECT 문장 하나뿐인지 검사한다 (P2-04 F6-F9, ADR-036. 구현은 adapter-sql 에 있다).
 *
 * <p>받는 것은 정확히 한 문장의 SELECT 다 (WITH 가 앞에 와도 되고 UNION 같은 집합 연산, 괄호로 싼 SELECT 도). 그 밖의 모든 SQL 은 고정된
 * 이유 코드 ({@link SqlRejectionReason}) 하나로 거부한다. 받은 결과에는 실행할 글이 있다 ({@link
 * SqlInspection#executableSql()}, P2-07a, 사람의 결정 Q11): 원문의 주석을 같은 길이의 공백으로 바꾼 것이고 다른 글자는 고치지 않는다.
 * 검사는 그 글에 한 것이므로, 실행하는 쪽은 원문이 아니라 그 글을 보낸다. DB 의 힌트({@code SELECT} 바로 뒤의 <code>&#47;*+ … *&#47;
 * </code>)는 남고, 파서가 다시 찍어 낸 글이 아니다.
 *
 * <p>규칙은 다음 순서로 보고 처음 맞는 것이 이긴다.
 *
 * <ol>
 *   <li>{@code type} 이나 {@code sql} 이 null 이면 {@link NullPointerException} (메시지는 고정이고 SQL 이 없다).
 *   <li>{@value #MAX_SQL_LENGTH} 자(UTF-16 문자 수)보다 길면 {@link SqlRejectionReason#SQL_TOO_LONG}. 렉서와
 *       파서를 부르기 전이다.
 *   <li>렉서({@code NamedParameterSql.parse}, ADR-037)의 결과: 렉서 오류(JDBC 드라이버가 다르게 읽거나 고쳐 쓰는 글과, 빼고 보낼
 *       수 없는 주석도, P2-07a)는 {@link SqlRejectionReason#LEXICAL_ERROR}, 실행되는 주석은 {@link
 *       SqlRejectionReason#EXECUTABLE_COMMENT}, 문장 0 개는 {@link SqlRejectionReason#EMPTY_SQL}, 구분자가
 *       있거나 문장이 둘 이상이면 {@link SqlRejectionReason#MULTIPLE_STATEMENTS}, {@code ?}·{@code :1}·{@code
 *       $1} 은 {@link SqlRejectionReason#POSITIONAL_PARAMETER}, 규칙을 어긴 이름은 {@link
 *       SqlRejectionReason#INVALID_PARAMETER_NAME}.
 *   <li>파서용 글: 파서는 원문이 아니라 렉서가 만든 글(주석과 코드의 줄 바꿈과 탭은 공백, 문자열은 자리표)을 읽는다. 그 글을 만들 수 없거나 (안전하지 않은 따옴표
 *       식별자, PostgreSQL 의 유니코드 이스케이프 인용), 그 글의 코드에 파서만 주석이나 인용의 시작으로 읽는 글자가 남았으면 {@link
 *       SqlRejectionReason#LEXICAL_ERROR}.
 *   <li>파서: 제한 시간을 넘으면 {@link SqlRejectionReason#PARSE_TIMEOUT}, 읽지 못하면 {@link
 *       SqlRejectionReason#PARSE_FAILED}, 파서가 읽은 토큰의 경계가 렉서와 어긋나거나 따옴표 없는 이름에 그 DB 가 받지 않는 글자가 있거나
 *       숫자에 낱말이 붙어 있으면({@code 1.5EDELETE}: DB 는 숫자와 다음 문장으로 읽을 수 있다) {@link
 *       SqlRejectionReason#LEXICAL_ERROR}, 문장이 정확히 하나가 아니면 {@link
 *       SqlRejectionReason#MULTIPLE_STATEMENTS}, 파서가 {@code SELECT} 로 읽은 낱말이 {@code SELECT} 가
 *       아니면({@code SEL}) {@link SqlRejectionReason#NOT_SELECT}.
 *   <li>문장의 구조: SELECT 가 아니면 {@link SqlRejectionReason#NOT_SELECT}, SELECT 가 아닌 공통 테이블 식은 {@link
 *       SqlRejectionReason#DATA_MODIFYING_CTE}, INTO 는 {@link SqlRejectionReason#SELECT_INTO}, 잠금
 *       절은 {@link SqlRejectionReason#LOCKING_CLAUSE}, 금지 함수는 {@link
 *       SqlRejectionReason#FORBIDDEN_FUNCTION}.
 *   <li>파서가 읽은 토큰 (구조가 받은 문장만): 파서가 빠뜨리거나 DB 와 다르게 읽은 것이다. MariaDB 의 {@code LOCK IN SHARE MODE} 는
 *       {@link SqlRejectionReason#LOCKING_CLAUSE}, 금지 함수의 이름 바로 뒤의 괄호, 시퀀스의 다음 값, Oracle 에서 괄호 없이
 *       부르는 {@code dbms_}·{@code utl_} 패키지의 함수({@code dbms_random.value})는 {@link
 *       SqlRejectionReason#FORBIDDEN_FUNCTION}.
 *   <li>SQL Server 만: SELECT 하나에 있을 수 없는 따옴표 없는 T-SQL 예약어나 T-SQL 에 없는 연산자와 절({@code DIV}, {@code
 *       LIMIT})이 있으면 {@link SqlRejectionReason#NOT_SELECT}. 구분자 없이 이어진 다음 문장을 파서가 피연산자로 읽은 것일 수 있다.
 *   <li>매개변수: 렉서가 찾은 {@code :이름} 과 파서가 매개변수로 읽은 것이 하나씩 짝이 맞지 않으면({@code x:a}, {@code :a.f}) {@link
 *       SqlRejectionReason#LEXICAL_ERROR} (P2-07a).
 * </ol>
 *
 * <p>SQL 은 로그와 예외에 남기지 않는다: 결과({@link SqlInspection})의 {@code toString} 은 SQL 을 보이지 않고, 구현은 SQL 내용
 * 때문에 예외를 던지거나 SQL 을 로그에 쓰지 않는다 (파서의 예외는 이유 코드로 바꾼다). 구현은 상태가 없고 여러 스레드에서 함께 써도 된다.
 */
public interface SqlInspector {

  /** 검사하는 SQL 의 최대 길이 (UTF-16 문자 수). 저장하는 SQL 의 상한(사람의 결정 R8, 10만 자)과 같다. */
  int MAX_SQL_LENGTH = 100_000;

  /**
   * SQL 원문 하나를 검사한다.
   *
   * @param type DB 종류. 방언의 인용·주석 규칙과 금지 함수 목록을 고른다
   * @param sql SQL 원문 (주석도 그대로)
   * @return 받으면 매개변수 이름과 실행할 글을 담은 ACCEPT, 거부하면 이유 하나를 담은 REJECT
   * @throws NullPointerException type 이나 sql 이 null 이면. SQL 내용 때문에는 어떤 예외도 던지지 않는다
   */
  SqlInspection inspect(DatabaseType type, String sql);
}
