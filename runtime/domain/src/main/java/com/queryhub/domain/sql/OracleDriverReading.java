package com.queryhub.domain.sql;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Set;

/**
 * ORACLE 의 글을 ojdbc 23.26.3 이 서버와 다르게 읽는 자리 (P2-07a, ADR-036 결정 13). {@link SqlLexer} 가 주석을 뺀 글의
 * 토큰을 읽을 때마다 알려 주고, 드라이버가 다르게 읽는다는 답을 받으면 {@link SqlLexFindingKind#AMBIGUOUS_QUOTE} 를 남긴다. 한 번 쓰고
 * 버린다.
 *
 * <p>출처는 드라이버의 표다: {@code oracle.jdbc.driver.utils.SQLTokenizer} 의 {@code TRANSITION}, {@code
 * ACTION} 과 그것을 도는 {@code tokenize(int, int)}. 이 클래스는 그 상태를 토큰 단위로 따라간다. 드라이버를 올리면 표에서 다시 끌어내야 하고
 * (BACKLOG P207A-4), {@code OracleDriverTextDifferentialTest} 가 실제 드라이버와 견준다.
 *
 * <p>읽는 글: 주석이 없고 (남긴 힌트는 {@code SELECT} 뒤에만 있고, 드라이버가 바르게 읽으며 상태를 바꾸지 않아서 여기에 오지 않는다), 매개변수는
 * {@code ?} 와 공백 하나가 된다 ({@link NamedParameterSql#toJdbc}). 그래서 매개변수에 바로 붙는 글자는 없다.
 *
 * <p>드라이버의 상태 ({@link Mode}):
 *
 * <ul>
 *   <li>{@code PLAIN} ({@code BASE}): JSON 밖. 자리표를 바르게 읽는다.
 *   <li>{@code KEY} ({@code JSON_KEY}): 낱말 {@code json}, {@code json_object} 바로 뒤. 드라이버는 그 두 낱말이 끝난
 *       자리에서 낱말을 처음부터 다시 읽으므로 {@code jsonjson}, {@code json_objectjson} 도 같다. 공백, 괄호, 쉼표를 지나도 이어진다.
 *   <li>{@code KEY_END} ({@code JSON_KEY_END}): {@code KEY}, {@code VALUE} 에서 {@code '...'} 나
 *       {@code "..."} 를 닫은 뒤, {@code KEY} 에서 자리표를 읽은 뒤. 여기의 콜론만 키와 값을 나누는 것으로 읽는다.
 *   <li>{@code VALUE} ({@code JSON_VALUE}): 그 콜론 뒤와, JSON 의 괄호 안에서 낱말이나 연산자가 지나간 뒤.
 * </ul>
 *
 * <p>JSON 의 괄호 ({@link Call#open}): {@code KEY} 에서 연 {@code (} 와 {@code KEY}·{@code VALUE} 에서 연
 * {@code [}. 닫을 때까지 드라이버는 낱말이나 연산자 뒤에 {@code PLAIN} 이 아니라 {@code VALUE} 로 돌아간다.
 *
 * <p>드라이버는 {@code VALUE} 에서 {@code (} 를 만나면 자기를 다시 부른다 ({@link Call}). 부른 안은 {@code PLAIN} 에서 처음부터
 * 읽고, JSON 의 괄호도 열린 {@code (} 의 수도 따로 센다. 부른 쪽은 그 {@code (} 를 이미 세었는데 짝이 되는 {@code )} 는 안에서 쓰므로, 부른
 * 쪽의 수는 안에서 돌아올 때마다 하나씩 남는다. 그래서 안에서 그런 괄호를 다시 연 부름은 자기의 {@code )} 에서 끝나지 않고 그 수만큼 뒤의 {@code )} 에서
 * 끝난다: 바깥의 JSON 이 닫히지 않고 글의 끝까지 이어질 수 있다 (둘째 리뷰의 A2-R1).
 *
 * <p>잘못 읽는 까닭: JSON 의 괄호 안에서는 낱말 {@code j}, {@code js}, {@code jso}, {@code json_} … {@code
 * json_objec} 의 끝을 적지 않는다 ({@code ACTION} 이 0). 자리표 바로 뒤에서는 그 낱말을 지우고, 바로 앞에서는 자리표를 세고도 바꾸지 않는다. 키의
 * 콜론이 아닌 콜론은 이름 붙은 자리표의 시작으로 센다. 그리고 부른 안의 첫 낱말이 DDL 의 낱말이면 ({@link #DDL_WORDS}) 그 안의 자리표를 세지 않는다.
 */
