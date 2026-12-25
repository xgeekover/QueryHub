package com.queryhub.domain.sqldefinition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;

/**
 * 검증 규칙의 정규식 (사람의 결정 R5 와 AR-19 Q4, P2-06a AC07). 값 전체가 맞는지만 본다. 흔한 문법만 받는 작은 검사기이고, 받은 패턴은 어떤
 * 입력에서도 정해진 걸음 안에 끝난다.
 *
 * <p>{@code java.util.regex} 를 쓰지 않는 까닭: 되돌아가며 찾으므로 200 자 안의 패턴으로도 끝나지 않을 수 있고, 읽은 글자의 수로도 그것을 막지
 * 못한다. {@code (|)} 를 거듭한 것 뒤에 {@code x} 를 쓴 패턴은 빈 입력에서 글자를 하나도 읽지 않으면서 {@code (|)} 하나마다 시간이 두 배가
 * 된다.
 *
 * <p>받는 문법. 뜻은 플래그 없는 {@code java.util.regex} 의 {@code matches()} 와 같다:
 *
 * <ul>
 *   <li>글자 그대로 (코드 포인트 하나가 글자 하나다), {@code .} (LF, CR, U+0085, U+2028, U+2029 가 아닌 글자)
 *   <li>{@code \d \w \s \D \W \S} (ASCII 로만 본다), {@code \t \n \r \f}, {@code \} 뒤의 ASCII 기호(글자와 숫자가
 *       아닌 ASCII 문자)는 그 기호
 *   <li>{@code [...]}: 글자, 구간, 맨 앞의 {@code ^} (여집합), 위의 {@code \} 표기. {@code -} 그대로는 맨 앞이나 맨 뒤에만 쓴다
 *   <li>{@code (...)}, {@code (?:...)}, {@code |} (빈 갈래도), {@code ? * + {n} {n,} {n,m}}
 *   <li>패턴의 맨 앞의 {@code ^} 와 맨 뒤의 {@code $}. 값 전체가 맞아야 하므로 있으나 없으나 같다
 * </ul>
 *
 * <p>나머지는 모두 패턴을 만들 때 거부한다: 앞뒤 보기, 역참조, 이름 있는 묶음, 플래그, 게으른({@code *?}) 되풀이와 독점({@code *+}) 되풀이,
 * {@code \p{..}}, {@code \b}, {@code \Q}, {@code \x}·{@code \}{@code u} 와 그 밖의 {@code \} 뒤 영문자·숫자,
 * 다른 자리의 {@code ^} 와 {@code $}, {@code [...]} 안의 {@code &&} 와 {@code [}, 맨 앞의 {@code ]} (빈 집합),
 * {@code [\w-.]} 와 {@code [a-c-e]} 처럼 뜻이 흐린 {@code -}, 짝 없는 닫는 대괄호와 닫는 중괄호, NUL 과 짝이 맞지 않는 서로게이트.
 * 되풀이에 다시 붙인 되풀이({@code a{2}{3}})와 짝 없는 여는 중괄호는 문법 오류다. 받는 문법은 나중에 넓힐 수 있지만 좁히면 저장된 규칙이 깨지므로, 뜻이 흐린
 * 것은 거부한다.
 *
 * <p>상한: 패턴은 {@value #MAX_LENGTH} 자, 입력은 {@value ValidationRule#MAX_VALUE_LENGTH} 자다 (둘 다 코드 포인트로
 * 센다. 더 긴 입력은 맞지 않는다). 되풀이를 펼친 상태는 끝 상태까지 {@value #MAX_STATES} 개다: 글자 하나가 상태 하나이고, 없어도 되는 되풀이 하나와
 * {@code |} 하나가 갈림 상태를 하나나 둘 더한다. 되풀이의 수도 그보다 클 수 없다. {@code [가-힣]{2,50}} 은 상태가 99 개이고 {@code
 * .{1,500}} 이 꼭 {@value #MAX_STATES} 개다. 더 긴 값의 길이는 maxLength 로 정한다.
 *
 * <p>검사는 상태의 집합을 글자마다 한 번씩 옮긴다. 상태 하나는 글자 하나에 한 번만 보므로 걸음은 상태의 수 × (글자 수 + 1) 을 넘지 않고, 되돌아가지도 재귀하지도
 * 않는다. 패턴을 읽는 쪽도 재귀하지 않는다.
 */
