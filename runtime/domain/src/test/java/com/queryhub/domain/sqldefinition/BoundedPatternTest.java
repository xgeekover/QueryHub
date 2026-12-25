package com.queryhub.domain.sqldefinition;

import static com.queryhub.domain.sqldefinition.ValidationRuleProblem.PATTERN_SYNTAX_ERROR;
import static com.queryhub.domain.sqldefinition.ValidationRuleProblem.PATTERN_TOO_COMPLEX;
import static com.queryhub.domain.sqldefinition.ValidationRuleProblem.PATTERN_TOO_LONG;
import static com.queryhub.domain.sqldefinition.ValidationRuleProblem.PATTERN_UNSUPPORTED_SYNTAX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P2-06a AC07 (사람의 결정 AR-19 Q4): 받는 문법의 뜻은 {@code java.util.regex} 의 {@code matches()} 와 같고, 받지 않는
 * 문법과 상한을 넘는 패턴은 만들 때 거부하며, 검사는 센 걸음의 상한 안에 끝난다. 시간은 재지 않는다.
 */
class BoundedPatternTest {

  /** 보조 평면의 글자 (UTF-16 으로는 둘). */
  private static final String FACE = "\uD83D\uDE00";

  // ---- 받는 문법: 답이 정한 뜻과 같고 자바와도 같다 ----

  private static Arguments syntax(String pattern, List<String> matching, List<String> others) {
    return Arguments.of(pattern, matching, others);
  }

