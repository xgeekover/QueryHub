package com.queryhub.adapter.sql;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.AnalyticType;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateUnitExpression;
import net.sf.jsqlparser.expression.HexValue;
import net.sf.jsqlparser.expression.IntervalExpression;
import net.sf.jsqlparser.expression.RowGetExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.SampleClause;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperation;
import net.sf.jsqlparser.statement.select.UnionOp;

/**
 * JSqlParser 와 SQL Server 가 다르게 읽는 글을 막는 두 겹 (P2-05 cycle 3, D-P205-7). MSSQL 에서만 쓰고, {@link
 * SelectShapeRules} 의 다른 규칙이 모두 받은 뒤에 본다. 하나라도 걸리면 검사기는 {@code NOT_SELECT} 로 거부한다.
 *
 * <p>왜: JSqlParser 의 문법은 모든 방언에 하나다. {@code DIV}, {@code XOR}, {@code LIMIT}, {@code REGEXP},
 * {@code INTERVAL} 은 그 문법에서 연산자나 절이지만 T-SQL 에서는 별칭이 될 수 있는 보통 이름이다. T-SQL 은 문장 사이에 구분자가 없어도 된다. 그래서
 * {@code SELECT 1 div EXEC('…')} 를 JSqlParser 는 나눗셈으로, SQL Server 는 별칭 {@code div} 와 다음 문장 {@code
 * EXEC('…')} 로 읽는다. {@code EXEC} 의 글 안에는 어떤 SQL 이든 숨을 수 있다. {@code DIV}, {@code XOR}, {@code
 * LIMIT}, {@code OFFSET}, {@code MINUS} 와 {@code ORDER BY interval} 뒤의 문장이 다음 문장으로 실행되는 것은 SQL
 * Server 2022 (16.0.4335.5) 에서 한 번 관찰했다. 되풀이하는 시험은 없다. 나머지 낱말과 자리는 Microsoft 의 문서에서 추론한 것이다 (사람의 결정
 * R11).
 *
 * <ol>
 *   <li>낱말 ({@link #hasMisplacedReservedWord}): 따옴표 없는 T-SQL 예약어는 SELECT 하나에 필요한 것({@link
 *       #SELECT_WORDS})만 받는다. 문장을 시작할 수 있는 낱말 가운데 SELECT 에도 쓰는 것({@link #CONTEXT_WORDS})은 SELECT 안의
 *       자리에서만 받는다. 예약어 목록에서 허용 목록을 뺀 나머지는 모두 거부하므로, 아무도 분류하지 않은 낱말도 거부된다.
 *   <li>모양 ({@link #hasSqlServerForm}): T-SQL 에 있는 노드({@link #NODES})와 절만 받는다. 이름이 {@code limit} 나
 *       {@code interval} 인 열은 열 노드이므로 받는다.
 * </ol>
 *
 * <p>예약어가 아닌 낱말로 시작하는 T-SQL 문장은 이렇게 걸린다: {@code DISABLE/ENABLE TRIGGER} 는 {@code TRIGGER}, {@code
 * MOVE CONVERSATION … TO} 와 {@code RENAME … TO} 는 {@code TO}, {@code GET CONVERSATION GROUP} 은
 * {@code BY} 없는 {@code GROUP}, {@code COPY INTO} 는 {@code INTO}, {@code EXPLAIN SELECT} 는 자리가 틀린
 * {@code SELECT}. {@code THROW}, {@code SEND}, {@code RECEIVE} 는 앞 문장을 {@code ;} 로 끝내야 한다고 문서가 말하고,
 * 구분자는 렉서가 거부한다. {@code SELECT 1 a THROW 50000, 'x', 1} 이 구문 오류인 것은 같은 서버에서 한 번 관찰했다. {@code SEND}
 * 와 {@code RECEIVE} 는 관찰하지 않았다.
 */
final class SqlServerSelectRules {

  /**
   * SELECT 하나에 필요하고 T-SQL 문장을 시작할 수 없는 예약어. {@code BROWSE} 는 {@code FOR BROWSE}, {@code DEFAULT} 는
   * 표 값 함수의 인자, {@code DOUBLE}·{@code NATIONAL}·{@code PRECISION}·{@code VARYING} 은 {@code CAST} 의
   * 형, {@code INDEX} 는 표 힌트, {@code PLAN} 은 질의 힌트({@code KEEP PLAN})에 쓴다.
   */
  static final Set<String> SELECT_WORDS =
      words(
          """
          ALL AND ANY AS ASC BETWEEN BROWSE BY CASE COALESCE COLLATE CONTAINS CONTAINSTABLE CONVERT
          CROSS CURRENT CURRENT_DATE CURRENT_TIMESTAMP CURRENT_USER DEFAULT DESC DISTINCT DOUBLE
          ELSE ESCAPE EXCEPT EXISTS FOR FREETEXT FREETEXTTABLE FROM FULL HAVING IDENTITYCOL IN
          INDEX INNER INTERSECT IS JOIN LEFT LIKE NATIONAL NOT NULL NULLIF ON OPTION OR ORDER OUTER
          OVER PERCENT PIVOT PLAN PRECISION RIGHT ROWGUIDCOL SEMANTICKEYPHRASETABLE
          SEMANTICSIMILARITYDETAILSTABLE SEMANTICSIMILARITYTABLE SESSION_USER SOME SYSTEM_USER
          TABLESAMPLE THEN TOP TRY_CONVERT UNION UNPIVOT USER VALUES VARYING WHEN WHERE WITHIN
          """);