final class OracleDriverReading {

  /** 토큰의 종류. */
  enum Kind {
    OPEN_PAREN,
    CLOSE_PAREN,
    OPEN_SQUARE,
    CLOSE_SQUARE,
    COMMA,
    /** 홀로 선 콜론. */
    COLON,
    /** {@code '...'} 와 {@code "..."}. */
    QUOTED,
    /** {@code N'...'}, {@code U'...'}, {@code q'[...]'}, {@code nq'[...]'}. */
    PREFIXED_LITERAL,
    WORD,
    /** 드라이버가 {@code KEY} 로 가는 낱말. */
    JSON_WORD,
    /** JSON 의 괄호 안에서 드라이버가 끝을 적지 않는 낱말. */
    JSON_PREFIX,
    /** 그 밖의 글자 하나. 드라이버가 연산자로 읽는 공백 글자(VT, FF 등)도 여기에 든다. */
    OPERATOR,
    /** 드라이버에게 공백인 글자(글자·숫자가 아닌 ASCII 밖의 글자, 보조 평면의 글자)와 짝 없는 <code>&#125;</code>. */
    BLANK,
    PARAMETER
  }

  private enum Mode {
    PLAIN,
    KEY,
    KEY_END,
    VALUE
  }

  /** {@code tokenize} 의 부름 하나. 맨 아래의 것은 글 전체다. */
  private static final class Call {
    /** 열린 JSON 의 괄호: {@link Kind#OPEN_PAREN} 이나 {@link Kind#OPEN_SQUARE}. */
    final Deque<Kind> open = new ArrayDeque<>();

    /** 연 {@code (} 에서 닫은 {@code )} 를 뺀 수. 안쪽 부름은 -1 이 될 때 끝난다. */
    int depth;

    /** 드라이버가 첫 낱말을 적은 것이 확실하다. */
    boolean firstWordRead;

    /** 첫 낱말일 수 있는 낱말이 DDL 의 낱말이다. */
    boolean ddl;
  }

  /** 드라이버가 부름의 첫 낱말로 DDL 이라고 보는 낱말. */
  private static final Set<String> DDL_WORDS =
      Set.of("create", "alter", "drop", "grant", "revoke", "analyze", "audit", "comment");

  private static final String JSON_OBJECT = "json_object";
  private static final int JSON_LENGTH = 4;

  private final String sql;
  private final Deque<Call> calls = new ArrayDeque<>();

  private Mode mode = Mode.PLAIN;
  private Kind previous = Kind.WORD;
  private int previousStart = -1;

  /** 바로 앞 토큰의 끝. 드라이버에게 아무것도 붙지 않는 자리(자리표의 뒤 등)이면 -1. */
  private int previousEnd = -1;

  /**
   * 드라이버의 낱말이 {@link #previousEnd} 에서 끝나지 않았다: {@code a.} 과 {@code @} 바로 뒤의 {@code json} 은 새 낱말이
   * 아니다.
   */
  private boolean wordGoesOn;

  /** 드라이버가 끝을 적지 않은 낱말이나 글자 뒤이고, 그 뒤에 적는 것이 아직 없다: 여기의 자리표는 바꾸지 않는다. */
  private boolean unrecorded;

  /** 가장 최근에 닫은 {@code N'...'}·{@code U'...'} 의 끝. 드라이버는 이 자리의 글자 하나를 적지 않고 버린다. 없으면 -1. */
  private int nationalLiteralEnd = -1;

  OracleDriverReading(String sql) {
    this.sql = sql;
    calls.push(new Call());
  }

