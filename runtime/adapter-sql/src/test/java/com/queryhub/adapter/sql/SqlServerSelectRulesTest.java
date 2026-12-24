package com.queryhub.adapter.sql;

import static com.queryhub.adapter.sql.InspectorCorpus.INSPECTOR;
import static com.queryhub.domain.sql.SqlRejectionReason.NOT_SELECT;
import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * SQL Server 의 두 겹(D-P205-7)의 분류와 규칙 하나하나: 예약어, 노드, 필드가 모두 분류되어 있고, 낱말의 겹과 모양의 겹이 저마다 혼자서도 막는다. 두
 * 겹을 함께 훑는 것은 {@link SecondStatementSweepTest} 다.
 */
class SqlServerSelectRulesTest {

  private static final DatabaseType MS = DatabaseType.MSSQL;

  /**
   * T-SQL 에 있는 절을 담는 필드의 사본. {@link SqlServerSelectRules#NODES} 의 필드는 모두 여기나 {@link
   * SqlServerSelectRules#ABSENT_FIELDS} 에 있어야 한다: 파서를 올려 새 필드가 생기면 시험이 실패하고 사람이 분류한다.
   */
  private static final Set<String> FIELDS_OF_T_SQL =
      Set.of(
          """
          Alias.aliasColumns Alias.name Alias.useAs AliasColumn.colDataType AliasColumn.name
          AllTableColumns.table AnalyticExpression.allColumns AnalyticExpression.defaultValue
          AnalyticExpression.distinct AnalyticExpression.expression
          AnalyticExpression.ignoreNullsOutside AnalyticExpression.name
          AnalyticExpression.nullHandling AnalyticExpression.offset AnalyticExpression.type
          AnalyticExpression.windowDef AnalyticExpression.windowName AnyComparisonExpression.anyType
          AnyComparisonExpression.select Between.betweenExpressionEnd Between.betweenExpressionStart
          Between.leftExpression Between.not BinaryExpression.leftExpression
          BinaryExpression.rightExpression BooleanValue.value CaseExpression.elseExpression
          CaseExpression.switchExpression CaseExpression.usingBrackets CaseExpression.whenClauses
          CastExpression.colDataType CastExpression.keyword CastExpression.leftExpression
          ColDataType.argumentsStringList ColDataType.dataType ColDataType.nationalCharacterType
          ColDataType.precision ColDataType.scale ColDataType.typeModifiers
          ColDataType.xmlTypeModifier CollateExpression.collate CollateExpression.leftExpression
          Column.columnName Column.commentText Column.resolvedTable Column.table
          Column.tableDelimiter ComparisonOperator.operator Database.databaseName Database.server
          DateUnitExpression.type DateValue.value DoubleValue.stringValue DoubleValue.value
          ExistsExpression.not ExistsExpression.rightExpression Fetch.expression
          Fetch.fetchParameters Fetch.isFetchParamFirst FilterOverImpl.analyticType
          FilterOverImpl.orderBy FilterOverImpl.partitionBy FilterOverImpl.windowElement
          ForClause.forOption Function.allColumns Function.attributeColumn
          Function.attributeExpression Function.distinct Function.ignoreNullsOutside
          Function.isEscaped Function.nameparts Function.parameters
          GroupByElement.groupByExpressions GroupByElement.groupingSets
          GroupByElement.mysqlWithRollup HexValue.value InExpression.leftExpression InExpression.not
          InExpression.rightExpression IntervalExpression.expression
          IntervalExpression.intervalKeyword IntervalExpression.intervalQualifier
          IntervalExpression.intervalType IntervalExpression.parameter
          IntervalQualifier.leadingField IsDistinctExpression.not IsNullExpression.leftExpression
          IsNullExpression.not JdbcNamedParameter.name JdbcNamedParameter.parameterCharacter
          Join.apply Join.cross Join.fromItem Join.full Join.inner Join.joinHint Join.left
          Join.onExpressions Join.outer Join.right Join.simple JoinHint.keyword JoinHint.position
          JsonAggregateFunction.expression JsonAggregateFunction.expressionOrderBy
          JsonAggregateFunction.functionType JsonAggregateFunction.key
          JsonAggregateFunction.onNullType JsonAggregateFunction.uniqueKeysType
          JsonAggregateFunction.usingFormatJson JsonAggregateFunction.usingKeyKeyword
          JsonAggregateFunction.usingValueKeyword JsonAggregateFunction.value
          JsonFunction.additionalQueryPathArguments JsonFunction.expressions
          JsonFunction.functionType JsonFunction.inputExpression JsonFunction.isStrict
          JsonFunction.jsonPathExpression JsonFunction.keyValuePairs JsonFunction.onEmptyBehavior
          JsonFunction.onErrorBehavior JsonFunction.onNullType JsonFunction.passingExpressions
          JsonFunction.quotesOnScalarString JsonFunction.quotesType JsonFunction.returningEncoding
          JsonFunction.returningFormatJson JsonFunction.returningType JsonFunction.scalarsType
          JsonFunction.uniqueKeysType JsonFunction.wrapperArray JsonFunction.wrapperMode
          JsonFunction.wrapperType JsonFunctionExpression.encoding JsonFunctionExpression.expression
          JsonFunctionExpression.usingFormatJson JsonKeyValuePair.encoding JsonKeyValuePair.key
          JsonKeyValuePair.separator JsonKeyValuePair.usingFormatJson
          JsonKeyValuePair.usingKeyKeyword JsonKeyValuePair.value LikeExpression.escapeExpression
          LikeExpression.likeKeyWord LikeExpression.not LongValue.stringValue
          NotExpression.expression Offset.offsetExpression Offset.offsetParam
          OptionClause.optionHints OptionHint.name OptionHint.parameters OptionHint.useEquals
          OptionHint.value OrderByClause.orderByElements OrderByElement.asc
          OrderByElement.ascDescPresent OrderByElement.expression ParenthesedFromItem.alias
          ParenthesedFromItem.fromItem ParenthesedFromItem.joins ParenthesedFromItem.pivot
          ParenthesedFromItem.sampleClause ParenthesedFromItem.unPivot ParenthesedSelect.alias
          ParenthesedSelect.pivot ParenthesedSelect.sampleClause ParenthesedSelect.select
          ParenthesedSelect.unPivot PartitionByClause.brackets Pivot.alias Pivot.forColumns
          Pivot.functionItems Pivot.multiInItems Pivot.singleInItems PlainSelect.distinct
          PlainSelect.forXmlPath PlainSelect.fromItem PlainSelect.groupBy PlainSelect.having
          PlainSelect.intoTables PlainSelect.intoTempTable PlainSelect.joins
          PlainSelect.mySqlSelectIntoClause PlainSelect.selectItems PlainSelect.top
          PlainSelect.where PlainSelect.windowDefinitions RowGetExpression.columnName
          RowGetExpression.expression SQLServerHints.indexName SQLServerHints.noLock
          SampleClause.argumentInBrackets SampleClause.keyword SampleClause.method
          SampleClause.percentageArgument SampleClause.percentageUnit SampleClause.repeatArgument
          Select.alias Select.fetch Select.forClause Select.forUpdateBeforeOrderBy
          Select.forUpdateTables Select.noWait Select.offset Select.option Select.orderByElements
          Select.pivot Select.skipLocked Select.unPivot Select.wait Select.withItemsList
          SelectItem.alias SelectItem.expression Server.instanceName Server.serverName
          Server.simpleName SetOperation.modifier SetOperation.type SetOperationList.operations
          SetOperationList.orderByElements SetOperationList.selects SignedExpression.expression
          SignedExpression.sign StringValue.prefix StringValue.quoteStr StringValue.value
          Table.alias Table.partDelimiters Table.partItems Table.pivot Table.resolvedTable
          Table.sampleClause Table.sqlServerHints Table.tableVariable Table.timeTravelStr
          Table.timeTravelStrAfterAlias Table.unpivot TableFunction.alias TableFunction.function
          TableFunction.pivot TableFunction.unPivot TimeKeyExpression.stringValue TimeValue.value
          TimestampValue.rawValue TimestampValue.value TimezoneExpression.leftExpression
          TimezoneExpression.timezoneExpressions Top.expression Top.hasParenthesis Top.isPercentage
          Top.isWithTies TranscodingFunction.colDataType TranscodingFunction.expression
          TranscodingFunction.keyword TranscodingFunction.transcodingName TrimFunction.expression
          TrimFunction.fromExpression TrimFunction.isUsingFromKeyword TrimFunction.trimSpecification
          UnPivot.alias UnPivot.unpivotClause UnPivot.unpivotForClause UnPivot.unpivotInClause
          UserVariable.doubleAdd UserVariable.name Values.alias Values.expressions
          WhenClause.thenExpression WhenClause.whenExpression WindowDefinition.orderBy
          WindowDefinition.partitionBy WindowDefinition.windowElement WindowDefinition.windowName
          WindowElement.offset WindowElement.range WindowElement.type WindowOffset.expression
          WindowOffset.type WindowRange.end WindowRange.start WithItem.alias WithItem.statement
          WithItem.withItemList
          """
              .strip()
              .split("\\s+"));

