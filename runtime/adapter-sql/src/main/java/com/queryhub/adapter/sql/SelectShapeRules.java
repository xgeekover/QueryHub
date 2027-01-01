package com.queryhub.adapter.sql;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.AllValue;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.AnyComparisonExpression;
import net.sf.jsqlparser.expression.ArrayConstructor;
import net.sf.jsqlparser.expression.ArrayExpression;
import net.sf.jsqlparser.expression.BooleanValue;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.CollateExpression;
import net.sf.jsqlparser.expression.ConnectByPriorOperator;
import net.sf.jsqlparser.expression.ConnectByRootOperator;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.DateUnitExpression;
import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.HexValue;
import net.sf.jsqlparser.expression.IntervalExpression;
import net.sf.jsqlparser.expression.IntervalQualifier;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.JsonAggregateFunction;
import net.sf.jsqlparser.expression.JsonExpression;
import net.sf.jsqlparser.expression.JsonFunction;
import net.sf.jsqlparser.expression.JsonFunctionExpression;
import net.sf.jsqlparser.expression.JsonKeyValuePair;
import net.sf.jsqlparser.expression.KeepExpression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.MySQLIndexHint;
import net.sf.jsqlparser.expression.NextValExpression;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.NumericBind;
import net.sf.jsqlparser.expression.OracleHierarchicalExpression;
import net.sf.jsqlparser.expression.OracleHint;
import net.sf.jsqlparser.expression.OracleNamedFunctionParameter;
import net.sf.jsqlparser.expression.OrderByClause;
import net.sf.jsqlparser.expression.OverlapsCondition;
import net.sf.jsqlparser.expression.PartitionByClause;
import net.sf.jsqlparser.expression.PostgresNamedFunctionParameter;
import net.sf.jsqlparser.expression.RowConstructor;
import net.sf.jsqlparser.expression.RowGetExpression;
import net.sf.jsqlparser.expression.SQLServerHints;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimeKeyExpression;
import net.sf.jsqlparser.expression.TimeValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.expression.TimezoneExpression;
import net.sf.jsqlparser.expression.TranscodingFunction;
import net.sf.jsqlparser.expression.TrimFunction;
import net.sf.jsqlparser.expression.UserVariable;
import net.sf.jsqlparser.expression.VariableAssignment;
import net.sf.jsqlparser.expression.WhenClause;
import net.sf.jsqlparser.expression.WindowDefinition;
import net.sf.jsqlparser.expression.WindowElement;
import net.sf.jsqlparser.expression.WindowOffset;
import net.sf.jsqlparser.expression.WindowRange;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseAnd;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseLeftShift;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseOr;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseRightShift;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseXor;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.IntegerDivision;
import net.sf.jsqlparser.expression.operators.arithmetic.Modulo;
import net.sf.jsqlparser.expression.operators.arithmetic.Multiplication;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.conditional.XorExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.FullTextSearch;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.IsDistinctExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.IsUnknownExpression;
import net.sf.jsqlparser.expression.operators.relational.JsonOperator;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MemberOfExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NamedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.operators.relational.RegExpMatchOperator;
import net.sf.jsqlparser.expression.operators.relational.SimilarToExpression;
import net.sf.jsqlparser.expression.operators.relational.TSQLLeftJoin;
import net.sf.jsqlparser.expression.operators.relational.TSQLRightJoin;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Database;
import net.sf.jsqlparser.schema.Server;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.ColDataType;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.Distinct;
import net.sf.jsqlparser.statement.select.ExceptOp;
import net.sf.jsqlparser.statement.select.Fetch;
import net.sf.jsqlparser.statement.select.First;
import net.sf.jsqlparser.statement.select.ForClause;
import net.sf.jsqlparser.statement.select.ForMode;
import net.sf.jsqlparser.statement.select.FunctionAllColumns;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.IntersectOp;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.JoinHint;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.MinusOp;
import net.sf.jsqlparser.statement.select.MySqlSelectIntoClause;
import net.sf.jsqlparser.statement.select.Offset;
import net.sf.jsqlparser.statement.select.OptionClause;
import net.sf.jsqlparser.statement.select.OptionHint;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.Pivot;
import net.sf.jsqlparser.statement.select.PivotXml;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SampleClause;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.Skip;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.Top;
import net.sf.jsqlparser.statement.select.UnPivot;
import net.sf.jsqlparser.statement.select.UnionOp;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.Wait;
import net.sf.jsqlparser.statement.select.WithCycleClause;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.select.WithSearchClause;

