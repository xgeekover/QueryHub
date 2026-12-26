package com.queryhub.adapter.metadata.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * AC-10, P1-06 AC3: Flyway 마이그레이션 스크립트(classpath:db/migration)의 규칙. Metadata 저장소는 내장 SQLite
 * 다(ADR-026).
 *
 * <ul>
 *   <li>파일 이름은 {@code V<n>__<lower_snake>.sql} 이고, 버전은 1 부터 빈틈과 중복 없이 이어진다. 하위 디렉터리는 두지 않는다.
 *   <li>모든 CREATE TABLE 은 STRICT 테이블이다(테이블 옵션에 STRICT). 열 형식을 SQLite 가 강제한다.
 *   <li>서버 DB(MySQL 계열) 전용 문법을 쓰지 않는다: ENGINE, CHARSET, CHARACTER SET, COLLATE utf8mb4*,
 *       AUTO_INCREMENT, ON DUPLICATE KEY.
 *   <li>V1 은 app_setting 을 만들고 시드 행을 넣지 않는다.
 *   <li>V2 는 database_connection 과 database_connection_option 을 만들고(P1-08b F1) 시드 행을 넣지 않는다. 원시
 *       JDBC URL 열과 쿼리 제한 시간 열은 없다.
 *   <li>V3 은 sql_definition, sql_definition_version, sql_parameter 와 그 인덱스, 트리거를 만들고(P2-06b AC10)
 *       시드 행을 넣지 않는다. 테이블에는 rowid 가 없고 CHECK 에는 모두 이름이 있다.
 * </ul>
 *
 * <p>검사 함수는 고의로 틀린 입력에서도 실패하는지 같은 클래스에서 확인한다(규칙이 비어 있지 않다는 증거).
 */
class MigrationScriptConventionTest {

  private static final String LOCATION = "db/migration";

  private static final Pattern FILE_NAME =
      Pattern.compile("V([1-9][0-9]*)__([a-z0-9]+(?:_[a-z0-9]+)*)\\.sql");

  private static final Pattern CREATE_TABLE = Pattern.compile("(?is)^\\s*CREATE\\s+TABLE\\b.*");

  private static final Pattern STRICT_OPTION = Pattern.compile("(?i)\\bSTRICT\\b");

  /** 서버 DB(MySQL 계열) 전용 문법. SQLite 에서는 뜻이 없거나 오류다. */
  private static final Pattern SERVER_ONLY_SYNTAX =
      Pattern.compile(
          "(?i)\\bENGINE\\b|\\bCHARSET\\b|\\bCHARACTER\\s+SET\\b|\\bCOLLATE\\s*=?\\s*utf8mb4\\w*"
              + "|\\bAUTO_INCREMENT\\b|\\bON\\s+DUPLICATE\\s+KEY\\b");

  /** 문장을 나누는 데 쓰는 토막: 주석, 문자열, 따옴표 이름, 낱말, 공백, 그 밖의 글자 하나. */
  private static final Pattern TOKEN =
      Pattern.compile(
          "(?s)(?<comment>--[^\\n]*|/\\*.*?(?:\\*/|\\z))"
              + "|'[^']*+(?:''[^']*+)*+'|\"[^\"]*+(?:\"\"[^\"]*+)*+\"|`[^`]*`|\\[[^\\]]*\\]"
              + "|\\w+|\\s+|.");

  /** CREATE 문이 만드는 것: (UNIQUE) 종류와 이름. */
  private static final Pattern CREATED =
      Pattern.compile("(?s)^\\s*CREATE\\s+((?:UNIQUE\\s+)?(?:TABLE|INDEX|TRIGGER)\\s+\\w+).*");

  private static Path migrationDirectory;
  private static List<Path> scripts;

  @BeforeAll
  static void findScripts() throws IOException, URISyntaxException {
    URL url = MigrationScriptConventionTest.class.getClassLoader().getResource(LOCATION);
    assertThat(url).as("classpath:%s 가 있어야 한다", LOCATION).isNotNull();
    assertThat(url.getProtocol()).as("단위 테스트는 디렉터리에서 읽는다").isEqualTo("file");
    migrationDirectory = Path.of(url.toURI());
    try (Stream<Path> entries = Files.walk(migrationDirectory)) {
      scripts = entries.filter(path -> !path.equals(migrationDirectory)).sorted().toList();
    }
  }