  /**
   * SELECT 하나에 필요한 예약어 76 개의 사본. 운영 목록({@link SqlServerSelectRules#SELECT_WORDS})과 따로 적었다: 문장을 시작하는
   * 낱말을 한쪽에만 더하면 시험이 실패한다 (review B3-R2).
   */
  private static final Set<String> WORDS_OF_A_SELECT =
      Set.of(
          """
          ALL AND ANY AS ASC BETWEEN BROWSE BY CASE COALESCE COLLATE CONTAINS CONTAINSTABLE
          CONVERT CROSS CURRENT CURRENT_DATE CURRENT_TIMESTAMP CURRENT_USER DEFAULT DESC
          DISTINCT DOUBLE ELSE ESCAPE EXCEPT EXISTS FOR FREETEXT FREETEXTTABLE FROM FULL HAVING
          IDENTITYCOL IN INDEX INNER INTERSECT IS JOIN LEFT LIKE NATIONAL NOT NULL NULLIF ON
          OPTION OR ORDER OUTER OVER PERCENT PIVOT PLAN PRECISION RIGHT ROWGUIDCOL
          SEMANTICKEYPHRASETABLE SEMANTICSIMILARITYDETAILSTABLE SEMANTICSIMILARITYTABLE
          SESSION_USER SOME SYSTEM_USER TABLESAMPLE THEN TOP TRY_CONVERT UNION UNPIVOT USER
          VALUES VARYING WHEN WHERE WITHIN
          """
              .strip()
              .split("\\s+"));