  /**
   * SELECT 에 필요하지만 문장을 시작하거나 끝낼 수도 있는 예약어. {@link #hasMisplacedReservedWord} 가 자리를 본다.
   *
   * <ul>
   *   <li>{@code SELECT}: 글의 처음, {@code UNION [ALL]}·{@code EXCEPT}·{@code INTERSECT} 의 뒤, 맨 앞의
   *       {@code WITH} 목록 뒤에 한 번, 부분 질의를 여는 {@code (} 의 뒤 ({@link #opensSubquery}).
   *   <li>{@code WITH}: 글의 처음, 또는 {@code (}·{@code TIES}·{@code ROLLUP}·{@code CUBE} 의 앞.
   *   <li>{@code MERGE}: {@code JOIN} 이나 {@code UNION} 의 앞 (예약어는 {@code MERGE} 문장의 표 이름이 될 수 없다).
   *   <li>{@code USE}: 괄호 안에서 {@code (} 나 {@code ,} 의 뒤이고 {@code HINT (} 나 {@code PLAN} 의 앞.
   *   <li>{@code FETCH}: {@code ROW}·{@code ROWS} 의 뒤이고 {@code NEXT}·{@code FIRST} 의 앞.
   *   <li>{@code END}: 열린 {@code CASE} 가 있을 때 ({@code END CONVERSATION} 은 문장이다).
   *   <li>{@code GROUP}: {@code BY} 의 앞이나 {@code WITHIN} 의 뒤 ({@code GET CONVERSATION GROUP} 은
   *       문장이다).
   * </ul>
   */
  static final Set<String> CONTEXT_WORDS = words("SELECT WITH MERGE USE FETCH END GROUP");

  /**
   * {@code (SELECT …)} 바로 앞에 올 수 있는 예약어. 다른 예약어({@code USER}, {@code DESC}, {@code COALESCE})와 이름
   * 뒤의 {@code (SELECT} 는 T-SQL 의 한 문장에 없다: 함수의 인자인 부분 질의에는 괄호가 하나 더 있어야 하고, 문장은 {@code (} 로도 시작할 수
   * 있다.
   */
  private static final Set<String> BEFORE_SUBQUERY =
      words(
          """
          ALL AND ANY AS BETWEEN BY CASE DISTINCT ELSE EXCEPT EXISTS FROM HAVING IN INTERSECT JOIN
          LIKE NOT ON OR PERCENT SELECT SOME THEN TOP UNION WHEN WHERE
          """);

  /**
   * T-SQL 에 있는 노드의 단순 이름. {@link SelectShapeRules#KNOWN_NODES} 의 부분 집합이고, 빠진 것과 그 이유는 {@link
   * #ABSENT_NODES} 에 있다. 시험이 두 목록이 겹치지 않고 합하면 전체인지 본다: 어느 쪽에도 없는 노드는 거부된다.
   */
  static final Set<String> NODES =
      words(
          """
          PlainSelect SetOperationList ParenthesedSelect LateralSubSelect Values WithItem
          UnionOp IntersectOp ExceptOp SelectItem AllColumns AllTableColumns Join JoinHint
          Distinct Top Offset Fetch OrderByElement GroupByElement Pivot UnPivot
          ParenthesedFromItem TableFunction ForClause OptionClause OptionHint SampleClause
          Table Column Database Server Alias AliasColumn SQLServerHints ColDataType
          StringValue LongValue DoubleValue HexValue NullValue BooleanValue DateUnitExpression RowGetExpression
          DateValue TimeValue TimestampValue TimeKeyExpression JdbcNamedParameter UserVariable
          Function AnalyticExpression IntervalExpression IntervalQualifier JsonFunction JsonFunctionExpression JsonKeyValuePair
          JsonAggregateFunction CastExpression TrimFunction TranscodingFunction CaseExpression
          WhenClause CollateExpression TimezoneExpression SignedExpression NotExpression
          AnyComparisonExpression WindowDefinition WindowElement WindowOffset WindowRange
          PartitionByClause OrderByClause ExpressionList ParenthesedExpressionList
          Addition Subtraction Multiplication Division Modulo Concat BitwiseAnd BitwiseOr
          BitwiseXor BitwiseLeftShift BitwiseRightShift AndExpression OrExpression EqualsTo
          NotEqualsTo GreaterThan GreaterThanEquals MinorThan MinorThanEquals Between InExpression
          ExistsExpression LikeExpression IsNullExpression IsDistinctExpression
          """);

