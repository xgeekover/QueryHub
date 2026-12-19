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

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void scalarsBecomeOneQuestionMarkPerOccurrence(DatabaseType type) {
    JdbcSql jdbc = parse(type, "WHERE a = :a AND b = :b AND c = :a").toJdbc();

    assertThat(jdbc.sql()).isEqualTo("WHERE a = ? AND b = ? AND c = ?");
    assertThat(jdbc.bindSlots())
        .containsExactly(scalar("a"), scalar("b"), scalar("a"))
        .noneMatch(BindSlot::isCollectionElement);
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aCollectionExpandsToOneQuestionMarkPerElement(DatabaseType type) {
    JdbcSql jdbc = parse(type, "x IN (:ids) AND y = :y").toJdbc(Map.of("ids", 3));

    assertThat(jdbc.sql()).isEqualTo("x IN (?, ?, ?) AND y = ?");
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

    assertThat(jdbc.sql()).isEqualTo("a IN (?, ?) OR b NOT IN ( /* c */ ?, ? ) OR c IN (?)");
    assertThat(jdbc.bindSlots())
        .containsExactly(
            element("ids", 0),
            element("ids", 1),
            element("ids", 0),
            element("ids", 1),
            element("one", 0));
  }

  @Test
  void literalsCommentsAndCastsAreCopiedUnchanged() {
    String sql =
        "SELECT ':x', \"a:b\", a::int, $$ :d $$ /* :c */ FROM t -- :e\nWHERE b = :b AND c IN (:c)";
    JdbcSql jdbc = parse(DatabaseType.POSTGRESQL, sql).toJdbc(Map.of("c", 2));

    assertThat(jdbc.sql())
        .isEqualTo(
            "SELECT ':x', \"a:b\", a::int, $$ :d $$ /* :c */ FROM t -- :e\nWHERE b = ? AND c IN (?, ?)");
    assertThat(jdbc.bindSlots()).containsExactly(scalar("b"), element("c", 0), element("c", 1));

    assertThat(parse(DatabaseType.MARIADB, "SELECT `a:b`, 'it\\'s :x' # :y\n, :z").toJdbc().sql())
        .isEqualTo("SELECT `a:b`, 'it\\'s :x' # :y\n, ?");
    assertThat(parse(DatabaseType.ORACLE, "SELECT q'[ :x ]' FROM t WHERE a = :a").toJdbc().sql())
        .isEqualTo("SELECT q'[ :x ]' FROM t WHERE a = ?");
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
    assertThat(jdbc.sql()).startsWith("a IN (?, ?, ").endsWith(", ?)");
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