  /** 자리를 보고 받는 예약어 7 개의 사본. */
  private static final Set<String> WORDS_WITH_A_CONTEXT =
      Set.of("SELECT", "WITH", "MERGE", "USE", "FETCH", "END", "GROUP");

  /** 허용 목록은 사본과 같고 모두 예약어다. 나머지 예약어는 따로 분류하지 않아도 거부된다. */
  @Test
  void everyReservedWordIsAllowedInAContextOrRefused() {
    assertThat(SqlServerSelectRules.SELECT_WORDS).isEqualTo(WORDS_OF_A_SELECT).hasSize(76);
    assertThat(SqlServerSelectRules.CONTEXT_WORDS).isEqualTo(WORDS_WITH_A_CONTEXT).hasSize(7);
    assertThat(SelectShapeRules.TSQL_RESERVED_KEYWORDS)
        .containsAll(WORDS_OF_A_SELECT)
        .containsAll(WORDS_WITH_A_CONTEXT);
    assertThat(WORDS_OF_A_SELECT).doesNotContainAnyElementsOf(WORDS_WITH_A_CONTEXT);
    SoftAssertions softly = new SoftAssertions();
    for (String word : SelectShapeRules.TSQL_RESERVED_KEYWORDS) {
      boolean allowed = WORDS_OF_A_SELECT.contains(word);
      for (String spelling : List.of(word, word.toLowerCase(Locale.ROOT))) {
        softly
            .assertThat(misplaced("a " + spelling + " ( 1"))
            .as(spelling)
            .isEqualTo(!allowed && !word.equals("WITH"));
      }
      softly.assertThat(misplaced("a [" + word + "] \"" + word + "\" '" + word + "'")).isFalse();
      softly.assertThat(misplaced("a = :" + word)).as(":%s", word).isFalse();
    }
    softly.assertAll();
  }

