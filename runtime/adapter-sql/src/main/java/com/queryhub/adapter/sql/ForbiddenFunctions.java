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
            NEXT_VALUE_FOR));
    lists.put(
        DatabaseType.ORACLE,
        List.of("dbms_*", "utl_*", "httpuritype", SEQUENCE_NEXTVAL, NEXT_VALUE_FOR));
    lists.put(
        DatabaseType.MSSQL,
        List.of("openrowset", "openquery", "opendatasource", "xp_*", NEXT_VALUE_FOR));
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
            NEXT_VALUE_FOR));
    return Map.copyOf(lists);
  }

  /** 함수 호출의 이름(부분들)이 금지 목록에 맞으면 true. MariaDB 와 SQL Server 에서는 ASCII 밖의 글자가 든 부분이 있어도 true 다. */
  static boolean isForbiddenCall(DatabaseType type, List<String> nameParts) {
    List<String> unquoted = unquotedParts(nameParts);
    if (NON_ASCII_NAMES_FORBIDDEN.contains(type) && anyNonAscii(unquoted)) {
      return true;
    }
    List<String> parts = lowerCase(unquoted);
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

  /** 열 참조(괄호 없는 이름)가 함수 호출로 실행될 수 있고 금지 목록에 맞으면 true. Oracle 에서만 그렇다. */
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