  /** 매개변수가 아닌 토큰 {@code [start, end)}. 앞의 자리표 뒤에서 드라이버가 지우면 true. */
  boolean token(Kind kind, int start, int end) {
    if (kind == Kind.BLANK) {
      return false;
    }
    boolean dropped = false;
    switch (kind) {
      case OPEN_PAREN -> openParen();
      case CLOSE_PAREN -> closeParen();
      case OPEN_SQUARE -> {
        if (mode == Mode.KEY || mode == Mode.VALUE) {
          calls.peek().open.push(Kind.OPEN_SQUARE);
          mode = Mode.VALUE;
        }
      }
      case CLOSE_SQUARE -> {
        // 'x'] 의 ] 로는 닫지 않는다.
        if (calls.peek().open.peek() == Kind.OPEN_SQUARE && mode != Mode.KEY_END) {
          calls.peek().open.pop();
          mode = Mode.VALUE;
        }
      }
      case COMMA -> {
        if (insideJson()) {
          mode = calls.peek().open.peek() == Kind.OPEN_PAREN ? Mode.KEY : Mode.VALUE;
        }
      }
      case COLON -> mode = mode == Mode.KEY_END ? Mode.VALUE : afterCode();
      case JSON_PREFIX -> {
        dropped = insideJson() && previous == Kind.PARAMETER;
        unrecorded = insideJson();
        mode = afterCode();
      }
      case JSON_WORD -> {
        unrecorded = false;
        mode = Mode.KEY;
      }
      case QUOTED -> {
        unrecorded = false;
        mode = mode != Mode.PLAIN && startsKey(start, end) ? Mode.KEY_END : afterCode();
      }
      case WORD, OPERATOR, PREFIXED_LITERAL -> {
        unrecorded = isDropped(start, end);
        mode = afterCode();
      }
      case BLANK, PARAMETER -> throw new IllegalArgumentException(kind.name());
    }
    wordGoesOn =
        switch (kind) {
          case WORD, JSON_PREFIX -> true;
          case OPERATOR ->
              sql.charAt(start) == '@'
                  || (sql.charAt(start) == '.' && wordGoesOn && previousEnd == start);
          default -> false;
        };
    previous = kind;
    previousStart = start;
    previousEnd = isDropped(start, end) ? -1 : end;
    return dropped;
  }

  /** {@code N'...'}·{@code U'...'} 바로 뒤의 글자 하나짜리 토큰: 드라이버는 그 글자를 적지 않고 버린다. */
  private boolean isDropped(int start, int end) {
    return start == nationalLiteralEnd && end == start + 1;
  }

  private boolean insideJson() {
    return !calls.peek().open.isEmpty();
  }

  /** 낱말이나 연산자가 끝난 뒤의 상태. */
  private Mode afterCode() {
    return insideJson() ? Mode.VALUE : Mode.PLAIN;
  }

  /**
   * JSON 의 상태에서 {@code '...'}·{@code "..."} 를 키로 읽는지. 낱말, 연산자, 접두사 있는 문자열에 붙은 것은 아니지만, JSON 의 괄호
   * 안에서 그 안에 겹친 따옴표({@code ''})가 있으면 드라이버는 거기서 닫고 다시 열므로 뒤의 것을 키로 읽는다.
   */
  private boolean startsKey(int start, int end) {
    boolean glued =
        previousEnd == start
            && switch (previous) {
              case WORD, JSON_WORD, JSON_PREFIX, OPERATOR, PREFIXED_LITERAL -> true;
              default -> false;
            };
    if (!glued) {
      return true;
    }
    int inner = start + 1;
    while (inner < end - 1 && sql.charAt(inner) != sql.charAt(start)) {
      inner++;
    }
    return insideJson() && inner < end - 1;
  }

  private void openParen() {
    calls.peek().depth++;
    if (mode == Mode.KEY) {
      calls.peek().open.push(Kind.OPEN_PAREN);
    } else if (mode == Mode.VALUE) {
      calls.push(new Call());
      mode = Mode.PLAIN;
    }
  }

  private void closeParen() {
    Call call = calls.peek();
    call.depth--;
    if (call.depth == -1 && calls.size() > 1) {
      calls.pop();
      mode = Mode.VALUE;
      unrecorded = false;
    } else if (call.open.peek() == Kind.OPEN_PAREN) {
      call.open.pop();
    }
  }