/**
 * 파서가 만든 문장의 구조 규칙 (R9·R10, ADR-036). JSqlParser 의 방문자(visitor)를 쓰지 않고 문장 객체의 모든 필드를 따라가는 자체 순회를
 * 쓴다: 방문자 어댑터가 놓치는 자리(함수 인자 속 부분 질의, APPLY, 창 절, 중첩 WITH 등)가 없도록.
 *
 * <p>닫힌 쪽으로 실패한다: 순회가 만난 노드의 클래스가 {@link #KNOWN_NODES} 에 없으면 (JSqlParser 의 다른 문장, 이 목록에 없는 식·FROM
 * 항목, JSqlParser 밖의 객체) {@link SqlRejectionReason#NOT_SELECT} 다. 목록에 넣은 클래스는 읽기만 하는 SQL 조각이거나, 아래
 * 규칙이 따로 보는 클래스다.
 *
 * <p>글 필드 (review A R8): 노드의 문자열 필드는 순회가 들여다보지 않는 잎이다. 그래서 {@link #KNOWN_NODES} 의 클래스가 가진, 글을 담을 수
 * 있는 필드({@link #canHoldText})는 모두 세 목록 가운데 하나에 이유와 함께 있다: {@link #ALLOWED_TEXT_FIELDS}(식별자, 키워드,
 * 숫자, 파서용 글의 자리표 {@code '0'}), {@link #NO_CALL_TEXT_FIELDS}(여러 토큰을 이어 붙인 글. 괄호가 있으면 거부), {@link
 * #REJECTED_TEXT_FIELDS}(값이 있으면 거부). 어느 목록에도 없는 글 필드에 값이 있어도 거부한다 (JSqlParser 를 올려 새 필드가 생긴 경우).
 * {@code SelectShapeRulesTextFieldAuditTest} 가 목록과 클래스를 맞춰 본다.
 *
 * <p>규칙 (여럿이 맞으면 이 순서의 앞이 이긴다. 순서는 {@link #PRECEDENCE} 가 정한다):
 *
 * <ol>
 *   <li>{@link SqlRejectionReason#NOT_SELECT}: 맨 위 문장이 {@link PlainSelect}, {@link
 *       SetOperationList}, {@link ParenthesedSelect} 가 아니다. 또는 모르는 노드가 있다. 또는 거부하는 글 필드에 값이 있다. 또는
 *       SQL Server 에서 따옴표 없는 별칭이 T-SQL 예약어다 (R7: 구분자 없이 이어진 다음 문장).
 *   <li>{@link SqlRejectionReason#DATA_MODIFYING_CTE}: 공통 테이블 식(WITH, 중첩 포함)의 몸체가 SELECT 가 아니다.
 *   <li>{@link SqlRejectionReason#SELECT_INTO}: INTO 표·임시 표, INTO OUTFILE/DUMPFILE/@변수, {@code @v
 *       := 식}.
 *   <li>{@link SqlRejectionReason#LOCKING_CLAUSE}: FOR UPDATE / SHARE / NO KEY UPDATE / KEY SHARE
 *       (LOCK IN SHARE MODE 포함), FOR UPDATE OF, WAIT, NOWAIT, SKIP LOCKED. SQL Server 의 WITH 없는 표
 *       힌트(R6): 인자가 모두 맨 이름이거나 표 힌트 키워드를 가진 {@link TableFunction} ({@code FROM t (UPDLOCK)}), 열 별칭
 *       목록을 단 기본 표({@code FROM t x (UPDLOCK)}), {@code OPTION (TABLE HINT(...))}.
 *   <li>{@link SqlRejectionReason#FORBIDDEN_FUNCTION}: {@link ForbiddenFunctions} 의 함수. PostgreSQL
 *       에서는 열 표기({@code x.f}, {@code (식).f})로 적은 것도 호출이다 (P2-05 cycle 2).
 * </ol>
 *
 * <p>MSSQL 의 문장은 위의 규칙이 모두 받은 뒤 T-SQL 에 없는 노드와 절을 담는지도 본다 ({@link #hasFormAbsentFromSqlServer}).
 */
final class SelectShapeRules {

  /**
   * 구조 규칙의 우선순위 (F7, ADR-036 결정 2). 여럿이 맞으면 앞이 이긴다. {@link SqlRejectionReason} 의 선언 순서와 상관없도록 따로
   * 적는다 (review B R1).
   */
  static final List<SqlRejectionReason> PRECEDENCE =
      List.of(
          SqlRejectionReason.NOT_SELECT,
          SqlRejectionReason.DATA_MODIFYING_CTE,
          SqlRejectionReason.SELECT_INTO,
          SqlRejectionReason.LOCKING_CLAUSE,
          SqlRejectionReason.FORBIDDEN_FUNCTION);

  /** 글 필드의 규칙 (R8). */
  enum TextRule {
    /** 식별자, 키워드, 숫자, 자리표 하나. 값이 있어도 된다. */
    ALLOWED,
    /** 여러 토큰을 이어 붙인 글. 괄호가 있으면 (숨은 호출) 거부한다. */
    NO_CALL,
    /** 값이 있으면 거부한다. */
    REJECTED,
    /** 어느 목록에도 없다. 값이 있으면 거부한다 (닫힌 쪽으로 실패). */
    UNKNOWN
  }

