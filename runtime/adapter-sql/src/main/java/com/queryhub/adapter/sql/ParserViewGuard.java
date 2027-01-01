package com.queryhub.adapter.sql;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.ParameterOccurrence;
import com.queryhub.domain.sql.SqlParserView;
import com.queryhub.domain.sql.SqlParserView.Span;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.Token;

/**
 * 파서용 글({@link SqlParserView})을 JSqlParser 5.4 가 DB 와 같은 경계로 읽는지 본다 (P2-04 cycle 2, 사람의 결정 Q3).
 * 어긋나면 검사기는 {@code LEXICAL_ERROR} 로 거부한다 (닫힌 쪽으로 실패).
 *
 * <p>파서용 글에서 DB 가 주석과 문자열로 보는 자리는 이미 공백과 {@link SqlParserView#LITERAL_PLACEHOLDER} 로 바뀌었다. 남은 위험은
 * JSqlParser 가 DB 의 코드 안에서 자기만의 주석이나 인용을 여는 것이다 (MariaDB 의 {@code --1} 은 DB 에게는 빼기 두 번인데 JSqlParser
 * 에게는 주석이다). 또 하나는 JSqlParser 가 DB 가 이름에 받지 않는 글자를 이름 토큰에 삼키는 것이고 (PostgreSQL 의 {@code a#f(1)}),
 * 마지막은 숫자가 끝나는 자리를 다르게 읽는 것이다 (SQL Server 의 {@code 1.5EDELETE}). 네 단계로 본다. 경계가 맞는 글에서 파서가 버리거나 다르게
 * 읽은 것을 토큰에서 찾는 검사({@link #hasListedCall}, {@link #hasCallWithoutParentheses}, {@link
 * #hasShareLock})와 매개변수를 견주는 검사({@link #parametersMatch}, P2-07a)는 {@link SelectShapeRules} 가 문장을
 * 받은 뒤에 따로 부른다. 파서가 SELECT 로 읽은 다른 낱말({@link #hasOtherWordForSelect})은 그 전에 본다. SQL Server 의 낱말 규칙은
 * {@link SqlServerSelectRules} 에 있다.
 *
 * <ol>
 *   <li>{@link #codeHasParserOnlyOpener} (파싱 전): 보호 구간 밖의 코드에 JSqlParser 가 주석이나 인용을 여는 글자가 있는지.
 *   <li>{@link #tokensMatch} (파싱 뒤): 파서가 실제로 읽은 토큰의 줄을 처음부터 끝까지 따라가며, 주석 토큰이 하나도 없고 문자열·인용 토큰이 보호
 *       구간과 정확히 겹치며, 토큰이 아닌 글이 공백뿐인지. 1 단계가 모르는 규칙이 있어도 여기서 걸린다.
 *   <li>{@link #unquotedNamesFit} (파싱 뒤, cycle 4 D-C4-1): 보호 구간 밖의 이름 토큰이 그 DB 의 따옴표 없는 이름 글자만 담는지.
 *   <li>{@link #hasGluedNumber} (파싱 뒤, P2-05 D-P205-12): 숫자 토큰이 낱말이나 이름에 붙어 있는지.
 * </ol>
 *
 * <p>JSqlParser 5.4 의 토큰 규칙 (이 검사기의 설정으로 {@code CCJSqlParserTokenManager} 를 돌려 확인했다. {@code
 * JSqlParserContractTest} 가 고정한다):
 *
 * <ul>
 *   <li>{@code LINE_COMMENT}: {@code --} 와 {@code //} 부터 {@code \n} 이나 {@code \r} 앞까지. 방언과 관계없다
 *       (MariaDB 의 {@code --1} 과 모든 방언의 {@code //} 는 DB 에게 코드다).
 *   <li>{@code MULTI_LINE_COMMENT}: {@code /*} 부터. 중첩을 센다.
 *   <li>{@code HASH_LINE_COMMENT}: {@code withHashLineComments} 를 켰을 때만. 검사기는 켜지 않으므로 {@code #} 는
 *       연산자나 식별자의 글자다 (PostgreSQL 의 {@code #>}, SQL Server 의 {@code #tmp}). 설정과 관계없이 U+0001 은 이 주석을
 *       연다. 그 글은 {@link #tokensMatch} 가 거부한다.
 *   <li>건너뛰는 글자: 공백, 탭, LF, CR 뿐이다. 파서용 글의 코드에는 공백만 남는다 (P2-06a, D-P206-4, D-P206-5).
 *   <li>{@code S_CHAR_LITERAL}: {@code '...'} (접두사 {@code N E R B RB _utf8 Q NQ}), 태그 없는 달러 인용
 *       {@code $$...$$} (방언과 관계없이). q-quote 는 마지막 닫는 글자까지 읽고 {@code q''} 처럼 {@code '} 도 구분자로 받는다.
 *   <li>{@code S_HEX}: {@code X'...'} (와 {@code 0x...}). {@code X'...'} 는 닫는 따옴표 뒤의 공백과, 공백을 사이에 두고
 *       이어진 {@code '...'} 까지 토큰 하나로 읽는다. 끝에 공백을 담는 토큰은 이것뿐이다. 그래서 토큰이 끝나는 자리는 {@link #endOf} 로 센다
 *       (P2-06a, D-P206-8).
 *   <li>{@code S_QUOTED_IDENTIFIER}: {@code "..."}, {@code `...`} (방언과 관계없이), {@code [...]} (SQL
 *       Server 설정의 {@code withSquareBracketQuotation} 일 때만. 끄면 {@code [} 하나로 되돌린다).
 *   <li>{@code $tag$...$tag$} 는 {@code withDollarQuotedStringTags} 를 켰을 때만 문자열이다. 검사기는 켜지 않는다.
 *   <li>{@code ST_SEMICOLON} (문장 구분자): {@code ;}, 이어진 LF 셋, 앞뒤가 LF 인 {@code GO}(대소문자 무시)와 {@code
 *       /}. 파서용 글의 코드에는 LF 와 CR 이 없으므로 {@code ;} 만 남고, 그것은 렉서가 먼저 거부한다 (P2-06a, D-P206-4).
 *   <li>읽지 못하는 글자: 렉서는 예외를 던진다. 그러나 이름이나 {@code *} 다음의 토큰을 미리 볼 때는 파서가 그 예외를 삼키고, 그 글자가 글의 맨 끝이면 다음
 *       토큰을 EOF 로 읽어 문장을 받는다 ({@code SELECT a FROM t \}). 버린 글자는 토큰 뒤에 남으므로 {@link #tokensMatch} 가
 *       거부한다 (P2-06a, D-P206-9).
 * </ul>
 */
