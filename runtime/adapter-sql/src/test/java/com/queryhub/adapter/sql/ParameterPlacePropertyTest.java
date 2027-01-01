package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterOccurrence;
import com.queryhub.domain.sql.SqlParserView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.ParseException;
import net.sf.jsqlparser.parser.Token;
import org.junit.jupiter.api.Test;

/**
 * P2-07a: 검사기가 받은 글에서 렉서가 찾은 매개변수와 파서가 매개변수로 읽은 노드는 같은 자리에 있다. {@link
 * ParserViewGuard#parametersMatch} 의 규칙을 모르는 채로 그 성질만 본다 (review A4-R2).
 *
 * <p>방법: 파서용 글에서 렉서의 자리마다 글에 없는 이름을 하나씩 주고 다시 읽는다. 파서가 찾은 이름이 그 이름들과 똑같지 않으면, 파서가 다른 자리의 것을 읽었거나
 * 렉서의 자리 하나를 읽지 않은 것이다. 이름을 바꾸어도 파서의 읽기가 달라지지 않도록 이름은 파서의 키워드가 아니어야 한다 ({@code JSON_ARRAY(a:from)}
 * 은 이름이 키워드여서만 받는 글이다).
 */
class ParameterPlacePropertyTest {

  private static final String OWN_NAME = "own_place_";
  private static final int GENERATED_TEXTS = 50_000;
  private static final long SEED = 20_270_101L;

  /** 검사기의 설정으로 읽은 글 하나. */
  private record Parsed(Token first, List<String> names) {}

  private static Parsed parse(DatabaseType type, String text) {
    CCJSqlParser parser =
        JSqlParserSqlInspector.configure(type, CCJSqlParserUtil.newParser(text), 5_000);
    Token first = parser.token;
    try {
      return new Parsed(
          first,
          SelectShapeRules.namedParameters(type, parser.Statement()).stream()
              .map(JdbcNamedParameter::getName)
              .sorted()
              .toList());
    } catch (ParseException e) {
      return new Parsed(first, List.of("does not parse"));
    }
  }

  /** 받은 글들에서 본 것: 글의 수, 예외에 닿은 글의 수, 자리가 다른 글. */
  private static final class Seen {
    private int texts;
    private int reachedTheException;
    private final List<String> otherPlaces = new ArrayList<>();

    void add(DatabaseType type, String sql) {
      SqlParserView view = NamedParameterSql.parse(type, sql).parserView();
      String text = view.text();
      assertThat(text).doesNotContainIgnoringCase(OWN_NAME);
      List<String> own = new ArrayList<>();
      StringBuilder renamed = new StringBuilder();
      int copied = 0;
      for (ParameterOccurrence parameter : view.parameters()) {
        own.add(OWN_NAME + own.size());
        renamed.append(text, copied, parameter.start() + 1).append(own.get(own.size() - 1));
        copied = parameter.end();
      }
      renamed.append(text, copied, text.length());
      Parsed parsed = parse(type, renamed.toString());
      texts++;
      if (!parsed.names().equals(own.stream().sorted().toList())) {
        otherPlaces.add(sql);
      }
      if (hasColumnNamedLikeAParameterBehindAString(parsed.first(), view)) {
        reachedTheException++;
      }
    }

    /** 문자열 바로 뒤의, 렉서의 자리가 아닌 콜론 뒤에 매개변수와 이름이 같은 낱말이 있으면 true. 렉서의 자리는 이름이 바뀌어 있다. */
    private static boolean hasColumnNamedLikeAParameterBehindAString(
        Token first, SqlParserView view) {
      Set<String> names = new HashSet<>();
      view.parameters().forEach(parameter -> names.add(parameter.name().value()));
      for (Token token = first.next; token != null && token.next != null; token = token.next) {
        Token behindTheColon = token.next.next;
        if (token.kind == CCJSqlParserConstants.S_CHAR_LITERAL
            && ":".equals(token.next.image)
            && behindTheColon != null
            && names.contains(behindTheColon.image)) {
          return true;
        }
      }
      return false;
    }
  }

  /** 모든 말뭉치에서 받는 글 가운데 매개변수가 있는 것. */
  @Test
  void everyParameterOfAnAcceptedCorpusTextIsReadAtItsOwnPlace() {
    Map<DatabaseType, Seen> seen = new EnumMap<>(DatabaseType.class);
    for (Case c : InspectorCorpus.allCases().toList()) {
      if (c.reason() == null && !c.names().isEmpty()) {
        seen.computeIfAbsent(c.type(), type -> new Seen()).add(c.type(), c.sql());
      }
    }
    assertThat(seen).containsOnlyKeys(DatabaseType.values());
    seen.forEach(
        (type, s) -> {
          assertThat(s.otherPlaces).as("%s", type).isEmpty();
          assertThat(s.texts).as("%s", type).isGreaterThan(20);
          assertThat(s.reachedTheException).as("%s", type).isGreaterThan(5);
        });
  }