  /** 값이 있어도 되는 글 필드와 그 이유. 키는 "필드를 선언한 클래스의 단순 이름.필드 이름" 이다. */
  static final Map<String, String> ALLOWED_TEXT_FIELDS =
      Map.ofEntries(
          Map.entry("Alias.name", "식별자 (SQL Server 의 예약어 별칭은 R7 이 따로 거부)"),
          Map.entry("AliasColumn.name", "식별자 (SQL Server 의 예약어 별칭은 R7 이 따로 거부)"),
          Map.entry("AllColumns.exceptKeyword", "키워드 EXCEPT/EXCLUDE"),
          Map.entry("AllTableColumns.returningQualifier", "키워드 OLD/NEW"),
          Map.entry("AnalyticExpression.name", "함수 이름 (금지 목록이 본다)"),
          Map.entry("AnalyticExpression.windowName", "창 이름 (식별자)"),
          Map.entry("CastExpression.format", "문자열 자리표 '0'"),
          Map.entry("CastExpression.keyword", "키워드 CAST/TRY_CAST/SAFE_CAST"),
          Map.entry("ColDataType.characterSet", "문자 집합 이름"),
          Map.entry("ColDataType.dataType", "형 이름과 정수·MAX 인자 (다른 인자는 argumentsStringList 로 간다)"),
          Map.entry("CollateExpression.collate", "정렬 규칙 이름"),
          Map.entry("Column.columnName", "식별자 (PostgreSQL 의 열 표기는 금지 목록이 본다)"),
          Map.entry("Column.returningQualifier", "키워드 OLD/NEW"),
          Map.entry("Column.tableDelimiter", "구분 기호 . 또는 :"),
          Map.entry("ComparisonOperator.operator", "비교 연산자"),
          Map.entry("Database.databaseName", "식별자"),
          Map.entry("DateTimeLiteralExpression.value", "문자열 자리표 '0'"),
          Map.entry("DoubleValue.stringValue", "숫자 토큰"),
          Map.entry("ExtractExpression.name", "날짜 부분 키워드"),
          Map.entry("Fetch.fetchParameters", "키워드 ROWS/ONLY/FIRST/NEXT"),
          Map.entry("First.variable", "토큰 하나 (변수 이름)"),
          Map.entry("FullTextSearch._searchModifier", "키워드 (IN BOOLEAN MODE 등)"),
          Map.entry("Function.extraKeyword", "키워드 (xmlelement 의 NAME 등)"),
          Map.entry("Function.nameparts", "함수 이름의 부분 (금지 목록이 본다)"),
          Map.entry("HexValue.value", "16진·비트 토큰 또는 X'0'"),
          Map.entry("IntervalExpression.intervalType", "날짜 단위 키워드"),
          Map.entry("IntervalExpression.parameter", "숫자 토큰 또는 자리표 '0' (식은 expression 필드로 간다)"),
          Map.entry("IntervalQualifier.leadingField", "날짜 단위 키워드"),
          Map.entry("IntervalQualifier.trailingField", "날짜 단위 키워드"),
          Map.entry("JdbcNamedParameter.name", "매개변수 이름과 점 뒤의 이름 (PostgreSQL 은 금지 목록이 본다)"),
          Map.entry("JdbcNamedParameter.parameterCharacter", "기호 :"),
          Map.entry("JdbcParameter.parameterCharacter", "기호 ? (위치 매개변수는 렉서가 먼저 거부)"),
          Map.entry("JoinHint.keyword", "키워드 LOOP/HASH/MERGE/REMOTE"),
          Map.entry("JsonAggregateFunction.key", "글이면 키 이름이나 자리표 하나 (식이면 순회가 따라간다)"),
          Map.entry("JsonAggregateFunction.value", "글이면 토큰 하나 (식이면 순회가 따라간다)"),
          Map.entry("JsonExpression.idents", "JSON 연산자 (->, ->>, #>, #>>). 짝의 식은 순회가 따라간다"),
          Map.entry("JsonFunction.returningEncoding", "인코딩 키워드"),
          Map.entry("JsonFunctionExpression.encoding", "인코딩 키워드"),
          Map.entry("JsonKeyValuePair.encoding", "인코딩 키워드"),
          Map.entry("JsonKeyValuePair.key", "글이면 키 이름이나 자리표 하나 (식이면 순회가 따라간다)"),
          Map.entry("JsonKeyValuePair.value", "글이면 토큰 하나 (식이면 순회가 따라간다)"),
          Map.entry("JsonOperator.op", "JSON 연산자"),
          Map.entry("KeepExpression.name", "키워드 DENSE_RANK"),
          Map.entry("KeywordArgument.keyword", "키워드 (SEPARATOR 등)"),
          Map.entry("LateralSubSelect.prefix", "키워드 LATERAL/APPLY"),
          Map.entry("LongValue.stringValue", "숫자 토큰"),
          Map.entry("MySQLGroupConcat.separator", "문자열 자리표 '0'"),
          Map.entry("MySQLIndexHint.action", "키워드 USE/FORCE/IGNORE"),
          Map.entry("MySQLIndexHint.indexNames", "색인 이름"),
          Map.entry("MySQLIndexHint.indexQualifier", "키워드 INDEX/KEY"),
          Map.entry("MySqlSelectIntoClause.characterSet", "문자 집합 이름 (이 절은 언제나 SELECT_INTO)"),
          Map.entry("NamedExpressionList.names", "키워드 (FROM, FOR 등)"),
          Map.entry("NextValExpression.nameList", "시퀀스 이름 (이 식은 모든 DB 에서 FORBIDDEN_FUNCTION)"),
          Map.entry("Offset.offsetParam", "키워드 ROW/ROWS"),
          Map.entry("OptionHint.name", "힌트 키워드 (TABLE HINT 는 R6 이 LOCKING_CLAUSE 로 거부)"),
          Map.entry("OracleNamedFunctionParameter.name", "매개변수 이름"),
          Map.entry("PostgresNamedFunctionParameter.name", "매개변수 이름"),
          Map.entry("RowConstructor.name", "키워드 ROW"),
          Map.entry("RowGetExpression.columnName", "식별자 (PostgreSQL 의 열 표기는 금지 목록이 본다)"),
          Map.entry("SQLServerHints.indexName", "색인 이름"),
          Map.entry("SampleClause.percentageUnit", "키워드 PERCENT/ROWS"),
          Map.entry("Server.instanceName", "식별자"),
          Map.entry("Server.serverName", "식별자"),
          Map.entry("Server.simpleName", "식별자"),
          Map.entry("SetOperation.modifier", "키워드 ALL/DISTINCT"),
          Map.entry("SimilarToExpression.escape", "문자열 자리표 '0'"),
          Map.entry("Skip.variable", "토큰 하나 (변수 이름)"),
          Map.entry("StringValue.prefix", "접두어 키워드 (N, E, X, B, DATE 등)"),
          Map.entry("StringValue.quoteStr", "따옴표"),
          Map.entry("StringValue.value", "자리표 0"),
          Map.entry("Table.partDelimiters", "구분 기호"),
          Map.entry("Table.partItems", "식별자"),
          Map.entry("TableFunction.prefix", "키워드 LATERAL"),
          Map.entry("TableFunction.withClause", "키워드 ORDINALITY/OFFSET"),
          Map.entry("TimeKeyExpression.stringValue", "키워드 (CURRENT_TIMESTAMP 등)"),
          Map.entry("TimestampValue.rawValue", "문자열 자리표"),
          Map.entry("TranscodingFunction.keyword", "키워드 CONVERT"),
          Map.entry("TranscodingFunction.transcodingName", "문자 집합 이름이나 형식 번호"),
          Map.entry("UserVariable.name", "변수 이름"),
          Map.entry("VariableAssignment.operation", "대입 연산자 (이 식은 언제나 SELECT_INTO)"),
          Map.entry("WindowDefinition.windowName", "창 이름 (식별자)"),
          Map.entry("WithCycleClause.markColumnName", "식별자"),
          Map.entry("WithCycleClause.pathColumnName", "식별자"),
          Map.entry("WithSearchClause.sequenceColumnName", "식별자"));

  /** 여러 토큰을 이어 붙인 글 필드. 괄호가 있으면 식이 글로 숨은 것이므로 거부한다. */
  static final Map<String, String> NO_CALL_TEXT_FIELDS =
      Map.ofEntries(
          Map.entry("AnalyticExpression.onOverflowTruncate", "키워드와 자리표 (TRUNCATE '0' WITH COUNT)"),
          Map.entry("Function.onOverflowTruncate", "키워드와 자리표 (TRUNCATE '0' WITH COUNT)"),
          Map.entry(
              "ColDataType.argumentsStringList", "형 인자. varchar(pg_sleep(1)) 의 호출이 날 글로 여기에 들어온다"),
          Map.entry(
              "JsonFunction.additionalQueryPathArguments",
              "키워드 묶음 (KEEP QUOTES ON SCALAR STRING 등)"));

