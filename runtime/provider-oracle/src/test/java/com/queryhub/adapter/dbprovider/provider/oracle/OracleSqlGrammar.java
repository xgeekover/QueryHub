package com.queryhub.adapter.dbprovider.provider.oracle;

import java.util.SplittableRandom;

/**
 * 괄호의 짝이 맞는 Oracle 의 SELECT 하나를 만드는 생성기 (P2-07a, 둘째 리뷰의 A2-R4). 같은 시드는 같은 글이다. JSON 의 낱말, JSON 함수
 * 안의 JSON 함수, 따옴표로 싼 함수, 대괄호, DDL 의 낱말과 같은 열 이름, 주석을 섞는다. Oracle 이 받는 SQL 만 만들지는 않는다: 드라이버의 읽기를 견주는
 * 데는 괄호와 낱말의 차례만 중요하다.
 */
final class OracleSqlGrammar {

  private static final String[] GAPS = {
    "",
    "",
    "",
    " ",
    " ",
    "\n",
    "  ",
    "\t",
    "\n   ",
    "\r\n ",
    " ",
    " -- c, x\n",
    " -- c\n  ",
    "/* c ' */",
    " /* ( */ "
  };

  private static final String[] BLANKS = {" ", " ", "\n", "  ", " -- c, x\n  ", " /* c */ ", "\t"};

  private static final String[] WORDS = {
    "x",
    "a",
    "j",
    "js",
    "json",
    "json_",
    "JSON_OBJECT",
    "jsonjson",
    "t.json",
    "json.x",
    "a.b",
    "n",
    "u",
    "q",
    "json_objectx",
    "xjson",
    "한",
    "json𠀀",
    "\"f\"",
    "\"json\"",
    "t.j",
    "analyze",
    "comment"
  };

  private static final String[] LITERALS = {
    "'k'", "'a''b'", "N'x'", "U'x'", "q'[x]'", "nq'(:x)'", "''", "'--'", "'('", "1", "1.5", "q'!'!'"
  };

  private static final String[] PARAMETERS = {":p", ":q", ":n1", ":p "};

  private static final String[] OPERATORS = {
    "||", "||", "+", "-", "*", "/", "=", " = ", " || ", "<", " AND x=", " LIKE "
  };

  private static final String[] FUNCTIONS = {
    "f",
    "NVL",
    "JSON",
    "json",
    "JSON_ARRAY",
    "jsonjson",
    "JSON_OBJECT",
    "COALESCE",
    "t.json",
    "\"f\"",
    "UPPER"
  };

  private static final String[] KEYS = {"'k'", "'k'", "'a''b'", ":k", "k", "\"k\"", "KEY 'k'"};
  private static final String[] KEY_ENDS = {": ", " : ", " VALUE ", " VALUE ", " VALUE -- c\n  "};

  private final SplittableRandom random;
  private int budget;
  private int json;
  private int deepestJson;

  OracleSqlGrammar(long seed) {
    random = new SplittableRandom(seed);
    budget = 6 + random.nextInt(14);
  }

  /** 만든 글에서 JSON_OBJECT 가 가장 깊이 겹친 수. */
  int deepestJson() {
    return deepestJson;
  }

  String select() {
    StringBuilder sql = new StringBuilder("SELECT ").append(expression());
    if (random.nextInt(2) == 0) {
      sql.append(pick(" AS j", " j", " AS x1", " \"q\"", " js"));
    }
    for (int more = random.nextInt(3); more > 0; more--) {
      sql.append(gap()).append(',').append(gap()).append(expression());
    }
    sql.append(pick(BLANKS)).append("FROM t");
    if (random.nextInt(3) > 0) {
      sql.append(" WHERE ").append(expression()).append(" = ").append(pick(PARAMETERS));
      sql.append(pick("", " -- c, x\n AND ", " -- c, x\n  AND ", "\n AND ")).append("x=");
      sql.append(expression());
    }
    return sql.toString();
  }

  private String expression() {
    if (--budget <= 0) {
      return random.nextInt(2) == 0 ? pick(PARAMETERS) : pick(WORDS);
    }
    return switch (random.nextInt(12)) {
      case 0 -> pick(WORDS);
      case 1 -> pick(LITERALS);
      case 2 -> pick(PARAMETERS);
      case 3 -> expression() + gap() + pick(OPERATORS) + gap() + expression();
      case 4 -> "(" + gap() + expression() + gap() + ")";
      case 5 -> pick(FUNCTIONS) + pick("", " ") + "(" + gap() + list() + gap() + ")";
      case 6, 7, 8 -> jsonObject();
      case 9 -> expression() + " IN (" + gap() + ":ids" + gap() + ")";
      case 10 ->
          pick("(SELECT ", "(SELECT /*+ ? '(' */ ")
              + expression()
              + " FROM t WHERE a="
              + list()
              + ")";
      default -> pick("a", "json", "") + "[" + list() + "]";
    };
  }

  private String jsonObject() {
    deepestJson = Math.max(deepestJson, ++json);
    StringBuilder object = new StringBuilder("JSON_OBJECT(");
    for (int pair = random.nextInt(3); pair >= 0; pair--) {
      object.append(pick(KEYS)).append(pick(KEY_ENDS)).append(expression()).append(gap());
      object.append(pair > 0 ? "," : ")").append(pair > 0 ? gap() : "");
    }
    json--;
    return object.toString();
  }

  private String list() {
    StringBuilder list = new StringBuilder(expression());
    for (int more = random.nextInt(3); more > 0; more--) {
      list.append(gap()).append(',').append(gap()).append(expression());
    }
    return list.toString();
  }

  private String gap() {
    return pick(GAPS);
  }

  private String pick(String... choices) {
    return choices[random.nextInt(choices.length)];
  }
}