  static List<Arguments> acceptedSyntax() {
    return List.of(
        // 글자, 빈 패턴, 값 전체
        syntax("", List.of(""), List.of("a", "\n")),
        syntax("ab", List.of("ab"), List.of("", "a", "b", "abc", "xab", "AB", "ab\n")),
        syntax("가" + FACE, List.of("가" + FACE), List.of("가", FACE, "가\uD83D")),
        syntax("a b#,:-=!<>\"'/", List.of("a b#,:-=!<>\"'/"), List.of("ab")),
        syntax("a\tb\nc", List.of("a\tb\nc"), List.of("a b c")),
        // 맨 앞의 ^ 와 맨 뒤의 $ 는 있으나 없으나 같다
        syntax("^ab$", List.of("ab"), List.of("ab\n", "^ab$", "ab\r\n")),
        syntax("^a|b$", List.of("a", "b"), List.of("ab", "ax", "xb")),
        syntax("^$", List.of(""), List.of("\n", "^$")),
        syntax("^", List.of(""), List.of("^")),
        syntax("$", List.of(""), List.of("$", "\n")),
        // 점: 줄을 끝내는 글자가 아닌 코드 포인트 하나
        syntax(
            ".",
            List.of("a", " ", "\t", "\u000B", "\f", "가", FACE),
            List.of("", "\n", "\r", "\u0085", "\u2028", "\u2029", "ab", "\r\n")),
        // 미리 정한 집합은 ASCII 로만 본다
        syntax("\\d", List.of("0", "9"), List.of("/", ":", "a", "\u0661", "\uFF11")),
        syntax("\\D", List.of("/", ":", "\u0661", FACE, "\n"), List.of("0", "9", "")),
        syntax("\\w", List.of("0", "9", "A", "Z", "_", "a", "z"), List.of("-", "가", "\u00E9")),
        syntax("\\W", List.of("@", "[", "`", "{", "가", FACE), List.of("Z", "_", "a", "5")),
        syntax("\\s", List.of(" ", "\t", "\n", "\u000B", "\f", "\r"), List.of("\u00A0", "\u3000")),
        syntax("\\S", List.of("a", "\u00A0", "\b", "\u000E"), List.of(" ", "\t", "\r", "\n")),
        syntax("\\t\\n\\r\\f", List.of("\t\n\r\f"), List.of("tnrf")),
        // \ 뒤의 ASCII 기호는 그 기호
        syntax("\\.\\*\\+\\?\\(\\)\\|\\^\\$", List.of(".*+?()|^$"), List.of("a*+?()|^$")),
        syntax("\\[\\]\\{\\}\\\\", List.of("[]{}\\"), List.of("[]{}")),
        syntax("\\-\\/\\_\\ \\#\\@\\~", List.of("-/_ #@~"), List.of("-/_#@~")),
        syntax("a\\$", List.of("a$"), List.of("a")),
        syntax("\\\\d", List.of("\\d"), List.of("5", "\\5")),
        // 글자의 집합
        syntax("[abc]", List.of("a", "b", "c"), List.of("d", "", "ab", "[abc]")),
        syntax("[b-d]", List.of("b", "c", "d"), List.of("a", "e", "-")),
        syntax("[가-힣]", List.of("가", "나", "힣"), List.of("a", "\uABFF", "\uD7A4", "ㄱ")),
        syntax("[^b-d]", List.of("a", "e", "\n", FACE), List.of("b", "c", "d", "")),
        syntax("[^a]", List.of("b", "^", "\n"), List.of("a")),
        syntax("[a^]", List.of("a", "^"), List.of("b")),
        syntax("[^^]", List.of("a"), List.of("^")),
        syntax("[-a]", List.of("-", "a"), List.of("b")),
        syntax("[a-]", List.of("-", "a"), List.of("b")),
        syntax("[^-a]", List.of("b"), List.of("-", "a")),
        syntax("[-]", List.of("-"), List.of("a")),
        syntax("[+--]", List.of("+", ",", "-"), List.of("*", ".")),
        syntax("[a\\-z]", List.of("a", "-", "z"), List.of("b", "\\")),
        syntax("[\\]\\[\\\\]", List.of("]", "[", "\\"), List.of("a")),
        syntax("[\\w.%+-]", List.of("a", "_", ".", "%", "+", "-"), List.of("@", ",")),
        syntax("[\\s\\d]", List.of(" ", "5"), List.of("a")),
        syntax("[^\\s\\d]", List.of("a", "가"), List.of(" ", "5")),
        syntax("[\\D5]", List.of("a", "5"), List.of("4", "6")),
        syntax("[^\\D]", List.of("4"), List.of("a", "\u0661")),
        syntax("[^\\d\\D]", List.of(), List.of("a", "4", "")),
        syntax("[\\t-\\r]", List.of("\t", "\n", "\r"), List.of("\b", " ", "t")),
        syntax("[a-cb-ex]", List.of("a", "c", "d", "e", "x"), List.of("f", "w")),
        syntax("[a-cd-e]", List.of("c", "d"), List.of("f")),
        syntax("[a&b]", List.of("a", "&", "b"), List.of("c")),
        syntax("[(){}|.*+?$,]", List.of("(", "}", "|", ".", "*", "$", ","), List.of("a")),
        syntax("[a" + FACE + "]+", List.of("a" + FACE + "a", FACE), List.of("\uD83D", "b")),
        syntax("[\uD83D\uDE00-\uD83D\uDE02]", List.of(FACE, "\uD83D\uDE01"), List.of("a", "가")),
        // 묶음과 갈래
        syntax("(ab)(?:cd)", List.of("abcd"), List.of("ab", "cd")),
        syntax("a|bc|", List.of("a", "bc", ""), List.of("b", "abc", "c")),
        syntax("|a", List.of("", "a"), List.of("b")),
        syntax("a||b", List.of("", "a", "b"), List.of("ab")),
        syntax("()", List.of(""), List.of("a", "()")),
        syntax("(?:)", List.of(""), List.of("?:")),
        syntax("(|)", List.of(""), List.of("|")),
        syntax("x(a|b(c|d))y", List.of("xay", "xbcy", "xbdy"), List.of("xby", "xacy")),
        syntax("x(?:|a)y", List.of("xy", "xay"), List.of("xaay")),
        // 되풀이
        syntax("a?", List.of("", "a"), List.of("aa")),
        syntax("a*", List.of("", "a", "aaaa"), List.of("b", "aab")),
        syntax("a+", List.of("a", "aaaa"), List.of("", "ab")),
        syntax("a{2}", List.of("aa"), List.of("", "a", "aaa")),
        syntax("a{2,}", List.of("aa", "aaaaa"), List.of("", "a")),
        syntax("a{1,3}", List.of("a", "aa", "aaa"), List.of("", "aaaa")),
        syntax("a{0,2}", List.of("", "a", "aa"), List.of("aaa")),
        syntax("a{0,}", List.of("", "aaa"), List.of("b")),
        syntax("a{0}b", List.of("b"), List.of("ab")),
        syntax("a{0,0}", List.of(""), List.of("a")),
        syntax("a{007}", List.of("aaaaaaa"), List.of("aaaaaa")),
        syntax("(ab){2}", List.of("abab"), List.of("ab", "abb")),
        syntax("(a|bc){2,3}", List.of("abc", "bcbcbc", "aa"), List.of("a", "bcb", "aaaa")),
        syntax("(a?b?){2}", List.of("", "ab", "ba", "abab", "bb"), List.of("baba", "aaa")),
        syntax("(a*)*b", List.of("b", "aab"), List.of("a", "")),
        syntax("(|a)+", List.of("", "aa"), List.of("b")),
        syntax("(a|b)*c{2}", List.of("cc", "abbacc"), List.of("c", "abc")),
        syntax("(?:a{2}){2,}", List.of("aaaa", "aaaaaa"), List.of("aa", "aaaaa")),
        syntax(FACE + "{2}", List.of(FACE + FACE), List.of(FACE, "\uD83D\uDE00\uDE00")),
        // 보통의 규칙
        syntax("[가-힣]{2,50}", List.of("홍길동", "가".repeat(50)), List.of("홍", "가".repeat(51))),
        syntax("[A-Z]{3}-[0-9]{4,12}", List.of("ABC-1234"), List.of("ABC-123", "AB-1234")),
        syntax(
            "[\\w.%+-]{1,64}@[\\w.-]{1,255}\\.[A-Za-z]{2,63}",
            List.of("user.name+tag@mail.example.com"),
            List.of("user@example", "@example.com", "a@b@example.com")));
  }