  /** 문장을 시작할 수 있는 낱말은 SELECT 안의 자리에서만 받는다. 글은 토큰으로만 나눈다 (파싱하지 않는다). */
  @Test
  void aWordThatCanStartAStatementIsAllowedOnlyInItsSelectContext() {
    SoftAssertions softly = new SoftAssertions();
    for (String sql :
        List.of(
            "SELECT a FROM t INNER MERGE JOIN u",
            "a OPTION (MERGE JOIN, MERGE UNION)",
            "a OPTION (USE HINT('x'))",
            "a OPTION (MAXDOP 1, USE PLAN N'x')",
            "a OFFSET 5 ROWS FETCH NEXT 1 ROW ONLY",
            "a OFFSET 1 ROW FETCH FIRST 1 ROW ONLY",
            "CASE WHEN a THEN b END",
            "CASE WHEN a THEN CASE b WHEN 1 THEN 2 END ELSE CASE c WHEN 1 THEN 2 END END",
            "a GROUP BY b",
            "f(a) WITHIN GROUP (ORDER BY a)",
            "SELECT a UNION SELECT b UNION ALL SELECT c EXCEPT SELECT d INTERSECT SELECT e",
            "WITH c AS (SELECT 1), d AS (SELECT 2) SELECT a",
            "WITH c AS (SELECT 1) (SELECT a)",
            "a FROM t WITH (NOLOCK)",
            "a GROUP BY b WITH ROLLUP",
            "SELECT TOP 5 WITH TIES a",
            "SELECT TOP (5) (SELECT 1)",
            "a CROSS APPLY (SELECT 1) OUTER APPLY (SELECT 2)",
            "ORDER BY a OFFSET (SELECT f(1)) ROWS FETCH NEXT (SELECT 5) ROWS ONLY",
            "a = (SELECT 1) AND b IN (SELECT 2), (SELECT 3), ((SELECT 4))",
            "x.value('/a')")) {
      softly.assertThat(misplaced(sql)).as("받는다: %s", sql).isFalse();
    }
    for (String sql :
        List.of(
            // MERGE 문장
            "SELECT 1 a MERGE t",
            "SELECT 1 a MERGE INTO t",
            // USE 문장: 이름이 hint 인 DB 도 있을 수 있다.
            "SELECT 1 a USE db",
            "SELECT 1 a USE hint",
            "SELECT 1 a USE hint (SELECT 1)",
            "SELECT 1 a, USE HINT ('x')",
            "a OPTION (USE HINT)",
            "a OPTION (MAXDOP 1 USE HINT('x'))",
            // 커서
            "SELECT 1 a FETCH NEXT FROM c",
            "SELECT 1 rows FETCH c",
            // END CONVERSATION
            "SELECT 1 a END CONVERSATION @h",
            "SELECT CASE WHEN a THEN b END END CONVERSATION @h",
            // GET CONVERSATION GROUP
            "SELECT 1 a GET CONVERSATION GROUP @g",
            // 다음 SELECT
            "SELECT 1 a SELECT 2",
            "SELECT 1 a (SELECT 2)",
            "SELECT 1 [a] (SELECT 2)",
            "SELECT USER (SELECT 2)",
            "SELECT 1 a ORDER BY a DESC (SELECT 2)",
            "SELECT 1 apply (SELECT 2)",
            "SELECT 1 next (SELECT 2)",
            "SELECT 1 ties (SELECT 2)",
            "SELECT 1 offset (SELECT 2)",
            "SELECT 1 ALL SELECT 2",
            "WITH c AS (SELECT 1) SELECT f(a) SELECT 2",
            "SELECT 1 a: SELECT 2",
            // WITH 로 시작하는 다음 문장
            "SELECT 1 a WITH c AS (SELECT 1) SELECT 2",
            "SELECT 1 a WITH c",
            // 레이블 뒤의 문장은 매개변수가 아니다.
            "SELECT 1 a:EXEC p",
            "SELECT 1 [a]:EXEC p",
            "SELECT 1 a: EXEC p",
            "ORDER BY a OFFSET:EXEC ROWS",
            "a = : EXEC",
            // 이름이 value 인 표의 힌트
            "SELECT a FROM value (UPDLOCK)")) {
      softly.assertThat(misplaced(sql)).as("거부한다: %s", sql).isTrue();
    }
    softly.assertAll();
  }