  @Test
  void scriptsFollowTheNamingAndVersionConvention() {
    assertThat(scripts).as("마이그레이션이 하나 이상 있어야 한다").isNotEmpty();
    assertThat(scripts)
        .as("하위 디렉터리 없이 일반 파일만 둔다")
        .allSatisfy(
            path -> {
              assertThat(path.getParent()).isEqualTo(migrationDirectory);
              assertThat(Files.isRegularFile(path)).isTrue();
            });
    List<String> names = scripts.stream().map(path -> path.getFileName().toString()).toList();

    assertThat(namingViolations(names)).isEmpty();
    assertThat(names)
        .containsExactly(
            "V1__create_app_setting.sql",
            "V2__create_database_connection.sql",
            "V3__create_sql_definition.sql");
  }

  @Test
  void everyCreateTableIsStrictAndNoServerOnlySyntaxAppears() throws IOException {
    int createTables = 0;
    for (Path script : scripts) {
      String sql = Files.readString(script, StandardCharsets.UTF_8);
      assertThat(strictViolations(sql)).as(script.getFileName().toString()).isEmpty();
      assertThat(serverOnlySyntax(sql)).as(script.getFileName().toString()).isEmpty();
      createTables += createTableStatements(sql).size();
    }
    assertThat(createTables).as("검사한 CREATE TABLE 수 (V1 1 개, V2 2 개, V3 3 개)").isEqualTo(6);
  }

  @Test
  void firstMigrationCreatesAppSettingWithoutSeedRows() throws IOException {
    String sql =
        Files.readString(
            migrationDirectory.resolve("V1__create_app_setting.sql"), StandardCharsets.UTF_8);
    List<String> statements = statements(sql);

    assertThat(statements).hasSize(1);
    assertThat(statements.get(0))
        .containsPattern("(?is)^\\s*CREATE\\s+TABLE\\s+app_setting\\b")
        .containsPattern("setting_key\\s+TEXT NOT NULL COLLATE BINARY")
        .contains("CHECK (length(setting_key) BETWEEN 1 AND 100)")
        .containsPattern("created_at\\s+TEXT NOT NULL\\s+CHECK \\(created_at GLOB ")
        .containsPattern("updated_at\\s+TEXT NOT NULL\\s+CHECK \\(updated_at GLOB ")
        .contains("CONSTRAINT pk_app_setting PRIMARY KEY (setting_key)")
        .containsPattern("\\)\\s*STRICT\\s*$");
    assertThat(statements)
        .noneMatch(statement -> statement.strip().toUpperCase(Locale.ROOT).startsWith("INSERT"));
  }

  @Test
  void secondMigrationCreatesTheTwoConnectionTablesWithoutSeedRows() throws IOException {
    String sql =
        Files.readString(
            migrationDirectory.resolve("V2__create_database_connection.sql"),
            StandardCharsets.UTF_8);
    List<String> statements = statements(sql);

    assertThat(statements).hasSize(2);
    assertThat(statements.get(0))
        .containsPattern("(?is)^\\s*CREATE\\s+TABLE\\s+database_connection\\s*\\(")
        .contains("CONSTRAINT pk_database_connection PRIMARY KEY (connection_id)")
        .contains("CONSTRAINT uq_database_connection_name_key UNIQUE (name_key)")
        .contains("CHECK (database_type IN ('POSTGRESQL', 'MARIADB', 'ORACLE', 'MSSQL'))")
        .contains("CHECK (port BETWEEN 1 AND 65535)")
        .contains("CHECK (connect_timeout_millis BETWEEN 1000 AND 120000)")
        .contains("CHECK (max_pool_size BETWEEN 1 AND 20)")
        .contains("CHECK (enabled IN (0, 1))")
        .contains("CHECK (row_version >= 1)")
        .containsPattern("created_at\\s+TEXT NOT NULL\\s+CHECK \\(created_at GLOB ")
        .containsPattern("updated_at\\s+TEXT NOT NULL\\s+CHECK \\(updated_at GLOB ")
        .containsPattern("\\)\\s*STRICT\\s*$")
        .doesNotContainPattern("(?i)jdbc_url|\\burl\\b|query_timeout");
    assertThat(statements.get(1))
        .containsPattern("(?is)^\\s*CREATE\\s+TABLE\\s+database_connection_option\\s*\\(")
        .contains("PRIMARY KEY (connection_id, option_name)")
        .containsPattern(
            "FOREIGN KEY \\(connection_id\\)\\s+REFERENCES database_connection \\(connection_id\\)"
                + " ON DELETE CASCADE")
        .containsPattern("\\)\\s*STRICT\\s*$");

    String v1 =
        Files.readString(
            migrationDirectory.resolve("V1__create_app_setting.sql"), StandardCharsets.UTF_8);
    assertThat(timestampGlobs(sql))
        .as("V2 의 시각 GLOB 은 V1 과 같다")
        .hasSize(2)
        .containsOnly(timestampGlobs(v1).get(0));
  }