final class ParserViewGuard {

  private ParserViewGuard() {}

  /**
   * 보호 구간 밖의 코드에 JSqlParser 가 주석이나 인용을 여는 것이 있으면 true: {@code --}, {@code //}, {@code /*}, 따옴표
   * {@code '}, {@code "}, {@code `}, {@code $$}, 그리고 SQL Server 의 {@code [}. 렉서는 {@code '} 와 {@code
   * "} (와 MariaDB 의 {@code `}, SQL Server 의 {@code [})를 언제나 문자열이나 식별자로 읽으므로 코드에 남는 것은 DB 에게도 코드인
   * 글자다 (예: PostgreSQL 의 연산자 글자 {@code `}).
   */
  static boolean codeHasParserOnlyOpener(DatabaseType type, SqlParserView view) {
    String text = view.text();
    List<Span> spans = view.spans();
    int spanIndex = 0;
    int i = 0;
    while (i < text.length()) {
      if (spanIndex < spans.size() && spans.get(spanIndex).start() == i) {
        i = spans.get(spanIndex++).end();
        continue;
      }
      int codeEnd = spanIndex < spans.size() ? spans.get(spanIndex).start() : text.length();
      char c = text.charAt(i);
      char next = i + 1 < codeEnd ? text.charAt(i + 1) : '\0';
      if (c == '\'' || c == '"' || c == '`' || (c == '[' && type == DatabaseType.MSSQL)) {
        return true;
      }
      if ((c == '-' && next == '-')
          || (c == '/' && (next == '/' || next == '*'))
          || (c == '$' && next == '$')) {
        return true;
      }
      i++;
    }
    return false;
  }