  /** 값이 있으면 거부하는 글 필드와 그 이유. */
  static final Map<String, String> REJECTED_TEXT_FIELDS =
      Map.ofEntries(
          Map.entry("Table.timeTravelStr", "시간 여행 절의 날 글 (AT (TIMESTAMP => 식)): 식이 순회에 보이지 않는다"),
          Map.entry(
              "Table.timeTravelStrAfterAlias", "FOR SYSTEM_TIME AS OF 식의 날 글: 식이 순회에 보이지 않는다"),
          Map.entry("Column.commentText", "SELECT 의 열 뒤 COMMENT 는 네 DB 의 문법에 없다"),
          Map.entry("OracleHint.value", "힌트는 주석이고 파서용 글에는 주석이 없다"),
          Map.entry("PlainSelect.forXmlPath", "JSqlParser 5.4 문법은 채우지 않는다 (FOR XML 은 ForClause)"));

  /**
   * T-SQL 예약어 (R7). 출처: Microsoft Learn, "Reserved keywords (Transact-SQL)",
   * https://learn.microsoft.com/sql/t-sql/language-elements/reserved-keywords-transact-sql (2026-12
   * 확인). 목록의 "WITHIN GROUP" 은 낱말 WITHIN 으로 둔다. SQL Server 는 구분자 없이 이어진 다음 문장을 실행하고, 이 낱말들은 따옴표 없이
   * 별칭이 될 수 없으므로, 따옴표 없는 별칭이 이 낱말이면 JSqlParser 가 다음 문장을 별칭으로 읽은 것이다 ({@code SELECT 1 SHUTDOWN}).
   * 별칭이 아닌 자리의 예약어는 {@link SqlServerSelectRules} 가 이 목록으로 본다.
   */
  static final Set<String> TSQL_RESERVED_KEYWORDS =
      words(
          """
          ADD ALL ALTER AND ANY AS ASC AUTHORIZATION BACKUP BEGIN BETWEEN BREAK BROWSE BULK BY
          CASCADE CASE CHECK CHECKPOINT CLOSE CLUSTERED COALESCE COLLATE COLUMN COMMIT COMPUTE
          CONSTRAINT CONTAINS CONTAINSTABLE CONTINUE CONVERT CREATE CROSS CURRENT CURRENT_DATE
          CURRENT_TIME CURRENT_TIMESTAMP CURRENT_USER CURSOR DATABASE DBCC DEALLOCATE DECLARE
          DEFAULT DELETE DENY DESC DISK DISTINCT DISTRIBUTED DOUBLE DROP DUMP ELSE END ERRLVL
          ESCAPE EXCEPT EXEC EXECUTE EXISTS EXIT EXTERNAL FETCH FILE FILLFACTOR FOR FOREIGN
          FREETEXT FREETEXTTABLE FROM FULL FUNCTION GOTO GRANT GROUP HAVING HOLDLOCK IDENTITY
          IDENTITY_INSERT IDENTITYCOL IF IN INDEX INNER INSERT INTERSECT INTO IS JOIN KEY KILL
          LEFT LIKE LINENO LOAD MERGE NATIONAL NOCHECK NONCLUSTERED NOT NULL NULLIF OF OFF OFFSETS
          ON OPEN OPENDATASOURCE OPENQUERY OPENROWSET OPENXML OPTION OR ORDER OUTER OVER PERCENT
          PIVOT PLAN PRECISION PRIMARY PRINT PROC PROCEDURE PUBLIC RAISERROR READ READTEXT
          RECONFIGURE REFERENCES REPLICATION RESTORE RESTRICT RETURN REVERT REVOKE RIGHT ROLLBACK
          ROWCOUNT ROWGUIDCOL RULE SAVE SCHEMA SECURITYAUDIT SELECT SEMANTICKEYPHRASETABLE
          SEMANTICSIMILARITYDETAILSTABLE SEMANTICSIMILARITYTABLE SESSION_USER SET SETUSER SHUTDOWN
          SOME STATISTICS SYSTEM_USER TABLE TABLESAMPLE TEXTSIZE THEN TO TOP TRAN TRANSACTION
          TRIGGER TRUNCATE TRY_CONVERT TSEQUAL UNION UNIQUE UNPIVOT UPDATE UPDATETEXT USE USER
          VALUES VARYING VIEW WAITFOR WHEN WHERE WHILE WITH WITHIN WRITETEXT
          """);

  /**
   * SQL Server 의 표 힌트 키워드 (R6). 출처: Microsoft Learn, "Table hints (Transact-SQL)". WITH 없이 쓴
   * 힌트({@code FROM t (UPDLOCK, INDEX(i))})의 인자에 이 낱말이 맨 이름으로 있으면 표 힌트로 본다.
   */
  static final Set<String> TSQL_TABLE_HINTS =
      words(
          """
          NOEXPAND INDEX FORCESEEK FORCESCAN HOLDLOCK NOLOCK NOWAIT PAGLOCK READCOMMITTED
          READCOMMITTEDLOCK READPAST READUNCOMMITTED REPEATABLEREAD ROWLOCK SERIALIZABLE SNAPSHOT
          SPATIAL_WINDOW_MAX_CELLS TABLOCK TABLOCKX UPDLOCK XLOCK KEEPIDENTITY KEEPDEFAULTS
          IGNORE_CONSTRAINTS IGNORE_TRIGGERS
          """);

  /** 맨 위에 올 수 있는 문장. */
  private static final Set<Class<?>> TOP_LEVEL =
      Set.of(PlainSelect.class, SetOperationList.class, ParenthesedSelect.class);