  /** T-SQL 에 없어서 MSSQL 에서 받지 않는 노드와 그 이유. */
  static final Map<String, String> ABSENT_NODES =
      Map.ofEntries(
          Map.entry("IntegerDivision", "DIV 는 T-SQL 에서 이름이다"),
          Map.entry("XorExpression", "XOR 는 T-SQL 에서 이름이다"),
          Map.entry("RegExpMatchOperator", "~ 로 비교하는 연산자는 PostgreSQL 것이다 (T-SQL 의 ~ 는 단항)"),
          Map.entry("SimilarToExpression", "SIMILAR TO 가 없다"),
          Map.entry("MemberOfExpression", "MEMBER OF 가 없다"),
          Map.entry("IsBooleanExpression", "IS TRUE / IS FALSE 가 없다"),
          Map.entry("IsUnknownExpression", "IS UNKNOWN 이 없다"),
          Map.entry("JsonOperator", "@>, <@, ?| 같은 연산자는 PostgreSQL 것이다"),
          Map.entry("JsonExpression", "->, ->> 와 a:b 가 없다 (이름 뒤의 : 은 T-SQL 의 레이블이다)"),
          Map.entry("FullTextSearch", "MATCH … AGAINST 는 MariaDB 것이다"),
          Map.entry("OverlapsCondition", "OVERLAPS 가 없다"),
          Map.entry("TSQLLeftJoin", "*= 는 SQL Server 2012 에서 사라졌다"),
          Map.entry("TSQLRightJoin", "=* 는 SQL Server 2012 에서 사라졌다"),
          Map.entry("MinusOp", "MINUS 는 T-SQL 에서 이름이고 뒤의 SELECT 는 다음 문장이다"),
          Map.entry("Limit", "LIMIT 는 T-SQL 에서 이름이다"),
          Map.entry("AllValue", "LIMIT ALL 의 ALL 이다"),
          Map.entry("First", "FIRST n 은 Informix 것이다"),
          Map.entry("Skip", "SKIP n 은 Informix 것이다"),
          Map.entry("Wait", "잠금 절의 WAIT 이다"),
          Map.entry("MySqlSelectIntoClause", "INTO OUTFILE 은 MariaDB 것이다 (먼저 SELECT_INTO)"),
          Map.entry("MySQLIndexHint", "USE/FORCE/IGNORE INDEX 는 MariaDB 것이다"),
          Map.entry("MySQLGroupConcat", "GROUP_CONCAT 의 절은 MariaDB 것이다"),
          Map.entry("PivotXml", "PIVOT XML 은 Oracle 것이다"),
          Map.entry("WithSearchClause", "WITH … SEARCH 가 없다"),
          Map.entry("WithCycleClause", "WITH … CYCLE 이 없다"),
          Map.entry("FunctionAllColumns", "f(x).* 가 없다"),
          Map.entry("HavingClause", "함수 인자 안의 HAVING 이 없다 (GROUP BY 의 HAVING 은 PlainSelect 에 있다)"),
          Map.entry("KeywordArgument", "함수 인자 안의 SEPARATOR 같은 낱말이 없다"),
          Map.entry("NamedExpressionList", "substring(a FROM 1 FOR 2) 가 없다"),
          Map.entry("KeepExpression", "KEEP (DENSE_RANK …) 은 Oracle 것이다"),
          Map.entry("ExtractExpression", "EXTRACT(… FROM …) 이 없다 (DATEPART 를 쓴다)"),
          Map.entry("DateTimeLiteralExpression", "DATE '…' 가 없다 (이름 DATE 와 글 별칭으로 읽는다)"),
          Map.entry("ArrayConstructor", "배열이 없다"),
          Map.entry("ArrayExpression", "배열이 없다"),
          Map.entry("RowConstructor", "ROW(…) 가 없다"),
          Map.entry("OracleHierarchicalExpression", "START WITH … CONNECT BY 가 없다"),
          Map.entry("ConnectByPriorOperator", "PRIOR 는 T-SQL 에서 이름이다"),
          Map.entry("ConnectByRootOperator", "CONNECT_BY_ROOT 는 T-SQL 에서 이름이다"),
          Map.entry("OracleHint", "Oracle 의 힌트다 (파서용 글에는 주석이 없다)"),
          Map.entry("OracleNamedFunctionParameter", "f(a => 1) 이 없다"),
          Map.entry("PostgresNamedFunctionParameter", "f(a := 1) 이 없다"),
          Map.entry("JdbcParameter", "? 는 렉서가 먼저 거부한다"),
          Map.entry("NumericBind", ":1 은 렉서가 먼저 거부한다"),
          Map.entry("VariableAssignment", "@v := 식 은 MariaDB 것이다 (먼저 SELECT_INTO)"),
          Map.entry("NextValExpression", "시퀀스의 다음 값이다 (먼저 FORBIDDEN_FUNCTION)"));