final class BoundedPattern {

  /** 패턴의 글자 수의 상한 (코드 포인트). */
  static final int MAX_LENGTH = 200;

  /** 끝 상태까지 센 상태의 수의 상한. */
  static final int MAX_STATES = 1_000;

  private final State[] states;

  /**
   * @throws ValidationRuleException 패턴이 너무 길거나, 문법에 맞지 않거나, 받지 않는 문법이 있거나, 상태가 너무 많으면. 상태가 너무 많으면
   *     위치는 상한을 넘긴 되풀이의 자리이고, 모두 더해서 넘으면 패턴의 끝이다
   */
  BoundedPattern(String pattern) {
    if (pattern.codePointCount(0, pattern.length()) > MAX_LENGTH) {
      throw new ValidationRuleException(
          ValidationRuleProblem.PATTERN_TOO_LONG, pattern.offsetByCodePoints(0, MAX_LENGTH));
    }
    states = new Parser(pattern).parse().toArray(State[]::new);
  }

  /** 값 전체가 패턴에 맞으면 true. {@value ValidationRule#MAX_VALUE_LENGTH} 자를 넘는 값은 맞지 않는다. */
  boolean matches(String text) {
    return run(text).matched();
  }

  /** 끝 상태까지 센 상태의 수. */
  int stateCount() {
    return states.length + 1;
  }

  /**
   * 검사 한 번의 답과 걸음의 수.
   *
   * @param steps 본 상태의 수. {@link #stateCount()} × (글자 수 + 1) 을 넘지 않는다
   */
  record Run(boolean matched, long steps) {}

  Run run(String text) {
    if (text.codePointCount(0, text.length()) > ValidationRule.MAX_VALUE_LENGTH) {
      return new Run(false, 0);
    }
    int accept = states.length;
    StateSet now = new StateSet(stateCount());
    StateSet next = new StateSet(stateCount());
    now.add(0);
    long steps = 0;
    int offset = 0;
    while (true) {
      boolean atEnd = offset == text.length();
      int character = atEnd ? CharacterSets.NONE : text.codePointAt(offset);
      // 갈림 상태가 닿는 상태를 now 의 뒤에 더하므로 now 는 도는 동안 자란다.
      for (int i = 0; i < now.size; i++) {
        int index = now.members[i];
        steps++;
        if (index == accept) {
          continue;
        }
        State state = states[index];
        if (state.characters == null) {
          now.add(index + state.first);
          now.add(index + state.second);
        } else if (CharacterSets.contains(state.characters, character)) {
          next.add(index + 1);
        }
      }
      if (atEnd) {
        return new Run(now.contains[accept], steps);
      }
      offset += Character.charCount(character);
      StateSet done = now;
      now = next;
      next = done;
      next.clear();
    }
  }

  /** 패턴의 글은 보이지 않는다. */
  @Override
  public String toString() {
    return "BoundedPattern[states=" + stateCount() + "]";
  }

  /**
   * 상태 하나. 글자 상태는 집합의 글자를 읽고 바로 뒤의 상태로 간다. 갈림 상태는 읽지 않고 두 상태로 간다. 가는 곳이 상대 거리라서, 상태의 목록을 이어 붙이거나
   * 되풀이해 붙여도 그대로 맞다.
   *
   * @param characters 읽는 글자의 집합. 갈림 상태면 null
   * @param first 갈림 상태가 가는 곳까지의 거리
   * @param second 갈림 상태가 가는 다른 곳까지의 거리
   */
  private record State(int[] characters, int first, int second) {

    static State reading(int[] characters) {
      return new State(characters, 0, 0);
    }