  /** 안쪽에 올 수 있는 SELECT. VALUES 목록은 FROM 안에서만 쓴다 (맨 위의 VALUES 는 받지 않는다). */
  private static final Set<Class<?>> NESTED_SELECTS =
      Set.of(
          PlainSelect.class,
          SetOperationList.class,
          ParenthesedSelect.class,
          LateralSubSelect.class,
          Values.class);

  /** 잠금이 아닌 FOR 모드 (DB2 의 FOR READ ONLY / FETCH ONLY). */
  private static final Set<ForMode> NON_LOCKING_FOR_MODES =
      EnumSet.of(ForMode.READ_ONLY, ForMode.FETCH_ONLY);

  /** 순회가 아는 노드. 여기에 없는 JSqlParser 클래스를 만나면 NOT_SELECT 다. */
  static final Set<Class<?>> KNOWN_NODES = knownNodes();

  /** 순회가 읽는 필드와, 글 필드이면 그 규칙 (글 필드가 아니면 null). */
  private record FieldInfo(Field field, TextRule text) {}

  private static final ClassValue<List<FieldInfo>> FIELDS =
      new ClassValue<>() {
        @Override
        protected List<FieldInfo> computeValue(Class<?> type) {
          List<FieldInfo> infos = new ArrayList<>();
          for (Field field : instanceFields(type)) {
            infos.add(new FieldInfo(field, canHoldText(field) ? textRule(field) : null));
          }
          return List.copyOf(infos);
        }
      };

  private SelectShapeRules() {}

  private static Set<Class<?>> knownNodes() {
    List<Class<?>> known =
        new ArrayList<>(
            Arrays.asList(
                // SELECT 와 그 절
                WithItem.class,
                WithSearchClause.class,
                WithCycleClause.class,
                UnionOp.class,
                IntersectOp.class,
                ExceptOp.class,
                MinusOp.class,
                SelectItem.class,
                AllColumns.class,
                AllTableColumns.class,
                FunctionAllColumns.class,
                Join.class,
                JoinHint.class,
                Distinct.class,
                Top.class,
                Limit.class,
                Offset.class,
                Fetch.class,
                First.class,
                Skip.class,
                OrderByElement.class,
                GroupByElement.class,
                Pivot.class,
                PivotXml.class,
                UnPivot.class,
                ParenthesedFromItem.class,
                TableFunction.class,
                Wait.class,
                ForClause.class,
                OptionClause.class,
                OptionHint.class,
                SampleClause.class,
                MySqlSelectIntoClause.class,
                // 이름
                Table.class,
                Column.class,
                Database.class,
                Server.class,
                Alias.class,
                Alias.AliasColumn.class,
                SQLServerHints.class,
                MySQLIndexHint.class,
                ColDataType.class,
                // 값과 매개변수
                StringValue.class,
                LongValue.class,
                DoubleValue.class,
                HexValue.class,
                NullValue.class,
                BooleanValue.class,
                DateValue.class,
                DateUnitExpression.class,
                TimeValue.class,
                TimestampValue.class,
                DateTimeLiteralExpression.class,
                TimeKeyExpression.class,
                AllValue.class,
                JdbcNamedParameter.class,
                JdbcParameter.class,
                NumericBind.class,
                UserVariable.class,
                VariableAssignment.class,
                // 함수와 식
                Function.class,
                Function.HavingClause.class,
                Function.KeywordArgument.class,
                AnalyticExpression.class,
                KeepExpression.class,
                NextValExpression.class,
                MySQLGroupConcat.class,
                JsonExpression.class,
                JsonFunction.class,
                JsonFunctionExpression.class,
                JsonKeyValuePair.class,
                JsonAggregateFunction.class,
                CastExpression.class,
                ExtractExpression.class,
                TrimFunction.class,
                TranscodingFunction.class,
                IntervalExpression.class,
                IntervalQualifier.class,
                CaseExpression.class,
                WhenClause.class,
                CollateExpression.class,
                TimezoneExpression.class,
                SignedExpression.class,
                NotExpression.class,
                ArrayConstructor.class,
                ArrayExpression.class,
                RowConstructor.class,
                RowGetExpression.class,
                AnyComparisonExpression.class,
                OverlapsCondition.class,
                OracleHierarchicalExpression.class,
                OracleHint.class,
                OracleNamedFunctionParameter.class,
                PostgresNamedFunctionParameter.class,
                ConnectByPriorOperator.class,
                ConnectByRootOperator.class,
                WindowDefinition.class,
                WindowElement.class,
                WindowOffset.class,
                WindowRange.class,
                PartitionByClause.class,
                OrderByClause.class,
                ExpressionList.class,
                ParenthesedExpressionList.class,
                NamedExpressionList.class,
                // 연산자
                Addition.class,
                Subtraction.class,
                Multiplication.class,
                Division.class,
                IntegerDivision.class,
                Modulo.class,
                Concat.class,
                BitwiseAnd.class,
                BitwiseOr.class,
                BitwiseXor.class,
                BitwiseLeftShift.class,
                BitwiseRightShift.class,
                AndExpression.class,
                OrExpression.class,
                XorExpression.class,
                EqualsTo.class,
                NotEqualsTo.class,
                GreaterThan.class,
                GreaterThanEquals.class,
                MinorThan.class,
                MinorThanEquals.class,
                Between.class,
                InExpression.class,
                ExistsExpression.class,
                LikeExpression.class,
                SimilarToExpression.class,
                RegExpMatchOperator.class,
                IsNullExpression.class,
                IsBooleanExpression.class,
                IsDistinctExpression.class,
                IsUnknownExpression.class,
                MemberOfExpression.class,
                JsonOperator.class,
                FullTextSearch.class,
                TSQLLeftJoin.class,
                TSQLRightJoin.class));
    known.addAll(NESTED_SELECTS);
    return Set.copyOf(known);
  }

  /**
   * 문장 하나를 검사한다.
   *
   * @return 거부 이유. 받으면 null
   */
  static SqlRejectionReason check(DatabaseType type, Statement statement) {
    if (statement == null || !TOP_LEVEL.contains(statement.getClass())) {
      return SqlRejectionReason.NOT_SELECT;
    }
    EnumSet<SqlRejectionReason> found = new Walk(type).run(statement);
    for (SqlRejectionReason reason : PRECEDENCE) {
      if (found.contains(reason)) {
        return reason;
      }
    }
    // 순회는 PRECEDENCE 의 이유만 더한다. 그 밖의 것이 있으면 닫힌 쪽으로 실패한다.
    return found.isEmpty() ? null : SqlRejectionReason.NOT_SELECT;
  }

