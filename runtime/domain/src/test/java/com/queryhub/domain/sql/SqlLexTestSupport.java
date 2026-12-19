package com.queryhub.domain.sql;

import com.queryhub.domain.connection.DatabaseType;
import java.util.List;

/** domain.sql 테스트가 함께 쓰는 짧은 도우미. */
final class SqlLexTestSupport {

  private SqlLexTestSupport() {}

  static NamedParameterSql parse(DatabaseType type, String sql) {
    return NamedParameterSql.parse(type, sql);
  }

  /** 매개변수가 쓰인 자리의 이름, 나오는 순서대로. */
  static List<String> names(NamedParameterSql parsed) {
    return parsed.occurrences().stream().map(occurrence -> occurrence.name().value()).toList();
  }

  /** 서로 다른 이름, 처음 나온 순서대로. */
  static List<String> distinctNames(NamedParameterSql parsed) {
    return parsed.parameterNames().stream().map(ParameterName::value).toList();
  }

  static List<SqlLexFindingKind> kinds(NamedParameterSql parsed) {
    return parsed.findings().stream().map(SqlLexFinding::kind).toList();
  }

  static List<Integer> findingStarts(NamedParameterSql parsed) {
    return parsed.findings().stream().map(SqlLexFinding::start).toList();
  }

  static List<Boolean> soleFlags(NamedParameterSql parsed) {
    return parsed.occurrences().stream().map(ParameterOccurrence::soleInListItem).toList();
  }

  /** {@code unit} 을 이어 붙여 정확히 {@code length} 자로 자른다 (같은 입력이 언제나 같은 결과). */
  static String repeatTo(String unit, int length) {
    StringBuilder out = new StringBuilder(length + unit.length());
    while (out.length() < length) {
      out.append(unit);
    }
    out.setLength(length);
    return out.toString();
  }
}