  /** 순회가 아는 노드는 모두 T-SQL 에 있는 것과 없는 것 가운데 하나에 있다. */
  @Test
  void everyKnownNodeIsEitherInTSqlOrAbsentWithAReason() {
    Set<String> known = new TreeSet<>();
    SelectShapeRules.KNOWN_NODES.forEach(node -> known.add(node.getSimpleName()));
    assertThat(known).hasSameSizeAs(SelectShapeRules.KNOWN_NODES);
    Set<String> classified = new TreeSet<>(SqlServerSelectRules.NODES);
    classified.addAll(SqlServerSelectRules.ABSENT_NODES.keySet());
    assertThat(classified).isEqualTo(known);
    assertThat(SqlServerSelectRules.NODES)
        .doesNotContainAnyElementsOf(SqlServerSelectRules.ABSENT_NODES.keySet());
    assertThat(SqlServerSelectRules.ABSENT_NODES.values()).allMatch(reason -> !reason.isBlank());
  }

  /** T-SQL 에 있는 노드의 필드는 모두 있는 절과 없는 절 가운데 하나에 있다. */
  @Test
  void everyFieldOfANodeOfTSqlIsClassified() {
    Set<String> fields = new TreeSet<>();
    for (Class<?> node : SelectShapeRules.KNOWN_NODES) {
      if (!SqlServerSelectRules.NODES.contains(node.getSimpleName())) {
        continue;
      }
      for (Class<?> c = node;
          c != null && c.getName().startsWith("net.sf.jsqlparser.");
          c = c.getSuperclass()) {
        for (Field field : c.getDeclaredFields()) {
          if (!Modifier.isStatic(field.getModifiers())
              && !Modifier.isTransient(field.getModifiers())) {
            fields.add(SelectShapeRules.textFieldKey(field));
          }
        }
      }
    }
    Set<String> classified = new TreeSet<>(FIELDS_OF_T_SQL);
    classified.addAll(SqlServerSelectRules.ABSENT_FIELDS.keySet());
    assertThat(classified).isEqualTo(fields);
    assertThat(FIELDS_OF_T_SQL)
        .doesNotContainAnyElementsOf(SqlServerSelectRules.ABSENT_FIELDS.keySet());
  }