  /**
   * 파서가 읽은 토큰의 줄이 파서용 글의 경계와 맞으면 true. {@code first} 는 파싱하기 전의 {@code CCJSqlParser.token} (첫 토큰 앞의
   * 빈 토큰)이고, 파싱이 성공했으므로 줄은 EOF 까지 이어진다.
   *
   * <p>맞는다는 것: 어떤 토큰에도 주석(special token)이 붙어 있지 않다. 토큰의 글은 그 위치({@code absoluteBegin}, 1 부터)의 글과 같고
   * 앞 토큰과 겹치지 않는다. 첫 토큰의 앞, 토큰과 토큰의 사이, 마지막 토큰의 뒤에는 공백만 있다: 파서가 토큰으로 내지 않은 글자는 DB 만 읽는 글자이므로 거부한다.
   * 보호 구간에 닿지 않는 토큰은 문자열·인용 종류가 아니고 따옴표를 담지 않는다. 보호 구간에 닿는 토큰은 그 구간 하나에서 정확히 끝난다({@link #endOf}):
   * 문자열 자리표는 {@code S_CHAR_LITERAL} 이나 {@code S_HEX} 이고 앞에 붙은 것이 ASCII 글자·숫자·{@code _} 의 접두사뿐이며 그
   * 접두사가 {@code :} 바로 뒤에 있지 않고({@code a:X'0A'} 의 {@code X} 는 렉서에게 매개변수의 이름이다), 따옴표 식별자는 {@code
   * S_QUOTED_IDENTIFIER} 이고 구간과 같다. 모든 보호 구간이 이렇게 한 번씩 덮인다.
   */
  static boolean tokensMatch(Token first, SqlParserView view) {
    if (first == null) {
      return false;
    }
    String text = view.text();
    List<Span> spans = view.spans();
    int spanIndex = 0;
    int previousEnd = 0;
    for (Token token = first.next; ; token = token.next) {
      if (token == null || token.specialToken != null) {
        return false;
      }
      if (token.kind == CCJSqlParserConstants.EOF) {
        return spanIndex == spans.size() && isBlank(text, previousEnd, text.length());
      }
      String image = token.image;
      int start = token.absoluteBegin - 1;
      if (image == null
          || image.isEmpty()
          || start < previousEnd
          || !text.startsWith(image, start)
          || !isBlank(text, previousEnd, start)) {
        return false;
      }
      int end = endOf(token);
      Span span = spanIndex < spans.size() ? spans.get(spanIndex) : null;
      if (span != null && span.end() <= start) {
        // 이 구간을 덮는 토큰이 없었다.
        return false;
      }
      if (span == null || span.start() >= end) {
        if (isQuotedKind(token.kind) || hasQuote(image)) {
          return false;
        }
      } else if (!coversExactly(token, start, end, span, text)) {
        return false;
      } else {
        spanIndex++;
      }
      previousEnd = end;
    }
  }

  /**
   * 보호 구간 밖에서 파서가 이름으로 읽은 토큰이 그 DB 가 따옴표 없는 이름에 받는 글자만 담으면 true (P2-04 cycle 4, Queen 의 결정 D-C4-1).
   * {@link #tokensMatch} 가 true 일 때 부른다. false 면 검사기는 {@code LEXICAL_ERROR} 로 거부한다.
   *
   * <p>왜: JSqlParser 5.4 의 {@code S_IDENTIFIER} 는 DB 가 이름에 받지 않는 글자도 삼킨다. PostgreSQL 은 {@code
   * a#pg_terminate_backend(1)} 를 연산자 {@code #} 와 함수 호출로 읽는데 파서는 이름 하나로 읽어 금지 함수 검사를 비켜 간다 (review A
   * F2). Oracle 은 이름 안의 서식 문자를 받지 않고, SQL Server 는 {@code x<U+200B>DELETE} 를 U+200B 에서 둘로 나눈다 (F3).
   * SQL Server 도 U+FEFF 는 이름의 글자로 받지만 (둘 다 2022, 16.0.4335.5 에서 한 번 관찰했다) 서식 문자는 모두 거부한다. SQL
   * Server, Oracle, PostgreSQL 은 {@code 1SHUTDOWN} 을 숫자와 낱말로 읽는데 파서는 이름 하나로 읽는다.
   *
   * <p>이름 토큰: 종류가 {@code S_IDENTIFIER} 나 {@code S_AT_IDENTIFIER} 인 토큰, 그리고 숫자 종류({@code S_LONG},
   * {@code S_DOUBLE}, {@code S_HEX})가 아니면서 ASCII 글자·숫자·{@code _} 나 U+0080 이상의 글자를 하나라도 담은 모든 토큰
   * (낱말, {@code S_PARAMETER} 등). 이름 토큰의 모든 글자가 {@link #isNameChar} 이어야 한다. 낱말 토큰({@code NEXTVAL
   * FOR}) 안의 ASCII 공백은 받는다 (파서용 글의 코드에는 줄 바꿈과 탭이 없다). 첫 글자: MARIADB 밖에서는 ASCII 숫자가 아니어야 하고 (DB 는
   * 숫자와 낱말로 나눠 읽는다), ORACLE 과 MSSQL 에서는 유니코드의 어떤 십진 숫자도 아니어야 한다 ({@link Character#isDigit(int)}, 코드
   * 포인트로 본다. P2-05, P2-04 cycle 4 리뷰 A 의 C4A-1: 두 서버의 이름은 글자로 시작하므로 {@code <U+0661>DELETE} 를 이름 하나로
   * 믿지 않는다). MARIADB 는 {@code 1e5x} 처럼 지수 숫자로 시작하지 않아야 하며, MSSQL 은 {@code $} 가 아니어야 한다 (돈 상수 {@code
   * $1}). MARIADB 의 {@code S_AT_IDENTIFIER} 는 앞의 {@code @}·{@code @@} 를 변수 표시로 떼고 나머지를 본다. 숫자 토큰은
   * ASCII 만 담아야 한다.
   */
  static boolean unquotedNamesFit(DatabaseType type, Token first, SqlParserView view) {
    if (first == null) {
      return false;
    }
    List<Span> spans = view.spans();
    int spanIndex = 0;
    for (Token token = first.next; ; token = token.next) {
      if (token == null || token.image == null) {
        return false;
      }
      if (token.kind == CCJSqlParserConstants.EOF) {
        return true;
      }
      int start = token.absoluteBegin - 1;
      int end = start + token.image.length();
      while (spanIndex < spans.size() && spans.get(spanIndex).end() <= start) {
        spanIndex++;
      }
      boolean touchesSpan = spanIndex < spans.size() && spans.get(spanIndex).start() < end;
      // 보호 구간에 닿는 토큰(문자열 자리표와 그 접두사, 따옴표 식별자)은 tokensMatch 가 본다.
      if (!touchesSpan && !tokenFits(type, token.kind, token.image)) {
        return false;
      }
    }
  }

