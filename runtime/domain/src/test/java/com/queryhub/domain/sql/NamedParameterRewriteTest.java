package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P2-03 AC8, AC9 (F7, F8, 사람의 결정 R3): JDBC 문장으로 바꾸기와 그 거부. */
class NamedParameterRewriteTest {

  @Test
  void theCapsArePublicConstants() {
    assertThat(NamedParameterSql.MAX_COLLECTION_SIZE).isEqualTo(1_000);
    assertThat(NamedParameterSql.MAX_BINDS_PER_CALL).isEqualTo(2_000);
    assertThat(NamedParameterSql.MAX_NAME_LENGTH).isEqualTo(64);
  }

  /**
   * ORACLE 은 {@code ?} 마다 바로 뒤에 공백 하나가 있다 (P2-07a). 글로 적은 것은 {@link
   * #oneBlankFollowsEveryOracleMarker}.
   */
  private static String sent(DatabaseType type, String expected) {
    return type == DatabaseType.ORACLE
        ? expected.replace("?", "? ").replace("?  ", "? ")
        : expected;
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void scalarsBecomeOneQuestionMarkPerOccurrence(DatabaseType type) {
    JdbcSql jdbc = parse(type, "WHERE a = :a AND b = :b AND c = :a").toJdbc();

    assertThat(jdbc.sql()).isEqualTo(sent(type, "WHERE a = ? AND b = ? AND c = ?"));
    assertThat(jdbc.bindSlots())
        .containsExactly(scalar("a"), scalar("b"), scalar("a"))
        .noneMatch(BindSlot::isCollectionElement);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionExpandsToOneQuestionMarkPerElement(DatabaseType type) {
    JdbcSql jdbc = parse(type, "x IN (:ids) AND y = :y").toJdbc(Map.of("ids", 3));

    assertThat(jdbc.sql()).isEqualTo(sent(type, "x IN (?, ?, ?) AND y = ?"));
    assertThat(jdbc.bindSlots())
        .containsExactly(element("ids", 0), element("ids", 1), element("ids", 2), scalar("y"));
    assertThat(jdbc.bindSlots().get(0).isCollectionElement()).isTrue();
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionUsedTwiceExpandsAtEachPlace(DatabaseType type) {
    JdbcSql jdbc =
        parse(type, "a IN (:ids) OR b NOT IN ( /* c */ :ids ) OR c IN (:one)")
            .toJdbc(Map.of("ids", 2, "one", 1));

    assertThat(jdbc.sql())
        .isEqualTo(sent(type, "a IN (?, ?) OR b NOT IN (         ?, ? ) OR c IN (?)"));
    assertThat(jdbc.bindSlots())
        .containsExactly(
            element("ids", 0),
            element("ids", 1),
            element("ids", 0),
            element("ids", 1),
            element("one", 0));
  }

  /** P2-07a: 이름이 {@code ?} 에 붙는 자리에는 공백 하나를 넣는다 (PgJDBC 의 {@code LIKE$1} 은 서버에게 이름 하나다). */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void oneBlankSeparatesAWordFromTheMarker(DatabaseType type) {
    assertThat(parse(type, "a LIKE:p").toJdbc().sql()).isEqualTo(sent(type, "a LIKE ?"));
    assertThat(parse(type, "a BETWEEN:a AND:b").toJdbc().sql())
        .isEqualTo(sent(type, "a BETWEEN ? AND ?"));
    assertThat(parse(type, "x IN:ids").toJdbc().sql()).isEqualTo(sent(type, "x IN ?"));
    assertThat(parse(type, "1:a, 'x':a, \"q\":a").toJdbc().sql())
        .isEqualTo(sent(type, "1 ?, 'x' ?, \"q\" ?"));
    assertThat(parse(type, "_:a, $:a, \ud55c:a").toJdbc().sql())
        .isEqualTo(sent(type, "_ ?, $ ?, \ud55c ?"));
  }

  /** 뒤쪽도 같다: 문자열이나 따옴표 식별자, 다음 {@code ?} 가 붙는 자리. */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void oneBlankSeparatesTheMarkerFromAQuoteOrAnotherMarker(DatabaseType type) {
    assertThat(parse(type, ":a'x' :a\"q\"").toJdbc().sql()).isEqualTo(sent(type, "? 'x' ? \"q\""));
    // PgJDBC 는 ?? 를 글자 ? 하나로 읽는다.
    assertThat(parse(type, "1 + :a:b").toJdbc().sql()).isEqualTo(sent(type, "1 + ? ?"));
  }

  /** 다른 글자 뒤에는 넣지 않고 모든 글자를 그대로 옮긴다. {@code -} 뒤의 공백은 MariaDB 에서 주석을 연다 ({@code 1--:b}). */
  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void noBlankFollowsAMinusSignOrAnyOtherOperator(DatabaseType type) {
    String sql = "-:a, 1-:a, (:a), a=:a, a<:a, a||:a, a,:a, /* c */:a, :a::int, :a.5, +:a\n,\t:a";

    assertThat(parse(type, sql).toJdbc().sql())
        .isEqualTo(sent(type, sql.replace("/* c */", " ".repeat(7)).replace(":a", "?")));
  }

  /** 남긴 힌트 뒤에는 넣지 않는다: 문자열이나 따옴표 식별자가 아니다. */
  @Test
  void noBlankFollowsAKeptHint() {
    for (DatabaseType type : List.of(DatabaseType.MARIADB, DatabaseType.POSTGRESQL)) {
      assertThat(parse(type, "SELECT /*+ h */:a/* c */").toJdbc().sql())
          .isEqualTo("SELECT /*+ h */?       ");
    }
    assertThat(parse(DatabaseType.ORACLE, "SELECT /*+ h */:a").toJdbc().sql())
        .isEqualTo("SELECT /*+ h */? ");
  }

  @Test
  void theMariaDbDoubleDashStaysCodeAndGetsNoBlank() {
    assertThat(parse(DatabaseType.MARIADB, "SELECT 1--:b").toJdbc().sql()).isEqualTo("SELECT 1--?");
  }

  @Test
  void theDialectDecidesWhatIsQuotedOrAWord() {
    assertThat(parse(DatabaseType.MARIADB, "`q`:a, :a`q`").toJdbc().sql())
        .isEqualTo("`q` ?, ? `q`");
    assertThat(parse(DatabaseType.MSSQL, "[q]:a, :a[q], @:a").toJdbc().sql())
        .isEqualTo("[q] ?, ? [q], @ ?");
    assertThat(parse(DatabaseType.POSTGRESQL, "x[:a], $$q$$:a, #:a").toJdbc().sql())
        .isEqualTo("x[?], $$q$$ ?, #?");
    assertThat(parse(DatabaseType.ORACLE, "q'[q]':a, \ud840\udc00:a").toJdbc().sql())
        .isEqualTo("q'[q]' ? , \ud840\udc00 ? ");
  }

  /**
   * P2-07a (B2-R5): ojdbc 는 번호를 붙일 때 어차피 {@code :1 } 로 쓰므로 서버가 받는 글은 그대로인데, 붙어 있는 괄호와 줄 바꿈은 다르게
   * 읽는다. 이미 공백이 있으면 넣지 않는다.
   */
  @Test
  void oneBlankFollowsEveryOracleMarker() {
    DatabaseType ora = DatabaseType.ORACLE;
    assertThat(parse(ora, "JSON_OBJECT('k' VALUE :v)").toJdbc().sql())
        .isEqualTo("JSON_OBJECT('k' VALUE ? )");
    assertThat(parse(ora, "a=:a AND b=:b\nAND c=:c\tOR d=:d").toJdbc().sql())
        .isEqualTo("a=? AND b=? \nAND c=? \tOR d=? ");
    assertThat(parse(ora, ":a:b, :a'x', :a/* c */, :a  x").toJdbc().sql())
        .isEqualTo("? ? , ? 'x', ?       , ?  x");
    assertThat(parse(ora, "a IN(:c) OR b IN ( :c )").toJdbc(Map.of("c", 3)).sql())
        .isEqualTo("a IN(? , ? , ? ) OR b IN ( ? , ? , ? )");
    for (DatabaseType other :
        List.of(DatabaseType.MARIADB, DatabaseType.POSTGRESQL, DatabaseType.MSSQL)) {
      assertThat(parse(other, "a=:a\nAND b IN(:c)").toJdbc(Map.of("c", 2)).sql())
          .isEqualTo("a=?\nAND b IN(?, ?)");
    }
  }

  /** 상한은 값마다 4 글자다: ORACLE 의 {@code " , ?"}. */
  @Test
  void theLengthStaysBelowFourCharactersPerBindOnOracle() {
    String sql = "x:a'q' IN(:c)";
    JdbcSql jdbc = parse(DatabaseType.ORACLE, sql).toJdbc(Map.of("c", 1_000));

    assertThat(jdbc.sql()).startsWith("x ? 'q' IN(? , ? , ").endsWith(" , ? )");
    assertThat(jdbc.sql().length()).isLessThanOrEqualTo(sql.length() + 4 * jdbc.bindSlots().size());
  }

  /** 공백은 모음의 첫 {@code ?} 앞과 마지막 {@code ?} 뒤에만 들어가고, 결과는 원문과 값마다 3 글자의 합을 넘지 않는다. */
  @Test
  void theLengthStaysBelowThreeCharactersPerBind() {
    String sql = "x:a'q'".repeat(500);
    JdbcSql jdbc = parse(DatabaseType.MARIADB, sql).toJdbc();

    assertThat(jdbc.sql()).isEqualTo("x ? 'q'".repeat(500));
    assertThat(jdbc.sql().length()).isLessThanOrEqualTo(sql.length() + 3 * jdbc.bindSlots().size());
    assertThat(parse(DatabaseType.MARIADB, "a IN(:c)").toJdbc(Map.of("c", 3)).sql())
        .isEqualTo("a IN(?, ?, ?)");
  }

  @Test
  void literalsAndCastsAreCopiedUnchangedAndCommentsBecomeBlanks() {
    String sql =
        "SELECT ':x', \"a:b\", a::int, $$ :d $$ /* :c */ FROM t -- :e\nWHERE b = :b AND c IN (:c)";
    JdbcSql jdbc = parse(DatabaseType.POSTGRESQL, sql).toJdbc(Map.of("c", 2));

    assertThat(jdbc.sql())
        .isEqualTo(
            "SELECT ':x', \"a:b\", a::int, $$ :d $$          FROM t      \nWHERE b = ? AND c IN (?, ?)");
    assertThat(jdbc.bindSlots()).containsExactly(scalar("b"), element("c", 0), element("c", 1));

    assertThat(parse(DatabaseType.MARIADB, "SELECT `a:b`, 'it\\'s :x' # :y\n, :z").toJdbc().sql())
        .isEqualTo("SELECT `a:b`, 'it\\'s :x'     \n, ?");
    assertThat(parse(DatabaseType.ORACLE, "SELECT q'[ :x ]' FROM t WHERE a = :a").toJdbc().sql())
        .isEqualTo("SELECT q'[ :x ]' FROM t WHERE a = ? ");
    assertThat(
            parse(DatabaseType.MSSQL, "SELECT [a:b], geography::Point(:lat, 1, 4326)")
                .toJdbc()
                .sql())
        .isEqualTo("SELECT [a:b], geography::Point(?, 1, 4326)");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void sqlWithoutParametersIsCopiedWithNoSlots(DatabaseType type) {
    JdbcSql jdbc = parse(type, "SELECT 1 FROM t").toJdbc();

    assertThat(jdbc.sql()).isEqualTo("SELECT 1 FROM t");
    assertThat(jdbc.bindSlots()).isEmpty();
  }

  @Test
  void theCapsThemselvesAreAccepted() {
    NamedParameterSql parsed = parse(DatabaseType.ORACLE, "a IN (:p) AND b IN (:q)");

    JdbcSql jdbc = parsed.toJdbc(Map.of("p", 1_000, "q", 1_000));

    assertThat(jdbc.bindSlots()).hasSize(2_000);
    assertThat(jdbc.bindSlots().get(999)).isEqualTo(element("p", 999));
    assertThat(jdbc.bindSlots().get(1_000)).isEqualTo(element("q", 0));
    assertThat(jdbc.sql()).startsWith("a IN (? , ? , ").endsWith(" , ? )");
    assertThat(jdbc.sql().chars().filter(c -> c == '?').count()).isEqualTo(2_000);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionSizeBelowOneIsRefused(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "x IN (:ids)");

    for (int size : new int[] {0, -1, Integer.MIN_VALUE}) {
      assertThatThrownBy(() -> parsed.toJdbc(Map.of("ids", size)))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(NamedParameterSql.COLLECTION_TOO_SMALL);
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionSizeAboveOneThousandIsRefused(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "x IN (:ids)");

    for (int size : new int[] {1_001, Integer.MAX_VALUE}) {
      assertThatThrownBy(() -> parsed.toJdbc(Map.of("ids", size)))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(NamedParameterSql.COLLECTION_TOO_LARGE);
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void moreThanTwoThousandBindsAreRefused(DatabaseType type) {
    assertThatThrownBy(
            () ->
                parse(type, "a IN (:p) AND b IN (:q) AND c = :c")
                    .toJdbc(Map.of("p", 1_000, "q", 1_000)))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(NamedParameterSql.TOO_MANY_BINDS);
    assertThatThrownBy(
            () -> parse(type, "a IN (:p) OR b IN (:p) OR c IN (:p)").toJdbc(Map.of("p", 700)))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(NamedParameterSql.TOO_MANY_BINDS);

    String scalars = String.join(" AND ", Collections.nCopies(2_001, "a = :a"));
    assertThatThrownBy(() -> parse(type, scalars).toJdbc())
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(NamedParameterSql.TOO_MANY_BINDS);
    String twoThousand = String.join(" AND ", Collections.nCopies(2_000, "a = :a"));
    assertThat(parse(type, twoThousand).toJdbc().bindSlots()).hasSize(2_000);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionOutsideASoleInListItemIsRefused(DatabaseType type) {
    for (String sql :
        List.of(
            "x IN (:ids, :b)",
            "x = :ids",
            "x IN ((:ids))",
            "x IN (:ids + 1)",
            "x IN (:ids) OR y = :ids")) {
      assertThatThrownBy(() -> parse(type, sql).toJdbc(Map.of("ids", 2)))
          .as(sql)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(NamedParameterSql.COLLECTION_NOT_SOLE_IN_LIST);
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionNameThatIsNotInTheSqlIsRefused(DatabaseType type) {
    NamedParameterSql parsed = parse(type, "x IN (:ids) AND y = ':zz' /* :zz */");

    for (String name : List.of("zz", "IDS", "1x", "")) {
      assertThatThrownBy(() -> parsed.toJdbc(Map.of(name, 2)))
          .as(name)
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(NamedParameterSql.UNKNOWN_COLLECTION);
    }
  }

  @Test
  void nullCollectionEntriesAndMapsAreRefused() {
    NamedParameterSql parsed = parse(DatabaseType.POSTGRESQL, "x IN (:ids)");
    Map<String, Integer> nullKey = new HashMap<>();
    nullKey.put(null, 2);
    Map<String, Integer> nullValue = new HashMap<>();
    nullValue.put("ids", null);

    assertThatThrownBy(() -> parsed.toJdbc(nullKey))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(NamedParameterSql.COLLECTION_ENTRY_REQUIRED);
    assertThatThrownBy(() -> parsed.toJdbc(nullValue))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(NamedParameterSql.COLLECTION_ENTRY_REQUIRED);
    assertThatThrownBy(() -> parsed.toJdbc(null))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("collectionSizes");
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aParseResultWithAnyFindingIsRefused(DatabaseType type) {
    for (String sql :
        List.of(
            "x = :a AND y = ?", "x = :1", "x = :" + "a".repeat(65), "x = 'open", "x = /* open")) {
      NamedParameterSql parsed = parse(type, sql);

      assertThatThrownBy(parsed::toJdbc)
          .as(sql)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(NamedParameterSql.HAS_FINDINGS);
      assertThatThrownBy(() -> parsed.toJdbc(Map.of("a", 2)))
          .as(sql)
          .isExactlyInstanceOf(IllegalStateException.class)
          .hasMessage(NamedParameterSql.HAS_FINDINGS);
    }
  }

  @Test
  void theJdbcResultIsImmutableAndCapped() {
    JdbcSql jdbc = parse(DatabaseType.MSSQL, "x IN (:ids)").toJdbc(Map.of("ids", 2));
    assertThatThrownBy(() -> jdbc.bindSlots().add(scalar("a")))
        .isInstanceOf(UnsupportedOperationException.class);

    List<BindSlot> source = new ArrayList<>(List.of(scalar("a")));
    JdbcSql copy = new JdbcSql("?", source);
    source.add(scalar("b"));
    assertThat(copy.bindSlots()).hasSize(1);

    List<BindSlot> tooMany = Collections.nCopies(2_001, scalar("a"));
    assertThatThrownBy(() -> new JdbcSql("?", tooMany))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(NamedParameterSql.TOO_MANY_BINDS);
  }

  @Test
  void bindSlotsCheckTheElementIndex() {
    ParameterName name = new ParameterName("a");

    assertThat(BindSlot.scalar(name).elementIndex()).isEqualTo(BindSlot.SCALAR);
    assertThat(BindSlot.element(name, 999).elementIndex()).isEqualTo(999);
    for (int index : new int[] {-2, 1_000}) {
      assertThatThrownBy(() -> new BindSlot(name, index))
          .isExactlyInstanceOf(IllegalArgumentException.class)
          .hasMessage(BindSlot.INVALID_ELEMENT_INDEX);
    }
    assertThatThrownBy(() -> BindSlot.element(name, -1))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(BindSlot.INVALID_ELEMENT_INDEX);
    assertThatThrownBy(() -> new BindSlot(null, 0))
        .isExactlyInstanceOf(NullPointerException.class)
        .hasMessage("name");
  }

  private static BindSlot scalar(String name) {
    return BindSlot.scalar(new ParameterName(name));
  }

  private static BindSlot element(String name, int index) {
    return BindSlot.element(new ParameterName(name), index);
  }
}