  @Test
  void anAbsentClauseCountsOnlyWhenItHasAValue() throws NoSuchFieldException {
    Field qualify = PlainSelect.class.getDeclaredField("qualify");
    Field where = PlainSelect.class.getDeclaredField("where");
    assertThat(SqlServerSelectRules.isAbsentClause(qualify, null)).isFalse();
    assertThat(SqlServerSelectRules.isAbsentClause(qualify, false)).isFalse();
    assertThat(SqlServerSelectRules.isAbsentClause(qualify, 0)).isFalse();
    assertThat(SqlServerSelectRules.isAbsentClause(qualify, List.of())).isFalse();
    assertThat(SqlServerSelectRules.isAbsentClause(qualify, new Column("a"))).isTrue();
    assertThat(SqlServerSelectRules.isAbsentClause(qualify, true)).isTrue();
    assertThat(SqlServerSelectRules.isAbsentClause(where, new Column("a"))).isFalse();
  }

  /** 아래의 모양 가운데 예약어의 자리도 틀려서 두 겹이 모두 막는 것. */
  private static final Set<String> ALSO_CAUGHT_BY_WORDS =
      Set.of(
          "SELECT a FROM t ORDER BY a FETCH FIRST 5 ROWS ONLY",
          "SELECT a FROM t minus SELECT a FROM u",
          "SELECT a FROM t EXCEPT ALL SELECT a FROM u",
          "SELECT a FROM t, LATERAL (SELECT 1 b) x",
          "SELECT a FROM t use INDEX (i)");