  /**
   * 숫자 토큰({@code S_LONG}, {@code S_DOUBLE}, {@code S_HEX}) 바로 뒤에 낱말이나 이름이 빈틈없이 붙어 있으면 true (P2-05,
   * D-P205-12). {@link #tokensMatch} 가 true 일 때 부른다. true 면 검사기는 {@code LEXICAL_ERROR} 로 거부한다.
   *
   * <p>왜: 숫자가 어디서 끝나는지를 JSqlParser 와 DB 가 다르게 읽는다. {@code SELECT 1.5EDELETE FROM t} 를 JSqlParser 는
   * 숫자 {@code 1.5} 와 별칭 {@code EDELETE} 로, SQL Server 는 지수의 숫자가 없는 {@code 1.5E} 와 다음 문장 {@code
   * DELETE FROM t} 로 읽는다 (SQL Server 2022 (16.0.4335.5) 에서 한 번 관찰했다. 되풀이하는 시험은 없다). {@code
   * 1.EDELETE} 와 {@code .5EDELETE} 도 같다. 어느 글자까지 숫자인지 DB 마다 따지지 않고, 붙여 쓴 것은 네 DB 에서 모두 거부한다. 그래서
   * {@code 1.5AS x}, {@code 1.5FROM t}, Oracle 의 {@code 1.5f}·{@code 1.5d} 도 거부한다 (알려진 잘못된 거부).
   *
   * <p>낱말이나 이름: ASCII 글자, {@code _}, {@code #}, {@code @}, {@code $}, U+0080 이상의 글자로 시작하는 토큰. 접두사가
   * 있는 문자열({@code 1.5E'x'})도 들어간다. 이름의 글자가 없는 연산자 토큰({@code @>})과 따옴표로 시작하는 토큰은 아니다. 점 없는 숫자와
   * {@code 0x} 뒤에 붙은 글자는 파서가 이름 하나로 읽으므로({@code 1EDELETE}, {@code 0xDELETE}) {@link
   * #unquotedNamesFit} 이 본다.
   *
   * <p>MARIADB 는 반대 순서도 본다: 낱말 바로 뒤의 {@code .5}. JSqlParser 는 {@code NOT.5} 를 {@code NOT} 과 숫자로 읽지만
   * MariaDB 의 렉서는 낱말에 붙은 점과 숫자를 {@code 이름.이름} 으로 읽는다 (12.3.4 에서 한 번 관찰했다. 되풀이하는 시험은 없다).
   *
   * <p>숫자가 끝나는 자리는 {@link #endOf} 다: {@code X'0A' AND} 는 붙어 있지 않고 {@code X'0A'AND} 는 붙어 있다.
   */
  static boolean hasGluedNumber(DatabaseType type, Token first) {
    for (Token token = first.next; token != null && token.next != null; token = token.next) {
      Token next = token.next;
      if (endOf(token) != next.absoluteBegin - 1) {
        continue;
      }
      if (isNumber(token.kind) && startsLikeName(next.image)) {
        return true;
      }
      if (type == DatabaseType.MARIADB
          && isNumber(next.kind)
          && isNameChar(type, token.image.codePointBefore(token.image.length()))) {
        return true;
      }
    }
    return false;
  }

  /**
   * 파서가 {@code SELECT} 로 읽은 토큰 가운데 글이 {@code SELECT} 가 아닌 것이 있으면 true (P2-05, D-P205-13). true 면
   * 검사기는 {@code NOT_SELECT} 로 거부한다.
   *
   * <p>왜: JSqlParser 는 {@code SEL} 도 {@code SELECT} 로 읽는다 (Teradata 의 줄임). 네 DB 에는 그런 낱말이 없다. SQL
   * Server 는 배치의 첫 문장에서 {@code EXEC} 를 생략할 수 있어서 {@code SEL 1} 이 이름이 {@code sel} 인 프로시저를 실행한다 (SQL
   * Server 2022 (16.0.4335.5) 에서 한 번 관찰했다. 되풀이하는 시험은 없다).
   *
   * <p>자리를 보지 않으므로 따옴표 없는 {@code t.sel} 과 매개변수 {@code :sel} 도 거부한다 (알려진 잘못된 거부. 이름은 따옴표로 싸고 매개변수는
   * 이름을 바꾼다).
   */
  static boolean hasOtherWordForSelect(Token first) {
    for (Token token = first.next; token != null && token.image != null; token = token.next) {
      if (token.kind == CCJSqlParserConstants.K_SELECT && !token.image.equalsIgnoreCase("SELECT")) {
        return true;
      }
    }
    return false;
  }