  /**
   * {@link #NODES} 의 필드 가운데 값이 있으면 T-SQL 에 없는 절인 것과 그 이유. 키는 {@link SelectShapeRules#textFieldKey}
   * 와 같은 "선언한 클래스의 단순 이름.필드 이름" 이다. 시험이 {@link #NODES} 의 모든 필드를 이 목록과 T-SQL 에 있는 필드의 목록으로 나누어 본다.
   */
  static final Map<String, String> ABSENT_FIELDS =
      Map.<String, String>ofEntries(
          // SELECT 의 절
          Map.entry("PlainSelect.bigQuerySelectQualifier", "SELECT AS STRUCT / AS VALUE"),
          Map.entry("PlainSelect.lateralViews", "LATERAL VIEW"),
          Map.entry("PlainSelect.preWhere", "PREWHERE"),
          Map.entry("PlainSelect.qualify", "QUALIFY"),
          Map.entry("PlainSelect.optimizeFor", "OPTIMIZE FOR n ROWS"),
          Map.entry("PlainSelect.skip", "SKIP n"),
          Map.entry("PlainSelect.first", "FIRST n / LIMIT n"),
          Map.entry("PlainSelect.mySqlHintStraightJoin", "STRAIGHT_JOIN"),
          Map.entry("PlainSelect.oracleHierarchical", "CONNECT BY"),
          Map.entry("PlainSelect.preferringClause", "PREFERRING"),
          Map.entry("PlainSelect.oracleHint", "Oracle 의 힌트"),
          Map.entry("PlainSelect.mySqlSqlCalcFoundRows", "SQL_CALC_FOUND_ROWS"),
          Map.entry("PlainSelect.mySqlCacheFlag", "SQL_CACHE / SQL_NO_CACHE"),
          Map.entry("PlainSelect.ksqlWindow", "KSQL 의 WINDOW"),
          Map.entry("PlainSelect.emitMode", "EMIT CHANGES"),
          Map.entry("PlainSelect.isUsingFinal", "FROM t FINAL"),
          Map.entry("PlainSelect.isUsingOnly", "FROM ONLY t"),
          Map.entry("PlainSelect.useWithNoLog", "WITH NO LOG"),
          Map.entry("PlainSelect.settings", "SETTINGS"),
          Map.entry("Select.limitBy", "LIMIT n BY"),
          Map.entry("Select.limit", "LIMIT"),
          Map.entry("Select.isolation", "WITH UR / CS / RS / RR"),
          Map.entry("Select.mySqlProcedureAnalyse", "PROCEDURE ANALYSE"),
          Map.entry("Select.oracleSiblings", "ORDER SIBLINGS BY"),
          Map.entry("Select.interpolate", "INTERPOLATE"),
          Map.entry("Select.forMode", "FOR READ ONLY / FETCH ONLY (잠금은 먼저 LOCKING_CLAUSE)"),
          Map.entry("Distinct.onSelectItems", "DISTINCT ON"),
          Map.entry("Distinct.useUnique", "SELECT UNIQUE"),
          Map.entry("Distinct.useDistinctRow", "DISTINCTROW"),
          Map.entry("AllColumns.exceptColumns", "* EXCEPT (…)"),
          Map.entry("AllColumns.exceptKeyword", "* EXCEPT / EXCLUDE"),
          Map.entry("AllColumns.replaceExpressions", "* REPLACE (…)"),
          Map.entry("OrderByElement.nullOrdering", "NULLS FIRST / LAST"),
          Map.entry("OrderByElement.mysqlWithRollup", "ORDER BY … WITH ROLLUP"),
          Map.entry("OrderByElement.withFill", "WITH FILL"),
          Map.entry("GroupByElement.groupBySortDirections", "GROUP BY a DESC"),
          Map.entry("WithItem.recursive", "WITH RECURSIVE"),
          Map.entry("WithItem.materialized", "MATERIALIZED"),
          Map.entry("WithItem.usingNot", "NOT MATERIALIZED"),
          Map.entry("WithItem.withFunctionDeclaration", "WITH FUNCTION"),
          Map.entry("WithItem.searchClause", "SEARCH"),
          Map.entry("WithItem.cycleClause", "CYCLE"),
          // FROM
          Map.entry("Join.usingColumns", "USING (…)"),
          Map.entry("Join.asOf", "ASOF JOIN"),
          Map.entry("Join.natural", "NATURAL JOIN"),
          Map.entry("Join.global", "GLOBAL JOIN"),
          Map.entry("Join.semi", "SEMI JOIN"),
          Map.entry("Join.any", "ANY JOIN"),
          Map.entry("Join.all", "ALL JOIN"),
          Map.entry("Join.straight", "STRAIGHT_JOIN"),
          Map.entry("Join.fetch", "JOIN FETCH"),
          Map.entry("Join.array", "ARRAY JOIN"),
          Map.entry("Join.joinWindow", "WITHIN (…)"),
          Map.entry("Table.mysqlHints", "USE / FORCE / IGNORE INDEX"),
          Map.entry("TableFunction.prefix", "LATERAL"),
          Map.entry("TableFunction.rowsFromFunctions", "ROWS FROM (…)"),
          Map.entry("TableFunction.withClause", "WITH ORDINALITY / WITH OFFSET"),
          Map.entry("LateralSubSelect.prefix", "LATERAL"),
          Map.entry("SampleClause.offsetArgument", "SAMPLE … OFFSET"),
          Map.entry("SampleClause.seedArgument", "SEED (…)"),
          Map.entry("UnPivot.includeNullsSpecified", "INCLUDE / EXCLUDE NULLS"),
          Map.entry("UnPivot.includeNulls", "INCLUDE NULLS"),
          // 함수
          Map.entry("Function.chainedParameters", "f(a)(b)"),
          Map.entry("Function.namedParameters", "f(a FROM b)"),
          Map.entry("Function.unique", "f(UNIQUE a)"),
          Map.entry("Function.havingClause", "f(a HAVING MAX b)"),
          Map.entry("Function.orderByElements", "f(a ORDER BY b) (WITHIN GROUP 을 쓴다)"),
          Map.entry("Function.nullHandling", "f(a IGNORE NULLS) (괄호 밖에 쓴다)"),
          Map.entry("Function.limit", "f(a LIMIT 1)"),
          Map.entry("Function.keep", "KEEP (…)"),
          Map.entry("Function.onOverflowTruncate", "ON OVERFLOW TRUNCATE"),
          Map.entry("Function.extraKeyword", "xmlelement(NAME …) 의 낱말"),
          Map.entry("Function.keywordArguments", "f(a SEPARATOR b)"),
          Map.entry("AnalyticExpression.keep", "KEEP (…)"),
          Map.entry("AnalyticExpression.unique", "f(UNIQUE a)"),
          Map.entry("AnalyticExpression.filterExpression", "FILTER (WHERE …)"),
          Map.entry("AnalyticExpression.funcOrderBy", "f(a ORDER BY b) OVER"),
          Map.entry("AnalyticExpression.onOverflowTruncate", "ON OVERFLOW TRUNCATE"),
          Map.entry("AnalyticExpression.havingClause", "f(a HAVING MAX b)"),
          Map.entry("AnalyticExpression.limit", "f(a LIMIT 1)"),
          Map.entry("AnalyticExpression.keywordArguments", "f(a SEPARATOR b)"),
          Map.entry("FilterOverImpl.filterExpression", "FILTER (WHERE …)"),
          Map.entry("WindowElement.exclusion", "EXCLUDE"),
          Map.entry("CastExpression.columnDefinitions", "CAST(… AS ROW(…))"),
          Map.entry("CastExpression.isImplicitCast", "DATE '…' 꼴의 형 변환"),
          Map.entry("CastExpression.format", "CAST(… FORMAT …)"),
          Map.entry("TranscodingFunction.isTranscodeStyle", "CONVERT(a USING utf8)"),
          // 식
          Map.entry("IntervalQualifier.trailingField", "DAY TO SECOND"),
          Map.entry("IntervalQualifier.leadingFieldPrecision", "DAY(3)"),
          Map.entry("IntervalQualifier.fractionalSecondsPrecision", "SECOND(3)"),
          Map.entry("Column.arrayConstructor", "a[1]"),
          Map.entry("Column.oldOracleJoinSyntax", "(+)"),
          Map.entry("Column.returningReferenceType", "RETURNING 의 OLD / NEW"),
          Map.entry("Column.returningQualifier", "RETURNING 의 OLD / NEW"),
          Map.entry("AllTableColumns.returningReferenceType", "RETURNING 의 OLD / NEW"),
          Map.entry("AllTableColumns.returningQualifier", "RETURNING 의 OLD / NEW"),
          Map.entry("ColDataType.characterSet", "CHARACTER SET"),
          Map.entry("ColDataType.intervalQualifier", "INTERVAL 의 단위"),
          Map.entry("ColDataType.arrayData", "int[]"),
          Map.entry("ColDataType.signedness", "SIGNED / UNSIGNED"),
          Map.entry("ColDataType.zerofill", "ZEROFILL"),
          Map.entry("OldOracleJoinBinaryExpression.oldOracleJoinSyntax", "(+)"),
          Map.entry("OldOracleJoinBinaryExpression.oraclePriorPosition", "PRIOR"),
          Map.entry("InExpression.oldOracleJoinSyntax", "(+)"),
          Map.entry("InExpression.oraclePriorPosition", "PRIOR"),
          Map.entry("InExpression.global", "GLOBAL IN"),
          Map.entry("Between.oraclePriorPosition", "PRIOR"),
          Map.entry("Between.usingSymmetric", "BETWEEN SYMMETRIC"),
          Map.entry("Between.usingAsymmetric", "BETWEEN ASYMMETRIC"),
          Map.entry("LikeExpression.oraclePriorPosition", "PRIOR"),
          Map.entry("LikeExpression.useBinary", "LIKE BINARY"),
          Map.entry("IsNullExpression.oraclePriorPosition", "PRIOR"),
          Map.entry("IsNullExpression.useIsNull", "a ISNULL (ISNULL 은 T-SQL 에서 이름이다)"),
          Map.entry("IsNullExpression.useNotNull", "a NOTNULL (NOTNULL 은 T-SQL 에서 이름이다)"),
          Map.entry("IsDistinctExpression.oraclePriorPosition", "PRIOR"),
          Map.entry("AndExpression.useOperator", "&&"),
          Map.entry("NotExpression.exclamationMark", "!a"));