  /** 낱말 {@code [start, end)}. 드라이버는 서로게이트를 공백으로 읽으므로 거기서 나눈다. 답은 {@link #token} 과 같다. */
  boolean word(int start, int end) {
    boolean dropped = false;
    int from = start;
    for (int i = start; i <= end; i++) {
      if (i == end || Character.isSurrogate(sql.charAt(i))) {
        if (from < i) {
          readFirstWord(from, i);
          dropped |= token(wordKind(from, i), from, i);
        }
        from = i + 1;
      }
    }
    return dropped;
  }

  /**
   * 부름의 첫 낱말이 DDL 의 낱말인지. 드라이버는 연산자가 바로 붙은 낱말({@code x||})은 낱말로 적지 않고 다음 것을 첫 낱말로 본다. 그것을 다 따라가지
   * 않고, 뒤에 공백이나 괄호나 쉼표가 와서 적은 것이 확실한 낱말이 나올 때까지 어느 낱말이든 첫 낱말로 본다 (닫힌 쪽). 괄호 안에서는 {@code SELECT} 나
   * 함수의 첫 인수가 먼저 오므로, Oracle 이 받는 글에서 거부되는 것은 첫 인수에 열 {@code analyze} 가 있는 글뿐이다 (나머지 일곱 낱말은 Oracle
   * 의 예약어다).
   */
  private void readFirstWord(int start, int end) {
    Call call = calls.peek();
    if (call.firstWordRead) {
      return;
    }
    call.ddl |= DDL_WORDS.contains(sql.substring(start, end).toLowerCase(Locale.ROOT));
    char next = charAt(end);
    call.firstWordRead = !isDropped(start, end) && (isBlank(next) || "(),[]".indexOf(next) >= 0);
  }

  /** 서로게이트가 없는 낱말의 종류. {@code N'...'} 바로 뒤의 낱말은 드라이버가 첫 글자를 버린다. */
  private Kind wordKind(int start, int end) {
    if (wordGoesOn && previousEnd == start) {
      return Kind.WORD;
    }
    int matched = 0;
    for (int i = start == nationalLiteralEnd ? start + 1 : start; i < end; i++) {
      if (matched < JSON_OBJECT.length() && isLetter(i, JSON_OBJECT.charAt(matched))) {
        matched++;
      } else if (endsJsonWord(matched) && isLetter(i, 'j')) {
        matched = 1;
      } else {
        return Kind.WORD;
      }
    }
    if (endsJsonWord(matched)) {
      return Kind.JSON_WORD;
    }
    return matched > 0 ? Kind.JSON_PREFIX : Kind.WORD;
  }

  private static boolean endsJsonWord(int matched) {
    return matched == JSON_LENGTH || matched == JSON_OBJECT.length();
  }

  /** 드라이버의 상태를 바꾸지 않는 글자이면 {@link Kind#BLANK}, 아니면 {@link Kind#OPERATOR}. */
  static Kind symbolKind(char c) {
    return isBlank(c) || c == '}' ? Kind.BLANK : Kind.OPERATOR;
  }

  /** 드라이버가 공백으로 읽는 글자. VT, FF, U+001C–U+001F 는 연산자로 읽는다. */
  static boolean isBlank(char c) {
    return c == ' '
        || c == '\t'
        || c == '\n'
        || c == '\r'
        || (c > 0x7F && !Character.isLetterOrDigit(c));
  }

  /**
   * 보통 문자열을 {@code end} 에서 닫았다. {@code N'...'}·{@code U'...'} 이고 바로 뒤가 {@code "} 나 {@code ::} 이면
   * true. 접두사는 한 글자짜리 낱말이다 ({@code xN'} 의 N 은 드라이버에게도 접두사가 아니다).
   *
   * @param quote 여는 따옴표의 위치
   */
  boolean literalClosed(int quote, int end) {
    if (previous != Kind.WORD
        || previousStart != quote - 1
        || previousEnd != quote
        || !(isLetter(quote - 1, 'n') || isLetter(quote - 1, 'u'))) {
      return false;
    }
    nationalLiteralEnd = end;
    char c = charAt(end);
    return c == '"' || (c == ':' && charAt(end + 1) == ':');
  }