    static State fork(int first, int second) {
      return new State(null, first, second);
    }
  }

  /** 상태의 집합. 상태마다 한 번만 들어가므로 넣은 순서의 배열이 넘치지 않는다. */
  private static final class StateSet {
    final int[] members;
    final boolean[] contains;
    int size;

    StateSet(int capacity) {
      members = new int[capacity];
      contains = new boolean[capacity];
    }

    void add(int state) {
      if (!contains[state]) {
        contains[state] = true;
        members[size++] = state;
      }
    }

    void clear() {
      for (int i = 0; i < size; i++) {
        contains[members[i]] = false;
      }
      size = 0;
    }
  }

  /**
   * 글자의 집합: 커지는 순서의 경계. 짝수 자리의 글자부터 다음 자리의 글자 앞까지가 집합에 들고, 짝이 없는 마지막 경계는 유니코드의 끝까지다. 글자 하나를 찾는 일은
   * 경계의 이분 검색이라 {@code [...]} 이 길어도 거의 같다.
   */
  private static final class CharacterSets {

    /** 어느 집합에도 없는 글자. */
    static final int NONE = -1;

    static final int[] DIGIT = {'0', '9' + 1};
    static final int[] WORD = {'0', '9' + 1, 'A', 'Z' + 1, '_', '_' + 1, 'a', 'z' + 1};
    static final int[] SPACE = {'\t', '\r' + 1, ' ', ' ' + 1};
    static final int[] ANY =
        complement(new int[] {'\n', '\n' + 1, '\r', '\r' + 1, 0x85, 0x86, 0x2028, 0x202A});

    static int[] single(int character) {
      return new int[] {character, character + 1};
    }

    static boolean isSingle(int[] set) {
      return set.length == 2 && set[1] == set[0] + 1;
    }

    static int[] complement(int[] set) {
      return set.length > 0 && set[0] == 0
          ? Arrays.copyOfRange(set, 1, set.length)
          : IntStream.concat(IntStream.of(0), Arrays.stream(set)).toArray();
    }

    static int[] union(List<int[]> sets) {
      // 경계마다 거기서 시작하는 집합의 수에서 끝나는 집합의 수를 뺀 것
      TreeMap<Integer, Integer> changes = new TreeMap<>();
      for (int[] set : sets) {
        for (int i = 0; i < set.length; i++) {
          changes.merge(set[i], i % 2 == 0 ? 1 : -1, Integer::sum);
        }
      }
      IntStream.Builder bounds = IntStream.builder();
      int depth = 0;
      for (Map.Entry<Integer, Integer> change : changes.entrySet()) {
        boolean inside = depth > 0;
        depth += change.getValue();
        if (inside != depth > 0) {
          bounds.add(change.getKey());
        }
      }
      return bounds.build().toArray();
    }

    static boolean contains(int[] set, int character) {
      int found = Arrays.binarySearch(set, character);
      int lastBound = found >= 0 ? found : -found - 2;
      return lastBound >= 0 && lastBound % 2 == 0;
    }
  }

  /** 열린 묶음 하나. 패턴 전체도 묶음 하나다. */
  private static final class Group {
    /** 끝난 갈래들. 아직 {@code |} 가 없으면 null. */
    private List<State> alternatives;

    private List<State> sequence = new ArrayList<>();

    void endAlternative() {
      alternatives = finish();
      sequence = new ArrayList<>();
    }

    List<State> finish() {
      if (alternatives == null) {
        return sequence;
      }
      List<State> either = new ArrayList<>(alternatives.size() + sequence.size() + 2);
      either.add(State.fork(1, alternatives.size() + 2));
      either.addAll(alternatives);
      either.add(State.fork(sequence.size() + 1, sequence.size() + 1));
      either.addAll(sequence);
      return either;
    }
  }

  /** 패턴을 읽어 상태의 목록으로 바꾼다. 열린 묶음은 호출 스택이 아니라 {@link #open} 에 둔다. */
  private static final class Parser {
    private static final int UNBOUNDED = Integer.MAX_VALUE;