  @ParameterizedTest
  @MethodSource("acceptedSyntax")
  void acceptedSyntaxMeansWhatJavaMeans(
      String pattern, List<String> matching, List<String> others) {
    BoundedPattern bounded = new BoundedPattern(pattern);
    Pattern java = Pattern.compile(pattern);
    for (String text : matching) {
      assertThat(bounded.matches(text)).as("%s: %s", pattern, text).isTrue();
      assertThat(java.matcher(text).matches()).as("java %s: %s", pattern, text).isTrue();
    }
    for (String text : others) {
      assertThat(bounded.matches(text)).as("%s: %s", pattern, text).isFalse();
      assertThat(java.matcher(text).matches()).as("java %s: %s", pattern, text).isFalse();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ".",
        "\\d",
        "\\D",
        "\\w",
        "\\W",
        "\\s",
        "\\S",
        "[^\\w가-힣]",
        "[\\W\\d\uD83D\uDE00]"
      })
  void setsEqualJavaForEveryCodePoint(String pattern) {
    BoundedPattern bounded = new BoundedPattern(pattern);
    Pattern java = Pattern.compile(pattern);
    List<Integer> different = new ArrayList<>();
    for (int codePoint = 0; codePoint <= Character.MAX_CODE_POINT; codePoint++) {
      String text = Character.toString(codePoint);
      if (bounded.matches(text) != java.matcher(text).matches()) {
        different.add(codePoint);
      }
    }
    assertThat(different).isEmpty();
  }

  /**
   * 받는 문법에서 만든 무작위 패턴. 씨앗이 고정이라 늘 같은 짝이다. 자바가 달아나지 않도록 작게 만든다 (이 모양을 크게 하면 여섯 글자의 입력에서 자바가 25 초를 쓰는
   * 패턴도 나왔다).
   */
  @Test
  void randomPatternsAnswerLikeJava() {
    Random random = new Random(20261225L);
    int pairs = 0;
    int matches = 0;
    int nullableRepeats = 0;
    while (pairs < 200_000) {
      List<String> letters = new ArrayList<>(List.of("a", "b", "1", "가", FACE, "\n", "\u2028"));
      Collections.shuffle(letters, random);
      letters = letters.subList(0, 2 + random.nextInt(2));
      String pattern = alternatives(random, letters, 2);
      if (pattern.length() > 80) {
        continue;
      }
      BoundedPattern bounded = new BoundedPattern(pattern);
      Pattern java = Pattern.compile(pattern);
      if (pattern.contains(")") && java.matcher("").matches()) {
        nullableRepeats++;
      }
      for (int i = 0; i < 8; i++) {
        String text = sequenceOf(random, letters, random.nextInt(6));
        BoundedPattern.Run run = bounded.run(text);
        boolean expected = java.matcher(text).matches();
        assertThat(run.matched()).as("%s: %s", pattern, text).isEqualTo(expected);
        assertThat(run.steps()).isLessThanOrEqualTo(bound(bounded, text));
        pairs++;
        matches += expected ? 1 : 0;
      }
    }
    // 한쪽 답만 견주지 않았다 (이 씨앗에서는 맞음 42,705, 맞지 않음 157,295, 빈 글도 맞는 묶음 패턴 5,135)
    assertThat(matches).isBetween(pairs / 5, pairs * 4 / 5);
    assertThat(nullableRepeats).isGreaterThan(1_000);
  }