  /** 씨앗이 고정된 만든 글. 이름이 셋뿐이어서 서로 다른 자리의 이름이 자주 같다. DB 마다 따로 만들고 함께 돌린다. */
  @Test
  void everyParameterOfAGeneratedTextIsReadAtItsOwnPlace() {
    Map<DatabaseType, Seen> seen =
        Arrays.stream(DatabaseType.values())
            .parallel()
            .collect(
                Collectors.toConcurrentMap(type -> type, ParameterPlacePropertyTest::generated));
    Map<DatabaseType, List<String>> otherPlaces = new EnumMap<>(DatabaseType.class);
    seen.forEach(
        (type, s) -> {
          if (!s.otherPlaces.isEmpty()) {
            otherPlaces.put(type, s.otherPlaces);
          }
        });
    assertThat(otherPlaces).isEmpty();
    seen.forEach(
        (type, s) -> {
          assertThat(s.texts).as("%s", type).isGreaterThan(5_000);
          assertThat(s.reachedTheException).as("%s", type).isGreaterThan(500);
        });
  }

  private static Seen generated(DatabaseType type) {
    Generator generator = new Generator(type, SEED);
    Set<String> texts = new HashSet<>();
    Seen seen = new Seen();
    while (texts.size() < GENERATED_TEXTS) {
      String sql = generator.select();
      if (texts.add(sql) && InspectorCorpus.INSPECTOR.inspect(type, sql).accepted()) {
        seen.add(type, sql);
      }
    }
    return seen;
  }

  /** 콜론이 많은 SELECT 를 만든다: 문자열 뒤의 콜론, {@code ESCAPE}, JSON 의 함수, 배열, {@code TOP}, {@code x:a}. */
  private static final class Generator {
    private final DatabaseType type;
    private final Random random;

    Generator(DatabaseType type, long seed) {
      this.type = type;
      this.random = new Random(seed + type.ordinal());
    }

    private String pick(String... choices) {
      return choices[random.nextInt(choices.length)];
    }

    /** {@code n} 번에 한 번 true. */
    private boolean oneIn(int n) {
      return random.nextInt(n) == 0;
    }

    private String name() {
      return pick("a", "b", "zz");
    }

    private String string() {
      if (oneIn(2)) {
        return "'s'";
      }
      return switch (type) {
        case MARIADB -> pick("\"s\"", "'it''s'", "'a\\'b'");
        case POSTGRESQL -> pick("$$s$$", "'it''s'", "E'a\\'b'");
        case ORACLE -> pick("'it''s'", "'x y'");
        case MSSQL -> pick("N's'", "'it''s'");
      };
    }

    private String colon() {
      return pick(": ", " : ", " : ", ":");
    }

    String select() {
      String sql =
          "SELECT "
              + (oneIn(10)
                  ? pick("TOP 5 ", "FIRST 5 ", "LIMIT 5 ", "TOP 5 : " + name() + ", ")
                  : "")
              + item(2)
              + (oneIn(2) ? ", " + item(1) : "")
              + " FROM t"
              + (oneIn(4) ? ":" + name() : "");
      return oneIn(3) ? sql : sql + " WHERE b = :" + name();
    }

    private String item(int depth) {
      return oneIn(8) ? pick("x:", ": ", "'s' : ", "'s':") + name() : value(depth);
    }

    private String value(int depth) {
      if (depth == 0) {
        return pick(name(), name(), ":" + name(), string(), "5");
      }
      return switch (random.nextInt(14)) {
        case 0, 1, 2, 3 -> "JSON_OBJECT(" + entries(depth - 1) + ")";
        case 4 -> "JSON_OBJECTAGG(" + entry(depth - 1) + ")";
        case 5, 6, 7 -> "JSON_ARRAY(" + elements(depth - 1) + ")";
        case 8 -> "f(" + value(depth - 1) + ", " + value(depth - 1) + ")";
        case 9 -> "(SELECT " + value(depth - 1) + " FROM u)";
        case 10 -> "(" + value(depth - 1) + ")";
        case 11 -> "a[" + value(0) + colon() + name() + "]";
        case 12 -> escaped();
        default -> value(0);
      };
    }

    private String escaped() {
      return name() + " LIKE " + name() + " ESCAPE " + string();
    }

    private String entries(int depth) {
      return entry(depth) + (oneIn(2) ? ", " + entry(depth) : "");
    }

    private String entry(int depth) {
      String key = oneIn(5) ? pick(name(), ":" + name(), "5", escaped()) : string();
      return (oneIn(8) ? "KEY " : "") + key + colon() + (oneIn(3) ? value(depth) : name());
    }

    private String elements(int depth) {
      return element(depth) + (oneIn(2) ? ", " + element(depth) : "");
    }

    private String element(int depth) {
      return oneIn(3) ? pick(string(), escaped(), escaped()) + colon() + name() : value(depth);
    }
  }
}