  @Test
  void thirdMigrationCreatesTheSqlDefinitionTablesIndexesAndTriggersWithoutSeedRows()
      throws IOException {
    String sql = script("V3__create_sql_definition.sql");
    List<String> statements = statements(sql);

    // 문장이 모두 CREATE 다: INSERT 도, 트리거 본문에서 잘려 나온 조각도 없다.
    assertThat(statements.stream().map(MigrationScriptConventionTest::created).toList())
        .containsExactly(
            "TABLE sql_definition",
            "UNIQUE INDEX uq_sql_definition_code",
            "INDEX ix_sql_definition_connection",
            "TABLE sql_definition_version",
            "TABLE sql_parameter",
            "TRIGGER tr_sql_definition_insert",
            "TRIGGER tr_sql_definition_update",
            "TRIGGER tr_sql_definition_version_insert",
            "TRIGGER tr_sql_parameter_insert",
            "TRIGGER tr_sql_definition_version_update",
            "TRIGGER tr_sql_parameter_update",
            "TRIGGER tr_sql_definition_version_delete",
            "TRIGGER tr_sql_parameter_delete",
            "TRIGGER tr_database_connection_type",
            "TRIGGER tr_database_connection_id",
            "TRIGGER tr_database_connection_delete",
            "TRIGGER tr_database_connection_insert");
    assertThat(createTableStatements(sql))
        .allSatisfy(
            table -> {
              assertThat(table).containsPattern("\\)\\s*STRICT, WITHOUT ROWID\\s*$");
              String prefix = "CONSTRAINT ck_" + created(table).substring("TABLE ".length()) + "_";
              assertThat(count(table, "\\bCHECK\\s*\\("))
                  .as("CHECK 에는 모두 이름이 있다 (뒤의 마이그레이션이 이름으로 뺀다)")
                  .isPositive()
                  .isEqualTo(count(table, prefix + "[a-z_]+\\s+CHECK\\s*\\("));
            });
    assertThat(statements.stream().filter(statement -> statement.contains("CREATE TRIGGER")))
        .hasSize(12)
        .allSatisfy(
            trigger ->
                assertThat(trigger)
                    .containsPattern(
                        "(?s)\\bBEFORE\\s+(?:INSERT|UPDATE|DELETE)\\b.*\\sON\\s+(\\w+)\\s.*"
                            + "BEGIN\\s+SELECT RAISE\\(ABORT, '\\1: [a-z ]+ refused, [^';]+'\\);\\s+END$"));

    String v2 = script("V2__create_database_connection.sql");
    assertThat(checkOf(sql, "definition_id").replace("definition_id", "connection_id"))
        .as("ID 의 CHECK 는 V2 와 같다")
        .isEqualTo(checkOf(v2, "connection_id"));
    assertThat(checkOf(sql, "database_type"))
        .as("DB 종류의 목록은 V2 와 같다")
        .isEqualTo(checkOf(v2, "database_type"));
    for (String time : List.of("created_at", "saved_at")) {
      assertThat(checkOf(sql, time).replace(time, "created_at"))
          .as("시각의 CHECK 는 V2 와 같다: %s", time)
          .isEqualTo(checkOf(v2, "created_at"));
    }
    for (String flag : List.of("enabled", "required", "multiple")) {
      assertThat(checkOf(sql, flag).replace(flag, "enabled"))
          .as("0/1 열의 CHECK 는 V2 와 같다: %s", flag)
          .isEqualTo(checkOf(v2, "enabled"));
    }
  }