    private final String pattern;
    private final Deque<Group> open = new ArrayDeque<>();
    private int position;

    Parser(String pattern) {
      this.pattern = pattern;
    }

    List<State> parse() {
      open.push(new Group());
      skip("^");
      while (position < pattern.length()) {
        int start = position;
        int character = next();
        switch (character) {
          case '(' -> openGroup(start);
          case ')' -> closeGroup(start);
          case '|' -> open.element().endAlternative();
          case '[' -> addRepeated(List.of(State.reading(characterClass())));
          case '.' -> addRepeated(List.of(State.reading(CharacterSets.ANY)));
          case '\\' -> addRepeated(List.of(State.reading(escape(start))));
          case '*', '+', '?', '{' -> throw syntaxError(start);
          case ']', '}', '^' -> throw unsupported(start);
          case '$' -> {
            if (position < pattern.length()) {
              throw unsupported(start);
            }
          }
          default -> addRepeated(List.of(State.reading(CharacterSets.single(character))));
        }
      }
      List<State> all = open.pop().finish();
      if (!open.isEmpty()) {
        throw syntaxError(position);
      }
      requireStates(all.size(), position);
      return all;
    }

    private void openGroup(int start) {
      if (pattern.startsWith("?", position) && !skip("?:")) {
        throw unsupported(start);
      }
      open.push(new Group());
    }

    private void closeGroup(int start) {
      if (open.size() == 1) {
        throw syntaxError(start);
      }
      addRepeated(open.pop().finish());
    }

    /** 뒤에 되풀이가 있으면 그만큼 펼쳐서 열린 묶음에 더한다. */
    private void addRepeated(List<State> atom) {
      int start = position;
      int min;
      int max;
      if (skip("?")) {
        min = 0;
        max = 1;
      } else if (skip("*")) {
        min = 0;
        max = UNBOUNDED;
      } else if (skip("+")) {
        min = 1;
        max = UNBOUNDED;
      } else if (skip("{")) {
        min = repetitions(start);
        max = min;
        if (skip(",")) {
          max = pattern.startsWith("}", position) ? UNBOUNDED : repetitions(start);
        }
        if (!skip("}") || min > max) {
          throw syntaxError(start);
        }
      } else {
        open.element().sequence.addAll(atom);
        return;
      }
      if (pattern.startsWith("?", position) || pattern.startsWith("+", position)) {
        throw unsupported(position);
      }
      open.element().sequence.addAll(repeat(atom, min, max, start));
    }

    /** {@code {n,m}} 의 수 하나. 상태의 상한을 넘는 수는 거부하므로 {@link #repeat} 의 곱이 넘치지 않는다. */
    private int repetitions(int start) {
      int digits = position;
      int count = 0;
      while (position < pattern.length()
          && CharacterSets.contains(CharacterSets.DIGIT, pattern.charAt(position))) {
        count = count * 10 + pattern.charAt(position++) - '0';
        if (count > MAX_STATES) {
          throw tooComplex(start);
        }
      }
      if (position == digits) {
        throw syntaxError(start);
      }
      return count;
    }

    /** 펼치기 전에 상태의 수부터 센다. 상태가 없는 것(빈 묶음)은 몇 번을 되풀이해도 그대로다. */
    private static List<State> repeat(List<State> atom, int min, int max, int start) {
      int size = atom.size();
      if (size == 0) {
        return atom;
      }
      int count =
          max == UNBOUNDED
              ? min * size + (min == 0 ? size + 2 : 1)
              : min * size + (max - min) * (size + 1);
      requireStates(count, start);
      List<State> repeated = new ArrayList<>(count);
      for (int i = 0; i < min; i++) {
        repeated.addAll(atom);
      }
      if (max == UNBOUNDED) {
        if (min == 0) {
          repeated.add(State.fork(1, size + 2));
          repeated.addAll(atom);
        }
        repeated.add(State.fork(-size, 1));
      } else {
        for (int left = max - min; left > 0; left--) {
          repeated.add(State.fork(1, left * (size + 1)));
          repeated.addAll(atom);
        }
      }
      return repeated;
    }

