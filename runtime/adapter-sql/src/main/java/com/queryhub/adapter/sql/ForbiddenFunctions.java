package com.queryhub.adapter.sql;

import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * DB 별 금지 함수 목록 (R10, ADR-036). 검사기는 SELECT 안의 이 함수 호출을 {@code FORBIDDEN_FUNCTION} 으로 거부한다.
 *
 * <p>항목의 모양:
 *
 * <ul>
 *   <li>{@code name}: 이름의 한 부분이 이것과 같으면 맞는다 (대소문자를 가리지 않는다).
 *   <li>{@code prefix*}, {@code pg_*replication_slot*}: {@code *} 는 어떤 글자들(없어도 된다)과도 맞는다. 이름의 한 부분
 *       전체가 이 모양이면 맞는다.
 *   <li>{@value #NEXT_VALUE_FOR}: 시퀀스의 다음 값 식 ({@code NEXT VALUE FOR s}, {@code NEXTVAL FOR s}).
 *   <li>{@value #SEQUENCE_NEXTVAL}: Oracle 의 시퀀스 가상 열 ({@code s.NEXTVAL}). 괄호 없이 불린다.
 * </ul>
 *
 * <p>이름의 부분: {@code sys.dbms_lock.sleep} 은 {@code sys}, {@code dbms_lock}, {@code sleep} 세 부분이다.
 * 따옴표 ({@code "x"}, {@code [x]}, {@code `x`})를 벗긴 뒤 비교한다. 스키마·패키지 부분이 맞아도 거부한다 (닫힌 쪽으로 실패). 부르지 않은
 * 열 이름은 거부하지 않는다 ({@code SELECT sleep FROM t}). 단 Oracle 은 매개변수 없는 함수를 괄호 없이 부를 수 있으므로, Oracle 의 열
 * 참조는 이름의 한 부분이 {@code dbms_}·{@code utl_} 로 시작하거나 {@code s.NEXTVAL} 모양이면 거부한다.
 *
 * <p>PostgreSQL 의 열 표기 (P2-05 cycle 2, {@link #isForbiddenFieldName}): 서버는 {@code x.f} 와 {@code
 * (식).f} 에서 그 이름의 열을 찾지 못하면 {@code f(x)} 를 부른다. {@code SELECT x.ts_stat FROM concat('SELECT …') x}
 * 는 숨은 SQL 을 실행하고 {@code x.pg_advisory_lock} 은 rollback 뒤에도 남는 잠금을 잡는다 (postgres:16 관찰). 그래서 점 뒤의
 * 이름이 목록에 맞으면 호출처럼 거부한다. 열인지 호출인지는 서버의 카탈로그만 안다: 진짜 열도 한정해서 쓰면 거부한다 ({@code t.nextval}, {@code
 * l.lo_orderkey}, 알려진 잘못된 거부). 한정하지 않은 이름은 서버가 호출로 읽지 않으므로 받는다.
 *
 * <p>다른 DB 의 같은 표기 (P2-05 cycle 2): MariaDB 의 {@code s.nextval} 은 sql_mode 가 ORACLE 일 때만 시퀀스의 다음
 * 값이다 (mariadb:12.3 관찰. 다른 모드에서는 모르는 표의 열이다). 조회마다의 따옴표 모드 고정이 ORACLE 을 빼므로 여기서는 막지 않는다. Oracle 의
 * {@code (식).f} 와 {@code f(x).g} 는 속성만 읽는다: 메서드는 괄호가 있어야 하고 그러면 함수 호출이다 (23ai 관찰). SQL Server 는
 * 확인하지 않았다: 목록의 함수는 모두 괄호가 있어야 부를 수 있다는 가정이다.
 *
 * <p>대소문자 (review A R10): 한 부분은 {@code toLowerCase(Locale.ROOT)} 로 바꾼 꼴과 {@code
 * toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT)} 로 바꾼 꼴 가운데 하나라도 맞으면 맞는다. 대문자가 ASCII 인
 * 글자({@code ſ} → S, {@code ı} → I)를 DB 가 대소문자를 가리지 않고 같은 이름으로 볼 수 있기 때문이다.
 *
 * <p>ASCII 밖의 글자 (review A R10 의 후속 결정): MariaDB 와 SQL Server 에서는 함수 이름의 어느 부분(스키마, 패키지, 이름)에든
 * ASCII 밖의 글자가 있으면 목록과 상관없이 금지다 ({@link #NON_ASCII_NAMES_FORBIDDEN}). 두 서버는 악센트를 가리지 않는 정렬 규칙으로 이름을
 * 찾을 수 있어서 악센트나 {@code ß} 가 든 이름이 목록의 함수에 닿을 수 있다. 그 대가로 ASCII 밖의 글자가 든 사용자 함수도 거부한다 (알려진 잘못된 거부).
 * PostgreSQL 과 Oracle 은 위의 두 꼴만 본다.
 *
 * <p>SQL 글을 인자로 받아 실행하는 PostgreSQL 함수 ({@code query_to_xml} 무리, {@code ts_stat}, {@code
 * ts_rewrite}, 확장 tablefunc 의 {@code crosstab*}·{@code connectby}, 확장 xml2 의 {@code xpath_table},
 * P2-04 cycle 4 F1): 파서용 글은 문자열 인자를 자리표로 바꾸므로 그 안의 금지 함수를 볼 수 없다. 그래서 함수 자체를 막는다.
 *
 * <p>연결 전에 더한 항목 (P2-05, P2-04 cycle 4 리뷰 A 의 C4A-2·C4A-3·C4A-4). MariaDB 의 Spider({@code
 * spider_*})와 Mroonga({@code mroonga_command}) 플러그인 함수는 인자로 받은 SQL 이나 명령을 실행하고, Spider 는 자기 연결에서
 * 실행하므로 조회 경로의 읽기 전용 트랜잭션이 닿지 않는다. PostgreSQL 에서는 표의 파일을 고치는 pg_surgery 의 {@code heap_force_*} 와
 * pg_visibility 의 {@code pg_truncate_visibility_map}, 통계를 지우는 {@code pg_stat_statements_reset}, 배경
 * 작업자로 SQL 을 실행하는 {@code pg_background_*}, 색인을 고치는 {@code brin_summarize_*}·{@code
 * brin_desummarize_range}·{@code gin_clean_pending_list}, 카탈로그에 쓰는 {@code
 * pg_import_system_collations}. SQL Server 의 {@code fn_get_audit_file}, {@code
 * fn_xe_file_target_read_file}, {@code fn_trace_gettable} 은 {@code pg_read_file} 처럼 서버의 파일을 읽는다.
 * Oracle 의 {@code olap_table} 은 글 인자로 OLAP DML 을 실행할 수 있다.
 *
 * <p>실제 서버의 {@code pg_proc} 와 대조해 더한 항목 (P2-05 AC12, postgres:16 의 pg_catalog 와 contrib 의 volatile
 * 함수). 서버의 파일을 읽거나 쓴다: {@code pg_read_file_old}, {@code pg_logdir_ls}, {@code pg_hba_file_rules},
 * {@code pg_ident_file_mappings}, {@code pg_show_all_file_settings} (설정 파일), {@code autoprewarm_*},
 * {@code pg_export_snapshot}. WAL·OID 계수기·카탈로그에 쓰거나 서버의 다른 과정에 신호를 보낸다: {@code pg_log_*}, {@code
 * pg_nextoid}, {@code pg_stop_making_pinned_objects}, {@code pg_extension_config_dump}, {@code
 * binary_upgrade_*}, {@code pg_rotate_logfile_old}. 큰 객체의 {@code loread}·{@code lowrite} ({@code
 * lo_*} 에 맞지 않는다). 세션의 상태를 바꾼다: {@code setseed} (rollback 뒤에도 풀의 연결에 남는다), {@code set_limit},
 * {@code postgres_fdw_disconnect*}. 쓰기를 막는 표 잠금(SHARE)을 잡는다: {@code bt_index_parent_check}. 받는 나머지와
 * 이유는 PostgreSqlProviderIntegrationTest 의 검토 목록에 있다.
 *
 * <p>Oracle 의 {@code urifactory} (P2-05 AC12 의 관찰): {@code urifactory.getUri('http://…')} 는 목록에 있는
 * {@code HTTPURITYPE} 의 객체를 돌려주고 그 {@code getClob()} 이 서버에서 HTTP 요청을 보낸다. 이름만 다른 같은 길이다. {@code
 * bfilename} 은 {@code pg_read_file}·{@code load_file} 처럼 서버의 파일을 읽는다: {@code
 * TO_CLOB(BFILENAME('DIR', 'file'))} 는 디렉터리 객체의 READ 권한이 있는 계정에 읽기 전용 트랜잭션에서도 파일의 내용을 돌려주었다.
 *
 * <p>리뷰에서 더한 항목 (P2-05 cycle 3, D-P205-9). MariaDB 의 {@code wsrep_sync_wait_upto_gtid} 는 {@code
 * master_gtid_wait} 처럼 기다린다. 나머지는 서버에서 확인하지 않았고 알려진 동작을 근거로 넣었다: Oracle 의 {@code
 * olap_condition}·{@code olap_expression} 은 {@code olap_table} 처럼 OLAP DML 의 글을 받고 {@code
 * ftpuritype} 은 {@code httpuritype} 처럼 서버에서 요청을 보낸다. PostgreSQL 의 Citus 확장 {@code run_command_on_*}
 * 은 글로 받은 명령을 작업 노드에서, 확장 aws_s3 의 {@code query_export_to_s3} 는 글로 받은 SQL 을 실행한다.
 *
 * <p>남는 위험: 사용자가 만든 함수(예: {@code sys_exec})와 자율 트랜잭션은 이 목록이 막지 못한다. 읽기 전용 계정을 권한다.
 */
final class ForbiddenFunctions {

  /** 시퀀스의 다음 값 식 ({@code NEXT VALUE FOR}). JSqlParser 는 모든 방언에서 읽으므로 모든 목록에 둔다. */
  static final String NEXT_VALUE_FOR = "next value for";

  /** Oracle 시퀀스 가상 열 {@code <sequence>.NEXTVAL}. */
  static final String SEQUENCE_NEXTVAL = "<sequence>.nextval";

  /** DB 별 목록 (ADR-036 과 같아야 한다. 시험은 따로 적어 둔 사본과 비교한다). */
  static final Map<DatabaseType, List<String>> LISTS = lists();

  /** 함수 이름의 한 부분에 ASCII 밖의 글자가 있으면 목록과 상관없이 금지하는 DB (악센트를 가리지 않는 이름 찾기). */
  static final Set<DatabaseType> NON_ASCII_NAMES_FORBIDDEN =
      Set.of(DatabaseType.MARIADB, DatabaseType.MSSQL);

  private ForbiddenFunctions() {}

  private static Map<DatabaseType, List<String>> lists() {
    Map<DatabaseType, List<String>> lists = new EnumMap<>(DatabaseType.class);
    lists.put(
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
            NEXT_VALUE_FOR));
    lists.put(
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
            SEQUENCE_NEXTVAL,
            NEXT_VALUE_FOR));
    lists.put(
        DatabaseType.MSSQL,
        List.of(
            "openrowset",
            "openquery",
            "opendatasource",
            "xp_*",
            "fn_get_audit_file",
            "fn_xe_file_target_read_file",
            "fn_trace_gettable",
            NEXT_VALUE_FOR));
    lists.put(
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
            NEXT_VALUE_FOR));
    return Map.copyOf(lists);
  }

  /** 함수 호출의 이름(부분들)이 금지 목록에 맞으면 true. MariaDB 와 SQL Server 에서는 ASCII 밖의 글자가 든 부분이 있어도 true 다. */
  static boolean isForbiddenCall(DatabaseType type, List<String> nameParts) {
    return (NON_ASCII_NAMES_FORBIDDEN.contains(type) && anyNonAscii(unquotedParts(nameParts)))
        || isListedName(type, nameParts);
  }

  /** 이름(부분들)이 목록의 항목에 맞으면 true. {@link #isForbiddenCall} 과 달리 ASCII 밖의 글자만으로는 맞지 않는다. */
  static boolean isListedName(DatabaseType type, List<String> nameParts) {
    List<String> parts = normalize(nameParts);
    for (String entry : LISTS.get(type)) {
      if (entry.equals(NEXT_VALUE_FOR) || entry.equals(SEQUENCE_NEXTVAL)) {
        continue;
      }
      if (anyPartMatches(entry, parts)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 열 참조의 이름 전체(괄호 없는 {@code pkg.f}, {@code s.nextval})가 Oracle 에서 함수 호출이나 시퀀스의 다음 값으로 실행될 수 있고 금지
   * 목록에 맞으면 true. 다른 DB 에서는 언제나 false 다. PostgreSQL 의 열 표기({@code x.f} 가 {@code f(x)} 의 호출)는 점 뒤의
   * 이름만 보는 {@link #isForbiddenFieldName} 이 맡는다.
   */
  static boolean isForbiddenColumn(DatabaseType type, List<String> nameParts) {
    if (type != DatabaseType.ORACLE) {
      return false;
    }
    List<String> parts = normalize(nameParts);
    for (String entry : LISTS.get(type)) {
      if (entry.equals(SEQUENCE_NEXTVAL)) {
        if (parts.size() >= 2 && partMatches("nextval", parts.get(parts.size() - 1))) {
          return true;
        }
      } else if (entry.contains("*") && anyPartMatches(entry, parts)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 점 뒤의 이름 하나({@code x.f} 나 {@code (식).f} 의 {@code f})가 함수 호출로 실행될 수 있고 금지 목록에 맞으면 true.
   * PostgreSQL 에서만 그렇다. 맞는지는 호출의 이름과 같은 방법으로 본다 (따옴표, 대소문자의 두 꼴, {@code *}).
   */
  static boolean isForbiddenFieldName(DatabaseType type, String name) {
    return type == DatabaseType.POSTGRESQL && name != null && isForbiddenCall(type, List.of(name));
  }

  /** {@code NEXT VALUE FOR} 식을 막으면 true. */
  static boolean forbidsNextValueFor(DatabaseType type) {
    return LISTS.get(type).contains(NEXT_VALUE_FOR);
  }

  private static boolean anyPartMatches(String entry, List<String> parts) {
    for (String part : parts) {
      if (partMatches(entry, part)) {
        return true;
      }
    }
    return false;
  }

  /** 한 부분의 두 꼴(소문자, 대문자를 거친 소문자) 가운데 하나가 항목에 맞으면 true (R10). */
  static boolean partMatches(String entry, String part) {
    return globMatches(entry, part)
        || globMatches(entry, part.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT));
  }

  /** {@code *} 가 어떤 글자들(없어도 된다)과도 맞는 모양에 글 전체가 맞으면 true. */
  private static boolean globMatches(String pattern, String text) {
    String[] pieces = pattern.split("\\*", -1);
    if (pieces.length == 1) {
      return text.equals(pattern);
    }
    String head = pieces[0];
    String tail = pieces[pieces.length - 1];
    if (!text.startsWith(head) || !text.endsWith(tail)) {
      return false;
    }
    int from = head.length();
    int end = text.length() - tail.length();
    if (end < from) {
      return false;
    }
    for (int i = 1; i < pieces.length - 1; i++) {
      int at = text.indexOf(pieces[i], from);
      if (at < 0 || at + pieces[i].length() > end) {
        return false;
      }
      from = at + pieces[i].length();
    }
    return true;
  }

  /** 각 부분을 다시 점으로 나누고, 따옴표를 벗기고, 소문자로 바꾼다 (다른 꼴은 {@link #partMatches} 가 본다). */
  static List<String> normalize(List<String> nameParts) {
    return lowerCase(unquotedParts(nameParts));
  }

  /** 각 부분을 다시 점으로 나누고 따옴표를 벗긴다. 대소문자는 그대로 둔다. */
  private static List<String> unquotedParts(List<String> nameParts) {
    List<String> parts = new ArrayList<>();
    if (nameParts == null) {
      return parts;
    }
    for (String namePart : nameParts) {
      if (namePart == null) {
        continue;
      }
      for (String piece : namePart.split("\\.", -1)) {
        parts.add(unquote(piece.strip()));
      }
    }
    return parts;
  }

  private static List<String> lowerCase(List<String> parts) {
    List<String> lower = new ArrayList<>(parts.size());
    for (String part : parts) {
      lower.add(part.toLowerCase(Locale.ROOT));
    }
    return lower;
  }

  /**
   * 한 부분이라도 ASCII 밖의 글자(U+007F 너머)를 가지면 true. 소문자로 바꾸기 전에 본다: Kelvin 기호(U+212A)처럼 소문자 꼴이 ASCII 인
   * 글자도 잡는다.
   */
  static boolean anyNonAscii(List<String> parts) {
    for (String part : parts) {
      for (int i = 0; i < part.length(); i++) {
        if (part.charAt(i) > 0x7F) {
          return true;
        }
      }
    }
    return false;
  }

  private static String unquote(String part) {
    if (part.length() < 2) {
      return part;
    }
    char first = part.charAt(0);
    char last = part.charAt(part.length() - 1);
    String inner = part.substring(1, part.length() - 1);
    if (first == '"' && last == '"') {
      return inner.replace("\"\"", "\"");
    }
    if (first == '[' && last == ']') {
      return inner.replace("]]", "]");
    }
    if (first == '`' && last == '`') {
      return inner.replace("``", "`");
    }
    return part;
  }
}