  /**
   * {@link #check} 가 MSSQL 의 문장으로 받은 문장이 T-SQL 에 없는 노드나 절을 담으면 true (D-P205-7, {@link
   * SqlServerSelectRules}). {@link #check} 와 나눈 까닭: 이 거부({@code NOT_SELECT})는 다른 모든 규칙의 뒤에 서서 이미
   * 정해진 이유를 바꾸지 않아야 한다.
   */
  static boolean hasFormAbsentFromSqlServer(Statement statement) {
    Walk walk = new Walk(DatabaseType.MSSQL);
    walk.run(statement);
    return walk.absentFromSqlServer;
  }

  /**
   * {@link #check} 가 받은 문장에서 파서가 매개변수로 읽은 노드 모두, 순서 없이 (P2-07a, {@link
   * ParserViewGuard#parametersMatch}). {@link #check} 와 같은 순회이므로 검사가 보지 못하는 자리의 매개변수는 여기에도 없다.
   */
  static List<JdbcNamedParameter> namedParameters(DatabaseType type, Statement statement) {
    Walk walk = new Walk(type);
    walk.run(statement);
    return walk.namedParameters;
  }

  /** 한 번의 순회. 되부름 대신 스택을 써서 깊게 중첩된 SQL 에서도 스택이 넘치지 않는다. */
  private static final class Walk {

    private final DatabaseType type;
    private final EnumSet<SqlRejectionReason> found = EnumSet.noneOf(SqlRejectionReason.class);
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Deque<Object> pending = new ArrayDeque<>();
    private final List<JdbcNamedParameter> namedParameters = new ArrayList<>();

    /** MSSQL 에서 T-SQL 에 없는 노드나 절을 만났다 (D-P205-7). */
    private boolean absentFromSqlServer;

    Walk(DatabaseType type) {
      this.type = type;
    }

    EnumSet<SqlRejectionReason> run(Statement root) {
      pending.push(root);
      while (!pending.isEmpty()) {
        visit(pending.pop());
      }
      return found;
    }

    private void visit(Object node) {
      if (isLeaf(node) || !seen.add(node)) {
        return;
      }
      boolean parserClass = isParserClass(node.getClass());
      if (node instanceof Collection<?> collection) {
        collection.forEach(this::push);
      } else if (node instanceof Map<?, ?> map) {
        map.forEach(
            (key, value) -> {
              push(key);
              push(value);
            });
      } else if (node instanceof Map.Entry<?, ?> entry) {
        push(entry.getKey());
        push(entry.getValue());
      } else if (node.getClass().isArray()) {
        if (!node.getClass().getComponentType().isPrimitive()) {
          for (int i = 0; i < Array.getLength(node); i++) {
            push(Array.get(node, i));
          }
        }
        return;
      } else if (!parserClass) {
        found.add(SqlRejectionReason.NOT_SELECT);
        return;
      }
      if (!parserClass) {
        return;
      }
      if (!KNOWN_NODES.contains(node.getClass())) {
        // SELECT 가 아닌 문장, 또는 이 목록이 모르는 노드.
        found.add(SqlRejectionReason.NOT_SELECT);
        return;
      }
      applyRules(node);
      for (FieldInfo info : FIELDS.get(node.getClass())) {
        Object value = read(info.field(), node);
        if (info.text() != null && !textAllowed(info.text(), value)) {
          found.add(SqlRejectionReason.NOT_SELECT);
        }
        if (type == DatabaseType.MSSQL
            && SqlServerSelectRules.isAbsentClause(info.field(), value)) {
          absentFromSqlServer = true;
        }
        push(value);
      }
    }

    private void applyRules(Object node) {
      if (node instanceof JdbcNamedParameter parameter) {
        namedParameters.add(parameter);
      }
      if (node instanceof Select select) {
        lockingRule(select);
      }
      if (node instanceof PlainSelect plain
          && ((plain.getIntoTables() != null && !plain.getIntoTables().isEmpty())
              || plain.getIntoTempTable() != null
              || plain.getMySqlSelectIntoClause() != null)) {
        found.add(SqlRejectionReason.SELECT_INTO);
      }
      if (node instanceof MySqlSelectIntoClause || node instanceof VariableAssignment) {
        found.add(SqlRejectionReason.SELECT_INTO);
      }
      if (node instanceof WithItem<?> withItem) {
        Object body = withItem.getStatement();
        if (body != null && !NESTED_SELECTS.contains(body.getClass())) {
          found.add(SqlRejectionReason.DATA_MODIFYING_CTE);
          // 몸체는 따라가지 않는다: 몸체가 무엇이든 이 CTE 의 이유는 DATA_MODIFYING_CTE 다.
          seen.add(body);
        }
      }
      if (node instanceof Function function
          && ForbiddenFunctions.isForbiddenCall(type, function.getMultipartName())) {
        found.add(SqlRejectionReason.FORBIDDEN_FUNCTION);
      }
      if (node instanceof AnalyticExpression analytic
          && analytic.getName() != null
          && ForbiddenFunctions.isForbiddenCall(type, List.of(analytic.getName()))) {
        found.add(SqlRejectionReason.FORBIDDEN_FUNCTION);
      }
      if (node instanceof NextValExpression && ForbiddenFunctions.forbidsNextValueFor(type)) {
        found.add(SqlRejectionReason.FORBIDDEN_FUNCTION);
      }
      if (node instanceof Column column
          && ForbiddenFunctions.isForbiddenColumn(type, List.of(column.getFullyQualifiedName()))) {
        found.add(SqlRejectionReason.FORBIDDEN_FUNCTION);
      }
      if (type == DatabaseType.POSTGRESQL && isForbiddenColumnNotation(node)) {
        found.add(SqlRejectionReason.FORBIDDEN_FUNCTION);
      }
      if (type == DatabaseType.MSSQL) {
        sqlServerRules(node);
      }
    }