  /** T-SQL 에 없는 모양. {@link #ALSO_CAUGHT_BY_WORDS} 말고는 낱말의 겹이 받는다: 모양의 겹만 막는다. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT a div b FROM t",
        "SELECT a xor b FROM t",
        "SELECT a FROM t WHERE a regexp 'x'",
        "SELECT a FROM t WHERE a rlike 'x'",
        "SELECT a FROM t WHERE a ilike 'x'",
        "SELECT a FROM t WHERE a LIKE BINARY 'x'",
        "SELECT a FROM t WHERE a ~ 'x'",
        "SELECT a FROM t WHERE a isnull",
        "SELECT a FROM t WHERE a = b(+)",
        "SELECT a FROM t limit 5",
        "SELECT a FROM t limit (UPDLOCK)",
        "SELECT a FROM t x limit (UPDLOCK)",
        "SELECT a FROM t offset (UPDLOCK)",
        "SELECT a FROM t qualify (UPDLOCK)",
        "SELECT a FROM t prewhere (UPDLOCK)",
        "SELECT a FROM only (UPDLOCK)",
        "SELECT t.a FROM t JOIN u using (UPDLOCK)",
        "SELECT t.a FROM t straight_join (UPDLOCK)",
        "SELECT a FROM t offset 5",
        "SELECT a FROM t offset 5 rows",
        "SELECT a FROM t ORDER BY a offset 5",
        "SELECT a FROM t ORDER BY a FETCH FIRST 5 ROWS ONLY",
        "SELECT a FROM t qualify a > 1",
        "SELECT a FROM t prewhere a = 1",
        "SELECT interval '1' DAY",
        "SELECT a DAY(3) FROM t",
        "SELECT a FROM t CONNECT BY prior a = b",
        "SELECT connect_by_root a FROM t",
        "SELECT a FROM t minus SELECT a FROM u",
        "SELECT a FROM t EXCEPT ALL SELECT a FROM u",
        "SELECT a FROM t NATURAL JOIN u",
        "SELECT t.a FROM t JOIN u ON t.a = u.a apply x",
        "SELECT a FROM u, OUTER (UPDLOCK)",
        "SELECT a FROM t, LATERAL (SELECT 1 b) x",
        "SELECT a FROM t SAMPLE (10)",
        "SELECT a FROM t use INDEX (i)",
        "SELECT a FROM t final",
        "SELECT 1 AS x (a)",
        "SELECT * EXCEPT (a) FROM t",
        "SELECT DISTINCT ON (a) a FROM t",
        "SELECT a FROM t ORDER BY a NULLS LAST",
        "SELECT SUM(a) FILTER (WHERE a > 1) FROM t",
        "SELECT GROUP_CONCAT(a SEPARATOR ',') FROM t",
        "SELECT SUBSTRING(a FROM 1 FOR 2) FROM t",
        "SELECT EXTRACT(YEAR FROM d) FROM t",
        "SELECT CONVERT(a USING utf8) FROM t",
        "SELECT a::int FROM t",
        "SELECT SAFE_CAST(a AS int) FROM t",
        "SELECT DATE '2020-01-01'",
        "SELECT E'x', X'0A'",
        "SELECT a:b FROM t",
        "SELECT a->'b' FROM t",
        "SELECT (a).b FROM t",
        "WITH RECURSIVE c AS (SELECT 1 a) SELECT a FROM c"
      })
  void aFormThatTSqlDoesNotHaveIsRejectedByItsShapeAlone(String sql) {
    assertThat(INSPECTOR.inspect(MS, sql)).isEqualTo(SqlInspection.reject(NOT_SELECT));
    assertThat(misplaced(sql)).as("낱말의 겹").isEqualTo(ALSO_CAUGHT_BY_WORDS.contains(sql));
  }

  /** 예약어를 이름으로 읽은 글. 노드는 모두 T-SQL 에 있으므로 모양의 겹은 받는다: 낱말의 겹만 막는다. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT a + EXEC FROM t",
        "SELECT EXEC('x')",
        "SELECT a FROM t WHERE a = KILL",
        "SELECT a FROM t ORDER BY COMMIT",
        "SELECT a FROM t GROUP BY SHUTDOWN",
        "SELECT a + MERGE FROM t",
        "SELECT a + END FROM t",
        "SELECT a + GROUP FROM t",
        "SELECT f(USE HINT) FROM t",
        "SELECT f(SELECT 1)",
        "SELECT a FROM (WITH c AS (SELECT 1 a) SELECT a FROM c) x",
        "SELECT key, value FROM OPENJSON(:j)",
        "SELECT DATABASE()",
        "SELECT a FROM value (UPDLOCK)"
      })
  void aReservedWordReadAsANameIsRejectedByTheWordRule(String sql) {
    assertThat(INSPECTOR.inspect(MS, sql)).isEqualTo(SqlInspection.reject(NOT_SELECT));
    assertThat(misplaced(sql)).isTrue();
  }

  /** 새 규칙은 다른 규칙이 모두 받은 뒤에 서므로 이미 정해진 이유를 바꾸지 않는다. */
  @Test
  void theOtherReasonsComeFirst() {
    Map.of(
            "SELECT a FROM t limit 1 FOR UPDATE", SqlRejectionReason.LOCKING_CLAUSE,
            "SELECT a div b INTO x FROM t", SqlRejectionReason.SELECT_INTO,
            "WITH c AS (DELETE FROM t) SELECT 1 div 2", SqlRejectionReason.DATA_MODIFYING_CTE,
            "SELECT 1 div xp_cmdshell('dir')", SqlRejectionReason.FORBIDDEN_FUNCTION,
            "SELECT OPENQUERY(s, 'x') limit 1", SqlRejectionReason.FORBIDDEN_FUNCTION,
            "SELECT 1 div f(1).g(xp_cmdshell('dir')) OVER ()",
                SqlRejectionReason.FORBIDDEN_FUNCTION,
            "SELECT a FROM t (UPDLOCK) limit 1", SqlRejectionReason.LOCKING_CLAUSE)
        .forEach(
            (sql, reason) ->
                assertThat(INSPECTOR.inspect(MS, sql))
                    .as(sql)
                    .isEqualTo(SqlInspection.reject(reason)));
  }

  private static boolean misplaced(String sql) {
    return SqlServerSelectRules.hasMisplacedReservedWord(ParserKeywords.tokens(MS, sql));
  }
}