    /** 끝 상태를 더해도 상한 안이어야 한다. */
    private static void requireStates(int count, int start) {
      if (count + 1 > MAX_STATES) {
        throw tooComplex(start);
      }
    }

    /** 여는 {@code [} 의 뒤부터 닫는 {@code ]} 까지. */
    private int[] characterClass() {
      boolean negated = skip("^");
      List<int[]> items = new ArrayList<>();
      while (items.isEmpty() || !skip("]")) {
        int start = position;
        if (!items.isEmpty() && atDashBeforeItem()) {
          throw unsupported(start);
        }
        int[] item = classItem();
        if (CharacterSets.isSingle(item) && atDashBeforeItem()) {
          position++;
          int[] to = classItem();
          if (!CharacterSets.isSingle(to) || to[0] < item[0]) {
            throw syntaxError(start);
          }
          item = new int[] {item[0], to[1]};
        }
        items.add(item);
      }
      int[] union = CharacterSets.union(items);
      return negated ? CharacterSets.complement(union) : union;
    }

    /** 맨 뒤가 아닌 {@code -} 앞이면 true. */
    private boolean atDashBeforeItem() {
      return pattern.startsWith("-", position) && !pattern.startsWith("-]", position);
    }

    /** {@code [...]} 안의 글자 하나나 {@code \d} 같은 집합 하나. */
    private int[] classItem() {
      int start = position;
      int character = next();
      if (character == '\\') {
        return escape(start);
      }
      if (character == '['
          || character == ']'
          || (character == '&' && pattern.startsWith("&", position))) {
        throw unsupported(start);
      }
      return CharacterSets.single(character);
    }

    /**
     * {@code \} 뒤의 글자 하나.
     *
     * @param start {@code \} 의 자리
     */
    private int[] escape(int start) {
      int character = next();
      return switch (character) {
        case 'd' -> CharacterSets.DIGIT;
        case 'D' -> CharacterSets.complement(CharacterSets.DIGIT);
        case 'w' -> CharacterSets.WORD;
        case 'W' -> CharacterSets.complement(CharacterSets.WORD);
        case 's' -> CharacterSets.SPACE;
        case 'S' -> CharacterSets.complement(CharacterSets.SPACE);
        case 't' -> CharacterSets.single('\t');
        case 'n' -> CharacterSets.single('\n');
        case 'r' -> CharacterSets.single('\r');
        case 'f' -> CharacterSets.single('\f');
        default -> {
          if (character > 0x7F || Character.isLetterOrDigit(character)) {
            throw unsupported(start);
          }
          yield CharacterSets.single(character);
        }
      };
    }

    /** 다음 글자. 패턴이 끝났으면 무엇인가 닫히지 않은 것이다. NUL 과 홀로 남은 서로게이트는 어떤 값에도 없으므로 받지 않는다. */
    private int next() {
      if (position == pattern.length()) {
        throw syntaxError(position);
      }
      int start = position;
      int character = pattern.codePointAt(position);
      if (character == 0 || Character.getType(character) == Character.SURROGATE) {
        throw unsupported(start);
      }
      position += Character.charCount(character);
      return character;
    }

    private boolean skip(String expected) {
      boolean found = pattern.startsWith(expected, position);
      if (found) {
        position += expected.length();
      }
      return found;
    }

    private static ValidationRuleException syntaxError(int start) {
      return new ValidationRuleException(ValidationRuleProblem.PATTERN_SYNTAX_ERROR, start);
    }

    private static ValidationRuleException unsupported(int start) {
      return new ValidationRuleException(ValidationRuleProblem.PATTERN_UNSUPPORTED_SYNTAX, start);
    }

    private static ValidationRuleException tooComplex(int start) {
      return new ValidationRuleException(ValidationRuleProblem.PATTERN_TOO_COMPLEX, start);
    }
  }
}