    /**
     * PostgreSQL 의 열 표기로 적은 금지 함수면 true (P2-05 cycle 2, {@link
     * ForbiddenFunctions#isForbiddenFieldName}). JSqlParser 5.4 가 점 뒤의 이름을 두는 자리는 다음뿐이다 (받는 SQL 의
     * 모든 토큰 자리에 필드 접근을 넣어 본 결과):
     *
     * <ul>
     *   <li>한정한 {@link Column} 의 이름: {@code x.f}, {@code s.x.f}, {@code x.f[1]}. 앞의 부분은 보지 않는다: 서버는
     *       {@code x.f.a} 와 {@code x.f.*} 를 스키마.표.열로만 읽는다.
     *   <li>{@link RowGetExpression}: {@code (식).f}, {@code x.a[1].f}. {@code (x).f.a} 처럼 이름이 가운데에
     *       있으면 안쪽 노드가 그 이름을 가진다.
     *   <li>{@link JdbcNamedParameter}: {@code :p.f} 의 글이 통째로 매개변수 이름에 있다. 서버에는 {@code $1.f} 가 간다.
     *   <li>{@link Function} 의 속성: {@code f(x).g}. PostgreSQL 의 문법에는 없지만 닫힌 쪽으로 거부한다.
     * </ul>
     */
    private boolean isForbiddenColumnNotation(Object node) {
      if (node instanceof Column column) {
        return isQualified(column)
            && ForbiddenFunctions.isForbiddenFieldName(type, column.getColumnName());
      }
      if (node instanceof RowGetExpression access) {
        return ForbiddenFunctions.isForbiddenFieldName(type, access.getColumnName());
      }
      if (node instanceof JdbcNamedParameter parameter && parameter.getName() != null) {
        int dot = parameter.getName().indexOf('.');
        return dot >= 0
            && ForbiddenFunctions.isForbiddenFieldName(
                type, parameter.getName().substring(dot + 1));
      }
      return node instanceof Function function
          && function.getAttribute() instanceof Column attribute
          && ForbiddenFunctions.isForbiddenFieldName(type, attribute.getFullyQualifiedName());
    }

    /** SQL Server 만의 규칙: WITH 없는 표 힌트(R6), 구분자 없이 이어진 문장(R7), T-SQL 에 없는 모양(D-P205-7). */
    private void sqlServerRules(Object node) {
      if (!SqlServerSelectRules.hasSqlServerForm(node)) {
        absentFromSqlServer = true;
      }
      if (node instanceof TableFunction function && isTableHint(function)) {
        found.add(SqlRejectionReason.LOCKING_CLAUSE);
      }
      // 기본 표에는 열 별칭 목록을 달 수 없다: SQL Server 는 FROM t x (UPDLOCK) 의 괄호를 표 힌트로 읽는다.
      if (node instanceof Table table
          && table.getAlias() != null
          && table.getAlias().getAliasColumns() != null
          && !table.getAlias().getAliasColumns().isEmpty()) {
        found.add(SqlRejectionReason.LOCKING_CLAUSE);
      }
      if (node instanceof OptionHint hint && isTableHintOption(hint.getName())) {
        found.add(SqlRejectionReason.LOCKING_CLAUSE);
      }
      if (node instanceof Alias alias && isUnquotedReservedWord(alias.getName())) {
        found.add(SqlRejectionReason.NOT_SELECT);
      }
      if (node instanceof Alias.AliasColumn column && isUnquotedReservedWord(column.name)) {
        found.add(SqlRejectionReason.NOT_SELECT);
      }
    }

    private void lockingRule(Select select) {
      boolean locking =
          (select.getForMode() != null && !NON_LOCKING_FOR_MODES.contains(select.getForMode()))
              || (select.getForUpdateTables() != null && !select.getForUpdateTables().isEmpty())
              || select.getWait() != null
              || select.isNoWait()
              || select.isSkipLocked();
      if (locking) {
        found.add(SqlRejectionReason.LOCKING_CLAUSE);
      }
    }

    private void push(Object child) {
      if (child != null) {
        pending.push(child);
      }
    }
  }

  private static boolean isLeaf(Object node) {
    return node instanceof CharSequence
        || node instanceof Number
        || node instanceof Boolean
        || node instanceof Character
        || node instanceof Enum<?>;
  }

  private static boolean isParserClass(Class<?> type) {
    return type.getName().startsWith("net.sf.jsqlparser.");
  }

  /** 빈칸으로 나눈 낱말들 (같은 낱말이 두 번 있으면 Set.of 가 실패한다). */
  private static Set<String> words(String text) {
    return Set.of(text.strip().split("\\s+"));
  }

  /**
   * WITH 없이 쓴 SQL Server 표 힌트로 보이는 표 함수 (R6, 닫힌 쪽으로 실패): 인자가 하나 이상이고 모두 맨 이름이거나, 맨 이름인 인자 하나가 표 힌트
   * 키워드다. 맨 이름 인자만 받는 표 값 함수({@code dbo.f(a)})도 여기에 걸린다 (알려진 거짓 거부).
   */
  static boolean isTableHint(TableFunction tableFunction) {
    List<Function> functions = new ArrayList<>();
    if (tableFunction.getFunction() != null) {
      functions.add(tableFunction.getFunction());
    }
    if (tableFunction.getRowsFromFunctions() != null) {
      functions.addAll(tableFunction.getRowsFromFunctions());
    }
    for (Function function : functions) {
      List<?> arguments = function.getParameters();
      if (arguments == null || arguments.isEmpty()) {
        continue;
      }
      boolean allBare = true;
      for (Object argument : arguments) {
        String bare = bareName(argument);
        if (bare == null) {
          allBare = false;
        } else if (TSQL_TABLE_HINTS.contains(unquoted(bare).toUpperCase(Locale.ROOT))) {
          return true;
        }
      }
      if (allBare) {
        return true;
      }
    }
    return false;
  }

  /** {@code OPTION (TABLE HINT(...))}: 표 힌트를 문장 전체에 거는 질의 힌트 (R6). */
  static boolean isTableHintOption(String hintName) {
    return hintName != null
        && hintName.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").contains("TABLE HINT");
  }

