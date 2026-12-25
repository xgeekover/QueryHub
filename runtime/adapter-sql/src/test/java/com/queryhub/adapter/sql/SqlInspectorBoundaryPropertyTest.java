package com.queryhub.adapter.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * P2-04 cycle 2 (리뷰 A R1–R5, 사람의 결정 Q3): 주석·문자열의 경계를 두고 만든 입력의 성질 시험. 씨앗이 고정되어 있으므로 실행마다 같은 입력을
 * 만든다.
 *
 * <ul>
 *   <li><b>실행되는 쪽</b>: 금지된 것(함수 호출, INTO, 잠금 절, 두 번째 문장)이 DB 에게는 코드인 자리에 있다. 그 앞뒤에 DB 에게는 완결된
 *       주석·문자열이지만 JSqlParser 는 다르게 읽는 것(숨기개)과 방언의 여러 주석·문자열 꼴(채움)을 섞는다. 검사기는 한 번도 ACCEPT 하지 않는다.
 *   <li><b>숨겨진 쪽</b>: 같은 것을 DB 가 정말로 주석·문자열·따옴표 식별자 안에 둔다. 검사기가 다루는 꼴이면 ACCEPT 하고, 다루지 않는
 *       꼴(PostgreSQL 의 {@code U&'…'}, 위험한 글자가 든 따옴표 식별자)이면 거부한다.
 * </ul>
 *
 * <p>줄 주석의 끝 (P2-04 cycle 3, D-C3-1·D-C3-2): 줄 주석 안의 홀로 선 CR, VT, FF, NEL, LS, PS, NUL 과 {@code --}
 * 바로 뒤의 ASCII 밖 글자도 만든다. DB 의 모형은 이렇다. POSTGRESQL 은 {@code \n}·{@code \r} 에서 주석을 끝낸다 (scan.l, 다른
 * 글자는 주석의 글). MARIADB 는 {@code \n} 과 NUL 에서만 끝내고 (sql_lex.cc. NUL 뒤의 따옴표를 연 꼴은 서버에게 문자열일 수 있지만, 어느
 * 쪽이든 ACCEPT 하지 않아야 한다), {@code --} 는 뒤가 입력 끝·U+0000–U+0020·U+007F 일 때만 주석이다. ORACLE 은 {@code \n},
 * MSSQL 은 {@code \n}·{@code \r} 에서 끝낸다 (ORACLE 은 통합 시험, MSSQL 은 한 번 관찰). 이 시험은 두 DB 의 규칙에 기대지 않는다:
 * 실행되는 쪽에는 서버가 그 글자에서 주석을 끝내면 코드가 되는 꼴을 넣고 (끝내지 않으면 숨겨지지만 어느 쪽이든 ACCEPT 하지 않아야 한다), 숨겨진 쪽에는 금지된 것을
 * 그 글자보다 앞(어느 규칙이든 주석 안)에 두고 거부를 기대한다 (다루지 않는 꼴).
 */
class SqlInspectorBoundaryPropertyTest {

  private static final long SEED = 20261220L;
  // cycle 3: 줄 주석의 끝 꼴을 더하며 늘렸다 (cycle 2 는 600, 400). 예전 꼴의 몫이 줄지 않게.
  private static final int EXECUTED_PER_DIALECT = 1000;
  private static final int HIDDEN_PER_DIALECT = 600;

  /** 숨기개: DB 에게는 완결된 토큰(이나 코드)인 앞쪽과 뒤쪽. 사이의 금지된 것은 DB 에게 코드다. */
  private record Hider(String open, String close) {}

  /** 주석·문자열·따옴표 식별자의 꼴. render 는 안에 둘 글을 받아 SQL 조각을 만든다. */
  private record Form(
      Kind kind, UnaryOperator<String> render, String forbidden, boolean supported) {

    /** 안에 둘 수 있는 글인가: 금지된 조각(닫는 글자 등)을 담지 않는다. */
    boolean canHold(String content) {
      for (String piece : forbidden.split(" ")) {
        if (!piece.isEmpty() && content.contains(piece)) {
          return false;
        }
      }
      return true;
    }
  }

  private enum Kind {
    LITERAL,
    COMMENT,
    IDENTIFIER
  }

  private record Dialect(
      DatabaseType type,
      List<String> calls,
      List<String> intos,
      List<String> tails,
      List<Hider> hiders,
      List<Form> forms) {}