  private SqlServerSelectRules() {}

  /**
   * 노드가 T-SQL 에 있는 종류이고 T-SQL 에 있는 꼴로 쓰였으면 true. 필드 하나하나는 {@link #isAbsentClause} 가 본다. 여기서는 같은 노드
   * 안에서 낱말이나 다른 절과의 관계로만 갈리는 것을 본다.
   */
  static boolean hasSqlServerForm(Object node) {
    if (!NODES.contains(node.getClass().getSimpleName())) {
      return false;
    }
    if (node instanceof IntervalExpression interval) {
      // INTERVAL 은 T-SQL 에서 이름이다. 그 낱말이 없는 YEAR(d) year 도 이 클래스이고, T-SQL 은 year 를 별칭으로 읽는다.
      return !interval.isUsingIntervalKeyword();
    }
    if (node instanceof RowGetExpression access) {
      // (식).이름 은 없다. 별칭이 날짜 단위인 표의 열(day.a)도 이 클래스다.
      return access.getExpression() instanceof DateUnitExpression;
    }
    if (node instanceof LikeExpression like) {
      // ILIKE, RLIKE, REGEXP, REGEXP_LIKE, SIMILAR TO, MATCH_* 도 이 클래스다.
      return like.getLikeKeyWord() == LikeExpression.KeyWord.LIKE;
    }
    if (node instanceof AnalyticExpression analytic) {
      return analytic.getType() != AnalyticType.FILTER_ONLY
          && (analytic.getNullHandling() == null || analytic.isIgnoreNullsOutside());
    }
    if (node instanceof CastExpression cast) {
      // a::int 는 낱말이 없고, SAFE_CAST 는 다른 DB 의 것이다.
      return "CAST".equalsIgnoreCase(cast.keyword) || "TRY_CAST".equalsIgnoreCase(cast.keyword);
    }
    if (node instanceof SampleClause sample) {
      return sample.getKeyword() == SampleClause.SampleKeyword.TABLESAMPLE;
    }
    if (node instanceof SetOperation operation) {
      // T-SQL 의 집합 연산에 붙는 낱말은 UNION ALL 의 ALL 뿐이다.
      String modifier = operation.getModifier();
      return modifier == null
          || modifier.isBlank()
          || (operation instanceof UnionOp && modifier.strip().equalsIgnoreCase("ALL"));
    }
    if (node instanceof StringValue string) {
      String prefix = string.getPrefix();
      return prefix == null || prefix.isEmpty() || prefix.equalsIgnoreCase("N");
    }
    if (node instanceof HexValue hex) {
      return hex.getValue() != null && hex.getValue().regionMatches(true, 0, "0x", 0, 2);
    }
    if (node instanceof SelectItem<?> item) {
      // SELECT 1 AS x (a): 열의 별칭에는 열 목록이 없다.
      return item.getAlias() == null
          || item.getAlias().getAliasColumns() == null
          || item.getAlias().getAliasColumns().isEmpty();
    }
    if (node instanceof Join join) {
      // APPLY 는 CROSS 나 OUTER 와, OUTER 는 LEFT, RIGHT, FULL, APPLY 와 함께만 쓴다.
      return (!join.isApply() || join.isCross() || join.isOuter())
          && (!join.isOuter()
              || join.isLeft()
              || join.isRight()
              || join.isFull()
              || join.isApply());
    }
    if (node instanceof Select select) {
      return pagingFits(select);
    }
    return true;
  }

