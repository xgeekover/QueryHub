package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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
              "heap_force_*",
              "pg_truncate_visibility_map",
              "pg_stat_statements_reset",
              "pg_background_*",
              "brin_summarize_*",
              "brin_desummarize_range",
              "gin_clean_pending_list",
              "pg_import_system_collations",
              "pg_read_file_old",
              "pg_rotate_logfile_old",
              "pg_log_*",
              "pg_logdir_ls",
              "pg_hba_file_rules",
              "pg_ident_file_mappings",
              "pg_show_all_file_settings",
              "pg_export_snapshot",
              "pg_nextoid",
              "pg_stop_making_pinned_objects",
              "pg_extension_config_dump",
              "binary_upgrade_*",
              "loread",
              "lowrite",
              "setseed",
              "set_limit",
              "autoprewarm_*",
              "postgres_fdw_disconnect*",
              "bt_index_parent_check",
              "run_command_on_*",
              "query_export_to_s3",
              "next value for"),
          DatabaseType.ORACLE,
          List.of(
              "dbms_*",
              "utl_*",
              "httpuritype",
              "olap_table",
              "urifactory",
              "bfilename",
              "olap_condition",
              "olap_expression",
              "ftpuritype",
              "<sequence>.nextval",
              "next value for"),
          DatabaseType.MSSQL,
          List.of(
              "openrowset",
              "openquery",
              "opendatasource",
              "xp_*",
              "fn_get_audit_file",
              "fn_xe_file_target_read_file",
              "fn_trace_gettable",
              "next value for"),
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
              "spider_*",
              "mroonga_command",
              "wsrep_sync_wait_upto_gtid",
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
          Map.entry("heap_force_*", List.of("heap_force_kill", "heap_force_freeze")),
          Map.entry(
              "pg_background_*",
              List.of("pg_background_launch", "pg_background_result", "pg_background_detach")),
          Map.entry(
              "brin_summarize_*", List.of("brin_summarize_new_values", "brin_summarize_range")),
          Map.entry(
              "pg_log_*", List.of("pg_log_standby_snapshot", "pg_log_backend_memory_contexts")),
          Map.entry(
              "binary_upgrade_*",
              List.of("binary_upgrade_set_missing_value", "binary_upgrade_create_empty_extension")),
          Map.entry("autoprewarm_*", List.of("autoprewarm_dump_now", "autoprewarm_start_worker")),
          Map.entry(
              "postgres_fdw_disconnect*",
              List.of("postgres_fdw_disconnect", "postgres_fdw_disconnect_all")),
          Map.entry(
              "run_command_on_*",
              List.of(
                  "run_command_on_workers",
                  "run_command_on_shards",
                  "run_command_on_placements",
                  "run_command_on_all_nodes")),
          Map.entry(
              "spider_*",
              List.of(
                  "spider_direct_sql",
                  "spider_bg_direct_sql",
                  "spider_copy_tables",
                  "spider_ping_table",
                  "spider_flush_table_mon_cache")),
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
            DatabaseType.POSTGRESQL, "SELECT pg_sleep, nextval, set_config, lo_import FROM t",
            DatabaseType.ORACLE, "SELECT nextval, httpuritype, t.httpuritype FROM t",
            DatabaseType.MSSQL, "SELECT xp_cmdshell, [openquery], t.[openrowset] FROM t",
            DatabaseType.MARIADB, "SELECT sleep, benchmark, t.load_file FROM t");
    uncalled.forEach(
        (type, sql) ->
            assertThat(INSPECTOR.inspect(type, sql))
                .as("%s: %s", type, sql)
                .isEqualTo(SqlInspection.accept(List.of(), sql)));
    assertThat(INSPECTOR.inspect(DatabaseType.MARIADB, "SELECT sleep FROM t").accepted()).isTrue();
  }

  /**
   * P2-05 AC18 (review A R1): PostgreSQL 은 {@code x.f} 와 {@code (식).f} 를 {@code f(x)} 로 읽는다. {@code
   * %s} 는 점 뒤의 이름이다. JSqlParser 5.4 가 읽는 모양들이고, 서버가 구문 오류로 거부하는 모양({@code f(x).g}, {@code '1'.f}
   * 등)도 파서가 받으면 거부한다.
   */
  private static final List<String> COLUMN_NOTATIONS =
      List.of(
          // 한정한 열
          "x.%s",
          "x . %s",
          "x/**/./**/%s",
          "s.x.%s",
          "d.s.x.%s",
          "\"x\".\"%s\"",
          "x.%s[1]",
          "x.%s::text",
          // 괄호 뒤의 필드
          "(x).%s",
          "((x)) . \"%s\"",
          "(x.comp).%s",
          "(x).a.%s",
          "(x).%s.a",
          "(x).a.%s.b",
          "((x).%s).a",
          "(x.%s).a",
          "(x).%s[1]",
          "(x).%s::text",
          "(x)[1].%s",
          "(x[1]).%s",
          // 첨자 뒤의 필드
          "x[1].%s",
          "x.a[1].%s",
          "x.a[1].b.%s",
          "x.%s[1].a",
          // 식
          "(ARRAY[a, b])[1].%s",
          "(SELECT 1).%s",
          "(VALUES (1)).%s",
          "(ROW(1, 2)).%s",
          "(CAST(a AS text)).%s",
          "('SELECT 1'::text).%s",
          "(1.0::float8).%s",
          "('1').%s",
          "(NULL).%s",
          "(CURRENT_USER).%s",
          "(CASE WHEN a THEN b END).%s",
          "(a || b).%s",
          "(j->>'k').%s",
          "(a COLLATE \"C\").%s",
          "(a AT TIME ZONE 'UTC').%s",
          "(concat('1')).%s",
          "(s.f(x)).a.%s",
          // 매개변수
          "(:p).%s",
          "(:p::text).%s",
          ":p.%s",
          ":p.%s.a",
          ":p.a.%s",
          ":p.\"%s\"",
          ":p.%s[1]",
          // 서버의 문법에 없는 모양 (파서는 받는다)
          "concat('1').%s",
          "concat('1').a.%s",
          "concat('1').%s.a",
          "'1'.%s",
          "ARRAY[1, 2].%s",
          "CAST(a AS text).%s",
          "CASE WHEN a THEN b END.%s");

  /** 식이 설 수 있는 자리 (P2-05 AC18). {@code %s} 는 {@link #COLUMN_NOTATIONS} 의 식이다. */
  private static final List<String> EXPRESSION_POSITIONS =
      List.of(
          "SELECT %s FROM t x",
          "SELECT DISTINCT a, %s AS v FROM t x",
          "SELECT DISTINCT ON (%s) a FROM t x",
          "SELECT -%s, a + %s, a || %s FROM t x",
          "SELECT ARRAY[a, %s], ROW(1, %s), (1, %s) FROM t x",
          "SELECT a[%s] FROM t x",
          "SELECT CASE WHEN a = 1 THEN %s ELSE 0 END FROM t x",
          "SELECT CASE %s WHEN 1 THEN 1 END FROM t x",
          "SELECT CAST(%s AS text) FROM t x",
          "SELECT j -> %s, j ->> %s FROM t x",
          "SELECT f(a, g(%s)) FROM t x",
          "SELECT f(a => %s) FROM t x",
          "SELECT coalesce(a, %s), nullif(%s, 1) FROM t x",
          "SELECT array_agg(a ORDER BY %s) FROM t x",
          "SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY %s) FROM t x",
          "SELECT count(*) FILTER (WHERE %s IS NULL) FROM t x",
          "SELECT sum(%s) OVER (PARTITION BY a ORDER BY b) FROM t x",
          "SELECT sum(a) OVER (PARTITION BY %s) FROM t x",
          "SELECT sum(a) OVER (ORDER BY %s ROWS BETWEEN 1 PRECEDING AND CURRENT ROW) FROM t x",
          "SELECT sum(a) OVER (ORDER BY a ROWS BETWEEN %s PRECEDING AND CURRENT ROW) FROM t x",
          "SELECT sum(a) OVER w FROM t x WINDOW w AS (PARTITION BY a ORDER BY %s)",
          "SELECT extract(year FROM %s), trim(BOTH 'a' FROM %s) FROM t x",
          "SELECT substring(%s FROM 1 FOR 2), position(%s IN 'a') FROM t x",
          "SELECT json_object('a' VALUE %s), json_array(%s), json_objectagg('a' : %s) FROM t x",
          "SELECT json_arrayagg(a ORDER BY %s) FROM t x",
          "SELECT xmlforest(%s AS a), xmlelement(name a, %s) FROM t x",
          "SELECT a AT TIME ZONE %s FROM t x",
          "SELECT (SELECT %s) FROM t x",
          "SELECT a FROM t x WHERE %s IS NOT NULL",
          "SELECT a FROM t x WHERE a = %s OR NOT (b > %s)",
          "SELECT a FROM t x WHERE a BETWEEN 1 AND %s",
          "SELECT a FROM t x WHERE a IN (1, %s)",
          "SELECT a FROM t x WHERE a LIKE %s",
          "SELECT a FROM t x WHERE a = ANY (%s)",
          "SELECT a FROM t x WHERE EXISTS (SELECT 1 WHERE %s IS NULL)",
          "SELECT a FROM t x JOIN u ON u.a = %s",
          "SELECT a FROM t x LEFT JOIN u ON %s IS NULL",
          "SELECT a FROM t x GROUP BY %s",
          "SELECT a FROM t x GROUP BY ROLLUP (a, %s)",
          "SELECT a FROM t x GROUP BY GROUPING SETS ((%s), ())",
          "SELECT a FROM t x GROUP BY a HAVING max(%s) IS NULL",
          "SELECT a FROM t x ORDER BY a, %s DESC NULLS LAST",
          "SELECT a FROM t x LIMIT %s",
          "SELECT a FROM t x LIMIT 1 OFFSET %s",
          "SELECT * FROM f(%s) y",
          "SELECT * FROM t x, LATERAL f(%s) WITH ORDINALITY y",
          "SELECT * FROM t x, LATERAL (SELECT %s AS v) y",
          "SELECT * FROM t x CROSS JOIN LATERAL (VALUES (1, %s)) y",
          "SELECT * FROM (SELECT %s AS v FROM t x) y",
          "WITH c AS (SELECT %s AS v FROM t x) SELECT * FROM c",
          "WITH RECURSIVE x AS (SELECT 1 AS a UNION ALL SELECT %s FROM x) SELECT * FROM x",
          "SELECT 1 UNION ALL SELECT %s FROM t x",
          "SELECT %s FROM t x EXCEPT SELECT 1",
          "(SELECT %s FROM t x) ORDER BY 1");

  /**
   * P2-05 AC18: 모든 모양과 자리의 짝에서, 목록에 없는 이름({@code price})으로 받는 SQL 은 목록의 이름({@code pg_sleep})이면
   * FORBIDDEN_FUNCTION 이다. 목록에 없는 이름도 파서가 읽지 못하는 짝은 세지 않는다. 그런 짝은 몇 되지 않는다.
   */
  @Test
  void everyColumnNotationOfAForbiddenFunctionIsRejectedInEveryPosition() {
    SoftAssertions softly = new SoftAssertions();
    List<String> unreadable = new ArrayList<>();
    int checked = 0;
    for (String notation : COLUMN_NOTATIONS) {
      for (String position : EXPRESSION_POSITIONS) {
        String neutral = position.replace("%s", notation.replace("%s", "price"));
        if (!reachesTheFunctionRules(neutral, notation)) {
          unreadable.add(neutral);
          continue;
        }
        checked++;
        String forbidden = position.replace("%s", notation.replace("%s", "pg_sleep"));
        softly
            .assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, forbidden))
            .as(forbidden)
            .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
      }
    }
    softly.assertAll();
    int all = COLUMN_NOTATIONS.size() * EXPRESSION_POSITIONS.size();
    assertThat(checked).as("확인한 짝. 읽지 못한 짝: %s", unreadable).isGreaterThan(all * 9 / 10);
    for (String notation : COLUMN_NOTATIONS) {
      assertThat(
              reachesTheFunctionRules(
                  "SELECT " + notation.replace("%s", "price") + " FROM t x", notation))
          .as("선택 목록에서는 모든 모양을 읽는다: %s", notation)
          .isTrue();
    }
  }

  /**
   * 파서가 읽어 함수 규칙까지 가는 글인지. 매개변수 바로 뒤의 점({@code :p.price})은 P2-07a 부터 모든 규칙의 뒤에서 LEXICAL_ERROR 다
   * (렉서와 파서가 매개변수를 다르게 읽는다). 금지된 이름이면 그 전에 FORBIDDEN_FUNCTION 이다.
   */
  private static boolean reachesTheFunctionRules(String neutral, String notation) {
    SqlInspection inspection = INSPECTOR.inspect(DatabaseType.POSTGRESQL, neutral);
    return inspection.accepted()
        || (notation.startsWith(":p.")
            && inspection.reason().equals(Optional.of(SqlRejectionReason.LEXICAL_ERROR)));
  }

  /** P2-05 AC18: 목록의 모든 항목이 두 열 표기에서도, 호출과 같은 철자(대문자, 따옴표, 대소문자의 두 꼴)로 막힌다. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("postgreSqlNames")
  void everyPostgreSqlEntryIsRejectedInColumnNotation(String name) {
    SoftAssertions softly = new SoftAssertions();
    for (String spelling :
        List.of(
            name,
            name.toUpperCase(Locale.ROOT),
            '"' + name + '"',
            name.replace('s', 'ſ').replace('i', 'ı'))) {
      for (String sql :
          List.of(
              "SELECT x." + spelling + " FROM concat('1') x",
              "SELECT (concat('1'))." + spelling,
              "SELECT (x)." + spelling + ".a FROM concat('1') x",
              "SELECT :p." + spelling)) {
        softly
            .assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, sql))
            .as(sql)
            .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
      }
    }
    softly.assertAll();
  }

  static Stream<String> postgreSqlNames() {
    return ADR_036_LISTS.get(DatabaseType.POSTGRESQL).stream()
        .filter(entry -> !entry.equals("next value for"))
        .flatMap(
            entry ->
                entry.contains("*")
                    ? Stream.concat(
                        PREFIX_EXAMPLES.get(entry).stream(), Stream.of(entry.replace("*", "probe")))
                    : Stream.of(entry));
  }

  /**
   * P2-05 AC18: 열 표기의 이웃은 받는다. 한정하지 않은 이름은 서버가 호출로 읽지 않는다. 표·스키마·형식·정렬 규칙·별칭의 이름과, {@code
   * x.f.a}·{@code x.f.*} 의 가운데 이름(서버는 스키마.표로만 읽는다)도 호출이 아니다. 다른 DB 에서는 한정한 열도 받는다. ADR-036 이 잘못된
   * 거부를 피하는 길로 적은 두 글({@code COLLATE lo_order}, 열 목록 없는 CTE {@code sleep})도 여기서 고정한다.
   */
  @Test
  void theNeighboursOfColumnNotationAreAccepted() {
    Map<DatabaseType, List<String>> accepted =
        Map.of(
            DatabaseType.POSTGRESQL,
            List.of(
                "SELECT nextval FROM t",
                "SELECT nextval, (nextval), nextval[1], nextval::text FROM t ORDER BY nextval",
                "SELECT t.price, public.t.price, \"t\".\"price\" FROM public.t",
                "SELECT (t.comp).price, (t).comp.price, (t.a[1]).price, t.a[1].price FROM t",
                "SELECT (nextval).price FROM t",
                "SELECT t.sleep, t.nextvalue, t.my_nextval, (t.comp).set_configs FROM t",
                "SELECT :nextval, (:p).price",
                "SELECT lo_t.a, lo_t.* FROM lo_t",
                "SELECT app.lo_t.a, app.lo_t.* FROM app.lo_t",
                "SELECT a FROM t JOIN app.dblink_log USING (nextval)",
                "SELECT a::app.lo_kind FROM t",
                "SELECT x.a AS nextval FROM t AS x(nextval)",
                "SELECT a COLLATE lo_order FROM t",
                "WITH nextval AS (SELECT 1 AS a) SELECT nextval.a FROM nextval"),
            DatabaseType.ORACLE,
            List.of("SELECT t.httpuritype, (t.o).bfilename FROM t"),
            DatabaseType.MSSQL,
            List.of("SELECT t.[openquery], t.xp_total FROM t"),
            DatabaseType.MARIADB,
            List.of(
                "SELECT t.sleep, t.nextval, t.spider_id FROM t",
                "WITH sleep AS (SELECT b AS a FROM t) SELECT a FROM sleep"));
    accepted.forEach(
        (type, sqls) ->
            sqls.forEach(
                sql ->
                    assertThat(INSPECTOR.inspect(type, sql))
                        .as("%s: %s", type, sql)
                        .matches(SqlInspection::accepted)));
  }

  /**
   * P2-05 AC18 의 알려진 잘못된 거부 (Queen 의 결정 D-P205-3): PostgreSQL 에서 목록에 맞는 이름의 진짜 열을 한정해서 쓰면 거부한다. 열인지
   * 호출인지는 서버의 카탈로그만 안다. 한정하지 않거나 부분 질의에서 이름을 바꾸면 받는다.
   */
  @Test
  void aRealColumnWithAListedNameIsRejectedWhenItIsQualified() {
    for (String sql :
        List.of(
            "SELECT t.nextval FROM t",
            "SELECT t.set_config FROM t",
            "SELECT heap_force_kill, t.brin_summarize_range FROM t",
            "SELECT setseed, t.set_limit FROM t",
            "SELECT l.lo_orderkey FROM lineorder l",
            "SELECT o.a FROM orders o JOIN lineorder l ON l.lo_orderkey = o.a",
            "SELECT (t.comp).nextval FROM t",
            "SELECT a COLLATE app.lo_order FROM t")) {
      assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, sql))
          .as(sql)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
    }
    for (String sql :
        List.of(
            "SELECT lo_orderkey FROM lineorder l",
            "SELECT l.k FROM (SELECT lo_orderkey AS k FROM lineorder) l",
            "SELECT l.k FROM lineorder AS l(k)")) {
      assertThat(INSPECTOR.inspect(DatabaseType.POSTGRESQL, sql))
          .as(sql)
          .isEqualTo(SqlInspection.accept(List.of(), sql));
    }
  }

  /**
   * P2-05 cycle 2: JSqlParser 가 문장 객체에서 빠뜨리는 호출. {@code OVER}, {@code FILTER}, {@code WITHIN GROUP}
   * 이 붙은 함수의 속성과 이름 붙은 인자는 문장 객체에 없다. 목록에 없는 이름이면 받는 SQL 이 목록의 호출을 담으면 토큰에서 찾아 거부한다. MSSQL 의 대조는
   * T-SQL 에 있는 모양만 받는다. 나머지는 NOT_SELECT 이고, 호출이 있으면 그 이유가 먼저다 (P2-05 cycle 3).
   */
  @Test
  void aForbiddenCallThatTheParserDropsFromItsTreeIsRejected() {
    Map<DatabaseType, String> calls =
        Map.of(
            DatabaseType.POSTGRESQL, "pg_catalog . \"pg_sleep\" (1)",
            DatabaseType.ORACLE, "sys.DBMS_LOCK.sleep(1)",
            DatabaseType.MSSQL, "[master]..[xp_cmdshell]('dir')",
            DatabaseType.MARIADB, "SLEEP/**/(1)");
    SoftAssertions softly = new SoftAssertions();
    calls.forEach(
        (type, call) -> {
          for (String sql :
              List.of(
                  "SELECT f(1).g(%s) OVER () FROM t",
                  "SELECT f(1).g(%s) FILTER (WHERE a = 1) FROM t",
                  "SELECT f(1).g(%s) WITHIN GROUP (ORDER BY a) FROM t",
                  "SELECT f(1).%s OVER () FROM t",
                  "SELECT substring(%s FROM 1 FOR 2) OVER () FROM t",
                  "SELECT overlay('a' PLACING %s FROM 1) FILTER (WHERE a = 1) FROM t",
                  "SELECT a FROM t WHERE a = (SELECT position(%s IN b) OVER () FROM u)")) {
            // FILTER 는 T-SQL 에 없다. 파서가 버리는 이름 붙은 인자는 문장 객체에 없으므로 모양의 규칙이 보지 못한다.
            boolean inDialect = type != DatabaseType.MSSQL || !sql.contains("FILTER");
            softly
                .assertThat(INSPECTOR.inspect(type, sql.replace("%s", "price(1)")))
                .as("대조 %s: %s", type, sql)
                .isEqualTo(
                    inDialect
                        ? SqlInspection.accept(List.of(), sql.replace("%s", "price(1)"))
                        : SqlInspection.reject(SqlRejectionReason.NOT_SELECT));
            softly
                .assertThat(INSPECTOR.inspect(type, sql.replace("%s", call)))
                .as("%s: %s", type, sql)
                .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
          }
          // 대가: 목록의 이름을 열 목록이 있는 CTE 이름으로 쓰면 거부한다. ASCII 밖의 이름은 받는다.
          String name = type == DatabaseType.ORACLE ? "utl_rows" : call.replaceAll("\\W*\\(.*", "");
          name = name.replaceAll(".*\\W", "");
          softly
              .assertThat(
                  INSPECTOR.inspect(
                      type, "WITH " + name + "(a) AS (SELECT b FROM t) SELECT a FROM " + name))
              .as("%s: %s", type, name)
              .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
          softly
              .assertThat(
                  INSPECTOR.inspect(type, "WITH 통계(a) AS (SELECT b FROM t) SELECT a FROM 통계"))
              .as("%s: 통계", type)
              .isEqualTo(
                  SqlInspection.accept(
                      List.of(), "WITH 통계(a) AS (SELECT b FROM t) SELECT a FROM 통계"));
        });
    softly.assertAll();
  }

  /**
   * P2-05 AC23 (review A2-R4): 파서가 문장 객체에서 빠뜨리는 시퀀스의 다음 값도 토큰에서 찾는다. 파서의 {@code NEXTVAL} 토큰 가운데
   * {@code FOR} 로 끝나는 것은 네 DB 에서, 점으로 이은 {@code s.nextval} 은 Oracle 에서 거부한다. 홀로 선 이름 {@code
   * nextval} 은 받는다.
   */
  @Test
  void aSequenceValueThatTheParserDropsFromItsTreeIsRejected() {
    SoftAssertions softly = new SoftAssertions();
    for (DatabaseType type : DatabaseType.values()) {
      for (String next : List.of("NEXT VALUE FOR s", "next  value  for s", "NEXTVAL FOR s")) {
        for (String sql :
            List.of(
                "SELECT %s",
                "SELECT f(1).g(%s) OVER () FROM t",
                "SELECT substring('a' FROM %s) OVER () FROM t",
                "SELECT a FROM t WHERE a = (SELECT f(1).g(%s) OVER () FROM u)")) {
          softly
              .assertThat(INSPECTOR.inspect(type, sql.replace("%s", next)))
              .as("%s: %s, %s", type, sql, next)
              .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
        }
      }
      softly
          .assertThat(INSPECTOR.inspect(type, "SELECT nextval, a AS nextval FROM t nextval"))
          .as("%s: 이름 nextval", type)
          .isEqualTo(
              SqlInspection.accept(List.of(), "SELECT nextval, a AS nextval FROM t nextval"));
    }
    for (String sql :
        List.of(
            "SELECT f(1).g(s.nextval) OVER () FROM dual",
            "SELECT f(1).g(app . s . \"NEXTVAL\") OVER () FROM dual",
            "SELECT f(1).nextval OVER () FROM dual",
            "SELECT s.nextval FOR FROM dual",
            "SELECT a FROM app.nextval")) {
      softly
          .assertThat(INSPECTOR.inspect(DatabaseType.ORACLE, sql))
          .as("ORACLE: %s", sql)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
    }
    softly
        .assertThat(INSPECTOR.inspect(DatabaseType.ORACLE, "SELECT nextval.a FROM app.t nextval"))
        .as("ORACLE: 마지막 부분이 아닌 이름")
        .isEqualTo(SqlInspection.accept(List.of(), "SELECT nextval.a FROM app.t nextval"));
    softly.assertAll();
  }

  /**
   * P2-05 AC25 (D-P205-11): Oracle 의 패키지 함수는 괄호 없이 불리므로 파서가 문장 객체에서 빠뜨리는 자리의 {@code
   * dbms_random.value} 도 토큰에서 찾는다. 점으로 이은 이름의 어느 부분이든 {@code dbms_}·{@code utl_} 로 시작하면 거부한다. 그 대가로
   * 그런 표나 스키마의 이름도 점으로 이어 쓰면 거부한다. 점이 없는 이름은 받는다.
   */
  @Test
  void aCallWithoutParenthesesThatTheParserDropsFromItsTreeIsRejectedOnOracle() {
    SoftAssertions softly = new SoftAssertions();
    for (String position :
        List.of(
            "SELECT f(1).g(%s) OVER () FROM dual",
            "SELECT f(1).g(%s) FILTER (WHERE a = 1) FROM t",
            "SELECT f(1).g(%s) WITHIN GROUP (ORDER BY a) FROM t",
            "SELECT substring('a' FROM %s) OVER () FROM dual",
            "SELECT substring('a' FROM %s) FILTER (WHERE a = 1) FROM t",
            "SELECT substring('a' FROM %s) WITHIN GROUP (ORDER BY a) FROM t",
            "SELECT f(1).%s OVER () FROM dual",
            "SELECT a FROM t WHERE a = (SELECT f(1).g(%s) OVER () FROM u)")) {
      for (String call :
          List.of(
              "dbms_random.value",
              "sys.dbms_random.value",
              "\"DBMS_RANDOM\" . \"VALUE\"",
              "UTL_INADDR.get_host_name")) {
        String sql = position.replace("%s", call);
        softly
            .assertThat(INSPECTOR.inspect(DatabaseType.ORACLE, sql))
            .as("ORACLE: %s", sql)
            .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
      }
      for (String name : List.of("t.price", "app.t.price", "dbmsx.value")) {
        String sql = position.replace("%s", name);
        softly
            .assertThat(INSPECTOR.inspect(DatabaseType.ORACLE, sql))
            .as("ORACLE 의 대조: %s", sql)
            .isEqualTo(SqlInspection.accept(List.of(), sql));
      }
    }
    // 알려진 잘못된 거부: 토큰만으로는 표나 스키마의 이름을 호출과 가를 수 없다.
    for (String sql :
        List.of(
            "SELECT a FROM app.dbms_log",
            "SELECT a FROM dbms_app.t",
            "SELECT dbms_log.* FROM dbms_log")) {
      softly
          .assertThat(INSPECTOR.inspect(DatabaseType.ORACLE, sql))
          .as("ORACLE 의 알려진 잘못된 거부: %s", sql)
          .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
    }
    for (String sql : List.of("SELECT a FROM dbms_log", "SELECT l.*, l.a FROM dbms_log l")) {
      softly
          .assertThat(INSPECTOR.inspect(DatabaseType.ORACLE, sql))
          .as("ORACLE 의 점이 없는 이름: %s", sql)
          .isEqualTo(SqlInspection.accept(List.of(), sql));
    }
    // 괄호 없는 패키지 호출은 Oracle 에만 있다. 다른 세 DB 의 답은 그대로다.
    for (DatabaseType type :
        List.of(DatabaseType.MARIADB, DatabaseType.POSTGRESQL, DatabaseType.MSSQL)) {
      for (String sql :
          List.of(
              "SELECT f(1).g(dbms_random.value) OVER () FROM t",
              "SELECT substring('a' FROM dbms_random.value) OVER () FROM t",
              "SELECT a FROM app.dbms_log",
              "SELECT a FROM dbms_app.t")) {
        softly
            .assertThat(INSPECTOR.inspect(type, sql))
            .as("%s: %s", type, sql)
            .isEqualTo(SqlInspection.accept(List.of(), sql));
      }
    }
    softly.assertAll();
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
                        .isEqualTo(SqlInspection.accept(List.of(), sql))));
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
          .isEqualTo(SqlInspection.accept(List.of(), sql));
    }
  }

  /**
   * P2-05 (C4A-2, C4A-3, C4A-4): 새 항목마다 문서의 부르는 꼴로 한 번씩. MariaDB 의 플러그인 함수는 자기 연결에서 SQL 이나 명령을 실행하고
   * (조회 경로의 읽기 전용 트랜잭션 밖이다), PostgreSQL 의 것은 표의 파일·통계·색인·카탈로그를 바꾸거나 배경 작업자로 SQL 을 실행하며, SQL Server
   * 의 셋은 서버의 파일을 읽고, Oracle 의 OLAP_TABLE 은 글 인자로 OLAP DML 을 실행할 수 있다.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("p205Calls")
  void theFunctionsAddedBeforeTheWiringAreRejected(DatabaseType type, String sql) {
    assertThat(INSPECTOR.inspect(type, sql))
        .as("%s: %s", type, sql)
        .isEqualTo(SqlInspection.reject(SqlRejectionReason.FORBIDDEN_FUNCTION));
  }

  static Stream<Arguments> p205Calls() {
    return Stream.of(
        Arguments.of(
            DatabaseType.MARIADB, "SELECT spider_direct_sql('DELETE FROM d.t', '', 'srv \"s\"')"),
        Arguments.of(
            DatabaseType.MARIADB,
            "SELECT spider_bg_direct_sql('DELETE FROM d.t', '', 'srv \"s\"') FROM t"),
        Arguments.of(DatabaseType.MARIADB, "SELECT spider_copy_tables('t', '0', '1')"),
        Arguments.of(DatabaseType.MARIADB, "SELECT mroonga_command('table_remove Users')"),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "SELECT heap_force_kill('t'::regclass, ARRAY['(0,1)']::tid[])"),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "SELECT heap_force_freeze('t'::regclass, ARRAY['(0,1)']::tid[])"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_truncate_visibility_map('t'::regclass)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_stat_statements_reset()"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT public.pg_stat_statements_reset(0, 0, 0) FROM t"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_background_launch('DELETE FROM t')"),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "SELECT * FROM pg_background_result(pg_background_launch('DELETE FROM t')) AS (r text)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT brin_summarize_new_values('i'::regclass)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT brin_summarize_range('i'::regclass, 0)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT brin_desummarize_range('i'::regclass, 0)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT gin_clean_pending_list('i'::regclass)"),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "SELECT pg_catalog.pg_import_system_collations('public'::regnamespace)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_read_file_old('/etc/passwd', 0, 10)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_rotate_logfile_old()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_log_standby_snapshot()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_log_backend_memory_contexts(1)"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT * FROM pg_logdir_ls() AS (a timestamp, b text)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT * FROM pg_hba_file_rules()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT * FROM pg_catalog.pg_ident_file_mappings()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT * FROM pg_show_all_file_settings()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_export_snapshot()"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT pg_nextoid('pg_class', 'oid', 'pg_class_oid_index')"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_stop_making_pinned_objects()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_extension_config_dump('t', '')"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT binary_upgrade_set_missing_value(1, 'a', '1')"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT loread(0, 1)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT lowrite(0, 'x')"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT setseed(0.5), random()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT set_limit(0.9)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT autoprewarm_dump_now()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT autoprewarm_start_worker()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT postgres_fdw_disconnect('s')"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT postgres_fdw_disconnect_all()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT bt_index_parent_check('i'::regclass, true)"),
        Arguments.of(
            DatabaseType.MSSQL, "SELECT * FROM sys.fn_get_audit_file('C:\\a\\*', NULL, NULL)"),
        Arguments.of(
            DatabaseType.MSSQL,
            "SELECT * FROM sys.fn_xe_file_target_read_file('C:\\x*.xel', NULL, NULL, NULL)"),
        Arguments.of(
            DatabaseType.MSSQL, "SELECT * FROM sys.fn_trace_gettable('C:\\x.trc', 1) AS g"),
        Arguments.of(
            DatabaseType.ORACLE,
            "SELECT * FROM TABLE(OLAP_TABLE('aw DURATION SESSION', 'tt', '', 'm'))"),
        Arguments.of(
            DatabaseType.ORACLE, "SELECT urifactory.getUri('http://h/x').getClob() FROM dual"),
        Arguments.of(
            DatabaseType.ORACLE,
            "SELECT u.x.getClob() FROM (SELECT SYS.UriFactory.getUri('http://h/x') AS x FROM dual) u"),
        Arguments.of(DatabaseType.ORACLE, "SELECT TO_CLOB(BFILENAME('DIR', 'file')) FROM dual"),
        Arguments.of(
            DatabaseType.ORACLE,
            "SELECT a FROM t WHERE XMLTYPE(\"BFILENAME\"('DIR', 'x.xml'), 1) IS NOT NULL"),
        // P2-05 cycle 3 (D-P205-9).
        Arguments.of(DatabaseType.MARIADB, "SELECT WSREP_SYNC_WAIT_UPTO_GTID('0-1-1', 5)"),
        Arguments.of(
            DatabaseType.ORACLE,
            "SELECT a FROM t WHERE OLAP_CONDITION(r2c, 'LIMIT time TO 2020', 1) = 1"),
        Arguments.of(
            DatabaseType.ORACLE, "SELECT OLAP_EXPRESSION(r2c, 'LAG(sales, 1, time)') FROM t"),
        Arguments.of(DatabaseType.ORACLE, "SELECT FTPURITYPE('ftp://h/x').getClob() FROM dual"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT run_command_on_workers('DELETE FROM t')"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT * FROM run_command_on_shards('t', 'DELETE FROM %s')"),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "SELECT * FROM aws_s3.query_export_to_s3('SELECT 1', 'bucket', 'path', 'region')"));
  }

  /** P2-05: 새 항목과 이름이 비슷한 읽기 전용 함수와, 부르지 않은 같은 이름의 열은 받는다. */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("p205Neighbours")
  void readOnlyNamesNextToTheEntriesAddedBeforeTheWiringAreAccepted(DatabaseType type, String sql) {
    assertThat(INSPECTOR.inspect(type, sql))
        .as("%s: %s", type, sql)
        .isEqualTo(SqlInspection.accept(List.of(), sql));
  }

  static Stream<Arguments> p205Neighbours() {
    return Stream.of(
        // 접두어 heap_force_*, pg_background_*, brin_summarize_* 곁: pageinspect 와 pg_visibility 의 읽는
        // 함수.
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT * FROM heap_page_items(get_raw_page('t', 0))"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT heap_tuple_infomask_flags(1, 2)"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT brin_page_type(get_raw_page('i', 0)), brin_page_x(1)"),
        Arguments.of(
            DatabaseType.POSTGRESQL, "SELECT * FROM gin_metapage_info(get_raw_page('i', 0))"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT * FROM pg_visibility_map('t'::regclass)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT calls FROM pg_stat_statements(true)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT query, calls FROM pg_stat_statements"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_backend_pid()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_collation_actual_version(1)"),
        Arguments.of(
            DatabaseType.POSTGRESQL,
            "SELECT heap_force_kill, pg_background_launch, brin_summarize_range FROM t"),
        // pg_proc 와 대조해 더한 항목 곁의 읽는 함수와 부르지 않은 열 (AC12).
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_current_logfile()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT * FROM pg_control_system()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT random(), clock_timestamp()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT show_limit()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT pg_prewarm('t')"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT bt_index_check('i'::regclass)"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT * FROM postgres_fdw_get_connections()"),
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT setseed, set_limit, pg_log_x FROM t"),
        // 접두어 spider_* 곁: 밑줄이 없는 이름, 시스템 표와 열. mroonga 의 글 함수.
        Arguments.of(DatabaseType.MARIADB, "SELECT spider(1), spiders(2) FROM t"),
        Arguments.of(DatabaseType.MARIADB, "SELECT spider_name, t.spider_id FROM t"),
        Arguments.of(DatabaseType.MARIADB, "SELECT server_name FROM mysql.spider_tables"),
        Arguments.of(DatabaseType.MARIADB, "SELECT mroonga_command FROM t"),
        Arguments.of(DatabaseType.MARIADB, "SELECT mroonga_escape(a) FROM t"),
        Arguments.of(DatabaseType.MSSQL, "SELECT * FROM sys.fn_helpcollations()"),
        Arguments.of(DatabaseType.MSSQL, "SELECT * FROM sys.fn_my_permissions(NULL, 'SERVER')"),
        Arguments.of(DatabaseType.MSSQL, "SELECT fn_get_audit_file, t.fn_trace_gettable FROM t"),
        Arguments.of(DatabaseType.ORACLE, "SELECT olap_table, t.olap_table FROM t"),
        Arguments.of(DatabaseType.ORACLE, "SELECT urifactory, t.urifactory FROM t"),
        Arguments.of(DatabaseType.ORACLE, "SELECT bfilename, t.bfilename FROM t"),
        Arguments.of(
            DatabaseType.ORACLE, "SELECT olap_condition, t.olap_expression, ftpuritype FROM t"),
        Arguments.of(DatabaseType.MARIADB, "SELECT wsrep_sync_wait_upto_gtid FROM t"),
        // http_* 는 넣지 않았다: 열 표기 때문에 l.http_status 같은 보통 열을 거부하게 된다.
        Arguments.of(DatabaseType.POSTGRESQL, "SELECT l.http_status, l.run_command FROM l"));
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
          .isEqualTo(SqlInspection.accept(List.of(), sql));
    }
  }
}