  /**
   * 파서가 읽은 토큰에 목록에 있는 함수의 호출 모양(점으로 이은 이름 바로 뒤의 여는 괄호)이 있으면 true (P2-05 cycle 2). 문장 객체를 보는 {@link
   * SelectShapeRules} 의 뒤에 서는 겹이다. true 면 검사기는 {@code FORBIDDEN_FUNCTION} 으로 거부한다.
   *
   * <p>왜: JSqlParser 5.4 는 {@code OVER}, {@code FILTER}, {@code WITHIN GROUP} 이 붙은 함수를 다른 노드로 옮길 때
   * 속성과 이름 붙은 인자를 버린다. {@code f(1).g(pg_sleep(1)) OVER ()} 와 {@code substring(pg_sleep(1)::text
   * FROM 1) OVER ()} 의 호출은 문장 객체에 없다. PostgreSQL 16 과 Oracle 23ai 는 이 모양을 구문 오류로 거부한다. 그러나 MariaDB
   * 12.3 은 {@code f(1).g(2)} 를 문법으로 읽고(이름을 찾지 못해 실패한다), SQL Server 는 확인하지 못했고, 파서를 올리면 버리는 자리가 늘 수
   * 있다.
   *
   * <p>목록의 이름을 열 목록이 있는 별칭이나 CTE 의 이름으로 쓴 것({@code WITH sleep(a) AS …})도 거부한다 (알려진 잘못된 거부). ASCII
   * 밖의 글자만으로는 거부하지 않는다: {@code WITH 통계(a) AS …} 는 받는다.
   */
  static boolean hasListedCall(DatabaseType type, Token first) {
    List<String> name = new ArrayList<>();
    boolean afterDot = false;
    for (Token token = first.next; token != null && token.image != null; token = token.next) {
      if (token.image.equals("(") && ForbiddenFunctions.isListedName(type, name)) {
        return true;
      }
      if (token.image.equals(".")) {
        afterDot = true;
        continue;
      }
      if (!afterDot) {
        name.clear();
      }
      name.add(token.image);
      afterDot = false;
    }
    return false;
  }

