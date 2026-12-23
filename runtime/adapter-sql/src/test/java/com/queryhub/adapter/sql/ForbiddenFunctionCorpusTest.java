package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlRejectionReason;
import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC14 (R10): DB 별 금지 함수는 어느 자리에서 어떤 철자로 불려도 FORBIDDEN_FUNCTION 이고, 부르지 않은 같은 이름의 열은 받는다.
 *
 * <p>{@link #ADR_036_LISTS} 는 ADR-036 의 목록을 이 시험이 따로 적어 둔 사본이다. 운영 상수({@link
 * ForbiddenFunctions#LISTS})와 같아야 한다: 한쪽만 고치면 이 시험이 실패한다.
 */
class ForbiddenFunctionCorpusTest {

  /** ADR-036 의 DB 별 금지 목록 (운영 코드와 따로 적은 사본). */
  private static final Map<DatabaseType, List<String>> ADR_036_LISTS =
      Map.of(
          DatabaseType.POSTGRESQL,
          List.of(
              "pg_read_file",
              "pg_read_binary_file",
              "pg_ls_*",
              "pg_stat_file",
              "pg_file_*",
              "lo_*",
              "set_config",
              "nextval",
              "setval",
              "dblink*",
              "pg_terminate_backend",
              "pg_cancel_backend",
              "pg_reload_conf",
              "pg_rotate_logfile",
              "pg_switch_wal",
              "pg_create_restore_point",
              "pg_promote",
              "pg_notify",
              "pg_logical_emit_message",
              "pg_advisory_*",
              "pg_try_advisory_*",
              "pg_stat_reset*",
              "pg_*replication_slot*",
              "pg_replication_origin_*",
              "pg_logical_slot_*",
              "pg_backup_*",
              "txid_current*",
              "pg_current_xact_id*",
              "pg_start_backup",
              "pg_stop_backup",
              "pg_switch_xlog",
              "pg_wal_replay_*",
              "pg_xlog_replay_*",
              "pg_sleep*",
              "query_to_xml*",
              "table_to_xml*",
              "cursor_to_xml*",
              "schema_to_xml*",
              "database_to_xml*",
              "ts_stat",
              "ts_rewrite",
              "crosstab*",
              "connectby",
              "xpath_table",
              "next value for"),
          DatabaseType.ORACLE,
          List.of("dbms_*", "utl_*", "httpuritype", "<sequence>.nextval", "next value for"),
          DatabaseType.MSSQL,
          List.of("openrowset", "openquery", "opendatasource", "xp_*", "next value for"),
          DatabaseType.MARIADB,
          List.of(
              "load_file",
              "sleep",
              "benchmark",
              "get_lock",
              "release_lock",
              "release_all_locks",
              "master_pos_wait",
              "master_gtid_wait",
              "nextval",
              "setval",
              "next value for"));

  /** 접두사 항목마다 실제 함수 이름의 보기. 접두사 그 자체에 글자를 붙인 이름도 함께 본다. */
  private static final Map<String, List<String>> PREFIX_EXAMPLES =
      Map.ofEntries(
          Map.entry("pg_ls_*", List.of("pg_ls_dir", "pg_ls_waldir")),
          Map.entry("pg_file_*", List.of("pg_file_write", "pg_file_unlink")),
          Map.entry(
              "lo_*",
              List.of(
                  "lo_import", "lo_export", "lo_create", "lo_unlink", "lo_put", "lo_from_bytea")),
          Map.entry("dblink*", List.of("dblink", "dblink_exec", "dblink_connect")),
          Map.entry(
              "pg_advisory_*",
              List.of("pg_advisory_lock", "pg_advisory_xact_lock", "pg_advisory_unlock_all")),
          Map.entry(
              "pg_try_advisory_*",
              List.of(
                  "pg_try_advisory_lock",
                  "pg_try_advisory_lock_shared",
                  "pg_try_advisory_xact_lock",
                  "pg_try_advisory_xact_lock_shared")),
          Map.entry(
              "pg_stat_reset*",
              List.of(
                  "pg_stat_reset", "pg_stat_reset_shared", "pg_stat_reset_single_table_counters")),
          Map.entry(
              "pg_*replication_slot*",
              List.of(
                  "pg_create_logical_replication_slot",
                  "pg_create_physical_replication_slot",
                  "pg_drop_replication_slot",
                  "pg_copy_logical_replication_slot",
                  "pg_replication_slot_advance")),
          Map.entry(
              "pg_replication_origin_*",
              List.of("pg_replication_origin_create", "pg_replication_origin_advance")),
          Map.entry(
              "pg_logical_slot_*",
              List.of("pg_logical_slot_get_changes", "pg_logical_slot_peek_changes")),
          Map.entry("pg_backup_*", List.of("pg_backup_start", "pg_backup_stop")),
          Map.entry("txid_current*", List.of("txid_current", "txid_current_if_assigned")),
          Map.entry(
              "pg_current_xact_id*",
              List.of("pg_current_xact_id", "pg_current_xact_id_if_assigned")),
          Map.entry("pg_wal_replay_*", List.of("pg_wal_replay_pause", "pg_wal_replay_resume")),
          Map.entry("pg_xlog_replay_*", List.of("pg_xlog_replay_pause", "pg_xlog_replay_resume")),
          Map.entry("pg_sleep*", List.of("pg_sleep", "pg_sleep_for", "pg_sleep_until")),
          Map.entry("query_to_xml*", List.of("query_to_xml", "query_to_xml_and_xmlschema")),
          Map.entry("table_to_xml*", List.of("table_to_xml", "table_to_xmlschema")),
          Map.entry("cursor_to_xml*", List.of("cursor_to_xml", "cursor_to_xmlschema")),
          Map.entry("schema_to_xml*", List.of("schema_to_xml", "schema_to_xml_and_xmlschema")),
          Map.entry("database_to_xml*", List.of("database_to_xml", "database_to_xmlschema")),
          Map.entry("crosstab*", List.of("crosstab", "crosstab2", "crosstab3", "crosstab4")),
          Map.entry("dbms_*", List.of("dbms_lock.sleep", "dbms_pipe.receive_message")),
          Map.entry("utl_*", List.of("utl_http.request", "utl_inaddr.get_host_name")),
          Map.entry("xp_*", List.of("xp_cmdshell", "xp_dirtree")));

  /** 스키마로 한정할 때 쓰는 이름. */
  private static final Map<DatabaseType, String> SCHEMA =
      Map.of(
          DatabaseType.POSTGRESQL, "pg_catalog",
          DatabaseType.ORACLE, "sys",
          DatabaseType.MSSQL, "master.dbo",
          DatabaseType.MARIADB, "mysql");

  /** 다섯 자리 (AC14): 선택 목록, WHERE, FROM, CTE 안, 중첩된 부분 질의 안. */
  private static List<String> positions(DatabaseType type, boolean call) {
    List<String> positions = new ArrayList<>();
    positions.add("SELECT %s AS v FROM t");
    positions.add("SELECT a FROM t WHERE %s IS NOT NULL");
    if (!call) {
      positions.add("SELECT * FROM (SELECT %s AS v FROM t) f");
    } else {
      switch (type) {
        case POSTGRESQL -> {
          positions.add("SELECT * FROM %s AS f");
          positions.add("SELECT * FROM t, LATERAL %s AS f");
        }
        case ORACLE -> positions.add("SELECT * FROM TABLE(%s) f");
        case MSSQL -> {
          positions.add("SELECT * FROM t CROSS APPLY %s AS f");
          positions.add("SELECT * FROM t OUTER APPLY %s AS f");
        }
        case MARIADB -> positions.add("SELECT * FROM (SELECT %s AS v) AS f");
      }
    }
    positions.add("WITH c AS (SELECT %s AS v FROM t) SELECT v FROM c");
    positions.add("SELECT a FROM t WHERE a IN (SELECT b FROM u WHERE b = (SELECT %s FROM t))");
    return positions;
  }

  /** 항목 하나를 부르는 식들: 소문자, 대문자, 스키마 한정, 따옴표 (함수일 때). */
  private static List<String> spellings(DatabaseType type, String entry) {
    if (entry.equals("next value for")) {
      return List.of("NEXT VALUE FOR s", "next value for s", "NEXT VALUE FOR app.s");
    }
    if (entry.equals("<sequence>.nextval")) {
      return List.of("s.NEXTVAL", "s.nextval", "app.s.NEXTVAL");
    }
    List<String> names = new ArrayList<>();
    if (entry.contains("*")) {
      // 모든 * 자리에 글자를 채운 이름도 본다 (접두사 항목이면 접두사 + probe).
      names.addAll(PREFIX_EXAMPLES.get(entry));
      names.add(entry.replace("*", "probe"));
    } else {
      names.add(entry);
    }
    List<String> calls = new ArrayList<>();
    for (String name : names) {
      calls.add(name + "(1)");
      calls.add(name.toUpperCase(Locale.ROOT) + "(1)");
      calls.add(SCHEMA.get(type) + "." + name + "(1)");
      calls.add(quoted(type, name) + "(1)");
    }
    return calls;
  }

  private static String quoted(DatabaseType type, String name) {
    StringBuilder quoted = new StringBuilder();
    for (String part : name.split("\\.")) {
      if (quoted.length() > 0) {
        quoted.append('.');
      }
      quoted.append(
          switch (type) {
            case POSTGRESQL -> '"' + part + '"';
            case ORACLE -> '"' + part.toUpperCase(Locale.ROOT) + '"';
            case MSSQL -> '[' + part + ']';
            case MARIADB -> '`' + part + '`';
          });
    }
    return quoted.toString();
  }

  static Stream<Arguments> entries() {
    return ADR_036_LISTS.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .flatMap(list -> list.getValue().stream().map(entry -> Arguments.of(list.getKey(), entry)));
  }

  @Test
  void theProductionListsEqualTheAdrCopy() {
    assertThat(ForbiddenFunctions.LISTS).isEqualTo(ADR_036_LISTS);
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("entries")
  void everyEntryIsRejectedInEveryPositionAndSpelling(DatabaseType type, String entry) {
    boolean call = !entry.equals("next value for") && !entry.equals("<sequence>.nextval");
    SoftAssertions softly = new SoftAssertions();
    int checked = 0;
    for (String spelling : spellings(type, entry)) {
      for (String position : positions(type, call)) {
        String sql = String.format(Locale.ROOT, position, spelling);
        softly
            .assertThat(INSPECTOR.inspect(type, sql))
            .as("%s: %s", type, sql)
            .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
        checked++;
      }
    }
    softly.assertAll();
    assertThat(checked).isGreaterThanOrEqualTo(3 * 5);
  }

  /**
   * 대표 함수 하나로, 그 밖의 자리(조인 조건, HAVING, GROUP BY, ORDER BY, CASE, 창 절, 함수 인자, 집합 연산, 중첩 WITH 등)도 본다.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("representatives")
  void aForbiddenCallIsFoundInEveryNestedPosition(DatabaseType type, String call) {
    List<String> positions =
        new ArrayList<>(
            List.of(
                "SELECT a FROM t JOIN u ON u.a = t.a AND %s IS NOT NULL",
                "SELECT a FROM t LEFT JOIN u ON %s IS NOT NULL",
                "SELECT a FROM t GROUP BY a HAVING %s IS NOT NULL",
                "SELECT a FROM t GROUP BY %s",
                "SELECT a FROM t ORDER BY %s",
                "SELECT CASE WHEN a = 1 THEN %s ELSE 0 END AS v FROM t",
                "SELECT CASE %s WHEN 1 THEN 1 END AS v FROM t",
                "SELECT row_number() OVER (PARTITION BY %s ORDER BY a) AS v FROM t",
                "SELECT row_number() OVER (ORDER BY %s) AS v FROM t",
                "SELECT %s OVER () AS v FROM t",
                "SELECT %s OVER (PARTITION BY a ORDER BY b) AS v FROM t",
                "SELECT coalesce(a, %s) AS v FROM t",
                "SELECT max(coalesce(a, %s)) AS v FROM t",
                "SELECT a FROM t UNION ALL SELECT %s FROM u",
                "SELECT a FROM t WHERE a IN (SELECT b FROM u UNION SELECT %s FROM v)",
                "WITH c AS (WITH d AS (SELECT %s AS v FROM t) SELECT v FROM d) SELECT v FROM c",
                "SELECT * FROM (WITH d AS (SELECT %s AS v FROM t) SELECT v FROM d) x",
                "SELECT (SELECT %s FROM t) AS v FROM u",
                "SELECT a FROM t WHERE EXISTS (SELECT 1 FROM u WHERE %s IS NOT NULL)",
                "SELECT * FROM (SELECT * FROM (SELECT %s AS v FROM t) x) y",
                "SELECT a FROM t WHERE a BETWEEN 1 AND %s",
                "SELECT a FROM t WHERE a IN (1, %s)",
                "SELECT a FROM t WHERE NOT (%s IS NULL)"));
    switch (type) {
      case POSTGRESQL -> {
        positions.add("SELECT * FROM t, LATERAL (SELECT %s AS v) l");
        positions.add("SELECT * FROM t CROSS JOIN LATERAL (SELECT %s AS v) l");
        positions.add("SELECT count(*) FILTER (WHERE %s IS NOT NULL) FROM t");
        positions.add("SELECT sum(a) OVER w FROM t WINDOW w AS (PARTITION BY %s)");
        positions.add("SELECT a FROM t LIMIT %s");
        positions.add("SELECT %s::text AS v FROM t");
      }
      case MSSQL -> {
        positions.add("SELECT * FROM t CROSS APPLY (SELECT %s AS v) x");
        positions.add("SELECT * FROM t OUTER APPLY (SELECT %s AS v) x");
        positions.add("SELECT TOP (%s) a FROM t");
      }
      case ORACLE -> {
        positions.add("SELECT a FROM t START WITH %s IS NOT NULL CONNECT BY PRIOR id = pid");
        positions.add("SELECT a FROM t CONNECT BY PRIOR id = pid AND %s IS NOT NULL");
      }
      case MARIADB -> positions.add("SELECT a FROM t LIMIT 1 OFFSET 0 UNION SELECT %s");
    }
    SoftAssertions softly = new SoftAssertions();
    for (String position : positions) {
      String sql = String.format(Locale.ROOT, position, call);
      softly
          .assertThat(INSPECTOR.inspect(type, sql))
          .as("%s: %s", type, sql)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
    }
    softly.assertAll();
  }

  static Stream<Arguments> representatives() {
    return Stream.of(
        Arguments.of(DatabaseType.POSTGRESQL, "pg_sleep(1)"),
        Arguments.of(DatabaseType.ORACLE, "DBMS_LOCK.SLEEP(1)"),
        Arguments.of(DatabaseType.MSSQL, "master.dbo.xp_cmdshell('dir')"),
        Arguments.of(DatabaseType.MARIADB, "SLEEP(1)"));
  }

  @Test
  void aColumnWithAForbiddenNameThatIsNotCalledIsAccepted() {
    Map<DatabaseType, String> uncalled =
        Map.of(
            DatabaseType.POSTGRESQL, "SELECT pg_sleep, nextval, t.set_config, lo_import FROM t",
            DatabaseType.ORACLE, "SELECT nextval, httpuritype, t.httpuritype FROM t",
            DatabaseType.MSSQL, "SELECT xp_cmdshell, openquery, t.openrowset FROM t",
            DatabaseType.MARIADB, "SELECT sleep, benchmark, t.load_file FROM t");
    uncalled.forEach(
        (type, sql) ->
            assertThat(INSPECTOR.inspect(type, sql))
                .as("%s: %s", type, sql)
                .isEqualTo(SqlInspection.accept(List.of())));
    assertThat(INSPECTOR.inspect(DatabaseType.MARIADB, "SELECT sleep FROM t").accepted()).isTrue();
  }

  /**
   * review A R10: 소문자가 ASCII 가 아니지만 대문자가 ASCII 인 글자 (ſ → S, ı → I). 이름의 한 부분은 소문자 꼴과 대문자를 거친 소문자 꼴
   * 가운데 하나가 맞으면 금지다.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("foldedNames")
  void aNameWhoseUppercaseIsAForbiddenNameIsRejected(DatabaseType type, String sql) {
    assertThat(INSPECTOR.inspect(type, sql))
        .as("%s: %s", type, sql)
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
  }

  static Stream<Arguments> foldedNames() {
    return Stream.of(
        Arguments.of(DatabaseType.MARIADB, "SELECT ſleep(5)"),
        Arguments.of(DatabaseType.MARIADB, "SELECT load_fıle('/etc/passwd')"),
        Arguments.of(DatabaseType.MARIADB, "SELECT a FROM t WHERE ſLEEP(1) = 0"),
        Arguments.of(DatabaseType.ORACLE, "SELECT dbmſ_lock.sleep(5) FROM dual"),
        Arguments.of(DatabaseType.ORACLE, "SELECT a FROM t WHERE dbmſ_random.value > 0"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_ſleep(1)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_try_advıſory_lock(1)"),
        Arguments.of(DatabaseType.MSSQL, "SELECT opendataſource('a', 'b')"));
  }

  @Test
  void foldingMatchesBothFormsOfAPart() {
    assertThat(ForbiddenFunctions.partMatches("sleep", "ſleep")).isTrue();
    assertThat(ForbiddenFunctions.partMatches("load_file", "load_fıle")).isTrue();
    assertThat(ForbiddenFunctions.partMatches("dbms_*", "dbmſ_lock")).isTrue();
    assertThat(ForbiddenFunctions.partMatches("sleep", "sleep")).isTrue();
    // Kelvin 기호(U+212A)는 대문자 꼴이 그대로이고 소문자 꼴이 k 다.
    assertThat(ForbiddenFunctions.partMatches("dblink*", "dblinK_exec")).isTrue();
    assertThat(ForbiddenFunctions.partMatches("sleep", "sleepy")).isFalse();
    assertThat(ForbiddenFunctions.partMatches("sleep", "ſleepy")).isFalse();
  }

  /**
   * review A R10 의 후속 결정: MariaDB 와 SQL Server 는 악센트를 가리지 않는 정렬 규칙으로 이름을 찾을 수 있다. 함수 이름의 어느 부분(스키마,
   * 패키지, 이름)에든 ASCII 밖의 글자가 있으면 어느 자리에서든 FORBIDDEN_FUNCTION 이다.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("nonAsciiNames")
  void aNonAsciiFunctionNameIsRejectedOnMariaDbAndSqlServer(DatabaseType type, String call) {
    SoftAssertions softly = new SoftAssertions();
    for (String position : positions(type, true)) {
      String sql = String.format(Locale.ROOT, position, call);
      softly
          .assertThat(INSPECTOR.inspect(type, sql))
          .as("%s: %s", type, sql)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
    }
    softly.assertAll();
  }

  static Stream<Arguments> nonAsciiNames() {
    return Stream.of(
        Arguments.of(DatabaseType.MARIADB, "slëep(5)"),
        Arguments.of(DatabaseType.MARIADB, "ßleep(5)"),
        Arguments.of(DatabaseType.MARIADB, "SLËEP(5)"),
        Arguments.of(DatabaseType.MARIADB, "`slëep`(5)"),
        Arguments.of(DatabaseType.MARIADB, "mysql.slëep(5)"),
        Arguments.of(DatabaseType.MARIADB, "mÿsql.sleep_x(5)"),
        Arguments.of(DatabaseType.MARIADB, "load_filé('/etc/passwd')"),
        Arguments.of(DatabaseType.MARIADB, "ｓｌｅｅｐ(5)"),
        Arguments.of(DatabaseType.MSSQL, "xp_cmdshëll('dir')"),
        Arguments.of(DatabaseType.MSSQL, "[xp_cmdshëll]('dir')"),
        Arguments.of(DatabaseType.MSSQL, "ẍp_cmdshell('dir')"),
        Arguments.of(DatabaseType.MSSQL, "master.dbö.f('dir')"),
        Arguments.of(DatabaseType.MSSQL, "openquëry(srv, 'SELECT 1')"),
        Arguments.of(DatabaseType.MSSQL, "dbo.größe(1)"));
  }

  @Test
  void theNonAsciiRuleLooksAtTheNameBeforeLowerCasingAndOnlyOnMariaDbAndSqlServer() {
    assertThat(ForbiddenFunctions.NON_ASCII_NAMES_FORBIDDEN)
        .containsExactlyInAnyOrder(DatabaseType.MARIADB, DatabaseType.MSSQL);
    // Kelvin 기호(U+212A)의 소문자 꼴은 ASCII k 다. 규칙은 소문자로 바꾸기 전의 이름을 본다.
    assertThat(ForbiddenFunctions.anyNonAscii(List.of("checK"))).isTrue();
    assertThat(ForbiddenFunctions.anyNonAscii(List.of("dbo", "check_1"))).isFalse();
    assertThat(ForbiddenFunctions.isForbiddenCall(DatabaseType.MARIADB, List.of("checK"))).isTrue();
    assertThat(ForbiddenFunctions.isForbiddenCall(DatabaseType.MSSQL, List.of("[dbö].[f]")))
        .isTrue();
    assertThat(ForbiddenFunctions.isForbiddenCall(DatabaseType.MSSQL, List.of("dbo", "f")))
        .isFalse();
    assertThat(ForbiddenFunctions.isForbiddenCall(DatabaseType.POSTGRESQL, List.of("checK")))
        .isFalse();
    assertThat(ForbiddenFunctions.isForbiddenCall(DatabaseType.ORACLE, List.of("café"))).isFalse();
  }

  /**
   * PostgreSQL 과 Oracle 은 R10 의 두 꼴만 본다: 목록에 없는 ASCII 밖의 이름은 받는다. MariaDB 와 SQL Server 에서도 부르지 않은 열
   * 이름은 받는다 (함수 이름만의 규칙). 받는 ASCII 이름의 호출도 그대로 받는다.
   */
  @Test
  void theNonAsciiRuleIsForCalledNamesOnMariaDbAndSqlServerOnly() {
    Map<DatabaseType, List<String>> accepted =
        Map.of(
            DatabaseType.POSTGRESQL, List.of("SELECT café(1)", "SELECT pg_slëep(1)"),
            DatabaseType.ORACLE, List.of("SELECT café(1) FROM dual"),
            DatabaseType.MARIADB,
                List.of("SELECT größe, café FROM t", "SELECT concat(a, b) FROM t"),
            DatabaseType.MSSQL, List.of("SELECT größe FROM t", "SELECT [dbo].[f](1)"));
    accepted.forEach(
        (type, sqls) ->
            sqls.forEach(
                sql ->
                    assertThat(INSPECTOR.inspect(type, sql))
                        .as("%s: %s", type, sql)
                        .isEqualTo(SqlInspection.accept(List.of()))));
  }

  /** review A R9: * 가 가운데에 있는 항목은 이름 부분 전체가 그 모양일 때만 맞는다. */
  @Test
  void anInfixWildcardMatchesWholeNamePartsOnly() {
    assertThat(
            ForbiddenFunctions.partMatches("pg_*replication_slot*", "pg_replication_slot_advance"))
        .isTrue();
    assertThat(ForbiddenFunctions.partMatches("pg_*replication_slot*", "pg_drop_replication_slot"))
        .isTrue();
    assertThat(ForbiddenFunctions.partMatches("pg_*replication_slot*", "my_replication_slot"))
        .isFalse();
    assertThat(ForbiddenFunctions.partMatches("pg_*replication_slot*", "pg_replication_slo"))
        .isFalse();
    assertThat(ForbiddenFunctions.partMatches("txid_current*", "txid_current")).isTrue();
    assertThat(ForbiddenFunctions.partMatches("txid_current*", "txid_curren")).isFalse();
  }

  /**
   * P2-04 cycle 4 F1: SQL 글을 인자로 받아 실행하는 PostgreSQL 함수 (ts_stat, ts_rewrite, 확장 tablefunc 의
   * crosstab·connectby, 확장 xml2 의 xpath_table). 파서용 글은 문자열 인자를 자리표로 바꾸므로 함수 자체를 막는다. 리뷰 A 의 입력과,
   * 그냥·{@code pg_catalog.} 한정·다른 식 안의 꼴.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("sqlTextRunners")
  void theFunctionsThatRunASqlTextArgumentAreRejected(String sql) {
    assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, sql))
        .as("%s", sql)
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
  }

  static Stream<String> sqlTextRunners() {
    return Stream.of(
        // 리뷰 A (cases-c3-misc)
        "SELECT * FROM ts_stat('SELECT pg_sleep(5)::text::tsvector')",
        "SELECT * FROM ts_stat('SELECT dblink_exec(''dbname=x'', ''DROP TABLE t'')::text::tsvector',"
            + " 'a')",
        "SELECT ts_rewrite('a'::tsquery, 'SELECT pg_terminate_backend(1)::text::tsquery,"
            + " ''b''::tsquery')",
        "SELECT pg_catalog.ts_stat('SELECT lo_export(1, ''/tmp/x'')::text::tsvector')",
        // 그냥, 한정, 다른 식 안
        "SELECT ts_stat('SELECT 1')",
        "SELECT word FROM pg_catalog.ts_stat('SELECT v FROM t') WHERE nentry > 1",
        "SELECT length(ts_stat('SELECT 1')::text) FROM t",
        "SELECT a FROM t WHERE a IN (SELECT word FROM ts_stat('SELECT v FROM t'))",
        "SELECT ts_rewrite(to_tsquery('a'), 'SELECT q, s FROM aliases')",
        "SELECT pg_catalog.ts_rewrite(to_tsquery('a'), 'SELECT q, s FROM aliases')",
        "SELECT COALESCE(NULL, ts_rewrite(to_tsquery('a'), 'SELECT 1')) FROM t",
        "SELECT CASE WHEN a > 0 THEN TS_REWRITE(q, 'SELECT 1') END FROM t",
        "SELECT * FROM crosstab('SELECT a, b, c FROM t') AS ct(a int, b int)",
        "SELECT * FROM public.crosstab3('SELECT a, b, c FROM t')",
        "SELECT * FROM connectby('t', 'a', 'b', '1', 0) AS c(a int, b int, l int)",
        "SELECT * FROM xpath_table('k', 'd', 't', '/a', 'true') AS x(k int, a text)");
  }

  /** cycle 4 F1 의 새 항목 곁의 읽기 전용 글 검색 함수는 받는다. */
  @Test
  void readOnlyTextSearchFunctionsNextToTheNewEntriesAreAccepted() {
    for (String sql :
        List.of(
            "SELECT ts_headline('a b', to_tsquery('a'))",
            "SELECT ts_rank(to_tsvector('a'), to_tsquery('a'))",
            "SELECT ts_debug('a b')",
            "SELECT plainto_tsquery('a b')",
            "SELECT ts_stat FROM t",
            "SELECT tsvector_to_array(to_tsvector('a b'))")) {
      assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, sql))
          .as("%s", sql)
          .isEqualTo(SqlInspection.accept(List.of()));
    }
  }

  /** review A R9 의 새 항목 곁의 읽기 전용 이름은 받는다 (뷰·통계 함수). */
  @Test
  void readOnlyNamesNextToTheNewPostgreSqlEntriesAreAccepted() {
    for (String sql :
        List.of(
            "SELECT slot_name FROM pg_replication_slots",
            "SELECT * FROM pg_stat_activity",
            "SELECT pg_stat_get_numscans(1)",
            "SELECT pg_current_snapshot()",
            "SELECT pg_advisory FROM t",
            "SELECT pg_is_in_backup()",
            "SELECT pg_is_in_recovery()",
            "SELECT pg_is_wal_replay_paused()",
            "SELECT pg_get_wal_replay_pause_state()",
            "SELECT pg_last_wal_replay_lsn()")) {
      assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, sql))
          .as("%s", sql)
          .isEqualTo(SqlInspection.accept(List.of()));
    }
  }
}
