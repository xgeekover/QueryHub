package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserTokenManager;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.parser.TokenMgrException;

/**
 * JSqlParser 의 키워드를 파서 자신의 렉서({@link CCJSqlParserTokenManager})의 표에서 읽는다. 토큰 종류 하나에 글이 여럿이면({@code
 * SELECT} 와 {@code SEL}) 모두 읽는다 (P2-05 AC28). 목록을 베껴 두지 않으므로 파서를 올려 키워드나 글이 늘면 이것을 쓰는 시험이 새 글도 본다.
 *
 * <p>키워드로 보는 토큰 종류: 이름이 {@code K_} 로 시작하는 것과 {@link #OTHER_WORD_KINDS}. 그 밖의 종류의 목록은 {@code
 * ParserReadingCorpusTest} 가 고정하므로, 파서를 올려 다른 이름의 종류가 생기면 시험이 실패한다 (P2-06a, review B4-R2).
 *
 * <p>JavaCC 는 글이 하나인 토큰을 {@code stringLiterals} 표에, 글이 여럿이거나 되풀이가 있는 토큰을 상태 기계(NFA)의 표에 둔다. 두 표의
 * 모양이 바뀌거나, 글을 하나도 찾지 못한 키워드가 있거나, 찾은 글이 키워드 하나로 읽히지 않으면 {@link #spellings()} 가 실패한다.
 */
final class ParserKeywords {

  /**
   * 이름이 {@code K_} 로 시작하지 않지만 글이 낱말인 토큰 종류: 형의 이름, 시간대가 붙은 형({@code TIMESTAMP WITH TIME ZONE}), 그리고
   * 문법에 이름이 없는 전문 검색의 구절 넷.
   */
  static final Set<String> OTHER_WORD_KINDS =
      Set.of(
          "DATA_TYPE",
          "DT_ZONE",
          "IN NATURAL LANGUAGE MODE",
          "IN NATURAL LANGUAGE MODE WITH QUERY EXPANSION",
          "IN BOOLEAN MODE",
          "WITH QUERY EXPANSION");

  private ParserKeywords() {}

  /** 모든 키워드 토큰의 모든 글. */
  static List<String> all() {
    List<String> words = new ArrayList<>();
    spellings().values().forEach(words::addAll);
    return List.copyOf(words);
  }

  /** 렉서의 모든 토큰 종류의 이름. 자리가 종류의 번호다. 문법에 이름이 없는 토큰은 그 글({@code =})이 이름이다. */
  static List<String> kinds() {
    return Arrays.stream(CCJSqlParserConstants.tokenImage)
        .map(image -> image.substring(1, image.length() - 1))
        .toList();
  }

  /** 글이 낱말인 토큰 종류면 true. */
  static boolean isWordKind(String kind) {
    return kind.startsWith("K_") || OTHER_WORD_KINDS.contains(kind);
  }

  /** 키워드 토큰의 이름마다 그 토큰으로 읽히는 모든 글 (대문자, 이어진 공백은 하나, 숫자는 {@code 0}). */
  static Map<String, Set<String>> spellings() {
    List<String> kinds = kinds();
    Map<Integer, String> names = new HashMap<>();
    for (int i = 0; i < kinds.size(); i++) {
      if (isWordKind(kinds.get(i))) {
        names.put(i, kinds.get(i));
      }
    }
    Map<String, Set<String>> found = new TreeMap<>();
    names.values().forEach(name -> found.put(name, new TreeSet<>()));
    Set<String> texts = new TreeSet<>();
    addLiterals(names, texts);
    addNfaTexts(names, texts);
    for (String text : texts) {
      // 두 종류에 맞는 글(TRIM)은 렉서가 고르는 종류에 넣는다.
      int kind = kindOfOneToken(text);
      assertThat(names).as("키워드 하나로 읽히지 않는 글 %s", text).containsKey(kind);
      found.get(names.get(kind)).add(text);
    }
    assertThat(found).hasSizeGreaterThan(500);
    found.forEach((name, all) -> assertThat(all).as("글을 모르는 키워드 토큰 %s", name).isNotEmpty());
    return found;
  }

  /** 검사기의 설정으로 글을 토큰으로만 나눈다. 돌려주는 것은 첫 토큰 앞의 빈 토큰이다 (검사기가 보는 것과 같다). */
  static Token tokens(DatabaseType type, String sql) {
    CCJSqlParser parser =
        JSqlParserSqlInspector.configure(type, CCJSqlParserUtil.newParser(sql), 5_000);
    Token first = parser.token;
    while (parser.getNextToken().kind != CCJSqlParserConstants.EOF) {
      // 토큰의 줄을 끝까지 잇는다.
    }
    return first;
  }