  private static String alternatives(Random random, List<String> letters, int depth) {
    StringBuilder pattern = new StringBuilder(repeatedAtoms(random, letters, depth));
    while (random.nextInt(4) == 0) {
      pattern.append('|').append(repeatedAtoms(random, letters, depth));
    }
    return pattern.toString();
  }

  private static String repeatedAtoms(Random random, List<String> letters, int depth) {
    StringBuilder pattern = new StringBuilder();
    for (int i = random.nextInt(4); i > 0; i--) {
      pattern.append(atom(random, letters, depth)).append(repetition(random));
    }
    return pattern.toString();
  }

  private static String atom(Random random, List<String> letters, int depth) {
    if (depth > 0 && random.nextInt(5) < 2) {
      String open = random.nextBoolean() ? "(" : "(?:";
      return open + alternatives(random, letters, depth - 1) + ")";
    }
    String letter = letters.get(random.nextInt(letters.size()));
    return switch (random.nextInt(8)) {
      case 0 -> ".";
      case 1 -> "[^" + letter + "]";
      case 2 -> "[" + letter + letters.get(0) + "]";
      case 3 -> List.of("\\w", "\\W", "\\s", "\\S", "\\d", "\\D").get(random.nextInt(6));
      case 4 -> List.of("[a-가]", "[^\\w가]", "[\\s1-9]", "[^0-b]").get(random.nextInt(4));
      default -> letter;
    };
  }

  private static String repetition(Random random) {
    int min = random.nextInt(3);
    return switch (random.nextInt(10)) {
      case 0 -> "?";
      case 1 -> "*";
      case 2 -> "+";
      case 3 -> "{" + min + "}";
      case 4 -> "{" + min + ",}";
      case 5 -> "{" + min + "," + (min + random.nextInt(3)) + "}";
      default -> "";
    };
  }