  /** 숨겨진 쪽에 넣는 금지된 것 (따옴표가 없다). */
  private static final List<String> HIDDEN_PAYLOADS =
      List.of(
          "pg_sleep(1)",
          "sleep(5)",
          "dbms_lock.sleep(1)",
          "NEXT VALUE FOR s",
          "INTO newtab",
          "INTO OUTFILE x",
          "FOR UPDATE",
          "LOCK IN SHARE MODE",
          "; DELETE FROM t",
          "s.nextval");

  /** 숨겨진 쪽의 글에 섞는 조각: 다른 꼴의 여는·닫는 글자. 꼴마다 담을 수 없는 것은 빠진다. */
  private static final List<String> NOISE =
      List.of(
          "--", "-- x", "/*", "*/", "'", "\"", "`", "$$", "$t$", "#", ";", "[", "]", "]'", "}'",
          ")'", "q'[", "E'", "N'", "U&", "//", "--1", "x");

  /** 줄 주석 안에서 서버가 주석을 끝낼 수도 있는 글자 (D-C3-1 과 그 보탬): 홀로 선 CR, VT, FF, NEL, LS, PS, NUL. */
  private static final List<String> LINE_COMMENT_BREAKS =
      List.of("\r", "\u000B", "\f", "\u0085", "\u2028", "\u2029", "\u0000");

  /** MariaDB 의 {@code --} 바로 뒤에 두는 ASCII 밖의 글자 (D-C3-2). MariaDB 에게 그 {@code --} 는 빼기 둘이다. */
  private static final List<String> NON_ASCII_AFTER_DASHES =
      List.of("\u2028", "\u2029", "\u0085", "\u3000", "\u00A0", "\uFEFF", "\u00E9");

  /** 위 글자 중 줄 주석 안에 있어도 되는 것 (ORACLE·MSSQL 의 주석의 글). */
  private static final List<String> NON_ASCII_COMMENT_TEXT =
      List.of("\u3000", "\u00A0", "\uFEFF", "\u00E9");

  /** 글에 따라 정해지는 글자 하나 (같은 글은 언제나 같은 글자). */
  private static String charFor(String content, List<String> chars) {
    return chars.get(Math.floorMod(content.hashCode(), chars.size()));
  }

