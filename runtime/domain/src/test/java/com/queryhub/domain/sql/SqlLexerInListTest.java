package com.queryhub.domain.sql;

import static com.queryhub.domain.sql.SqlLexTestSupport.names;
import static com.queryhub.domain.sql.SqlLexTestSupport.parse;
import static com.queryhub.domain.sql.SqlLexTestSupport.soleFlags;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-03 AC7 (F6, 사람의 결정 R3): 주석과 공백을 빼고 {@code IN (} 바로 뒤, {@code )} 바로 앞에 혼자 있는 매개변수만 IN 목록의 유일한
 * 항목이다.
 */
class SqlLexerInListTest {

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void aParameterAloneInAnInListIsTheSoleItem(DatabaseType type) {
    for (String sql :
        List.of(
            "SELECT * FROM t WHERE x IN (:ids)",
            "SELECT * FROM t WHERE x NOT IN ( :ids )",
            "SELECT * FROM t WHERE x in (/*c*/:ids)",
            "SELECT * FROM t WHERE x In(:ids)",
            "SELECT * FROM t WHERE x IN (\n  :ids /* last */\n) AND y = 1",
            "SELECT * FROM t WHERE x IN ( -- note\n :ids -- note\n)")) {
      NamedParameterSql parsed = parse(type, sql);

      assertThat(names(parsed)).as("%s %s", type, sql).containsExactly("ids");
      assertThat(soleFlags(parsed)).as("%s %s", type, sql).containsExactly(true);
      assertThat(parsed.findings()).as("%s %s", type, sql).isEmpty();
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void otherPositionsAreNotTheSoleItem(DatabaseType type) {
    for (String sql :
        List.of(
            "SELECT * FROM t WHERE x IN (:a, :b)",
            "SELECT * FROM t WHERE x IN ((:a))",
            "SELECT * FROM t WHERE x IN (:a + 1)",
            "SELECT * FROM t WHERE x = :a",
            "SELECT * FROM t WHERE MAIN(:a)",
            "SELECT * FROM t WHERE x IN (1, :a)",
            "SELECT * FROM t WHERE x IN (:a::int)",
            "SELECT * FROM t WHERE x IN (:a",
            "SELECT * FROM t WHERE x INTO (:a)",
            "SELECT * FROM t WHERE x IN ('a', :a)",
            "SELECT * FROM t WHERE x \"IN\" (:a)",
            "SELECT * FROM t WHERE x IN 'b' (:a)")) {
      NamedParameterSql parsed = parse(type, sql);

      assertThat(soleFlags(parsed)).as("%s %s", type, sql).isNotEmpty().containsOnly(false);
    }
  }

  @ParameterizedTest
  @EnumSource(DatabaseType.class)
  void eachOccurrenceIsJudgedOnItsOwn(DatabaseType type) {
    NamedParameterSql parsed =
        parse(
            type,
            "SELECT * FROM t WHERE a IN (:ids) AND b = :b AND c NOT IN (:ids) OR d IN (:e, :f)");

    assertThat(names(parsed)).containsExactly("ids", "b", "ids", "e", "f");
    assertThat(soleFlags(parsed)).containsExactly(true, false, true, false, false);
  }
}
