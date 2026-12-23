package com.queryhub.adapter.sql;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlParserView;
import com.queryhub.domain.sql.SqlParserView.Span;
import java.util.List;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.Token;

/**
 * 파서용 글({@link SqlParserView})을 JSqlParser 5.4 가 DB 와 같은 경계로 읽는지 본다 (P2-04 cycle 2, 사람의 결정 Q3).
 * 어긋나면 검사기는 {@code LEXICAL_ERROR} 로 거부한다 (닫힌 쪽으로 실패).
 *
 * <p>파서용 글에서 DB 가 주석과 문자열로 보는 자리는 이미 공백과 {@link SqlParserView#LITERAL_PLACEHOLDER} 로 바뀌었다. 남은 위험은
 * JSqlParser 가 DB 의 코드 안에서 자기만의 주석이나 인용을 여는 것이다 (MariaDB 의 {@code --1} 은 DB 에게는 빼기 두 번인데 JSqlParser
 * 에게는 주석이다). 또 하나는 JSqlParser 가 DB 가 이름에 받지 않는 글자를 이름 토큰에 삼키는 것이다 (PostgreSQL 의 {@code a#f(1)}). 세
 * 단계로 본다.
 *
 * <ol>
 *   <li>{@link #codeHasParserOnlyOpener} (파싱 전): 보호 구간 밖의 코드에 JSqlParser 가 주석이나 인용을 여는 글자가 있는지.
 *   <li>{@link #tokensMatch} (파싱 뒤): 파서가 실제로 읽은 토큰의 줄을 처음부터 끝까지 따라가며, 주석 토큰이 하나도 없고 문자열·인용 토큰이 보호
 *       구간과 정확히 겹치는지. 1 단계가 모르는 규칙이 있어도 여기서 걸린다.
 *   <li>{@link #unquotedNamesFit} (파싱 뒤, cycle 4 D-C4-1): 보호 구간 밖의 이름 토큰이 그 DB 의 따옴표 없는 이름 글자만 담는지.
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
 *       연산자나 식별자의 글자다 (PostgreSQL 의 {@code #>}, SQL Server 의 {@code #tmp}).
 *   <li>{@code S_CHAR_LITERAL}: {@code '...'} (접두사 {@code N E R B RB _utf8 Q NQ}), 태그 없는 달러 인용
 *       {@code $$...$$} (방언과 관계없이). q-quote 는 마지막 닫는 글자까지 읽고 {@code q''} 처럼 {@code '} 도 구분자로 받는다.
 *   <li>{@code S_HEX}: {@code X'...'} (와 {@code 0x...}).
 *   <li>{@code S_QUOTED_IDENTIFIER}: {@code "..."}, {@code `...`} (방언과 관계없이), {@code [...]} (SQL
 *       Server 설정의 {@code withSquareBracketQuotation} 일 때만. 끄면 {@code [} 하나로 되돌린다).
 *   <li>{@code $tag$...$tag$} 는 {@code withDollarQuotedStringTags} 를 켰을 때만 문자열이다. 검사기는 켜지 않는다.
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
   * 앞 토큰과 겹치지 않는다. 보호 구간에 닿지 않는 토큰은 문자열·인용 종류가 아니고 따옴표를 담지 않는다. 보호 구간에 닿는 토큰은 그 구간 하나에서 정확히 끝난다:
   * 문자열 자리표는 {@code S_CHAR_LITERAL} 이나 {@code S_HEX} 이고 앞에 붙은 것이 ASCII 글자·숫자·{@code _} 의 접두사뿐이며,
   * 따옴표 식별자는 {@code S_QUOTED_IDENTIFIER} 이고 구간과 같다. 모든 보호 구간이 이렇게 한 번씩 덮인다.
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
        return spanIndex == spans.size();
      }
      String image = token.image;
      int start = token.absoluteBegin - 1;
      if (image == null
          || image.isEmpty()
          || start < previousEnd
          || !text.startsWith(image, start)) {
        return false;
      }
      int end = start + image.length();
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
   * F2). Oracle·SQL Server 는 {@code x<U+200B>SHUTDOWN} 같은 이름 안의 서식 문자를 이름에 받지 않는다 (F3). SQL Server,
   * Oracle, PostgreSQL 은 {@code 1SHUTDOWN} 을 숫자와 낱말로 읽는데 파서는 이름 하나로 읽는다.
   *
   * <p>이름 토큰: 종류가 {@code S_IDENTIFIER} 나 {@code S_AT_IDENTIFIER} 인 토큰, 그리고 숫자 종류({@code S_LONG},
   * {@code S_DOUBLE}, {@code S_HEX})가 아니면서 ASCII 글자·숫자·{@code _} 나 U+0080 이상의 글자를 하나라도 담은 모든 토큰
   * (낱말, {@code S_PARAMETER} 등). 이름 토큰의 모든 글자가 {@link #isNameChar} 이어야 한다. 낱말 토큰({@code NEXTVAL
   * FOR}) 안의 ASCII 공백·탭·줄바꿈은 받는다. 첫 글자: MARIADB 밖에서는 ASCII 숫자가 아니어야 하고 (DB 는 숫자와 낱말로 나눠 읽는다),
   * MARIADB 는 {@code 1e5x} 처럼 지수 숫자로 시작하지 않아야 하며, MSSQL 은 {@code $} 가 아니어야 한다 (돈 상수 {@code $1}).
   * MARIADB 의 {@code S_AT_IDENTIFIER} 는 앞의 {@code @}·{@code @@} 를 변수 표시로 떼고 나머지를 본다. 숫자 토큰은 ASCII 만
   * 담아야 한다.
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

  /** 보호 구간 밖의 토큰 하나가 {@link #unquotedNamesFit} 의 규칙에 맞으면 true. */
  static boolean tokenFits(DatabaseType type, int kind, String image) {
    if (kind == CCJSqlParserConstants.S_LONG
        || kind == CCJSqlParserConstants.S_DOUBLE
        || kind == CCJSqlParserConstants.S_HEX) {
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
    char head = image.charAt(from);
    if (type == DatabaseType.MARIADB) {
      if (startsWithExponentNumber(image, from)) {
        return false;
      }
    } else if (head >= '0' && head <= '9') {
      return false;
    }
    if (type == DatabaseType.MSSQL && head == '$') {
      return false;
    }
    for (int i = from; i < image.length(); ) {
      int cp = image.codePointAt(i);
      boolean wordSpace = !identifier && (cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r');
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
