package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.List;
import java.util.stream.Stream;

/** 검사기 말뭉치(corpus) 시험의 공용 도구: 사례 하나(DB, 이름표, SQL, 기대 판정)와 그 확인. */
final class InspectorCorpus {

  /** 기본 설정의 검사기. 상태가 없으므로 시험이 함께 쓴다. */
  static final SqlInspector INSPECTOR = new JSqlParserSqlInspector();

  private InspectorCorpus() {}

  /**
   * 사례 하나. reason 이 null 이면 ACCEPT 이고 names 는 기대하는 매개변수 이름(처음 나온 순서)이다.
   *
   * @param label 시험 보고서에 보이는 이름 (BACKLOG 번호나 구문 이름)
   */
  record Case(
      DatabaseType type, String label, String sql, SqlRejectionReason reason, List<String> names) {

    SqlInspection expected() {
      return reason == null
          ? SqlInspection.accept(
              names.stream().map(ParameterName::new).toList(),
              NamedParameterSql.parse(type, sql).sqlWithoutComments())
          : SqlInspection.reject(reason);
    }

    Case withSql(String otherSql) {
      return new Case(type, label, otherSql, reason, names);
    }

    @Override
    public String toString() {
      return type + " " + label;
    }
  }

  static Case accept(DatabaseType type, String label, String sql, String... names) {
    return new Case(type, label, sql, null, List.of(names));
  }

  static Case reject(DatabaseType type, String label, String sql, SqlRejectionReason reason) {
    return new Case(type, label, sql, reason, List.of());
  }

  /** 검사 결과가 사례의 기대(판정, 이유, 매개변수 이름, 실행할 글)와 같다. */
  static void assertInspects(Case c) {
    assertThat(INSPECTOR.inspect(c.type(), c.sql())).as(c.toString()).isEqualTo(c.expected());
  }

  /** 실행할 글을 뺀 답 (판정, 이유, 매개변수 이름). 서로 다른 글의 답을 견줄 때 쓴다. */
  static SqlInspection withoutText(SqlInspection inspection) {
    return inspection.accepted()
        ? SqlInspection.accept(inspection.parameterNames(), "")
        : inspection;
  }

  /**
   * 네 DB 의 받는 말뭉치와 거부 말뭉치 모두 (줄 주석의 끝 cycle 3, 따옴표 없는 이름의 글자 cycle 4, 숫자와 SEL P2-05, 줄 바꿈과 글의 끝
   * P2-06a, 드라이버가 다르게 읽는 글 P2-07a 포함).
   */
  static Stream<Case> allCases() {
    return Stream.of(
            SqlInspectorPostgreSqlCorpusTest.accepts(),
            SqlInspectorPostgreSqlCorpusTest.rejects(),
            SqlInspectorOracleCorpusTest.accepts(),
            SqlInspectorOracleCorpusTest.rejects(),
            SqlInspectorSqlServerCorpusTest.accepts(),
            SqlInspectorSqlServerCorpusTest.rejects(),
            SqlInspectorMariaDbCorpusTest.accepts(),
            SqlInspectorMariaDbCorpusTest.rejects(),
            MediumWritePathsCorpusTest.cases(),
            LineCommentEndCorpusTest.cases(),
            UnquotedNameCorpusTest.cases(),
            ParserReadingCorpusTest.cases(),
            LineBreakCorpusTest.cases(),
            LiteralEndCorpusTest.cases(),
            DriverTextCorpusTest.cases())
        .flatMap(List::stream);
  }
}