  private static String sequenceOf(Random random, List<String> letters, int length) {
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < length; i++) {
      text.append(letters.get(random.nextInt(letters.size())));
    }
    return text.toString();
  }

  // ---- 받지 않는 패턴 ----

  private static Arguments refused(
      String pattern, ValidationRuleProblem problem, int patternPosition) {
    return Arguments.of(pattern, problem, patternPosition);
  }

  static List<Arguments> refusedPatterns() {
    List<Arguments> all = new ArrayList<>();
    // 자바에 있지만 받지 않는 묶음: 앞뒤 보기, 이름, 플래그, 독립 묶음
    for (String group : List.of("?=a", "?!a", "?<=a", "?<!a", "?<n>a", "?i", "?i:a", "?>a", "?")) {
      all.add(refused("x(" + group + ")", PATTERN_UNSUPPORTED_SYNTAX, 1));
    }
    // 역참조, 8진수와 그 밖의 \ 뒤 영문자, 숫자, ASCII 밖의 글자
    for (String escaped :
        List.of(
            "1",
            "0",
            "k<n>",
            "p{L}",
            "P{L}",
            "b",
            "B",
            "A",
            "z",
            "Z",
            "G",
            "Q.\\E",
            "E",
            "x41",
            "u0041",
            "cA",
            "a",
            "e",
            "h",
            "H",
            "v",
            "V",
            "R",
            "X",
            "N{DIGIT ONE}",
            "y",
            "가")) {
      all.add(refused("x\\" + escaped, PATTERN_UNSUPPORTED_SYNTAX, 1));
      all.add(refused("[x\\" + escaped + "]", PATTERN_UNSUPPORTED_SYNTAX, 2));
    }
    // 게으른 되풀이와 독점 되풀이
    for (String repetition : List.of("?", "*", "+", "{2}", "{2,}", "{2,3}")) {
      all.add(refused("a" + repetition + "?", PATTERN_UNSUPPORTED_SYNTAX, 1 + repetition.length()));
      all.add(refused("a" + repetition + "+", PATTERN_UNSUPPORTED_SYNTAX, 1 + repetition.length()));
      all.add(refused("a" + repetition + "*", PATTERN_SYNTAX_ERROR, 1 + repetition.length()));
      all.add(refused("a" + repetition + "{2}", PATTERN_SYNTAX_ERROR, 1 + repetition.length()));
    }
    all.addAll(
        List.of(
            // 다른 자리의 ^ 와 $
            refused("a^", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("^^", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("(^a)", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("a|^b", PATTERN_UNSUPPORTED_SYNTAX, 2),
            refused("a$b", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("(a$)", PATTERN_UNSUPPORTED_SYNTAX, 2),
            refused("a$|b", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("$$", PATTERN_UNSUPPORTED_SYNTAX, 0),
            refused("a$?", PATTERN_UNSUPPORTED_SYNTAX, 1),
            // 집합 안: 교집합, 겹친 집합, 빈 집합, 뜻이 흐린 -
            refused("[a&&b]", PATTERN_UNSUPPORTED_SYNTAX, 2),
            refused("[&&b]", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("[!-&&b]", PATTERN_UNSUPPORTED_SYNTAX, 3),
            refused("[a[b]]", PATTERN_UNSUPPORTED_SYNTAX, 2),
            refused("[[:alpha:]]", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("[a-[b]]", PATTERN_UNSUPPORTED_SYNTAX, 3),
            refused("[]", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("[]a]", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("[^]", PATTERN_UNSUPPORTED_SYNTAX, 2),
            refused("[^]a]", PATTERN_UNSUPPORTED_SYNTAX, 2),
            refused("[\\w-.]", PATTERN_UNSUPPORTED_SYNTAX, 3),
            refused("[a-c-e]", PATTERN_UNSUPPORTED_SYNTAX, 4),
            // 짝 없는 괄호와 중괄호
            refused("a]", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("a}", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("a)", PATTERN_SYNTAX_ERROR, 1),
            refused("(a))", PATTERN_SYNTAX_ERROR, 3),
            refused("(a", PATTERN_SYNTAX_ERROR, 2),
            refused("((a)", PATTERN_SYNTAX_ERROR, 4),
            refused("(", PATTERN_SYNTAX_ERROR, 1),
            refused("(a$", PATTERN_SYNTAX_ERROR, 3),
            refused("[a", PATTERN_SYNTAX_ERROR, 2),
            refused("[", PATTERN_SYNTAX_ERROR, 1),
            refused("[^", PATTERN_SYNTAX_ERROR, 2),
            refused("[a-", PATTERN_SYNTAX_ERROR, 3),
            refused("[a\\]", PATTERN_SYNTAX_ERROR, 4),
            refused("a\\", PATTERN_SYNTAX_ERROR, 2),
            // 거꾸로 되거나 글자가 아닌 구간
            refused("[b-a]", PATTERN_SYNTAX_ERROR, 1),
            refused("[xb-\\d]", PATTERN_SYNTAX_ERROR, 2),
            // 되풀이할 것이 없거나 수가 틀린 되풀이
            refused("*a", PATTERN_SYNTAX_ERROR, 0),
            refused("+", PATTERN_SYNTAX_ERROR, 0),
            refused("a|?", PATTERN_SYNTAX_ERROR, 2),
            refused("(*)", PATTERN_SYNTAX_ERROR, 1),
            refused("^*", PATTERN_SYNTAX_ERROR, 1),
            refused("{2}", PATTERN_SYNTAX_ERROR, 0),
            refused("a{", PATTERN_SYNTAX_ERROR, 1),
            refused("a{}", PATTERN_SYNTAX_ERROR, 1),
            refused("a{b}", PATTERN_SYNTAX_ERROR, 1),
            refused("a{2", PATTERN_SYNTAX_ERROR, 1),
            refused("a{2,", PATTERN_SYNTAX_ERROR, 1),
            refused("a{,2}", PATTERN_SYNTAX_ERROR, 1),
            refused("a{2, 3}", PATTERN_SYNTAX_ERROR, 1),
            refused("a{-1}", PATTERN_SYNTAX_ERROR, 1),
            refused("a{\u0662}", PATTERN_SYNTAX_ERROR, 1),
            refused("a{3,2}", PATTERN_SYNTAX_ERROR, 1),
            // 어떤 값에도 없는 글자
            refused("a\u0000", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("a\uD83D", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("[\uDE00]", PATTERN_UNSUPPORTED_SYNTAX, 1),
            refused("\\\uDE00\uD83D", PATTERN_UNSUPPORTED_SYNTAX, 1),
            // 위치는 UTF-16 인덱스다
            refused(FACE + "\\b", PATTERN_UNSUPPORTED_SYNTAX, 2)));
    return all;
  }

  @ParameterizedTest
  @MethodSource("refusedPatterns")
  void refusesOtherSyntaxWithAReasonAndAPosition(
      String pattern, ValidationRuleProblem problem, int position) {
    assertRefused(pattern, problem, position);
  }

  private static void assertRefused(String pattern, ValidationRuleProblem problem, int position) {
    Throwable thrown = catchThrowable(() -> new BoundedPattern(pattern));
    assertThat(thrown)
        .isExactlyInstanceOf(ValidationRuleException.class)
        .hasMessage("SQL 파라미터의 정의가 올바르지 않습니다. 필드: validationRule")
        .hasNoCause()
        .hasNoSuppressedExceptions();
    ValidationRuleException refusal = (ValidationRuleException) thrown;
    assertThat(refusal.problem()).isEqualTo(problem);
    assertThat(refusal.patternPosition()).hasValue(position);
  }

  @Test
  void toStringHidesThePattern() {
    assertThat(new BoundedPattern("qh_marker").toString()).isEqualTo("BoundedPattern[states=10]");
  }

  // ---- 상한 ----

  @Test
  void aPatternHasAtMost200CodePoints() {
    assertThat(new BoundedPattern("a".repeat(200)).matches("a".repeat(200))).isTrue();
    assertThat(new BoundedPattern(FACE.repeat(200)).matches(FACE.repeat(200))).isTrue();
    assertRefused("a".repeat(201), PATTERN_TOO_LONG, 200);
    assertRefused(FACE.repeat(201), PATTERN_TOO_LONG, 400);
    // 길이를 먼저 본다
    assertRefused("(".repeat(201), PATTERN_TOO_LONG, 200);
  }

  @Test
  void anInputOver4096CodePointsDoesNotMatch() {
    BoundedPattern any = new BoundedPattern("[^b]*");
    assertThat(any.matches("a".repeat(4_096))).isTrue();
    assertThat(any.matches(FACE.repeat(4_096))).isTrue();
    assertThat(any.run("a".repeat(4_097))).isEqualTo(new BoundedPattern.Run(false, 0));
    assertThat(any.run(FACE.repeat(4_097))).isEqualTo(new BoundedPattern.Run(false, 0));
  }

  private static Arguments states(String pattern, int count) {
    return Arguments.of(pattern, count);
  }

  /** 글자 상태, 갈림 상태, 끝 상태를 센 것. */
  static List<Arguments> stateCounts() {
    return List.of(
        states("", 1),
        states("a", 2),
        states("a?", 3),
        states("a*", 4),
        states("a+", 3),
        states("a|b", 5),
        states("a{3}", 4),
        states("a{3,}", 5),
        states("a{0,3}", 7),
        states("(?:ab){2,3}", 8),
        states("[가-힣]{2,50}", 99),
        states("[A-Z]{3}-[0-9]{4,12}", 25),
        // 꼭 상한
        states(".{1,500}", 1_000),
        states("a{999}", 1_000),
        states("a{499}a{500}", 1_000),
        // 빈 묶음은 펼쳐도 상태가 없다
        states("(?:){1000}", 1),
        states("(?:(?:){1000}){1000}", 1),
        states("(?:(?:(?:a{0}){1000,}){0,1000})*", 1));
  }

  @ParameterizedTest
  @MethodSource("stateCounts")
  void countsTheStatesOfAnExpandedPattern(String pattern, int count) {
    assertThat(new BoundedPattern(pattern).stateCount()).isEqualTo(count);
  }

  static List<Arguments> tooComplexPatterns() {
    return List.of(
        // 되풀이 하나가 상한을 넘으면 그 되풀이의 자리
        refused("a{1000}", PATTERN_TOO_COMPLEX, 1),
        refused("xa{1,501}", PATTERN_TOO_COMPLEX, 2),
        refused("a{999,}", PATTERN_TOO_COMPLEX, 1),
        refused("[0-9]{1,4000}", PATTERN_TOO_COMPLEX, 5),
        refused("(?:a{100}){10}", PATTERN_TOO_COMPLEX, 10),
        refused("(?:(?:(?:a{99}){9}){1000}){1000}", PATTERN_TOO_COMPLEX, 19),
        refused("(?:(?:|){500}){1000}", PATTERN_TOO_COMPLEX, 8),
        // 큰 수는 넘치지 않고 거부된다
        refused("a{1001}", PATTERN_TOO_COMPLEX, 1),
        refused("a{0,1001}", PATTERN_TOO_COMPLEX, 1),
        refused("a{4294967297}", PATTERN_TOO_COMPLEX, 1),
        refused("a{" + "9".repeat(190) + "}", PATTERN_TOO_COMPLEX, 1),
        refused("(?:){1000000000}", PATTERN_TOO_COMPLEX, 4),
        // 모두 더해서 넘으면 패턴의 끝
        refused("a{500}a{500}", PATTERN_TOO_COMPLEX, 12),
        refused("a{500}|a{498}", PATTERN_TOO_COMPLEX, 13));
  }

  @ParameterizedTest
  @MethodSource("tooComplexPatterns")
  void refusesAPatternOverTheStateLimit(
      String pattern, ValidationRuleProblem problem, int position) {
    assertRefused(pattern, problem, position);
  }

  // ---- 걸음의 상한 ----

  /** 상태의 수 × (글자 수 + 1). */
  private static long bound(BoundedPattern pattern, String text) {
    return (long) pattern.stateCount() * (text.codePointCount(0, text.length()) + 1);
  }

  /** 되돌아가며 찾는 검사기가 끝내지 못하거나 스택을 넘치게 하는 모양. */
  static List<String> runawayPatterns() {
    return List.of(
        "(|)".repeat(66) + "x",
        "(a?|b?)".repeat(28) + "x",
        "(?:|){300}x",
        "(?:(?:(?:|){5}){5}){5}x",
        "(?:(?:){1000}){1000}",
        "(?:(?:a?){10}){10}x",
        "(a+)+$",
        "(a|aa)+",
        "(a|a)*b",
        "(.*)*x",
        "(.*.*.*)*x",
        "((a*)*)*b",
        "(?:.{0,498})*",
        ".*.{0,498}",
        "(".repeat(99) + "a" + ")".repeat(99),
        "(".repeat(100) + ")".repeat(100),
        "(".repeat(66) + "a" + ")*".repeat(66));
  }

  @ParameterizedTest
  @MethodSource("runawayPatterns")
  void endsWithinTheCountedBound(String text) {
    BoundedPattern pattern = new BoundedPattern(text);
    for (String input :
        List.of("", "a", "b", "x", "a".repeat(30), "a".repeat(4_095) + "b", "a".repeat(4_096))) {
      assertThat(pattern.run(input).steps())
          .as("%s 글자", input.length())
          .isPositive()
          .isLessThanOrEqualTo(bound(pattern, input));
    }
  }

  @Test
  void countsEachStateOncePerCharacter() {
    // 상태 134 개 가운데 끝 상태에만 닿지 못한다
    BoundedPattern empties = new BoundedPattern("(|)".repeat(66) + "x");
    assertThat(empties.run("")).isEqualTo(new BoundedPattern.Run(false, 133));
    assertThat(empties.run("y")).isEqualTo(new BoundedPattern.Run(false, 133));
    assertThat(empties.run("x")).isEqualTo(new BoundedPattern.Run(true, 134));

    // a, 되돌아가는 갈림 둘, 끝 상태. 맨 앞에서는 a 하나뿐이다
    BoundedPattern nested = new BoundedPattern("(a+)+$");
    assertThat(nested.run("a".repeat(4_096)))
        .isEqualTo(new BoundedPattern.Run(true, 1 + 4 * 4_096));
    assertThat(nested.run("a".repeat(4_095) + "b"))
        .isEqualTo(new BoundedPattern.Run(false, 1 + 4 * 4_095));
  }
}