  /** OFFSET 은 ORDER BY 뒤에서 ROW 나 ROWS 와 함께만, FETCH 는 OFFSET 뒤에서만 쓴다. */
  private static boolean pagingFits(Select select) {
    if (select.getOffset() == null) {
      return select.getFetch() == null;
    }
    String unit = select.getOffset().getOffsetParam();
    return ("ROW".equalsIgnoreCase(unit) || "ROWS".equalsIgnoreCase(unit))
        && select.getOrderByElements() != null
        && !select.getOrderByElements().isEmpty();
  }

  /** 필드의 값이 T-SQL 에 없는 절이면 true. 값이 없다는 것: null, false, 0, 빈 모음, 이름이 NONE 인 상수. */
  static boolean isAbsentClause(Field field, Object value) {
    return ABSENT_FIELDS.containsKey(SelectShapeRules.textFieldKey(field)) && isPresent(value);
  }

  private static boolean isPresent(Object value) {
    if (value == null
        || Boolean.FALSE.equals(value)
        || (value instanceof Integer number && number == 0)
        || (value instanceof Enum<?> constant && constant.name().equals("NONE"))) {
      return false;
    }
    return !(value instanceof Collection<?> collection) || !collection.isEmpty();
  }

  /** 토큰 하나를 낱말 규칙이 보는 꼴로 바꾼 것. 낱말 여럿인 토큰({@code WITH TIES})은 낱말마다 하나다. */
  private record Word(Kind kind, String text) {