  /**
   * 파서가 읽은 토큰에 괄호 없이 값을 만드는 금지된 호출이 있으면 true (P2-05 cycle 3, D-P205-8, D-P205-11). {@link
   * #hasListedCall} 처럼 파서가 문장 객체에서 버린 것({@code f(1).g(NEXT VALUE FOR s) OVER ()}, {@code
   * f(1).g(dbms_random.value) OVER ()})을 잡는다. true 면 검사기는 {@code FORBIDDEN_FUNCTION} 으로 거부한다.
   *
   * <ul>
   *   <li>모든 DB: 파서의 {@code NEXTVAL} 토큰 가운데 {@code FOR} 로 끝나는 것({@code NEXT VALUE FOR}, {@code
   *       NEXTVAL FOR}). 같은 종류의 토큰인 홀로 선 {@code nextval} 은 열이나 별칭의 이름이므로 받는다.
   *   <li>ORACLE: 점으로 이은 이름 전체가 열의 규칙({@link ForbiddenFunctions#isForbiddenColumn})에 맞는 것. 마지막 부분이
   *       {@code nextval} 이거나 어느 부분이든 {@code dbms_}·{@code utl_} 로 시작하면 맞는다. 점이 없는 이름은 보지 않는다.
   * </ul>
   *
   * <p>토큰만으로는 호출인지 표인지 알 수 없으므로 그런 표나 스키마의 이름도 점으로 이어 쓰면 거부한다 ({@code FROM app.nextval}, {@code
   * FROM app.dbms_log}, {@code FROM dbms_app.t}, {@code dbms_log.*}, 알려진 잘못된 거부).
   */
  static boolean hasCallWithoutParentheses(DatabaseType type, Token first) {
    List<String> name = new ArrayList<>();
    boolean afterDot = false;
    for (Token token = first.next; token != null && token.image != null; token = token.next) {
      if (token.kind == CCJSqlParserConstants.K_NEXTVAL
          && !token.image.equalsIgnoreCase("nextval")) {
        return true;
      }
      if (token.image.equals(".")) {
        afterDot = true;
        continue;
      }
      if (!afterDot) {
        name.clear();
      }
      name.add(token.image);
      afterDot = false;
      boolean nameEnds = token.next == null || !".".equals(token.next.image);
      if (nameEnds && name.size() >= 2 && ForbiddenFunctions.isForbiddenColumn(type, name)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 파서가 읽은 토큰에 따옴표 없는 낱말 {@code LOCK IN SHARE MODE} 가 이어서 있으면 true (P2-05 cycle 3). MARIADB 에서만
   * 부른다. true 면 검사기는 {@code LOCKING_CLAUSE} 로 거부한다.
   *
   * <p>왜: JSqlParser 는 {@code SELECT a FROM value LOCK IN SHARE MODE} 를 값의 목록({@code VALUE} =
   * {@code VALUES})과 {@code IN} 식으로 읽는다. MariaDB 에서 {@code VALUE} 는 예약어가 아니어서 이름이 {@code value} 인
   * 표의 행을 잠근다. {@code LOCK} 은 MariaDB 의 예약어라 따옴표 없는 이름이 될 수 없으므로 이 규칙은 맞는 SELECT 를 거부하지 않는다.
   */
  static boolean hasShareLock(Token first) {
    List<String> phrase = List.of("LOCK", "IN", "SHARE", "MODE");
    int matched = 0;
    for (Token token = first.next; token != null && token.image != null; token = token.next) {
      if (!token.image.equalsIgnoreCase(phrase.get(matched))) {
        matched = 0;
      }
      if (token.image.equalsIgnoreCase(phrase.get(matched)) && ++matched == phrase.size()) {
        return true;
      }
    }
    return false;
  }

  /**
   * 렉서가 찾은 매개변수와 파서가 매개변수로 읽은 노드({@code found})가 하나씩 짝이 맞으면 true (P2-07a, ADR-036 결정 13). {@link
   * SelectShapeRules#check} 가 문장을 받은 뒤에 부른다. false 면 검사기는 {@code LEXICAL_ERROR} 로 거부한다.
   *
   * <p>왜: JSqlParser 5.4 는 이름, 숫자, 문자열, 괄호 바로 뒤의 {@code :a} 를 JSON 접근({@code x:a}, {@code 1:a},
   * {@code :a:b})이나 표의 부분({@code FROM t:a})으로, 대괄호 안의 {@code 1:n} 을 배열의 구간으로, {@code :a.f} 를 이름이
   * {@code a.f} 인 매개변수로 읽는다. 렉서와 {@link com.queryhub.domain.sql.NamedParameterSql#toJdbc() toJdbc}
   * 는 모두 매개변수로 읽는다. 그대로 받으면 검사한 문장과 서버가 읽는 문장의 구조가 다르다 ({@code x ?}, {@code ?.f}).
   *
   * <p>노드에는 위치가 없으므로 (파서가 이 노드에 토큰을 적지 않는다) 세 가지를 본다. 셋이 다 맞으면 노드마다 렉서의 자리 하나가 있다:
   *
   * <ol>
   *   <li>렉서의 자리마다 파서가 읽은 토큰 {@code :} 와, 빈틈없이 이어진 이름 토큰이 있다.
   *   <li>노드의 기호는 모두 {@code :} 이고 ({@code &a} 는 아니다), 노드의 이름과 렉서의 이름은 같은 것이 같은 수만큼 있다. {@code : a}
   *       처럼 파서만 매개변수로 읽은 것도 여기서 걸린다.
   *   <li>렉서의 자리가 아닌 {@code :} 토큰 뒤의 낱말은 매개변수의 이름이 아니다. {@code SELECT x:a, : a} 는 이름의 수가 같아도 자리가
   *       다르다. 예외 하나: 바로 앞의 토큰이 문자열({@code S_CHAR_LITERAL})이고, 가장 안쪽에 열린 괄호가 {@code JSON_OBJECT} 나
   *       {@code JSON_OBJECTAGG} 바로 뒤에서 열린 {@code :} 는 보지 않는다. 키와 값의 사이({@code JSON_OBJECT('id':
   *       id)})이기 때문이다.
   * </ol>
   *
   * <p>3 의 예외가 안전한 까닭: 파서는 이 두 괄호의 바로 안에서 문자열 바로 뒤의 {@code : a} 를 매개변수로 읽지 않는다. 그래서 파서만 매개변수로 읽은
   * 노드가 있으면 그것은 {@code &} 이거나(2 가 거부한다) 3 이 보는 {@code :} 의 노드다.
   *
   * <p>예외를 더 넓히면 안 된다. 괄호를 보지 않던 첫 판은 너무 넓었다 (코드 리뷰 A4-R1). {@code JSON_ARRAY(} 안에서 파서는 쉼표 없이 다음 값을
   * 시작하므로 {@code JSON_ARRAY(a LIKE b ESCAPE '!' : zz)} 의 {@code : zz} 를 매개변수로 읽고, 그러면 {@code FROM
   * t:zz} 가 뒤에 있는 글이 이름의 수만으로 맞게 된다. 숫자, 이름, 닫는 괄호의 뒤도 안 된다: 파서는 {@code SELECT TOP 5 : a} 의 {@code
   * : a} 를 매개변수로 읽으므로 {@code SELECT TOP 5 : a, x:a} 가 맞게 된다. 파서가 그렇게 읽는지는 {@code
   * ParserViewGuardTest} 가 모든 키워드로 훑고, 받은 글에서 자리가 같다는 것은 {@code ParameterPlacePropertyTest} 가 본다.
   */
  static boolean parametersMatch(Token first, SqlParserView view, List<JdbcNamedParameter> found) {
    List<ParameterOccurrence> expected = view.parameters();
    if (found.size() != expected.size()) {
      return false;
    }
    Map<String, Integer> names = new HashMap<>();
    for (ParameterOccurrence occurrence : expected) {
      names.merge(occurrence.name().value(), 1, Integer::sum);
    }
    int seen = 0;
    // 열려 있는 괄호마다 하나: JSON_OBJECT 나 JSON_OBJECTAGG 바로 뒤에서 열렸으면 true.
    Deque<Boolean> brackets = new ArrayDeque<>();
    Token before = first;
    for (Token token = first.next;
        token != null && token.next != null;
        before = token, token = token.next) {
      if (token.image.equals("(") || token.image.equals("[")) {
        brackets.push(
            before.kind == CCJSqlParserConstants.K_JSON_OBJECT
                || before.kind == CCJSqlParserConstants.K_JSON_OBJECTAGG);
      } else if (token.image.equals(")") || token.image.equals("]")) {
        brackets.poll();
      }
      if (!token.image.equals(":")) {
        continue;
      }
      int start = token.absoluteBegin - 1;
      boolean behindJsonKey =
          before.kind == CCJSqlParserConstants.S_CHAR_LITERAL
              && Boolean.TRUE.equals(brackets.peek());
      if (seen < expected.size() && expected.get(seen).start() == start) {
        ParameterOccurrence occurrence = expected.get(seen++);
        if (token.next.absoluteBegin - 1 != start + 1
            || !token.next.image.equals(occurrence.name().value())) {
          return false;
        }
      } else if (!behindJsonKey && names.containsKey(token.next.image)) {
        return false;
      }
    }
    if (seen != expected.size()) {
      return false;
    }
    for (JdbcNamedParameter parameter : found) {
      if (!":".equals(parameter.getParameterCharacter())
          || names.merge(parameter.getName(), -1, Integer::sum) < 0) {
        return false;
      }
    }
    return true;
  }

  /** 보호 구간 밖의 토큰 하나가 {@link #unquotedNamesFit} 의 규칙에 맞으면 true. */
  static boolean tokenFits(DatabaseType type, int kind, String image) {
    if (isNumber(kind)) {
      return isAscii(image);
    }
    boolean identifier =
        kind == CCJSqlParserConstants.S_IDENTIFIER || kind == CCJSqlParserConstants.S_AT_IDENTIFIER;
    if (!identifier && !hasNameLikeChar(image)) {
      return true;
    }
    int from = 0;
    if (kind == CCJSqlParserConstants.S_AT_IDENTIFIER && type == DatabaseType.MARIADB) {
      while (from < image.length() && from < 2 && image.charAt(from) == '@') {
        from++;
      }
    }
    if (from >= image.length()) {
      return false;
    }
    int head = image.codePointAt(from);
    boolean headFits =
        switch (type) {
          case MARIADB -> !startsWithExponentNumber(image, from);
          case POSTGRESQL -> head < '0' || head > '9';
          case ORACLE -> !Character.isDigit(head);
          case MSSQL -> !Character.isDigit(head) && head != '$';
        };
    if (!headFits) {
      return false;
    }
    for (int i = from; i < image.length(); ) {
      int cp = image.codePointAt(i);
      boolean wordSpace = !identifier && cp == ' ';
      if (!wordSpace && !isNameChar(type, cp)) {
        return false;
      }
      i += Character.charCount(cp);
    }
    return true;
  }

  /**
   * 그 DB 가 따옴표 없는 이름 안에 받는 글자면 true (D-C4-1). 모든 DB: ASCII 글자, 숫자, {@code _}, {@code $}. POSTGRESQL
   * (scan.l 의 ident_start/ident_cont)과 MARIADB: U+0080 이상의 모든 글자. ORACLE: 더해서 {@code #}, 그리고 ASCII
   * 밖에서는 {@link Character#isLetterOrDigit(int)} 인 글자. MSSQL: ORACLE 에 더해 {@code @}.
   */
  static boolean isNameChar(DatabaseType type, int cp) {
    if ((cp >= 'a' && cp <= 'z')
        || (cp >= 'A' && cp <= 'Z')
        || (cp >= '0' && cp <= '9')
        || cp == '_'
        || cp == '$') {
      return true;
    }
    return switch (type) {
      case POSTGRESQL, MARIADB -> cp >= 0x80;
      case ORACLE -> cp == '#' || (cp >= 0x80 && Character.isLetterOrDigit(cp));
      case MSSQL -> cp == '#' || cp == '@' || (cp >= 0x80 && Character.isLetterOrDigit(cp));
    };
  }

  private static boolean isNumber(int kind) {
    return kind == CCJSqlParserConstants.S_LONG
        || kind == CCJSqlParserConstants.S_DOUBLE
        || kind == CCJSqlParserConstants.S_HEX;
  }

  /** 낱말이나 이름의 첫 글자로 시작하고 {@link #hasNameLikeChar} 면 true. 연산자 {@code #>}·{@code @>} 는 아니다. */
  private static boolean startsLikeName(String image) {
    if (!hasNameLikeChar(image)) {
      return false;
    }
    char c = image.charAt(0);
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || "_#@$".indexOf(c) >= 0 || c >= 0x80;
  }

  /** ASCII 글자·숫자·{@code _} 나 U+0080 이상의 글자가 하나라도 있으면 true (낱말이나 이름의 조각). */
  private static boolean hasNameLikeChar(String image) {
    for (int i = 0; i < image.length(); i++) {
      char c = image.charAt(i);
      if ((c >= 'a' && c <= 'z')
          || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9')
          || c == '_'
          || c >= 0x80) {
        return true;
      }
    }
    return false;
  }

  /** MariaDB 의 렉서가 실수로 읽는 머리({@code 1e5}, 숫자들 뒤의 {@code e}·{@code E} 와 숫자)로 시작하면 true. */
  private static boolean startsWithExponentNumber(String image, int from) {
    int i = from;
    while (i < image.length() && image.charAt(i) >= '0' && image.charAt(i) <= '9') {
      i++;
    }
    return i > from
        && i + 1 < image.length()
        && (image.charAt(i) == 'e' || image.charAt(i) == 'E')
        && image.charAt(i + 1) >= '0'
        && image.charAt(i + 1) <= '9';
  }

  private static boolean isAscii(String image) {
    for (int i = 0; i < image.length(); i++) {
      if (image.charAt(i) > 0x7F) {
        return false;
      }
    }
    return true;
  }

  /**
   * 토큰이 끝나는 자리 (파서용 글의 인덱스, 끝은 포함하지 않는다). {@code S_HEX} 는 닫는 따옴표 뒤의 공백까지 글에 담으므로 그 공백을 뺀다 (P2-06a,
   * D-P206-8). DB 는 따옴표에서 끝난 것으로 읽는다. 자리표 둘을 담은 토큰({@code X'0' '0'})은 줄지 않으므로 {@link
   * #coversExactly} 가 거부한다.
   */
  private static int endOf(Token token) {
    int length = token.image.length();
    if (token.kind == CCJSqlParserConstants.S_HEX) {
      while (length > 0 && token.image.charAt(length - 1) == ' ') {
        length--;
      }
    }
    return token.absoluteBegin - 1 + length;
  }

  /** {@code [from, to)} 가 공백({@code ' '})뿐이거나 비어 있으면 true. 파서용 글의 코드에는 다른 건너뛰는 글자가 없다. */
  private static boolean isBlank(String text, int from, int to) {
    for (int i = from; i < to; i++) {
      if (text.charAt(i) != ' ') {
        return false;
      }
    }
    return true;
  }

  private static boolean coversExactly(Token token, int start, int end, Span span, String text) {
    if (span.end() != end || span.start() < start) {
      return false;
    }
    if (span.kind() == SqlParserView.SpanKind.QUOTED_IDENTIFIER) {
      return token.kind == CCJSqlParserConstants.S_QUOTED_IDENTIFIER && start == span.start();
    }
    if (token.kind != CCJSqlParserConstants.S_CHAR_LITERAL
        && token.kind != CCJSqlParserConstants.S_HEX) {
      return false;
    }
    if (start < span.start() && start > 0 && text.charAt(start - 1) == ':') {
      // a:X'0A', a:N'x': 렉서는 매개변수 X 와 문자열로, 파서는 접두사가 있는 문자열 하나로 읽는다 (P2-06b, review A2-R1).
      return false;
    }
    for (int i = start; i < span.start(); i++) {
      char c = text.charAt(i);
      boolean prefix =
          (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
      if (!prefix) {
        return false;
      }
    }
    return true;
  }

  private static boolean isQuotedKind(int kind) {
    return kind == CCJSqlParserConstants.S_CHAR_LITERAL
        || kind == CCJSqlParserConstants.S_QUOTED_IDENTIFIER
        || kind == CCJSqlParserConstants.S_DOLLAR_QUOTED_STRING;
  }

  private static boolean hasQuote(String image) {
    return image.indexOf('\'') >= 0 || image.indexOf('"') >= 0 || image.indexOf('`') >= 0;
  }
}