  @Test
  void statementSplitterKeepsTriggerBodiesStringsAndNamesWhole() {
    String sql =
        """
        -- CREATE TRIGGER c BEGIN; it's a comment; END;
        CREATE TABLE t (a TEXT DEFAULT 'x;y -- ''z''') STRICT; /* 'a; END;
        */ CREATE TRIGGER r BEFORE DELETE ON t
        WHEN CASE WHEN OLD.a = ';' THEN 1 ELSE 0 END
        BEGIN
          -- END;
          SELECT CASE WHEN OLD.a = 'END;' THEN RAISE(ABORT, 'no; END; it''s /* kept */') END;
          INSERT INTO t VALUES (";"); /* ; END; */
        end;
        CREATE TEMP TRIGGER s AFTER INSERT ON t BEGIN SELECT 1; END;
        CREATE INDEX trigger_a ON t (a);
        SELECT [;], `;` FROM t
        """;

    List<String> statements = statements(sql);

    assertThat(statements).hasSize(5);
    assertThat(statements.get(0).strip())
        .isEqualTo("CREATE TABLE t (a TEXT DEFAULT 'x;y -- ''z''') STRICT");
    assertThat(statements.get(1).strip())
        .startsWith("CREATE TRIGGER r BEFORE DELETE")
        .contains("RAISE(ABORT, 'no; END; it''s /* kept */') END;")
        .contains("VALUES (\";\");")
        .doesNotContain("-- END")
        .endsWith("end");
    assertThat(statements.get(2).strip())
        .isEqualTo("CREATE TEMP TRIGGER s AFTER INSERT ON t BEGIN SELECT 1; END");
    assertThat(statements.get(3).strip()).isEqualTo("CREATE INDEX trigger_a ON t (a)");
    assertThat(statements.get(4).strip()).isEqualTo("SELECT [;], `;` FROM t");
    // 트리거 뒤의 테이블도 규칙을 지나치지 못한다.
    assertThat(
            strictViolations(
                "CREATE TRIGGER r AFTER INSERT ON t BEGIN SELECT ';END;'; END;"
                    + " CREATE TABLE u (id INTEGER);"))
        .hasSize(1);
    // END 가 없는 트리거는 뒤의 문장을 삼킨다. 만드는 것의 목록이 달라지므로 드러난다.
    assertThat(statements("CREATE TRIGGER r AFTER INSERT ON t BEGIN SELECT 1; SELECT 2; SELECT 3;"))
        .hasSize(1);
  }

  @Test
  void namingCheckRejectsBadNamesGapsAndDuplicates() {
    assertThat(namingViolations(List.of("V1__a.sql", "V2__b_c.sql"))).isEmpty();

    assertThat(namingViolations(List.of("V1__Create_Table.sql"))).hasSize(1);
    assertThat(namingViolations(List.of("V1_create.sql"))).hasSize(1);
    assertThat(namingViolations(List.of("V0__zero.sql"))).isNotEmpty();
    assertThat(namingViolations(List.of("V01__padded.sql"))).isNotEmpty();
    assertThat(namingViolations(List.of("R__repeatable.sql"))).isNotEmpty();
    assertThat(namingViolations(List.of("V1__a.sql", "notes.txt"))).hasSize(1);
    assertThat(namingViolations(List.of("V1__a.sql", "V3__c.sql"))).hasSize(1);
    assertThat(namingViolations(List.of("V2__b.sql"))).hasSize(1);
    assertThat(namingViolations(List.of("V1__a.sql", "V1__b.sql"))).isNotEmpty();
  }