    private enum Kind {
      /** 따옴표 없는 예약어. text 는 목록의 꼴(대문자). */
      RESERVED,
      /** 예약어가 아닌 이름과 따옴표 식별자. text 는 대문자로 바꾼 글. */
      NAME,
      /** 기호, 숫자, 문자열, 매개변수의 이름. */
      OTHER
    }

    static final Word NONE = new Word(Kind.OTHER, "");

    boolean isAny(String... words) {
      return List.of(words).contains(text);
    }
  }

  /**
   * 파서가 읽은 토큰에 SELECT 하나에 있을 수 없는 따옴표 없는 T-SQL 예약어가 있거나, {@link #CONTEXT_WORDS} 의 낱말이 틀린 자리에 있으면
   * true. {@link ParserViewGuard#tokensMatch} 가 true 일 때 부른다. 예약어가 아닌 {@code VALUE} 도 점 없이 {@code
   * (} 앞에 있으면 true 다: 파서는 {@code FROM value (UPDLOCK)} 을 표 힌트가 아니라 값의 목록으로 읽는다.
   *
   * <p>매개변수의 이름({@code :end})은 보지 않는다: 서버에 가는 것은 이름이 아니라 값의 자리다. 단 이름 뒤에 붙은 {@code a:EXEC} 는 매개변수로
   * 보지 않는다: T-SQL 은 {@code a:} 를 레이블로, 뒤의 낱말을 문장의 시작으로 읽을 수 있다 ({@code SELECT 1 a: DELETE FROM t} 가
   * 두 문장인 것은 SQL Server 2022 (16.0.4335.5) 에서 한 번 관찰했다. 되풀이하는 시험은 없다).
   */
  static boolean hasMisplacedReservedWord(Token first) {
    List<Word> words = words(first);
    boolean selectAfterWith = wordAt(words, 0).isAny("WITH");
    int depth = 0;
    int openCases = 0;
    for (int i = 0; i < words.size(); i++) {
      Word word = words.get(i);
      Word previous = wordAt(words, i - 1);
      Word next = wordAt(words, i + 1);
      if (word.kind() != Word.Kind.RESERVED) {
        if (word.isAny("(")) {
          depth++;
        } else if (word.isAny(")")) {
          depth--;
        } else if (word.isAny("VALUE") && next.isAny("(") && !previous.isAny(".")) {
          // FROM value (UPDLOCK): JSqlParser 는 VALUE 를 VALUES 로, T-SQL 은 표 이름과 표 힌트로 읽는다 (R6).
          return true;
        }
        continue;
      }
      boolean fits =
          switch (word.text()) {
            case "SELECT" -> {
              if (previous.isAny("(")) {
                yield opensSubquery(words, i - 1);
              }
              boolean afterWith = selectAfterWith && depth == 0 && previous.isAny(")");
              selectAfterWith &= !afterWith;
              yield i == 0
                  || afterWith
                  || previous.isAny("UNION", "EXCEPT", "INTERSECT")
                  || (previous.isAny("ALL") && wordAt(words, i - 2).isAny("UNION"));
            }
            case "WITH" -> i == 0 || next.isAny("(", "TIES", "ROLLUP", "CUBE");
            case "MERGE" -> next.isAny("JOIN", "UNION");
            case "USE" ->
                depth > 0
                    && previous.isAny("(", ",")
                    && (next.isAny("PLAN")
                        || (next.isAny("HINT") && wordAt(words, i + 2).isAny("(")));
            case "FETCH" -> previous.isAny("ROW", "ROWS") && next.isAny("NEXT", "FIRST");
            case "END" -> openCases-- > 0;
            case "GROUP" -> next.isAny("BY") || previous.isAny("WITHIN");
            case "CASE" -> {
              openCases++;
              yield true;
            }
            default -> SELECT_WORDS.contains(word.text());
          };
      if (!fits) {
        return true;
      }
    }
    return false;
  }