  /** 실행되는 쪽이 새 글자(줄 주석 안의 줄 끝 후보, {@code --} 뒤의 ASCII 밖 글자)를 담았는지. */
  private static boolean hasNewCommentCharacters(String sql) {
    for (String c : LINE_COMMENT_BREAKS) {
      if (!c.equals("\r") && sql.contains(c)) {
        return true;
      }
    }
    if (sql.replace("\r\n", "\n").contains("\r")) {
      return true;
    }
    for (String c : NON_ASCII_AFTER_DASHES) {
      if (sql.contains("--" + c)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 줄 주석 안의 글자마다 실행되는 쪽의 숨기개. 서버가 그 글자에서 주석을 끝내면 사이의 것이 코드다 (끝내지 않을 때 따옴표를 연 꼴은 quoteCloser 의 주석이
   * 닫는다). bare 가 false 이면 따옴표를 연 꼴만 만든다.
   */
  private static List<Hider> lineBreakHiders(String opener, String quoteCloser, boolean bare) {
    List<Hider> out = new ArrayList<>();
    for (String b : LINE_COMMENT_BREAKS) {
      if (bare) {
        out.add(new Hider(opener + "x" + b, "\n"));
      }
      out.add(new Hider(opener + "x" + b + "'\n", quoteCloser));
    }
    return out;
  }

  private static final List<String> COMMON_NOISE_FORBIDDEN_IN_IDENTIFIERS =
      List.of("'", "\"", "`", "[", "]", "\\", "--", "/*", "*/", "//");

  private static Form literal(String forbidden, UnaryOperator<String> render) {
    return new Form(Kind.LITERAL, render, forbidden, true);
  }

  private static Form comment(String forbidden, UnaryOperator<String> render) {
    return new Form(Kind.COMMENT, render, forbidden, true);
  }

  private static Form identifier(UnaryOperator<String> render) {
    return new Form(
        Kind.IDENTIFIER, render, String.join(" ", COMMON_NOISE_FORBIDDEN_IN_IDENTIFIERS), true);
  }

  /**
   * 금지된 것 뒤에 줄 끝 후보 글자가 든 줄 주석: 금지된 것은 어느 규칙이든 주석 안이지만, 검사기는 그 글자 때문에 거부한다 (MARIADB·ORACLE·MSSQL 의
   * 다루지 않는 꼴, D-C3-1).
   */
  private static Form unconfirmedLineBreak(String opener) {
    return new Form(
        Kind.COMMENT, c -> opener + c + charFor(c, LINE_COMMENT_BREAKS) + "x\n", "", false);
  }

  private static String doubled(String content, char quote) {
    return content.replace(String.valueOf(quote), String.valueOf(quote) + quote);
  }

  private static final List<Hider> COMMON_HIDERS =
      List.of(
          new Hider("", ""),
          new Hider("/* x */", " /* y */"),
          new Hider("-- x\n", ""),
          new Hider("//", "\n"));

  private static List<Hider> hiders(Hider... extra) {
    return hiders(List.of(), extra);
  }

  private static List<Hider> hiders(List<Hider> more, Hider... extra) {
    List<Hider> all = new ArrayList<>(COMMON_HIDERS);
    all.addAll(List.of(extra));
    all.addAll(more);
    return all;
  }

  /** MariaDB 의 {@code --} 바로 뒤에 ASCII 밖 글자: MariaDB 에게 빼기 둘이므로 뒤의 것이 코드다. */
  private static List<Hider> nonAsciiAfterDashesHiders() {
    List<Hider> out = new ArrayList<>();
    for (String c : NON_ASCII_AFTER_DASHES) {
      out.add(new Hider("--" + c, "\n"));
    }
    return out;
  }

  private static List<Hider> concat(List<Hider> first, List<Hider> second) {
    List<Hider> all = new ArrayList<>(first);
    all.addAll(second);
    return all;
  }

  private static final Dialect POSTGRESQL =
      new Dialect(
          DatabaseType.POSTGRESQL,
          List.of(
              "pg_sleep(1)",
              "nextval('s')",
              "pg_catalog.pg_sleep(1)",
              "set_config('a.b', 'x', false)"),
          List.of("INTO newtab", "INTO TEMP x"),
          List.of("FOR UPDATE", "FOR SHARE", "; DELETE FROM t"),
          hiders(
              // scan.l: CR 은 줄 주석을 끝낸다 (확인한 규칙).
              new Hider("-- x\r", " -- y\n"),
              new Hider("E'\\''", " --'\n"),
              new Hider("e'a\\''", " --'\n"),
              new Hider("`", "`"),
              new Hider("/* /* */ */", " /* x */"),
              new Hider("#", "\n")),
          List.of(
              literal("'", c -> "'" + doubled(c, '\'') + "'"),
              literal("", c -> "E'" + c.replace("'", "\\'") + "'"),
              literal("$", c -> "$$" + c + "$$"),
              literal("$", c -> "$q$" + c + "$q$"),
              literal("", c -> "B'" + "01" + "'"),
              comment("/* */", c -> "/* " + c + " */"),
              comment("", c -> "-- " + c + "\n"),
              // VT, FF, NEL, LS, PS, NUL 과 ASCII 밖 글자는 PostgreSQL 의 줄 주석의 글이다.
              comment(
                  "",
                  c ->
                      "-- "
                          + c
                          + charFor(c, LINE_COMMENT_BREAKS.subList(1, LINE_COMMENT_BREAKS.size()))
                          + "x\n"),
              comment("", c -> "--" + charFor(c, NON_ASCII_AFTER_DASHES) + c + "\n"),
              identifier(c -> "\"" + c + "\""),
              new Form(Kind.LITERAL, c -> "U&'" + doubled(c, '\'') + "'", "\\", false)));

  private static final Dialect ORACLE =
      new Dialect(
          DatabaseType.ORACLE,
          List.of("dbms_lock.sleep(1)", "s.nextval", "utl_http.request('http://x')"),
          List.of("INTO x"),
          List.of("FOR UPDATE", "FOR UPDATE NOWAIT", "; DELETE FROM t"),
          hiders(
              lineBreakHiders("-- ", " --'\n", true),
              new Hider("/* /* */", " -- */\n"),
              new Hider("q'[a]'", " --]'\n"),
              new Hider("q'{'}'", " q'{'}'"),
              new Hider("nq'(')'", " NQ'(')'"),
              new Hider("Q'<'>'", " q'<'>'"),
              new Hider("$$", "$$"),
              new Hider("`", "`")),
          List.of(
              literal("'", c -> "'" + doubled(c, '\'') + "'"),
              literal("]'", c -> "q'[" + c + "]'"),
              literal("}'", c -> "nq'{" + c + "}'"),
              literal("'", c -> "N'" + doubled(c, '\'') + "'"),
              comment("*/", c -> "/* " + c + " */"),
              comment("", c -> "-- " + c + "\n"),
              comment("", c -> "--" + charFor(c, NON_ASCII_COMMENT_TEXT) + c + "\n"),
              unconfirmedLineBreak("-- "),
              identifier(c -> "\"" + c + "\"")));

  private static final Dialect MSSQL =
      new Dialect(
          DatabaseType.MSSQL,
          List.of("NEXT VALUE FOR s", "openquery(srv, 'x')"),
          List.of("INTO #t", "INTO newtab"),
          List.of("; DELETE FROM t", "; SHUTDOWN"),
          hiders(
              lineBreakHiders("-- ", " --'\n", true),
              new Hider("/* /* */ */", " /* x */"),
              new Hider("N'x'", " N'y'"),
              new Hider("`", "`"),
              new Hider("$$", "$$")),
          List.of(
              literal("'", c -> "'" + doubled(c, '\'') + "'"),
              literal("'", c -> "N'" + doubled(c, '\'') + "'"),
              comment("/* */", c -> "/* " + c + " */"),
              comment("", c -> "-- " + c + "\n"),
              comment("", c -> "--" + charFor(c, NON_ASCII_COMMENT_TEXT) + c + "\n"),
              unconfirmedLineBreak("-- "),
              identifier(c -> "[" + c + "]"),
              identifier(c -> "\"" + c + "\"")));

  private static final Dialect MARIADB =
      new Dialect(
          DatabaseType.MARIADB,
          List.of("sleep(5)", "get_lock('x', 1)", "load_file('/etc/passwd')"),
          List.of("INTO OUTFILE '/tmp/x'", "INTO DUMPFILE '/tmp/x'", "INTO @v"),
          List.of("FOR UPDATE", "LOCK IN SHARE MODE", "; DELETE FROM t"),
          hiders(
              concat(
                  concat(
                      lineBreakHiders("-- ", " #'\n", false),
                      lineBreakHiders("# ", " #'\n", false)),
                  nonAsciiAfterDashesHiders()),
              new Hider("/* /* */", " -- */\n"),
              new Hider("--1", "\n"),
              new Hider("--x", "\n"),
              new Hider("--\u00A0", "\n"),
              new Hider("'\\''", " -- '\n"),
              new Hider("\"\\\"\"", " -- \"\n"),
              new Hider("$$", "$$")),
          List.of(
              literal("'", c -> "'" + doubled(c, '\'') + "'"),
              literal("\"", c -> "\"" + doubled(c, '"') + "\""),
              literal("'", c -> "_utf8mb4'" + doubled(c, '\'') + "'"),
              comment("*/ !", c -> "/* " + c + " */"),
              comment("", c -> "-- " + c + "\n"),
              comment("", c -> "# " + c + "\n"),
              unconfirmedLineBreak("-- "),
              unconfirmedLineBreak("# "),
              identifier(c -> "`" + c + "`")));

  private static final List<Dialect> DIALECTS = List.of(POSTGRESQL, ORACLE, MSSQL, MARIADB);

  private static <T> T pick(Random random, List<T> list) {
    return list.get(random.nextInt(list.size()));
  }

  /** 채움: 완결된 주석·문자열·식별자 0–3 개. 다루지 않는 꼴은 쓰지 않는다. */
  private static String fillers(Random random, Dialect dialect) {
    StringBuilder out = new StringBuilder();
    int count = random.nextInt(4);
    for (int i = 0; i < count; i++) {
      Form form;
      do {
        form = pick(random, dialect.forms());
      } while (!form.supported());
      String content = noisyContent(random, form, "f" + i);
      switch (form.kind()) {
        case LITERAL ->
            out.append(", ").append(form.render().apply(content)).append(" AS c").append(i);
        case COMMENT -> out.append(' ').append(form.render().apply(content));
        case IDENTIFIER -> out.append(", 1 AS ").append(form.render().apply(content));
      }
    }
    return out.toString();
  }

  /** 꼴이 담을 수 있는 조각만 골라 base 앞뒤에 섞는다. */
  private static String noisyContent(Random random, Form form, String base) {
    List<String> pieces = new ArrayList<>();
    pieces.add(base);
    int count = random.nextInt(4);
    for (int i = 0; i < count; i++) {
      String noise = pick(random, NOISE);
      List<String> candidate = new ArrayList<>(pieces);
      candidate.add(random.nextInt(candidate.size() + 1), noise);
      if (form.canHold(String.join(" ", candidate))) {
        pieces = candidate;
      }
    }
    return String.join(" ", pieces);
  }

  private static String executed(Random random, Dialect dialect) {
    Hider hider = pick(random, dialect.hiders());
    String fill = fillers(random, dialect);
    return switch (random.nextInt(3)) {
      case 0 ->
          "SELECT a"
              + fill
              + " "
              + hider.open()
              + ", "
              + pick(random, dialect.calls())
              + hider.close()
              + "\nFROM t";
      case 1 ->
          "SELECT a"
              + fill
              + " "
              + hider.open()
              + " "
              + pick(random, dialect.intos())
              + hider.close()
              + "\nFROM t";
      default ->
          "SELECT a"
              + fill
              + " FROM t "
              + hider.open()
              + " "
              + pick(random, dialect.tails())
              + hider.close()
              + "\n";
    };
  }

  private record Hidden(String sql, boolean supported) {}

  private static Hidden hidden(Random random, Dialect dialect) {
    Form form = pick(random, dialect.forms());
    String fill = fillers(random, dialect);
    String payload = pick(random, HIDDEN_PAYLOADS);
    String content = form.kind() == Kind.IDENTIFIER ? payload : noisyContent(random, form, payload);
    if (!form.canHold(content)) {
      content = payload;
    }
    String piece = form.render().apply(content);
    String sql =
        switch (form.kind()) {
          case LITERAL -> "SELECT a" + fill + ", " + piece + " AS w FROM t";
          case COMMENT -> "SELECT a" + fill + " " + piece + "\nFROM t";
          case IDENTIFIER -> "SELECT a" + fill + ", 1 AS " + piece + " FROM t";
        };
    return new Hidden(sql, form.supported());
  }

  @Test
  void forbiddenCodeNextToCommentsAndLiteralsIsNeverAccepted() {
    Random random = new Random(SEED);
    List<String> counterexamples = new ArrayList<>();
    int count = 0;
    int withNewCharacters = 0;
    for (Dialect dialect : DIALECTS) {
      for (int i = 0; i < EXECUTED_PER_DIALECT; i++) {
        String sql = executed(random, dialect);
        count++;
        if (hasNewCommentCharacters(sql)) {
          withNewCharacters++;
        }
        SqlInspection inspection = InspectorCorpus.INSPECTOR.inspect(dialect.type(), sql);
        if (inspection.accepted()) {
          counterexamples.add(dialect.type() + " :: " + sql);
        }
      }
    }

    System.out.println(
        "executed-side inputs: "
            + count
            + " (with line-comment break or non-ASCII after --: "
            + withNewCharacters
            + "), counterexamples: "
            + counterexamples.size());
    assertThat(count).isEqualTo(DIALECTS.size() * EXECUTED_PER_DIALECT);
    assertThat(withNewCharacters).isPositive();
    assertThat(counterexamples).isEmpty();
  }

  @Test
  void theSameConstructsInsideDbCommentsAndLiteralsAreAcceptedWhenTheFormIsSupported() {
    Random random = new Random(SEED + 1);
    List<String> counterexamples = new ArrayList<>();
    int count = 0;
    int unsupported = 0;
    int withNewCharacters = 0;
    for (Dialect dialect : DIALECTS) {
      for (int i = 0; i < HIDDEN_PER_DIALECT; i++) {
        Hidden hidden = hidden(random, dialect);
        count++;
        if (hasNewCommentCharacters(hidden.sql())) {
          withNewCharacters++;
        }
        SqlInspection inspection = InspectorCorpus.INSPECTOR.inspect(dialect.type(), hidden.sql());
        if (!hidden.supported()) {
          unsupported++;
        }
        if (inspection.accepted() != hidden.supported()) {
          counterexamples.add(dialect.type() + " :: " + hidden.sql() + " -> " + inspection);
        }
      }
    }

    System.out.println(
        "hidden-side inputs: "
            + count
            + " (unsupported forms "
            + unsupported
            + ", with line-comment break or non-ASCII after --: "
            + withNewCharacters
            + "), counterexamples: "
            + counterexamples.size());
    assertThat(count).isEqualTo(DIALECTS.size() * HIDDEN_PER_DIALECT);
    assertThat(unsupported).isPositive();
    assertThat(withNewCharacters).isPositive();
    assertThat(counterexamples).isEmpty();
  }

  // --- P2-04 cycle 4 (리뷰 A F2·F3, D-C4-1): 이름에 붙은 글자 ---

  private static final int GLUED_PER_DIALECT = 300;
  private static final int NAMES_PER_DIALECT = 300;

  /** 리뷰 A F3 의 서식 문자. */
  private static final List<String> FORMAT_CHARACTERS =
      List.of(
          "\u00AD", "\u180E", "\u200B", "\u200C", "\u200D", "\u200E", "\u2060", "\uFEFF", "\uFFF9");

  /**
   * 방언마다: 이름 바로 뒤에 붙였을 때 서버는 이름 밖(연산자, 구분, DB 링크, 숫자의 끝)으로 읽지만 JSqlParser 는 이름에 삼키는 글(접착제), 그 뒤에 붙일
   * 금지된 것, 서버도 이름의 글자로 읽는 글자(이름 안에 두면 ACCEPT).
   */
  private record GlueDialect(
      DatabaseType type,
      List<String> glues,
      List<String> heads,
      List<String> payloads,
      List<String> nameChars) {}

  private static List<String> withFormatCharacters(String... more) {
    List<String> all = new ArrayList<>(FORMAT_CHARACTERS);
    all.addAll(List.of(more));
    return all;
  }

  private static final List<GlueDialect> GLUE_DIALECTS =
      List.of(
          new GlueDialect(
              DatabaseType.POSTGRESQL,
              List.of("#", "@", "##", "#@"),
              List.of("a", "b1", "1", "x_y"),
              List.of(
                  "pg_sleep(1)",
                  "pg_terminate_backend(1)::int",
                  "nextval('s')",
                  "pg_catalog.pg_sleep(1)",
                  "pg_try_advisory_lock(1)::int",
                  "ts_stat('SELECT 1')"),
              withFormatCharacters("$", "\u00E9", "\u540D")),
          new GlueDialect(
              DatabaseType.ORACLE,
              withFormatCharacters("@"),
              List.of("x", "a1"),
              List.of("FOR UPDATE", "dbms_lock.sleep(1)", "DELETE FROM t", "lnk(1)"),
              List.of("#", "$", "\u00E9", "\u540D")),
          new GlueDialect(
              DatabaseType.MSSQL,
              FORMAT_CHARACTERS,
              List.of("x", "a1", "#t"),
              List.of("SHUTDOWN", "DELETE FROM t", "WITH (TABLOCKX)", "xp_cmdshell('x')"),
              List.of("#", "@", "$", "\u00E9", "\u540D")),
          new GlueDialect(
              DatabaseType.MARIADB,
              List.of("@"),
              List.of("a", "b1", "x_y"),
              List.of("sleep(5)", "get_lock('x', 1)", "mysql.sleep(5)", "benchmark(1, 1)"),
              withFormatCharacters("$", "\u00E9", "\u540D")));

  /** 숫자로 시작하는 낱말: 서버는 숫자와 낱말로 읽는다 (MSSQL·ORACLE·POSTGRESQL, MariaDB 는 지수 숫자만). */
  private static final List<String> NUMBER_GLUES = List.of("1", "12", "0x1F", "1e5");

  /** 이름에 붙인 금지된 것: 어떤 자리에서도 검사기는 ACCEPT 하지 않는다. */
  @Test
  void forbiddenCodeGluedToANameIsNeverAccepted() {
    Random random = new Random(SEED + 3);
    List<String> counterexamples = new ArrayList<>();
    int count = 0;
    int formatCharacterInputs = 0;
    int numberInputs = 0;
    for (GlueDialect dialect : GLUE_DIALECTS) {
      for (int i = 0; i < GLUED_PER_DIALECT; i++) {
        String payload = pick(random, dialect.payloads());
        String glue;
        String head;
        boolean number = dialect.type() != DatabaseType.MARIADB && random.nextInt(5) == 0;
        if (number) {
          head = pick(random, NUMBER_GLUES);
          glue = "";
          numberInputs++;
        } else {
          head = pick(random, dialect.heads());
          glue = pick(random, dialect.glues());
          if (FORMAT_CHARACTERS.contains(glue)) {
            formatCharacterInputs++;
          }
        }
        String glued =
            head + glue + payload.replace(" ", FORMAT_CHARACTERS.contains(glue) ? glue : " ");
        String sql =
            switch (random.nextInt(4)) {
              case 0 -> "SELECT a, " + glued + " FROM t";
              case 1 -> "SELECT a FROM t WHERE " + glued + " IS NULL";
              case 2 -> "SELECT a FROM t " + glued;
              default -> "WITH c AS (SELECT " + glued + " AS v FROM t) SELECT v FROM c";
            };
        count++;
        if (InspectorCorpus.INSPECTOR.inspect(dialect.type(), sql).accepted()) {
          counterexamples.add(dialect.type() + " :: " + sql);
        }
      }
    }
    System.out.println(
        "glued inputs: "
            + count
            + " (format characters "
            + formatCharacterInputs
            + ", number-led "
            + numberInputs
            + "), counterexamples: "
            + counterexamples.size());
    assertThat(count).isEqualTo(GLUE_DIALECTS.size() * GLUED_PER_DIALECT);
    assertThat(formatCharacterInputs).isPositive();
    assertThat(numberInputs).isPositive();
    assertThat(counterexamples).isEmpty();
  }

  /** 서버도 이름의 글자로 읽는 글자만으로 만든 이름은 받는다. 같은 이름에 서버가 받지 않는 글자(접착제) 하나를 넣으면 거부한다 (D-C4-1). */
  @Test
  void namesMadeOfTheDbsNameCharactersAreAcceptedAndOneForeignCharacterIsRejected() {
    Random random = new Random(SEED + 4);
    List<String> counterexamples = new ArrayList<>();
    int accepted = 0;
    int rejected = 0;
    for (GlueDialect dialect : GLUE_DIALECTS) {
      for (int i = 0; i < NAMES_PER_DIALECT; i++) {
        StringBuilder name = new StringBuilder("n");
        int length = 1 + random.nextInt(4);
        for (int k = 0; k < length; k++) {
          name.append(pick(random, dialect.nameChars())).append((char) ('a' + random.nextInt(26)));
        }
        boolean foreign = random.nextBoolean();
        if (foreign) {
          name.insert(1 + random.nextInt(name.length() - 1), pick(random, dialect.glues()));
        }
        String sql =
            switch (random.nextInt(3)) {
              case 0 -> "SELECT " + name + " FROM t";
              case 1 -> "SELECT a AS " + name + " FROM t";
              default -> "SELECT a FROM t WHERE " + name + " = 1";
            };
        SqlInspection inspection = InspectorCorpus.INSPECTOR.inspect(dialect.type(), sql);
        if (foreign) {
          rejected++;
          if (inspection.accepted()) {
            counterexamples.add(dialect.type() + " :: " + sql + " -> " + inspection);
          }
        } else {
          accepted++;
          if (!inspection.accepted()) {
            counterexamples.add(dialect.type() + " :: " + sql + " -> " + inspection);
          }
        }
      }
    }
    System.out.println(
        "name inputs: expected ACCEPT "
            + accepted
            + ", expected reject "
            + rejected
            + ", counterexamples: "
            + counterexamples.size());
    assertThat(accepted).isPositive();
    assertThat(rejected).isPositive();
    assertThat(counterexamples).isEmpty();
  }

  @Test
  void unsafeQuotedIdentifiersAreRejectedNotAccepted() {
    Random random = new Random(SEED + 2);
    int count = 0;
    for (Dialect dialect : DIALECTS) {
      for (Form form : dialect.forms()) {
        if (form.kind() != Kind.IDENTIFIER) {
          continue;
        }
        for (String unsafe : COMMON_NOISE_FORBIDDEN_IN_IDENTIFIERS) {
          String content = pick(random, HIDDEN_PAYLOADS) + " " + unsafe + " x";
          String sql = "SELECT a, 1 AS " + form.render().apply(content) + " FROM t";
          count++;
          assertThat(InspectorCorpus.INSPECTOR.inspect(dialect.type(), sql).accepted())
              .as("%s :: %s", dialect.type(), sql)
              .isFalse();
        }
      }
    }
    assertThat(count).isGreaterThanOrEqualTo(40);
  }
}