  /** 글이 하나인 토큰. 항목 하나: 길이, 대소문자를 가리지 않는가(1), 글, (1 이면) 다른 대소문자의 글, 종류, 다음 상태. */
  private static void addLiterals(Map<Integer, String> names, Set<String> texts) {
    int[] table = (int[]) table("stringLiterals");
    int at = 0;
    while (at < table.length) {
      int length = table[at];
      int copies = 1 + table[at + 1];
      String text = new String(table, at + 2, length);
      int kind = table[at + 2 + length * copies];
      if (names.containsKey(kind)) {
        texts.add(text.toUpperCase(Locale.ROOT));
      }
      at += 2 + length * copies + 2;
    }
    assertThat(at).as("stringLiterals 의 끝").isEqualTo(table.length);
  }

  /** 상태 기계로 읽는 토큰: 첫 상태에서 키워드로 끝날 수 있는 상태만 따라가며 글을 만든다. 되풀이는 한 번만 돈다. */
  private static void addNfaTexts(Map<Integer, String> names, Set<String> texts) {
    Nfa nfa =
        new Nfa(
            (long[][]) table("jjChars"),
            (int[]) table("jjmatchKinds"),
            (int[]) table("jjnextStateSet_data"),
            (int[]) table("jjnextStateSet_offsets"),
            (int[]) table("jjnextStateSet_lengths"));
    boolean[] leads = new boolean[nfa.kinds().length];
    boolean changed = true;
    while (changed) {
      changed = false;
      for (int state = 0; state < leads.length; state++) {
        boolean lead = names.containsKey(nfa.kinds()[state]);
        for (int next : nfa.next(state)) {
          lead |= leads[next];
        }
        changed |= lead && !leads[state];
        leads[state] |= lead;
      }
    }
    int start = ((int[]) table("jjInitStates"))[0];
    int[] together = (int[]) table("jjcompositeState_data");
    int offset = ((int[]) table("jjcompositeState_offsets"))[start];
    int length = ((int[]) table("jjcompositeState_lengths"))[start];
    walk(nfa, start, "", new BitSet(), leads, names, texts);
    for (int i = offset; i < offset + length; i++) {
      if (together[i] != start) {
        walk(nfa, together[i], "", new BitSet(), leads, names, texts);
      }
    }
  }

  private static void walk(
      Nfa nfa,
      int state,
      String prefix,
      BitSet path,
      boolean[] leads,
      Map<Integer, String> names,
      Set<String> texts) {
    if (!leads[state] || path.get(state)) {
      return;
    }
    path.set(state);
    for (char c = ' '; c < 0x7F; c++) {
      boolean lowerCaseTwin =
          c >= 'a' && c <= 'z' && nfa.reads(state, Character.toUpperCase(c)); // 대문자로 이미 보았다.
      boolean otherDigit = c > '0' && c <= '9' && nfa.reads(state, '0'); // 0 으로 이미 보았다.
      if (!nfa.reads(state, c) || lowerCaseTwin || otherDigit) {
        continue;
      }
      String text = prefix + c;
      if (names.containsKey(nfa.kinds()[state])) {
        texts.add(text.replaceAll(" +", " "));
      }
      for (int next : nfa.next(state)) {
        walk(nfa, next, text, path, leads, names, texts);
      }
    }
    path.clear(state);
  }

  /** 렉서의 상태 기계: 상태마다 읽는 글자의 비트, 끝나는 토큰의 종류, 다음 상태들. */
  private record Nfa(
      long[][] chars, int[] kinds, int[] nextData, int[] nextOffsets, int[] nextLengths) {

    boolean reads(int state, char c) {
      return (chars[state][c >> 6] & (1L << (c & 63))) != 0;
    }

    int[] next(int state) {
      int from = nextOffsets[state];
      return Arrays.copyOfRange(nextData, from, from + nextLengths[state]);
    }
  }

  private static Object table(String name) {
    // 글자의 표는 렉서를 처음 쓸 때 채워진다.
    CCJSqlParserUtil.newParser("a").getNextToken();
    try {
      Field field = CCJSqlParserTokenManager.class.getDeclaredField(name);
      field.setAccessible(true);
      return valueOf(field);
    } catch (NoSuchFieldException e) {
      throw new IllegalStateException("JSqlParser 의 렉서가 바뀌었다: 키워드를 읽는 방법을 고친다", e);
    }
  }

  private static Object valueOf(Field field) {
    try {
      return field.get(null);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 글이 토큰 하나면 그 종류, 아니면 -1. */
  private static int kindOfOneToken(String text) {
    try {
      CCJSqlParser parser = CCJSqlParserUtil.newParser(text);
      int kind = parser.getNextToken().kind;
      return parser.getNextToken().kind == CCJSqlParserConstants.EOF ? kind : -1;
    } catch (TokenMgrException e) {
      return -1;
    }
  }
}