  /** 방금 닫은 문자열이 {@code N'...'}·{@code U'...'} 이면 true. */
  boolean endsNationalLiteral(int end) {
    return end == nationalLiteralEnd;
  }

  /**
   * {@code '} 가 바로 뒤에 오는 낱말 {@code [start, end)} 의 끝 글자를 드라이버가 인용의 접두사로 읽을 수 있으면 true: {@code
   * N'...'} 에 붙은 낱말, 접두사 바로 앞이 보조 평면의 글자이거나 {@code json}·{@code json_object} 인 낱말 ({@code jsonq'}).
   * 거꾸로 {@code .} 이나 {@code @} 바로 뒤의 {@code q'} 는 드라이버만 q-quote 로 열지 않으므로 그것도 true 다.
   */
  boolean opensQuoteInsideWord(int start, int end) {
    int prefix = end - 1;
    if (!isLetter(prefix, 'q') && !isLetter(prefix, 'n') && !isLetter(prefix, 'u')) {
      return false;
    }
    if (start == nationalLiteralEnd
        || (start > 0 && (sql.charAt(start - 1) == '.' || sql.charAt(start - 1) == '@'))) {
      return true;
    }
    if (startsWordAgain(start, prefix)) {
      return true;
    }
    return isLetter(prefix, 'q')
        && prefix > start
        && isLetter(prefix - 1, 'n')
        && startsWordAgain(start, prefix - 1);
  }

  /** 낱말 {@code [start, …)} 안의 {@code index} 에서 드라이버가 낱말을 처음부터 다시 읽는지. */
  private boolean startsWordAgain(int start, int index) {
    int from = index;
    while (from > start && !Character.isSurrogate(sql.charAt(from - 1))) {
      from--;
    }
    return index > start && (from == index || wordKind(from, index) == Kind.JSON_WORD);
  }

  /** {@code start} 의 홀로 선 콜론: 키 뒤가 아니면 이름 붙은 자리표의 시작으로 읽으므로 true. {@code :=} 는 같게 읽는다. */
  boolean colon(int start) {
    return charAt(start + 1) != '=' && mode != Mode.KEY_END;
  }

  /**
   * {@code ::}: JSON 의 상태에서는 둘째 콜론을 이름 붙은 자리표의 시작으로 세거나({@code 'k'::z}) 뒤의 자리표를 놓친다 ({@code
   * JSON(:::a)}). Oracle 의 문법에는 없는 연산자라서 가리지 않는다 (닫힌 쪽).
   */
  boolean doubleColon() {
    return mode != Mode.PLAIN;
  }

  /** {@code end} 에서 끝나는 매개변수를 바꾼 {@code ?} 와 공백. 드라이버가 세지 않거나, 바꾸지 않거나, 그 뒤의 글자를 지우면 true. */
  boolean parameter(int end) {
    if (mode == Mode.KEY) {
      mode = Mode.KEY_END;
    }
    previous = Kind.PARAMETER;
    previousEnd = -1;
    return unrecorded || calls.peek().ddl || dropsFollowingLetter(end);
  }

  /** 자리표와 공백 뒤의 ASCII 밖의 글자가 글자·숫자가 아니거나 보조 평면의 것이면 드라이버는 그것까지 지운다. */
  private boolean dropsFollowingLetter(int end) {
    int after = end;
    while (after < sql.length()
        && (Character.isWhitespace(sql.charAt(after)) || Character.isSpaceChar(sql.charAt(after)))
        && Character.getType(sql.charAt(after)) != Character.FORMAT) {
      after++;
    }
    if (after >= sql.length() || sql.charAt(after) < 0x80) {
      return false;
    }
    int codePoint = sql.codePointAt(after);
    return codePoint > 0xFFFF || !Character.isLetterOrDigit(codePoint);
  }

  private boolean isLetter(int index, char lower) {
    char c = sql.charAt(index);
    return c == lower || (lower != '_' && c == (char) (lower - ('a' - 'A')));
  }

  private char charAt(int index) {
    return index < sql.length() ? sql.charAt(index) : '\0';
  }
}