  @Test
  void strictCheckRejectsTablesWithoutTheStrictOption() {
    assertThat(strictViolations("CREATE TABLE t (id INTEGER NOT NULL) STRICT;")).isEmpty();
    assertThat(strictViolations("CREATE TABLE t (id INTEGER NOT NULL) WITHOUT ROWID, STRICT;"))
        .isEmpty();

    assertThat(strictViolations("CREATE TABLE t (id INTEGER NOT NULL);")).hasSize(1);
    // 열 이름이나 주석 안의 STRICT 는 인정하지 않는다.
    assertThat(strictViolations("CREATE TABLE t (strict INTEGER NOT NULL);")).hasSize(1);
    assertThat(strictViolations("CREATE TABLE t (id INTEGER) -- STRICT\n;")).hasSize(1);
    assertThat(strictViolations("CREATE TABLE a (id INTEGER) STRICT; CREATE TABLE b (id INTEGER);"))
        .hasSize(1);
  }

  @Test
  void serverOnlySyntaxCheckFindsEachForbiddenForm() {
    assertThat(serverOnlySyntax("CREATE TABLE t (k TEXT COLLATE BINARY) STRICT;")).isEmpty();

    assertThat(serverOnlySyntax("CREATE TABLE t (id INT) ENGINE=InnoDB;")).hasSize(1);
    assertThat(serverOnlySyntax("CREATE TABLE t (id INT) DEFAULT CHARSET=latin1;")).hasSize(1);
    assertThat(serverOnlySyntax("CREATE TABLE t (k VARCHAR(10) CHARACTER SET x);")).hasSize(1);
    assertThat(serverOnlySyntax("CREATE TABLE t (k TEXT COLLATE utf8mb4_bin);")).hasSize(1);
    assertThat(serverOnlySyntax("CREATE TABLE t (id INT AUTO_INCREMENT);")).hasSize(1);
    assertThat(serverOnlySyntax("INSERT INTO t (k) VALUES ('a') ON DUPLICATE KEY UPDATE k = 'a';"))
        .hasSize(1);
    // 주석은 검사하지 않는다.
    assertThat(serverOnlySyntax("-- ENGINE=InnoDB\nCREATE TABLE t (id INTEGER) STRICT;")).isEmpty();
  }

  /** 파일 이름 목록의 규칙 위반을 돌려준다: 형식, 1 부터 이어지는 고유 버전. */
  static List<String> namingViolations(List<String> names) {
    List<String> violations = new ArrayList<>();
    Set<Long> versions = new TreeSet<>();
    for (String name : names) {
      Matcher matcher = FILE_NAME.matcher(name);
      if (!matcher.matches()) {
        violations.add(name + ": V<n>__<lower_snake>.sql 형식이 아니다");
        continue;
      }
      long version = Long.parseLong(matcher.group(1));
      if (!versions.add(version)) {
        violations.add(name + ": 버전 " + version + " 이 중복된다");
      }
    }
    long expected = 1;
    for (long version : versions) {
      if (version != expected) {
        violations.add("버전이 1 부터 이어지지 않는다: V" + expected + " 가 없다 (다음 버전 V" + version + ")");
        break;
      }
      expected++;
    }
    return violations;
  }

  /** CREATE TABLE 문마다 테이블 옵션(마지막 닫는 괄호 뒤)에 STRICT 가 있는지 본다. */
  static List<String> strictViolations(String sql) {
    List<String> violations = new ArrayList<>();
    for (String statement : createTableStatements(sql)) {
      String options = statement.substring(statement.lastIndexOf(')') + 1);
      if (!STRICT_OPTION.matcher(options).find()) {
        violations.add("CREATE TABLE 은 STRICT 테이블이어야 한다: " + statement.strip());
      }
    }
    return violations;
  }

  /** 주석을 뺀 문장마다 서버 DB 전용 문법을 찾는다. */
  static List<String> serverOnlySyntax(String sql) {
    List<String> found = new ArrayList<>();
    for (String statement : statements(sql)) {
      Matcher matcher = SERVER_ONLY_SYNTAX.matcher(statement);
      if (matcher.find()) {
        found.add("SQLite 에 없는 서버 DB 전용 문법(" + matcher.group() + "): " + statement.strip());
      }
    }
    return found;
  }