  /**
   * 파서가 16 진 글로 읽은 {@code X'...'} 토큰이 있으면 true (P2-06a, D-P206-11). 뒤에 공백이 있든 없든 같다. true 면 검사기는
   * {@code NOT_SELECT} 로 거부한다. {@code 0x...} 는 같은 종류의 토큰이지만 따옴표가 없어 걸리지 않는다.
   *
   * <p>왜: T-SQL 의 16 진 글은 {@code 0x...} 뿐이고 {@code X'0A'} 는 이름 {@code X} 와 문자열이다. 보통은 문장 객체의
   * 규칙({@link #hasSqlServerForm})이 거부한다. 그러나 JSqlParser 는 {@code f(1).g(X'0A') OVER ()} 와 {@code
   * substring(a FROM X'0A') OVER ()} 의 인자, 두 번 쓴 {@code ORDER BY} 의 앞의 것을 문장 객체에 남기지 않으므로 토큰에서 본다.
   */
  static boolean hasQuotedHexLiteral(Token first) {
    for (Token token = first.next; token != null && token.image != null; token = token.next) {
      if (token.kind == CCJSqlParserConstants.S_HEX && token.image.indexOf('\'') >= 0) {
        return true;
      }
    }
    return false;
  }

  /**
   * {@code open} 자리의 {@code (} 가 T-SQL 에서 부분 질의를 열 수 있으면 true: 앞이 기호나 숫자, {@link #BEFORE_SUBQUERY},
   * 또는 {@code CROSS/OUTER APPLY}, {@code FETCH NEXT/FIRST}, {@code WITH TIES}, 닫는 괄호 뒤에 {@code
   * ROW(S)} 가 오는 {@code OFFSET} 이다.
   */
  private static boolean opensSubquery(List<Word> words, int open) {
    Word opener = wordAt(words, open - 1);
    Word before = wordAt(words, open - 2);
    return switch (opener.kind()) {
      case OTHER -> true;
      case RESERVED -> BEFORE_SUBQUERY.contains(opener.text());
      case NAME ->
          (opener.isAny("APPLY") && before.isAny("CROSS", "OUTER"))
              || (opener.isAny("NEXT", "FIRST") && before.isAny("FETCH"))
              || (opener.isAny("TIES") && before.isAny("WITH"))
              || (opener.isAny("OFFSET")
                  && wordAt(words, close(words, open) + 1).isAny("ROW", "ROWS"));
    };
  }

  /** {@code open} 자리의 {@code (} 를 닫는 {@code )} 의 자리. 없으면 마지막 자리. */
  private static int close(List<Word> words, int open) {
    int depth = 0;
    for (int i = open; i < words.size(); i++) {
      if (words.get(i).isAny("(")) {
        depth++;
      } else if (words.get(i).isAny(")") && --depth == 0) {
        return i;
      }
    }
    return words.size() - 1;
  }

  private static Word wordAt(List<Word> words, int index) {
    return index >= 0 && index < words.size() ? words.get(index) : Word.NONE;
  }

  private static List<Word> words(Token first) {
    List<Word> words = new ArrayList<>();
    Token previous = null;
    for (Token token = first.next;
        token != null && token.kind != CCJSqlParserConstants.EOF;
        token = token.next) {
      if (token.kind == CCJSqlParserConstants.S_QUOTED_IDENTIFIER) {
        words.add(new Word(Word.Kind.NAME, token.image));
      } else if (token.kind == CCJSqlParserConstants.S_CHAR_LITERAL
          || (previous != null && isParameterName(words, previous, token))) {
        words.add(new Word(Word.Kind.OTHER, ""));
      } else {
        for (String piece : token.image.split("\\s+")) {
          words.add(word(token.kind, piece));
        }
      }
      previous = token;
    }
    return words;
  }

  /** 바로 앞에 붙은 {@code :} 가 이름 뒤에 있지 않으면 true ({@code = :end}, {@code (:end}). */
  private static boolean isParameterName(List<Word> words, Token previous, Token token) {
    return previous.image.equals(":")
        && previous.absoluteEnd == token.absoluteBegin
        && wordAt(words, words.size() - 2).kind() != Word.Kind.NAME;
  }

  private static Word word(int kind, String text) {
    String reserved = SelectShapeRules.reservedWord(text);
    if (reserved != null) {
      return new Word(Word.Kind.RESERVED, reserved);
    }
    boolean number =
        kind == CCJSqlParserConstants.S_LONG
            || kind == CCJSqlParserConstants.S_DOUBLE
            || kind == CCJSqlParserConstants.S_HEX;
    // 이름은 글자나 _, #, @ 로 시작한다 (ParserViewGuard.tokenFits 가 그 밖의 시작을 거부했다).
    boolean name =
        !number
            && !text.isEmpty()
            && (Character.isLetterOrDigit(text.codePointAt(0))
                || "_#@".indexOf(text.charAt(0)) >= 0);
    return new Word(name ? Word.Kind.NAME : Word.Kind.OTHER, text.toUpperCase(Locale.ROOT));
  }

  private static Set<String> words(String text) {
    return Set.of(text.strip().split("\\s+"));
  }
}
