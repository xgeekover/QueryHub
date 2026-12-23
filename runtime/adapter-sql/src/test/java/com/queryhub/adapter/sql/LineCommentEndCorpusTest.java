package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.accept;
import static com.queryhub.adapter.sql.InspectorCorpus.reject;
import static com.queryhub.application.sql.SqlRejectionReason.FORBIDDEN_FUNCTION;
import static com.queryhub.application.sql.SqlRejectionReason.LEXICAL_ERROR;
import static com.queryhub.application.sql.SqlRejectionReason.LOCKING_CLAUSE;

import com.queryhub.adapter.sql.InspectorCorpus.Case;
import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-04 cycle 3 (리뷰 A R-C2-1–R-C2-3, Queen 의 정함 D-C3-1·D-C3-2): 줄 주석이 끝나는 자리.
 *
 * <ul>
 *   <li>MARIADB: 줄 주석은 {@code \n} 이나 NUL 에서 끝난다 (sql_lex.cc). 홀로 선 CR, VT, FF, NEL, LS, PS, NUL 이 든
 *       줄 주석은 렉서 오류다 (LEXICAL_ERROR, 여는 {@code --}·{@code #} 바로 뒤의 NUL 도). {@code --} 바로 뒤가 ASCII
 *       밖의 글자이면 주석이 아니고, 코드에 남은 {@code --} 를 검사기가 거부한다.
 *   <li>ORACLE, MSSQL: 서버의 규칙을 확인하지 않았으므로 같은 글자가 든 줄 주석은 거부한다 (fail closed).
 *   <li>POSTGRESQL: 서버(scan.l)와 같이 {@code \n} 이나 {@code \r} 에서 끝나고, 다른 글자는 주석의 글이다. CR 뒤의 코드는 검사기에
 *       보인다.
 *   <li>모든 DB: CRLF 와 LF 는 보통의 줄 끝이고, 그 뒤의 코드는 검사기에 보인다.
 * </ul>
 */
class LineCommentEndCorpusTest {

  private static final DatabaseType PG = DatabaseType.POSTGRESQL;
  private static final DatabaseType ORA = DatabaseType.ORACLE;
  private static final DatabaseType MS = DatabaseType.MSSQL;
  private static final DatabaseType MARIA = DatabaseType.MARIADB;

  /** 줄 주석 안에서 거부하는 글자 (D-C3-1). 이름은 시험 보고서에 쓴다. */
  private static final List<String[]> AMBIGUOUS_ENDS =
      List.of(
          new String[] {"CR", "\r"},
          new String[] {"VT", "\u000B"},
          new String[] {"FF", "\f"},
          new String[] {"NEL", "\u0085"},
          new String[] {"LS", "\u2028"},
          new String[] {"PS", "\u2029"},
          new String[] {"NUL", "\u0000"});

  static List<Case> cases() {
    List<Case> cases = new ArrayList<>();
    // R-C2-1 (리뷰 A 의 입력): MariaDB 는 CR 뒤도 주석으로 읽고 다음 줄의 FOR UPDATE 를 실행한다.
    cases.add(
        reject(
            MARIA,
            "R-C2-1 -- then CR then a quote",
            "SELECT a FROM t WHERE 1 = -- \r'\n1 FOR UPDATE #'",
            LEXICAL_ERROR));
    cases.add(
        reject(
            MARIA,
            "R-C2-1 # then CR then a quote",
            "SELECT a FROM t WHERE 1 = # \r'\n1 FOR UPDATE #'",
            LEXICAL_ERROR));
    for (String[] end : AMBIGUOUS_ENDS) {
      String name = end[0];
      String c = end[1];
      cases.add(
          reject(
              MARIA,
              "-- comment with " + name + " then a quote",
              "SELECT a FROM t WHERE 1 = -- x" + c + "'\n1 FOR UPDATE #'",
              LEXICAL_ERROR));
      cases.add(
          reject(
              MARIA,
              "# comment with " + name + " then a quote",
              "SELECT a FROM t WHERE 1 = # x" + c + "'\n1 FOR UPDATE #'",
              LEXICAL_ERROR));
      // R-C2-3: SQL Server·Oracle 이 이 글자에서 줄 주석을 끝내는지는 확인하지 않았다. 끝내든 잇든 거부한다.
      cases.add(
          reject(
              ORA,
              "-- comment with " + name + " (server rule unconfirmed)",
              "SELECT a FROM t WHERE 1 = -- x" + c + "1 FOR UPDATE",
              LEXICAL_ERROR));
      cases.add(
          reject(
              ORA,
              "-- comment with " + name + " then a quote (server rule unconfirmed)",
              "SELECT a FROM dual WHERE 1 = -- x" + c + "'\n1 FOR UPDATE --'",
              LEXICAL_ERROR));
      cases.add(
          reject(
              MS,
              "-- comment with " + name + " (server rule unconfirmed)",
              "SELECT a FROM t -- x" + c + "SHUTDOWN",
              LEXICAL_ERROR));
      cases.add(
          reject(
              MS,
              "-- comment with " + name + " then a quote (server rule unconfirmed)",
              "SELECT 1 AS a -- x" + c + "'\n, NEXT VALUE FOR s --'",
              LEXICAL_ERROR));
    }
    // D-C3-1 의 보탬: 여는 글자 바로 뒤의 NUL. MariaDB 는 NUL 에서 주석을 끝낸다 (sql_lex.cc). 다른 둘은 모른다.
    cases.add(
        reject(
            MARIA,
            "-- then NUL directly",
            "SELECT a FROM t WHERE 1 = --\u0000'\n1 FOR UPDATE #'",
            LEXICAL_ERROR));
    cases.add(
        reject(
            MARIA,
            "# then NUL directly",
            "SELECT a FROM t WHERE 1 = #\u0000'\n1 FOR UPDATE #'",
            LEXICAL_ERROR));
    cases.add(
        reject(
            ORA,
            "-- then NUL directly (server rule unconfirmed)",
            "SELECT a FROM t WHERE 1 = --\u00001 FOR UPDATE",
            LEXICAL_ERROR));
    cases.add(
        reject(
            MS,
            "-- then NUL directly (server rule unconfirmed)",
            "SELECT a FROM t --\u0000SHUTDOWN",
            LEXICAL_ERROR));
    // R-C2-2 (리뷰 A 의 입력): MariaDB 는 -- 뒤의 바이트 하나를 보므로 ASCII 밖의 글자 앞의 -- 는 빼기 둘이다.
    for (String after : List.of("\u2028", "\u2029", "\u0085", "\u3000", "\u00A0", "\uFEFF")) {
      cases.add(
          reject(
              MARIA,
              String.format("R-C2-2 -- then U+%04X stays code", (int) after.charAt(0)),
              "SELECT a FROM t WHERE 1 = 1 --" + after + " FOR UPDATE",
              LEXICAL_ERROR));
    }
    // 리뷰 A 가 맞다고 본 줄: LF 뒤의 코드는 보이고, 공백 없는 -- 는 코드다.
    cases.add(
        reject(
            MARIA,
            "-- then LF: the next line is code",
            "SELECT a FROM t WHERE 1 = 1 -- \nFOR UPDATE",
            LOCKING_CLAUSE));
    cases.add(
        reject(
            MARIA, "--x stays code", "SELECT a FROM t WHERE 1 = 1 --x FOR UPDATE", LEXICAL_ERROR));
    // CRLF 는 모든 DB 에서 보통의 줄 끝이다: 그 뒤의 코드는 검사기에 보인다.
    cases.add(
        reject(
            MARIA,
            "CRLF ends a -- comment",
            "SELECT a FROM t WHERE 1 = 1 -- x\r\nFOR UPDATE",
            LOCKING_CLAUSE));
    cases.add(
        reject(
            MARIA,
            "CRLF ends a # comment",
            "SELECT a FROM t WHERE 1 = 1 # x\r\nFOR UPDATE",
            LOCKING_CLAUSE));
    cases.add(
        reject(
            ORA,
            "CRLF ends a -- comment",
            "SELECT a FROM t WHERE 1 = -- x\r\n1 FOR UPDATE",
            LOCKING_CLAUSE));
    cases.add(
        reject(
            MS,
            "CRLF ends a -- comment",
            "SELECT 1 -- x\r\n, NEXT VALUE FOR s",
            FORBIDDEN_FUNCTION));
    for (DatabaseType type : DatabaseType.values()) {
      String table = type == ORA ? "dual" : "t";
      cases.add(
          accept(
              type,
              "CRLF after a comment",
              "SELECT a -- x\r\nFROM " + table + " -- y\r\nWHERE b = :b\r\n",
              "b"));
    }
    // MariaDB 가 주석으로 읽는 -- : 뒤가 입력 끝, ASCII 공백·제어 문자, U+007F.
    cases.add(accept(MARIA, "--TAB opens a comment", "SELECT a FROM t --\tFOR UPDATE"));
    cases.add(accept(MARIA, "--DEL opens a comment", "SELECT a FROM t --\u007F FOR UPDATE"));
    cases.add(accept(MARIA, "-- at the end", "SELECT a FROM t --"));
    // POSTGRESQL (scan.l 로 확인한 규칙): CR 에서 끝나고, 다른 글자는 주석의 글이다.
    cases.add(
        reject(
            PG,
            "R-C2-3 a CR ends the comment: the next code is visible",
            "SELECT a FROM t WHERE 1 = -- x\r1 FOR UPDATE",
            LOCKING_CLAUSE));
    cases.add(
        accept(
            PG,
            "a CR ends the comment: the quote opens a string the server reads too",
            "SELECT a FROM t WHERE 1 = -- \r'\n1 FOR UPDATE --'"));
    for (String[] end : AMBIGUOUS_ENDS.subList(1, AMBIGUOUS_ENDS.size())) {
      cases.add(
          accept(
              PG,
              "-- comment with " + end[0] + " is comment text",
              "SELECT a FROM t -- x" + end[1] + ", pg_sleep(1)\nWHERE b = :b",
              "b"));
    }
    cases.add(
        accept(
            PG,
            "-- then NUL directly is a comment",
            "SELECT a FROM t --\u0000pg_sleep(1)\nWHERE b = :b",
            "b"));
    cases.add(
        accept(
            PG,
            "-- then U+2028 is a comment",
            "SELECT a FROM t --\u2028 pg_sleep(1)\nWHERE 1 = 1"));
    return cases;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachLineCommentEndIsInspectedWithItsPinnedResult(Case c) {
    InspectorCorpus.assertInspects(c);
  }
}