  /** 점 앞에 이름이 있는 열 참조면 true ({@code x.f}, {@code s.x.f}). */
  private static boolean isQualified(Column column) {
    return column.getTable() != null && !column.getTable().getFullyQualifiedName().isEmpty();
  }

  /** 한정자 없는 열 이름이면 그 이름 (따옴표 포함), 아니면 null. */
  private static String bareName(Object expression) {
    if (expression instanceof Column column
        && (column.getTable() == null || column.getTable().getName() == null)) {
      return column.getColumnName();
    }
    return null;
  }

  /** 따옴표({@code [x]}, {@code "x"})가 없는 이름이고 T-SQL 예약어이면 true (R7). 대소문자는 두 꼴로 본다. */
  static boolean isUnquotedReservedWord(String name) {
    return name != null && reservedWord(name.strip()) != null;
  }

  /** 글이 따옴표 없는 T-SQL 예약어이면 목록에 있는 꼴(대문자), 아니면 null. 따옴표로 시작하는 글은 목록에 없다. */
  static String reservedWord(String text) {
    String upper = text.toUpperCase(Locale.ROOT);
    if (TSQL_RESERVED_KEYWORDS.contains(upper)) {
      return upper;
    }
    String folded = text.toLowerCase(Locale.ROOT).toUpperCase(Locale.ROOT);
    return TSQL_RESERVED_KEYWORDS.contains(folded) ? folded : null;
  }

  private static String unquoted(String name) {
    if (name.length() >= 2
        && ((name.charAt(0) == '[' && name.endsWith("]"))
            || (name.charAt(0) == '"' && name.endsWith("\"")))) {
      return name.substring(1, name.length() - 1);
    }
    return name;
  }

  /**
   * 글을 담을 수 있는 필드면 true (R8): 형이 String 의 상위형(String, Object, CharSequence, Serializable 등)이거나
   * CharSequence 이거나, 그런 원소를 담는 배열·java 컬렉션이다. JSqlParser 노드 형은 순회가 따로 따라가므로 아니다.
   */
  static boolean canHoldText(Field field) {
    return canHoldText(field.getGenericType());
  }

  private static boolean canHoldText(Type type) {
    if (type instanceof Class<?> c) {
      if (c == char[].class) {
        return true;
      }
      if (c.isPrimitive()) {
        return false;
      }
      if (c.isArray()) {
        return canHoldText(c.getComponentType());
      }
      return c.isAssignableFrom(String.class) || CharSequence.class.isAssignableFrom(c);
    }
    if (type instanceof GenericArrayType array) {
      return canHoldText(array.getGenericComponentType());
    }
    if (type instanceof ParameterizedType parameterized) {
      Class<?> raw = (Class<?>) parameterized.getRawType();
      if (isParserClass(raw)) {
        return false;
      }
      if (canHoldText(raw)) {
        return true;
      }
      for (Type argument : parameterized.getActualTypeArguments()) {
        if (canHoldText(argument)) {
          return true;
        }
      }
      return false;
    }
    if (type instanceof WildcardType wildcard) {
      return Arrays.stream(wildcard.getUpperBounds()).anyMatch(SelectShapeRules::canHoldText);
    }
    if (type instanceof TypeVariable<?> variable) {
      return Arrays.stream(variable.getBounds()).anyMatch(SelectShapeRules::canHoldText);
    }
    return true;
  }

  /** 글 필드의 목록 키: 선언한 클래스의 단순 이름과 필드 이름. */
  static String textFieldKey(Field field) {
    return field.getDeclaringClass().getSimpleName() + "." + field.getName();
  }

  /** 글 필드의 규칙. 어느 목록에도 없으면 {@link TextRule#UNKNOWN}. */
  static TextRule textRule(Field field) {
    String key = textFieldKey(field);
    if (ALLOWED_TEXT_FIELDS.containsKey(key)) {
      return TextRule.ALLOWED;
    }
    if (NO_CALL_TEXT_FIELDS.containsKey(key)) {
      return TextRule.NO_CALL;
    }
    if (REJECTED_TEXT_FIELDS.containsKey(key)) {
      return TextRule.REJECTED;
    }
    return TextRule.UNKNOWN;
  }

  /** 글 필드의 값이 규칙에 맞으면 true. */
  static boolean textAllowed(TextRule rule, Object value) {
    return switch (rule) {
      case ALLOWED -> true;
      case NO_CALL -> !hasParenthesis(value);
      case REJECTED, UNKNOWN -> isAbsent(value);
    };
  }

  private static boolean hasParenthesis(Object value) {
    if (value instanceof CharSequence text) {
      return text.toString().indexOf('(') >= 0 || text.toString().indexOf(')') >= 0;
    }
    if (value instanceof Collection<?> collection) {
      return collection.stream().anyMatch(SelectShapeRules::hasParenthesis);
    }
    if (value != null
        && value.getClass().isArray()
        && !value.getClass().getComponentType().isPrimitive()) {
      for (int i = 0; i < Array.getLength(value); i++) {
        if (hasParenthesis(Array.get(value, i))) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean isAbsent(Object value) {
    if (value == null) {
      return true;
    }
    if (value instanceof Collection<?> collection) {
      return collection.isEmpty();
    }
    if (value instanceof Map<?, ?> map) {
      return map.isEmpty();
    }
    return value.getClass().isArray() && Array.getLength(value) == 0;
  }

  /** JSqlParser 클래스가 선언한 인스턴스 필드 (정적·transient 제외. transient 는 파서 토큰 노드다). */
  private static List<Field> instanceFields(Class<?> type) {
    List<Field> fields = new ArrayList<>();
    for (Class<?> c = type; c != null && isParserClass(c); c = c.getSuperclass()) {
      for (Field field : c.getDeclaredFields()) {
        int modifiers = field.getModifiers();
        if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)) {
          continue;
        }
        field.setAccessible(true);
        fields.add(field);
      }
    }
    return List.copyOf(fields);
  }

  private static Object read(Field field, Object owner) {
    try {
      return field.get(owner);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("AST field not readable", e);
    }
  }
}