  /** 주석을 뺀 SQL 에서 created_at, updated_at 의 GLOB 패턴들. */
  private static List<String> timestampGlobs(String sql) {
    Matcher matcher =
        Pattern.compile("(?:created_at|updated_at) GLOB '([^']*)'")
            .matcher(String.join(";", statements(sql)));
    List<String> globs = new ArrayList<>();
    while (matcher.find()) {
      globs.add(matcher.group(1));
    }
    return globs;
  }

  private static List<String> createTableStatements(String sql) {
    return statements(sql).stream().filter(s -> CREATE_TABLE.matcher(s).matches()).toList();
  }

  private static String script(String name) throws IOException {
    return Files.readString(migrationDirectory.resolve(name), StandardCharsets.UTF_8);
  }

  /** CREATE 문이 만드는 것 (예: "TABLE app_setting"). CREATE 문이 아니면 문장 그대로. */
  private static String created(String statement) {
    Matcher matcher = CREATED.matcher(statement);
    return matcher.matches() ? matcher.group(1).replaceAll("\\s+", " ") : statement;
  }

  /** 열 이름으로 시작하거나 그 열의 길이로 시작하는 CHECK 의 식 (공백을 하나로 줄인 글). 스크립트에 하나만 있거나 모두 같아야 한다. */
  private static String checkOf(String sql, String column) {
    String text = String.join(";", statements(sql)).replaceAll("\\s+", " ");
    Matcher start =
        Pattern.compile("CHECK \\((?=(?:length\\(CAST\\()?" + column + " )").matcher(text);
    Set<String> found = new TreeSet<>();
    while (start.find()) {
      int depth = 1;
      int end = start.end();
      while (depth > 0) {
        char c = text.charAt(end++);
        depth += c == '(' ? 1 : c == ')' ? -1 : 0;
      }
      found.add(text.substring(start.end(), end - 1));
    }
    assertThat(found).as("%s 의 CHECK", column).hasSize(1);
    return found.iterator().next();
  }

  private static int count(String text, String regex) {
    return (int) Pattern.compile(regex).matcher(text).results().count();
  }

  /**
   * 주석을 지우고 세미콜론으로 나눈 비어 있지 않은 문장들. 문자열과 따옴표 이름 안의 세미콜론에서는 나누지 않는다. CREATE TRIGGER 는 본문의 세미콜론을 지나,
   * 세미콜론 바로 뒤에 온 END 의 세미콜론에서 끝난다 (CASE 의 END 앞에는 세미콜론이 올 수 없다).
   */
  private static List<String> statements(String sql) {
    List<String> statements = new ArrayList<>();
    StringBuilder statement = new StringBuilder();
    List<String> tokens = new ArrayList<>();
    Matcher matcher = TOKEN.matcher(sql);
    while (matcher.find()) {
      String token = matcher.group();
      if (matcher.group("comment") != null) {
        statement.append(' ');
      } else if (token.equals(";") && !isOpenTrigger(tokens)) {
        addStatement(statements, statement);
        tokens.clear();
      } else {
        statement.append(token);
        if (!token.isBlank()) {
          tokens.add(token.toUpperCase(Locale.ROOT));
        }
      }
    }
    addStatement(statements, statement);
    return statements;
  }

  /** 지금까지의 토막이 CREATE TRIGGER 이고 아직 "; END" 로 끝나지 않았으면 true. */
  private static boolean isOpenTrigger(List<String> tokens) {
    int size = tokens.size();
    boolean trigger =
        size > 2
            && tokens.get(0).equals("CREATE")
            && (tokens.get(1).equals("TRIGGER")
                || (tokens.get(1).startsWith("TEMP") && tokens.get(2).equals("TRIGGER")));
    return trigger && !(tokens.get(size - 1).equals("END") && tokens.get(size - 2).equals(";"));
  }

  private static void addStatement(List<String> statements, StringBuilder statement) {
    if (!statement.toString().isBlank()) {
      statements.add(statement.toString());
    }
    statement.setLength(0);
  }
}
